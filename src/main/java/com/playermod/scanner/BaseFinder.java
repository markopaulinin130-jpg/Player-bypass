package com.playermod.scanner;

import com.playermod.anticheat.StealthMode;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
// ChunkPos used only as record accessor — key math done locally
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * BaseFinder v12 — Real base finding engine.
 *
 * Uses three proven techniques:
 * 1. NewChunks (fluid-flow detection) — detects freshly generated chunks
 *    Old chunks = someone has been there before = follow the trail to bases
 * 2. Block Scoring — scores chunks for player-made blocks (torches, crafting tables, etc.)
 * 3. Activity Tracking — counts block updates per chunk, high activity = player nearby
 *
 * DonutSMP's AntiFreecam hides underground block entities from surface players,
 * so we DON'T rely on getBlockEntities() — we use chunk-level signals instead.
 */
public class BaseFinder {

    private static final BaseFinder INSTANCE = new BaseFinder();

    // === NewChunks tracking ===
    private final Set<Long> newChunks = ConcurrentHashMap.newKeySet();

    // === All chunks we've loaded ===
    private final Set<Long> allSeen = ConcurrentHashMap.newKeySet();

    // === Block scoring per chunk ===
    private final Map<Long, Integer> chunkScores = new ConcurrentHashMap<>();

    // === Activity tracking (block updates per chunk) ===
    private final Map<Long, Integer> blockUpdates = new ConcurrentHashMap<>();

    // === Results — top chunks worth investigating ===
    private final List<ChunkResult> topResults = new CopyOnWriteArrayList<>();

    // === Trail detection ===
    private double trailAngle = 0;
    private int trailLength = 0;

    // === Teleport detection ===
    private BlockPos lastPos = null;
    private long tickCount = 0;

    // === Stats ===
    private int totalBlockScore = 0;

    // === Chunk key helpers (ChunkPos is a record in MC 26.3, no toLong/asLong) ===
    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
    private static int keyX(long key) { return (int) (key >> 32); }
    private static int keyZ(long key) { return (int) key; }

    // Block score lookup (static for fast access)
    private static final Map<Block, Integer> SCORES = new HashMap<>();

    static {
        // ============================================================
        // ONLY blocks that NEVER generate naturally in vanilla MC.
        // Mineshafts have torches/rails/chests — those are EXCLUDED.
        // Villages have furnaces/crafting tables/beds — those are EXCLUDED.
        // Dungeons have chests — EXCLUDED.
        // Jungle temples have redstone — EXCLUDED.
        //
        // If a block appears in ANY generated structure, it scores 0.
        // ============================================================

        // === GUARANTEED PLAYER (never in any structure) ===
        SCORES.put(Blocks.BEACON, 50);
        SCORES.put(Blocks.CONDUIT, 40);
        SCORES.put(Blocks.LODESTONE, 35);
        SCORES.put(Blocks.RESPAWN_ANCHOR, 35);
        SCORES.put(Blocks.ENDER_CHEST, 30);
        SCORES.put(Blocks.ENCHANTING_TABLE, 25);

        // === VERY LIKELY PLAYER (extremely rare in structures) ===
        SCORES.put(Blocks.ANVIL, 15);
        SCORES.put(Blocks.CHIPPED_ANVIL, 15);
        SCORES.put(Blocks.DAMAGED_ANVIL, 15);
        SCORES.put(Blocks.DROPPER, 12);
        SCORES.put(Blocks.OBSERVER, 12);
        SCORES.put(Blocks.COMPARATOR, 10);
        SCORES.put(Blocks.DAYLIGHT_DETECTOR, 10);
        SCORES.put(Blocks.TARGET, 8);
        SCORES.put(Blocks.JUKEBOX, 8);
        SCORES.put(Blocks.NOTE_BLOCK, 5);
        SCORES.put(Blocks.CAMPFIRE, 6);
        SCORES.put(Blocks.SOUL_CAMPFIRE, 6);

        // === MODERATE CONFIDENCE (appear in some structures but uncommon) ===
        SCORES.put(Blocks.BARREL, 6);  // fisher villager
        SCORES.put(Blocks.HOPPER, 5);
        SCORES.put(Blocks.STICKY_PISTON, 5);
        SCORES.put(Blocks.STONECUTTER, 4);
        SCORES.put(Blocks.GRINDSTONE, 4);
        SCORES.put(Blocks.LOOM, 3);
        SCORES.put(Blocks.CARTOGRAPHY_TABLE, 3);
        SCORES.put(Blocks.FLETCHING_TABLE, 3);
        SCORES.put(Blocks.LADDER, 1); // strongholds have them, but rare
        SCORES.put(Blocks.FARMLAND, 2);

        // === ZERO SCORE — these appear in generated structures ===
        // Torch, Wall Torch, Soul Torch — mineshafts
        // Rail, Powered Rail, Detector Rail, Activator Rail — mineshafts
        // Chest, Trapped Chest — dungeons, temples, mineshafts
        // Crafting Table, Furnace — villages, igloos
        // Blast Furnace, Smoker, Smithing Table — villages
        // Bed (all colors) — villages, igloos
        // Lantern — villages, bastion remnants
        // Obsidian, Crying Obsidian — ruined portals
        // Brewing Stand — igloos, end ships
        // Lectern — villages
        // Bell — villages
        // Composter — villages
        // Lever, Tripwire Hook — jungle temples
        // Dispenser, Piston — jungle temples
        // Repeater, Redstone Wire — jungle temples
        // Flower Pot — villages, woodland mansions
    }

