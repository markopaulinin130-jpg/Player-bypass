package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * TallGrassBypass v1.0 — Surface Vegetation Scanner
 *
 * When someone builds an underground base, they often:
 *   1. Break grass/tall grass on surface to dig down
 *   2. Place blocks that prevent grass regrowth
 *   3. Leave dirt patches where grass_block should be
 *
 * This scanner checks loaded chunks for:
 *   - Dirt blocks on surface where grass_block should be (trampled/dug)
 *   - Missing tall_grass/short_grass in grassy biomes
 *   - Coarse dirt or path blocks (player-placed)
 *   - Holes in terrain (1-2 block gaps going down)
 *   - Torch/light sources on surface
 *
 * CANNOT BE PATCHED — surface block state is real world data the client must receive.
 */
public class TallGrassBypass {

    private static final TallGrassBypass INSTANCE = new TallGrassBypass();
    public static TallGrassBypass getInstance() { return INSTANCE; }

    private final List<SurfaceAnomaly> anomalies = new CopyOnWriteArrayList<>();
    private final Set<Long> scannedChunks = new HashSet<>();
    private int totalChunksScanned = 0;
    private int suspiciousChunks = 0;
    private String statusText = "Idle";
    private boolean scanning = false;
    private SurfaceAnomaly bestAnomaly = null;

    // Scan settings
    private static final int SCAN_RADIUS = 8; // chunks around player

    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        scanning = true;
        anomalies.clear();
        scannedChunks.clear();
        totalChunksScanned = 0;
        suspiciousChunks = 0;
        bestAnomaly = null;

        int playerCX = mc.player.chunkPosition().x();
        int playerCZ = mc.player.chunkPosition().z();

        for (int cx = playerCX - SCAN_RADIUS; cx <= playerCX + SCAN_RADIUS; cx++) {
            for (int cz = playerCZ - SCAN_RADIUS; cz <= playerCZ + SCAN_RADIUS; cz++) {
                long key = chunkKey(cx, cz);
                if (scannedChunks.contains(key)) continue;

                LevelChunk chunk = mc.level.getChunk(cx, cz);
                if (chunk == null) continue;

                scannedChunks.add(key);
                totalChunksScanned++;

                SurfaceAnomaly anomaly = scanChunkSurface(chunk, cx, cz);
                if (anomaly != null && anomaly.score > 0) {
                    anomalies.add(anomaly);
                    suspiciousChunks++;
                }
            }
        }

        // Sort by score
        anomalies.sort((a, b) -> Integer.compare(b.score, a.score));
        if (!anomalies.isEmpty()) {
            bestAnomaly = anomalies.get(0);
        }

