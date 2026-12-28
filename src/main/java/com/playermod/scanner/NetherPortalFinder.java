package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * NetherPortalFinder — Scans loaded chunks for obsidian + nether_portal blocks underground.
 *
 * A nether portal frame uses 10-14 obsidian blocks.
 * Any obsidian below Y=0 on DonutSMP = player activity (no natural obsidian spawns there).
 * Nether portal blocks are even stronger evidence.
 *
 * Scan triggers after RTP when chunks are loaded.
 */
public class NetherPortalFinder {

    private static final NetherPortalFinder INSTANCE = new NetherPortalFinder();
    public static NetherPortalFinder getInstance() { return INSTANCE; }

    private final List<PortalDetection> detections = new CopyOnWriteArrayList<>();
    private final Set<Long> scannedChunks = Collections.synchronizedSet(new HashSet<>());
    private int totalChunksScanned = 0;
    private int totalPortalsFound = 0;

    // Scan radius in chunks around the player
    private static final int SCAN_RADIUS = 8;
    // Minimum obsidian count to flag (a portal frame = 10 obsidian min)
    private static final int MIN_OBSIDIAN = 4;

    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        ClientLevel level = mc.level;
        int playerCX = mc.player.chunkPosition().x();
        int playerCZ = mc.player.chunkPosition().z();

        for (int cx = playerCX - SCAN_RADIUS; cx <= playerCX + SCAN_RADIUS; cx++) {
            for (int cz = playerCZ - SCAN_RADIUS; cz <= playerCZ + SCAN_RADIUS; cz++) {
                long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                if (scannedChunks.contains(key)) continue;

                try {
                    LevelChunk chunk = level.getChunk(cx, cz);
                    if (chunk == null) continue;
                    scannedChunks.add(key);
                    totalChunksScanned++;

                    scanChunkForPortals(chunk, cx, cz, level);
                } catch (Exception ignored) {}
            }
        }
    }

    private void scanChunkForPortals(LevelChunk chunk, int cx, int cz, ClientLevel level) {
        int obsidianCount = 0;
        int portalCount = 0;
        int obsidianMinY = 999;
        int obsidianMaxY = -999;
        int portalMinY = 999;
        double avgX = 0, avgY = 0, avgZ = 0;
        int blockCount = 0;

        int minSection = level.getMinSectionY();
        int maxSection = minSection + level.getSectionsCount();

        // Only scan sections below Y=64 (underground)
        for (int sectionIdx = 0; sectionIdx < level.getSectionsCount(); sectionIdx++) {
            int sectionY = minSection + sectionIdx;
            int baseY = sectionY * 16;
            if (baseY >= 64) continue; // Skip surface sections

            try {
                LevelChunkSection section = chunk.getSection(sectionIdx);
                if (section == null || section.hasOnlyAir()) continue;

                for (int x = 0; x < 16; x++) {
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            try {
                                var state = section.getBlockState(x, y, z);
                                if (state == null || state.isAir()) continue;

                                var block = state.getBlock();
                                var regKey = BuiltInRegistries.BLOCK.getKey(block);
                                if (regKey == null) continue;
                                String name = regKey.getPath();

                                int worldY = baseY + y;

                                if (name.equals("obsidian") || name.equals("crying_obsidian")) {
                                    obsidianCount++;
                                    if (worldY < obsidianMinY) obsidianMinY = worldY;
                                    if (worldY > obsidianMaxY) obsidianMaxY = worldY;
                                    avgX += cx * 16 + x;
                                    avgY += worldY;
                                    avgZ += cz * 16 + z;
                                    blockCount++;
                                }

                                if (name.equals("nether_portal")) {
                                    portalCount++;
                                    if (worldY < portalMinY) portalMinY = worldY;
                                    avgX += cx * 16 + x;
                                    avgY += worldY;
                                    avgZ += cz * 16 + z;
                                    blockCount++;
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                }
            } catch (Exception ignored) {}
        }

        // Flag if we found enough obsidian or any portal blocks
        if (obsidianCount >= MIN_OBSIDIAN || portalCount > 0) {
            if (blockCount > 0) {
                avgX /= blockCount;
                avgY /= blockCount;
                avgZ /= blockCount;
            }

            PortalDetection det = new PortalDetection();
            det.chunkX = cx;
            det.chunkZ = cz;
            det.centerX = avgX;
            det.centerY = avgY;
            det.centerZ = avgZ;
            det.obsidianCount = obsidianCount;
            det.portalCount = portalCount;
            det.minY = Math.min(obsidianMinY, portalMinY);
            det.maxY = obsidianMaxY;
            det.hasActivePortal = portalCount > 0;

            // Score: portal blocks = huge, obsidian = medium
            det.score = portalCount * 25 + obsidianCount * 5;
            if (det.hasActivePortal) det.score += 50;
            if (obsidianCount >= 10) det.score += 30; // Full frame
            det.score = Math.min(det.score, 100);

            det.label = det.hasActivePortal ? "ACTIVE PORTAL" :
                obsidianCount >= 10 ? "PORTAL FRAME" :
                obsidianCount >= 6 ? "OBSIDIAN CLUSTER" : "OBSIDIAN";

            detections.add(det);
            totalPortalsFound++;

            // Sort by score descending
            detections.sort((a, b) -> Integer.compare(b.score, a.score));
        }
    }

    public void resetAll() {
        detections.clear();
        scannedChunks.clear();
        totalChunksScanned = 0;
        totalPortalsFound = 0;
    }

    public List<PortalDetection> getDetections() { return detections; }
    public int getTotalChunksScanned() { return totalChunksScanned; }
    public int getTotalPortalsFound() { return totalPortalsFound; }

    public PortalDetection getBestDetection() {
        return detections.isEmpty() ? null : detections.get(0);
    }

    public double getDistanceTo(double playerX, double playerZ, PortalDetection det) {
        double dx = det.centerX - playerX;
        double dz = det.centerZ - playerZ;
        return Math.sqrt(dx * dx + dz * dz);
    }

    public static class PortalDetection {
        public int chunkX, chunkZ;
        public double centerX, centerY, centerZ;
        public int obsidianCount;
        public int portalCount;
        public int minY, maxY;
        public boolean hasActivePortal;
        public int score;
        public String label;
    }
}
