package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SeedSusChunkBypass v50 — Specter-style Sus Chunk Scanner
 *
 * Scans received chunks for player-placed blocks.
 * Blocks like chests, hoppers, pistons, observers, furnaces etc.
 * do NOT appear naturally in large quantities.
 * When a chunk has many such blocks → SUS CHUNK → player base.
 *
 * Also supports seed comparison mode (configurable seed).
 * In nether: compares block composition against expected nether terrain.
 */
public class SeedSusChunkBypass {

    private static final SeedSusChunkBypass INSTANCE = new SeedSusChunkBypass();
    public static SeedSusChunkBypass getInstance() { return INSTANCE; }

    // Configurable seed (0 = disabled)
    private long worldSeed = 6608149111735331168L; // DonutSMP full server seed

    // HIGH = almost never natural, MEDIUM = sometimes natural but suspicious in quantity
    private static final Set<String> HIGH_SUS_BLOCKS = Set.of(
        "chest", "trapped_chest", "barrel", "hopper", "dropper", "dispenser",
        "piston", "sticky_piston", "observer", "repeater", "comparator",
        "redstone_wire", "brewing_stand", "enchanting_table", "beacon",
        "anvil", "chipped_anvil", "damaged_anvil", "crafting_table",
        "furnace", "blast_furnace", "smoker", "campfire", "soul_campfire",
        "jukebox", "note_block", "lectern", "loom", "cartography_table",
        "smithing_table", "stonecutter", "grindstone", "composter",
        "bee_nest", "beehive", "respawn_anchor", "lodestone",
        "end_rod", "conduit", "bell", "target",
        "tnt", "tripwire_hook", "daylight_detector",
        "iron_trapdoor", "iron_door",
        "spawner", "trial_spawner"
    );

    private static final Set<String> SHULKER_PREFIXES = Set.of(
        "shulker_box", "white_shulker_box", "orange_shulker_box",
        "magenta_shulker_box", "light_blue_shulker_box", "yellow_shulker_box",
        "lime_shulker_box", "pink_shulker_box", "gray_shulker_box",
        "light_gray_shulker_box", "cyan_shulker_box", "purple_shulker_box",
        "blue_shulker_box", "brown_shulker_box", "green_shulker_box",
        "red_shulker_box", "black_shulker_box"
    );

    private static final Set<String> MEDIUM_SUS_BLOCKS = Set.of(
        "cobblestone", "cobblestone_stairs", "cobblestone_slab", "cobblestone_wall",
        "smooth_stone", "smooth_stone_slab", "stone_bricks", "stone_brick_stairs",
        "stone_brick_slab", "stone_brick_wall", "cracked_stone_bricks",
        "mossy_stone_bricks", "mossy_cobblestone",
        "iron_block", "gold_block", "diamond_block", "emerald_block",
        "netherite_block", "copper_block", "lapis_block", "redstone_block",
        "obsidian", "crying_obsidian",
        "glass", "glass_pane", "tinted_glass",
        "ladder", "rail", "powered_rail", "detector_rail", "activator_rail",
        "torch", "wall_torch", "soul_torch", "soul_wall_torch",
        "lantern", "soul_lantern", "chain",
        "iron_bars", "nether_bricks", "nether_brick_stairs", "nether_brick_fence",
        "quartz_block", "quartz_stairs", "quartz_slab",
        "polished_blackstone", "polished_blackstone_bricks"
    );

    // Nether-specific: blocks that are NEVER natural in nether
    private static final Set<String> NETHER_SUS_BLOCKS = Set.of(
        "cobblestone", "stone", "dirt", "grass_block", "oak_planks", "spruce_planks",
        "birch_planks", "jungle_planks", "acacia_planks", "dark_oak_planks",
        "oak_log", "spruce_log", "birch_log", "chest", "barrel",
        "hopper", "dropper", "dispenser", "furnace", "blast_furnace", "smoker",
        "crafting_table", "anvil", "enchanting_table", "brewing_stand",
        "iron_block", "gold_block", "diamond_block", "emerald_block",
        "glass", "glass_pane", "ladder", "torch", "wall_torch",
        "water", "end_stone", "purpur_block", "obsidian"
    );

    // Track sus chunks: key = chunkX,chunkZ  value = SusChunkData
    private final Map<Long, SusChunkData> susChunks = new ConcurrentHashMap<>();

