package com.playermod.scanner;

import java.util.*;

/**
 * BlockUpdateLeakBypass v48 — UNPATCHABLE
 *
 * Most anti-freecam plugins mask CHUNK DATA (replacing blocks with air).
 * But they often FORGET to filter individual BLOCK UPDATE packets.
 *
 * When a player breaks/places blocks, opens doors, activates redstone,
 * the server sends ClientboundBlockUpdatePacket or ClientboundSectionBlocksUpdatePacket.
 * These are SEPARATE from chunk data and many plugins don't filter them.
 *
 * Even if they DO filter block updates, some updates MUST be sent
 * (water flow, fire spread, crop growth) or the world breaks.
 *
 * Any block update in an area that should be "masked air" = player activity.
 */
public class BlockUpdateLeakBypass {

    private static final BlockUpdateLeakBypass INSTANCE = new BlockUpdateLeakBypass();
    public static BlockUpdateLeakBypass getInstance() { return INSTANCE; }

    // Track block updates per chunk
    // Key = chunkPos encoded
    private final Map<Long, ChunkUpdateData> chunkUpdates = new HashMap<>();

    // Detection threshold
    private static final int MIN_UPDATES = 3;
    private static final long WINDOW_MS = 60_000; // 1 minute window
    private static final long EXPIRY_MS = 180_000; // 3 minute expiry

    // Detections
    private final List<BlockUpdateDetection> detections = new ArrayList<>();

    // Player Y level (updates below masked Y are most suspicious)
    private int maskedYLevel = 16; // DonutSMP default

    // Suspicious block types that indicate player activity
    private static final Set<String> PLAYER_BLOCKS = new HashSet<>(Arrays.asList(
            "chest", "trapped_chest", "barrel", "shulker_box",
            "furnace", "blast_furnace", "smoker",
            "hopper", "dropper", "dispenser",
            "piston", "sticky_piston", "piston_head",
            "redstone_wire", "redstone_torch", "repeater", "comparator",
            "lever", "stone_button", "oak_button",
            "iron_door", "oak_door", "spruce_door",
            "iron_trapdoor", "oak_trapdoor",
            "campfire", "soul_campfire",
            "brewing_stand", "enchanting_table",
            "anvil", "crafting_table",
            "beacon", "conduit",
            "note_block", "jukebox",
            "observer", "target",
            "lectern", "bell",
            "respawn_anchor", "lodestone"
    ));

    // Blocks that indicate farms
    private static final Set<String> FARM_BLOCKS = new HashSet<>(Arrays.asList(
            "wheat", "carrots", "potatoes", "beetroots",
            "melon_stem", "pumpkin_stem", "melon", "pumpkin",
            "sugar_cane", "bamboo", "cactus",
            "sweet_berry_bush", "cave_vines",
            "nether_wart", "cocoa",
            "spawner", "mob_spawner"
    ));

    public void onBlockUpdate(int x, int y, int z, String blockName) {
        int cx = x >> 4;
        int cz = z >> 4;
        long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);

        long now = System.currentTimeMillis();

        ChunkUpdateData data = chunkUpdates.computeIfAbsent(key,
                k -> new ChunkUpdateData(cx, cz));

        // Classify the update
        UpdateType type = UpdateType.NATURAL;
        if (PLAYER_BLOCKS.contains(blockName)) {
            type = UpdateType.PLAYER_BLOCK;
        } else if (FARM_BLOCKS.contains(blockName)) {
            type = UpdateType.FARM_BLOCK;
        } else if (y < maskedYLevel) {
            type = UpdateType.UNDERGROUND;
        }

