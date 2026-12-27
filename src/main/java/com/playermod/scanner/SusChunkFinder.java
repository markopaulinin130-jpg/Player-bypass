package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SusChunkFinder v3.0 — PURE MOB INDICATOR BYPASS
 *
 * ONLY detects pillager patrols, wandering traders, trader llamas, etc.
 * These mobs spawn near players — CANNOT be patched (core Minecraft mechanic)
 *
 * No block scanning. No chunk analysis. Just mobs.
 */
public class SusChunkFinder {

    private static final SusChunkFinder INSTANCE = new SusChunkFinder();
    public static SusChunkFinder getInstance() { return INSTANCE; }

    // ======= MOB INDICATORS =======
    private final List<MobIndicator> mobIndicators = new CopyOnWriteArrayList<>();
    private final List<SusLocation> susLocations = new CopyOnWriteArrayList<>();
    private SusLocation bestUnraided = null;

    // ======= SCAN STATE =======
    private boolean scanComplete = false;
    private int rtpCount = 0;

    // ======= SCAN =======

    public void startScan() {
        scanMobIndicators();
        scanComplete = true;
    }

    public void scanMobIndicators() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        mobIndicators.clear();

        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        for (Entity entity : mc.level.entitiesForRendering()) {
            String entityName;
            try {
                var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
                entityName = key != null ? key.getPath() : "";
            } catch (Exception e) { continue; }

            MobType mobType = null;

            switch (entityName) {
                case "pillager":         mobType = MobType.PILLAGER; break;
                case "wandering_trader": mobType = MobType.WANDERING_TRADER; break;
                case "trader_llama":     mobType = MobType.TRADER_LLAMA; break;
                case "vindicator":       mobType = MobType.VINDICATOR; break;
                case "evoker":           mobType = MobType.EVOKER; break;
                case "ravager":          mobType = MobType.RAVAGER; break;
                case "iron_golem":       mobType = MobType.IRON_GOLEM; break;
                case "cat":              mobType = MobType.CAT; break;
            }

            if (mobType != null) {
                double ex = entity.getX();
                double ez = entity.getZ();
                double dist = Math.sqrt((ex - playerX) * (ex - playerX) + (ez - playerZ) * (ez - playerZ));

                MobIndicator indicator = new MobIndicator();
                indicator.type = mobType;
                indicator.x = ex;
                indicator.y = entity.getY();
                indicator.z = ez;
                indicator.distance = dist;
                indicator.chunkX = (int) ex >> 4;
                indicator.chunkZ = (int) ez >> 4;
                indicator.timestamp = System.currentTimeMillis();

                mobIndicators.add(indicator);
            }
        }

