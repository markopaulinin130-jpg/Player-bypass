package com.playermod.scanner;

import com.playermod.anticheat.StealthMode;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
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
 * BaseFinder v14 — Dug check + player finder.
 *
 * Detection engine:
 * 1. DUG CHECK — analyzes underground chunks for player modifications
 *    (placed blocks, unnatural air pockets, flat floors, tunnels)
 *    Progressive narrowing: centroid converges on base as you explore
 * 2. Spawner Finder — scans loaded chunks for mob spawners
 * 3. NewChunks — fluid-flow detection at chunk boundaries
 * 4. Block Scoring — player-only blocks per chunk
 * 5. Light Change Detection — tracks light updates from player activity
 * 6. Player Finder — combines ALL signals (dug + spawner + light + blocks)
 *
 * DonutSMP seed: 6608149111735331168
 */
public class BaseFinder {

    private static final BaseFinder INSTANCE = new BaseFinder();

    /** DonutSMP overworld seed (from Specter Client source). */
    public static final long DONUT_SEED = 6608149111735331168L;

    // === DUG CHECKER ===
    private final DugChecker dugChecker = new DugChecker();

    // === NewChunks tracking ===
    private final Set<Long> newChunks = ConcurrentHashMap.newKeySet();

    // === All chunks we've loaded ===
    private final Set<Long> allSeen = ConcurrentHashMap.newKeySet();

    // === Block scoring per chunk ===
    private final Map<Long, Integer> chunkScores = new ConcurrentHashMap<>();

    // === Activity tracking (block updates per chunk) ===
    private final Map<Long, Integer> blockUpdates = new ConcurrentHashMap<>();

    // === SPAWNER FINDER ===
    private final Set<Long> spawnerPositions = ConcurrentHashMap.newKeySet(); // BlockPos.asLong values
    private final Map<Long, Integer> spawnersByChunk = new ConcurrentHashMap<>(); // chunk key → count

    // === LIGHT CHANGE DETECTION ===
    // Tracks light-level block updates per chunk — players cause these by placing/breaking torches
    private final Map<Long, Integer> lightChanges = new ConcurrentHashMap<>();
    // Tracks rapid light changes (within short time window) — strong player signal
    private final Map<Long, long[]> lightChangeTimestamps = new ConcurrentHashMap<>();
    private static final int LIGHT_WINDOW_MS = 10000; // 10 second window
    private static final int RAPID_LIGHT_THRESHOLD = 3; // 3+ changes in window = player

    // === PLAYER FINDER — combines all signals ===
    private final List<PlayerFind> playerFinds = new CopyOnWriteArrayList<>();

    // === Results — top chunks worth investigating ===
    private final List<ChunkResult> topResults = new CopyOnWriteArrayList<>();

    // === Trail detection ===
    private double trailAngle = 0;
    private int trailLength = 0;

    // === Teleport detection ===
    private BlockPos lastPos = null;
    private long tickCount = 0;

    // === Chunk key helpers ===
    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
    private static int keyX(long key) { return (int) (key >> 32); }
    private static int keyZ(long key) { return (int) key; }

    // Block score lookup
    private static final Map<Block, Integer> SCORES = new HashMap<>();

    // Light-emitting blocks (placing/breaking these = strong player signal)
    private static final Set<Block> LIGHT_BLOCKS = new HashSet<>();

