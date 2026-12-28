package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ChunkPacketSizeBypass v2.0 — Packet Void Detection
 *
 * DonutSMP's AntiFreecam replaces chunk sections below the Y threshold
 * with EMPTY DATA before sending to client. This means:
 *
 *   NATURAL chunk = stone + ores + caves = normal packet size
 *   HIDDEN BASE chunk = sections replaced with AIR = SMALLER packet
 *
 * So we look for chunks that are UNUSUALLY SMALL — the server stripped
 * underground data because a base exists there.
 *
 * Also detects:
 *   - Chunks that are UNUSUALLY LARGE (block entities leaked through)
 *   - Statistical outliers in both directions
 *   - Void pockets (clusters of stripped chunks = large base)
 *
 * Server CANNOT patch this — it's a fundamental tradeoff:
 *   hide data = chunk becomes smaller = detectable difference
 */
public class ChunkPacketSizeBypass {

    private static final ChunkPacketSizeBypass INSTANCE = new ChunkPacketSizeBypass();
    public static ChunkPacketSizeBypass getInstance() { return INSTANCE; }

    // Store packet sizes per chunk
    private final Map<Long, ChunkMetrics> chunkData = new ConcurrentHashMap<>();
    private final List<SizeDetection> detections = new CopyOnWriteArrayList<>();

    // Statistics for anomaly detection
    private double rollingAverage = 0;
    private double rollingVariance = 0;
    private double rollingStdDev = 0;
    private int totalChunksRecorded = 0;
    private double rollingSum = 0;
    private double rollingSumSq = 0;

    // Size distribution buckets for percentile analysis
    private final List<Integer> allSizes = Collections.synchronizedList(new ArrayList<>());

    // Thresholds
    private static final int MIN_SAMPLES = 30;        // need good baseline
    private static final double VOID_THRESHOLD = -1.5; // 1.5 stddev BELOW mean = stripped
    private static final double STRONG_VOID = -2.5;    // 2.5 stddev below = definitely stripped
    private static final double LARGE_THRESHOLD = 1.8;  // 1.8 stddev ABOVE mean = leaked data
    private static final int BLOCK_ENTITY_THRESHOLD = 3;
    private static final double MERGE_DISTANCE = 48.0;

    // Track per-biome/terrain type baselines
    private final Map<String, BiomeBaseline> biomeBaselines = new ConcurrentHashMap<>();

    /**
     * Called from mixin when a chunk packet arrives.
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

        // Update statistics
        totalChunksRecorded++;
        rollingSum += dataSize;
        rollingSumSq += (double) dataSize * dataSize;
        rollingAverage = rollingSum / totalChunksRecorded;
        allSizes.add(dataSize);

        // Compute standard deviation
        if (totalChunksRecorded > 1) {
            rollingVariance = (rollingSumSq / totalChunksRecorded)
                - (rollingAverage * rollingAverage);
            rollingStdDev = Math.sqrt(Math.max(0, rollingVariance));
        }
    }

    /**
     * Enhanced version: also accepts section emptiness data from mixin.
     */
    public void onChunkDataDetailed(int chunkX, int chunkZ, int dataSize,
                                     int blockEntityCount, int emptySections,
                                     int totalSections, String biomeHint) {
        onChunkData(chunkX, chunkZ, dataSize, blockEntityCount);

        long key = chunkKey(chunkX, chunkZ);
        ChunkMetrics m = chunkData.get(key);
        if (m != null) {
            m.emptySections = emptySections;
            m.totalSections = totalSections;
            m.emptyRatio = totalSections > 0 ? (double) emptySections / totalSections : 0;
        }

        // Track biome baseline
        if (biomeHint != null && !biomeHint.isEmpty()) {
            biomeBaselines.computeIfAbsent(biomeHint, k -> new BiomeBaseline())
                .addSample(dataSize);
        }
    }

