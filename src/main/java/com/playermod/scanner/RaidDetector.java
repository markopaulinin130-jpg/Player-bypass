package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * RaidDetector v2.0 — Enhanced raid detection for DonutSMP
 *
 * Checks multiple indicators to determine if a base has been raided:
 *   1. BLOWN_UP — air ratio >45% in underground sections with player blocks
 *   2. FLOODED — excessive water/lava (>20 blocks) near player blocks
 *   3. EXPOSED — 2+ columns with 12+ consecutive air from surface down
 *   4. MINED_OUT — mining tunnels (1-2 wide air channels through stone/deepslate)
 *   5. SCATTERED — broken block patterns (debris, mixed block types around containers)
 *
 * Confidence: 0-100 how sure we are the base is raided.
 */
public class RaidDetector {

    public enum RaidStatus {
        CLEAN,       // Not raided — good target
        BLOWN_UP,    // TNT/mining damage — clearly raided
        FLOODED,     // Water/lava grief — clearly raided
        EXPOSED,     // Dug down from surface — likely raided
        MINED_OUT,   // Mining tunnels around containers — probably raided
        SCATTERED    // Debris patterns — possibly raided
    }

    public static class RaidResult {
        public final RaidStatus status;
        public final int confidence;  // 0-100
        public final String reason;

        public RaidResult(RaidStatus status, int confidence, String reason) {
            this.status = status;
            this.confidence = confidence;
            this.reason = reason;
        }

        public boolean isRaided() { return status != RaidStatus.CLEAN; }
    }

    /**
     * Full raid analysis of a chunk. Returns detailed result with confidence.
     * Runs on background thread — accesses chunk data read-only.
     */
    public static RaidResult analyze(int chunkX, int chunkZ) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return new RaidResult(RaidStatus.CLEAN, 0, "no level");

        LevelChunk chunk;
        try {
            chunk = mc.level.getChunk(chunkX, chunkZ);
        } catch (Exception e) {
            return new RaidResult(RaidStatus.CLEAN, 0, "chunk unavailable");
        }
        if (chunk == null) return new RaidResult(RaidStatus.CLEAN, 0, "null chunk");

        LevelChunkSection[] sections = chunk.getSections();
        if (sections == null) return new RaidResult(RaidStatus.CLEAN, 0, "no sections");

        // Counters
        int airInBase = 0;
        int solidInBase = 0;
        int waterLavaCount = 0;
        int playerBlockCount = 0;
        int obsidianCount = 0;
        int torchCount = 0;
        int irregularAirPockets = 0;  // small air pockets surrounded by stone
        int brokenContainerSigns = 0; // air blocks adjacent to containers

