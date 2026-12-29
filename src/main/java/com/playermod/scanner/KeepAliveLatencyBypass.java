package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * KeepAliveLatencyBypass v48 — UNPATCHABLE
 *
 * Monitors KeepAlive packet round-trip times.
 * When you're near areas with many entities/farms/players,
 * the server takes longer to process ticks, causing latency spikes.
 *
 * This is FUNDAMENTAL to networking — server CANNOT hide processing load.
 *
 * Method: Track keepalive RTT over time, build rolling baseline,
 * correlate latency spikes with chunk positions after RTP.
 */
public class KeepAliveLatencyBypass {

    private static final KeepAliveLatencyBypass INSTANCE = new KeepAliveLatencyBypass();
    public static KeepAliveLatencyBypass getInstance() { return INSTANCE; }

    // Rolling stats (Welford's)
    private long sampleCount = 0;
    private double rollingMean = 0;
    private double rollingM2 = 0;

    // Pending keepalives: id -> sendTimeNano
    private final Map<Long, Long> pendingKeepAlives = new ConcurrentHashMap<>();

    // Recent RTT samples with position
    private final List<LatencySample> recentSamples = new ArrayList<>();
    private static final int MAX_SAMPLES = 200;
    private static final long SAMPLE_EXPIRY_MS = 120_000; // 2 minutes

    // Detections
    private final List<LatencyDetection> detections = new ArrayList<>();

    // Player position when keepalive was sent
    private double playerX, playerZ;
    private int playerChunkX, playerChunkZ;

    public void updatePlayerPos(double x, double z) {
        this.playerX = x;
        this.playerZ = z;
        this.playerChunkX = (int) Math.floor(x) >> 4;
        this.playerChunkZ = (int) Math.floor(z) >> 4;
    }

    public void onKeepAliveSent(long id) {
        pendingKeepAlives.put(id, System.nanoTime());
    }

    public void onKeepAliveReceived(long id) {
        Long sentTime = pendingKeepAlives.remove(id);
        if (sentTime == null) return;

        long now = System.nanoTime();
        double rttMs = (now - sentTime) / 1_000_000.0;

        // Update Welford's
        sampleCount++;
        double delta = rttMs - rollingMean;
        rollingMean += delta / sampleCount;
        double delta2 = rttMs - rollingMean;
        rollingM2 += delta * delta2;

        // Store sample with position
        long nowMs = System.currentTimeMillis();
        recentSamples.add(new LatencySample(playerChunkX, playerChunkZ, rttMs, nowMs));

        // Prune old samples
        while (recentSamples.size() > MAX_SAMPLES) {
            recentSamples.remove(0);
        }
        recentSamples.removeIf(s -> (nowMs - s.timestampMs) > SAMPLE_EXPIRY_MS);
    }

    public void scan() {
        if (sampleCount < 20) return; // Need baseline

        double stddev = getStddev();
        if (stddev < 0.5) return; // Too little variance

        detections.clear();

        // Group recent samples by chunk region (4x4 chunk areas)
        Map<Long, List<LatencySample>> regions = new HashMap<>();
        for (LatencySample s : recentSamples) {
            int rx = s.chunkX >> 2;
            int rz = s.chunkZ >> 2;
            long key = ((long) rx << 32) | (rz & 0xFFFFFFFFL);
            regions.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
        }

        // Find regions with consistently high latency
        for (Map.Entry<Long, List<LatencySample>> entry : regions.entrySet()) {
            List<LatencySample> samples = entry.getValue();
            if (samples.size() < 3) continue;

            double regionMean = 0;
            for (LatencySample s : samples) regionMean += s.rttMs;
            regionMean /= samples.size();

            double zScore = (regionMean - rollingMean) / stddev;

            if (zScore >= 1.5) {
                // This region has higher latency = more server load = player/farm activity
                int rx = (int) (entry.getKey() >> 32);
                int rz = (int) (entry.getKey() & 0xFFFFFFFFL);
                int centerX = (rx << 2) * 16 + 32;
                int centerZ = (rz << 2) * 16 + 32;

                double score = zScore * 15;
                boolean highConf = zScore >= 2.5 && samples.size() >= 5;

                String label;
                if (zScore >= 3.0) label = "HEAVY LOAD";
                else if (zScore >= 2.0) label = "SERVER LAG";
                else label = "LATENCY SPIKE";

                String detail = String.format("%.1fms avg (baseline %.1fms) z=%.1f n=%d",
                        regionMean, rollingMean, zScore, samples.size());

                detections.add(new LatencyDetection(
                        rx << 2, rz << 2, centerX, 40, centerZ,
                        score, regionMean, zScore, samples.size(),
                        label, detail, highConf
                ));
            }
        }

        // Sort by score
        detections.sort((a, b) -> Double.compare(b.score, a.score));
        if (detections.size() > 15) {
            detections.subList(15, detections.size()).clear();
        }
    }

    public double getStddev() {
        if (sampleCount < 2) return 0;
        return Math.sqrt(rollingM2 / (sampleCount - 1));
    }

    public double getRollingMeanMs() { return rollingMean; }
    public long getSampleCount() { return sampleCount; }

    public List<LatencyDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }

    public void resetAll() {
        pendingKeepAlives.clear();
        recentSamples.clear();
        detections.clear();
        sampleCount = 0;
        rollingMean = 0;
        rollingM2 = 0;
    }

    // ── Inner classes ──

    private static class LatencySample {
        final int chunkX, chunkZ;
        final double rttMs;
        final long timestampMs;

        LatencySample(int cx, int cz, double rtt, long ts) {
            this.chunkX = cx;
            this.chunkZ = cz;
            this.rttMs = rtt;
            this.timestampMs = ts;
        }
    }

    public static class LatencyDetection {
        public final int chunkX, chunkZ;
        public final int centerX, centerY, centerZ;
        public final double score;
        public final double avgRttMs;
        public final double zScore;
        public final int sampleCount;
        public final String label;
        public final String detail;
        public final boolean highConf;

        public LatencyDetection(int cx, int cz, int x, int y, int z,
                                double score, double avgRtt, double zScore, int samples,
                                String label, String detail, boolean highConf) {
            this.chunkX = cx; this.chunkZ = cz;
            this.centerX = x; this.centerY = y; this.centerZ = z;
            this.score = score; this.avgRttMs = avgRtt; this.zScore = zScore;
            this.sampleCount = samples;
            this.label = label; this.detail = detail; this.highConf = highConf;
        }
    }
}
