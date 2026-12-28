package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ChunkPacketSizeBypass — W4 Exploit: Packet Metadata Transparency
 *
 * Measures raw byte size of chunk data packets.
 * Chunks with player bases have MORE data (block entities, diverse palette, NBT).
 * A natural chunk ~8-14KB. A base chunk can be 18-30KB+.
 *
 * Server CANNOT patch this — packet size is a physical property of the data.
 * Even compression can't hide the difference (more complex data = bigger compressed).
 *
 * Debug label: "net_quality" (obfuscated — looks like network diagnostic)
 */
public class ChunkPacketSizeBypass {

    private static final ChunkPacketSizeBypass INSTANCE = new ChunkPacketSizeBypass();
    public static ChunkPacketSizeBypass getInstance() { return INSTANCE; }

    // Store packet sizes per chunk
    private final Map<Long, ChunkMetrics> chunkData = new ConcurrentHashMap<>();
    private final List<SizeDetection> detections = new CopyOnWriteArrayList<>();

    // Rolling average for baseline
    private double rollingAverage = 0;
    private int totalChunksRecorded = 0;
    private double rollingSum = 0;

    // Thresholds
    private static final double SIZE_ANOMALY_MULTIPLIER = 1.6; // 60% above average
    private static final double STRONG_ANOMALY_MULTIPLIER = 2.2; // 120% above average
    private static final int MIN_SAMPLES = 20; // need baseline before flagging
    private static final int BLOCK_ENTITY_THRESHOLD = 4; // 4+ block entities = suspicious
    private static final double MERGE_DISTANCE = 48.0;

    /**
     * Called from mixin when a chunk packet arrives.
     * Feed raw data size + block entity count.
     */
    public void onChunkData(int chunkX, int chunkZ, int dataSize, int blockEntityCount) {
        if (dataSize <= 0) return;

        long key = chunkKey(chunkX, chunkZ);
        ChunkMetrics metrics = new ChunkMetrics();
        metrics.chunkX = chunkX;
        metrics.chunkZ = chunkZ;
        metrics.dataSize = dataSize;
        metrics.blockEntityCount = blockEntityCount;
        metrics.timestamp = System.currentTimeMillis();
        chunkData.put(key, metrics);

        // Update rolling average
        totalChunksRecorded++;
        rollingSum += dataSize;
        rollingAverage = rollingSum / totalChunksRecorded;
    }

    /**
     * Scan all recorded chunks for anomalies.
     * Call after RTP + delay when enough chunks are loaded.
     */
    public void scan() {
        detections.clear();

        if (totalChunksRecorded < MIN_SAMPLES || rollingAverage <= 0) return;

        // Find anomalous chunks
        List<ChunkMetrics> anomalous = new ArrayList<>();
        for (ChunkMetrics m : chunkData.values()) {
            double ratio = m.dataSize / rollingAverage;
            boolean sizeAnomaly = ratio >= SIZE_ANOMALY_MULTIPLIER;
            boolean entityAnomaly = m.blockEntityCount >= BLOCK_ENTITY_THRESHOLD;

            if (sizeAnomaly || entityAnomaly) {
                m.sizeRatio = ratio;
                m.anomalyScore = calculateScore(m);
                anomalous.add(m);
            }
        }

        if (anomalous.isEmpty()) return;

        // Cluster nearby anomalous chunks
        List<SizeDetection> clusters = clusterChunks(anomalous);
        clusters.sort((a, b) -> Integer.compare(b.score, a.score));

        detections.addAll(clusters);
    }

    private int calculateScore(ChunkMetrics m) {
        int score = 0;

        // Size-based scoring
        double ratio = m.sizeRatio;
        if (ratio >= STRONG_ANOMALY_MULTIPLIER) {
            score += 50; // very large chunk = strong signal
        } else if (ratio >= SIZE_ANOMALY_MULTIPLIER) {
            score += 25;
        }

        // Block entity bonus
        if (m.blockEntityCount >= 10) {
            score += 40; // lots of chests/furnaces
        } else if (m.blockEntityCount >= BLOCK_ENTITY_THRESHOLD) {
            score += 20;
        }

        // Combined bonus — large chunk WITH block entities
        if (ratio >= SIZE_ANOMALY_MULTIPLIER && m.blockEntityCount >= BLOCK_ENTITY_THRESHOLD) {
            score += 30; // both = very likely base
        }

        return score;
    }