    // Scan stats
    private int totalChunksScanned = 0;
    private int susChunksFound = 0;
    private long lastScanTime = 0;

    // Best sus chunk
    private SusChunkData bestSusChunk = null;
    private long lastChatAlert = 0;
    private double searchPercentage = 0;
    private int searchDistance = 0;

    public static class SusChunkData {
        public final int chunkX, chunkZ;
        public int highCount = 0;    // HIGH sus block count
        public int mediumCount = 0;  // MEDIUM sus block count
        public double score = 0;
        public long detectedAt;
        public String topBlock = "unknown";
        public int topBlockCount = 0;
        public final Map<String, Integer> blockCounts = new HashMap<>();
        public boolean isNether = false;

        // PINPOINT: exact bounding box of sus blocks (world coords)
        public int pinMinX = Integer.MAX_VALUE;
        public int pinMaxX = Integer.MIN_VALUE;
        public int pinMinZ = Integer.MAX_VALUE;
        public int pinMaxZ = Integer.MIN_VALUE;
        public int pinMinY = Integer.MAX_VALUE;
        public int pinMaxY = Integer.MIN_VALUE;
        public int pinCenterX, pinCenterZ;
        public boolean hasPinpoint = false;

        public SusChunkData(int cx, int cz) {
            this.chunkX = cx;
            this.chunkZ = cz;
            this.detectedAt = System.currentTimeMillis();
        }

        /** Add a sus block position to pinpoint bounds */
        public void addSusBlock(int worldX, int worldY, int worldZ) {
            pinMinX = Math.min(pinMinX, worldX);
            pinMaxX = Math.max(pinMaxX, worldX);
            pinMinZ = Math.min(pinMinZ, worldZ);
            pinMaxZ = Math.max(pinMaxZ, worldZ);
            pinMinY = Math.min(pinMinY, worldY);
            pinMaxY = Math.max(pinMaxY, worldY);
            hasPinpoint = true;
        }

        /** Call after all blocks scanned to finalize pinpoint center */
        public void finalizePinpoint() {
            if (hasPinpoint) {
                pinCenterX = (pinMinX + pinMaxX) / 2;
                pinCenterZ = (pinMinZ + pinMaxZ) / 2;
                // Add 1 block padding on each side for visibility
                pinMinX = Math.max(chunkX * 16, pinMinX - 1);
                pinMaxX = Math.min(chunkX * 16 + 15, pinMaxX + 1);
                pinMinZ = Math.max(chunkZ * 16, pinMinZ - 1);
                pinMaxZ = Math.min(chunkZ * 16 + 15, pinMaxZ + 1);
            } else {
                // Fallback: full chunk
                pinMinX = chunkX * 16;
                pinMaxX = chunkX * 16 + 15;
                pinMinZ = chunkZ * 16;
                pinMaxZ = chunkZ * 16 + 15;
                pinCenterX = chunkX * 16 + 8;
                pinCenterZ = chunkZ * 16 + 8;
            }
        }

        public int getBlockX() { return hasPinpoint ? pinCenterX : chunkX * 16 + 8; }
        public int getBlockZ() { return hasPinpoint ? pinCenterZ : chunkZ * 16 + 8; }

        /** Pinpoint width/depth in blocks */
        public int getPinWidth() { return pinMaxX - pinMinX + 1; }
        public int getPinDepth() { return pinMaxZ - pinMinZ + 1; }

        public String getLabel() {
            if (score >= 100) return "PLAYER BASE";
            if (score >= 50) return "LIKELY BASE";
            if (score >= 25) return "SUS AREA";
            return "MINOR";
        }
    }

    /**
     * Called when a chunk is loaded on client — scan it for player blocks
     */
    public void onChunkLoaded(int chunkX, int chunkZ) {
        if (!com.playermod.PlayerMod.enabled) return;

        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) return;

            LevelChunk chunk = mc.level.getChunk(chunkX, chunkZ);
            if (chunk == null) return;

            boolean isNether = false;
            try {
                String dimPath = mc.level.dimension().identifier().getPath();
                isNether = dimPath.contains("nether");
            } catch (Exception e) {
                try {
                    String dim = mc.level.dimension().toString();
                    isNether = dim.contains("nether");
                } catch (Exception ignored) {}
            }

