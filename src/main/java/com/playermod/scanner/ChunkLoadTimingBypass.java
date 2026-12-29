package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ChunkLoadTimingBypass v1.0 — UNIQUE TIMING SIDE-CHANNEL ATTACK
 *
 * Nobody else does this. This is a pure timing-based bypass.
 *
 * Theory:
 *   When the server serializes chunk data to send to the client, chunks with
 *   MORE DATA (bases, storage, complex builds) take LONGER to serialize.
 *   By measuring the ARRIVAL TIME of chunk packets, we can detect outliers.
 *
 * Method:
 *   1. After RTP, record nanoTime of each chunk data packet arrival
 *   2. Build statistical model of arrival timing (mean, stddev)
 *   3. Chunks that arrive significantly LATER = heavier processing = potential bases
 *   4. Also track inter-packet GAPS (time between consecutive chunks)
 *   5. Large gaps indicate the server struggled to serialize a complex chunk
 *
 * Additional exploit:
 *   - Track chunk load ORDER. The server sends nearby chunks first (by distance).
 *     If a chunk loads OUT OF ORDER (arrives later than expected for its distance),
 *     it took extra server time = complex chunk.
 *
 * This is completely UNPATCHABLE without adding artificial delays to ALL chunks,
 * which would cause unacceptable lag for all players.
 */
public class ChunkLoadTimingBypass {

    private static final ChunkLoadTimingBypass INSTANCE = new ChunkLoadTimingBypass();
    public static ChunkLoadTimingBypass getInstance() { return INSTANCE; }

    // Per-RTP burst tracking
    private final List<ChunkArrival> currentBurst = new ArrayList<>();
    private long burstStartNano = 0;
    private int burstPlayerCX = 0, burstPlayerCZ = 0;
    private boolean burstActive = false;

    // Detection output
    private final List<TimingDetection> detections = new CopyOnWriteArrayList<>();

    // Historical baselines (mean inter-packet time)
    private double rollingMeanGapNs = 0;
    private double rollingM2 = 0; // for Welford's online variance
    private long gapSampleCount = 0;

    // Thresholds
    private static final double SLOW_CHUNK_ZSCORE = 2.0;    // 2 sigma = outlier
    private static final double VERY_SLOW_ZSCORE = 3.0;     // 3 sigma = very suspicious
    private static final int MIN_BURST_SIZE = 10;            // need 10+ chunks for statistics
    private static final long BURST_TIMEOUT_NS = 5_000_000_000L; // 5 seconds = burst over
    private static final double ORDER_ANOMALY_RATIO = 2.0;  // expected vs actual arrival order

    /**
     * Called from mixin when a chunk data packet arrives.
     * Pass the nanoTime of arrival and chunk coordinates.
     */
    public void onChunkArrival(int chunkX, int chunkZ, int dataSize, long arrivalNano) {
        // Start new burst if needed
        if (!burstActive || (arrivalNano - getLastArrivalTime()) > BURST_TIMEOUT_NS) {
            // Process previous burst
            if (burstActive && currentBurst.size() >= MIN_BURST_SIZE) {
                analyzeBurst();
            }
            currentBurst.clear();
            burstStartNano = arrivalNano;
            burstActive = true;

            // Record player position at burst start
            var mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.player != null) {
                burstPlayerCX = (int) Math.floor(mc.player.getX()) >> 4;
                burstPlayerCZ = (int) Math.floor(mc.player.getZ()) >> 4;
            }
        }

        ChunkArrival arrival = new ChunkArrival();
        arrival.chunkX = chunkX;
        arrival.chunkZ = chunkZ;
        arrival.arrivalNano = arrivalNano;
        arrival.relativeNano = arrivalNano - burstStartNano;
        arrival.dataSize = dataSize;

        // Calculate distance from player to this chunk
        int dx = chunkX - burstPlayerCX;
        int dz = chunkZ - burstPlayerCZ;
        arrival.distFromPlayer = Math.sqrt(dx * dx + dz * dz);

        // Calculate inter-packet gap
        if (!currentBurst.isEmpty()) {
            ChunkArrival prev = currentBurst.get(currentBurst.size() - 1);
            arrival.gapFromPrevNs = arrivalNano - prev.arrivalNano;

            // Update rolling baseline (Welford's algorithm)
            gapSampleCount++;
            double delta = arrival.gapFromPrevNs - rollingMeanGapNs;
            rollingMeanGapNs += delta / gapSampleCount;
            double delta2 = arrival.gapFromPrevNs - rollingMeanGapNs;
            rollingM2 += delta * delta2;
        }

