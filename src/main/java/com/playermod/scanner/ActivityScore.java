package com.playermod.scanner;

import java.util.*;
import java.util.Arrays;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ActivityScore v2.0 — v44 Full Upgrade
 *
 * Changes from v1.0:
 *   1. SMART SCORING — TallGrass weight halved (too many false positives),
 *      BlockEntity/Entropy/ChunkSize weights boosted, multi-source bonus
 *   2. MULTI-CHUNK CLUSTERING — 3+ adjacent chunks = CONFIRMED flag
 *   3. DISTANCE SORTING — nearest clusters shown first
 *   4. PINPOINT Y — estimated depth of base from detection data
 *   5. RAID FILTER — skip raided chunks in ALL scanners via shared RaidDetector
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

    // === SMART SCORING: v44 rebalanced weights ===
    // High-confidence (packet/structural) = HIGH weight
    private static final double WEIGHT_TILE_DENSITY = 3.0;  // was 2.5 — most reliable
    private static final double WEIGHT_ENTROPY = 2.8;       // was 2.2 — very reliable
    private static final double WEIGHT_CHUNK_SIZE = 2.5;    // was 2.0 — packet-based, hard to fake
    private static final double WEIGHT_PORTAL = 3.0;        // unchanged — portals = player activity
    private static final double WEIGHT_ACTIVITY = 2.5;      // unchanged
    private static final double WEIGHT_PLAYER = 2.0;        // unchanged
    private static final double WEIGHT_LEAVES = 2.0;        // was 1.8 — persistent leaves = definite
    private static final double WEIGHT_LIGHT = 1.5;         // unchanged
    private static final double WEIGHT_HEIGHTMAP = 1.4;     // unchanged
    private static final double WEIGHT_AMETHYST = 1.3;      // unchanged
    // Medium-confidence (surface scan) = LOWER weight
    private static final double WEIGHT_SUNFLOWER = 1.0;     // was 1.2
    private static final double WEIGHT_SHEEP = 0.8;         // was 1.1
    // LOW-confidence (too many false positives) = MINIMAL
    private static final double WEIGHT_TALLGRASS = 0.15;    // was 0.5 — CRUSHED, 99% false positive rate
    private static final double WEIGHT_HEIGHTMAP_SHAFT = 0.3; // shafts are usually natural caves
    // MOB ID — medium confidence (farms = definite player activity)
    private static final double WEIGHT_MOB_ID = 2.2;        // bred mobs = clear player sign
    // v47 — unique bypass weights
    private static final double WEIGHT_PARTICLE = 2.5;      // particle leaks = unpatchable
    private static final double WEIGHT_TIMING = 2.0;        // timing side-channel
    private static final double WEIGHT_SOUND_PATTERN = 2.3; // sound patterns = definite builds
    // v48 — UNPATCHABLE bypass weights (server infrastructure exploits)
    private static final double WEIGHT_KEEPALIVE = 3.0;     // keepalive latency = CANNOT be hidden
    private static final double WEIGHT_BLOCK_UPDATE = 2.8;  // block update leak = anti-freecam gap
    private static final double WEIGHT_GAME_TICK = 3.2;     // game tick rate = FUNDAMENTAL server metric
    // v48.1 — PLAYER-FOCUSED bypass weights
    private static final double WEIGHT_ENTITY_GAP = 3.5;    // entity ID gaps = DEFINITE hidden entities
    private static final double WEIGHT_STATIONARY_CHUNK = 3.8; // stationary chunk loads = PLAYER NEARBY
    private static final double WEIGHT_TABLIST = 2.5;       // ping correlation = same server region
    // v49 — NEW bypass weights
    private static final double WEIGHT_PACKET_RATE = 3.0;   // packet rate spike = server processing more nearby
    private static final double WEIGHT_CHUNK_REMASK = 4.0;  // chunk re-masking = DEFINITE player movement
    private static final double WEIGHT_SERVER_RESPONSE = 2.8; // server response time = load from players

    // v50 — SEED SUS CHUNK weight
    private static final double WEIGHT_SEED_SUS_CHUNK = 4.5; // player-placed blocks = DEFINITE base

    // Multi-source bonus multiplier
    private static final double MULTI_SOURCE_BONUS = 1.3; // 30% boost when 3+ sources agree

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

        // Collect grade points from each scanner — with RAID FILTER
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
        collectMobIdPoints(allPoints);
        collectParticleLeakPoints(allPoints);
        collectTimingPoints(allPoints);
        collectSoundPatternPoints(allPoints);
        collectKeepAlivePoints(allPoints);
        collectBlockUpdatePoints(allPoints);
        collectGameTickPoints(allPoints);
        collectEntityGapPoints(allPoints);
        collectStationaryChunkPoints(allPoints);
        collectTablistPoints(allPoints);
        collectPacketRatePoints(allPoints);
        collectChunkRemaskPoints(allPoints);
        collectServerResponsePoints(allPoints);
        collectSeedSusChunkPoints(allPoints);

        totalGrades = allPoints.size();

        if (allPoints.isEmpty()) return;

        // Cluster nearby points together
        List<ActivityCluster> rawClusters = clusterPoints(allPoints);

        // === v45: STRICT CONFIRMATION LOGIC ===
        // High-confidence sources that actually indicate a base
        Set<String> HIGH_CONF = new HashSet<>(Arrays.asList(
            "TILE_DENSITY", "ENTROPY", "PACKET_SIZE", "PORTAL",
            "ACTIVITY_FIND", "PLAYER", "LEAVES", "MOB_ID",
            "PARTICLE", "TIMING", "SOUND_PATTERN",
            "KEEPALIVE", "BLOCK_UPDATE", "GAME_TICK",
            "ENTITY_GAP", "STATIONARY_CHUNK", "TABLIST",
            "PACKET_RATE", "CHUNK_REMASK", "SERVER_RESPONSE"
        ));
        // Low-confidence sources (surface/natural terrain)
        // "GRASS", "HEIGHTMAP", "SUNFLOWER", "SHEEP", "AMETHYST", "LIGHT"

        for (ActivityCluster cluster : rawClusters) {
            // Count unique chunks
            Set<Long> uniqueChunks = new HashSet<>();
            for (GradePoint p : cluster.points) {
                int cx = (int) Math.floor(p.x) >> 4;
                int cz = (int) Math.floor(p.z) >> 4;
                uniqueChunks.add(((long) cx << 32) | (cz & 0xFFFFFFFFL));
            }
            cluster.chunkCount = uniqueChunks.size();

            // Count HIGH-confidence sources in this cluster
            int highConfCount = 0;
            for (String src : cluster.sources) {
                if (HIGH_CONF.contains(src)) highConfCount++;
            }
            cluster.highConfSources = highConfCount;

            // Multi-source bonus: 3+ different HIGH-CONF sources = 30% boost
            if (highConfCount >= 3) {
                cluster.totalScore = (int)(cluster.totalScore * MULTI_SOURCE_BONUS);
            }

            // CONFIRMED requires BOTH: 3+ chunks AND 2+ high-confidence sources
            if (cluster.chunkCount >= 3 && highConfCount >= 2) {
                cluster.confirmed = true;
                cluster.totalScore = (int)(cluster.totalScore * 1.5);
            }
            // Weak clusters with ONLY low-conf sources get PENALIZED
            else if (highConfCount == 0 && cluster.sourceCount <= 2) {
                cluster.totalScore = (int)(cluster.totalScore * 0.4); // 60% penalty
            }
        }

        // Sort by total score descending
        rawClusters.sort((a, b) -> Integer.compare(b.totalScore, a.totalScore));

        clusters.addAll(rawClusters);

        if (!clusters.isEmpty()) {
            bestCluster = clusters.get(0);
            worstCluster = clusters.get(clusters.size() - 1);
        }
    }

    /**
     * Get clusters sorted by distance to player (nearest first).
     */
    public List<ActivityCluster> getClustersByDistance(double playerX, double playerZ) {
        List<ActivityCluster> sorted = new ArrayList<>(clusters);
        sorted.sort((a, b) -> {
            double da = a.getPinDistance(playerX, playerZ);
            double db = b.getPinDistance(playerX, playerZ);
            return Double.compare(da, db);
        });
        return sorted;
    }

    // === RAID-FILTERED COLLECTORS ===

    private boolean isChunkRaided(double x, double z) {
        int cx = (int) Math.floor(x) >> 4;
        int cz = (int) Math.floor(z) >> 4;
        return RaidDetector.isRaided(cx, cz);
    }

    private void collectLightPoints(List<GradePoint> points) {
        LightBypass light = LightBypass.getInstance();
        if (!light.hasDetections()) return;
        for (var det : light.getDetections()) {
            if (isChunkRaided(det.centerX, det.centerZ)) continue; // RAID FILTER
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = 40; // underground estimate
            p.score = (int)(det.flaggedSections * 15 * WEIGHT_LIGHT);
            p.source = "LIGHT"; p.detail = det.flaggedSections + " sections";
            points.add(p);
        }
    }

    private void collectAmethystPoints(List<GradePoint> points) {
        AmethystBypass amethyst = AmethystBypass.getInstance();
        for (var anomaly : amethyst.getAnomalies()) {
            if (isChunkRaided(anomaly.centerX, anomaly.centerZ)) continue; // RAID FILTER
            GradePoint p = new GradePoint();
            p.x = anomaly.centerX; p.z = anomaly.centerZ; p.y = 20; // geodes deep
            p.score = (int)(anomaly.score * WEIGHT_AMETHYST);
            p.source = "AMETHYST"; p.detail = anomaly.reasons.isEmpty() ? "" : anomaly.reasons.get(0);
            points.add(p);
        }
    }

    private void collectTallGrassPoints(List<GradePoint> points) {
        TallGrassBypass grass = TallGrassBypass.getInstance();
        for (var anomaly : grass.getAnomalies()) {
            // v45: MUCH stricter — need holes AND torches to count, not just missing grass
            if (anomaly.score < 50) continue; // raised from 15 to 50
            if (anomaly.holeCount < 3 && anomaly.torchCount < 1) continue; // need actual player signs
            if (isChunkRaided(anomaly.centerX, anomaly.centerZ)) continue;
            GradePoint p = new GradePoint();
            p.x = anomaly.centerX; p.z = anomaly.centerZ; p.y = 60;
            p.score = (int)(anomaly.score * WEIGHT_TALLGRASS);
            p.source = "GRASS"; p.detail = anomaly.holeCount + "h " + anomaly.torchCount + "t";
            points.add(p);
        }
    }

    private void collectPlayerFinderPoints(List<GradePoint> points) {
        PacketPlayerFinder pf = PacketPlayerFinder.getInstance();
        for (var cluster : pf.getClusters()) {
            GradePoint p = new GradePoint();
            p.x = cluster.centerX; p.z = cluster.centerZ; p.y = cluster.centerY;
            p.score = (int)(cluster.flagCount * 15 * WEIGHT_PLAYER);
            p.source = "PLAYER"; p.detail = cluster.getLabel() + " " + cluster.flagCount + " flags";
            points.add(p);
        }
    }

    private void collectActivityFinderPoints(List<GradePoint> points) {
        ActivityFinder af = ActivityFinder.getInstance();
        for (var det : af.getDetections()) {
            if (det.score < 10) continue;
            // ActivityFinder already has its own raid filter, no double-check needed
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_ACTIVITY);
            p.source = "ACTIVITY_FIND"; p.detail = det.label + " " + det.totalBlocks + "blk";
            points.add(p);
        }
    }

    private void collectPortalPoints(List<GradePoint> points) {
        NetherPortalFinder nf = NetherPortalFinder.getInstance();
        for (var det : nf.getDetections()) {
            if (isChunkRaided(det.centerX, det.centerZ)) continue; // RAID FILTER
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_PORTAL);
            p.source = "PORTAL"; p.detail = det.label + " " + det.obsidianCount + "obs";
            if (det.portalCount > 0) p.detail += " " + det.portalCount + "ptl";
            points.add(p);
        }
    }

    private void collectSunflowerPoints(List<GradePoint> points) {
        SunflowerBypass sf = SunflowerBypass.getInstance();
        for (var det : sf.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue; // RAID FILTER
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_SUNFLOWER);
            p.source = "SUNFLOWER"; p.detail = det.label + " " + det.sunflowerCount + "sf";
            points.add(p);
        }
    }

    private void collectSheepPoints(List<GradePoint> points) {
        SheepBypass sh = SheepBypass.getInstance();
        for (var det : sh.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue; // RAID FILTER
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_SHEEP);
            p.source = "SHEEP"; p.detail = det.label + " " + det.sheepCount + "sheep";
            points.add(p);
        }
    }

    private void collectLeavesPoints(List<GradePoint> points) {
        LeavesBypass lv = LeavesBypass.getInstance();
        for (var det : lv.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue; // RAID FILTER
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_LEAVES);
            p.source = "LEAVES"; p.detail = det.label + " " + det.persistentCount + "pst";
            points.add(p);
        }
    }

    private void collectChunkSizePoints(List<GradePoint> points) {
        ChunkPacketSizeBypass cs = ChunkPacketSizeBypass.getInstance();
        for (var det : cs.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue; // RAID FILTER
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = 30; // deep underground
            p.score = (int)(det.score * WEIGHT_CHUNK_SIZE);
            p.source = "PACKET_SIZE"; p.detail = det.label + " " + det.chunkCount + "ch z=" + String.format("%.1f", det.avgZScore);
            points.add(p);
        }
    }

    private void collectEntropyPoints(List<GradePoint> points) {
        BlockPaletteEntropyBypass ep = BlockPaletteEntropyBypass.getInstance();
        for (var det : ep.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue; // RAID FILTER
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_ENTROPY);
            p.source = "ENTROPY"; p.detail = det.label + " " + det.maxUniqueBlocks + "types " + det.totalNonNaturalBlocks + "blk";
            points.add(p);
        }
    }

    private void collectTileDensityPoints(List<GradePoint> points) {
        BlockEntityDensityBypass td = BlockEntityDensityBypass.getInstance();
        for (var det : td.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue; // RAID FILTER
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_TILE_DENSITY);
            p.source = "TILE_DENSITY"; p.detail = det.label + " " + det.totalBlockEntities + "tiles " + det.totalHighValue + "hv";
            points.add(p);
        }
    }

    private void collectHeightmapPoints(List<GradePoint> points) {
        HeightmapBypass hmap = HeightmapBypass.getInstance();
        for (var anomaly : hmap.getAnomalies()) {
            if (isChunkRaided(anomaly.centerX, anomaly.centerZ)) continue;
            // v45: Filter natural cave shafts — need 40%+ covered columns to count
            if (anomaly.coveredColumns < 100) continue; // 256 total columns, need ~40%
            // Shafts (narrow openings) get reduced weight
            double weight = WEIGHT_HEIGHTMAP;
            if (anomaly.type != null && anomaly.type.contains("SHAFT")) {
                weight = WEIGHT_HEIGHTMAP_SHAFT; // natural caves often show as shafts
                if (anomaly.coveredColumns < 150) continue; // shafts need even more coverage
            }
            GradePoint p = new GradePoint();
            p.x = anomaly.centerX; p.z = anomaly.centerZ; p.y = 50;
            p.score = (int)(anomaly.score * weight);
            p.source = "HEIGHTMAP"; p.detail = anomaly.type + " (" + anomaly.coveredColumns + " cols)";
            points.add(p);
        }
    }

    private void collectMobIdPoints(List<GradePoint> points) {
        MobIdBypass mobId = MobIdBypass.getInstance();
        for (var det : mobId.getDetections()) {
            if (det.type == MobIdBypass.DetectionType.DENSITY) {
                if (isChunkRaided(det.centerX, det.centerZ)) continue;
            }
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = (int) det.centerY;
            p.score = (int)(det.score * WEIGHT_MOB_ID);
            p.source = "MOB_ID";
            p.detail = det.label + " " + det.detail;
            points.add(p);
        }
    }

    // === v47 NEW COLLECTORS ===

    private void collectParticleLeakPoints(List<GradePoint> points) {
        ParticleLeakBypass pl = ParticleLeakBypass.getInstance();
        for (var det : pl.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_PARTICLE);
            p.source = "PARTICLE"; p.detail = det.label + " " + det.particleCount + "ptcl";
            points.add(p);
        }
    }

    private void collectTimingPoints(List<GradePoint> points) {
        ChunkLoadTimingBypass ct = ChunkLoadTimingBypass.getInstance();
        for (var det : ct.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_TIMING);
            p.source = "TIMING"; p.detail = det.label + " z=" + String.format("%.1f", det.zScore);
            points.add(p);
        }
    }

    private void collectSoundPatternPoints(List<GradePoint> points) {
        SoundPatternBypass sp = SoundPatternBypass.getInstance();
        for (var det : sp.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_SOUND_PATTERN);
            p.source = "SOUND_PATTERN"; p.detail = det.label + " " + det.soundCount + "snd";
            points.add(p);
        }
    }

    // === v48 NEW COLLECTORS — UNPATCHABLE ===

    private void collectKeepAlivePoints(List<GradePoint> points) {
        KeepAliveLatencyBypass ka = KeepAliveLatencyBypass.getInstance();
        for (var det : ka.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_KEEPALIVE);
            p.source = "KEEPALIVE"; p.detail = det.label + " " + String.format("%.0fms z=%.1f", det.avgRttMs, det.zScore);
            points.add(p);
        }
    }

    private void collectBlockUpdatePoints(List<GradePoint> points) {
        BlockUpdateLeakBypass bu = BlockUpdateLeakBypass.getInstance();
        for (var det : bu.getDetections()) {
            if (det.score < 10) continue;
            if (isChunkRaided(det.centerX, det.centerZ)) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_BLOCK_UPDATE);
            p.source = "BLOCK_UPDATE"; p.detail = det.label + " " + det.updateCount + "upd";
            points.add(p);
        }
    }

    private void collectGameTickPoints(List<GradePoint> points) {
        GameTickBypass gt = GameTickBypass.getInstance();
        for (var det : gt.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_GAME_TICK);
            p.source = "GAME_TICK"; p.detail = det.label + " " + String.format("%.0fms z=%.1f", det.avgIntervalMs, det.zScore);
            points.add(p);
        }
    }

    // === v48.1 PLAYER-FOCUSED COLLECTORS ===

    private void collectEntityGapPoints(List<GradePoint> points) {
        EntityIdGapBypass eg = EntityIdGapBypass.getInstance();
        for (var det : eg.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_ENTITY_GAP);
            p.source = "ENTITY_GAP"; p.detail = det.label + " " + det.gapCount + "gaps max=" + det.maxGap;
            points.add(p);
        }
    }

    private void collectStationaryChunkPoints(List<GradePoint> points) {
        StationaryChunkBypass sc = StationaryChunkBypass.getInstance();
        for (var det : sc.getDetections()) {
            if (det.score < 10) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_STATIONARY_CHUNK);
            p.source = "STATIONARY_CHUNK"; p.detail = det.label + " " + det.chunkCount + "ch " + det.direction;
            points.add(p);
        }
    }

    private void collectTablistPoints(List<GradePoint> points) {
        TablistBypass tb = TablistBypass.getInstance();
        for (var det : tb.getDetections()) {
            if (det.score < 20) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_TABLIST);
            p.source = "TABLIST"; p.detail = det.label + " " + det.playerName + " r=" + String.format("%.2f", det.correlation);
            points.add(p);
        }
    }

    private void collectPacketRatePoints(List<GradePoint> points) {
        PacketRateBypass pr = PacketRateBypass.getInstance();
        for (var det : pr.getDetections()) {
            if (det.score < 20) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_PACKET_RATE);
            p.source = "PACKET_RATE"; p.detail = det.label + " z=" + String.format("%.1f", det.zScore);
            points.add(p);
        }
    }

    private void collectChunkRemaskPoints(List<GradePoint> points) {
        ChunkRemaskBypass cr = ChunkRemaskBypass.getInstance();
        for (var det : cr.getDetections()) {
            if (det.score < 20) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_CHUNK_REMASK);
            p.source = "CHUNK_REMASK"; p.detail = det.label + " " + det.direction + " " + det.remaskCount + "x";
            points.add(p);
        }
    }

    private void collectServerResponsePoints(List<GradePoint> points) {
        ServerResponseBypass sr = ServerResponseBypass.getInstance();
        for (var det : sr.getDetections()) {
            if (det.score < 20) continue;
            GradePoint p = new GradePoint();
            p.x = det.centerX; p.z = det.centerZ; p.y = det.centerY;
            p.score = (int)(det.score * WEIGHT_SERVER_RESPONSE);
            p.source = "SERVER_RESPONSE"; p.detail = det.label + " rtt=" + String.format("%.1f", det.regionRtt) + "ms";
            points.add(p);
        }
    }

    private void collectSeedSusChunkPoints(List<GradePoint> points) {
        SeedSusChunkBypass ssc = SeedSusChunkBypass.getInstance();
        for (var entry : ssc.getSusChunks().entrySet()) {
            var chunk = entry.getValue();
            if (chunk.score < 80) continue; // v51: strict — only confirmed bases
            GradePoint p = new GradePoint();
            p.x = chunk.getBlockX(); p.z = chunk.getBlockZ(); p.y = 64;
            p.score = (int)(chunk.score * WEIGHT_SEED_SUS_CHUNK);
            p.source = "SEED_SUS_CHUNK"; p.detail = chunk.getLabel() + " " + chunk.topBlock + "x" + chunk.topBlockCount;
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

    static class GradePoint {
        double x, z, y; // y = estimated depth
        int score;
        String source;
        String detail;
    }

    public static class ActivityCluster {
        public double centerX, centerZ;
        public int totalScore;
        public int gradeCount;
        public int sourceCount;
        public Set<String> sources = new HashSet<>();
        public List<String> details = new ArrayList<>();

        // PINPOINT — precise weighted coordinates + Y depth
        public double pinX, pinZ, pinY; // pinY = estimated base depth
        public int confidence; // 0-100

        // MULTI-CHUNK
        public int chunkCount = 1;
        public boolean confirmed = false; // 3+ chunks + 2+ high-conf sources
        public int highConfSources = 0;   // count of high-confidence source types

        // Track all points
        final List<GradePoint> points = new ArrayList<>();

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
            // Simple centroid
            double sumX = 0, sumZ = 0;
            for (GradePoint p : points) { sumX += p.x; sumZ += p.z; }
            centerX = sumX / points.size();
            centerZ = sumZ / points.size();
            sourceCount = sources.size();

            // PINPOINT: score-weighted centroid (higher score = more influence)
            double wSum = 0, wX = 0, wZ = 0, wY = 0;
            for (GradePoint p : points) {
                double w = (double) p.score * p.score; // square for precision
                wX += p.x * w;
                wZ += p.z * w;
                wY += p.y * w;
                wSum += w;
            }
            if (wSum > 0) {
                pinX = wX / wSum;
                pinZ = wZ / wSum;
                pinY = wY / wSum; // estimated Y depth
            } else {
                pinX = centerX;
                pinZ = centerZ;
                pinY = 40; // default underground estimate
            }

            // Confidence calculation — v44 upgraded
            double spread = 0;
            for (GradePoint p : points) {
                double dx = p.x - pinX, dz = p.z - pinZ;
                spread += Math.sqrt(dx * dx + dz * dz);
            }
            spread = points.size() > 1 ? spread / points.size() : 0;
            int spreadBonus = spread < 16 ? 30 : spread < 32 ? 20 : spread < 64 ? 10 : 0;

            // Base confidence
            int conf = sourceCount * 18 + Math.min(40, totalScore / 5) + spreadBonus;
            // Multi-chunk bonus
            if (chunkCount >= 3) conf += 15;
            else if (chunkCount >= 2) conf += 8;
            // Confirmed bonus
            if (confirmed) conf += 10;

            confidence = Math.min(100, conf);
        }

        double distanceTo(double x, double z) {
            if (points.isEmpty()) return Double.MAX_VALUE;
            double minDist = Double.MAX_VALUE;
            for (GradePoint p : points) {
                double dx = p.x - x, dz = p.z - z;
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist < minDist) minDist = dist;
            }
            return minDist;
        }

        public String getCompass(double playerX, double playerZ) {
            double dx = pinX - playerX;
            double dz = pinZ - playerZ;
            double angle = Math.toDegrees(Math.atan2(dx, -dz));
            if (angle < 0) angle += 360;
            if (angle < 22.5 || angle >= 337.5) return "N";
            if (angle < 67.5) return "NE";
            if (angle < 112.5) return "E";
            if (angle < 157.5) return "SE";
            if (angle < 202.5) return "S";
            if (angle < 247.5) return "SW";
            if (angle < 292.5) return "W";
            return "NW";
        }

        /**
         * Get animated compass arrow that ROTATES with player yaw.
         * Returns unicode arrow pointing toward the base relative to player facing.
         */
        public String getRotatingArrow(double playerX, double playerZ, float playerYaw) {
            double dx = pinX - playerX;
            double dz = pinZ - playerZ;
            // World bearing to target
            double worldAngle = Math.toDegrees(Math.atan2(dx, -dz));
            if (worldAngle < 0) worldAngle += 360;
            // Relative to player facing
            double relAngle = worldAngle - playerYaw;
            while (relAngle < 0) relAngle += 360;
            while (relAngle >= 360) relAngle -= 360;

            // 8-direction arrow
            if (relAngle < 22.5 || relAngle >= 337.5) return "\u2191"; // ahead
            if (relAngle < 67.5) return "\u2197"; // front-right
            if (relAngle < 112.5) return "\u2192"; // right
            if (relAngle < 157.5) return "\u2198"; // back-right
            if (relAngle < 202.5) return "\u2193"; // behind
            if (relAngle < 247.5) return "\u2199"; // back-left
            if (relAngle < 292.5) return "\u2190"; // left
            return "\u2196"; // front-left
        }

        public int getBearing(double playerX, double playerZ) {
            double dx = pinX - playerX;
            double dz = pinZ - playerZ;
            double angle = Math.toDegrees(Math.atan2(dx, -dz));
            if (angle < 0) angle += 360;
            return (int) angle;
        }

        public double getPinDistance(double playerX, double playerZ) {
            double dx = pinX - playerX;
            double dz = pinZ - playerZ;
            return Math.sqrt(dx * dx + dz * dz);
        }

        /**
         * Get narrowing radius indicator.
         * Returns how "close" you are to the base, from FAR to HERE.
         */
        public String getNarrowingRadius(double playerX, double playerZ) {
            double dist = getPinDistance(playerX, playerZ);
            if (dist > 500) return "\u25CB\u25CB\u25CB\u25CB"; // ○○○○ FAR
            if (dist > 200) return "\u25CF\u25CB\u25CB\u25CB"; // ●○○○
            if (dist > 100) return "\u25CF\u25CF\u25CB\u25CB"; // ●●○○
            if (dist > 50)  return "\u25CF\u25CF\u25CF\u25CB"; // ●●●○
            return "\u25CF\u25CF\u25CF\u25CF"; // ●●●● HERE
        }

        public String getLabel() {
            if (confirmed) return "CONFIRMED";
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
            if (sources.contains("PARTICLE")) return "PARTICLE LEAK";
            if (sources.contains("TIMING")) return "HEAVY CHUNK";
            if (sources.contains("SOUND_PATTERN")) return "SOUND PATTERN";
            if (sources.contains("KEEPALIVE")) return "SERVER LAG";
            if (sources.contains("BLOCK_UPDATE")) return "BLOCK LEAK";
            if (sources.contains("GAME_TICK")) return "TPS DROP";
            if (sources.contains("ENTITY_GAP")) return "HIDDEN PLAYER";
            if (sources.contains("STATIONARY_CHUNK")) return "PLAYER NEARBY";
            if (sources.contains("TABLIST")) return "PING MATCH";
            if (sources.contains("CHUNK_REMASK")) return "REMASK ZONE";
            if (sources.contains("PACKET_RATE")) return "TRAFFIC SPIKE";
            if (sources.contains("SERVER_RESPONSE")) return "LOAD ZONE";
            if (sources.contains("GRASS")) return "SURFACE";
            return "ACTIVITY";
        }

        public int getRank() {
            return totalScore + (sourceCount * 20) + (confirmed ? 100 : 0);
        }
    }
}
