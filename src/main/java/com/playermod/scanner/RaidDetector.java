package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.core.BlockPos;

/**
 * RaidDetector v1.0 — Shared utility to detect raided/griefed bases
 *
 * Checks three indicators:
 *   1. BLOWN_UP — air ratio >50% in sections that have player blocks
 *   2. FLOODED — excessive water/lava (>25 blocks) near player blocks
 *   3. EXPOSED — 3+ columns with 15+ consecutive air from base to surface
 *
 * Used by all scanners to skip already-raided bases.
 */
public class RaidDetector {

    public enum RaidStatus {
        CLEAN,      // Not raided
        BLOWN_UP,   // TNT/mining damage
        FLOODED,    // Water/lava grief
        EXPOSED     // Dug down from surface
    }

    /**
     * Check if a chunk at given position shows signs of being raided.
     * Quick scan — checks sections below Y=50 for damage patterns.
     */
    public static RaidStatus check(int chunkX, int chunkZ) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return RaidStatus.CLEAN;

        LevelChunk chunk = mc.level.getChunk(chunkX, chunkZ);
        if (chunk == null) return RaidStatus.CLEAN;

        LevelChunkSection[] sections = chunk.getSections();
        if (sections == null) return RaidStatus.CLEAN;

        int airInBase = 0;
        int solidInBase = 0;
        int waterLavaCount = 0;
        boolean hasPlayerBlocks = false;

        // Scan sections below Y=50 (underground base area)
        for (int si = 0; si < sections.length; si++) {
            int sectionY = chunk.getMinY() + si * 16;
            if (sectionY >= 50) break; // only underground

            LevelChunkSection section = sections[si];
            if (section == null || section.hasOnlyAir()) continue;

            for (int x = 0; x < 16; x += 2) {    // sample every 2nd block for speed
                for (int y = 0; y < 16; y += 2) {
                    for (int z = 0; z < 16; z += 2) {
                        try {
                            var state = section.getBlockState(x, y, z);
                            if (state.isAir()) {
                                airInBase++;
                            } else {
                                solidInBase++;
                                String name = state.getBlock().builtInRegistryHolder().key().identifier().getPath();
                                // Check for player-placed blocks
                                if (name.contains("chest") || name.contains("furnace") ||
                                    name.contains("hopper") || name.contains("barrel") ||
                                    name.contains("shulker") || name.contains("beacon") ||
                                    name.contains("brewing") || name.contains("enchant") ||
                                    name.contains("anvil") || name.contains("smoker") ||
                                    name.contains("blast") || name.contains("loom") ||
                                    name.contains("grindstone") || name.contains("crafting")) {
                                    hasPlayerBlocks = true;
                                }
                                // Water/lava check
                                if (name.equals("water") || name.equals("lava")) {
                                    waterLavaCount++;
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                }
            }
        }

        // No player blocks = not a base at all, don't flag as raided
        if (!hasPlayerBlocks) return RaidStatus.CLEAN;

        int totalBlocks = airInBase + solidInBase;
        if (totalBlocks == 0) return RaidStatus.CLEAN;

        // Check 1: BLOWN_UP — excessive air in underground sections with player blocks
        double airRatio = (double) airInBase / totalBlocks;
        if (airRatio > 0.50) return RaidStatus.BLOWN_UP;

        // Check 2: FLOODED — water/lava grief
        if (waterLavaCount > 25) return RaidStatus.FLOODED;

        // Check 3: EXPOSED — vertical exposure from surface
        int exposedColumns = 0;
        int worldMinY = chunk.getMinY();
        for (int sx = 0; sx < 16; sx += 4) {    // sample every 4 blocks
            for (int sz = 0; sz < 16; sz += 4) {
                int consecutiveAir = 0;
                // Scan from Y=50 downward
                for (int y = 50; y > worldMinY; y--) {
                    try {
                        var state = chunk.getBlockState(new BlockPos(
                            chunkX * 16 + sx, y, chunkZ * 16 + sz));
                        if (state.isAir()) {
                            consecutiveAir++;
                        } else {
                            break;
                        }
                    } catch (Exception ignored) { break; }
                }
                if (consecutiveAir >= 15) {
                    exposedColumns++;
                }
            }
        }
        if (exposedColumns >= 3) return RaidStatus.EXPOSED;

        return RaidStatus.CLEAN;
    }

    /**
     * Quick check — returns true if the chunk appears to be raided.
     */
    public static boolean isRaided(int chunkX, int chunkZ) {
        return check(chunkX, chunkZ) != RaidStatus.CLEAN;
    }
}
