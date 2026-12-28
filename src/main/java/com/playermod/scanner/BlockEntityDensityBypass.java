package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * BlockEntityDensityBypass — W1 Exploit: Chunk Data Integrity
 *
 * Counts block entities (tile entities) per chunk underground.
 * Block entities = chests, furnaces, brewing stands, hoppers, signs,
 * enchanting tables, beacons, shulker boxes, barrels, etc.
 *
 * Natural underground: 0-1 block entities (maybe a mob spawner).
 * Player base: 5-50+ block entities (storage, crafting stations).
 *
 * Server MUST send block entities for rendering/interaction.
 * Hiding them would make chests invisible and unusable.
 *
 * Debug label: "tile_density" (obfuscated — sounds like rendering metric)
 */
public class BlockEntityDensityBypass {

    private static final BlockEntityDensityBypass INSTANCE = new BlockEntityDensityBypass();
    public static BlockEntityDensityBypass getInstance() { return INSTANCE; }

    private final List<DensityDetection> detections = new CopyOnWriteArrayList<>();
    private int totalChunksScanned = 0;
    private int totalBlockEntitiesFound = 0;

    // Thresholds
    private static final int UNDERGROUND_Y = 50; // below this = underground
    private static final int SUS_THRESHOLD = 3; // 3+ underground block entities = suspicious
    private static final int HIGH_THRESHOLD = 8; // 8+ = very likely base
    private static final double MERGE_DISTANCE = 48.0;

    // High-value block entity types (player-placed storage/crafting)
    private static final Set<String> HIGH_VALUE_TYPES = new HashSet<>(Arrays.asList(
        "chest", "trapped_chest", "barrel", "shulker_box",
        "white_shulker_box", "orange_shulker_box", "magenta_shulker_box",
        "light_blue_shulker_box", "yellow_shulker_box", "lime_shulker_box",
        "pink_shulker_box", "gray_shulker_box", "light_gray_shulker_box",
        "cyan_shulker_box", "purple_shulker_box", "blue_shulker_box",
        "brown_shulker_box", "green_shulker_box", "red_shulker_box",
        "black_shulker_box", "ender_chest",
        "furnace", "blast_furnace", "smoker", "brewing_stand",
        "enchanting_table", "anvil", "chipped_anvil", "damaged_anvil",
        "beacon", "conduit", "lodestone", "respawn_anchor",
        "hopper", "dropper", "dispenser", "piston", "sticky_piston",
        "comparator", "repeater", "observer", "daylight_detector",
        "jukebox", "lectern", "bell", "campfire", "soul_campfire",
        "decorated_pot", "crafter"
    ));

    // Medium-value (could be natural but suspicious in quantity)
    private static final Set<String> MEDIUM_VALUE_TYPES = new HashSet<>(Arrays.asList(
        "sign", "oak_sign", "spruce_sign", "birch_sign", "jungle_sign",
        "acacia_sign", "dark_oak_sign", "mangrove_sign", "cherry_sign",
        "bamboo_sign", "crimson_sign", "warped_sign", "pale_oak_sign",
        "oak_hanging_sign", "spruce_hanging_sign", "birch_hanging_sign",
        "jungle_hanging_sign", "acacia_hanging_sign", "dark_oak_hanging_sign",
        "mangrove_hanging_sign", "cherry_hanging_sign", "bamboo_hanging_sign",
        "crimson_hanging_sign", "warped_hanging_sign", "pale_oak_hanging_sign",
        "oak_wall_sign", "spruce_wall_sign", "birch_wall_sign",
        "bed", "white_bed", "orange_bed", "magenta_bed", "light_blue_bed",
        "yellow_bed", "lime_bed", "pink_bed", "gray_bed", "light_gray_bed",
        "cyan_bed", "purple_bed", "blue_bed", "brown_bed", "green_bed",
        "red_bed", "black_bed",
        "banner", "white_banner", "orange_banner",
        "skull", "skeleton_skull", "wither_skeleton_skull",
        "player_head", "zombie_head", "creeper_head", "piglin_head",
        "dragon_head"
    ));

