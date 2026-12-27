package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SusChunkFinder v1.0 — ULTIMATE UNRAIDED BASE FINDER
 *
 * After RTP, scans ALL loaded chunks for:
 * 1. Surface blocks — non-natural blocks = player activity
 * 2. Terrain holes — potential base entrances
 * 3. Raid damage — large holes/exposed underground = raided
 * 4. NewChunks — liquid analysis to find old chunks (player-visited)
 * 5. Entrance quality — small hidden holes = unraided, large damage = raided
 *
 * Scores each chunk and shows best UNRAIDED candidates on HUD.
 */
public class SusChunkFinder {

    private static final SusChunkFinder INSTANCE = new SusChunkFinder();
    public static SusChunkFinder getInstance() { return INSTANCE; }

    // ======= SCAN STATE =======
    private boolean scanning = false;
    private boolean scanComplete = false;
    private int chunksScanned = 0;
    private int chunksTotal = 0;
    private final Queue<int[]> scanQueue = new LinkedList<>();
    private static final int CHUNKS_PER_TICK = 3;

    // ======= RESULTS =======
    private final Map<Long, ChunkResult> chunkResults = new ConcurrentHashMap<>();
    private final List<SusLocation> susLocations = new CopyOnWriteArrayList<>();
    private SusLocation bestUnraided = null;

    // ======= NEWCHUNKS =======
    private final Set<Long> newChunks = ConcurrentHashMap.newKeySet();
    private final Set<Long> oldChunks = ConcurrentHashMap.newKeySet();

    // ======= SUS BLOCK LISTS =======
    // Blocks that are 100% player-placed (never in vanilla worldgen underground)
    private static final Set<String> PLAYER_ONLY = Set.of(
        "barrel", "trapped_chest",
        "anvil", "chipped_anvil", "damaged_anvil",
        "enchanting_table", "brewing_stand", "beacon",
        "smithing_table", "cartography_table", "fletching_table", "loom",
        "grindstone", "stonecutter", "composter",
        "smoker", "blast_furnace",
        "respawn_anchor", "conduit", "end_rod",
        "piston", "sticky_piston", "observer",
        "comparator", "repeater", "redstone_lamp",
        "note_block", "jukebox", "target", "daylight_detector",
        "powered_rail", "detector_rail", "activator_rail",
        "scaffolding", "campfire", "soul_campfire",
        "bell", "chain", "tinted_glass",
        "decorated_pot", "flower_pot",
        "iron_door", "iron_trapdoor",
        "lightning_rod"
    );

    // Blocks that CAN be in structures but still suspicious
    private static final Set<String> STRUCTURE_OR_PLAYER = Set.of(
        "chest", "hopper", "dropper", "dispenser", "furnace",
        "ladder", "rail",
        "torch", "wall_torch", "soul_torch", "soul_wall_torch",
        "lantern", "soul_lantern",
        "glass", "glass_pane",
        "bookshelf", "cobblestone_wall",
        "lever"
    );

    // ======= KEY HELPER =======
    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
    private static int keyX(long key) { return (int) (key >> 32); }
    private static int keyZ(long key) { return (int) key; }

    // ==========================================
    // START SCAN
    // ==========================================

    public void startScan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        int pcx = mc.player.blockPosition().getX() >> 4;
        int pcz = mc.player.blockPosition().getZ() >> 4;
        int rd = Math.min(mc.options.renderDistance().get(), 12); // cap for performance

        scanQueue.clear();
        chunkResults.clear();
        susLocations.clear();
        bestUnraided = null;
        scanComplete = false;

