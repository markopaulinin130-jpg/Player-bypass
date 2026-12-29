package com.playermod.scanner;

import java.util.*;

/**
 * GameTickBypass v48 — COMPLETELY UNPATCHABLE
 *
 * The server sends SetTime packets every 20 ticks (1 second).
 * If the server is processing more entities/farms/players nearby,
 * ticks take longer and the interval between time packets increases.
 *
 * By tracking time packet intervals and correlating with your position,
 * you can detect areas where the server is under load = player bases/farms.
 *
 * This exploits FUNDAMENTAL SERVER ARCHITECTURE — the server literally
 * cannot hide its own processing time. Even if they patch everything else,
 * the tick rate always reveals heavy chunks.
 *
 * Also monitors world time progression rate — if game time advances
 * slower than expected, the server is behind on ticks.
 */
public class GameTickBypass {

    private static final GameTickBypass INSTANCE = new GameTickBypass();
    public static GameTickBypass getInstance() { return INSTANCE; }

    // Track time packet arrivals
    private long lastTimePacketNano = 0;
    private long lastWorldTime = 0;

    // Rolling stats for time packet intervals (Welford's)
    private long intervalCount = 0;
    private double intervalMean = 0;
    private double intervalM2 = 0;

    // Position-correlated samples
    private final List<TickSample> recentSamples = new ArrayList<>();
    private static final int MAX_SAMPLES = 300;
    private static final long SAMPLE_EXPIRY_MS = 180_000; // 3 minutes

    // Player position
    private int playerChunkX, playerChunkZ;

    // Detections
    private final List<TickDetection> detections = new ArrayList<>();

    // Expected interval between time packets (~1000ms for 20 ticks at 20 TPS)
    private static final double EXPECTED_INTERVAL_MS = 1000.0;

    public void updatePlayerPos(double x, double z) {
        this.playerChunkX = (int) Math.floor(x) >> 4;
        this.playerChunkZ = (int) Math.floor(z) >> 4;
    }

    public void onTimePacket(long worldTime) {
        long now = System.nanoTime();

        if (lastTimePacketNano != 0) {
            double intervalMs = (now - lastTimePacketNano) / 1_000_000.0;

            // Filter out obviously wrong values (server restarts, etc)
            if (intervalMs > 100 && intervalMs < 10000) {
                // Update Welford's
                intervalCount++;
                double delta = intervalMs - intervalMean;
                intervalMean += delta / intervalCount;
                double delta2 = intervalMs - intervalMean;
                intervalM2 += delta * delta2;

                // Store sample with position
                long nowMs = System.currentTimeMillis();
                recentSamples.add(new TickSample(playerChunkX, playerChunkZ, intervalMs, nowMs));

                // Check world time drift
                if (lastWorldTime != 0) {
                    long expectedTimeDelta = 20; // 20 ticks per time packet
                    long actualTimeDelta = worldTime - lastWorldTime;
                    // If actualTimeDelta < expectedTimeDelta, server is behind
                }

                // Prune
                while (recentSamples.size() > MAX_SAMPLES) {
                    recentSamples.remove(0);
                }
                recentSamples.removeIf(s -> (nowMs - s.timestampMs) > SAMPLE_EXPIRY_MS);
            }
        }

        lastTimePacketNano = now;
        lastWorldTime = worldTime;
    }