    static {
        // === GUARANTEED PLAYER (never in any structure) ===
        SCORES.put(Blocks.BEACON, 50);
        SCORES.put(Blocks.CONDUIT, 40);
        SCORES.put(Blocks.LODESTONE, 35);
        SCORES.put(Blocks.RESPAWN_ANCHOR, 35);
        SCORES.put(Blocks.ENDER_CHEST, 30);
        SCORES.put(Blocks.ENCHANTING_TABLE, 25);

        // === VERY LIKELY PLAYER ===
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

        // === MODERATE CONFIDENCE ===
        SCORES.put(Blocks.BARREL, 6);
        SCORES.put(Blocks.HOPPER, 5);
        SCORES.put(Blocks.STICKY_PISTON, 5);
        SCORES.put(Blocks.STONECUTTER, 4);
        SCORES.put(Blocks.GRINDSTONE, 4);
        SCORES.put(Blocks.LOOM, 3);
        SCORES.put(Blocks.CARTOGRAPHY_TABLE, 3);
        SCORES.put(Blocks.FLETCHING_TABLE, 3);
        SCORES.put(Blocks.LADDER, 1);
        SCORES.put(Blocks.FARMLAND, 2);

        // === LIGHT-EMITTING BLOCKS ===
        LIGHT_BLOCKS.add(Blocks.TORCH);
        LIGHT_BLOCKS.add(Blocks.WALL_TORCH);
        LIGHT_BLOCKS.add(Blocks.SOUL_TORCH);
        LIGHT_BLOCKS.add(Blocks.SOUL_WALL_TORCH);
        LIGHT_BLOCKS.add(Blocks.LANTERN);
        LIGHT_BLOCKS.add(Blocks.SOUL_LANTERN);
        LIGHT_BLOCKS.add(Blocks.GLOWSTONE);
        LIGHT_BLOCKS.add(Blocks.SEA_LANTERN);
        LIGHT_BLOCKS.add(Blocks.REDSTONE_LAMP);
        LIGHT_BLOCKS.add(Blocks.SHROOMLIGHT);
        LIGHT_BLOCKS.add(Blocks.END_ROD);
        LIGHT_BLOCKS.add(Blocks.CAMPFIRE);
        LIGHT_BLOCKS.add(Blocks.SOUL_CAMPFIRE);
        LIGHT_BLOCKS.add(Blocks.JACK_O_LANTERN);
    }

    public static BaseFinder getInstance() {
        return INSTANCE;
    }

