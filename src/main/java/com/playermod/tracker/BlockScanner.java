package com.playermod.tracker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * BlockScanner — Sober-style activity detection.
 *
 * Instead of relying solely on chunk loading patterns (unreliable),
 * this scans the ACTUAL BLOCK DATA inside loaded chunks for signs
 * of player activity.
 *
 * Categories of player activity:
 * 1. LIGHT — torches, lanterns, glowstone, sea lanterns, end rods
 * 2. CRAFTING — crafting tables, anvils, smithing tables, grindstones
 * 3. STORAGE — chests, barrels, shulker boxes, ender chests
 * 4. LIVING — beds, doors, trapdoors, signs, banners
 * 5. REDSTONE — redstone wire, repeaters, comparators, pistons, hoppers, dispensers
 * 6. BREWING — brewing stands, enchanting tables, cauldrons
 * 7. FARMING — farmland, composters, beehives
 * 8. STRUCTURE — stairs, slabs, fences, walls (placed by player = modified chunk)
 *
 * A chunk with 2+ categories = player activity confirmed.
 * A chunk with 3+ categories = strong base indicator.
 */
public class BlockScanner {

    private static final BlockScanner INSTANCE = new BlockScanner();
    public static BlockScanner getInstance() { return INSTANCE; }

    // Results: chunk -> activity data
    private final ConcurrentHashMap<ChunkPos, ChunkActivity> activityMap = new ConcurrentHashMap<>();

    // Queue of chunks to scan (process 1 per tick to avoid lag)
    private final LinkedList<ChunkPos> scanQueue = new LinkedList<>();
    private final Set<ChunkPos> scannedChunks = ConcurrentHashMap.newKeySet();

    // Scan range
    private static final int SCAN_RANGE = 12; // chunks
    private static final int MIN_CATEGORIES_FOR_ACTIVITY = 2;
    private static final int MIN_Y = -64; // Scan below y=0 mainly
    private static final int MAX_Y = 0;   // Hidden players are below y=0

    // Rescan interval (don't re-scan same chunk too often)
    private static final long RESCAN_COOLDOWN = 600; // 30 sec

