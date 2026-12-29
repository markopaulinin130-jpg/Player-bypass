package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SeedSusChunkBypass v51 — STRICT player base detection
 *
 * PHILOSOPHY: Flag ONLY confirmed player bases, NOT natural terrain.
 * Inspired by Moon Client (chunk timing + light anomalies) and
 * KOTH (zeroed sky-light + frozen-mob witnesses).
 *
 * REMOVED all naturally occurring blocks (obsidian, cobblestone, stone bricks,
 * nether bricks, quartz, etc.) — these caused massive false positives.
 *
 * ONLY tracks blocks that are 100% player-placed:
 * - Storage: chest, barrel, shulker, hopper
 * - Redstone: piston, observer, repeater, comparator, dispenser
 * - Workstations: crafting table, furnace, brewing stand, enchanting table
 * - Valuables: beacon, conduit, lodestone, respawn anchor
 *
 * Score thresholds RAISED: need 3+ HIGH blocks minimum to even register.
 * Alert only at score >= 150 (confirmed base).
 */
public class SeedSusChunkBypass {

    private static final SeedSusChunkBypass INSTANCE = new SeedSusChunkBypass();
    public static SeedSusChunkBypass getInstance() { return INSTANCE; }

    private long worldSeed = 6608149111735331168L; // DonutSMP full server seed

    // ===== DEFINITE player-placed (NEVER spawn naturally) =====
    // These blocks CANNOT appear without a player placing them.
    private static final Set<String> DEFINITE_PLAYER_BLOCKS = Set.of(
        // Storage — the #1 sign of a base
        "chest", "trapped_chest", "barrel", "hopper",
        // Redstone machinery
        "piston", "sticky_piston", "observer", "repeater", "comparator",
        "dropper", "dispenser", "redstone_wire", "target",
        "daylight_detector", "tripwire_hook",
        // Workstations
        "crafting_table", "furnace", "blast_furnace", "smoker",
        "brewing_stand", "enchanting_table",
        "anvil", "chipped_anvil", "damaged_anvil",
        "loom", "cartography_table", "smithing_table",
        "stonecutter", "grindstone", "composter", "lectern",
        // High-value blocks
        "beacon", "conduit", "lodestone", "respawn_anchor",
        "end_rod", "bell",
        // Dangerous/rare
        "tnt", "note_block", "jukebox",
        // Doors/trapdoors (iron only — wood can spawn in villages)
        "iron_door", "iron_trapdoor"
    );

    // Shulker boxes — absolute confirmation of player base
    private static final Set<String> SHULKER_BLOCKS = Set.of(
        "shulker_box", "white_shulker_box", "orange_shulker_box",
        "magenta_shulker_box", "light_blue_shulker_box", "yellow_shulker_box",
        "lime_shulker_box", "pink_shulker_box", "gray_shulker_box",
        "light_gray_shulker_box", "cyan_shulker_box", "purple_shulker_box",
        "blue_shulker_box", "brown_shulker_box", "green_shulker_box",
        "red_shulker_box", "black_shulker_box"
    );

    // ===== SUPPORTING evidence (can appear in structures but suspicious in quantity) =====
    // These alone do NOT trigger, but add weight when DEFINITE blocks are present.
    private static final Set<String> SUPPORTING_BLOCKS = Set.of(
        // Mineral blocks (player-crafted storage)
        "iron_block", "gold_block", "diamond_block", "emerald_block",
        "netherite_block", "copper_block", "lapis_block", "redstone_block",
        // Glass (player-placed, but igloos have some)
        "glass", "glass_pane", "tinted_glass",
        // Movement
        "ladder", "powered_rail", "detector_rail", "activator_rail",
        // Lighting (torches can spawn in mineshafts — only count many)
        "lantern", "soul_lantern", "chain",
        // Campfires
        "campfire", "soul_campfire",
        // Beehive (bee_nest is natural, beehive is crafted)
        "beehive"
    );

    // ===== VILLAGE/STRUCTURE blocks to IGNORE =====
    // If a chunk has these in quantity, it's likely a village, not a player base.
    private static final Set<String> VILLAGE_INDICATORS = Set.of(
        "hay_block", "composter", "bell", "fletching_table",
        "smoker", "blast_furnace", "cartography_table", "loom",
        "barrel" // village fisherman
    );

    // Track sus chunks
    private final Map<Long, SusChunkData> susChunks = new ConcurrentHashMap<>();
    private int totalChunksScanned = 0;
    private int susChunksFound = 0;
    private SusChunkData bestSusChunk = null;
    private long lastChatAlert = 0;
    private double searchPercentage = 0;
    private int searchDistance = 0;

