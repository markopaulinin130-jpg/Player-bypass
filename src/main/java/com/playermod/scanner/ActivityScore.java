package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ActivityScore v1.0 — Combined Player Activity Scoring System
 *
 * Like Sus V3's "Grades & Clusters" system:
 * - Combines scores from ALL bypass methods
 * - Groups nearby suspicious chunks into CLUSTERS
 * - Ranks clusters from BEST (most likely base) to WORST
 *
 * Sources combined:
 *   1. LightBypass — sky light data anomalies
 *   2. TallGrassBypass — surface vegetation disturbance
 *   3. AmethystBypass — underground geode modification
 *   4. HeightmapBypass — covered column/shaft detection
 *   5. PacketPlayerFinder — real-time packet flags
 *
 * Each source contributes a weighted score per chunk area.
 * Clusters within 3 chunks of each other merge.
 */
public class ActivityScore {

    private static final ActivityScore INSTANCE = new ActivityScore();
    public static ActivityScore getInstance() { return INSTANCE; }

    private final List<ActivityCluster> clusters = new CopyOnWriteArrayList<>();
    private ActivityCluster bestCluster = null;
    private ActivityCluster worstCluster = null;
    private int totalGrades = 0;

    // Cluster merge distance (in blocks)
    private static final double MERGE_DISTANCE = 48; // ~3 chunks

    // Source weights
    private static final double WEIGHT_LIGHT = 1.5;
    private static final double WEIGHT_AMETHYST = 1.3;
    private static final double WEIGHT_TALLGRASS = 1.0;
    private static final double WEIGHT_HEIGHTMAP = 1.4;
    private static final double WEIGHT_PLAYER = 2.0;
    private static final double WEIGHT_PORTAL = 3.0;
    private static final double WEIGHT_ACTIVITY = 2.5;
    private static final double WEIGHT_SUNFLOWER = 1.2;
    private static final double WEIGHT_SHEEP = 1.1;
    private static final double WEIGHT_LEAVES = 1.8;
    private static final double WEIGHT_CHUNK_SIZE = 2.0;
    private static final double WEIGHT_ENTROPY = 2.2;
    private static final double WEIGHT_TILE_DENSITY = 2.5;

    /**
     * Recalculate all clusters from current scanner data.
     * Call after all scanners have completed their scans.
     */
    public void recalculate() {
        clusters.clear();
        bestCluster = null;
        worstCluster = null;
        totalGrades = 0;

        List<GradePoint> allPoints = new ArrayList<>();

        // Collect grade points from each scanner
        collectLightPoints(allPoints);
        collectAmethystPoints(allPoints);
        collectTallGrassPoints(allPoints);
        collectHeightmapPoints(allPoints);
        collectPlayerFinderPoints(allPoints);
        collectActivityFinderPoints(allPoints);
        collectPortalPoints(allPoints);
        collectSunflowerPoints(allPoints);
        collectSheepPoints(allPoints);
        collectLeavesPoints(allPoints);
        collectChunkSizePoints(allPoints);
        collectEntropyPoints(allPoints);
        collectTileDensityPoints(allPoints);

        totalGrades = allPoints.size();

        if (allPoints.isEmpty()) return;

        // Cluster nearby points together
        List<ActivityCluster> rawClusters = clusterPoints(allPoints);

        // Sort by total score descending
        rawClusters.sort((a, b) -> Integer.compare(b.totalScore, a.totalScore));

        clusters.addAll(rawClusters);

        if (!clusters.isEmpty()) {
            bestCluster = clusters.get(0);
            worstCluster = clusters.get(clusters.size() - 1);
        }
    }

    private void collectLightPoints(List<GradePoint> points) {
        LightBypass light = LightBypass.getInstance();
        if (!light.hasDetections()) return;

        for (var det : light.getDetections()) {
            GradePoint p = new GradePoint();
            p.x = det.centerX;
            p.z = det.centerZ;
            p.score = (int)(det.flaggedSections * 15 * WEIGHT_LIGHT);
            p.source = "LIGHT";
            p.detail = det.flaggedSections + " sections";
            points.add(p);
        }
    }

    private void collectAmethystPoints(List<GradePoint> points) {
        AmethystBypass amethyst = AmethystBypass.getInstance();
        for (var anomaly : amethyst.getAnomalies()) {
            GradePoint p = new GradePoint();
            p.x = anomaly.centerX;
            p.z = anomaly.centerZ;
            p.score = (int)(anomaly.score * WEIGHT_AMETHYST);
            p.source = "AMETHYST";
            p.detail = anomaly.reasons.isEmpty() ? "" : anomaly.reasons.get(0);
            points.add(p);
        }
    }

