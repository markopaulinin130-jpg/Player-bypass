package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * AmethystBypass v1.0 — Amethyst Geode Block Counter
 *
 * Amethyst geodes spawn naturally underground (Y -64 to 30).
 * When a player builds a base near or inside a geode area, they
 * mine/destroy amethyst blocks. This scanner detects:
 *
 *   1. Chunks with FEWER amethyst blocks than expected (mined out)
 *   2. Chunks with amethyst + player blocks (base built near geode)
 *   3. Chunks where budding_amethyst is broken (destroyed for base space)
 *
 * Also scans for other underground anomalies:
 *   - Smooth basalt broken (geode shell modified)
 *   - Calcite broken (geode middle layer)
 *   - Mixed amethyst + player-placed blocks
 *
 * 100% UNPATCHABLE — server MUST send real block data.
 * Does NOT require knowing the seed — uses statistical analysis.
 */
public class AmethystBypass {

    private static final AmethystBypass INSTANCE = new AmethystBypass();
    public static AmethystBypass getInstance() { return INSTANCE; }

    // Results
    private final List<AmethystAnomaly> anomalies = new CopyOnWriteArrayList<>();
    private final Set<Long> scannedChunks = new HashSet<>();
    private int totalChunksScanned = 0;
    private int chunksWithAmethyst = 0;
    private int totalAmethystBlocks = 0;
    private AmethystAnomaly bestAnomaly = null;
    private boolean scanning = false;

    // Scan settings
    private static final int SCAN_RADIUS = 8;
    private static final int SCAN_Y_MIN = -64;
    private static final int SCAN_Y_MAX = 30; // geodes spawn up to Y=30

    // Amethyst block names
    private static final Set<String> AMETHYST_BLOCKS = Set.of(
        "amethyst_block", "budding_amethyst",
        "small_amethyst_bud", "medium_amethyst_bud",
        "large_amethyst_bud", "amethyst_cluster"
    );
    private static final Set<String> GEODE_SHELL = Set.of(
        "smooth_basalt", "calcite"
    );
    private static final Set<String> PLAYER_BLOCKS = Set.of(
        "chest", "barrel", "crafting_table", "furnace", "blast_furnace",
        "smoker", "anvil", "enchanting_table", "brewing_stand",
        "hopper", "dropper", "dispenser", "piston", "sticky_piston",
        "observer", "redstone_wire", "redstone_torch", "repeater",
        "comparator", "lever", "stone_button", "oak_button",
        "torch", "lantern", "soul_lantern", "soul_torch",
        "ladder", "rail", "powered_rail", "detector_rail", "activator_rail",
        "bed", "white_bed", "red_bed", "blue_bed",
        "shulker_box", "ender_chest", "beacon",
        "oak_door", "iron_door", "oak_trapdoor", "iron_trapdoor",
        "oak_fence", "spruce_fence", "nether_brick_fence",
        "oak_sign", "spruce_sign", "birch_sign",
        "item_frame", "painting", "armor_stand",
        "cobblestone", "stone_bricks", "deepslate_bricks",
        "oak_planks", "spruce_planks", "birch_planks",
        "oak_slab", "spruce_slab", "stone_slab",
        "oak_stairs", "stone_stairs", "cobblestone_stairs",
        "glass", "glass_pane", "tinted_glass"
    );

    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        scanning = true;
        anomalies.clear();
        scannedChunks.clear();
        totalChunksScanned = 0;
        chunksWithAmethyst = 0;
        totalAmethystBlocks = 0;
        bestAnomaly = null;

        int playerCX = mc.player.chunkPosition().x();
        int playerCZ = mc.player.chunkPosition().z();

        // Phase 1: Count amethyst in all loaded chunks
        List<ChunkAmethystData> chunkData = new ArrayList<>();

