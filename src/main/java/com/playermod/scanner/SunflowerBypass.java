package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * SunflowerBypass v1.0 — Detects player-placed sunflowers
 *
 * Logic:
 *   - Sunflowers ONLY naturally generate in Sunflower Plains biome
 *   - A sunflower found in ANY other biome = 100% player-placed
 *   - A sunflower underground (below Y=50) = 100% player-placed regardless of biome
 *   - Sunflowers always face east — this is a constant, not useful for detection
 *
 * Scoring:
 *   - Underground sunflower: 30 points each
 *   - Wrong biome sunflower: 20 points each
 *   - Multiple sunflowers in same chunk: bonus multiplier
 */
public class SunflowerBypass {

    private static final SunflowerBypass INSTANCE = new SunflowerBypass();
    public static SunflowerBypass getInstance() { return INSTANCE; }

    private final List<SunflowerDetection> detections = new CopyOnWriteArrayList<>();
    private int totalChunksScanned = 0;
    private int totalSunflowersFound = 0;

    // Sunflower block IDs (double plant - upper and lower)
    private static final String SUNFLOWER_ID = "sunflower";

    // Sunflower Plains biome identifier
    private static final String SUNFLOWER_PLAINS = "sunflower_plains";

    // Underground threshold
    private static final int UNDERGROUND_Y = 50;

    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        ClientLevel level = mc.level;
        int playerCX = mc.player.chunkPosition().x();
        int playerCZ = mc.player.chunkPosition().z();

        // Clear old detections for rescan
        detections.clear();
        totalChunksScanned = 0;
        totalSunflowersFound = 0;

        int scanRadius = 8; // 8 chunk radius

        // Map to group sunflowers by chunk
        Map<Long, List<SunflowerInfo>> chunkSunflowers = new HashMap<>();

        for (int cx = playerCX - scanRadius; cx <= playerCX + scanRadius; cx++) {
            for (int cz = playerCZ - scanRadius; cz <= playerCZ + scanRadius; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, false);
                if (chunk == null) continue;
                totalChunksScanned++;

                long chunkKey = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                int worldX = cx * 16;
                int worldZ = cz * 16;

                // Scan all Y levels for sunflowers
                int minY = level.getMinY();
                int maxY = level.getMaxY();

                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        for (int y = minY; y < maxY; y++) {
                            BlockPos pos = new BlockPos(worldX + x, y, worldZ + z);
                            BlockState state = chunk.getBlockState(pos);
                            String blockName = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();

                            if (blockName.equals(SUNFLOWER_ID)) {
                                // Check biome at this position
                                Holder<Biome> biomeHolder = level.getBiome(pos);
                                String biomeName = biomeHolder.unwrapKey()
                                    .map(key -> (String) key.identifier().getPath())
                                    .orElse("unknown");

                                boolean isWrongBiome = !biomeName.contains(SUNFLOWER_PLAINS);
                                boolean isUnderground = y < UNDERGROUND_Y;

                                if (isWrongBiome || isUnderground) {
                                    SunflowerInfo info = new SunflowerInfo();
                                    info.x = worldX + x;
                                    info.y = y;
                                    info.z = worldZ + z;
                                    info.biome = biomeName;
                                    info.isUnderground = isUnderground;
                                    info.isWrongBiome = isWrongBiome;

                                    chunkSunflowers.computeIfAbsent(chunkKey, k -> new ArrayList<>()).add(info);
                                    totalSunflowersFound++;
                                }
                            }
                        }
                    }
                }
            }
        }

        // Create detections from grouped sunflowers
        for (var entry : chunkSunflowers.entrySet()) {
            List<SunflowerInfo> flowers = entry.getValue();
            if (flowers.isEmpty()) continue;

            SunflowerDetection det = new SunflowerDetection();
            double sumX = 0, sumY = 0, sumZ = 0;
            int undergroundCount = 0;
            int wrongBiomeCount = 0;
            Set<String> biomes = new HashSet<>();

            for (SunflowerInfo f : flowers) {
                sumX += f.x;
                sumY += f.y;
                sumZ += f.z;
                if (f.isUnderground) undergroundCount++;
                if (f.isWrongBiome) wrongBiomeCount++;
                biomes.add(f.biome);
            }

            det.centerX = sumX / flowers.size();
            det.centerY = sumY / flowers.size();
            det.centerZ = sumZ / flowers.size();
            det.sunflowerCount = flowers.size();
            det.undergroundCount = undergroundCount;
            det.wrongBiomeCount = wrongBiomeCount;
            det.biomes = biomes;

            // Calculate score
            int score = 0;
            score += undergroundCount * 30; // Underground = very suspicious
            score += wrongBiomeCount * 20;  // Wrong biome = suspicious
            score += (flowers.size() - 1) * 10; // Multiple = bonus

            det.score = Math.min(score, 100);

            // Label
            if (undergroundCount > 0 && flowers.size() >= 3) {
                det.label = "SUNFLOWER BASE";
            } else if (undergroundCount > 0) {
                det.label = "UNDERGROUND SF";
            } else if (flowers.size() >= 3) {
                det.label = "SF CLUSTER";
            } else {
                det.label = "PLAYER SF";
            }

            detections.add(det);
        }

        // Sort by score descending
        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    public void resetAll() {
        detections.clear();
        totalChunksScanned = 0;
        totalSunflowersFound = 0;
    }

    // Getters
    public List<SunflowerDetection> getDetections() { return detections; }
    public SunflowerDetection getBestDetection() { return detections.isEmpty() ? null : detections.get(0); }
    public int getTotalChunksScanned() { return totalChunksScanned; }
    public int getTotalSunflowersFound() { return totalSunflowersFound; }
    public int getTotalDetections() { return detections.size(); }

    public double getDistanceTo(double px, double pz, SunflowerDetection det) {
        double dx = det.centerX - px;
        double dz = det.centerZ - pz;
        return Math.sqrt(dx * dx + dz * dz);
    }

    // Data classes
    private static class SunflowerInfo {
        int x, y, z;
        String biome;
        boolean isUnderground;
        boolean isWrongBiome;
    }

    public static class SunflowerDetection {
        public double centerX, centerY, centerZ;
        public int sunflowerCount;
        public int undergroundCount;
        public int wrongBiomeCount;
        public int score;
        public String label;
        public Set<String> biomes = new HashSet<>();
    }
}
