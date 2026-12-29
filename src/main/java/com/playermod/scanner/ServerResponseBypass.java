package com.playermod.scanner;

import java.util.*;

/**
 * v49 — ServerResponseBypass
 *
 * Measures server response time by tracking time between our outgoing packets
 * and the server's responses. Areas with more players = server processes more
 * entities and blocks = slightly longer response times in that tick.
 *
 * Uses player position packets and their ack/response timing.
 * Also correlates with chunk position to map "hot zones" where server
 * takes longer to respond = more player activity in that area.
 *
 * UNPATCHABLE: Server processing time is a physical reality.
 * More entities/players = more computation = measurable delay.
 */
public class ServerResponseBypass {
    private static final ServerResponseBypass INSTANCE = new ServerResponseBypass();
    public static ServerResponseBypass getInstance() { return INSTANCE; }

    // Track outgoing packet times and responses
    private final Deque<ResponseSample> samples = new ArrayDeque<>();
    private static final int MAX_SAMPLES = 300;

    // Per-region response time tracking (4x4 chunk regions)
    private final Map<Long, RegionStats> regionStats = new HashMap<>();
    private static final long REGION_EXPIRY_MS = 120_000;

    // Global baseline (Welford's)
    private double globalMean = 0;
    private double globalM2 = 0;
    private int globalCount = 0;
    private static final int MIN_SAMPLES = 30;

    // Position
    private double playerX, playerZ;

    // Detections
    private final List<ResponseDetection> detections = new ArrayList<>();

    // Track outgoing packet for round-trip measurement
    private long lastOutgoingTime = 0;
    private int outgoingCX, outgoingCZ;

    public void onOutgoingPacket() {
        lastOutgoingTime = System.currentTimeMillis();
        outgoingCX = (int) playerX >> 4;
        outgoingCZ = (int) playerZ >> 4;
    }

    public void onServerResponse() {
        if (lastOutgoingTime == 0) return;
        long now = System.currentTimeMillis();
        long rtt = now - lastOutgoingTime;
        lastOutgoingTime = 0;

        if (rtt <= 0 || rtt > 5000) return; // Ignore invalid

        // Record sample
        samples.addLast(new ResponseSample(now, outgoingCX, outgoingCZ, rtt));
        while (samples.size() > MAX_SAMPLES) samples.pollFirst();

        // Update global baseline
        globalCount++;
        double delta = rtt - globalMean;
        globalMean += delta / globalCount;
        double delta2 = rtt - globalMean;
        globalM2 += delta * delta2;

        // Update region stats
        int rx = outgoingCX >> 2;
        int rz = outgoingCZ >> 2;
        long rKey = packKey(rx, rz);
        RegionStats rs = regionStats.computeIfAbsent(rKey, k -> new RegionStats(rx, rz));
        rs.addSample(rtt, now);
    }

    public void updatePlayerPos(double x, double z) {
        this.playerX = x;
        this.playerZ = z;
    }

    public void scan() {
        detections.clear();
        if (globalCount < MIN_SAMPLES) return;

        double globalStddev = Math.sqrt(globalM2 / globalCount);
        if (globalStddev < 0.5) globalStddev = 0.5;

        long now = System.currentTimeMillis();

        // Clean old regions
        regionStats.entrySet().removeIf(e -> e.getValue().lastUpdate < now - REGION_EXPIRY_MS);

        for (var entry : regionStats.entrySet()) {
            RegionStats rs = entry.getValue();
            if (rs.count < 5) continue;

            double regionMean = rs.mean;
            double zScore = (regionMean - globalMean) / globalStddev;

            if (zScore < 1.5) continue; // Not significantly different

            // Check for sustained elevation
            boolean sustained = rs.recentHighCount >= 3;
            boolean highConf = zScore > 3.0 && sustained;

            double score = Math.min(100, zScore * 20 + (sustained ? 15 : 0));

            String label;
            if (zScore > 4.0 && sustained) {
                label = "HEAVY LOAD ZONE";
            } else if (zScore > 3.0) {
                label = "PLAYER ACTIVITY";
            } else if (sustained) {
                label = "SUSTAINED LOAD";
            } else {
                label = "LOAD ANOMALY";
            }

            double centerX = rs.regionX * 64 + 32;
            double centerZ = rs.regionZ * 64 + 32;

            String detail = String.format("rtt=%.1fms base=%.1fms z=%.1f n=%d",
                regionMean, globalMean, zScore, rs.count);

            detections.add(new ResponseDetection(
                rs.regionX * 4, rs.regionZ * 4,
                centerX, 64, centerZ,
                score, regionMean, globalMean, zScore, rs.count,
                label, detail, highConf
            ));
        }

        detections.sort((a, b) -> Double.compare(b.score, a.score));
    }

    public void resetAll() {
        samples.clear();
        regionStats.clear();
        detections.clear();
        globalMean = 0;
        globalM2 = 0;
        globalCount = 0;
        lastOutgoingTime = 0;
    }

    public List<ResponseDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }
    public double getGlobalMeanMs() { return globalMean; }
    public int getSampleCount() { return globalCount; }

    private static long packKey(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private static class ResponseSample {
        final long time;
        final int cx, cz;
        final long rtt;
        ResponseSample(long time, int cx, int cz, long rtt) {
            this.time = time; this.cx = cx; this.cz = cz; this.rtt = rtt;
        }
    }

    private static class RegionStats {
        final int regionX, regionZ;
        double mean = 0;
        double m2 = 0;
        int count = 0;
        long lastUpdate = 0;
        int recentHighCount = 0;

        RegionStats(int rx, int rz) { this.regionX = rx; this.regionZ = rz; }

        void addSample(long rtt, long time) {
            count++;
            double delta = rtt - mean;
            mean += delta / count;
            double delta2 = rtt - mean;
            m2 += delta * delta2;
            lastUpdate = time;

            // Track if recent samples are elevated
            if (rtt > mean * 1.3) recentHighCount++;
            else recentHighCount = Math.max(0, recentHighCount - 1);
        }
    }

    public static class ResponseDetection {
        public final int chunkX, chunkZ;
        public final double centerX, centerY, centerZ;
        public final double score;
        public final double regionRtt, globalRtt, zScore;
        public final int sampleCount;
        public final String label, detail;
        public final boolean highConf;

        public ResponseDetection(int cx, int cz, double x, double y, double z,
                                  double score, double regionRtt, double globalRtt,
                                  double zScore, int sampleCount,
                                  String label, String detail, boolean highConf) {
            this.chunkX = cx; this.chunkZ = cz;
            this.centerX = x; this.centerY = y; this.centerZ = z;
            this.score = score; this.regionRtt = regionRtt;
            this.globalRtt = globalRtt; this.zScore = zScore;
            this.sampleCount = sampleCount;
            this.label = label; this.detail = detail; this.highConf = highConf;
        }
    }
}