    private void collectTallGrassPoints(List<GradePoint> points) {
        TallGrassBypass grass = TallGrassBypass.getInstance();
        for (var anomaly : grass.getAnomalies()) {
            if (anomaly.score < 10) continue; // skip weak
            GradePoint p = new GradePoint();
            p.x = anomaly.centerX;
            p.z = anomaly.centerZ;
            p.score = (int)(anomaly.score * WEIGHT_TALLGRASS);
            p.source = "GRASS";
            p.detail = anomaly.holeCount + "h " + anomaly.torchCount + "t";
            points.add(p);
        }
    }

    private void collectPlayerFinderPoints(List<GradePoint> points) {
        PacketPlayerFinder pf = PacketPlayerFinder.getInstance();
        for (var cluster : pf.getClusters()) {
            GradePoint p = new GradePoint();
            p.x = cluster.centerX;
            p.z = cluster.centerZ;
            p.score = (int)(cluster.flagCount * 15 * WEIGHT_PLAYER);
            p.source = "PLAYER";
            p.detail = cluster.getLabel() + " " + cluster.flagCount + " flags";
            points.add(p);
        }
    }

    private void collectActivityFinderPoints(List<GradePoint> points) {
        ActivityFinder af = ActivityFinder.getInstance();
        for (var det : af.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX;
            p.z = det.centerZ;
            p.score = (int)(det.score * WEIGHT_ACTIVITY);
            p.source = "ACTIVITY_FIND";
            p.detail = det.label + " " + det.totalBlocks + "blk";
            points.add(p);
        }
    }

    private void collectPortalPoints(List<GradePoint> points) {
        NetherPortalFinder nf = NetherPortalFinder.getInstance();
        for (var det : nf.getDetections()) {
            GradePoint p = new GradePoint();
            p.x = det.centerX;
            p.z = det.centerZ;
            p.score = (int)(det.score * WEIGHT_PORTAL);
            p.source = "PORTAL";
            p.detail = det.label + " " + det.obsidianCount + "obs";
            if (det.portalCount > 0) p.detail += " " + det.portalCount + "ptl";
            points.add(p);
        }
    }

    private void collectSunflowerPoints(List<GradePoint> points) {
        SunflowerBypass sf = SunflowerBypass.getInstance();
        for (var det : sf.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX;
            p.z = det.centerZ;
            p.score = (int)(det.score * WEIGHT_SUNFLOWER);
            p.source = "SUNFLOWER";
            p.detail = det.label + " " + det.sunflowerCount + "sf";
            points.add(p);
        }
    }

    private void collectSheepPoints(List<GradePoint> points) {
        SheepBypass sh = SheepBypass.getInstance();
        for (var det : sh.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX;
            p.z = det.centerZ;
            p.score = (int)(det.score * WEIGHT_SHEEP);
            p.source = "SHEEP";
            p.detail = det.label + " " + det.sheepCount + "sheep";
            points.add(p);
        }
    }

    private void collectLeavesPoints(List<GradePoint> points) {
        LeavesBypass lv = LeavesBypass.getInstance();
        for (var det : lv.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX;
            p.z = det.centerZ;
            p.score = (int)(det.score * WEIGHT_LEAVES);
            p.source = "LEAVES";
            p.detail = det.label + " " + det.persistentCount + "pst";
            points.add(p);
        }
    }

    private void collectChunkSizePoints(List<GradePoint> points) {
        ChunkPacketSizeBypass cs = ChunkPacketSizeBypass.getInstance();
        for (var det : cs.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX;
            p.z = det.centerZ;
            p.score = (int)(det.score * WEIGHT_CHUNK_SIZE);
            p.source = "PACKET_SIZE";
            p.detail = det.label + " " + det.chunkCount + "ch " + String.format("%.1f", det.avgSizeRatio) + "x";
            points.add(p);
        }
    }

    private void collectEntropyPoints(List<GradePoint> points) {
        BlockPaletteEntropyBypass ep = BlockPaletteEntropyBypass.getInstance();
        for (var det : ep.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX;
            p.z = det.centerZ;
            p.score = (int)(det.score * WEIGHT_ENTROPY);
            p.source = "ENTROPY";
            p.detail = det.label + " " + det.maxUniqueBlocks + "types " + det.totalNonNaturalBlocks + "blk";
            points.add(p);
        }
    }

    private void collectTileDensityPoints(List<GradePoint> points) {
        BlockEntityDensityBypass td = BlockEntityDensityBypass.getInstance();
        for (var det : td.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX;
            p.z = det.centerZ;
            p.score = (int)(det.score * WEIGHT_TILE_DENSITY);
            p.source = "TILE_DENSITY";
            p.detail = det.label + " " + det.totalBlockEntities + "tiles " + det.totalHighValue + "hv";
            points.add(p);
        }
    }

