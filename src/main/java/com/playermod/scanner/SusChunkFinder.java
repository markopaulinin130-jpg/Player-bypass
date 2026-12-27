package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FluidState;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SusChunkFinder v2.0 — ULTIMATE UNRAIDED BASE FINDER
 *
 * 9 DETECTION METHODS:
 * 1. Surface Block Scanner — 60+ player-placed block types
 * 2. Heightmap Hole Detection — entrances vs raid damage
 * 3. NewChunks Liquid Analysis — old vs new chunks
 * 4. InhabitedTime Analysis — how long players spent in chunk
 * 5. Block Light Leak Detection — underground light reaching surface
 * 6. Terrain Roughness Analysis — modified vs natural terrain
 * 7. Non-Empty Section Count — underground structures below y=0
 * 8. Multi-RTP Memory — persistent tracking across teleports
 * 9. Structure Filter — reduce false positives from vanilla gen
 *
 * Scores each chunk cluster and shows best UNRAIDED candidates.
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
    private static final int CHUNKS_PER_TICK = 4;

    // ======= RESULTS =======
    private final Map<Long, ChunkResult> chunkResults = new ConcurrentHashMap<>();
    private final List<SusLocation> susLocations = new CopyOnWriteArrayList<>();
    private SusLocation bestUnraided = null;

    // ======= NEWCHUNKS =======
    private final Set<Long> newChunks = ConcurrentHashMap.newKeySet();
    private final Set<Long> oldChunks = ConcurrentHashMap.newKeySet();

    // ======= MULTI-RTP MEMORY =======
    // Stores sus locations across RTPs — locations flagged multiple times = higher confidence
    private final List<MemoryEntry> rtpMemory = new CopyOnWriteArrayList<>();
    private static final int MAX_MEMORY = 100;
    private static final long MEMORY_EXPIRY_MS = 30 * 60 * 1000; // 30 min
    private int rtpCount = 0;

    // ======= INHABITED TIME STATS =======
    private long maxInhabitedTime = 0;
    private double avgInhabitedTime = 0;

    // ======= METHOD 10: MOB INDICATOR DETECTION =======
    // Pillager patrols, wandering traders, trader llamas spawn near players
    // These are surface mobs — anti-cheat CANNOT hide them
    private final List<MobIndicator> mobIndicators = new CopyOnWriteArrayList<>();

    // ======= METHOD 11: LOADED CHUNK DETECTION =======
    // Track chunks that load outside expected render distance = underground player loading them
    private final Set<Long> loadedChunks = ConcurrentHashMap.newKeySet();
    private final List<ChunkLoadEvent> recentChunkLoads = new CopyOnWriteArrayList<>();
    private static final int MAX_CHUNK_LOAD_EVENTS = 500;
    private static final long CHUNK_LOAD_EXPIRY_MS = 60_000; // 1 min

    // ======= SUS BLOCK LISTS =======
    // 100% player-placed blocks (never in vanilla worldgen)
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
        "lightning_rod", "lectern",
        "pumpkin", "carved_pumpkin", "jack_o_lantern",
        "dried_kelp_block", "hay_block", "honey_block", "slime_block",
        "redstone_block", "lapis_block", "diamond_block",
        "gold_block", "iron_block", "emerald_block", "netherite_block",
        "copper_block", "exposed_copper", "weathered_copper", "oxidized_copper",
        "waxed_copper_block",
        "magma_block", "nether_wart_block", "warped_wart_block",
        "shroomlight", "sea_lantern", "glowstone",
        "end_stone_bricks", "purpur_block", "purpur_pillar",
        "prismarine_bricks", "dark_prismarine",
        "nether_bricks", "red_nether_bricks",
        "quartz_block", "smooth_quartz",
        "polished_basalt", "smooth_basalt",
        "bricks", "stone_bricks", "mossy_stone_bricks", "cracked_stone_bricks",
        "chiseled_stone_bricks", "chiseled_deepslate",
        "polished_deepslate", "deepslate_bricks", "deepslate_tiles",
        "cut_sandstone", "smooth_sandstone", "chiseled_sandstone",
        "cut_red_sandstone", "smooth_red_sandstone", "chiseled_red_sandstone",
        "polished_granite", "polished_diorite", "polished_andesite",
        "tuff_bricks", "polished_tuff", "chiseled_tuff_bricks",
        "item_frame", "glow_item_frame"
    );

    // Can appear in structures but still suspicious
    private static final Set<String> STRUCTURE_OR_PLAYER = Set.of(
        "chest", "hopper", "dropper", "dispenser", "furnace",
        "ladder", "rail",
        "torch", "wall_torch", "soul_torch", "soul_wall_torch",
        "lantern", "soul_lantern",
        "glass", "glass_pane",
        "bookshelf", "cobblestone_wall",
        "lever", "crafting_table",
        "oak_door", "spruce_door", "birch_door", "jungle_door",
        "acacia_door", "dark_oak_door", "mangrove_door",
        "oak_trapdoor", "spruce_trapdoor", "birch_trapdoor"
    );

    // Vanilla structure blocks — to filter false positives
    private static final Set<String> STRUCTURE_INDICATORS = Set.of(
        "spawner", "mossy_cobblestone", "cobweb",
        "infested_stone", "infested_cobblestone", "infested_stone_bricks",
        "trial_spawner", "vault"
    );

    // ======= KEY HELPER =======
    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    // ==========================================
    // START SCAN
    // ==========================================

    public void startScan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        int pcx = mc.player.blockPosition().getX() >> 4;
        int pcz = mc.player.blockPosition().getZ() >> 4;
        int rd = Math.min(mc.options.renderDistance().get(), 14);

        scanQueue.clear();
        chunkResults.clear();
        susLocations.clear();
        bestUnraided = null;
        scanComplete = false;
        maxInhabitedTime = 0;
        avgInhabitedTime = 0;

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
        rtpCount++;
    }

    public void resetForRtp() {
        chunkResults.clear();
        susLocations.clear();
        bestUnraided = null;
        scanning = false;
        scanComplete = false;
        chunksScanned = 0;
        scanQueue.clear();
    }

    public void resetAll() {
        resetForRtp();
        newChunks.clear();
        oldChunks.clear();
        rtpMemory.clear();
        rtpCount = 0;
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
    // CHUNK SCANNING — ALL 9 METHODS
    // ==========================================

    private void scanChunk(Minecraft mc, int cx, int cz) {
        LevelChunk chunk;
        try {
            chunk = mc.level.getChunk(cx, cz);
        } catch (Exception e) { return; }
        if (chunk == null) return;

        ChunkResult result = new ChunkResult(cx, cz);

        // METHOD 1: Surface block scan
        scanBlocks(chunk, cx, cz, result);

        // METHOD 2: Heightmap hole detection
        analyzeHeightmap(chunk, cx, cz, result);

        // METHOD 3: NewChunks liquid analysis
        checkNewChunk(chunk, cx, cz, result);

        // METHOD 4: InhabitedTime analysis
        checkInhabitedTime(chunk, result);

        // METHOD 5: Block light leak detection
        checkBlockLight(mc, chunk, cx, cz, result);

        // METHOD 6: Terrain roughness analysis
        analyzeTerrainRoughness(result);

        // METHOD 7: Non-empty section count
        checkSectionCount(chunk, result);

        // METHOD 8: Structure filter
        checkStructureBlocks(result);

        // Calculate composite score
        result.calculate();

        chunkResults.put(chunkKey(cx, cz), result);
    }

    // ---------- METHOD 1: SURFACE BLOCK SCAN ----------
    private void scanBlocks(LevelChunk chunk, int cx, int cz, ChunkResult result) {
        for (int x = 0; x < 16; x += 2) {
            for (int z = 0; z < 16; z += 2) {
                int worldX = cx * 16 + x;
                int worldZ = cz * 16 + z;

                boolean hitSurface = false;
                int surfaceY = -999;

                for (int y = 128; y >= -10; y--) {
                    BlockState state = chunk.getBlockState(new BlockPos(worldX, y, worldZ));
                    if (state.isAir()) continue;

                    Block block = state.getBlock();
                    String blockName = getBlockName(block);
                    if (blockName == null) continue;

                    // Track surface for raid debris detection
                    if (!hitSurface) {
                        hitSurface = true;
                        surfaceY = y;
                    }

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

                    // Shulker boxes
                    if (blockName.contains("shulker_box")) {
                        result.shulkerCount++;
                        result.playerOnlyBlocks += 5;
                    }

                    // Colored blocks
                    if (blockName.contains("concrete") || blockName.contains("glazed_terracotta")
                        || blockName.contains("_wool") || blockName.contains("stained_glass")) {
                        result.playerOnlyBlocks++;
                        result.hasColoredBlocks = true;
                    }

                    // Signs
                    if (blockName.contains("sign")) result.structureOrPlayerBlocks++;

                    // Beds
                    if (blockName.contains("_bed")) {
                        result.playerOnlyBlocks++;
                        result.hasBed = true;
                    }

                    // Structure indicators
                    if (STRUCTURE_INDICATORS.contains(blockName)) {
                        result.structureIndicatorCount++;
                    }

                    // ========== RAID DEBRIS DETECTION ==========

                    // Cobblestone on surface = mining debris from raiders
                    if (hitSurface && y >= surfaceY - 3) {
                        if (blockName.equals("cobblestone") || blockName.equals("cobblestone_slab")
                            || blockName.equals("cobblestone_stairs") || blockName.equals("cobblestone_wall")) {
                            result.raidDebrisCount++;
                        }
                    }

                    // Obsidian = lava casting / griefing
                    if (blockName.equals("obsidian")) {
                        result.obsidianCount++;
                    }

                    // Exposed stone/deepslate on surface = terrain ripped open
                    if (hitSurface && y == surfaceY) {
                        if (blockName.equals("stone") || blockName.equals("deepslate")
                            || blockName.equals("tuff") || blockName.equals("andesite")
                            || blockName.equals("diorite") || blockName.equals("granite")) {
                            result.exposedStoneCount++;
                        }
                    }

                    // Netherrack/end stone on surface = grief blocks
                    if (hitSurface && y >= surfaceY - 2) {
                        if (blockName.equals("netherrack") || blockName.equals("end_stone")
                            || blockName.equals("crying_obsidian")) {
                            result.griefBlockCount++;
                        }
                    }

                    // Lava on surface = lava grief
                    if (hitSurface && y >= surfaceY - 5 && blockName.equals("lava")) {
                        result.surfaceLavaCount++;
                    }

                    // Fire/soul fire
                    if (blockName.equals("fire") || blockName.equals("soul_fire")) {
                        result.griefBlockCount++;
                    }

                    // Broken chest remnants: single chest surrounded by air
                    // (Chests normally paired or in rooms, not floating)

                    // Only scan top 20 blocks from surface
                    if (hitSurface && y < surfaceY - 20) break;
                }
            }
        }

        // Water column check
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
                    if (foundSurface && state.liquid()) waterDepth++;
                    else if (foundSurface && waterDepth > 0) break;
                }
                if (waterDepth >= 10) result.hasWaterColumn = true;
            }
        }

        // 1-wide pillar detection (raiders pillar down)
        for (int x = 0; x < 16; x += 4) {
            for (int z = 0; z < 16; z += 4) {
                int worldX = cx * 16 + x;
                int worldZ = cz * 16 + z;
                int pillarCount = 0;

                for (int y = 100; y >= 0; y--) {
                    BlockState state = chunk.getBlockState(new BlockPos(worldX, y, worldZ));
                    String name = getBlockName(state.getBlock());
                    if (name != null && (name.equals("cobblestone") || name.equals("dirt")
                        || name.equals("netherrack") || name.equals("cobbled_deepslate"))) {
                        // Check if 1-wide (air on all 4 sides)
                        boolean allAir = true;
                        for (Direction dir : Direction.Plane.HORIZONTAL) {
                            BlockPos adj = new BlockPos(worldX, y, worldZ).relative(dir);
                            if (!chunk.getBlockState(adj).isAir()) { allAir = false; break; }
                        }
                        if (allAir) pillarCount++;
                    }
                }
                if (pillarCount >= 3) result.hasPillarDown = true;
            }
        }
    }

    // ---------- METHOD 2: HEIGHTMAP ANALYSIS ----------
    private void analyzeHeightmap(LevelChunk chunk, int cx, int cz, ChunkResult result) {
        int[] heights = new int[256];
        int sumH = 0;

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int h = getHighestSolidBlock(chunk, cx * 16 + x, cz * 16 + z);
                heights[x * 16 + z] = h;
                sumH += h;
            }
        }
        double avgH = sumH / 256.0;
        result.avgHeight = avgH;
        result.heights = heights;

        int holeCount = 0;
        int largeHoleBlocks = 0;

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int h = heights[x * 16 + z];
                double diff = avgH - h;
                if (diff >= 5) {
                    holeCount++;
                    if (diff >= 15) largeHoleBlocks++;
                }
            }
        }

        result.holeCount = holeCount;
        result.largeHoleBlocks = largeHoleBlocks;

        if (holeCount >= 1 && holeCount <= 4) result.hasSmallHole = true;
        if (holeCount >= 10 || largeHoleBlocks >= 5) result.hasLargeDamage = true;
    }

    // ---------- METHOD 3: NEWCHUNKS LIQUID ANALYSIS ----------
    private void checkNewChunk(LevelChunk chunk, int cx, int cz, ChunkResult result) {
        int uncalculated = 0;
        int calculated = 0;

        for (int x = 1; x < 15; x += 3) {
            for (int z = 1; z < 15; z += 3) {
                int worldX = cx * 16 + x;
                int worldZ = cz * 16 + z;

                for (int y = 80; y >= 0; y--) {
                    BlockPos pos = new BlockPos(worldX, y, worldZ);
                    BlockState state = chunk.getBlockState(pos);
                    FluidState fluid = state.getFluidState();

                    if (fluid.isSource()) {
                        BlockPos below = pos.below();
                        BlockState belowState = chunk.getBlockState(below);

                        if (belowState.isAir()) {
                            uncalculated++;
                        } else {
                            boolean hasFlowNeighbor = false;
                            for (Direction dir : Direction.Plane.HORIZONTAL) {
                                BlockPos adj = pos.relative(dir);
                                int lx = adj.getX() & 15, lz = adj.getZ() & 15;
                                if (lx >= 0 && lx < 16 && lz >= 0 && lz < 16) {
                                    FluidState adjFluid = chunk.getBlockState(adj).getFluidState();
                                    if (!adjFluid.isEmpty() && !adjFluid.isSource()) {
                                        hasFlowNeighbor = true;
                                        break;
                                    }
                                }
                            }
                            if (hasFlowNeighbor) calculated++;
                        }
                    }
                }
            }
        }

        long key = chunkKey(cx, cz);
        if (uncalculated > calculated + 2) {
            result.isNewChunk = true;
            newChunks.add(key);
            oldChunks.remove(key);
        } else if (calculated > 0) {
            result.isNewChunk = false;
            oldChunks.add(key);
            newChunks.remove(key);
        }
    }

    // ---------- METHOD 4: INHABITED TIME ----------
    private void checkInhabitedTime(LevelChunk chunk, ChunkResult result) {
        try {
            long time = chunk.getInhabitedTime();
            result.inhabitedTime = time;
            if (time > maxInhabitedTime) maxInhabitedTime = time;
        } catch (Exception ignored) {
            result.inhabitedTime = -1; // Not available
        }
    }

    // ---------- METHOD 5: BLOCK LIGHT LEAK ----------
    private void checkBlockLight(Minecraft mc, LevelChunk chunk, int cx, int cz, ChunkResult result) {
        int lightLeaks = 0;

        // Check surface blocks for unexpected block light
        for (int x = 0; x < 16; x += 2) {
            for (int z = 0; z < 16; z += 2) {
                int worldX = cx * 16 + x;
                int worldZ = cz * 16 + z;

                // Find surface Y
                int surfaceY = getHighestSolidBlock(chunk, worldX, worldZ);
                if (surfaceY < 0) continue;

                // Check block light at and just below surface
                for (int y = surfaceY; y >= Math.max(surfaceY - 5, 0); y--) {
                    BlockPos pos = new BlockPos(worldX, y, worldZ);
                    try {
                        int blockLight = mc.level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, pos);
                        if (blockLight > 0) {
                            // Check if there's a visible light source nearby
                            boolean hasVisibleSource = false;
                            for (int dx = -2; dx <= 2; dx++) {
                                for (int dz = -2; dz <= 2; dz++) {
                                    for (int dy = -2; dy <= 2; dy++) {
                                        BlockState nearState = chunk.getBlockState(
                                            new BlockPos(worldX + dx, y + dy, worldZ + dz));
                                        String name = getBlockName(nearState.getBlock());
                                        if (name != null && (name.contains("torch") || name.contains("lantern")
                                            || name.contains("glowstone") || name.contains("shroomlight")
                                            || name.contains("sea_lantern") || name.contains("campfire")
                                            || name.contains("lava") || name.contains("jack_o_lantern"))) {
                                            hasVisibleSource = true;
                                            break;
                                        }
                                    }
                                    if (hasVisibleSource) break;
                                }
                                if (hasVisibleSource) break;
                            }

                            if (!hasVisibleSource && blockLight >= 3) {
                                lightLeaks++;
                            }
                        }
                    } catch (Exception ignored) {}
                }
            }
        }

        result.blockLightLeaks = lightLeaks;
    }

    // ---------- METHOD 6: TERRAIN ROUGHNESS ----------
    private void analyzeTerrainRoughness(ChunkResult result) {
        if (result.heights == null) return;

        // Calculate standard deviation of heightmap = roughness
        double avg = result.avgHeight;
        double sumSqDiff = 0;
        int maxSlope = 0;

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                double diff = result.heights[x * 16 + z] - avg;
                sumSqDiff += diff * diff;

                // Check slope (height difference with neighbors)
                if (x < 15) {
                    int slope = Math.abs(result.heights[x * 16 + z] - result.heights[(x + 1) * 16 + z]);
                    if (slope > maxSlope) maxSlope = slope;
                }
                if (z < 15) {
                    int slope = Math.abs(result.heights[x * 16 + z] - result.heights[x * 16 + (z + 1)]);
                    if (slope > maxSlope) maxSlope = slope;
                }
            }
        }

        result.terrainRoughness = Math.sqrt(sumSqDiff / 256.0);
        result.maxSlope = maxSlope;

        // Very high roughness with player blocks = TNT/mining damage = raided
        // Moderate roughness = natural terrain
        // Low roughness with player blocks = carefully built = unraided
    }

    // ---------- METHOD 7: SECTION COUNT ----------
    private void checkSectionCount(LevelChunk chunk, ChunkResult result) {
        try {
            LevelChunkSection[] sections = chunk.getSections();
            int nonEmpty = 0;
            int belowZeroNonEmpty = 0;

            for (int i = 0; i < sections.length; i++) {
                LevelChunkSection section = sections[i];
                if (section != null && !section.hasOnlyAir()) {
                    nonEmpty++;
                    // Sections below y=0 (index depends on world min Y)
                    int sectionY = -4 + i; // overworld min section Y = -4 (y=-64)
                    if (sectionY < 0) belowZeroNonEmpty++;
                }
            }

            result.nonEmptySections = nonEmpty;
            result.belowZeroNonEmpty = belowZeroNonEmpty;
        } catch (Exception ignored) {}
    }

    // ---------- METHOD 8: STRUCTURE FILTER ----------
    private void checkStructureBlocks(ChunkResult result) {
        // If we found spawners/cobwebs/mossy cobblestone, it's likely a structure
        // Reduce sus score for structure-like findings
        if (result.structureIndicatorCount >= 2) {
            result.isLikelyStructure = true;
        }
    }

    // ---------- HELPERS ----------
    private int getHighestSolidBlock(LevelChunk chunk, int worldX, int worldZ) {
        for (int y = 128; y >= -64; y--) {
            BlockState state = chunk.getBlockState(new BlockPos(worldX, y, worldZ));
            if (!state.isAir() && !state.liquid()) return y;
        }
        return -64;
    }

    private String getBlockName(Block block) {
        try {
            var key = BuiltInRegistries.BLOCK.getKey(block);
            return key != null ? key.getPath() : null;
        } catch (Exception e) { return null; }
    }

    private boolean isPlayerOnly(String name) {
        if (PLAYER_ONLY.contains(name)) return true;
        if (name.contains("shulker_box")) return true;
        if (name.contains("concrete") && !name.contains("powder")) return true;
        if (name.contains("glazed_terracotta")) return true;
        return false;
    }

    private boolean isStructureOrPlayer(String name) {
        return STRUCTURE_OR_PLAYER.contains(name);
    }

    // ==========================================
    // METHOD 10: MOB INDICATOR SCAN
    // Pillagers, wandering traders, trader llamas = player nearby
    // These mobs spawn near players — CANNOT be patched (core mechanic)
    // ==========================================

    public void scanMobIndicators() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        mobIndicators.clear();

        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        for (Entity entity : mc.level.entitiesForRendering()) {
            EntityType<?> type = entity.getType();
            MobType mobType = null;

            if (type == EntityType.PILLAGER) {
                mobType = MobType.PILLAGER;
            } else if (type == EntityType.WANDERING_TRADER) {
                mobType = MobType.WANDERING_TRADER;
            } else if (type == EntityType.TRADER_LLAMA) {
                mobType = MobType.TRADER_LLAMA;
            } else if (type == EntityType.VINDICATOR) {
                mobType = MobType.VINDICATOR;
            } else if (type == EntityType.EVOKER) {
                mobType = MobType.EVOKER;
            } else if (type == EntityType.RAVAGER) {
                mobType = MobType.RAVAGER;
            } else if (type == EntityType.IRON_GOLEM) {
                // Iron golems spawn in villages OR near player bases
                mobType = MobType.IRON_GOLEM;
            } else if (type == EntityType.CAT) {
                // Cats spawn in villages — indicator of inhabited area
                mobType = MobType.CAT;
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
    }

    // ==========================================
    // METHOD 11: LOADED CHUNK TRACKING
    // Chunks loaded far from visible surface players = underground player
    // ==========================================

    public void onChunkLoaded(int cx, int cz) {
        long key = chunkKey(cx, cz);
        loadedChunks.add(key);

        // Record load event with timestamp
        if (recentChunkLoads.size() < MAX_CHUNK_LOAD_EVENTS) {
            recentChunkLoads.add(new ChunkLoadEvent(cx, cz, System.currentTimeMillis()));
        }
    }

    /**
     * Find chunks that loaded outside the expected render distance of any visible player.
     * These "orphan" loaded chunks suggest an underground player is loading them.
     */
    public List<OrphanChunkCluster> findOrphanChunks() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return Collections.emptyList();

        // Clean old events
        long now = System.currentTimeMillis();
        recentChunkLoads.removeIf(e -> now - e.timestamp > CHUNK_LOAD_EXPIRY_MS);

        // Get all visible surface players and their positions
        List<double[]> visiblePlayers = new ArrayList<>();
        visiblePlayers.add(new double[]{mc.player.getX(), mc.player.getZ()});
        for (var p : mc.level.players()) {
            if (p != mc.player) {
                visiblePlayers.add(new double[]{p.getX(), p.getZ()});
            }
        }

        int renderDist = mc.options.renderDistance().get();
        int renderChunks = renderDist + 2; // buffer

        // Find chunks that are NOT within render distance of any visible player
        List<ChunkLoadEvent> orphans = new ArrayList<>();
        for (ChunkLoadEvent event : recentChunkLoads) {
            boolean nearVisiblePlayer = false;
            for (double[] pp : visiblePlayers) {
                int ppCx = (int) pp[0] >> 4;
                int ppCz = (int) pp[1] >> 4;
                if (Math.abs(event.cx - ppCx) <= renderChunks &&
                    Math.abs(event.cz - ppCz) <= renderChunks) {
                    nearVisiblePlayer = true;
                    break;
                }
            }
            if (!nearVisiblePlayer) {
                orphans.add(event);
            }
        }

        if (orphans.isEmpty()) return Collections.emptyList();

        // Cluster orphan chunks
        List<OrphanChunkCluster> clusters = new ArrayList<>();
        boolean[] visited = new boolean[orphans.size()];

        for (int i = 0; i < orphans.size(); i++) {
            if (visited[i]) continue;

            List<ChunkLoadEvent> cluster = new ArrayList<>();
            Queue<Integer> queue = new LinkedList<>();
            queue.add(i);
            visited[i] = true;

            while (!queue.isEmpty()) {
                int idx = queue.poll();
                cluster.add(orphans.get(idx));
                for (int j = 0; j < orphans.size(); j++) {
                    if (visited[j]) continue;
                    if (Math.abs(orphans.get(idx).cx - orphans.get(j).cx) <= 3 &&
                        Math.abs(orphans.get(idx).cz - orphans.get(j).cz) <= 3) {
                        visited[j] = true;
                        queue.add(j);
                    }
                }
            }

            if (cluster.size() >= 2) { // need at least 2 orphan chunks to signal
                OrphanChunkCluster occ = new OrphanChunkCluster();
                double sumX = 0, sumZ = 0;
                for (ChunkLoadEvent e : cluster) {
                    sumX += e.cx * 16 + 8;
                    sumZ += e.cz * 16 + 8;
                }
                occ.centerX = sumX / cluster.size();
                occ.centerZ = sumZ / cluster.size();
                occ.chunkCount = cluster.size();
                occ.confidence = Math.min(99, cluster.size() * 15 + 20);
                clusters.add(occ);
            }
        }

        // Sort by confidence
        clusters.sort((a, b) -> Integer.compare(b.confidence, a.confidence));
        return clusters;
    }

    public void clearChunkLoads() {
        recentChunkLoads.clear();
        loadedChunks.clear();
    }

    // ==========================================
    // ANALYZE RESULTS — cluster + score + memory
    // ==========================================

    private void analyzeResults() {
        susLocations.clear();
        bestUnraided = null;

        // Calculate inhabited time stats
        long totalInhabited = 0;
        int inhabitedCount = 0;
        for (ChunkResult r : chunkResults.values()) {
            if (r.inhabitedTime > 0) {
                totalInhabited += r.inhabitedTime;
                inhabitedCount++;
            }
        }
        avgInhabitedTime = inhabitedCount > 0 ? (double) totalInhabited / inhabitedCount : 0;
        ChunkResult.avgInhabitedGlobal = avgInhabitedTime;

        // Find sus chunks — balanced: need score >= 8 to filter noise
        List<ChunkResult> susChunks = new ArrayList<>();
        for (ChunkResult r : chunkResults.values()) {
            if (r.totalSusScore >= 8) {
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

            SusLocation loc = buildSusLocation(cluster);
            if (loc != null) susLocations.add(loc);
        }

        // METHOD 10: Mob Indicator — scan for pillagers/traders/etc near sus locations
        scanMobIndicators();
        for (SusLocation loc : susLocations) {
            for (MobIndicator mob : mobIndicators) {
                double dx = loc.centerX - mob.x;
                double dz = loc.centerZ - mob.z;
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist < 256) { // within 256 blocks = relevant
                    loc.nearbyMobs.add(mob);
                    // MASSIVE score boost — mobs near base = player was here
                    switch (mob.type) {
                        case PILLAGER:
                        case VINDICATOR:
                        case EVOKER:
                        case RAVAGER:
                            loc.unraidedConfidence += 30;
                            loc.susScore += 40;
                            loc.hasMobIndicator = true;
                            break;
                        case WANDERING_TRADER:
                            loc.unraidedConfidence += 25;
                            loc.susScore += 35;
                            loc.hasMobIndicator = true;
                            break;
                        case TRADER_LLAMA:
                            loc.unraidedConfidence += 20;
                            loc.susScore += 30;
                            loc.hasMobIndicator = true;
                            break;
                        case IRON_GOLEM:
                            loc.unraidedConfidence += 15;
                            loc.susScore += 20;
                            loc.hasMobIndicator = true;
                            break;
                        case CAT:
                            loc.unraidedConfidence += 5;
                            loc.susScore += 8;
                            break;
                    }
                }
            }
        }

        // METHOD 11: Orphan chunk detection — boost locations near orphan chunks
        List<OrphanChunkCluster> orphans = findOrphanChunks();
        for (SusLocation loc : susLocations) {
            for (OrphanChunkCluster orphan : orphans) {
                double dx = loc.centerX - orphan.centerX;
                double dz = loc.centerZ - orphan.centerZ;
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist < 384) { // within 24 chunks
                    loc.unraidedConfidence += orphan.confidence / 2;
                    loc.susScore += orphan.confidence;
                    loc.hasOrphanChunks = true;
                    loc.orphanChunkCount += orphan.chunkCount;
                }
            }
        }

        // Also create standalone mob indicator locations (even without sus chunks)
        if (!mobIndicators.isEmpty()) {
            // Group nearby mobs
            Map<Long, List<MobIndicator>> mobClusters = new HashMap<>();
            for (MobIndicator mob : mobIndicators) {
                // Skip cats for standalone — too common
                if (mob.type == MobType.CAT) continue;
                long key = chunkKey(mob.chunkX / 4, mob.chunkZ / 4); // 4-chunk grid
                mobClusters.computeIfAbsent(key, k -> new ArrayList<>()).add(mob);
            }
            for (var entry : mobClusters.entrySet()) {
                List<MobIndicator> mobs = entry.getValue();
                // Check if already covered by existing sus location
                double mobX = 0, mobZ = 0;
                for (MobIndicator m : mobs) { mobX += m.x; mobZ += m.z; }
                mobX /= mobs.size();
                mobZ /= mobs.size();

                boolean alreadyCovered = false;
                for (SusLocation loc : susLocations) {
                    double dx = loc.centerX - mobX;
                    double dz = loc.centerZ - mobZ;
                    if (Math.sqrt(dx * dx + dz * dz) < 128) {
                        alreadyCovered = true;
                        break;
                    }
                }

                if (!alreadyCovered) {
                    SusLocation mobLoc = new SusLocation();
                    mobLoc.centerX = mobX;
                    mobLoc.centerZ = mobZ;
                    mobLoc.chunkCount = 1;
                    mobLoc.hasMobIndicator = true;
                    mobLoc.nearbyMobs.addAll(mobs);
                    mobLoc.type = SusType.MOB_INDICATOR;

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
                    mobLoc.susScore = score;
                    mobLoc.unraidedConfidence = Math.min(99, score);
                    mobLoc.methodsTriggered = 1;
                    susLocations.add(mobLoc);
                }
            }
        }

        // Also create standalone orphan chunk locations
        for (OrphanChunkCluster orphan : orphans) {
            boolean alreadyCovered = false;
            for (SusLocation loc : susLocations) {
                double dx = loc.centerX - orphan.centerX;
                double dz = loc.centerZ - orphan.centerZ;
                if (Math.sqrt(dx * dx + dz * dz) < 128) {
                    alreadyCovered = true;
                    break;
                }
            }
            if (!alreadyCovered) {
                SusLocation chunkLoc = new SusLocation();
                chunkLoc.centerX = orphan.centerX;
                chunkLoc.centerZ = orphan.centerZ;
                chunkLoc.chunkCount = orphan.chunkCount;
                chunkLoc.hasOrphanChunks = true;
                chunkLoc.orphanChunkCount = orphan.chunkCount;
                chunkLoc.type = SusType.CHUNK_LOAD;
                chunkLoc.susScore = orphan.confidence;
                chunkLoc.unraidedConfidence = orphan.confidence;
                chunkLoc.methodsTriggered = 1;
                susLocations.add(chunkLoc);
            }
        }

        // METHOD 9: Multi-RTP Memory — check if any location was seen before
        long now = System.currentTimeMillis();
        // Clean expired memory
        rtpMemory.removeIf(e -> now - e.timestamp > MEMORY_EXPIRY_MS);

        for (SusLocation loc : susLocations) {
            int memoryHits = 0;
            for (MemoryEntry mem : rtpMemory) {
                double dx = loc.centerX - mem.x;
                double dz = loc.centerZ - mem.z;
                if (Math.sqrt(dx * dx + dz * dz) < 128) {
                    memoryHits++;
                    loc.unraidedConfidence += 15; // Seen before = more likely real
                }
            }
            loc.memoryHits = memoryHits;

            // Save to memory
            if (loc.unraidedConfidence > 20 && rtpMemory.size() < MAX_MEMORY) {
                rtpMemory.add(new MemoryEntry(loc.centerX, loc.centerZ, now, rtpCount));
            }
        }

        // Sort: UNRAIDED > HIDDEN > POSSIBLE > rest. NEVER show raided as best
        susLocations.sort((a, b) -> {
            int rankA = typeRank(a.type);
            int rankB = typeRank(b.type);
            if (rankA != rankB) return Integer.compare(rankA, rankB);
            return Integer.compare(b.unraidedConfidence, a.unraidedConfidence);
        });

        // Best = first NON-raided, NON-structure result
        // MOB_INDICATOR and CHUNK_LOAD are TOP PRIORITY
        bestUnraided = null;
        for (SusLocation loc : susLocations) {
            if (loc.type != SusType.LIKELY_RAIDED && loc.type != SusType.STRUCTURE
                && loc.type != SusType.ENTRANCE) {
                bestUnraided = loc;
                break;
            }
        }
    }

    private SusLocation buildSusLocation(List<ChunkResult> cluster) {
        SusLocation loc = new SusLocation();
        double sumX = 0, sumZ = 0;
        int totalPlayerOnly = 0;
        int totalStructure = 0;
        boolean anyLargeDamage = false;
        boolean anySmallHole = false;
        boolean anyWaterColumn = false;
        boolean anyShulker = false;
        boolean anyBed = false;
        boolean anyStructure = false;
        int oldChunkCount = 0;
        int newChunkCount = 0;
        long maxInhabited = 0;
        int totalLightLeaks = 0;
        double maxRoughness = 0;
        int maxBelowZero = 0;
        Set<String> allBlockTypes = new HashSet<>();
        int methodsTriggered = 0;

        int totalDebris = 0, totalObsidian = 0, totalExposedStone = 0;
        int totalGrief = 0, totalLava = 0;
        boolean anyPillar = false;

        for (ChunkResult r : cluster) {
            sumX += r.cx * 16 + 8;
            sumZ += r.cz * 16 + 8;
            totalPlayerOnly += r.playerOnlyBlocks;
            totalStructure += r.structureOrPlayerBlocks;
            if (r.hasLargeDamage) anyLargeDamage = true;
            if (r.hasSmallHole) anySmallHole = true;
            if (r.hasWaterColumn) anyWaterColumn = true;
            if (r.shulkerCount > 0) anyShulker = true;
            if (r.hasBed) anyBed = true;
            if (r.isLikelyStructure) anyStructure = true;
            allBlockTypes.addAll(r.susBlockTypes);
            if (r.inhabitedTime > maxInhabited) maxInhabited = r.inhabitedTime;
            totalLightLeaks += r.blockLightLeaks;
            if (r.terrainRoughness > maxRoughness) maxRoughness = r.terrainRoughness;
            if (r.belowZeroNonEmpty > maxBelowZero) maxBelowZero = r.belowZeroNonEmpty;

            // Raid indicators
            totalDebris += r.raidDebrisCount;
            totalObsidian += r.obsidianCount;
            totalExposedStone += r.exposedStoneCount;
            totalGrief += r.griefBlockCount;
            totalLava += r.surfaceLavaCount;
            if (r.hasPillarDown) anyPillar = true;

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
        loc.maxInhabitedTime = maxInhabited;
        loc.lightLeaks = totalLightLeaks;
        loc.terrainRoughness = maxRoughness;
        loc.belowZeroSections = maxBelowZero;

        // ====== COMPOSITE SCORING ======

        double score = 0;

        // M1: Surface blocks
        if (totalPlayerOnly > 0) { score += totalPlayerOnly * 3; methodsTriggered++; }
        score += totalStructure;

        // M1 specials
        if (anyShulker) { score += 40; }
        if (anyBed) score += 12;
        if (allBlockTypes.size() >= 5) score += 15;
        if (allBlockTypes.size() >= 10) score += 10;
        if (anyWaterColumn) score += 8;

        // M2: Holes
        if (anySmallHole && !anyLargeDamage) { score += 12; methodsTriggered++; }

        // M3: OldChunks
        if (oldChunkCount > 0) { score += oldChunkCount * 5; methodsTriggered++; }
        if (newChunkCount > oldChunkCount) score += 10; // surrounded by new = remote

        // M4: InhabitedTime — HUGE signal
        if (maxInhabited > 0 && avgInhabitedTime > 0) {
            double ratio = maxInhabited / avgInhabitedTime;
            if (ratio > 5) { score += 30; methodsTriggered++; }
            else if (ratio > 3) { score += 20; methodsTriggered++; }
            else if (ratio > 2) { score += 10; methodsTriggered++; }
        }

        // M5: Block light leaks
        if (totalLightLeaks > 0) { score += totalLightLeaks * 8; methodsTriggered++; }

        // M6: Terrain roughness
        if (maxRoughness > 8 && totalPlayerOnly > 0) {
            // High roughness + player blocks = modified terrain
            score += 5;
        }

        // M7: Below-zero sections
        if (maxBelowZero > 6) { score += 15; methodsTriggered++; }
        else if (maxBelowZero > 4) { score += 8; methodsTriggered++; }

        // ====== HARDCORE RAID PENALTY — NEVER SHOW RAIDED ======
        double raidPenalty = 0;

        // Large terrain damage = TNT craters, dug out
        if (anyLargeDamage) raidPenalty += 50;
        int damagedChunks = 0;
        for (ChunkResult r : cluster) {
            if (r.hasLargeDamage) damagedChunks++;
        }
        raidPenalty += damagedChunks * 15;

        // Cobblestone debris on surface = miners left mess
        // Need a LOT — a few cobble is normal near villages/structures
        if (totalDebris >= 10) raidPenalty += 30;
        else if (totalDebris >= 5) raidPenalty += 15;

        // Obsidian = lava cast grief (100% raided)
        if (totalObsidian >= 3) raidPenalty += 60;
        else if (totalObsidian >= 1) raidPenalty += 25;

        // Exposed stone/deepslate on surface = terrain ripped open
        // BUT mountains naturally have stone on surface, so need high count
        if (totalExposedStone >= 15) raidPenalty += 25;
        else if (totalExposedStone >= 8) raidPenalty += 10;

        // Grief blocks (netherrack, end stone, fire) = 100% grief
        if (totalGrief >= 2) raidPenalty += 50;
        else if (totalGrief >= 1) raidPenalty += 20;

        // Lava on surface = lava grief
        if (totalLava >= 1) raidPenalty += 40;

        // 1-wide pillar = raider pillared down
        if (anyPillar) raidPenalty += 35;

        // High roughness + large damage = TNT damage confirmed
        if (maxRoughness > 12 && anyLargeDamage) raidPenalty += 20;
        if (maxRoughness > 8 && totalDebris > 0) raidPenalty += 10;

        // Many old chunks around — only penalize if other raid signs exist
        if (oldChunkCount >= 5 && (totalDebris > 0 || totalObsidian > 0 || totalGrief > 0)) raidPenalty += 15;

        // Too many player blocks spread around = looted/broken base
        if (totalPlayerOnly > 30 && anyLargeDamage) raidPenalty += 20;

        // Multiple holes = multiple raiders digging in
        int holeChunks = 0;
        for (ChunkResult r : cluster) {
            if (r.hasSmallHole) holeChunks++;
        }
        if (holeChunks >= 3 && anyLargeDamage) raidPenalty += 15;

        // ====== STRUCTURE FILTER ======
        if (anyStructure) {
            score *= 0.5;
            loc.isStructure = true;
        }

        // ====== FINAL CLASSIFICATION ======
        loc.susScore = (int) score;
        loc.raidProbability = Math.min(99, (int) raidPenalty);
        loc.unraidedConfidence = Math.max(1, Math.min(99, (int)(score - raidPenalty)));
        loc.methodsTriggered = methodsTriggered;

        if (score < 10) return null; // Filter weak signals

        // Classification — threshold 45 to avoid false raid flags
        if (loc.raidProbability >= 45) {
            loc.type = SusType.LIKELY_RAIDED;
        } else if (anyStructure && totalPlayerOnly == 0) {
            loc.type = SusType.STRUCTURE;
        } else if (totalPlayerOnly > 0 || anyShulker || anyBed || (maxInhabited > avgInhabitedTime * 5)) {
            loc.type = SusType.UNRAIDED_BASE;
        } else if (totalLightLeaks > 0 || maxBelowZero > 4) {
            loc.type = SusType.HIDDEN_BASE;
        } else if (totalStructure > 0) {
            loc.type = SusType.POSSIBLE_BASE;
        } else if (anySmallHole || anyWaterColumn) {
            loc.type = SusType.ENTRANCE;
        } else {
            loc.type = SusType.POSSIBLE_BASE;
        }

        return loc;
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
    public int getRtpCount() { return rtpCount; }
    public int getMemorySize() { return rtpMemory.size(); }
    public List<MobIndicator> getMobIndicators() { return mobIndicators; }
    public int getMobIndicatorCount() { return mobIndicators.size(); }
    public List<OrphanChunkCluster> getOrphanClusters() { return findOrphanChunks(); }

    private int typeRank(SusType type) {
        return switch (type) {
            case MOB_INDICATOR -> 0;  // Mobs = highest priority (player confirmed nearby)
            case CHUNK_LOAD -> 0;     // Orphan chunks = underground player
            case UNRAIDED_BASE -> 1;
            case HIDDEN_BASE -> 2;
            case POSSIBLE_BASE -> 3;
            case ENTRANCE -> 4;
            case STRUCTURE -> 5;
            case LIKELY_RAIDED -> 6;
        };
    }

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
        UNRAIDED_BASE,   // Player blocks, no raid damage
        HIDDEN_BASE,     // Light leaks or below-zero sections, no surface blocks
        POSSIBLE_BASE,   // Structure blocks, might be base or generated
        LIKELY_RAIDED,   // Significant terrain damage
        ENTRANCE,        // Hole or water column only
        STRUCTURE,       // Likely vanilla generated structure
        MOB_INDICATOR,   // Pillagers/traders found = player nearby
        CHUNK_LOAD       // Orphan loaded chunks = underground player
    }

    public enum MobType {
        PILLAGER, WANDERING_TRADER, TRADER_LLAMA,
        VINDICATOR, EVOKER, RAVAGER,
        IRON_GOLEM, CAT
    }

    public static class ChunkResult {
        public final int cx, cz;
        // M1: blocks
        public int playerOnlyBlocks = 0;
        public int structureOrPlayerBlocks = 0;
        public int shulkerCount = 0;
        public boolean hasColoredBlocks = false;
        public boolean hasBed = false;
        public boolean hasWaterColumn = false;
        public Set<String> susBlockTypes = new HashSet<>();
        public int firstSusX = 0, firstSusY = -999, firstSusZ = 0;
        // M2: heightmap
        public double avgHeight = 64;
        public int[] heights;
        public int holeCount = 0;
        public int largeHoleBlocks = 0;
        public boolean hasSmallHole = false;
        public boolean hasLargeDamage = false;
        // M3: newchunks
        public boolean isNewChunk = false;
        // M4: inhabited time
        public long inhabitedTime = -1;
        // M5: light
        public int blockLightLeaks = 0;
        // M6: roughness
        public double terrainRoughness = 0;
        public int maxSlope = 0;
        // M7: sections
        public int nonEmptySections = 0;
        public int belowZeroNonEmpty = 0;
        // M8: structure
        public int structureIndicatorCount = 0;
        public boolean isLikelyStructure = false;
        // RAID indicators
        public int raidDebrisCount = 0;     // cobble on surface
        public int obsidianCount = 0;        // lava cast
        public int exposedStoneCount = 0;    // ripped terrain
        public int griefBlockCount = 0;      // netherrack/end stone/fire
        public int surfaceLavaCount = 0;     // lava grief
        public boolean hasPillarDown = false; // 1-wide pillar
        // composite
        public int totalSusScore = 0;

        public ChunkResult(int cx, int cz) { this.cx = cx; this.cz = cz; }

        public void calculate() {
            // Player-only blocks are strongest signal (3 pts each)
            // Structure-or-player blocks worth less (1 pt each)
            totalSusScore = playerOnlyBlocks * 3 + structureOrPlayerBlocks
                + shulkerCount * 10 + (hasBed ? 5 : 0)
                + (blockLightLeaks * 4)
                + (belowZeroNonEmpty > 6 ? 10 : 0);
            if (inhabitedTime > 0 && avgInhabitedGlobal > 0 && inhabitedTime > avgInhabitedGlobal * 5) {
                totalSusScore += 12;
            }
            if (isLikelyStructure) totalSusScore = (int)(totalSusScore * 0.4);
            if (hasLargeDamage) totalSusScore = Math.max(1, totalSusScore);
        }

        // hack: set by parent during analysis
        static double avgInhabitedGlobal = 0;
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
        // METHOD 10: Mob indicators
        public boolean hasMobIndicator;
        public List<MobIndicator> nearbyMobs = new ArrayList<>();
        // METHOD 11: Orphan chunks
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

    public static class MemoryEntry {
        public final double x, z;
        public final long timestamp;
        public final int rtpNum;
        public MemoryEntry(double x, double z, long timestamp, int rtpNum) {
            this.x = x; this.z = z; this.timestamp = timestamp; this.rtpNum = rtpNum;
        }
    }
}