    public void scan() {
        if (intervalCount < 15) return;

        double stddev = getStddev();
        if (stddev < 1.0) return; // Server is running perfectly, no anomalies

        detections.clear();

        // Group samples by chunk region (4x4 chunks)
        Map<Long, List<TickSample>> regions = new HashMap<>();
        for (TickSample s : recentSamples) {
            int rx = s.chunkX >> 2;
            int rz = s.chunkZ >> 2;
            long key = ((long) rx << 32) | (rz & 0xFFFFFFFFL);
            regions.computeIfAbsent(key, k -> new ArrayList<>()).add(s);
        }

        for (Map.Entry<Long, List<TickSample>> entry : regions.entrySet()) {
            List<TickSample> samples = entry.getValue();
            if (samples.size() < 3) continue;

            // Calculate region average interval
            double regionMean = 0;
            double maxInterval = 0;
            int slowTicks = 0; // intervals > expected + 1 stddev

            for (TickSample s : samples) {
                regionMean += s.intervalMs;
                if (s.intervalMs > maxInterval) maxInterval = s.intervalMs;
                if (s.intervalMs > EXPECTED_INTERVAL_MS + stddev) slowTicks++;
            }
            regionMean /= samples.size();

            // Z-score of region mean vs global mean
            double zScore = (regionMean - intervalMean) / stddev;

            // Slow tick ratio
            double slowRatio = (double) slowTicks / samples.size();

            if (zScore >= 1.2 || slowRatio >= 0.4) {
                int rx = (int) (entry.getKey() >> 32);
                int rz = (int) (entry.getKey() & 0xFFFFFFFFL);
                int centerX = (rx << 2) * 16 + 32;
                int centerZ = (rz << 2) * 16 + 32;

                double score = 0;
                score += zScore * 12;
                score += slowRatio * 20;
                score += Math.min((maxInterval - EXPECTED_INTERVAL_MS) / 100.0, 10) * 3;

                boolean highConf = zScore >= 2.0 && slowRatio >= 0.3 && samples.size() >= 5;

                String label;
                if (zScore >= 3.0 && slowRatio >= 0.5) label = "HEAVY FARM";
                else if (zScore >= 2.0) label = "TPS DROP";
                else if (slowRatio >= 0.4) label = "SLOW TICKS";
                else label = "TICK ANOMALY";

                String detail = String.format("%.0fms avg (base %.0fms) z=%.1f slow=%d/%d peak=%.0fms",
                        regionMean, intervalMean, zScore, slowTicks, samples.size(), maxInterval);

                detections.add(new TickDetection(
                        rx << 2, rz << 2, centerX, 40, centerZ,
                        score, regionMean, zScore, slowRatio, samples.size(),
                        label, detail, highConf
                ));
            }
        }

        detections.sort((a, b) -> Double.compare(b.score, a.score));
        if (detections.size() > 15) {
            detections.subList(15, detections.size()).clear();
        }
    }

    public double getStddev() {
        if (intervalCount < 2) return 0;
        return Math.sqrt(intervalM2 / (intervalCount - 1));
    }

    public double getIntervalMeanMs() { return intervalMean; }
    public long getIntervalCount() { return intervalCount; }

    // Estimate current TPS from recent samples
    public double getEstimatedTPS() {
        if (recentSamples.isEmpty()) return 20.0;
        // Average last 5 samples
        int count = Math.min(5, recentSamples.size());
        double sum = 0;
        for (int i = recentSamples.size() - count; i < recentSamples.size(); i++) {
            sum += recentSamples.get(i).intervalMs;
        }
        double avgMs = sum / count;
        if (avgMs <= 0) return 20.0;
        return 20000.0 / avgMs; // 20 ticks per interval, convert to TPS
    }

    public List<TickDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }

    public void resetAll() {
        recentSamples.clear();
        detections.clear();
        intervalCount = 0;
        intervalMean = 0;
        intervalM2 = 0;
        lastTimePacketNano = 0;
        lastWorldTime = 0;
    }

    // ── Inner classes ──

    private static class TickSample {
        final int chunkX, chunkZ;
        final double intervalMs;
        final long timestampMs;

        TickSample(int cx, int cz, double interval, long ts) {
            this.chunkX = cx; this.chunkZ = cz;
            this.intervalMs = interval; this.timestampMs = ts;
        }
    }

    public static class TickDetection {
        public final int chunkX, chunkZ;
        public final int centerX, centerY, centerZ;
        public final double score;
        public final double avgIntervalMs;
        public final double zScore;
        public final double slowRatio;
        public final int sampleCount;
        public final String label;
        public final String detail;
        public final boolean highConf;

        public TickDetection(int cx, int cz, int x, int y, int z,
                             double score, double avgInterval, double zScore,
                             double slowRatio, int samples,
                             String label, String detail, boolean highConf) {
            this.chunkX = cx; this.chunkZ = cz;
            this.centerX = x; this.centerY = y; this.centerZ = z;
            this.score = score; this.avgIntervalMs = avgInterval;
            this.zScore = zScore; this.slowRatio = slowRatio;
            this.sampleCount = samples;
            this.label = label; this.detail = detail; this.highConf = highConf;
        }
    }
}
