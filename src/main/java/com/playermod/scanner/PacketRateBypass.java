package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * v49 — PacketRateBypass
 *
 * Monitors total incoming packet rate per second.
 * When you're near another player, the server sends MORE packets
 * (block updates, entity updates, chunk loads, sounds, particles).
 * Even if individual packets are filtered, the TOTAL RATE increases.
 *
 * UNPATCHABLE: Server cannot reduce packet rate without breaking the game.
 * More players = more server processing = more outbound packets.
 */
public class PacketRateBypass {
    private static final PacketRateBypass INSTANCE = new PacketRateBypass();
    public static PacketRateBypass getInstance() { return INSTANCE; }

    // Rolling window of packet timestamps (last 30 seconds)
    private final Deque<Long> packetTimestamps = new ConcurrentLinkedDeque<>();
    private static final long WINDOW_MS = 30_000;
    private static final long SAMPLE_INTERVAL_MS = 1_000; // 1-second buckets

    // Baseline tracking (Welford's)
    private double baselineMean = 0;
    private double baselineM2 = 0;
    private int baselineCount = 0;
    private static final int MIN_BASELINE = 20; // 20 seconds of data
    private static final double SPIKE_Z_SCORE = 2.5;
    private static final double HIGH_SPIKE_Z = 3.5;

    // Per-second rate history
    private final Deque<RateSample> rateHistory = new ArrayDeque<>();
    private long lastBucketTime = 0;
    private int currentBucketCount = 0;

    // Position tracking
    private double playerX, playerZ;

    // Spike detections
    private final List<RateDetection> detections = new ArrayList<>();

    public void onPacketReceived() {
        long now = System.currentTimeMillis();
        packetTimestamps.addLast(now);

        // Clean old timestamps
        while (!packetTimestamps.isEmpty() && packetTimestamps.peekFirst() < now - WINDOW_MS) {
            packetTimestamps.pollFirst();
        }

        // Bucket counting
        long bucket = now / SAMPLE_INTERVAL_MS;
        if (bucket != lastBucketTime) {
            if (lastBucketTime > 0) {
                processBucket(currentBucketCount);
            }
            lastBucketTime = bucket;
            currentBucketCount = 1;
        } else {
            currentBucketCount++;
        }
    }

    private void processBucket(int count) {
        long now = System.currentTimeMillis();
        rateHistory.addLast(new RateSample(now, count));

        // Keep last 60 samples
        while (rateHistory.size() > 60) {
            rateHistory.pollFirst();
        }

        // Update baseline using Welford's
        baselineCount++;
        double delta = count - baselineMean;
        baselineMean += delta / baselineCount;
        double delta2 = count - baselineMean;
        baselineM2 += delta * delta2;
    }

    public void updatePlayerPos(double x, double z) {
        this.playerX = x;
        this.playerZ = z;
    }

    public void scan() {
        detections.clear();
        if (baselineCount < MIN_BASELINE) return;

        double variance = baselineM2 / baselineCount;
        double stddev = Math.sqrt(variance);
        if (stddev < 1.0) stddev = 1.0; // Minimum stddev

        // Check recent rate samples for spikes
        long now = System.currentTimeMillis();
        int spikeCount = 0;
        double maxZScore = 0;
        int maxRate = 0;
        int sustainedSpikes = 0;

        RateSample[] recent = rateHistory.toArray(new RateSample[0]);
        int start = Math.max(0, recent.length - 10); // Last 10 seconds

        for (int i = start; i < recent.length; i++) {
            double z = (recent[i].rate - baselineMean) / stddev;
            if (z > SPIKE_Z_SCORE) {
                spikeCount++;
                if (z > maxZScore) maxZScore = z;
                if (recent[i].rate > maxRate) maxRate = recent[i].rate;
            }
            if (z > SPIKE_Z_SCORE * 0.7) sustainedSpikes++;
        }

        if (spikeCount >= 2) {
            boolean highConf = maxZScore > HIGH_SPIKE_Z || spikeCount >= 4;
            double score = Math.min(100, maxZScore * 15 + spikeCount * 5);

            String label;
            if (maxZScore > HIGH_SPIKE_Z && spikeCount >= 4) {
                label = "PLAYER NEARBY";
            } else if (sustainedSpikes >= 5) {
                label = "SUSTAINED ACTIVITY";
            } else if (maxZScore > HIGH_SPIKE_Z) {
                label = "TRAFFIC SPIKE";
            } else {
                label = "RATE ANOMALY";
            }

            String detail = String.format("rate=%d/s base=%.0f z=%.1f spikes=%d",
                maxRate, baselineMean, maxZScore, spikeCount);

            int cx = (int) playerX >> 4;
            int cz = (int) playerZ >> 4;
            detections.add(new RateDetection(
                cx, cz,
                playerX, 64, playerZ,
                score, maxRate, baselineMean, maxZScore, spikeCount,
                label, detail, highConf
            ));
        }
    }

    public void resetAll() {
        packetTimestamps.clear();
        rateHistory.clear();
        detections.clear();
        baselineMean = 0;
        baselineM2 = 0;
        baselineCount = 0;
        lastBucketTime = 0;
        currentBucketCount = 0;
    }

    public List<RateDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }
    public double getBaselineRate() { return baselineMean; }
    public int getCurrentRate() { return currentBucketCount; }
    public int getSampleCount() { return baselineCount; }

    private static class RateSample {
        final long time;
        final int rate;
        RateSample(long time, int rate) { this.time = time; this.rate = rate; }
    }

    public static class RateDetection {
        public final int chunkX, chunkZ;
        public final double centerX, centerY, centerZ;
        public final double score;
        public final int peakRate;
        public final double baselineRate;
        public final double zScore;
        public final int spikeCount;
        public final String label, detail;
        public final boolean highConf;

        public RateDetection(int cx, int cz, double x, double y, double z,
                             double score, int peakRate, double baselineRate,
                             double zScore, int spikeCount,
                             String label, String detail, boolean highConf) {
            this.chunkX = cx; this.chunkZ = cz;
            this.centerX = x; this.centerY = y; this.centerZ = z;
            this.score = score; this.peakRate = peakRate;
            this.baselineRate = baselineRate; this.zScore = zScore;
            this.spikeCount = spikeCount;
            this.label = label; this.detail = detail; this.highConf = highConf;
        }
    }
}