        scanning = false;
        updateStatus();
    }

    private SurfaceAnomaly scanChunkSurface(LevelChunk chunk, int cx, int cz) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;

        int startX = cx * 16;
        int startZ = cz * 16;

        int dirtCount = 0;         // dirt where grass_block expected
        int holeCount = 0;         // vertical holes in surface
        int torchCount = 0;        // torches/light on surface
        int pathCount = 0;         // dirt_path blocks
        int coarseDirtCount = 0;   // coarse_dirt (player-placed)
        int missingGrassCount = 0; // spots where vegetation should be but isn't
        int grassBlockCount = 0;   // normal grass blocks (for ratio)
        int surfaceBlockCount = 0; // total surface blocks checked
        int placedBlockCount = 0;  // obviously player-placed blocks on surface
        Set<String> susBlocks = new HashSet<>();

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(startX + x, 0, startZ + z);

                // Find surface: highest non-air block
                int surfaceY = -1;
                for (int y = mc.level.getMaxY(); y >= mc.level.getMinY(); y--) {
                    pos.setY(y);
                    Block block = chunk.getBlockState(pos).getBlock();
                    String name = getBlockName(block);

                    // Skip leaves, logs (trees)
                    if (name.contains("leaves") || name.contains("log") || name.contains("wood")) continue;
                    if (block == Blocks.AIR || name.equals("air") || name.contains("void")) continue;

                    surfaceY = y;
                    break;
                }

                if (surfaceY < 0) continue;

                pos.setY(surfaceY);
                Block surfaceBlock = chunk.getBlockState(pos).getBlock();
                String surfaceName = getBlockName(surfaceBlock);
                surfaceBlockCount++;

                // Check for exposed dirt (should be grass_block in grassy area)
                if (surfaceName.equals("dirt")) {
                    // Check if neighbors have grass_block
                    boolean hasGrassNeighbor = false;
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            if (dx == 0 && dz == 0) continue;
                            BlockPos neighbor = new BlockPos(startX + x + dx, surfaceY, startZ + z + dz);
                            try {
                                String nName = getBlockName(mc.level.getBlockState(neighbor).getBlock());
                                if (nName.equals("grass_block")) {
                                    hasGrassNeighbor = true;
                                    break;
                                }
                            } catch (Exception ignored) {}
                        }
                        if (hasGrassNeighbor) break;
                    }
                    if (hasGrassNeighbor) {
                        dirtCount++;
                        susBlocks.add("dirt_exposed");
                    }
                }

                if (surfaceName.equals("grass_block")) {
                    grassBlockCount++;

                    // Check above for missing tall grass
                    pos.setY(surfaceY + 1);
                    Block above = chunk.getBlockState(pos).getBlock();
                    String aboveName = getBlockName(above);
                    // In natural generation, many grass blocks have vegetation above
                    // Missing vegetation in a cluster = someone cleared it
                    if (aboveName.equals("air")) {
                        missingGrassCount++;
                    }
                }

                // Dirt path (player-created by right-clicking with shovel)
                if (surfaceName.equals("dirt_path")) {
                    pathCount++;
                    susBlocks.add("dirt_path");
                }

                // Coarse dirt (player-placed, doesn't grow grass)
                if (surfaceName.equals("coarse_dirt")) {
                    coarseDirtCount++;
                    susBlocks.add("coarse_dirt");
                }

                // Check for holes — air below surface going deep
                if (surfaceName.equals("air") || surfaceName.equals("cave_air")) {
                    int depth = 0;
                    for (int y = surfaceY; y >= surfaceY - 10; y--) {
                        pos.setY(y);
                        if (chunk.getBlockState(pos).getBlock() == Blocks.AIR) {
                            depth++;
                        } else break;
                    }
                    if (depth >= 3) {
                        holeCount++;
                        susBlocks.add("hole_" + depth + "deep");
                    }
                }

                // Surface torches/lights
                pos.setY(surfaceY);
                if (surfaceName.equals("torch") || surfaceName.equals("wall_torch")
                    || surfaceName.equals("lantern") || surfaceName.equals("soul_lantern")
                    || surfaceName.equals("soul_torch") || surfaceName.equals("campfire")
                    || surfaceName.equals("soul_campfire")) {
                    torchCount++;
                    susBlocks.add(surfaceName);
                }

                // Check block ABOVE surface for torches too
                pos.setY(surfaceY + 1);
                try {
                    String aboveSurface = getBlockName(chunk.getBlockState(pos).getBlock());
                    if (aboveSurface.equals("torch") || aboveSurface.equals("lantern")) {
                        torchCount++;
                        susBlocks.add(aboveSurface + "_above");
                    }
                } catch (Exception ignored) {}

                // Player-placed surface blocks
                if (surfaceName.equals("cobblestone") || surfaceName.equals("stone_bricks")
                    || surfaceName.equals("oak_planks") || surfaceName.contains("planks")
                    || surfaceName.contains("slab") || surfaceName.contains("stairs")
                    || surfaceName.contains("fence") || surfaceName.contains("wall")
                    || surfaceName.equals("chest") || surfaceName.equals("crafting_table")
                    || surfaceName.equals("furnace") || surfaceName.equals("barrel")
                    || surfaceName.contains("glass") || surfaceName.contains("concrete")
                    || surfaceName.contains("wool") || surfaceName.contains("terracotta")
                    || surfaceName.equals("obsidian") || surfaceName.equals("crying_obsidian")) {
                    placedBlockCount++;
                    susBlocks.add(surfaceName);
                }
            }
        }

        // Calculate score
        int score = 0;

        // Exposed dirt in grassy area = someone dug here
        if (dirtCount >= 2) score += dirtCount * 8;

        // Dirt paths = player activity
        score += pathCount * 15;

        // Coarse dirt = player-placed
        score += coarseDirtCount * 12;

        // Holes going deep = entrance
        score += holeCount * 20;

        // Torches on surface = player was here
        score += torchCount * 15;

        // Player-placed blocks
        score += placedBlockCount * 10;

        // Missing grass ratio — if most grass blocks have no vegetation,
        // it could be natural. Only suspicious if localized
        if (grassBlockCount > 50 && missingGrassCount > grassBlockCount * 0.8) {
            // Very high missing grass — might be a cleared area
            score += 5;
        }

        if (score <= 0) return null;

        SurfaceAnomaly anomaly = new SurfaceAnomaly();
        anomaly.chunkX = cx;
        anomaly.chunkZ = cz;
        anomaly.centerX = startX + 8;
        anomaly.centerZ = startZ + 8;
        anomaly.dirtCount = dirtCount;
        anomaly.holeCount = holeCount;
        anomaly.torchCount = torchCount;
        anomaly.pathCount = pathCount;
        anomaly.coarseDirtCount = coarseDirtCount;
        anomaly.placedBlockCount = placedBlockCount;
        anomaly.score = Math.min(99, score);
        anomaly.susBlocks = susBlocks;
        return anomaly;
    }

    private String getBlockName(Block block) {
        try {
            var key = BuiltInRegistries.BLOCK.getKey(block);
            return key != null ? key.getPath() : "unknown";
        } catch (Exception e) { return "unknown"; }
    }

    private void updateStatus() {
        statusText = String.format("Scanned %d chunks | %d suspicious | Best: %d%%",
            totalChunksScanned, suspiciousChunks,
            bestAnomaly != null ? bestAnomaly.score : 0);
    }

    public void resetAll() {
        anomalies.clear();
        scannedChunks.clear();
        totalChunksScanned = 0;
        suspiciousChunks = 0;
        bestAnomaly = null;
        statusText = "Idle";
        scanning = false;
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    // ======= GETTERS =======
    public List<SurfaceAnomaly> getAnomalies() { return anomalies; }
    public SurfaceAnomaly getBestAnomaly() { return bestAnomaly; }
    public int getTotalChunksScanned() { return totalChunksScanned; }
    public int getSuspiciousChunks() { return suspiciousChunks; }
    public String getStatusText() { return statusText; }
    public boolean isScanning() { return scanning; }

    // ======= DATA =======
    public static class SurfaceAnomaly {
        public int chunkX, chunkZ;
        public double centerX, centerZ;
        public int dirtCount;
        public int holeCount;
        public int torchCount;
        public int pathCount;
        public int coarseDirtCount;
        public int placedBlockCount;
        public int score;
        public Set<String> susBlocks = new HashSet<>();
    }
}