        currentBurst.add(arrival);
    }

    private long getLastArrivalTime() {
        if (currentBurst.isEmpty()) return 0;
        return currentBurst.get(currentBurst.size() - 1).arrivalNano;
    }

    /**
     * Analyze the completed burst of chunk arrivals.
     * Find timing outliers that indicate heavy/complex chunks.
     */
    private void analyzeBurst() {
        if (currentBurst.size() < MIN_BURST_SIZE) return;

        // Calculate mean and stddev of inter-packet gaps within this burst
        double[] gaps = new double[currentBurst.size() - 1];
        for (int i = 1; i < currentBurst.size(); i++) {
            gaps[i - 1] = currentBurst.get(i).gapFromPrevNs;
        }

        double mean = 0;
        for (double g : gaps) mean += g;
        mean /= gaps.length;

        double variance = 0;
        for (double g : gaps) variance += (g - mean) * (g - mean);
        variance /= gaps.length;
        double stddev = Math.sqrt(variance);

        if (stddev < 1) return; // No variation = nothing to detect

        // Find outlier chunks (ones that caused a large gap BEFORE them)
        for (int i = 1; i < currentBurst.size(); i++) {
            ChunkArrival arrival = currentBurst.get(i);
            double zScore = (arrival.gapFromPrevNs - mean) / stddev;

            if (zScore >= SLOW_CHUNK_ZSCORE) {
                // This chunk was SLOW to arrive — the server took extra time
                // Could be this chunk or the previous one that was complex

                // Also check: did this chunk arrive out-of-order relative to distance?
                // Expected order: closer chunks first
                double expectedRank = arrival.distFromPlayer; // lower = should arrive earlier
                double actualRank = i; // actual arrival order

                boolean orderAnomaly = false;
                if (currentBurst.size() > 5) {
                    // Compare actual position vs expected position
                    // Sort all by distance, find expected rank
                    int expectedPosition = 0;
                    for (ChunkArrival other : currentBurst) {
                        if (other.distFromPlayer < arrival.distFromPlayer) expectedPosition++;
                    }
                    double ratio = (double) i / (expectedPosition + 1);
                    orderAnomaly = ratio >= ORDER_ANOMALY_RATIO;
                }

                // Create detection
                TimingDetection det = new TimingDetection();
                det.chunkX = arrival.chunkX;
                det.chunkZ = arrival.chunkZ;
                det.centerX = arrival.chunkX * 16 + 8;
                det.centerZ = arrival.chunkZ * 16 + 8;
                det.centerY = 40; // underground estimate
                det.gapMs = arrival.gapFromPrevNs / 1_000_000.0;
                det.zScore = zScore;
                det.orderAnomaly = orderAnomaly;
                det.dataSize = arrival.dataSize;

                // Score
                det.score = (int)(zScore * 10);
                if (orderAnomaly) det.score += 15;
                if (zScore >= VERY_SLOW_ZSCORE) det.score += 20;
                if (arrival.dataSize > 0) {
                    // Large data + slow = very suspicious
                    det.score += Math.min(20, arrival.dataSize / 5000);
                }

                // Label
                if (zScore >= VERY_SLOW_ZSCORE && orderAnomaly) {
                    det.label = "HEAVY CHUNK";
                } else if (zScore >= VERY_SLOW_ZSCORE) {
                    det.label = "SLOW SERIALIZE";
                } else if (orderAnomaly) {
                    det.label = "OUT OF ORDER";
                } else {
                    det.label = "TIMING SPIKE";
                }

                det.detail = String.format("z=%.1f gap=%.1fms", zScore, det.gapMs);
                if (orderAnomaly) det.detail += " ORDER!";

                detections.add(det);
            }
        }

        // Keep only top 20 detections
        if (detections.size() > 20) {
            detections.sort((a, b) -> Integer.compare(b.score, a.score));
            while (detections.size() > 20) {
                detections.remove(detections.size() - 1);
            }
        }
    }

    /**
     * Force-analyze current burst (called on scan()).
     */
    public void scan() {
        if (burstActive && currentBurst.size() >= MIN_BURST_SIZE) {
            analyzeBurst();
        }
    }

    public void resetAll() {
        currentBurst.clear();
        detections.clear();
        burstActive = false;
        // Keep rolling baseline — it's useful across RTPs
    }

    public List<TimingDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }
    public double getRollingMeanGapMs() { return rollingMeanGapNs / 1_000_000.0; }
    public double getRollingStddevMs() {
        if (gapSampleCount < 2) return 0;
        return Math.sqrt(rollingM2 / (gapSampleCount - 1)) / 1_000_000.0;
    }

    // ======= DATA CLASSES =======

    static class ChunkArrival {
        int chunkX, chunkZ;
        long arrivalNano;
        long relativeNano; // relative to burst start
        long gapFromPrevNs; // gap from previous chunk
        int dataSize;
        double distFromPlayer;
    }

    public static class TimingDetection {
        public int chunkX, chunkZ;
        public double centerX, centerY, centerZ;
        public double gapMs;
        public double zScore;
        public boolean orderAnomaly;
        public int dataSize;
        public int score;
        public String label;
        public String detail;
    }
}