    private List<SizeDetection> clusterChunks(List<ChunkMetrics> chunks) {
        List<SizeDetection> result = new ArrayList<>();
        boolean[] merged = new boolean[chunks.size()];

        for (int i = 0; i < chunks.size(); i++) {
            if (merged[i]) continue;

            SizeDetection det = new SizeDetection();
            ChunkMetrics seed = chunks.get(i);
            det.addChunk(seed);
            merged[i] = true;

            boolean changed = true;
            while (changed) {
                changed = false;
                for (int j = i + 1; j < chunks.size(); j++) {
                    if (merged[j]) continue;
                    ChunkMetrics candidate = chunks.get(j);
                    double dx = det.centerX - (candidate.chunkX * 16 + 8);
                    double dz = det.centerZ - (candidate.chunkZ * 16 + 8);
                    if (Math.sqrt(dx * dx + dz * dz) <= MERGE_DISTANCE) {
                        det.addChunk(candidate);
                        merged[j] = true;
                        changed = true;
                    }
                }
            }

            det.computeFinal();
            result.add(det);
        }

        return result;
    }

    public void resetAll() {
        chunkData.clear();
        detections.clear();
        rollingAverage = 0;
        rollingSum = 0;
        totalChunksRecorded = 0;
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    // ======= GETTERS =======
    public List<SizeDetection> getDetections() { return detections; }
    public int getTotalDetections() { return detections.size(); }
    public int getTotalChunksRecorded() { return totalChunksRecorded; }
    public double getRollingAverage() { return rollingAverage; }

    public SizeDetection getBestDetection() {
        return detections.isEmpty() ? null : detections.get(0);
    }

    public double getDistanceTo(double playerX, double playerZ, SizeDetection det) {
        double dx = det.centerX - playerX;
        double dz = det.centerZ - playerZ;
        return Math.sqrt(dx * dx + dz * dz);
    }

    // ======= DATA CLASSES =======

    private static class ChunkMetrics {
        int chunkX, chunkZ;
        int dataSize;
        int blockEntityCount;
        long timestamp;
        double sizeRatio;
        int anomalyScore;
    }

    public static class SizeDetection {
        public double centerX, centerZ;
        public int score;
        public int chunkCount;
        public int maxDataSize;
        public int totalBlockEntities;
        public double avgSizeRatio;
        public String label = "";

        private final List<ChunkMetrics> chunks = new ArrayList<>();

        void addChunk(ChunkMetrics m) {
            chunks.add(m);
            score += m.anomalyScore;
            chunkCount++;
            if (m.dataSize > maxDataSize) maxDataSize = m.dataSize;
            totalBlockEntities += m.blockEntityCount;
        }

        void computeFinal() {
            if (chunks.isEmpty()) return;
            double sumX = 0, sumZ = 0, sumRatio = 0;
            for (ChunkMetrics m : chunks) {
                sumX += m.chunkX * 16 + 8;
                sumZ += m.chunkZ * 16 + 8;
                sumRatio += m.sizeRatio;
            }
            centerX = sumX / chunks.size();
            centerZ = sumZ / chunks.size();
            avgSizeRatio = sumRatio / chunks.size();

            // Label
            if (totalBlockEntities >= 10 && avgSizeRatio >= STRONG_ANOMALY_MULTIPLIER) {
                label = "HEAVY STORAGE";
            } else if (totalBlockEntities >= 10) {
                label = "STORAGE AREA";
            } else if (avgSizeRatio >= STRONG_ANOMALY_MULTIPLIER) {
                label = "DENSE BUILD";
            } else if (chunkCount >= 3) {
                label = "SPREAD BASE";
            } else {
                label = "SUS CHUNK";
            }
        }
    }
}