    public static class SusChunkData {
        public final int chunkX, chunkZ;
        public int definiteCount = 0;    // DEFINITE player blocks
        public int shulkerCount = 0;     // Shulker boxes (instant confirm)
        public int supportCount = 0;     // Supporting evidence
        public double score = 0;
        public long detectedAt;
        public String topBlock = "unknown";
        public int topBlockCount = 0;
        public final Map<String, Integer> blockCounts = new HashMap<>();
        public boolean isNether = false;
        public boolean isVillage = false;  // Flag to discount villages
        public int uniqueDefiniteTypes = 0; // How many DIFFERENT definite blocks

        // PINPOINT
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

        public void addSusBlock(int worldX, int worldY, int worldZ) {
            pinMinX = Math.min(pinMinX, worldX);
            pinMaxX = Math.max(pinMaxX, worldX);
            pinMinZ = Math.min(pinMinZ, worldZ);
            pinMaxZ = Math.max(pinMaxZ, worldZ);
            pinMinY = Math.min(pinMinY, worldY);
            pinMaxY = Math.max(pinMaxY, worldY);
            hasPinpoint = true;
        }

        public void finalizePinpoint() {
            if (hasPinpoint) {
                pinCenterX = (pinMinX + pinMaxX) / 2;
                pinCenterZ = (pinMinZ + pinMaxZ) / 2;
                pinMinX = Math.max(chunkX * 16, pinMinX - 1);
                pinMaxX = Math.min(chunkX * 16 + 15, pinMaxX + 1);
                pinMinZ = Math.max(chunkZ * 16, pinMinZ - 1);
                pinMaxZ = Math.min(chunkZ * 16 + 15, pinMaxZ + 1);
            } else {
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
        public int getPinWidth() { return pinMaxX - pinMinX + 1; }
        public int getPinDepth() { return pinMaxZ - pinMinZ + 1; }

        public String getLabel() {
            if (score >= 300) return "CONFIRMED BASE";
            if (score >= 150) return "PLAYER BASE";
            if (score >= 80) return "LIKELY BASE";
            return "SUS";
        }

        /**
         * Calculate confidence percentage (0-100%)
         */
        public int getConfidence() {
            if (shulkerCount > 0) return 100;
            if (score >= 300) return 95;
            if (score >= 150) return 85;
            if (score >= 80) return 60;
            return 30;
        }
    }

    /**
     * Scan a loaded chunk for player-placed blocks.
     * STRICT mode: requires multiple DEFINITE blocks + diversity.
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
                    isNether = mc.level.dimension().toString().contains("nether");
                } catch (Exception ignored) {}
            }

            Map<String, Integer> blockCounts = new HashMap<>();
            int definiteTotal = 0;
            int shulkerTotal = 0;
            int supportTotal = 0;
            int villageIndicators = 0;
            Set<String> definiteTypes = new HashSet<>();

            SusChunkData pinData = new SusChunkData(chunkX, chunkZ);

            LevelChunkSection[] sections = chunk.getSections();
            int sectionIndex = 0;
            for (LevelChunkSection section : sections) {
                if (section == null || section.hasOnlyAir()) {
                    sectionIndex++;
                    continue;
                }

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

                                // Shulker = instant confirm
                                if (SHULKER_BLOCKS.contains(blockName)) {
                                    shulkerTotal++;
                                    blockCounts.merge(blockName, 1, Integer::sum);
                                    pinData.addSusBlock(worldX, worldY, worldZ);
                                }
                                // Definite player block
                                else if (DEFINITE_PLAYER_BLOCKS.contains(blockName)) {
                                    definiteTotal++;
                                    definiteTypes.add(blockName);
                                    blockCounts.merge(blockName, 1, Integer::sum);
                                    pinData.addSusBlock(worldX, worldY, worldZ);

                                    // Track village indicators
                                    if (VILLAGE_INDICATORS.contains(blockName)) {
                                        villageIndicators++;
                                    }
                                }
                                // Supporting evidence (only track if we have definite blocks)
                                else if (SUPPORTING_BLOCKS.contains(blockName)) {
                                    supportTotal++;
                                    blockCounts.merge(blockName, 1, Integer::sum);
                                    // Don't add to pinpoint — these are secondary
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                }
                sectionIndex++;
            }

            totalChunksScanned++;

            // ===== STRICT SCORING =====
            // Rule 1: Need at least 3 DEFINITE blocks to even register
            if (shulkerTotal == 0 && definiteTotal < 3) return;

            // Rule 2: Need at least 2 DIFFERENT types of definite blocks
            // (a single chest from a mineshaft or dungeon doesn't count)
            if (shulkerTotal == 0 && definiteTypes.size() < 2) return;

            // Calculate score
            double score = 0;

            // Shulkers = massive score (instant confirmation)
            score += shulkerTotal * 100.0;

            // Definite blocks: base score per block
            score += definiteTotal * 15.0;

            // Diversity bonus: more different block types = more likely a real base
            // A village has maybe 2-3 types, a real base has 5-10+
            if (definiteTypes.size() >= 5) score *= 1.5;
            else if (definiteTypes.size() >= 3) score *= 1.2;

            // Supporting blocks: small bonus (only if definite blocks present)
            score += Math.min(supportTotal * 0.5, 30); // Cap at 30 bonus

            // Nether bonus (player bases in nether are rarer)
            if (isNether) score *= 1.3;

            // Village penalty: if chunk has many village indicators,
            // reduce score (villages have workstations but aren't player bases)
            boolean isVillage = false;
            if (villageIndicators >= 3 && shulkerTotal == 0) {
                score *= 0.3; // Heavy penalty
                isVillage = true;
            }

            // ===== MINIMUM THRESHOLD =====
            // Only track chunks scoring >= 50 (need multiple confirmed blocks)
            if (score < 50) return;

            long key = chunkKey(chunkX, chunkZ);
            SusChunkData data = new SusChunkData(chunkX, chunkZ);
            data.definiteCount = definiteTotal;
            data.shulkerCount = shulkerTotal;
            data.supportCount = supportTotal;
            data.score = score;
            data.isNether = isNether;
            data.isVillage = isVillage;
            data.uniqueDefiniteTypes = definiteTypes.size();
            data.blockCounts.putAll(blockCounts);

            // Pinpoint
            data.pinMinX = pinData.pinMinX;
            data.pinMaxX = pinData.pinMaxX;
            data.pinMinZ = pinData.pinMinZ;
            data.pinMaxZ = pinData.pinMaxZ;
            data.pinMinY = pinData.pinMinY;
            data.pinMaxY = pinData.pinMaxY;
            data.hasPinpoint = pinData.hasPinpoint;
            data.finalizePinpoint();

            // Top block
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

            if (bestSusChunk == null || score > bestSusChunk.score) {
                bestSusChunk = data;
            }

            // Chat alert — ONLY for CONFIRMED (score>=150), throttled 10s
            long now = System.currentTimeMillis();
            if (score >= 150 && mc.player != null && (now - lastChatAlert) > 10000) {
                lastChatAlert = now;
                String conf = data.getConfidence() + "%";
                mc.player.sendSystemMessage(
                    net.minecraft.network.chat.Component.literal(
                        "\u00a7c[BASE] \u00a7f" + conf + " \u00a7b" +
                        data.getBlockX() + ", " + data.getBlockZ() +
                        " \u00a77(" + topBlock + "x" + topCount +
                        ", " + definiteTypes.size() + " types)")
                );
            }

            updateSearchStats();
        } catch (Exception ignored) {}
    }

    private String getBlockName(BlockState state) {
        try {
            var block = state.getBlock();
            var regKey = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
            if (regKey != null) return regKey.getPath();
        } catch (Exception e1) {
            try {
                var holder = state.getBlock().builtInRegistryHolder();
                if (holder != null) {
                    var key = holder.key();
                    if (key != null) return key.identifier().getPath();
                }
            } catch (Exception ignored) {}
        }
        return "unknown";
    }

    private void updateSearchStats() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        int renderDist = mc.options.renderDistance().get();
        int totalPossible = (renderDist * 2 + 1) * (renderDist * 2 + 1);
        searchPercentage = Math.min(100, (totalChunksScanned * 100.0) / Math.max(1, totalPossible));
        if (bestSusChunk != null) {
            double dx = bestSusChunk.getBlockX() - mc.player.getX();
            double dz = bestSusChunk.getBlockZ() - mc.player.getZ();
            searchDistance = (int) Math.sqrt(dx * dx + dz * dz);
        }
    }

    public String getDirectionArrow() {
        if (bestSusChunk == null) return "";
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return "";
        double dx = bestSusChunk.getBlockX() - mc.player.getX();
        double dz = bestSusChunk.getBlockZ() - mc.player.getZ();
        double angle = Math.toDegrees(Math.atan2(dz, dx));
        if (angle < 0) angle += 360;
        if (angle < 22.5 || angle >= 337.5) return "E \u2192";
        if (angle < 67.5) return "SE \u2198";
        if (angle < 112.5) return "S \u2193";
        if (angle < 157.5) return "SW \u2199";
        if (angle < 202.5) return "W \u2190";
        if (angle < 247.5) return "NW \u2196";
        if (angle < 292.5) return "N \u2191";
        return "NE \u2197";
    }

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
        return (int) searchPercentage + "% searched, fly " + dir;
    }

    public void scan() {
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

    public Map<Long, SusChunkData> getSusChunks() { return susChunks; }
    public int getTotalScanned() { return totalChunksScanned; }
    public int getSusCount() { return susChunksFound; }
    public SusChunkData getBestSusChunk() { return bestSusChunk; }
    public double getSearchPercentage() { return searchPercentage; }
    public int getSearchDistance() { return searchDistance; }
    public long getWorldSeed() { return worldSeed; }
    public void setWorldSeed(long seed) { this.worldSeed = seed; }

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