    public void tick(Minecraft mc) {
        if (mc.level == null || mc.player == null) return;

        long tick = mc.level.getGameTime();
        ChunkPos playerChunk = mc.player.chunkPosition();

        // Queue nearby chunks for scanning
        if (tick % 20 == 0) { // Every second, queue new chunks
            for (int dx = -SCAN_RANGE; dx <= SCAN_RANGE; dx++) {
                for (int dz = -SCAN_RANGE; dz <= SCAN_RANGE; dz++) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dz));
                    if (dist < 3) continue; // Skip self (3 chunk radius)
                    ChunkPos cp = new ChunkPos(playerChunk.x() + dx, playerChunk.z() + dz);
                    if (!scannedChunks.contains(cp) && !scanQueue.contains(cp)) {
                        try {
                            if (mc.level.getChunkSource().hasChunk(cp.x(), cp.z())) {
                                scanQueue.add(cp);
                            }
                        } catch (Exception ignored) {}
                    }
                }
            }
        }

        // Process 2 chunks per tick (balanced performance)
        for (int i = 0; i < 2 && !scanQueue.isEmpty(); i++) {
            ChunkPos cp = scanQueue.poll();
            if (cp != null && !scannedChunks.contains(cp)) {
                scanChunk(mc.level, cp, tick);
                scannedChunks.add(cp);
            }
        }

        // Clean old data
        if (tick % 1200 == 0) {
            activityMap.entrySet().removeIf(e -> tick - e.getValue().scanTick > 12000);
            // Allow re-scanning of chunks we've moved away from
            scannedChunks.removeIf(cp -> {
                int dist = Math.max(
                    Math.abs(cp.x() - playerChunk.x()),
                    Math.abs(cp.z() - playerChunk.z())
                );
                return dist > SCAN_RANGE + 2;
            });
        }
    }

    private void scanChunk(ClientLevel level, ChunkPos cp, long tick) {
        try {
            LevelChunk chunk = level.getChunk(cp.x(), cp.z());
            if (chunk == null) return;

            Set<String> categories = new HashSet<>();
            int totalActivityBlocks = 0;
            Map<String, Integer> categoryCounts = new HashMap<>();

            // Scan relevant Y levels (underground, below deepslate layer)
            for (int y = MIN_Y; y < MAX_Y; y++) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        BlockState state = chunk.getBlockState(new BlockPos(
                            cp.getMinBlockX() + x, y, cp.getMinBlockZ() + z));
                        Block block = state.getBlock();

                        String cat = categorize(block);
                        if (cat != null) {
                            categories.add(cat);
                            categoryCounts.merge(cat, 1, Integer::sum);
                            totalActivityBlocks++;
                        }
                    }
                }
            }

            if (categories.size() >= MIN_CATEGORIES_FOR_ACTIVITY) {
                ChunkActivity activity = new ChunkActivity();
                activity.pos = cp;
                activity.categories = categories;
                activity.categoryCounts = categoryCounts;
                activity.totalBlocks = totalActivityBlocks;
                activity.scanTick = tick;
                activity.categoryCount = categories.size();
                activityMap.put(cp, activity);
            }
        } catch (Exception ignored) {
            // Chunk not fully loaded or other error — skip
        }
    }

    /**
     * Categorize a block into an activity type.
     * Returns null if the block is natural/not player-placed.
     */
    private String categorize(Block block) {
        // LIGHT sources (player-placed)
        if (block instanceof TorchBlock ||
            block instanceof WallTorchBlock ||
            block instanceof LanternBlock) return "LIGHT";
        if (block == Blocks.GLOWSTONE ||
            block == Blocks.SEA_LANTERN ||
            block == Blocks.SHROOMLIGHT ||
            block == Blocks.END_ROD ||
            block == Blocks.JACK_O_LANTERN) return "LIGHT";

        // CRAFTING stations
        if (block == Blocks.CRAFTING_TABLE ||
            block instanceof AnvilBlock ||
            block == Blocks.SMITHING_TABLE ||
            block == Blocks.GRINDSTONE ||
            block == Blocks.STONECUTTER ||
            block == Blocks.LOOM ||
            block == Blocks.CARTOGRAPHY_TABLE ||
            block == Blocks.FLETCHING_TABLE) return "CRAFTING";

        // STORAGE
        if (block instanceof ChestBlock ||
            block == Blocks.BARREL ||
            block instanceof ShulkerBoxBlock ||
            block == Blocks.ENDER_CHEST) return "STORAGE";

        // LIVING quarters
        if (block instanceof BedBlock ||
            block instanceof DoorBlock ||
            block instanceof TrapDoorBlock ||
            block instanceof SignBlock ||
            block instanceof WallSignBlock ||
            block instanceof BannerBlock ||
            block instanceof WallBannerBlock) return "LIVING";

        // REDSTONE
        if (block == Blocks.REDSTONE_WIRE ||
            block instanceof RepeaterBlock ||
            block instanceof ComparatorBlock ||
            block == Blocks.PISTON || block == Blocks.STICKY_PISTON ||
            block instanceof HopperBlock ||
            block instanceof DispenserBlock ||
            block instanceof DropperBlock ||
            block instanceof ObserverBlock ||
            block == Blocks.REDSTONE_LAMP ||
            block instanceof LeverBlock ||
            block instanceof ButtonBlock) return "REDSTONE";

        // BREWING / enchanting
        if (block == Blocks.BREWING_STAND ||
            block == Blocks.ENCHANTING_TABLE ||
            block instanceof CauldronBlock) return "BREWING";

        // FARMING
        if (block == Blocks.FARMLAND ||
            block == Blocks.COMPOSTER ||
            block instanceof BeehiveBlock) return "FARMING";

        // FURNACES (smelting = active base)
        if (block instanceof AbstractFurnaceBlock) return "SMELTING";

        return null;
    }

    /**
     * Get all chunks with detected player activity.
     */
    public Map<ChunkPos, ChunkActivity> getActivityChunks() {
        return Collections.unmodifiableMap(activityMap);
    }

    /**
     * Get chunks with strong activity (3+ categories).
     */
    public Set<ChunkPos> getStrongActivityChunks() {
        Set<ChunkPos> strong = new HashSet<>();
        for (Map.Entry<ChunkPos, ChunkActivity> e : activityMap.entrySet()) {
            if (e.getValue().categoryCount >= 3) {
                strong.add(e.getKey());
            }
        }
        return strong;
    }

    /**
     * Check if there's activity near a position.
     */
    public boolean hasActivityNear(ChunkPos center, int radius) {
        for (ChunkPos cp : activityMap.keySet()) {
            if (Math.abs(cp.x() - center.x()) <= radius &&
                Math.abs(cp.z() - center.z()) <= radius) {
                return true;
            }
        }
        return false;
    }

    /**
     * Get the best activity chunk (most categories, closest to center).
     */
    public ChunkPos getBestActivityChunk(ChunkPos playerChunk) {
        ChunkPos best = null;
        int bestScore = 0;
        for (Map.Entry<ChunkPos, ChunkActivity> e : activityMap.entrySet()) {
            ChunkPos cp = e.getKey();
            int dist = Math.max(Math.abs(cp.x() - playerChunk.x()),
                                Math.abs(cp.z() - playerChunk.z()));
            if (dist < 3 || dist > SCAN_RANGE) continue;
            // Score = categories * 10 - distance (prefer more categories, closer)
            int score = e.getValue().categoryCount * 10 - dist;
            if (score > bestScore) {
                bestScore = score;
                best = cp;
            }
        }
        return best;
    }

    public ChunkActivity getActivity(ChunkPos cp) {
        return activityMap.get(cp);
    }

    public void reset() {
        activityMap.clear();
        scanQueue.clear();
        scannedChunks.clear();
    }

    public int getScannedCount() { return scannedChunks.size(); }
    public int getActivityCount() { return activityMap.size(); }

    public static class ChunkActivity {
        public ChunkPos pos;
        public Set<String> categories;
        public Map<String, Integer> categoryCounts;
        public int totalBlocks;
        public long scanTick;
        public int categoryCount;

        public String getCategorySummary() {
            StringBuilder sb = new StringBuilder();
            for (String cat : categories) {
                if (sb.length() > 0) sb.append("+");
                sb.append(cat.substring(0, 1)); // First letter
            }
            return sb.toString();
        }
    }
}