    /**
     * Scan for anomalies — both VOID (stripped) and LARGE (leaked) chunks.
     */
    public void scan() {
        detections.clear();

        if (totalChunksRecorded < MIN_SAMPLES || rollingStdDev <= 0) return;

        List<ChunkMetrics> anomalous = new ArrayList<>();

        for (ChunkMetrics m : chunkData.values()) {
            // Z-score: how many stddevs from mean
            double zScore = (m.dataSize - rollingAverage) / rollingStdDev;
            m.zScore = zScore;

            boolean isVoid = zScore <= VOID_THRESHOLD;      // unusually SMALL
            boolean isLarge = zScore >= LARGE_THRESHOLD;     // unusually LARGE
            boolean entityAnomaly = m.blockEntityCount >= BLOCK_ENTITY_THRESHOLD;
            boolean highEmptyRatio = m.emptyRatio > 0.6 && m.totalSections > 0;

            if (isVoid || isLarge || entityAnomaly || highEmptyRatio) {
                m.anomalyScore = calculateScore(m);
                if (m.anomalyScore >= 15) {
                    anomalous.add(m);
                }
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
        double z = m.zScore;

        // === VOID DETECTION (stripped chunks = base hidden) ===
        if (z <= STRONG_VOID) {
            score += 55;  // very small chunk = heavily stripped
        } else if (z <= VOID_THRESHOLD) {
            score += 30;  // somewhat smaller than normal
        }

        // === LARGE DETECTION (leaked data) ===
        if (z >= LARGE_THRESHOLD * 1.5) {
            score += 45;  // very large = lots of leaked block data
        } else if (z >= LARGE_THRESHOLD) {
            score += 20;
        }

        // === EMPTY SECTION RATIO ===
        if (m.emptyRatio > 0.8 && m.totalSections > 0) {
            score += 25;  // most sections empty = stripped
        } else if (m.emptyRatio > 0.6 && m.totalSections > 0) {
            score += 15;
        }

        // === BLOCK ENTITIES (leaked through anti-ESP) ===
        if (m.blockEntityCount >= 10) {
            score += 35;
        } else if (m.blockEntityCount >= BLOCK_ENTITY_THRESHOLD) {
            score += 15;
        }

        // === COMBINED: void + entities = server stripped blocks but not entities ===
        if (z <= VOID_THRESHOLD && m.blockEntityCount >= BLOCK_ENTITY_THRESHOLD) {
            score += 40;  // jackpot — hidden base with leaked block entities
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

            det.computeFinalLabel();
            result.add(det);
        }

        return result;
    }

    public void resetAll() {
        chunkData.clear();
        detections.clear();
        rollingAverage = 0;
        rollingVariance = 0;
        rollingStdDev = 0;
        rollingSum = 0;
        rollingSumSq = 0;
        totalChunksRecorded = 0;
        allSizes.clear();
        biomeBaselines.clear();
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    // ======= GETTERS =======
    public List<SizeDetection> getDetections() { return detections; }
    public int getTotalDetections() { return detections.size(); }
    public int getTotalChunksRecorded() { return totalChunksRecorded; }
    public double getRollingAverage() { return rollingAverage; }
    public double getRollingStdDev() { return rollingStdDev; }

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
        int emptySections;
        int totalSections;
        double emptyRatio;
        long timestamp;
        double zScore;
        int anomalyScore;
    }

    private static class BiomeBaseline {
        double sum = 0;
        int count = 0;
        double average = 0;

        void addSample(int size) {
            sum += size;
            count++;
            average = sum / count;
        }
    }

    public static class SizeDetection {
        public double centerX, centerZ;
        public int score;
        public int chunkCount;
        public int maxDataSize;
        public int minDataSize = Integer.MAX_VALUE;
        public int totalBlockEntities;
        public double avgZScore;
        public int voidChunks;      // chunks smaller than expected
        public int largeChunks;     // chunks larger than expected
        public String label = "";

        private final List<ChunkMetrics> chunks = new ArrayList<>();

        void addChunk(ChunkMetrics m) {
            chunks.add(m);
            score += m.anomalyScore;
            chunkCount++;
            if (m.dataSize > maxDataSize) maxDataSize = m.dataSize;
            if (m.dataSize < minDataSize) minDataSize = m.dataSize;
            totalBlockEntities += m.blockEntityCount;
            if (m.zScore <= VOID_THRESHOLD) voidChunks++;
            if (m.zScore >= LARGE_THRESHOLD) largeChunks++;
        }

        void computeFinalLabel() {
            if (chunks.isEmpty()) return;
            double sumX = 0, sumZ = 0, sumZ2 = 0;
            for (ChunkMetrics m : chunks) {
                sumX += m.chunkX * 16 + 8;
                sumZ += m.chunkZ * 16 + 8;
                sumZ2 += m.zScore;
            }
            centerX = sumX / chunks.size();
            centerZ = sumZ / chunks.size();
            avgZScore = sumZ2 / chunks.size();

            // Label based on detection type
            if (voidChunks > 0 && totalBlockEntities >= 5) {
                label = "HIDDEN BASE";      // stripped + leaked entities
            } else if (voidChunks >= 3) {
                label = "VOID POCKET";       // large area of stripped chunks
            } else if (voidChunks > 0) {
                label = "STRIPPED";           // some chunks stripped
            } else if (totalBlockEntities >= 10) {
                label = "STORAGE LEAK";      // block entities leaked
            } else if (largeChunks >= 2) {
                label = "DENSE BUILD";       // large chunks clustered
            } else {
                label = "SUS PACKET";
            }
        }
    }
}
