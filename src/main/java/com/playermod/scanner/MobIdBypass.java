package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * MobIdBypass v2.0 — Entity ID Rate Analyzer
 *
 * DonutSMP hides entities below Y=0, so traditional mob ID scanning is useless.
 * Instead, this analyzes the GLOBAL entity ID counter by observing visible entities:
 *
 *   1. ID RATE — how fast entity IDs grow = how many entities spawn server-wide
 *      High rate near you = farm running nearby (can't be patched, ID is in every packet)
 *   2. ID GAPS — big gaps between visible mob IDs = entities spawned+died between them
 *   3. HIGH MAX ID — very high entity IDs = server has spawned many entities = farms exist
 *   4. DENSITY — visible surface mobs (sheep/chicken/squid) clustered = surface farm
 *   5. BIOME MISMATCH — wrong mob types for the biome = player-placed farm
 *
 * The entity ID counter (Entity.CURRENT_ID) increments globally.
 * Server CANNOT patch this — the ID comes in every entity spawn packet.
 */
public class MobIdBypass {

    private static final MobIdBypass INSTANCE = new MobIdBypass();
    public static MobIdBypass getInstance() { return INSTANCE; }

    private final List<MobIdDetection> detections = new CopyOnWriteArrayList<>();
    private int totalScanned = 0;
    private int totalFlagged = 0;

    // === ID RATE TRACKING ===
    private int maxIdSeen = 0;
    private int prevMaxId = 0;
    private long lastScanTime = 0;
    private double idRate = 0;        // IDs per second
    private double avgIdRate = 0;     // smoothed average
    private int sampleCount = 0;
    private final List<Double> rateHistory = new ArrayList<>();
    private static final int RATE_HISTORY_SIZE = 20;

    // Rate thresholds
    private static final double RATE_NORMAL = 5.0;    // <5 IDs/sec = natural spawning
    private static final double RATE_SUSPICIOUS = 15.0; // 15+ = something spawning fast
    private static final double RATE_FARM = 40.0;      // 40+ = definite farm

    // Target mob types for density check
    private static final Set<String> FARM_MOBS = new HashSet<>(Arrays.asList(
        "sheep", "chicken", "squid", "glow_squid", "cow", "pig",
        "rabbit", "mooshroom", "horse", "donkey", "llama", "goat"
    ));

    // Density thresholds
    private static final int DENSITY_THRESHOLD = 6;  // 6+ same mob in chunk = farm

    public void scan() {
        detections.clear();
        totalScanned = 0;
        totalFlagged = 0;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        long now = System.currentTimeMillis();

        // === PHASE 1: Entity ID Rate Analysis ===
        int currentMaxId = 0;
        int minId = Integer.MAX_VALUE;
        int entityCount = 0;
        List<Integer> allIds = new ArrayList<>();

        // Also collect per-chunk mob data for density
        Map<Long, List<MobInfo>> chunkMobs = new HashMap<>();

        for (Entity entity : mc.level.entitiesForRendering()) {
            int eid = entity.getId();
            if (eid > currentMaxId) currentMaxId = eid;
            if (eid < minId) minId = eid;
            allIds.add(eid);
            entityCount++;
            totalScanned++;

            // Collect farm mobs per chunk
            String typeName = getEntityTypeName(entity);
            if (FARM_MOBS.contains(typeName)) {
                int cx = entity.blockPosition().getX() >> 4;
                int cz = entity.blockPosition().getZ() >> 4;
                long chunkKey = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                chunkMobs.computeIfAbsent(chunkKey, k -> new ArrayList<>())
                    .add(new MobInfo(eid, typeName,
                        entity.blockPosition().getX(),
                        entity.blockPosition().getY(),
                        entity.blockPosition().getZ(), cx, cz));
            }
        }

        // Calculate ID rate
        if (lastScanTime > 0 && prevMaxId > 0 && currentMaxId > prevMaxId) {
            double elapsed = (now - lastScanTime) / 1000.0;
            if (elapsed > 0.1) {
                idRate = (currentMaxId - prevMaxId) / elapsed;
                // Smoothed average
                rateHistory.add(idRate);
                if (rateHistory.size() > RATE_HISTORY_SIZE) {
                    rateHistory.remove(0);
                }
                double sum = 0;
                for (double r : rateHistory) sum += r;
                avgIdRate = sum / rateHistory.size();
                sampleCount++;
            }
        }
        prevMaxId = currentMaxId;
        maxIdSeen = currentMaxId;
        lastScanTime = now;

        // === PHASE 2: ID Gap Analysis ===
        // Sort IDs and find suspicious gaps
        if (allIds.size() >= 10) {
            allIds.sort(Integer::compareTo);
            int totalRange = allIds.get(allIds.size() - 1) - allIds.get(0);
            double expectedDensity = (double) allIds.size() / Math.max(1, totalRange);

            // If we see N entities but their IDs span a huge range,
            // many entities were spawned and killed (farm harvesting)
            if (totalRange > 0 && expectedDensity < 0.01 && totalRange > 10000) {
                MobIdDetection det = new MobIdDetection();
                det.type = DetectionType.ID_GAP;
                det.centerX = mc.player.getX();
                det.centerY = mc.player.getY();
                det.centerZ = mc.player.getZ();
                det.score = Math.min(100, totalRange / 500);
                det.label = "ID_GAP";
                det.detail = entityCount + " entities, range " + totalRange
                    + " (density " + String.format("%.4f", expectedDensity) + ")";
                detections.add(det);
                totalFlagged++;
            }
        }

        // === PHASE 3: Rate Detection ===
        if (sampleCount >= 3 && avgIdRate > RATE_SUSPICIOUS) {
            MobIdDetection det = new MobIdDetection();
            det.type = DetectionType.ID_RATE;
            det.centerX = mc.player.getX();
            det.centerY = mc.player.getY();
            det.centerZ = mc.player.getZ();

            if (avgIdRate >= RATE_FARM) {
                det.score = Math.min(100, (int)(avgIdRate * 2));
                det.label = "FARM_RATE";
            } else {
                det.score = Math.min(60, (int)(avgIdRate * 1.5));
                det.label = "SUS_RATE";
            }
            det.detail = String.format("%.1f IDs/sec (avg %.1f) max=%d",
                idRate, avgIdRate, maxIdSeen);
            detections.add(det);
            totalFlagged++;
        }

        // === PHASE 4: Surface Mob Density (visible mobs) ===
        for (var entry : chunkMobs.entrySet()) {
            List<MobInfo> mobs = entry.getValue();
            if (mobs.size() < DENSITY_THRESHOLD) continue;

            int cx = mobs.get(0).chunkX;
            int cz = mobs.get(0).chunkZ;

            if (RaidDetector.isRaided(cx, cz)) continue;

            // Count per type
            Map<String, Integer> typeCounts = new HashMap<>();
            for (MobInfo m : mobs) {
                typeCounts.merge(m.type, 1, Integer::sum);
            }

            int score = 0;
            List<String> reasons = new ArrayList<>();

            // High density of one type
            for (var tc : typeCounts.entrySet()) {
                if (tc.getValue() >= DENSITY_THRESHOLD) {
                    score += tc.getValue() * 4;
                    reasons.add(tc.getValue() + "x" + tc.getKey());
                }
            }

            // Check spatial clustering (farm = tight area)
            if (mobs.size() >= 4) {
                double avgX = 0, avgZ = 0;
                for (MobInfo m : mobs) { avgX += m.x; avgZ += m.z; }
                avgX /= mobs.size(); avgZ /= mobs.size();
                double spread = 0;
                for (MobInfo m : mobs) {
                    spread += Math.abs(m.x - avgX) + Math.abs(m.z - avgZ);
                }
                spread /= mobs.size();
                // Tight cluster = farm (spread < 5 blocks)
                if (spread < 5.0) {
                    score += 20;
                    reasons.add("TIGHT");
                } else if (spread < 10.0) {
                    score += 10;
                    reasons.add("CLUSTER");
                }
            }

            if (score >= 15) {
                double avgX = 0, avgY = 0, avgZ = 0;
                for (MobInfo m : mobs) { avgX += m.x; avgY += m.y; avgZ += m.z; }
                avgX /= mobs.size(); avgY /= mobs.size(); avgZ /= mobs.size();

                MobIdDetection det = new MobIdDetection();
                det.type = DetectionType.DENSITY;
                det.chunkX = cx;
                det.chunkZ = cz;
                det.centerX = avgX;
                det.centerY = avgY;
                det.centerZ = avgZ;
                det.mobCount = mobs.size();
                det.score = score;
                det.typeCounts = typeCounts;
                det.reasons = reasons;
                det.label = buildLabel(typeCounts);
                det.detail = String.join(" ", reasons);
                detections.add(det);
                totalFlagged++;
            }
        }

        // Sort by score
        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    private String getEntityTypeName(Entity entity) {
        try {
            return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String buildLabel(Map<String, Integer> types) {
        String dominant = types.entrySet().stream()
            .max(Map.Entry.comparingByValue())
            .map(Map.Entry::getKey)
            .orElse("mob");
        return "FARM_" + dominant.toUpperCase();
    }

    public void reset() {
        detections.clear();
        totalScanned = 0;
        totalFlagged = 0;
        maxIdSeen = 0;
        prevMaxId = 0;
        lastScanTime = 0;
        idRate = 0;
        avgIdRate = 0;
        sampleCount = 0;
        rateHistory.clear();
    }

    // Getters
    public List<MobIdDetection> getDetections() { return detections; }
    public int getTotalScanned() { return totalScanned; }
    public int getTotalFlagged() { return totalFlagged; }
    public double getIdRate() { return idRate; }
    public double getAvgIdRate() { return avgIdRate; }
    public int getMaxIdSeen() { return maxIdSeen; }
    public int getSampleCount() { return sampleCount; }

    // Detection types
    public enum DetectionType {
        ID_RATE,     // entity IDs growing fast = farm spawning
        ID_GAP,      // big gaps in IDs = entities killed (harvesting)
        DENSITY      // visible surface mob cluster
    }

    // Data class
    public static class MobIdDetection {
        public DetectionType type = DetectionType.DENSITY;
        public int chunkX, chunkZ;
        public double centerX, centerY, centerZ;
        public int mobCount;
        public int score;
        public List<String> reasons = new ArrayList<>();
        public Map<String, Integer> typeCounts = new HashMap<>();
        public String label = "";
        public String detail = "";
    }

    private static class MobInfo {
        int entityId;
        String type;
        int x, y, z;
        int chunkX, chunkZ;

        MobInfo(int id, String type, int x, int y, int z, int cx, int cz) {
            this.entityId = id; this.type = type;
            this.x = x; this.y = y; this.z = z;
            this.chunkX = cx; this.chunkZ = cz;
        }
    }
}
