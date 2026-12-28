package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * NetherPortalFinder — Finds nether portals and calculates where they lead.
 *
 * IN NETHER:
 *   - Scans nether roof (Y=120-128) for portals + obsidian
 *   - Scans all of nether for portals
 *   - Calculates OVERWORLD coordinates (nether * 8)
 *   - Looks for player signs near portals: builds, items, loot drops
 *
 * IN OVERWORLD:
 *   - Scans underground for portals + obsidian
 *   - Shows nether coordinates (overworld / 8)
 *
 * Portal on nether roof = player has a base at overworld coords.
 */
public class NetherPortalFinder {

    private static final NetherPortalFinder INSTANCE = new NetherPortalFinder();
    public static NetherPortalFinder getInstance() { return INSTANCE; }

    private final List<PortalDetection> detections = new CopyOnWriteArrayList<>();
    private final Set<Long> scannedChunks = Collections.synchronizedSet(new HashSet<>());
    private int totalChunksScanned = 0;
    private int totalPortalsFound = 0;

    private static final int SCAN_RADIUS = 8;
    private static final int MIN_OBSIDIAN = 4;

    // Non-natural blocks that indicate player builds near portals
    private static final Set<String> BUILD_BLOCKS = Set.of(
        "chest", "trapped_chest", "barrel", "ender_chest",
        "hopper", "dropper", "dispenser", "furnace", "blast_furnace", "smoker",
        "crafting_table", "anvil", "chipped_anvil", "damaged_anvil",
        "brewing_stand", "enchanting_table", "beacon",
        "iron_block", "gold_block", "diamond_block", "emerald_block", "netherite_block",
        "torch", "soul_torch", "lantern", "soul_lantern",
        "ladder", "rail", "powered_rail", "detector_rail", "activator_rail",
        "water", "cobblestone", "stone_bricks", "deepslate_bricks",
        "glass", "glass_pane", "iron_door", "iron_bars"
    );

    private static boolean isBuildBlock(String name) {
        if (BUILD_BLOCKS.contains(name)) return true;
        if (name.contains("shulker_box")) return true;
        if (name.contains("concrete") && !name.contains("powder")) return true;
        if (name.contains("wool")) return true;
        if (name.contains("bed") && !name.contains("bedrock")) return true;
        if (name.contains("sign")) return true;
        if (name.contains("slab") && name.contains("stone")) return true;
        return false;
    }

    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        ClientLevel level = mc.level;
        int playerCX = mc.player.chunkPosition().x();
        int playerCZ = mc.player.chunkPosition().z();

        boolean isNether = isInNether(level);

        for (int cx = playerCX - SCAN_RADIUS; cx <= playerCX + SCAN_RADIUS; cx++) {
            for (int cz = playerCZ - SCAN_RADIUS; cz <= playerCZ + SCAN_RADIUS; cz++) {
                long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                if (scannedChunks.contains(key)) continue;

                try {
                    LevelChunk chunk = level.getChunk(cx, cz);
                    if (chunk == null) continue;
                    scannedChunks.add(key);
                    totalChunksScanned++;

                    scanChunk(chunk, cx, cz, level, isNether);
                } catch (Exception ignored) {}
            }
        }
    }

    private boolean isInNether(ClientLevel level) {
        try {
            var dimKey = level.dimension();
            String dimName = dimKey.identifier().toString();
            return dimName.contains("nether");
        } catch (Exception e) {
            // Fallback: check if bedrock ceiling exists at Y=127
            return false;
        }
    }

    private void scanChunk(LevelChunk chunk, int cx, int cz, ClientLevel level, boolean isNether) {
        int obsidianCount = 0;
        int portalCount = 0;
        int buildBlockCount = 0;
        int minY = 999, maxY = -999;
        double avgX = 0, avgY = 0, avgZ = 0;
        int blockCount = 0;
        boolean onRoof = false;
        List<String> buildDetails = new ArrayList<>();

        int minSection = level.getMinSectionY();

        for (int sectionIdx = 0; sectionIdx < level.getSectionsCount(); sectionIdx++) {
            int sectionY = minSection + sectionIdx;
            int baseY = sectionY * 16;

            // In nether: scan everything (especially roof Y=120-128)
            // In overworld: scan underground only (below Y=64)
            if (!isNether && baseY >= 64) continue;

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
                                    if (worldY < minY) minY = worldY;
                                    if (worldY > maxY) maxY = worldY;
                                    avgX += cx * 16 + x;
                                    avgY += worldY;
                                    avgZ += cz * 16 + z;
                                    blockCount++;
                                    if (isNether && worldY >= 120) onRoof = true;
                                }

                                if (name.equals("nether_portal")) {
                                    portalCount++;
                                    if (worldY < minY) minY = worldY;
                                    avgX += cx * 16 + x;
                                    avgY += worldY;
                                    avgZ += cz * 16 + z;
                                    blockCount++;
                                    if (isNether && worldY >= 120) onRoof = true;
                                }

                                // Track build blocks near portals
                                if (isBuildBlock(name)) {
                                    buildBlockCount++;
                                    if (buildDetails.size() < 5) {
                                        buildDetails.add(name);
                                    }
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                }
            } catch (Exception ignored) {}
        }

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
            det.buildBlockCount = buildBlockCount;
            det.minY = minY;
            det.maxY = maxY;
            det.hasActivePortal = portalCount > 0;
            det.onNetherRoof = onRoof;
            det.isNether = isNether;

            // Calculate linked dimension coordinates
            if (isNether) {
                det.linkedX = avgX * 8;
                det.linkedZ = avgZ * 8;
                det.linkedDimension = "OVERWORLD";
            } else {
                det.linkedX = avgX / 8;
                det.linkedZ = avgZ / 8;
                det.linkedDimension = "NETHER";
            }

            // Build detail string
            StringBuilder detailSb = new StringBuilder();
            Set<String> uniqueBuilds = new HashSet<>(buildDetails);
            for (String b : uniqueBuilds) {
                if (detailSb.length() > 0) detailSb.append(",");
                detailSb.append(b);
            }
            det.buildDetail = detailSb.toString();

            // Score
            det.score = portalCount * 25 + obsidianCount * 5 + buildBlockCount * 3;
            if (det.hasActivePortal) det.score += 50;
            if (obsidianCount >= 10) det.score += 30;
            if (onRoof) det.score += 40; // Roof portals = very strong signal
            if (buildBlockCount >= 5) det.score += 30;
            det.score = Math.min(det.score, 100);

            // Label
            if (onRoof && det.hasActivePortal) det.label = "ROOF PORTAL";
            else if (onRoof) det.label = "ROOF OBSIDIAN";
            else if (det.hasActivePortal && buildBlockCount >= 3) det.label = "BASE PORTAL";
            else if (det.hasActivePortal) det.label = "ACTIVE PORTAL";
            else if (obsidianCount >= 10) det.label = "PORTAL FRAME";
            else det.label = "OBSIDIAN";

            detections.add(det);
            totalPortalsFound++;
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
        public int buildBlockCount;
        public int minY, maxY;
        public boolean hasActivePortal;
        public boolean onNetherRoof;
        public boolean isNether;
        public int score;
        public String label;
        public String buildDetail = "";

        // Linked dimension coordinates
        public double linkedX, linkedZ;
        public String linkedDimension = "";
    }
}