        // Block name helper
        // Scan sections below Y=50 (underground base area)
        for (int si = 0; si < sections.length; si++) {
            int sectionY = chunk.getMinY() + si * 16;
            if (sectionY >= 50) break;

            LevelChunkSection section = sections[si];
            if (section == null || section.hasOnlyAir()) continue;

            for (int x = 0; x < 16; x++) {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        try {
                            BlockState state = section.getBlockState(x, y, z);
                            if (state.isAir()) {
                                airInBase++;

                                // Check if this air is surrounded by stone/deepslate (mining tunnel sign)
                                int stoneNeighbors = 0;
                                for (int[] d : new int[][]{{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}}) {
                                    int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                                    if (nx >= 0 && nx < 16 && ny >= 0 && ny < 16 && nz >= 0 && nz < 16) {
                                        try {
                                            BlockState ns = section.getBlockState(nx, ny, nz);
                                            if (!ns.isAir()) {
                                                String nn = getBlockName(ns);
                                                if (nn.contains("stone") || nn.contains("deepslate") ||
                                                    nn.contains("dirt") || nn.contains("gravel")) {
                                                    stoneNeighbors++;
                                                }
                                            }
                                        } catch (Exception ignored) {}
                                    }
                                }
                                // Air pocket fully surrounded by natural blocks = mining
                                if (stoneNeighbors >= 4) {
                                    irregularAirPockets++;
                                }
                            } else {
                                solidInBase++;
                                String name = getBlockName(state);

                                if (isPlayerBlock(name)) {
                                    playerBlockCount++;

                                    // Check for air adjacent to containers (sign of broken blocks)
                                    if (isContainer(name)) {
                                        int adjacentAir = 0;
                                        for (int[] d : new int[][]{{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}}) {
                                            int nx = x + d[0], nz = z + d[2];
                                            if (nx >= 0 && nx < 16 && nz >= 0 && nz < 16) {
                                                try {
                                                    if (section.getBlockState(nx, y, nz).isAir()) {
                                                        adjacentAir++;
                                                    }
                                                } catch (Exception ignored) {}
                                            }
                                        }
                                        // Container with 3+ air sides = blocks were broken around it
                                        if (adjacentAir >= 3) {
                                            brokenContainerSigns++;
                                        }
                                    }
                                }

                                if (name.equals("water") || name.equals("lava")) waterLavaCount++;
                                if (name.equals("obsidian")) obsidianCount++;
                                if (name.contains("torch")) torchCount++;
                            }
                        } catch (Exception ignored) {}
                    }
                }
            }
        }

        // No player blocks = not a base, can't be "raided"
        if (playerBlockCount == 0) return new RaidResult(RaidStatus.CLEAN, 0, "no player blocks");

        int totalBlocks = airInBase + solidInBase;
        if (totalBlocks == 0) return new RaidResult(RaidStatus.CLEAN, 0, "empty");

        double airRatio = (double) airInBase / totalBlocks;

        // === CHECK 1: BLOWN_UP — massive air ratio ===
        if (airRatio > 0.55) {
            return new RaidResult(RaidStatus.BLOWN_UP, 95,
                "air " + (int)(airRatio*100) + "%");
        }
        if (airRatio > 0.45 && obsidianCount > 5) {
            // High air + obsidian remnants = TNT raid with obsidian protection
            return new RaidResult(RaidStatus.BLOWN_UP, 90,
                "air " + (int)(airRatio*100) + "% + obsidian");
        }

        // === CHECK 2: FLOODED ===
        if (waterLavaCount > 30) {
            return new RaidResult(RaidStatus.FLOODED, 90,
                waterLavaCount + " water/lava");
        }
        if (waterLavaCount > 20 && airRatio > 0.35) {
            return new RaidResult(RaidStatus.FLOODED, 75,
                waterLavaCount + " water/lava + air");
        }

        // === CHECK 3: EXPOSED — vertical shaft from surface ===
        int exposedColumns = 0;
        int worldMinY = chunk.getMinY();
        for (int sx = 0; sx < 16; sx += 3) {
            for (int sz = 0; sz < 16; sz += 3) {
                int consecutiveAir = 0;
                for (int cy = 50; cy > worldMinY; cy--) {
                    try {
                        var state = chunk.getBlockState(new BlockPos(
                            chunkX * 16 + sx, cy, chunkZ * 16 + sz));
                        if (state.isAir()) {
                            consecutiveAir++;
                        } else {
                            break;
                        }
                    } catch (Exception ignored) { break; }
                }
                if (consecutiveAir >= 12) exposedColumns++;
            }
        }
        if (exposedColumns >= 3) {
            return new RaidResult(RaidStatus.EXPOSED, 85,
                exposedColumns + " exposed columns");
        }
        if (exposedColumns >= 2 && airRatio > 0.35) {
            return new RaidResult(RaidStatus.EXPOSED, 70,
                exposedColumns + " columns + air");
        }

        // === CHECK 4: MINED_OUT — mining tunnels around base ===
        if (irregularAirPockets > 40 && playerBlockCount > 2) {
            return new RaidResult(RaidStatus.MINED_OUT, 75,
                irregularAirPockets + " tunnel blocks");
        }

        // === CHECK 5: SCATTERED — containers exposed from all sides ===
        if (brokenContainerSigns >= 3) {
            return new RaidResult(RaidStatus.SCATTERED, 65,
                brokenContainerSigns + " exposed containers");
        }
        if (brokenContainerSigns >= 2 && (exposedColumns >= 1 || irregularAirPockets > 20)) {
            return new RaidResult(RaidStatus.SCATTERED, 60,
                "exposed containers + tunnels");
        }

        return new RaidResult(RaidStatus.CLEAN, 0, "no raid signs");
    }

    /**
     * Quick check — returns true if raided with confidence >= 50%.
     */
    public static boolean isRaided(int chunkX, int chunkZ) {
        return analyze(chunkX, chunkZ).confidence >= 50;
    }

    private static String getBlockName(BlockState state) {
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

    private static boolean isPlayerBlock(String name) {
        return name.contains("chest") || name.contains("furnace") ||
            name.contains("hopper") || name.contains("barrel") ||
            name.contains("shulker") || name.contains("beacon") ||
            name.contains("brewing") || name.contains("enchant") ||
            name.contains("anvil") || name.contains("smoker") ||
            name.contains("blast") || name.contains("loom") ||
            name.contains("grindstone") || name.contains("crafting") ||
            name.contains("dropper") || name.contains("dispenser");
    }

    private static boolean isContainer(String name) {
        return name.contains("chest") || name.contains("barrel") ||
            name.contains("shulker") || name.contains("hopper") ||
            name.contains("dropper") || name.contains("dispenser");
    }
}