    public void init() {
        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            try {
                onChunkLoad(chunk);
            } catch (Exception e) {
                // Silently ignore
            }
        });
    }

    // ==========================================
    // CHUNK LOAD — scan for spawners + player blocks
    // ==========================================

    private void onChunkLoad(LevelChunk chunk) {
        int cx = chunk.getPos().x();
        int cz = chunk.getPos().z();
        long key = chunkKey(cx, cz);

        if (StealthMode.isNearSpawn(cx, cz)) return;

        allSeen.add(key);

        // Run dug check on underground chunks
        try {
            dugChecker.analyzeChunk(chunk);
        } catch (Exception ignored) {}

        // Score + scan spawners (only once per chunk)
        if (!chunkScores.containsKey(key)) {
            int score = 0;
            int spawnerCount = 0;

            for (LevelChunkSection section : chunk.getSections()) {
                if (section == null || section.hasOnlyAir()) continue;

                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        for (int y = 0; y < 16; y++) {
                            BlockState state = section.getStates().get(x, y, z);
                            Block block = state.getBlock();

                            // Spawner check
                            if (block == Blocks.SPAWNER) {
                                spawnerCount++;
                                // We don't need exact Y for counting — just count them
                            }

                            // Block score
                            score += getBlockScore(state);
                        }
                    }
                }
            }

            if (score > 0) chunkScores.put(key, score);
            if (spawnerCount > 0) spawnersByChunk.put(key, spawnerCount);
        }
    }

    // ==========================================
    // BLOCK UPDATE — NewChunks + activity + light tracking
    // ==========================================

    public void onBlockUpdate(BlockPos pos, BlockState state) {
        int chunkX = pos.getX() >> 4;
        int chunkZ = pos.getZ() >> 4;
        long chunkKey = chunkKey(chunkX, chunkZ);

        if (StealthMode.isNearSpawn(chunkX, chunkZ)) return;

        // --- Activity tracking ---
        blockUpdates.merge(chunkKey, 1, Integer::sum);

        // --- Spawner detection from block updates ---
        if (state.getBlock() == Blocks.SPAWNER) {
            long bpos = BlockPos.asLong(pos.getX(), pos.getY(), pos.getZ());
            if (spawnerPositions.add(bpos)) {
                spawnersByChunk.merge(chunkKey, 1, Integer::sum);
            }
        }

        // --- Light change detection ---
        // Player placing/breaking light-emitting blocks = strong signal
        Block block = state.getBlock();
        if (LIGHT_BLOCKS.contains(block) || state.isAir()) {
            // A light-related block changed
            lightChanges.merge(chunkKey, 1, Integer::sum);

            // Track timestamps for rapid-change detection
            long now = System.currentTimeMillis();
            long[] stamps = lightChangeTimestamps.computeIfAbsent(chunkKey, k -> new long[16]);
            // Shift array and add new timestamp
            System.arraycopy(stamps, 1, stamps, 0, stamps.length - 1);
            stamps[stamps.length - 1] = now;
        }

        // --- NewChunks: fluid flow at chunk boundaries ---
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty() && !fluid.isSource()) {
            int localX = pos.getX() & 15;
            int localZ = pos.getZ() & 15;
            if (localX == 0 || localX == 15 || localZ == 0 || localZ == 15) {
                newChunks.add(chunkKey);
            }
        }
    }

    // ==========================================
    // LIGHT UPDATE PACKET — detect player-caused light changes
    // ==========================================

    public void onLightUpdate(int chunkX, int chunkZ, boolean hasSkyChanges, boolean hasBlockChanges) {
        if (!hasBlockChanges) return; // only block light changes are player-caused

        long chunkKey = chunkKey(chunkX, chunkZ);
        if (StealthMode.isNearSpawn(chunkX, chunkZ)) return;

        lightChanges.merge(chunkKey, 1, Integer::sum);

        long now = System.currentTimeMillis();
        long[] stamps = lightChangeTimestamps.computeIfAbsent(chunkKey, k -> new long[16]);
        System.arraycopy(stamps, 1, stamps, 0, stamps.length - 1);
        stamps[stamps.length - 1] = now;
    }

    // ==========================================
    // TICK
    // ==========================================

    public void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) return;
        tickCount++;

        BlockPos currentPos = mc.player.blockPosition();

        // Auto-reset on teleport
        if (lastPos != null) {
            double dist = Math.sqrt(lastPos.distSqr(currentPos));
            if (dist > 128) {
                resetAll();
                if (mc.player != null) {
                    mc.player.sendSystemMessage(
                        net.minecraft.network.chat.Component.literal(
                            "\u00a7e[PlayerFinder] \u00a7fAuto-reset (teleport)")
                    );
                }
            }
        }
        lastPos = currentPos;

        // Update every second
        if (tickCount % 20 == 0) {
            updateResults(currentPos);
            updatePlayerFinds(currentPos);
        }
    }

    // ==========================================
    // PLAYER FINDER — Specter-style "Find 1: most likely within 3x3 chunks"
    // ==========================================

    private void updatePlayerFinds(BlockPos playerPos) {
        playerFinds.clear();
        long now = System.currentTimeMillis();
        double px = playerPos.getX();
        double pz = playerPos.getZ();

        // Find chunks with RAPID light changes (strong player signal)
        Map<Long, Double> playerScores = new HashMap<>();

        for (Map.Entry<Long, long[]> entry : lightChangeTimestamps.entrySet()) {
            long key = entry.getKey();
            long[] stamps = entry.getValue();

            // Count changes within last LIGHT_WINDOW_MS
            int recentChanges = 0;
            for (long t : stamps) {
                if (t > 0 && now - t < LIGHT_WINDOW_MS) {
                    recentChanges++;
                }
            }

            if (recentChanges >= RAPID_LIGHT_THRESHOLD) {
                // Strong player signal!
                double score = recentChanges * 20.0;

                // Boost if chunk also has spawners (spawner farm = player base)
                Integer spawners = spawnersByChunk.get(key);
                if (spawners != null && spawners > 0) {
                    score += spawners * 15;
                }

                // Boost if chunk has player blocks
                Integer blockScore = chunkScores.get(key);
                if (blockScore != null) {
                    score += blockScore;
                }

                // Boost if old chunk (not new)
                if (!newChunks.contains(key)) {
                    score += 10;
                }

                playerScores.put(key, score);
            }
        }

        // Also add chunks with high spawner counts as potential player spots
        for (Map.Entry<Long, Integer> entry : spawnersByChunk.entrySet()) {
            long key = entry.getKey();
            int count = entry.getValue();
            if (count >= 3 && !playerScores.containsKey(key)) {
                // Multiple spawners in one chunk = likely spawner farm
                double score = count * 10.0;
                Integer blockScore = chunkScores.get(key);
                if (blockScore != null) score += blockScore;
                if (!newChunks.contains(key)) score += 5;
                playerScores.put(key, score);
            }
        }

        // Also add chunks with very high block scores
        for (Map.Entry<Long, Integer> entry : chunkScores.entrySet()) {
            long key = entry.getKey();
            int score = entry.getValue();
            if (score >= 25 && !playerScores.containsKey(key)) {
                double ps = score * 1.5;
                if (!newChunks.contains(key)) ps += 10;
                playerScores.put(key, ps);
            }
        }

        // Add chunks with high dug scores (most important signal!)
        for (Map.Entry<Long, DugChecker.DugResult> entry : dugChecker.getDugResults().entrySet()) {
            long key = entry.getKey();
            DugChecker.DugResult dug = entry.getValue();
            if (dug.dugScore >= 15) {
                double existing = playerScores.getOrDefault(key, 0.0);
                // Dug check is the strongest signal — add it on top
                double dugBonus = dug.dugScore * 2.0;
                if (dug.flatFloors > 0) dugBonus += dug.flatFloors * 20;
                if (dug.placedBlocks > 2) dugBonus += dug.placedBlocks * 8;
                playerScores.put(key, existing + dugBonus);
            }
        }

        // Convert to PlayerFind results, sorted by score
        List<Map.Entry<Long, Double>> sorted = new ArrayList<>(playerScores.entrySet());
        sorted.sort(Map.Entry.<Long, Double>comparingByValue().reversed());

        int findNum = 0;
        for (Map.Entry<Long, Double> entry : sorted) {
            if (findNum >= 5) break;
            long key = entry.getKey();
            int cx = keyX(key);
            int cz = keyZ(key);
            int blockX = cx * 16 + 8;
            int blockZ = cz * 16 + 8;
            double dist = Math.sqrt((blockX - px) * (blockX - px) + (blockZ - pz) * (blockZ - pz));

            // Calculate confidence based on signal strength
            double maxScore = 200.0;
            int confidence = Math.min(99, (int) (entry.getValue() / maxScore * 100));
            if (confidence < 20) confidence = 20; // minimum 20% if we're listing it

            boolean hasSpawners = spawnersByChunk.containsKey(key);
            boolean hasBlocks = chunkScores.containsKey(key) && chunkScores.get(key) >= 5;
            boolean hasLightActivity = lightChanges.containsKey(key) && lightChanges.get(key) >= 3;
            DugChecker.DugResult dugResult = dugChecker.getDugResults().get(key);
            boolean hasDug = dugResult != null && dugResult.dugScore >= 15;

            playerFinds.add(new PlayerFind(
                findNum + 1, cx, cz, blockX, blockZ, dist,
                confidence, entry.getValue(),
                hasSpawners, hasBlocks, hasLightActivity, hasDug
            ));
            findNum++;
        }
    }

    // ==========================================
    // RESULTS — combine all signals
    // ==========================================

    private void updateResults(BlockPos playerPos) {
        topResults.clear();
        double px = playerPos.getX();
        double pz = playerPos.getZ();

        Map<Long, Double> combined = new HashMap<>();

        for (Long key : allSeen) {
            double score = 0;

            // 1. Block score
            Integer bs = chunkScores.get(key);
            if (bs != null) score += bs;

            // 2. Spawner bonus
            Integer spawners = spawnersByChunk.get(key);
            if (spawners != null) score += spawners * 10;

            // 3. Activity bonus — ONLY if chunk has player blocks or spawners
            Integer updates = blockUpdates.get(key);
            if (updates != null && updates > 50 && score > 0) {
                score += Math.min(updates * 0.1, 10);
            }

            // 4. Light change bonus
            Integer lights = lightChanges.get(key);
            if (lights != null && lights > 2) {
                score += Math.min(lights * 2, 20);
            }

            // 5. Old chunk bonus
            if (!newChunks.contains(key) && score > 0) {
                score += 2;
            }

            // 6. New chunk penalty
            if (newChunks.contains(key)) {
                score *= 0.05;
            }

            if (score >= 5) {
                combined.put(key, score);
            }
        }

        // Sort by score descending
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
                chunkScores.getOrDefault(key, 0),
                spawnersByChunk.getOrDefault(key, 0),
                lightChanges.getOrDefault(key, 0)
            ));
            count++;
        }

        detectTrail(px, pz);
    }

    // ==========================================
    // TRAIL DETECTION
    // ==========================================

    private void detectTrail(double px, double pz) {
        double sumDx = 0, sumDz = 0;
        int trailCount = 0;

        for (Long key : allSeen) {
            if (newChunks.contains(key)) continue;
            Integer score = chunkScores.get(key);
            if (score == null || score < 5) continue;

            int cx = keyX(key);
            int cz = keyZ(key);
            double dx = (cx * 16 + 8) - px;
            double dz = (cz * 16 + 8) - pz;
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (dist < 16) continue;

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
    // BLOCK SCORING
    // ==========================================

    private int getBlockScore(BlockState state) {
        Block block = state.getBlock();

        Integer s = SCORES.get(block);
        if (s != null) return s;

        try {
            String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
            if (path.contains("shulker_box")) return 40;
            if (path.contains("glazed_terracotta")) return 8;
            if (path.contains("_banner")) return 5;
            if (path.contains("_candle")) return 3;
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
        spawnerPositions.clear();
        spawnersByChunk.clear();
        lightChanges.clear();
        lightChangeTimestamps.clear();
        playerFinds.clear();
        dugChecker.reset();
        trailLength = 0;
        lastPos = null;
    }

    // ==========================================
    // GETTERS FOR HUD
    // ==========================================

    public List<ChunkResult> getTopResults() { return topResults; }
    public List<PlayerFind> getPlayerFinds() { return playerFinds; }
    public int getNewChunkCount() { return newChunks.size(); }
    public int getOldChunkCount() { return allSeen.size() - newChunks.size(); }
    public int getTotalScanned() { return allSeen.size(); }
    public double getTrailAngle() { return trailAngle; }
    public int getTrailLength() { return trailLength; }
    public int getSpawnerCount() { return spawnerPositions.size(); }
    public int getSpawnerChunkCount() { return spawnersByChunk.size(); }

    public boolean isNewChunk(int cx, int cz) {
        return newChunks.contains(chunkKey(cx, cz));
    }

    public Map<Long, Integer> getChunkScores() { return chunkScores; }
    public Map<Long, Integer> getSpawnersByChunk() { return spawnersByChunk; }
    public Map<Long, Integer> getLightChanges() { return lightChanges; }
    public Set<Long> getNewChunksSet() { return newChunks; }
    public Set<Long> getAllSeen() { return allSeen; }
    public DugChecker getDugChecker() { return dugChecker; }

    /** Extract chunk X from key */
    public static int keyToX(long key) { return (int)(key >> 32); }
    /** Extract chunk Z from key */
    public static int keyToZ(long key) { return (int)(key & 0xFFFFFFFFL); }

    // ==========================================
    // DIRECTION HELPERS
    // ==========================================

    public static String directionArrow(double angle) {
        if (angle >= -22.5 && angle < 22.5)   return "\u2192";
        if (angle >= 22.5 && angle < 67.5)    return "\u2198";
        if (angle >= 67.5 && angle < 112.5)   return "\u2193";
        if (angle >= 112.5 && angle < 157.5)  return "\u2199";
        if (angle >= 157.5 || angle < -157.5) return "\u2190";
        if (angle >= -157.5 && angle < -112.5) return "\u2196";
        if (angle >= -112.5 && angle < -67.5) return "\u2191";
        if (angle >= -67.5 && angle < -22.5)  return "\u2197";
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
    // RESULT RECORDS
    // ==========================================

    public static class ChunkResult {
        public final int cx, cz;
        public final double score;
        public final double distance;
        public final boolean isNew;
        public final int updates;
        public final int blockScore;
        public final int spawnerCount;
        public final int lightChanges;

        public ChunkResult(int cx, int cz, double score, double distance,
                           boolean isNew, int updates, int blockScore,
                           int spawnerCount, int lightChanges) {
            this.cx = cx;
            this.cz = cz;
            this.score = score;
            this.distance = distance;
            this.isNew = isNew;
            this.updates = updates;
            this.blockScore = blockScore;
            this.spawnerCount = spawnerCount;
            this.lightChanges = lightChanges;
        }

        public int blockX() { return cx * 16 + 8; }
        public int blockZ() { return cz * 16 + 8; }
    }

    /**
     * Player Find result — like Specter's "Find 1: most likely within 3x3 chunks around X, Z (98%)"
     */
    public static class PlayerFind {
        public final int findNumber;
        public final int cx, cz;
        public final int blockX, blockZ;
        public final double distance;
        public final int confidence; // 0-99%
        public final double score;
        public final boolean hasSpawners;
        public final boolean hasBlocks;
        public final boolean hasLightActivity;
        public final boolean hasDug;

        public PlayerFind(int findNumber, int cx, int cz, int blockX, int blockZ,
                          double distance, int confidence, double score,
                          boolean hasSpawners, boolean hasBlocks, boolean hasLightActivity,
                          boolean hasDug) {
            this.findNumber = findNumber;
            this.cx = cx;
            this.cz = cz;
            this.blockX = blockX;
            this.blockZ = blockZ;
            this.distance = distance;
            this.confidence = confidence;
            this.score = score;
            this.hasSpawners = hasSpawners;
            this.hasBlocks = hasBlocks;
            this.hasLightActivity = hasLightActivity;
            this.hasDug = hasDug;
        }
    }
}