        // Build sus locations from mob clusters
        analyzeResults();
    }

    public void resetForRtp() {
        susLocations.clear();
        bestUnraided = null;
        scanComplete = false;
    }

    public void resetAll() {
        resetForRtp();
        mobIndicators.clear();
        rtpCount = 0;
    }

    // ======= TICK =======
    public void tick() {
        // No chunk scanning — mob scan is instant, called from PlayerMod every 2 sec
    }

    // ======= ANALYZE MOB CLUSTERS =======

    private void analyzeResults() {
        susLocations.clear();
        bestUnraided = null;
        rtpCount++;

        if (mobIndicators.isEmpty()) return;

        // Group nearby mobs into clusters (4-chunk grid)
        Map<Long, List<MobIndicator>> mobClusters = new HashMap<>();
        for (MobIndicator mob : mobIndicators) {
            // Skip cats for standalone — too common
            if (mob.type == MobType.CAT) continue;
            long key = chunkKey(mob.chunkX / 4, mob.chunkZ / 4);
            mobClusters.computeIfAbsent(key, k -> new ArrayList<>()).add(mob);
        }

        for (var entry : mobClusters.entrySet()) {
            List<MobIndicator> mobs = entry.getValue();

            double mobX = 0, mobZ = 0;
            for (MobIndicator m : mobs) { mobX += m.x; mobZ += m.z; }
            mobX /= mobs.size();
            mobZ /= mobs.size();

            SusLocation loc = new SusLocation();
            loc.centerX = mobX;
            loc.centerZ = mobZ;
            loc.chunkCount = 1;
            loc.hasMobIndicator = true;
            loc.nearbyMobs.addAll(mobs);
            loc.type = SusType.MOB_INDICATOR;

            int score = 0;
            for (MobIndicator m : mobs) {
                switch (m.type) {
                    case PILLAGER: case VINDICATOR: case EVOKER: case RAVAGER:
                        score += 40; break;
                    case WANDERING_TRADER: score += 35; break;
                    case TRADER_LLAMA: score += 30; break;
                    case IRON_GOLEM: score += 20; break;
                    default: score += 5; break;
                }
            }
            loc.susScore = score;
            loc.unraidedConfidence = Math.min(99, score);
            loc.methodsTriggered = 1;
            susLocations.add(loc);
        }

        // Sort by confidence
        susLocations.sort((a, b) -> Integer.compare(b.unraidedConfidence, a.unraidedConfidence));

        // Best = highest confidence
        if (!susLocations.isEmpty()) {
            bestUnraided = susLocations.get(0);
        }
    }

    // ======= CHUNK LOAD (kept for PlayerMod compatibility) =======
    public void onChunkLoaded(int cx, int cz) {
        // disabled — mob only mode
    }

    public void clearChunkLoads() {
        // disabled
    }

    // ======= HELPERS =======
    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    // ======= GETTERS FOR HUD =======

    public boolean isScanning() { return false; }
    public boolean isScanComplete() { return scanComplete; }
    public int getChunksScanned() { return 0; }
    public int getChunksTotal() { return 0; }
    public int getScanPercent() { return 100; }
    public List<SusLocation> getSusLocations() { return susLocations; }
    public SusLocation getBestUnraided() { return bestUnraided; }
    public int getNewChunkCount() { return 0; }
    public int getOldChunkCount() { return 0; }
    public int getRtpCount() { return rtpCount; }
    public int getMemorySize() { return 0; }
    public List<MobIndicator> getMobIndicators() { return mobIndicators; }
    public int getMobIndicatorCount() { return mobIndicators.size(); }
    public List<OrphanChunkCluster> getOrphanClusters() { return Collections.emptyList(); }

    public double getDirectionTo(double px, double pz, SusLocation loc) {
        return Math.toDegrees(Math.atan2(-(loc.centerX - px), loc.centerZ - pz));
    }
    public double getDistanceTo(double px, double pz, SusLocation loc) {
        double dx = loc.centerX - px, dz = loc.centerZ - pz;
        return Math.sqrt(dx * dx + dz * dz);
    }

    // ======= DATA CLASSES =======

    public enum SusType {
        MOB_INDICATOR,   // Pillagers/traders = player nearby
        UNRAIDED_BASE,   // kept for compatibility
        HIDDEN_BASE,
        POSSIBLE_BASE,
        LIKELY_RAIDED,
        ENTRANCE,
        STRUCTURE,
        CHUNK_LOAD
    }

    public enum MobType {
        PILLAGER, WANDERING_TRADER, TRADER_LLAMA,
        VINDICATOR, EVOKER, RAVAGER,
        IRON_GOLEM, CAT
    }

    public static class SusLocation {
        public double centerX, centerZ;
        public int chunkCount;
        public int playerOnlyBlocks;
        public int structureBlocks;
        public Set<String> blockTypes = new HashSet<>();
        public boolean hasLargeDamage;
        public boolean hasSmallHole;
        public boolean hasWaterColumn;
        public boolean hasShulker;
        public boolean hasBed;
        public int oldChunkCount;
        public int newChunkCount;
        public long maxInhabitedTime;
        public int lightLeaks;
        public double terrainRoughness;
        public int belowZeroSections;
        public int susScore;
        public int raidProbability;
        public int unraidedConfidence;
        public int methodsTriggered;
        public int memoryHits;
        public boolean isStructure;
        public SusType type;
        public boolean hasMobIndicator;
        public List<MobIndicator> nearbyMobs = new ArrayList<>();
        public boolean hasOrphanChunks;
        public int orphanChunkCount;
    }

    public static class MobIndicator {
        public MobType type;
        public double x, y, z;
        public double distance;
        public int chunkX, chunkZ;
        public long timestamp;
    }

    public static class ChunkLoadEvent {
        public final int cx, cz;
        public final long timestamp;
        public ChunkLoadEvent(int cx, int cz, long timestamp) {
            this.cx = cx; this.cz = cz; this.timestamp = timestamp;
        }
    }

    public static class OrphanChunkCluster {
        public double centerX, centerZ;
        public int chunkCount;
        public int confidence;
    }
}
