package com.playermod.scanner;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DugChecker v15 — Structural terrain analysis (Specter-style "dug check").
 *
 * FIXES from v14:
 * - Natural caves no longer false flag after RTP
 * - Air ratio alone is NOT enough — requires placed blocks OR flat floors
 * - Higher thresholds for deep underground detection
 * - Lush caves, dripstone caves, ancient city blocks added to natural set
 * - Minimum 2 modified chunks before showing any detection
 * - Trail mines and trial chambers blocks added to natural set
 *
 * Detection:
 * - Non-natural blocks placed underground = strongest signal
 * - Flat floors (uniform Y level with air above) = player room
 * - Air pockets with placed blocks = player dug + built
 * - Progressive narrowing: centroid converges as you explore
 */
public class DugChecker {

    private static final Set<Block> NATURAL_STONE = new HashSet<>();
    private static final Set<Block> NATURAL_UNDERGROUND = new HashSet<>();

    static {
        NATURAL_STONE.add(Blocks.STONE);
        NATURAL_STONE.add(Blocks.DEEPSLATE);
        NATURAL_STONE.add(Blocks.TUFF);
        NATURAL_STONE.add(Blocks.GRANITE);
        NATURAL_STONE.add(Blocks.DIORITE);
        NATURAL_STONE.add(Blocks.ANDESITE);
        NATURAL_STONE.add(Blocks.CALCITE);
        NATURAL_STONE.add(Blocks.SMOOTH_BASALT);
        NATURAL_STONE.add(Blocks.BASALT);
        NATURAL_STONE.add(Blocks.BLACKSTONE);

        NATURAL_UNDERGROUND.addAll(NATURAL_STONE);
        NATURAL_UNDERGROUND.add(Blocks.AIR);
        NATURAL_UNDERGROUND.add(Blocks.CAVE_AIR);
        NATURAL_UNDERGROUND.add(Blocks.WATER);
        NATURAL_UNDERGROUND.add(Blocks.LAVA);
        NATURAL_UNDERGROUND.add(Blocks.GRAVEL);
        NATURAL_UNDERGROUND.add(Blocks.DIRT);
        NATURAL_UNDERGROUND.add(Blocks.SAND);
        NATURAL_UNDERGROUND.add(Blocks.CLAY);
        NATURAL_UNDERGROUND.add(Blocks.BEDROCK);

        // Ores
        NATURAL_UNDERGROUND.add(Blocks.COAL_ORE);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_COAL_ORE);
        NATURAL_UNDERGROUND.add(Blocks.IRON_ORE);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_IRON_ORE);
        NATURAL_UNDERGROUND.add(Blocks.COPPER_ORE);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_COPPER_ORE);
        NATURAL_UNDERGROUND.add(Blocks.GOLD_ORE);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_GOLD_ORE);
        NATURAL_UNDERGROUND.add(Blocks.REDSTONE_ORE);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_REDSTONE_ORE);
        NATURAL_UNDERGROUND.add(Blocks.LAPIS_ORE);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_LAPIS_ORE);
        NATURAL_UNDERGROUND.add(Blocks.DIAMOND_ORE);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_DIAMOND_ORE);
        NATURAL_UNDERGROUND.add(Blocks.EMERALD_ORE);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_EMERALD_ORE);

        // Amethyst geode
        NATURAL_UNDERGROUND.add(Blocks.AMETHYST_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.BUDDING_AMETHYST);
        NATURAL_UNDERGROUND.add(Blocks.SMALL_AMETHYST_BUD);
        NATURAL_UNDERGROUND.add(Blocks.MEDIUM_AMETHYST_BUD);
        NATURAL_UNDERGROUND.add(Blocks.LARGE_AMETHYST_BUD);
        NATURAL_UNDERGROUND.add(Blocks.AMETHYST_CLUSTER);

        // Lush caves (huge false positive source!)
        NATURAL_UNDERGROUND.add(Blocks.MOSS_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.MOSS_CARPET);
        NATURAL_UNDERGROUND.add(Blocks.HANGING_ROOTS);
        NATURAL_UNDERGROUND.add(Blocks.ROOTED_DIRT);
        NATURAL_UNDERGROUND.add(Blocks.AZALEA_LEAVES);
        NATURAL_UNDERGROUND.add(Blocks.FLOWERING_AZALEA_LEAVES);
        NATURAL_UNDERGROUND.add(Blocks.CAVE_VINES);
        NATURAL_UNDERGROUND.add(Blocks.CAVE_VINES_PLANT);
        NATURAL_UNDERGROUND.add(Blocks.SPORE_BLOSSOM);
        NATURAL_UNDERGROUND.add(Blocks.BIG_DRIPLEAF);
        NATURAL_UNDERGROUND.add(Blocks.BIG_DRIPLEAF_STEM);
        NATURAL_UNDERGROUND.add(Blocks.SMALL_DRIPLEAF);
        NATURAL_UNDERGROUND.add(Blocks.AZALEA);
        NATURAL_UNDERGROUND.add(Blocks.FLOWERING_AZALEA);
        NATURAL_UNDERGROUND.add(Blocks.CLAY);

        // Dripstone caves
        NATURAL_UNDERGROUND.add(Blocks.DRIPSTONE_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.POINTED_DRIPSTONE);

        // Sculk biome / deep dark / ancient city
        NATURAL_UNDERGROUND.add(Blocks.SCULK);
        NATURAL_UNDERGROUND.add(Blocks.SCULK_VEIN);
        NATURAL_UNDERGROUND.add(Blocks.SCULK_SENSOR);
        NATURAL_UNDERGROUND.add(Blocks.SCULK_CATALYST);
        NATURAL_UNDERGROUND.add(Blocks.SCULK_SHRIEKER);
        NATURAL_UNDERGROUND.add(Blocks.REINFORCED_DEEPSLATE);
        NATURAL_UNDERGROUND.add(Blocks.DARK_OAK_LOG);
        NATURAL_UNDERGROUND.add(Blocks.DARK_OAK_PLANKS);
        NATURAL_UNDERGROUND.add(Blocks.COBBLED_DEEPSLATE);
        NATURAL_UNDERGROUND.add(Blocks.POLISHED_DEEPSLATE);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_BRICKS);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_TILES);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_BRICK_WALL);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_TILE_WALL);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_BRICK_SLAB);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_TILE_SLAB);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_BRICK_STAIRS);
        NATURAL_UNDERGROUND.add(Blocks.DEEPSLATE_TILE_STAIRS);
        NATURAL_UNDERGROUND.add(Blocks.CHISELED_DEEPSLATE);
        NATURAL_UNDERGROUND.add(Blocks.CRACKED_DEEPSLATE_BRICKS);
        NATURAL_UNDERGROUND.add(Blocks.CRACKED_DEEPSLATE_TILES);
        NATURAL_UNDERGROUND.add(Blocks.SOUL_LANTERN);
        NATURAL_UNDERGROUND.add(Blocks.SOUL_SAND);
        NATURAL_UNDERGROUND.add(Blocks.SOUL_SOIL);
        NATURAL_UNDERGROUND.add(Blocks.CANDLE);
        // Ancient city wool — use registry name check in analyzeChunk instead
        // (wool constants renamed in MC 26.3)

        // Dungeon / mineshaft / stronghold
        NATURAL_UNDERGROUND.add(Blocks.SPAWNER);
        NATURAL_UNDERGROUND.add(Blocks.MOSSY_COBBLESTONE);
        NATURAL_UNDERGROUND.add(Blocks.COBBLESTONE);
        NATURAL_UNDERGROUND.add(Blocks.OAK_PLANKS);
        NATURAL_UNDERGROUND.add(Blocks.OAK_FENCE);
        NATURAL_UNDERGROUND.add(Blocks.SPRUCE_PLANKS);
        NATURAL_UNDERGROUND.add(Blocks.SPRUCE_FENCE);
        NATURAL_UNDERGROUND.add(Blocks.RAIL);
        NATURAL_UNDERGROUND.add(Blocks.TORCH);
        NATURAL_UNDERGROUND.add(Blocks.WALL_TORCH);
        NATURAL_UNDERGROUND.add(Blocks.COBWEB);
        NATURAL_UNDERGROUND.add(Blocks.CHEST);
        NATURAL_UNDERGROUND.add(Blocks.STONE_BRICKS);
        NATURAL_UNDERGROUND.add(Blocks.MOSSY_STONE_BRICKS);
        NATURAL_UNDERGROUND.add(Blocks.CRACKED_STONE_BRICKS);
        NATURAL_UNDERGROUND.add(Blocks.INFESTED_STONE);
        NATURAL_UNDERGROUND.add(Blocks.INFESTED_DEEPSLATE);
        NATURAL_UNDERGROUND.add(Blocks.INFESTED_STONE_BRICKS);
        NATURAL_UNDERGROUND.add(Blocks.IRON_BARS);
        NATURAL_UNDERGROUND.add(Blocks.END_PORTAL_FRAME);
        NATURAL_UNDERGROUND.add(Blocks.END_PORTAL);
        NATURAL_UNDERGROUND.add(Blocks.STONE_BRICK_STAIRS);

        // Trial chambers (MC 1.21+)
        NATURAL_UNDERGROUND.add(Blocks.TUFF_BRICKS);
        NATURAL_UNDERGROUND.add(Blocks.CHISELED_TUFF);
        NATURAL_UNDERGROUND.add(Blocks.CHISELED_TUFF_BRICKS);
        NATURAL_UNDERGROUND.add(Blocks.POLISHED_TUFF);
        NATURAL_UNDERGROUND.add(Blocks.TUFF_BRICK_STAIRS);
        NATURAL_UNDERGROUND.add(Blocks.TUFF_BRICK_SLAB);
        NATURAL_UNDERGROUND.add(Blocks.TUFF_BRICK_WALL);
        NATURAL_UNDERGROUND.add(Blocks.POLISHED_TUFF_STAIRS);
        NATURAL_UNDERGROUND.add(Blocks.POLISHED_TUFF_SLAB);
        NATURAL_UNDERGROUND.add(Blocks.POLISHED_TUFF_WALL);
        NATURAL_UNDERGROUND.add(Blocks.TUFF_STAIRS);
        NATURAL_UNDERGROUND.add(Blocks.TUFF_SLAB);
        NATURAL_UNDERGROUND.add(Blocks.TUFF_WALL);
        NATURAL_UNDERGROUND.add(Blocks.TRIAL_SPAWNER);
        NATURAL_UNDERGROUND.add(Blocks.VAULT);

        // Misc natural underground
        NATURAL_UNDERGROUND.add(Blocks.ICE);
        NATURAL_UNDERGROUND.add(Blocks.PACKED_ICE);
        NATURAL_UNDERGROUND.add(Blocks.SNOW_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.OBSIDIAN);
        NATURAL_UNDERGROUND.add(Blocks.GLOW_LICHEN);
        NATURAL_UNDERGROUND.add(Blocks.POWDER_SNOW);
        NATURAL_UNDERGROUND.add(Blocks.MUD);
        NATURAL_UNDERGROUND.add(Blocks.MUDDY_MANGROVE_ROOTS);
        NATURAL_UNDERGROUND.add(Blocks.MANGROVE_ROOTS);
        NATURAL_UNDERGROUND.add(Blocks.SUSPICIOUS_SAND);
        NATURAL_UNDERGROUND.add(Blocks.SUSPICIOUS_GRAVEL);

        // Copper (natural in MC 26.3)
        NATURAL_UNDERGROUND.add(Blocks.RAW_COPPER_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.RAW_IRON_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.RAW_GOLD_BLOCK);
    }

    /** Per-chunk dug analysis results */
    private final Map<Long, DugResult> dugResults = new ConcurrentHashMap<>();

    // Narrowing centroid — weighted center of all modified chunks
    private double centroidX = 0;
    private double centroidZ = 0;
    private int modifiedCount = 0;
    private double narrowRadius = Double.MAX_VALUE;
    private int confidence = 0;

    /**
     * Analyze a chunk for signs of player modification.
     * v15 FIX: Air ratio alone is NOT enough to flag.
     * Must have placed blocks OR flat floors to trigger.
     */
    public DugResult analyzeChunk(LevelChunk chunk) {
        int cx = chunk.getPos().x();
        int cz = chunk.getPos().z();
        long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);

        // Skip if already analyzed
        if (dugResults.containsKey(key)) return dugResults.get(key);

        int dugScore = 0;
        int placedBlocks = 0;
        int unnaturalAir = 0;
        int flatFloors = 0;

        LevelChunkSection[] sections = chunk.getSections();

        for (int si = 0; si < sections.length; si++) {
            LevelChunkSection section = sections[si];
            if (section == null || section.hasOnlyAir()) continue;

            // Section Y: overworld starts at -64
            int sectionY = -64 + si * 16;

            // Only analyze underground (below Y=40)
            if (sectionY >= 40) continue;

            int airCount = 0;
            int stoneCount = 0;
            int placedCount = 0;
            int totalSampled = 0;
            int[] floorHits = new int[16];

            // Sample on 2-block grid for speed
            for (int x = 0; x < 16; x += 2) {
                for (int z = 0; z < 16; z += 2) {
                    for (int y = 0; y < 16; y++) {
                        totalSampled++;
                        BlockState state = section.getStates().get(x, y, z);
                        Block block = state.getBlock();

                        if (state.isAir()) {
                            airCount++;
                            // Check below: air above solid = potential floor
                            if (y > 0) {
                                BlockState below = section.getStates().get(x, y - 1, z);
                                if (!below.isAir() && below.getFluidState().isEmpty()) {
                                    floorHits[y]++;
                                }
                            }
                        } else if (NATURAL_STONE.contains(block)) {
                            stoneCount++;
                        } else if (!NATURAL_UNDERGROUND.contains(block)) {
                            // Check registry name for blocks with renamed constants
                            try {
                                String path = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).getPath();
                                if (path.contains("_wool") || path.contains("_carpet") ||
                                    path.contains("_candle")) {
                                    // Ancient city / natural decoration — skip
                                } else {
                                    placedCount++;
                                }
                            } catch (Exception e) {
                                placedCount++;
                            }
                        }
                    }
                }
            }

            if (totalSampled == 0) continue;

            // Deep underground analysis (below Y=0)
            if (sectionY < 0) {
                float airRatio = (float) airCount / totalSampled;

                // NON-NATURAL BLOCKS = strongest signal (always counts)
                if (placedCount > 0) {
                    placedBlocks += placedCount;
                    dugScore += placedCount * 12;

                    // Extra bonus if air ratio is also unnatural (someone dug AND built)
                    if (airRatio > 0.20f && airRatio < 0.80f) {
                        dugScore += (int) (airRatio * 20);
                        unnaturalAir += (int) (airRatio * 20);
                    }
                }
                // Air ratio ALONE is NOT enough — natural caves have high air.
                // Only score air if there are also placed blocks in the CHUNK (not section)
                // This is handled after the section loop.
            } else {
                // Y 0-40: only placed blocks matter
                if (placedCount > 0) {
                    placedBlocks += placedCount;
                    dugScore += placedCount * 5;
                }
            }

            // Flat floor detection: many blocks at same Y with air above = room
            // Require 12+ hits (stricter than v14's 10 to reduce natural cave floors)
            for (int y = 0; y < 16; y++) {
                if (floorHits[y] >= 12) {
                    flatFloors++;
                    dugScore += 20;
                }
            }
        }

        // Post-processing: if chunk has ONLY air anomaly but zero placed blocks
        // and zero flat floors, it's likely a natural cave — slash the score
        if (placedBlocks == 0 && flatFloors == 0) {
            dugScore = dugScore / 4; // drastically reduce natural cave false flags
        }

        DugResult result = new DugResult(cx, cz, dugScore, placedBlocks, unnaturalAir, flatFloors);
        dugResults.put(key, result);

        // Recalculate narrowing if significant
        // v15: require higher threshold (20 not 15) to reduce noise
        if (dugScore >= 20) {
            updateNarrowing();
        }

        return result;
    }

    /**
     * Progressive narrowing — calculates weighted centroid of modified chunks.
     * v15 FIX: Minimum 2 chunks before showing detection (1 chunk = likely noise)
     */
    private void updateNarrowing() {
        double sumX = 0, sumZ = 0, sumW = 0;
        int count = 0;

        for (DugResult r : dugResults.values()) {
            if (r.dugScore < 20) continue;
            double w = r.dugScore;
            sumX += (r.cx * 16.0 + 8) * w;
            sumZ += (r.cz * 16.0 + 8) * w;
            sumW += w;
            count++;
        }

        if (count >= 2 && sumW > 0) { // v15: minimum 2 chunks
            centroidX = sumX / sumW;
            centroidZ = sumZ / sumW;
            modifiedCount = count;

            // Calculate spread radius
            double maxDist = 0;
            for (DugResult r : dugResults.values()) {
                if (r.dugScore < 20) continue;
                double dx = (r.cx * 16.0 + 8) - centroidX;
                double dz = (r.cz * 16.0 + 8) - centroidZ;
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d > maxDist) maxDist = d;
            }
            narrowRadius = maxDist;

            // Confidence based on data density and spread
            if (count >= 6 && narrowRadius < 48) {
                confidence = 98;
            } else if (count >= 4 && narrowRadius < 80) {
                confidence = 90;
            } else if (count >= 3 && narrowRadius < 128) {
                confidence = 75;
            } else if (count >= 2 && narrowRadius < 200) {
                confidence = 55;
            } else {
                confidence = 30;
            }
        } else {
            // Not enough data yet — reset detection
            modifiedCount = 0;
            confidence = 0;
        }
    }

    // Getters
    public Map<Long, DugResult> getDugResults() { return dugResults; }
    public double getCentroidX() { return centroidX; }
    public double getCentroidZ() { return centroidZ; }
    public int getModifiedCount() { return modifiedCount; }
    public double getNarrowRadius() { return narrowRadius; }
    public int getConfidence() { return confidence; }
    public boolean hasDetection() { return modifiedCount >= 2; } // v15: minimum 2

    public List<DugResult> getTopResults(int n) {
        List<DugResult> all = new ArrayList<>();
        for (DugResult r : dugResults.values()) {
            if (r.dugScore >= 10) all.add(r);
        }
        all.sort((a, b) -> Integer.compare(b.dugScore, a.dugScore));
        return all.subList(0, Math.min(n, all.size()));
    }

    public void reset() {
        dugResults.clear();
        centroidX = 0;
        centroidZ = 0;
        modifiedCount = 0;
        narrowRadius = Double.MAX_VALUE;
        confidence = 0;
    }

    /**
     * Per-chunk modification analysis result.
     */
    public static class DugResult {
        public final int cx, cz;
        public final int dugScore;
        public final int placedBlocks;
        public final int unnaturalAir;
        public final int flatFloors;

        public DugResult(int cx, int cz, int dugScore, int placedBlocks,
                         int unnaturalAir, int flatFloors) {
            this.cx = cx;
            this.cz = cz;
            this.dugScore = dugScore;
            this.placedBlocks = placedBlocks;
            this.unnaturalAir = unnaturalAir;
            this.flatFloors = flatFloors;
        }

        public int blockX() { return cx * 16 + 8; }
        public int blockZ() { return cz * 16 + 8; }
    }
}