        data.addUpdate(x, y, z, blockName, type, now);
    }

    public void onMultiBlockUpdate(int sectionX, int sectionY, int sectionZ, int count) {
        // SectionBlocksUpdate — multiple blocks changed at once in a chunk section
        // This is very suspicious in masked areas
        long key = ((long) sectionX << 32) | (sectionZ & 0xFFFFFFFFL);
        long now = System.currentTimeMillis();

        ChunkUpdateData data = chunkUpdates.computeIfAbsent(key,
                k -> new ChunkUpdateData(sectionX, sectionZ));

        // Multi-block updates are inherently suspicious
        for (int i = 0; i < count; i++) {
            data.addUpdate(sectionX * 16, sectionY * 16, sectionZ * 16,
                    "multi_update", UpdateType.MULTI_BLOCK, now);
        }
    }

    public void scan() {
        detections.clear();
        long now = System.currentTimeMillis();

        // Remove expired data
        chunkUpdates.entrySet().removeIf(e ->
                (now - e.getValue().lastUpdateMs) > EXPIRY_MS);

        for (ChunkUpdateData data : chunkUpdates.values()) {
            // Count recent updates
            int recentTotal = 0;
            int playerBlocks = 0;
            int farmBlocks = 0;
            int undergroundUpdates = 0;
            int multiBlockUpdates = 0;

            for (BlockUpdate update : data.updates) {
                if ((now - update.timestampMs) > WINDOW_MS) continue;
                recentTotal++;
                switch (update.type) {
                    case PLAYER_BLOCK: playerBlocks++; break;
                    case FARM_BLOCK: farmBlocks++; break;
                    case UNDERGROUND: undergroundUpdates++; break;
                    case MULTI_BLOCK: multiBlockUpdates++; break;
                    default: break;
                }
            }

            if (recentTotal < MIN_UPDATES) continue;

            // Calculate score
            double score = 0;
            score += playerBlocks * 8.0;      // Player blocks are very suspicious
            score += farmBlocks * 6.0;        // Farm blocks indicate base
            score += undergroundUpdates * 4.0; // Underground updates suspicious
            score += multiBlockUpdates * 5.0;  // Multi-block = redstone/piston
            score += Math.min(recentTotal, 20) * 1.5; // General activity bonus

            if (score < 15) continue;

            // Determine label
            String label;
            if (playerBlocks >= 3) label = "ACTIVE PLAYER";
            else if (farmBlocks >= 3) label = "FARM ACTIVITY";
            else if (multiBlockUpdates >= 3) label = "REDSTONE/PISTON";
            else if (undergroundUpdates >= 3) label = "UNDERGROUND LEAK";
            else label = "BLOCK UPDATES";

            boolean highConf = (playerBlocks >= 2 || farmBlocks >= 2) && recentTotal >= 5;

            int centerX = data.chunkX * 16 + 8;
            int centerZ = data.chunkZ * 16 + 8;

            String detail = String.format("updates=%d player=%d farm=%d under=%d multi=%d",
                    recentTotal, playerBlocks, farmBlocks, undergroundUpdates, multiBlockUpdates);

            detections.add(new BlockUpdateDetection(
                    data.chunkX, data.chunkZ, centerX, 30, centerZ,
                    score, recentTotal, label, detail, highConf
            ));
        }

        // Sort by score
        detections.sort((a, b) -> Double.compare(b.score, a.score));
        if (detections.size() > 20) {
            detections.subList(20, detections.size()).clear();
        }
    }

    public List<BlockUpdateDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }

    public void resetAll() {
        chunkUpdates.clear();
        detections.clear();
    }

    // ── Inner classes ──

    private enum UpdateType {
        NATURAL, PLAYER_BLOCK, FARM_BLOCK, UNDERGROUND, MULTI_BLOCK
    }

    private static class BlockUpdate {
        final int x, y, z;
        final String blockName;
        final UpdateType type;
        final long timestampMs;

        BlockUpdate(int x, int y, int z, String name, UpdateType type, long ts) {
            this.x = x; this.y = y; this.z = z;
            this.blockName = name; this.type = type; this.timestampMs = ts;
        }
    }

    private static class ChunkUpdateData {
        final int chunkX, chunkZ;
        final List<BlockUpdate> updates = new ArrayList<>();
        long lastUpdateMs;

        ChunkUpdateData(int cx, int cz) {
            this.chunkX = cx; this.chunkZ = cz;
        }

        void addUpdate(int x, int y, int z, String name, UpdateType type, long ts) {
            updates.add(new BlockUpdate(x, y, z, name, type, ts));
            lastUpdateMs = ts;
            // Keep only recent
            if (updates.size() > 100) {
                updates.subList(0, updates.size() - 100).clear();
            }
        }
    }

    public static class BlockUpdateDetection {
        public final int chunkX, chunkZ;
        public final int centerX, centerY, centerZ;
        public final double score;
        public final int updateCount;
        public final String label;
        public final String detail;
        public final boolean highConf;

        public BlockUpdateDetection(int cx, int cz, int x, int y, int z,
                                     double score, int updates,
                                     String label, String detail, boolean highConf) {
            this.chunkX = cx; this.chunkZ = cz;
            this.centerX = x; this.centerY = y; this.centerZ = z;
            this.score = score; this.updateCount = updates;
            this.label = label; this.detail = detail; this.highConf = highConf;
        }
    }
}