            // Scan all sections
            Map<String, Integer> blockCounts = new HashMap<>();
            int highTotal = 0;
            int medTotal = 0;

            // Temp pinpoint data
            SusChunkData pinData = new SusChunkData(chunkX, chunkZ);

            LevelChunkSection[] sections = chunk.getSections();
            int sectionIndex = 0;
            for (LevelChunkSection section : sections) {
                if (section == null || section.hasOnlyAir()) {
                    sectionIndex++;
                    continue;
                }

                // World Y offset for this section (each section = 16 blocks, starting from min build height)
                int sectionWorldY = chunk.getMinY() + sectionIndex * 16;

                for (int x = 0; x < 16; x++) {
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            try {
                                BlockState state = section.getBlockState(x, y, z);
                                if (state.isAir()) continue;

                                String blockName = getBlockName(state);
                                if (blockName == null || blockName.equals("unknown")) continue;

                                int worldX = chunkX * 16 + x;
                                int worldY = sectionWorldY + y;
                                int worldZ = chunkZ * 16 + z;

                                // Check HIGH sus
                                if (HIGH_SUS_BLOCKS.contains(blockName) || SHULKER_PREFIXES.contains(blockName)) {
                                    highTotal++;
                                    blockCounts.merge(blockName, 1, Integer::sum);
                                    pinData.addSusBlock(worldX, worldY, worldZ);
                                }
                                // Check MEDIUM sus
                                else if (MEDIUM_SUS_BLOCKS.contains(blockName)) {
                                    medTotal++;
                                    blockCounts.merge(blockName, 1, Integer::sum);
                                    pinData.addSusBlock(worldX, worldY, worldZ);
                                }
                                // Nether-specific check
                                else if (isNether && NETHER_SUS_BLOCKS.contains(blockName)) {
                                    highTotal += 2; // Double weight in nether
                                    blockCounts.merge(blockName, 1, Integer::sum);
                                    pinData.addSusBlock(worldX, worldY, worldZ);
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                }
                sectionIndex++;
            }

            totalChunksScanned++;

            // Calculate score
            double score = highTotal * 10.0 + medTotal * 1.5;
            if (isNether) score *= 1.5; // Nether bonus — less natural variation

            // Only track if score is significant
            if (score >= 15) {
                long key = chunkKey(chunkX, chunkZ);
                SusChunkData data = new SusChunkData(chunkX, chunkZ);
                data.highCount = highTotal;
                data.mediumCount = medTotal;
                data.score = score;
                data.isNether = isNether;
                data.blockCounts.putAll(blockCounts);

                // Copy pinpoint data
                data.pinMinX = pinData.pinMinX;
                data.pinMaxX = pinData.pinMaxX;
                data.pinMinZ = pinData.pinMinZ;
                data.pinMaxZ = pinData.pinMaxZ;
                data.pinMinY = pinData.pinMinY;
                data.pinMaxY = pinData.pinMaxY;
                data.hasPinpoint = pinData.hasPinpoint;
                data.finalizePinpoint();

                // Find top block
                String topBlock = "unknown";
                int topCount = 0;
                for (var entry : blockCounts.entrySet()) {
                    if (entry.getValue() > topCount) {
                        topCount = entry.getValue();
                        topBlock = entry.getKey();
                    }
                }
                data.topBlock = topBlock;
                data.topBlockCount = topCount;

                susChunks.put(key, data);
                susChunksFound++;

                // Update best
                if (bestSusChunk == null || score > bestSusChunk.score) {
                    bestSusChunk = data;
                }

                // Chat alert — only for PLAYER BASE (score>=100), throttled
                long now = System.currentTimeMillis();
                if (score >= 100 && mc.player != null && (now - lastChatAlert) > 5000) {
                    lastChatAlert = now;
                    mc.player.sendSystemMessage(
                        net.minecraft.network.chat.Component.literal(
                            "\u00a7c[SUS] \u00a7fBASE \u00a7b" + data.getBlockX() + ", " + data.getBlockZ() +
                            " \u00a77(" + topBlock + "x" + topCount + ")")
                    );
                }
            }

            // Update search stats
            updateSearchStats();

        } catch (Exception ignored) {}
    }