    private void collectHeightmapPoints(List<GradePoint> points) {
        HeightmapBypass hmap = HeightmapBypass.getInstance();
        for (var anomaly : hmap.getAnomalies()) {
            GradePoint p = new GradePoint();
            p.x = anomaly.centerX;
            p.z = anomaly.centerZ;
            p.score = (int)(anomaly.score * WEIGHT_HEIGHTMAP);
            p.source = "HEIGHTMAP";
            p.detail = anomaly.type + " (" + anomaly.coveredColumns + " cols)";
            points.add(p);
        }
    }

    /**
     * Cluster nearby grade points into ActivityClusters.
     * Points within MERGE_DISTANCE blocks merge.
     */
    private List<ActivityCluster> clusterPoints(List<GradePoint> points) {
        List<ActivityCluster> result = new ArrayList<>();
        boolean[] merged = new boolean[points.size()];

        for (int i = 0; i < points.size(); i++) {
            if (merged[i]) continue;

            ActivityCluster cluster = new ActivityCluster();
            GradePoint seed = points.get(i);
            cluster.addPoint(seed);
            merged[i] = true;

            // Find all points near this cluster
            boolean changed = true;
            while (changed) {
                changed = false;
                for (int j = i + 1; j < points.size(); j++) {
                    if (merged[j]) continue;
                    GradePoint candidate = points.get(j);
                    if (cluster.distanceTo(candidate.x, candidate.z) <= MERGE_DISTANCE) {
                        cluster.addPoint(candidate);
                        merged[j] = true;
                        changed = true;
                    }
                }
            }

            cluster.computeFinal();
            result.add(cluster);
        }

        return result;
    }

    public void resetAll() {
        clusters.clear();
        bestCluster = null;
        worstCluster = null;
        totalGrades = 0;
    }

    // ======= GETTERS =======
    public List<ActivityCluster> getClusters() { return clusters; }
    public ActivityCluster getBestCluster() { return bestCluster; }
    public ActivityCluster getWorstCluster() { return worstCluster; }
    public int getTotalGrades() { return totalGrades; }
    public int getClusterCount() { return clusters.size(); }

    // ======= DATA CLASSES =======

    private static class GradePoint {
        double x, z;
        int score;
        String source; // LIGHT, AMETHYST, GRASS, HEIGHTMAP, PLAYER
        String detail;
    }

    public static class ActivityCluster {
        public double centerX, centerZ;
        public int totalScore;
        public int gradeCount; // number of grade points in cluster
        public int sourceCount; // number of different sources
        public Set<String> sources = new HashSet<>();
        public List<String> details = new ArrayList<>();

        // Track all points for centroid calculation
        private final List<GradePoint> points = new ArrayList<>();

        void addPoint(GradePoint p) {
            points.add(p);
            totalScore += p.score;
            gradeCount++;
            sources.add(p.source);
            if (p.detail != null && !p.detail.isEmpty()) {
                details.add(p.source + ":" + p.detail);
            }
        }

        void computeFinal() {
            if (points.isEmpty()) return;
            // Calculate centroid
            double sumX = 0, sumZ = 0;
            for (GradePoint p : points) {
                sumX += p.x;
                sumZ += p.z;
            }
            centerX = sumX / points.size();
            centerZ = sumZ / points.size();
            sourceCount = sources.size();
        }

        double distanceTo(double x, double z) {
            if (points.isEmpty()) return Double.MAX_VALUE;
            // Distance to nearest point in cluster
            double minDist = Double.MAX_VALUE;
            for (GradePoint p : points) {
                double dx = p.x - x, dz = p.z - z;
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist < minDist) minDist = dist;
            }
            return minDist;
        }

        public String getLabel() {
            if (sourceCount >= 3) return "MULTI-DETECT";
            if (sources.contains("TILE_DENSITY")) return "STORAGE BASE";
            if (sources.contains("PORTAL")) return "PORTAL BASE";
            if (sources.contains("ENTROPY")) return "BUILT AREA";
            if (sources.contains("PACKET_SIZE")) return "HEAVY CHUNK";
            if (sources.contains("ACTIVITY_FIND")) return "ACTIVITY BASE";
            if (sources.contains("PLAYER")) return "PLAYER FOUND";
            if (sources.contains("LIGHT")) return "LIGHT BASE";
            if (sources.contains("AMETHYST")) return "GEODE BASE";
            if (sources.contains("HEIGHTMAP")) return "COVERED BASE";
            if (sources.contains("LEAVES")) return "LEAF BASE";
            if (sources.contains("SUNFLOWER")) return "SUNFLOWER BASE";
            if (sources.contains("SHEEP")) return "SHEEP FARM";
            if (sources.contains("GRASS")) return "SURFACE";
            return "ACTIVITY";
        }

        public int getRank() {
            // Higher score + more sources = better rank
            return totalScore + (sourceCount * 20);
        }
    }
}