        for (int dx = -rd; dx <= rd; dx++) {
            for (int dz = -rd; dz <= rd; dz++) {
                if (dx * dx + dz * dz <= rd * rd) {
                    scanQueue.add(new int[]{pcx + dx, pcz + dz});
                }
            }
        }
        chunksTotal = scanQueue.size();
        chunksScanned = 0;
        scanning = true;
    }

    public void resetForRtp() {
        chunkResults.clear();
        susLocations.clear();
        bestUnraided = null;
        scanning = false;
        scanComplete = false;
        chunksScanned = 0;
        scanQueue.clear();
        // newChunks/oldChunks persist across RTPs for trail tracking
    }

    public void resetAll() {
        resetForRtp();
        newChunks.clear();
        oldChunks.clear();
    }

    // ==========================================
    // TICK — process scan queue
    // ==========================================

    public void tick() {
        if (!scanning) return;
        if (scanQueue.isEmpty()) {
            scanning = false;
            scanComplete = true;
            analyzeResults();
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        for (int i = 0; i < CHUNKS_PER_TICK && !scanQueue.isEmpty(); i++) {
            int[] pos = scanQueue.poll();
            try {
                scanChunk(mc, pos[0], pos[1]);
            } catch (Exception ignored) {}
            chunksScanned++;
        }
    }

    // ==========================================
    // CHUNK SCANNING
    // ==========================================

    private void scanChunk(Minecraft mc, int cx, int cz) {
        LevelChunk chunk;
        try {
            chunk = mc.level.getChunk(cx, cz);
        } catch (Exception e) { return; }
        if (chunk == null) return;

        ChunkResult result = new ChunkResult(cx, cz);

        // 1. Heightmap analysis — find holes and terrain anomalies
        analyzeHeightmap(chunk, cx, cz, result);

        // 2. Surface block scan — find player-placed blocks
        scanBlocks(chunk, cx, cz, result);

        // 3. NewChunks — liquid flow analysis
        checkNewChunk(chunk, cx, cz, result);

        // 4. Calculate final scores
        result.calculate();

        chunkResults.put(chunkKey(cx, cz), result);
    }

    // ---------- HEIGHTMAP ANALYSIS ----------
    private void analyzeHeightmap(LevelChunk chunk, int cx, int cz, ChunkResult result) {
        // Get surface heights across chunk
        int[] heights = new int[256]; // 16x16
        int sumH = 0;
        int minH = 999, maxH = -999;

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                // Get highest solid block
                int h = getHighestSolidBlock(chunk, cx * 16 + x, cz * 16 + z);
                heights[x * 16 + z] = h;
                sumH += h;
                if (h < minH) minH = h;
                if (h > maxH) maxH = h;
            }
        }
        double avgH = sumH / 256.0;
        result.avgHeight = avgH;

        // Find holes — positions significantly below average
        int holeCount = 0;
        int largeHoleBlocks = 0;
        List<int[]> holePositions = new ArrayList<>();

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int h = heights[x * 16 + z];
                double diff = avgH - h;
                if (diff >= 5) { // 5+ blocks below average
                    holeCount++;
                    holePositions.add(new int[]{cx * 16 + x, h, cz * 16 + z});
                    if (diff >= 15) largeHoleBlocks++;
                }
            }
        }

        result.holeCount = holeCount;
        result.largeHoleBlocks = largeHoleBlocks;
        result.holePositions = holePositions;

        // Classify holes
        if (holeCount >= 1 && holeCount <= 4) {
            // Small hole = potential hidden entrance
            result.hasSmallHole = true;
        }
        if (holeCount >= 10 || largeHoleBlocks >= 5) {
            // Large damage = likely raided
            result.hasLargeDamage = true;
        }
    }

    private int getHighestSolidBlock(LevelChunk chunk, int worldX, int worldZ) {
        int localX = worldX & 15;
        int localZ = worldZ & 15;
        // Scan from top down
        for (int y = 128; y >= -64; y--) {
            BlockState state = chunk.getBlockState(new BlockPos(worldX, y, worldZ));
            if (!state.isAir() && !state.liquid()) {
                return y;
            }
        }
        return -64;
    }

    // ---------- SURFACE BLOCK SCAN ----------
    private void scanBlocks(LevelChunk chunk, int cx, int cz, ChunkResult result) {
        // Scan from y=128 down to y=-10 (just below surface)
        // Sample every 2 blocks for performance
        for (int x = 0; x < 16; x += 2) {
            for (int z = 0; z < 16; z += 2) {
                int worldX = cx * 16 + x;
                int worldZ = cz * 16 + z;

                for (int y = 128; y >= -10; y--) {
                    BlockState state = chunk.getBlockState(new BlockPos(worldX, y, worldZ));
                    if (state.isAir()) continue;

                    Block block = state.getBlock();
                    String blockName = getBlockName(block);
                    if (blockName == null) continue;

                    // Check sus categories
                    if (isPlayerOnly(blockName)) {
                        result.playerOnlyBlocks++;
                        result.susBlockTypes.add(blockName);
                        if (result.firstSusY == -999) {
                            result.firstSusX = worldX;
                            result.firstSusY = y;
                            result.firstSusZ = worldZ;
                        }
                    } else if (isStructureOrPlayer(blockName)) {
                        result.structureOrPlayerBlocks++;
                        result.susBlockTypes.add(blockName);
                        if (result.firstSusY == -999) {
                            result.firstSusX = worldX;
                            result.firstSusY = y;
                            result.firstSusZ = worldZ;
                        }
                    }

                    // Check for shulker boxes (contains "shulker_box")
                    if (blockName.contains("shulker_box")) {
                        result.shulkerCount++;
                        result.playerOnlyBlocks += 5; // very high weight
                    }

                    // Check for colored blocks (concrete, terracotta, wool, stained glass)
                    if (blockName.contains("concrete") || blockName.contains("terracotta")
                        || blockName.contains("wool") || blockName.contains("stained_glass")) {
                        result.playerOnlyBlocks++;
                        result.hasColoredBlocks = true;
                    }

                    // Check for signs (any type)
                    if (blockName.contains("sign")) {
                        result.structureOrPlayerBlocks++;
                    }

                    // Check for beds
                    if (blockName.contains("_bed")) {
                        result.playerOnlyBlocks++;
                        result.hasBed = true;
                    }

                    // Check for doors/trapdoors (wooden)
                    if (blockName.contains("_door") || blockName.contains("_trapdoor")) {
                        if (!blockName.contains("iron")) {
                            result.structureOrPlayerBlocks++;
                        }
                    }

                    // Check for planks/logs/stairs/slabs (could be structure or player)
                    if (y < (int) result.avgHeight - 3) {
                        // Below surface = suspicious
                        if (blockName.contains("planks") || blockName.contains("_stairs")
                            || blockName.contains("_slab") || blockName.contains("_fence")) {
                            result.structureOrPlayerBlocks++;
                        }
                    }
                }
            }
        }

        // Check for water columns going down (base entrance indicator)
        for (int x = 0; x < 16; x += 4) {
            for (int z = 0; z < 16; z += 4) {
                int worldX = cx * 16 + x;
                int worldZ = cz * 16 + z;
                int waterDepth = 0;
                boolean foundSurface = false;

                for (int y = 100; y >= -10; y--) {
                    BlockState state = chunk.getBlockState(new BlockPos(worldX, y, worldZ));
                    if (!state.isAir() && !state.liquid() && !foundSurface) {
                        foundSurface = true;
                        continue;
                    }
                    if (foundSurface && state.liquid()) {
                        waterDepth++;
                    } else if (foundSurface && waterDepth > 0) {
                        break;
                    }
                }
                if (waterDepth >= 10) {
                    result.hasWaterColumn = true;
                }
            }
        }
    }

    private String getBlockName(Block block) {
        try {
            var key = BuiltInRegistries.BLOCK.getKey(block);
            return key != null ? key.getPath() : null;
        } catch (Exception e) { return null; }
    }

    private boolean isPlayerOnly(String name) {
        if (PLAYER_ONLY.contains(name)) return true;
        // Dynamic checks
        if (name.contains("shulker_box")) return true;
        if (name.contains("concrete") && !name.contains("powder")) return true;
        if (name.contains("glazed_terracotta")) return true;
        return false;
    }

    private boolean isStructureOrPlayer(String name) {
        return STRUCTURE_OR_PLAYER.contains(name);
    }

    // ---------- NEWCHUNKS — LIQUID ANALYSIS ----------
    private void checkNewChunk(LevelChunk chunk, int cx, int cz, ChunkResult result) {
        // Check for water source blocks that haven't had their flow calculated
        // In NEW chunks: water sources exist but flowing blocks haven't been created
        // In OLD chunks: water properly flows into adjacent air/blocks

        int uncalculatedLiquids = 0;
        int calculatedLiquids = 0;

        // Sample positions
        for (int x = 1; x < 15; x += 3) {
            for (int z = 1; z < 15; z += 3) {
                int worldX = cx * 16 + x;
                int worldZ = cz * 16 + z;

                for (int y = 80; y >= 0; y--) {
                    BlockPos pos = new BlockPos(worldX, y, worldZ);
                    BlockState state = chunk.getBlockState(pos);
                    FluidState fluid = state.getFluidState();

                    if (fluid.isSource()) {
                        // Check block below — in old chunks, flowing water/lava fills gaps
                        BlockPos below = pos.below();
                        BlockState belowState = chunk.getBlockState(below);

                        if (belowState.isAir()) {
                            // Source above air without flowing below = uncalculated
                            uncalculatedLiquids++;
                        } else {
                            // Check horizontal neighbors
                            boolean hasFlowNeighbor = false;
                            for (Direction dir : Direction.Plane.HORIZONTAL) {
                                BlockPos adj = pos.relative(dir);
                                if ((adj.getX() & 15) >= 0 && (adj.getX() & 15) < 16 &&
                                    (adj.getZ() & 15) >= 0 && (adj.getZ() & 15) < 16) {
                                    FluidState adjFluid = chunk.getBlockState(adj).getFluidState();
                                    if (!adjFluid.isEmpty() && !adjFluid.isSource()) {
                                        hasFlowNeighbor = true;
                                        break;
                                    }
                                }
                            }
                            if (hasFlowNeighbor) calculatedLiquids++;
                        }
                    }
                }
            }
        }

        long key = chunkKey(cx, cz);
        if (uncalculatedLiquids > calculatedLiquids + 2) {
            result.isNewChunk = true;
            newChunks.add(key);
            oldChunks.remove(key);
        } else if (calculatedLiquids > 0) {
            result.isNewChunk = false;
            oldChunks.add(key);
            newChunks.remove(key);
        }
        // If neither has data, leave unknown
    }

    // ==========================================
    // ANALYZE RESULTS — find best candidates
    // ==========================================

    private void analyzeResults() {
        susLocations.clear();
        bestUnraided = null;

        // Group sus chunks into clusters
        List<ChunkResult> susChunks = new ArrayList<>();
        for (ChunkResult r : chunkResults.values()) {
            if (r.totalSusScore > 0) {
                susChunks.add(r);
            }
        }

        if (susChunks.isEmpty()) return;

        // Cluster nearby sus chunks
        boolean[] visited = new boolean[susChunks.size()];
        for (int i = 0; i < susChunks.size(); i++) {
            if (visited[i]) continue;

            List<ChunkResult> cluster = new ArrayList<>();
            Queue<Integer> queue = new LinkedList<>();
            queue.add(i);
            visited[i] = true;

            while (!queue.isEmpty()) {
                int idx = queue.poll();
                cluster.add(susChunks.get(idx));
                for (int j = 0; j < susChunks.size(); j++) {
                    if (visited[j]) continue;
                    if (Math.abs(susChunks.get(idx).cx - susChunks.get(j).cx) <= 3 &&
                        Math.abs(susChunks.get(idx).cz - susChunks.get(j).cz) <= 3) {
                        visited[j] = true;
                        queue.add(j);
                    }
                }
            }

            // Create SusLocation from cluster
            SusLocation loc = new SusLocation();
            int maxScore = 0;
            double sumX = 0, sumZ = 0;
            int totalPlayerOnly = 0;
            int totalStructure = 0;
            boolean anyLargeDamage = false;
            boolean anySmallHole = false;
            boolean anyWaterColumn = false;
            boolean anyShulker = false;
            boolean anyBed = false;
            int oldChunkCount = 0;
            int newChunkCount = 0;
            Set<String> allBlockTypes = new HashSet<>();

            for (ChunkResult r : cluster) {
                sumX += r.cx * 16 + 8;
                sumZ += r.cz * 16 + 8;
                totalPlayerOnly += r.playerOnlyBlocks;
                totalStructure += r.structureOrPlayerBlocks;
                if (r.totalSusScore > maxScore) maxScore = r.totalSusScore;
                if (r.hasLargeDamage) anyLargeDamage = true;
                if (r.hasSmallHole) anySmallHole = true;
                if (r.hasWaterColumn) anyWaterColumn = true;
                if (r.shulkerCount > 0) anyShulker = true;
                if (r.hasBed) anyBed = true;
                allBlockTypes.addAll(r.susBlockTypes);

                long key = chunkKey(r.cx, r.cz);
                if (oldChunks.contains(key)) oldChunkCount++;
                if (newChunks.contains(key)) newChunkCount++;
            }

            loc.centerX = sumX / cluster.size();
            loc.centerZ = sumZ / cluster.size();
            loc.chunkCount = cluster.size();
            loc.playerOnlyBlocks = totalPlayerOnly;
            loc.structureBlocks = totalStructure;
            loc.blockTypes = allBlockTypes;
            loc.hasLargeDamage = anyLargeDamage;
            loc.hasSmallHole = anySmallHole;
            loc.hasWaterColumn = anyWaterColumn;
            loc.hasShulker = anyShulker;
            loc.hasBed = anyBed;
            loc.oldChunkCount = oldChunkCount;
            loc.newChunkCount = newChunkCount;

            // ====== CALCULATE UNRAIDED PROBABILITY ======

            // Base score from block types
            double score = totalPlayerOnly * 3 + totalStructure * 1;

            // Shulker = very likely real base
            if (anyShulker) score += 30;

            // Bed = someone lives here
            if (anyBed) score += 10;

            // Water column = intentional entrance
            if (anyWaterColumn) score += 8;

            // Small hole = hidden entrance (good sign for unraided)
            if (anySmallHole && !anyLargeDamage) score += 10;

            // Old chunk bonus (player has been here)
            if (oldChunkCount > 0) score += oldChunkCount * 5;

            // Surrounded by new chunks = remote/hidden (more likely unraided)
            if (newChunkCount > oldChunkCount) score += 10;

            // Block variety bonus (more types = more developed base)
            if (allBlockTypes.size() >= 5) score += 15;
            if (allBlockTypes.size() >= 10) score += 10;

            // ====== RAID PROBABILITY ======
            double raidPenalty = 0;

            // Large terrain damage = raided
            if (anyLargeDamage) raidPenalty += 40;

            // Many chunks with damage = extensively raided
            int damagedChunks = 0;
            for (ChunkResult r : cluster) {
                if (r.hasLargeDamage) damagedChunks++;
            }
            raidPenalty += damagedChunks * 10;

            // Lots of old chunks nearby = well-known area = more likely raided
            if (oldChunkCount >= 5) raidPenalty += 15;

            // Visible from surface (high sus blocks) = easier to find = more likely raided
            if (totalPlayerOnly > 20) raidPenalty += 10;

            // Final calculation
            loc.susScore = (int) score;
            loc.raidProbability = Math.min(95, (int) raidPenalty);
            loc.unraidedConfidence = Math.max(5, Math.min(99,
                (int) (score - raidPenalty)));

            // Classify
            if (loc.raidProbability >= 60) {
                loc.type = SusType.LIKELY_RAIDED;
            } else if (totalPlayerOnly > 0 || anyShulker || anyBed) {
                loc.type = SusType.UNRAIDED_BASE;
            } else if (totalStructure > 0) {
                loc.type = SusType.POSSIBLE_BASE;
            } else if (anySmallHole || anyWaterColumn) {
                loc.type = SusType.ENTRANCE;
            } else {
                loc.type = SusType.STRUCTURE;
            }

            susLocations.add(loc);
        }

        // Sort by unraided confidence (best first)
        susLocations.sort((a, b) -> {
            // Prioritize unraided bases over raided
            if (a.type == SusType.UNRAIDED_BASE && b.type != SusType.UNRAIDED_BASE) return -1;
            if (b.type == SusType.UNRAIDED_BASE && a.type != SusType.UNRAIDED_BASE) return 1;
            return Integer.compare(b.unraidedConfidence, a.unraidedConfidence);
        });

        if (!susLocations.isEmpty()) {
            bestUnraided = susLocations.getFirst();
        }
    }

    // ==========================================
    // GETTERS FOR HUD
    // ==========================================

    public boolean isScanning() { return scanning; }
    public boolean isScanComplete() { return scanComplete; }
    public int getChunksScanned() { return chunksScanned; }
    public int getChunksTotal() { return chunksTotal; }
    public int getScanPercent() {
        return chunksTotal > 0 ? (chunksScanned * 100 / chunksTotal) : 0;
    }
    public List<SusLocation> getSusLocations() { return susLocations; }
    public SusLocation getBestUnraided() { return bestUnraided; }
    public int getNewChunkCount() { return newChunks.size(); }
    public int getOldChunkCount() { return oldChunks.size(); }

    public double getDirectionTo(double px, double pz, SusLocation loc) {
        return Math.toDegrees(Math.atan2(-(loc.centerX - px), loc.centerZ - pz));
    }
    public double getDistanceTo(double px, double pz, SusLocation loc) {
        double dx = loc.centerX - px, dz = loc.centerZ - pz;
        return Math.sqrt(dx * dx + dz * dz);
    }

    // ==========================================
    // DATA CLASSES
    // ==========================================

    public enum SusType {
        UNRAIDED_BASE,   // Player-only blocks, no raid damage
        POSSIBLE_BASE,   // Structure blocks, might be base or generated
        LIKELY_RAIDED,   // Significant terrain damage
        ENTRANCE,        // Hole or water column, no blocks found
        STRUCTURE        // Likely generated structure
    }

    public static class ChunkResult {
        public final int cx, cz;
        public int playerOnlyBlocks = 0;
        public int structureOrPlayerBlocks = 0;
        public int shulkerCount = 0;
        public boolean hasColoredBlocks = false;
        public boolean hasBed = false;
        public boolean hasWaterColumn = false;
        public boolean hasSmallHole = false;
        public boolean hasLargeDamage = false;
        public int holeCount = 0;
        public int largeHoleBlocks = 0;
        public List<int[]> holePositions = new ArrayList<>();
        public Set<String> susBlockTypes = new HashSet<>();
        public int firstSusX = 0, firstSusY = -999, firstSusZ = 0;
        public double avgHeight = 64;
        public boolean isNewChunk = false; // null = unknown
        public int totalSusScore = 0;

        public ChunkResult(int cx, int cz) { this.cx = cx; this.cz = cz; }

        public void calculate() {
            totalSusScore = playerOnlyBlocks * 3 + structureOrPlayerBlocks
                + shulkerCount * 10 + (hasBed ? 5 : 0) + (hasWaterColumn ? 3 : 0)
                + (hasSmallHole ? 2 : 0);
            if (hasLargeDamage) totalSusScore = Math.max(1, totalSusScore); // keep but flag
        }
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
        public int susScore;
        public int raidProbability;
        public int unraidedConfidence;
        public SusType type;
    }
}