        for (int cx = playerCX - SCAN_RADIUS; cx <= playerCX + SCAN_RADIUS; cx++) {
            for (int cz = playerCZ - SCAN_RADIUS; cz <= playerCZ + SCAN_RADIUS; cz++) {
                long key = chunkKey(cx, cz);
                if (scannedChunks.contains(key)) continue;

                LevelChunk chunk = mc.level.getChunk(cx, cz);
                if (chunk == null) continue;

                scannedChunks.add(key);
                totalChunksScanned++;

                ChunkAmethystData data = scanChunk(chunk, cx, cz, mc);
                chunkData.add(data);

                if (data.amethystCount > 0) {
                    chunksWithAmethyst++;
                    totalAmethystBlocks += data.amethystCount;
                }
            }
        }

        // Phase 2: Analyze anomalies
        // Calculate average amethyst per chunk (among those that have any)
        double avgAmethyst = chunksWithAmethyst > 0
            ? (double) totalAmethystBlocks / chunksWithAmethyst : 0;

        for (ChunkAmethystData data : chunkData) {
            AmethystAnomaly anomaly = analyzeChunk(data, avgAmethyst);
            if (anomaly != null && anomaly.score > 0) {
                anomalies.add(anomaly);
            }
        }

        // Sort by score
        anomalies.sort((a, b) -> Integer.compare(b.score, a.score));
        if (!anomalies.isEmpty()) {
            bestAnomaly = anomalies.get(0);
        }