    public void scan() {
        detections.clear();
        totalChunksScanned = 0;
        totalBlockEntitiesFound = 0;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        ClientLevel level = mc.level;

        int playerCX = mc.player.chunkPosition().x();
        int playerCZ = mc.player.chunkPosition().z();
        int scanRadius = 8;

        List<ChunkResult> suspicious = new ArrayList<>();

        for (int cx = playerCX - scanRadius; cx <= playerCX + scanRadius; cx++) {
            for (int cz = playerCZ - scanRadius; cz <= playerCZ + scanRadius; cz++) {
                try {
                    if (!level.hasChunk(cx, cz)) continue;
                    LevelChunk chunk = level.getChunk(cx, cz);
                    if (chunk == null) continue;

                    totalChunksScanned++;

                    // Get all block entities in this chunk
                    Map<BlockPos, BlockEntity> blockEntities = chunk.getBlockEntities();
                    if (blockEntities == null || blockEntities.isEmpty()) continue;

                    int undergroundCount = 0;
                    int highValueCount = 0;
                    int mediumValueCount = 0;
                    Set<String> foundTypes = new HashSet<>();
                    double avgY = 0;
                    int counted = 0;

                    for (Map.Entry<BlockPos, BlockEntity> entry : blockEntities.entrySet()) {
                        BlockPos pos = entry.getKey();
                        BlockEntity be = entry.getValue();

                        if (pos.getY() >= UNDERGROUND_Y) continue; // skip surface

                        undergroundCount++;
                        totalBlockEntitiesFound++;
                        avgY += pos.getY();
                        counted++;

                        // Identify type
                        try {
                            String blockName = BuiltInRegistries.BLOCK.getKey(
                                be.getBlockState().getBlock()).getPath();
                            foundTypes.add(blockName);

                            if (HIGH_VALUE_TYPES.contains(blockName)) {
                                highValueCount++;
                            } else if (MEDIUM_VALUE_TYPES.contains(blockName)) {
                                mediumValueCount++;
                            }
                        } catch (Exception ignored) {}
                    }

                    if (undergroundCount >= SUS_THRESHOLD) {
                        ChunkResult cr = new ChunkResult();
                        cr.chunkX = cx;
                        cr.chunkZ = cz;
                        cr.undergroundBlockEntities = undergroundCount;
                        cr.highValueCount = highValueCount;
                        cr.mediumValueCount = mediumValueCount;
                        cr.foundTypes = foundTypes;
                        cr.avgY = counted > 0 ? avgY / counted : 0;
                        cr.score = calculateScore(undergroundCount, highValueCount, mediumValueCount, foundTypes.size());
                        suspicious.add(cr);
                    }
                } catch (Exception ignored) {}
            }
        }

        if (suspicious.isEmpty()) return;

        List<DensityDetection> clusters = clusterChunks(suspicious);
        clusters.sort((a, b) -> Integer.compare(b.score, a.score));
        detections.addAll(clusters);
    }

    private int calculateScore(int total, int highValue, int mediumValue, int typeCount) {
        int score = 0;

        // Raw count
        if (total >= 15) score += 50;
        else if (total >= HIGH_THRESHOLD) score += 30;
        else if (total >= SUS_THRESHOLD) score += 15;

        // High-value bonus (chests, furnaces, etc.)
        if (highValue >= 5) score += 40;
        else if (highValue >= 2) score += 20;

        // Type diversity (many different block entity types = developed base)
        if (typeCount >= 5) score += 25;
        else if (typeCount >= 3) score += 10;

        // Combined: lots of high-value with diversity
        if (highValue >= 3 && typeCount >= 3) score += 20;

        return score;
    }

    private List<DensityDetection> clusterChunks(List<ChunkResult> chunks) {
        List<DensityDetection> result = new ArrayList<>();
        boolean[] merged = new boolean[chunks.size()];

        for (int i = 0; i < chunks.size(); i++) {
            if (merged[i]) continue;

            DensityDetection det = new DensityDetection();
            ChunkResult seed = chunks.get(i);
            det.addChunk(seed);
            merged[i] = true;

            boolean changed = true;
            while (changed) {
                changed = false;
                for (int j = i + 1; j < chunks.size(); j++) {
                    if (merged[j]) continue;
                    ChunkResult candidate = chunks.get(j);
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
        detections.clear();
        totalChunksScanned = 0;
        totalBlockEntitiesFound = 0;
    }

    // ======= GETTERS =======
    public List<DensityDetection> getDetections() { return detections; }
    public int getTotalDetections() { return detections.size(); }
    public int getTotalChunksScanned() { return totalChunksScanned; }
    public int getTotalBlockEntitiesFound() { return totalBlockEntitiesFound; }

    public DensityDetection getBestDetection() {
        return detections.isEmpty() ? null : detections.get(0);
    }

    public double getDistanceTo(double playerX, double playerZ, DensityDetection det) {
        double dx = det.centerX - playerX;
        double dz = det.centerZ - playerZ;
        return Math.sqrt(dx * dx + dz * dz);
    }

    // ======= DATA CLASSES =======

    private static class ChunkResult {
        int chunkX, chunkZ;
        int undergroundBlockEntities;
        int highValueCount;
        int mediumValueCount;
        Set<String> foundTypes;
        double avgY;
        int score;
    }

    public static class DensityDetection {
        public double centerX, centerY, centerZ;
        public int score;
        public int chunkCount;
        public int totalBlockEntities;
        public int totalHighValue;
        public Set<String> allTypes = new HashSet<>();
        public String label = "";

        private final List<ChunkResult> chunks = new ArrayList<>();

        void addChunk(ChunkResult c) {
            chunks.add(c);
            score += c.score;
            chunkCount++;
            totalBlockEntities += c.undergroundBlockEntities;
            totalHighValue += c.highValueCount;
            allTypes.addAll(c.foundTypes);
        }

        void computeFinal() {
            if (chunks.isEmpty()) return;
            double sumX = 0, sumY = 0, sumZ = 0;
            for (ChunkResult c : chunks) {
                sumX += c.chunkX * 16 + 8;
                sumY += c.avgY;
                sumZ += c.chunkZ * 16 + 8;
            }
            centerX = sumX / chunks.size();
            centerY = sumY / chunks.size();
            centerZ = sumZ / chunks.size();

            // Label
            if (totalHighValue >= 10) {
                label = "VAULT";
            } else if (totalBlockEntities >= 15) {
                label = "BASE CORE";
            } else if (totalHighValue >= 5) {
                label = "STORAGE";
            } else if (chunkCount >= 3) {
                label = "SPREAD TILES";
            } else {
                label = "SUS TILES";
            }
        }
    }
}
