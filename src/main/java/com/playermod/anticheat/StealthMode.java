package com.playermod.anticheat;

import net.minecraft.world.level.ChunkPos;

/**
 * StealthMode — additional anti-detection measures for DonutSMP.
 *
 * 1. SpawnStash Filter: DonutSMP places fake chests underground near spawn
 *    to catch ESP/X-ray users. We filter these out.
 *
 * 2. Scan throttling: Don't scan too aggressively — anti-cheat might detect
 *    unusual client behavior patterns.
 *
 * 3. Block entity awareness: When Anti-ESP strips block entity data,
 *    don't treat empty chunks as "no base" — they might be hidden.
 */
public class StealthMode {

    // SpawnStash typically places fake chests within this radius of spawn
    private static final int SPAWN_STASH_RADIUS = 200;

    // Don't flag chunks within this radius of 0,0 as bases
    // DonutSpawnStash puts fake hidden chests here to catch ESP users
    private static final int SPAWN_FILTER_CHUNKS = SPAWN_STASH_RADIUS / 16;

    /**
     * Check if a chunk is near spawn (potential SpawnStash trap).
     * Storage hits in these chunks should be ignored.
     */
    public static boolean isNearSpawn(ChunkPos pos) {
        return Math.abs(pos.x()) < SPAWN_FILTER_CHUNKS
            && Math.abs(pos.z()) < SPAWN_FILTER_CHUNKS;
    }

    /**
     * Check if a chunk is near spawn using raw coordinates.
     */
    public static boolean isNearSpawn(int chunkX, int chunkZ) {
        return Math.abs(chunkX) < SPAWN_FILTER_CHUNKS
            && Math.abs(chunkZ) < SPAWN_FILTER_CHUNKS;
    }

    /**
     * Check if a block position is in the spawn stash zone.
     */
    public static boolean isNearSpawnBlock(int blockX, int blockZ) {
        return Math.abs(blockX) < SPAWN_STASH_RADIUS
            && Math.abs(blockZ) < SPAWN_STASH_RADIUS;
    }
}