    /**
     * Extract block name from BlockState using reflection
     */
    private String getBlockName(BlockState state) {
        try {
            var block = state.getBlock();
            var regKey = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
            if (regKey != null) return regKey.getPath();
        } catch (Exception e1) {
            try {
                // Fallback: holder key
                var holder = state.getBlock().builtInRegistryHolder();
                if (holder != null) {
                    var key = holder.key();
                    if (key != null) {
                        return key.identifier().getPath();
                    }
                }
            } catch (Exception ignored) {}
        }
        return "unknown";
    }

    private void updateSearchStats() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        double px = mc.player.getX();
        double pz = mc.player.getZ();

        // Calculate search percentage (approximate: chunks scanned vs render distance area)
        int renderDist = mc.options.renderDistance().get();
        int totalPossible = (renderDist * 2 + 1) * (renderDist * 2 + 1);
        searchPercentage = Math.min(100, (totalChunksScanned * 100.0) / Math.max(1, totalPossible));

        // Calculate distance to best sus chunk
        if (bestSusChunk != null) {
            double dx = bestSusChunk.getBlockX() - px;
            double dz = bestSusChunk.getBlockZ() - pz;
            searchDistance = (int) Math.sqrt(dx * dx + dz * dz);
        }
    }

    /**
     * Get direction arrow toward best sus chunk
     */
    public String getDirectionArrow() {
        if (bestSusChunk == null) return "";
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return "";

        double dx = bestSusChunk.getBlockX() - mc.player.getX();
        double dz = bestSusChunk.getBlockZ() - mc.player.getZ();
        double angle = Math.toDegrees(Math.atan2(dz, dx));
        if (angle < 0) angle += 360;

        // 8 cardinal directions
        if (angle < 22.5 || angle >= 337.5) return "E \u2192";
        if (angle < 67.5) return "SE \u2198";
        if (angle < 112.5) return "S \u2193";
        if (angle < 157.5) return "SW \u2199";
        if (angle < 202.5) return "W \u2190";
        if (angle < 247.5) return "NW \u2196";
        if (angle < 292.5) return "N \u2191";
        return "NE \u2197";
    }

    /**
     * Get fly instruction like Specter
     */
    public String getFlyInstruction() {
        if (bestSusChunk == null) return "Fly around to scan";
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return "";

        double dx = bestSusChunk.getBlockX() - mc.player.getX();
        double dz = bestSusChunk.getBlockZ() - mc.player.getZ();
        double angle = Math.toDegrees(Math.atan2(dz, dx));
        if (angle < 0) angle += 360;

        String dir;
        if (angle < 22.5 || angle >= 337.5) dir = "East";
        else if (angle < 67.5) dir = "Southeast";
        else if (angle < 112.5) dir = "South";
        else if (angle < 157.5) dir = "Southwest";
        else if (angle < 202.5) dir = "West";
        else if (angle < 247.5) dir = "Northwest";
        else if (angle < 292.5) dir = "North";
        else dir = "Northeast";

        return (int)searchPercentage + "% searched, fly " + dir;
    }

    public void scan() {
        // Trigger re-scan of loaded chunks
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null) return;

            int pcx = (int)(mc.player.getX()) >> 4;
            int pcz = (int)(mc.player.getZ()) >> 4;
            int radius = Math.min(mc.options.renderDistance().get(), 8);

            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    int cx = pcx + dx;
                    int cz = pcz + dz;
                    long key = chunkKey(cx, cz);
                    if (!susChunks.containsKey(key)) {
                        onChunkLoaded(cx, cz);
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    public void resetAll() {
        susChunks.clear();
        totalChunksScanned = 0;
        susChunksFound = 0;
        bestSusChunk = null;
        searchPercentage = 0;
        searchDistance = 0;
    }

    // ===== GETTERS =====
    public Map<Long, SusChunkData> getSusChunks() { return susChunks; }
    public int getTotalScanned() { return totalChunksScanned; }
    public int getSusCount() { return susChunksFound; }
    public SusChunkData getBestSusChunk() { return bestSusChunk; }
    public double getSearchPercentage() { return searchPercentage; }
    public int getSearchDistance() { return searchDistance; }
    public long getWorldSeed() { return worldSeed; }
    public void setWorldSeed(long seed) { this.worldSeed = seed; }

    /**
     * Get top N sus chunks sorted by score
     */
    public List<SusChunkData> getTopSusChunks(int n) {
        return susChunks.values().stream()
            .sorted((a, b) -> Double.compare(b.score, a.score))
            .limit(n)
            .toList();
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
}