    public static BaseFinder getInstance() {
        return INSTANCE;
    }

    public void init() {
        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            try {
                onChunkLoad(chunk);
            } catch (Exception e) {
                // Silently ignore — don't crash the game
            }
        });
    }

    // ==========================================
    // CHUNK LOAD — scan for player-made blocks
    // ==========================================

    private void onChunkLoad(LevelChunk chunk) {
        long key = chunkKey(chunk.getPos().x(), chunk.getPos().z());

        // Skip spawn area (SpawnStash fake chests trap)
        int cx = chunk.getPos().x();
        int cz = chunk.getPos().z();
        if (StealthMode.isNearSpawn(cx, cz)) return;

        allSeen.add(key);

        // Only score once per chunk
        if (!chunkScores.containsKey(key)) {
            int score = scoreChunk(chunk);
            if (score > 0) {
                chunkScores.put(key, score);
            }
        }
    }

    // ==========================================
    // BLOCK UPDATE — NewChunks fluid detection + activity
    // ==========================================

    public void onBlockUpdate(BlockPos pos, BlockState state) {
        int chunkX = pos.getX() >> 4;
        int chunkZ = pos.getZ() >> 4;
        long chunkKey = chunkKey(chunkX, chunkZ);

        // Skip spawn
        if (StealthMode.isNearSpawn(chunkX, chunkZ)) return;

        // --- Activity tracking ---
        blockUpdates.merge(chunkKey, 1, Integer::sum);

        // --- NewChunks: fluid flow at chunk boundaries ---
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty() && !fluid.isSource()) {
            // Non-source (flowing) fluid detected
            int localX = pos.getX() & 15;
            int localZ = pos.getZ() & 15;

            // At a chunk boundary? (edge columns)
            if (localX == 0 || localX == 15 || localZ == 0 || localZ == 15) {
                // This chunk was just generated — fluid is flowing from an adjacent chunk
                newChunks.add(chunkKey);
            }
        }
    }

    // ==========================================
    // TICK — update results, detect teleport
    // ==========================================

    public void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) return;
        tickCount++;

        BlockPos currentPos = mc.player.blockPosition();

        // Auto-reset on teleport (>128 blocks in one tick)
        if (lastPos != null) {
            double dist = Math.sqrt(lastPos.distSqr(currentPos));
            if (dist > 128) {
                resetAll();
                if (mc.player != null) {
                    mc.player.sendSystemMessage(
                        net.minecraft.network.chat.Component.literal(
                            "\u00a7e[BaseFinder] \u00a7fAuto-reset (teleport detected)")
                    );
                }
            }
        }
        lastPos = currentPos;

        // Update results every second (20 ticks)
        if (tickCount % 20 == 0) {
            updateResults(currentPos);
        }
    }

    // ==========================================
    // RESULTS — combine all signals into ranked chunks
    // ==========================================

    private void updateResults(BlockPos playerPos) {
        topResults.clear();
        double px = playerPos.getX();
        double pz = playerPos.getZ();

        // Combine scores from all detection methods
        Map<Long, Double> combined = new HashMap<>();

        for (Long key : allSeen) {
            int cx = keyX(key);
            int cz = keyZ(key);

            double score = 0;

            // 1. Block score
            Integer bs = chunkScores.get(key);
            if (bs != null) score += bs;

            // 2. Activity bonus — ONLY if chunk also has player blocks
            //    Natural caves produce thousands of block updates (water/lava flow)
            //    So activity alone means nothing
            Integer updates = blockUpdates.get(key);
            if (updates != null && updates > 50 && score > 0) {
                score += Math.min(updates * 0.1, 10);
            }

            // 3. Old chunk bonus — only matters if chunk has SOME player blocks
            if (!newChunks.contains(key) && score > 0) {
                score += 2;
            }

            // 4. PENALTY for new chunks — freshly generated, no player trail
            if (newChunks.contains(key)) {
                score *= 0.05;
            }

            // Only keep chunks with real player block evidence
            if (score >= 5) {
                combined.put(key, score);
            }
        }

        // Sort by score descending, take top 20
        List<Map.Entry<Long, Double>> sorted = new ArrayList<>(combined.entrySet());
        sorted.sort(Map.Entry.<Long, Double>comparingByValue().reversed());

        int count = 0;
        for (Map.Entry<Long, Double> entry : sorted) {
            if (count >= 20) break;
            long key = entry.getKey();
            int cx = keyX(key);
            int cz = keyZ(key);
            int blockX = cx * 16 + 8;
            int blockZ = cz * 16 + 8;
            double dist = Math.sqrt((blockX - px) * (blockX - px) + (blockZ - pz) * (blockZ - pz));

            topResults.add(new ChunkResult(
                cx, cz, entry.getValue(), dist,
                newChunks.contains(key),
                blockUpdates.getOrDefault(key, 0),
                chunkScores.getOrDefault(key, 0)
            ));
            count++;
        }

        // Detect old chunk trail direction
        detectTrail(px, pz);
    }

    // ==========================================
    // TRAIL DETECTION — find direction of old chunk clusters
    // ==========================================

    private void detectTrail(double px, double pz) {
        // Find the direction where most OLD (non-new) scored chunks cluster
        double sumDx = 0, sumDz = 0;
        int trailCount = 0;

        for (Long key : allSeen) {
            if (newChunks.contains(key)) continue; // skip new chunks
            Integer score = chunkScores.get(key);
            if (score == null || score < 5) continue; // only consider scored old chunks

            int cx = keyX(key);
            int cz = keyZ(key);
            double dx = (cx * 16 + 8) - px;
            double dz = (cz * 16 + 8) - pz;
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (dist < 16) continue; // skip chunks we're standing in

            // Weight by score, normalize by distance
            double weight = score / Math.max(dist, 1);
            sumDx += dx * weight;
            sumDz += dz * weight;
            trailCount++;
        }

        if (trailCount > 0) {
            trailAngle = Math.atan2(sumDz, sumDx) * 180 / Math.PI;
            trailLength = trailCount;
        } else {
            trailLength = 0;
        }
    }

    // ==========================================
    // BLOCK SCORING — score a chunk for player-made blocks
    // ==========================================

    private int scoreChunk(LevelChunk chunk) {
        int score = 0;

        for (LevelChunkSection section : chunk.getSections()) {
            if (section == null || section.hasOnlyAir()) continue;

            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = 0; y < 16; y++) {
                        BlockState state = section.getStates().get(x, y, z);
                        score += getBlockScore(state);
                    }
                }
            }
        }

        return score;
    }

    private int getBlockScore(BlockState state) {
        Block block = state.getBlock();

        // Fast lookup from pre-built map
        Integer s = SCORES.get(block);
        if (s != null) return s;

        // Check by registry name for variant blocks
        // ONLY guaranteed player-placed variants — no beds/signs/doors (villages)
        try {
            String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
            if (path.contains("shulker_box")) return 40;  // NEVER generated naturally
            if (path.contains("glazed_terracotta")) return 8; // never generated
            if (path.contains("_banner")) return 5;  // rarely in structures
            if (path.contains("_candle")) return 3;  // never generated
            // Beds, signs, doors, buttons, pressure plates, trapdoors, fence gates,
            // carpets → all appear in villages/structures → SCORE 0
        } catch (Exception ignored) {}

        return 0;
    }

    // ==========================================
    // RESET
    // ==========================================

    public void resetAll() {
        newChunks.clear();
        allSeen.clear();
        chunkScores.clear();
        blockUpdates.clear();
        topResults.clear();
        trailLength = 0;
        lastPos = null;
        totalBlockScore = 0;
    }

    // ==========================================
    // GETTERS FOR HUD
    // ==========================================

    public List<ChunkResult> getTopResults() { return topResults; }
    public int getNewChunkCount() { return newChunks.size(); }
    public int getOldChunkCount() { return allSeen.size() - newChunks.size(); }
    public int getTotalScanned() { return allSeen.size(); }
    public double getTrailAngle() { return trailAngle; }
    public int getTrailLength() { return trailLength; }

    public boolean isNewChunk(int cx, int cz) {
        return newChunks.contains(chunkKey(cx, cz));
    }

    // ==========================================
    // DIRECTION HELPER
    // ==========================================

    public static String directionArrow(double angle) {
        // angle in degrees: 0=East, 90=South, 180=West, -90=North
        if (angle >= -22.5 && angle < 22.5)   return "\u2192";   // → E
        if (angle >= 22.5 && angle < 67.5)    return "\u2198";   // ↘ SE
        if (angle >= 67.5 && angle < 112.5)   return "\u2193";   // ↓ S
        if (angle >= 112.5 && angle < 157.5)  return "\u2199";   // ↙ SW
        if (angle >= 157.5 || angle < -157.5) return "\u2190";   // ← W
        if (angle >= -157.5 && angle < -112.5) return "\u2196";  // ↖ NW
        if (angle >= -112.5 && angle < -67.5) return "\u2191";   // ↑ N
        if (angle >= -67.5 && angle < -22.5)  return "\u2197";   // ↗ NE
        return "?";
    }

    public static String directionName(double angle) {
        if (angle >= -22.5 && angle < 22.5)   return "E";
        if (angle >= 22.5 && angle < 67.5)    return "SE";
        if (angle >= 67.5 && angle < 112.5)   return "S";
        if (angle >= 112.5 && angle < 157.5)  return "SW";
        if (angle >= 157.5 || angle < -157.5) return "W";
        if (angle >= -157.5 && angle < -112.5) return "NW";
        if (angle >= -112.5 && angle < -67.5) return "N";
        if (angle >= -67.5 && angle < -22.5)  return "NE";
        return "?";
    }

    // ==========================================
    // RESULT RECORD
    // ==========================================

    public static class ChunkResult {
        public final int cx, cz;
        public final double score;
        public final double distance;
        public final boolean isNew;
        public final int updates;
        public final int blockScore;

        public ChunkResult(int cx, int cz, double score, double distance,
                           boolean isNew, int updates, int blockScore) {
            this.cx = cx;
            this.cz = cz;
            this.score = score;
            this.distance = distance;
            this.isNew = isNew;
            this.updates = updates;
            this.blockScore = blockScore;
        }

        public int blockX() { return cx * 16 + 8; }
        public int blockZ() { return cz * 16 + 8; }
    }
}