        scanning = false;
    }

    private ChunkAmethystData scanChunk(LevelChunk chunk, int cx, int cz, Minecraft mc) {
        ChunkAmethystData data = new ChunkAmethystData();
        data.chunkX = cx;
        data.chunkZ = cz;
        data.centerX = cx * 16 + 8;
        data.centerZ = cz * 16 + 8;

        int startX = cx * 16;
        int startZ = cz * 16;

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = SCAN_Y_MIN; y <= SCAN_Y_MAX; y++) {
                    pos.set(startX + x, y, startZ + z);
                    try {
                        Block block = chunk.getBlockState(pos).getBlock();
                        String name = getBlockName(block);

                        if (AMETHYST_BLOCKS.contains(name)) {
                            data.amethystCount++;
                            if (name.equals("budding_amethyst")) {
                                data.buddingCount++;
                            }
                            if (name.equals("amethyst_cluster")) {
                                data.clusterCount++;
                            }
                            data.amethystBlocks.add(name);
                        } else if (GEODE_SHELL.contains(name)) {
                            data.geodeShellCount++;
                            if (name.equals("smooth_basalt")) data.basaltCount++;
                            if (name.equals("calcite")) data.calciteCount++;
                        } else if (isPlayerBlock(name)) {
                            data.playerBlockCount++;
                            data.playerBlocks.add(name);
                        } else if (name.equals("air") || name.equals("cave_air")) {
                            // Track air pockets near amethyst level
                            data.airCount++;
                        }
                    } catch (Exception ignored) {}
                }
            }
        }

        return data;
    }

    private boolean isPlayerBlock(String name) {
        if (PLAYER_BLOCKS.contains(name)) return true;
        // Check partial matches
        return name.contains("planks") || name.contains("slab") || name.contains("stairs")
            || name.contains("fence") || name.contains("door") || name.contains("sign")
            || name.contains("wool") || name.contains("concrete") || name.contains("terracotta")
            || name.contains("glass") || name.contains("shulker") || name.contains("bed")
            || name.contains("button") || name.contains("pressure_plate");
    }

    private AmethystAnomaly analyzeChunk(ChunkAmethystData data, double avgAmethyst) {
        int score = 0;
        List<String> reasons = new ArrayList<>();

        // === CASE 1: Geode shell present but amethyst missing ===
        // This means someone mined out the amethyst from a geode
        if (data.geodeShellCount > 10 && data.amethystCount < 5) {
            score += 40;
            reasons.add("MINED_GEODE");
        }

        // === CASE 2: Partial geode — some amethyst but less than expected ===
        // A full geode has 50+ amethyst blocks; partial = mined
        if (data.geodeShellCount > 20 && data.amethystCount > 0 && data.amethystCount < 30) {
            score += 25;
            reasons.add("PARTIAL_GEODE");
        }

        // === CASE 3: Player blocks near geode area ===
        // If chunk has both amethyst/geode AND player blocks = base in/near geode
        if (data.amethystCount > 0 && data.playerBlockCount > 3) {
            score += 35;
            reasons.add("BASE_IN_GEODE");
        }
        if (data.geodeShellCount > 0 && data.playerBlockCount > 3) {
            score += 30;
            reasons.add("BASE_NEAR_GEODE");
        }

        // === CASE 4: Player blocks underground with no natural explanation ===
        if (data.playerBlockCount >= 5) {
            score += data.playerBlockCount * 3;
            reasons.add("UNDERGROUND_BUILD:" + data.playerBlockCount);
        }

        // === CASE 5: Budding amethyst broken (can't be obtained, so if geode
        // shell is there but no budding = someone cleared them) ===
        if (data.geodeShellCount > 15 && data.buddingCount == 0 && data.amethystCount > 0) {
            score += 20;
            reasons.add("NO_BUDDING");
        }

        // === CASE 6: Large air pockets in amethyst zone = excavated ===
        if (data.amethystCount > 0 && data.airCount > 500) {
            score += 15;
            reasons.add("EXCAVATED");
        }

        if (score <= 0) return null;

        AmethystAnomaly anomaly = new AmethystAnomaly();
        anomaly.chunkX = data.chunkX;
        anomaly.chunkZ = data.chunkZ;
        anomaly.centerX = data.centerX;
        anomaly.centerZ = data.centerZ;
        anomaly.amethystCount = data.amethystCount;
        anomaly.geodeShellCount = data.geodeShellCount;
        anomaly.playerBlockCount = data.playerBlockCount;
        anomaly.buddingCount = data.buddingCount;
        anomaly.score = Math.min(99, score);
        anomaly.reasons = reasons;
        anomaly.type = reasons.isEmpty() ? "GEODE" : reasons.get(0);
        anomaly.playerBlocks = data.playerBlocks;
        return anomaly;
    }

    private String getBlockName(Block block) {
        try {
            var key = BuiltInRegistries.BLOCK.getKey(block);
            return key != null ? key.getPath() : "unknown";
        } catch (Exception e) { return "unknown"; }
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    public void resetAll() {
        anomalies.clear();
        scannedChunks.clear();
        totalChunksScanned = 0;
        chunksWithAmethyst = 0;
        totalAmethystBlocks = 0;
        bestAnomaly = null;
        scanning = false;
    }

    // ======= GETTERS =======
    public List<AmethystAnomaly> getAnomalies() { return anomalies; }
    public AmethystAnomaly getBestAnomaly() { return bestAnomaly; }
    public int getTotalChunksScanned() { return totalChunksScanned; }
    public int getChunksWithAmethyst() { return chunksWithAmethyst; }
    public int getTotalAmethystBlocks() { return totalAmethystBlocks; }
    public boolean isScanning() { return scanning; }

    // ======= DATA CLASSES =======
    private static class ChunkAmethystData {
        int chunkX, chunkZ;
        double centerX, centerZ;
        int amethystCount;
        int buddingCount;
        int clusterCount;
        int geodeShellCount;
        int basaltCount;
        int calciteCount;
        int playerBlockCount;
        int airCount;
        Set<String> amethystBlocks = new HashSet<>();
        Set<String> playerBlocks = new HashSet<>();
    }

    public static class AmethystAnomaly {
        public int chunkX, chunkZ;
        public double centerX, centerZ;
        public int amethystCount;
        public int geodeShellCount;
        public int playerBlockCount;
        public int buddingCount;
        public int score;
        public String type = "GEODE"; // MINED_GEODE, PARTIAL_GEODE, BASE_IN_GEODE, etc.
        public List<String> reasons = new ArrayList<>();
        public Set<String> playerBlocks = new HashSet<>();
    }
}
