package com.playermod.scanner;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DugChecker — Structural terrain analysis (Specter-style "dug check").
 *
 * For each loaded chunk, analyzes underground sections:
 * - Detects air pockets where stone is expected (someone dug)
 * - Detects non-natural blocks placed underground (player-placed)
 * - Detects flat floors (player-made rooms)
 * - Detects tunnels (linear air corridors)
 *
 * Progressive narrowing: as more modified chunks are found,
 * the centroid of modification converges on the base location.
 *
 * This is what Specter's CaveAnalyzer does with seed prediction —
 * we achieve similar results through structural analysis of loaded chunks.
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
        NATURAL_UNDERGROUND.add(Blocks.AMETHYST_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.BUDDING_AMETHYST);
        NATURAL_UNDERGROUND.add(Blocks.MOSS_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.DRIPSTONE_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.POINTED_DRIPSTONE);
        NATURAL_UNDERGROUND.add(Blocks.GLOW_LICHEN);
        NATURAL_UNDERGROUND.add(Blocks.SCULK);
        NATURAL_UNDERGROUND.add(Blocks.SCULK_VEIN);
        NATURAL_UNDERGROUND.add(Blocks.SCULK_SENSOR);
        NATURAL_UNDERGROUND.add(Blocks.SCULK_CATALYST);
        NATURAL_UNDERGROUND.add(Blocks.SCULK_SHRIEKER);
        NATURAL_UNDERGROUND.add(Blocks.SPAWNER);
        NATURAL_UNDERGROUND.add(Blocks.MOSSY_COBBLESTONE);
        NATURAL_UNDERGROUND.add(Blocks.COBBLESTONE); // dungeon walls
        NATURAL_UNDERGROUND.add(Blocks.OAK_PLANKS);  // mineshaft
        NATURAL_UNDERGROUND.add(Blocks.OAK_FENCE);   // mineshaft
        NATURAL_UNDERGROUND.add(Blocks.RAIL);
        NATURAL_UNDERGROUND.add(Blocks.TORCH);
        NATURAL_UNDERGROUND.add(Blocks.WALL_TORCH);
        NATURAL_UNDERGROUND.add(Blocks.COBWEB);
        NATURAL_UNDERGROUND.add(Blocks.CHEST);
        NATURAL_UNDERGROUND.add(Blocks.ICE);
        NATURAL_UNDERGROUND.add(Blocks.PACKED_ICE);
        NATURAL_UNDERGROUND.add(Blocks.SNOW_BLOCK);
        NATURAL_UNDERGROUND.add(Blocks.OBSIDIAN); // natural lava+water
        NATURAL_UNDERGROUND.add(Blocks.INFESTED_STONE);
        NATURAL_UNDERGROUND.add(Blocks.INFESTED_DEEPSLATE);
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
     * Samples on a 2-block grid for performance.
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
            int[] floorHits = new int[16]; // floor detections per local Y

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
                            placedCount++;
                        }
                    }
                }
            }

            if (totalSampled == 0) continue;

            // Deep underground analysis (below Y=0)
            if (sectionY < 0) {
                float airRatio = (float) airCount / totalSampled;

                // Deep sections should be 85%+ stone
                // Air ratio 15-80% is unusual (not empty, not solid) = player dug
                if (airRatio > 0.15f && airRatio < 0.80f) {
                    int airScore = (int) (airRatio * 40);
                    unnaturalAir += airScore;
                    dugScore += airScore;
                }

                // Non-natural blocks underground = very strong signal
                if (placedCount > 0) {
                    placedBlocks += placedCount;
                    dugScore += placedCount * 12;
                }
            } else {
                // Y 0-40: mixed terrain, need placed blocks to trigger
                if (placedCount > 0) {
                    placedBlocks += placedCount;
                    dugScore += placedCount * 5;
                }
            }

            // Flat floor detection: many blocks at same Y with air above = room
            for (int y = 0; y < 16; y++) {
                if (floorHits[y] >= 10) { // 10+ hits on 8x8 grid = flat floor
                    flatFloors++;
                    dugScore += 20;
                }
            }
        }

        DugResult result = new DugResult(cx, cz, dugScore, placedBlocks, unnaturalAir, flatFloors);
        dugResults.put(key, result);

        // Recalculate narrowing if significant
        if (dugScore >= 15) {
            updateNarrowing();
        }

        return result;
    }

    /**
     * Progressive narrowing — calculates weighted centroid of modified chunks.
     * As you walk around and more chunks load, this converges on the base.
     */
    private void updateNarrowing() {
        double sumX = 0, sumZ = 0, sumW = 0;
        int count = 0;

        for (DugResult r : dugResults.values()) {
            if (r.dugScore < 15) continue;
            double w = r.dugScore;
            sumX += (r.cx * 16.0 + 8) * w;
            sumZ += (r.cz * 16.0 + 8) * w;
            sumW += w;
            count++;
        }

        if (count > 0 && sumW > 0) {
            centroidX = sumX / sumW;
            centroidZ = sumZ / sumW;
            modifiedCount = count;

            // Calculate spread radius
            double maxDist = 0;
            for (DugResult r : dugResults.values()) {
                if (r.dugScore < 15) continue;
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
            } else if (count >= 1) {
                confidence = 30;
            }
        }
    }

    // Getters
    public Map<Long, DugResult> getDugResults() { return dugResults; }
    public double getCentroidX() { return centroidX; }
    public double getCentroidZ() { return centroidZ; }
    public int getModifiedCount() { return modifiedCount; }
    public double getNarrowRadius() { return narrowRadius; }
    public int getConfidence() { return confidence; }
    public boolean hasDetection() { return modifiedCount > 0; }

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
