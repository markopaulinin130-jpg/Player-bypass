package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * BlockESP v29.0 — Scans loaded chunks for valuable blocks (chests, spawners, shulkers)
 * and provides positions for ESP rendering + vertical beams.
 * 
 * Active when: freecam is active OR player is below y=50 (underground).
 * Scans 4-chunk radius around camera/player position.
 */
public class BlockESP {

    private static final BlockESP INSTANCE = new BlockESP();
    public static BlockESP getInstance() { return INSTANCE; }

    public enum BlockType {
        CHEST(0xFFFFAA00, "Chest", "\u2612"),
        SPAWNER(0xFFFF3333, "Spawner", "\u2620"),
        SHULKER(0xFFDD55FF, "Shulker", "\u2606"),
        ENDER_CHEST(0xFF8800CC, "EChest", "\u2726"),
        BARREL(0xFFCC8800, "Barrel", "\u25A3"),
        BEACON(0xFF00FFFF, "Beacon", "\u2600"),
        HOPPER(0xFF888888, "Hopper", "\u25BD");

        public final int color;
        public final String label;
        public final String icon;
        BlockType(int color, String label, String icon) {
            this.color = color;
            this.label = label;
            this.icon = icon;
        }
    }

    public static class FoundBlock {
        public final BlockPos pos;
        public final BlockType type;
        public FoundBlock(BlockPos pos, BlockType type) {
            this.pos = pos;
            this.type = type;
        }
    }

    /** Grouped cluster of nearby valuable blocks */
    public static class BlockCluster {
        public double centerX, centerY, centerZ;
        public final Map<BlockType, Integer> blockCounts = new LinkedHashMap<>();
        public int totalBlocks = 0;
        public BlockType primaryType; // most common type
        public int primaryColor;

        public void addBlock(FoundBlock b) {
            centerX = (centerX * totalBlocks + b.pos.getX()) / (totalBlocks + 1);
            centerY = (centerY * totalBlocks + b.pos.getY()) / (totalBlocks + 1);
            centerZ = (centerZ * totalBlocks + b.pos.getZ()) / (totalBlocks + 1);
            totalBlocks++;
            blockCounts.merge(b.type, 1, Integer::sum);
            // Update primary
            int max = 0;
            for (var entry : blockCounts.entrySet()) {
                if (entry.getValue() > max) {
                    max = entry.getValue();
                    primaryType = entry.getKey();
                    primaryColor = entry.getKey().color;
                }
            }
        }

        public String getLabel() {
            StringBuilder sb = new StringBuilder();
            for (var entry : blockCounts.entrySet()) {
                if (sb.length() > 0) sb.append(" ");
                sb.append(entry.getKey().icon).append(entry.getValue());
            }
            return sb.toString();
        }

        public double distanceTo(double x, double y, double z) {
            double dx = centerX - x, dy = centerY - y, dz = centerZ - z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
    }

    // Scan state
    private final List<FoundBlock> foundBlocks = new CopyOnWriteArrayList<>();
    private final List<BlockCluster> clusters = new CopyOnWriteArrayList<>();
    private final Set<Long> scannedChunks = ConcurrentHashMap.newKeySet();
    private int lastScanChunkX = Integer.MIN_VALUE;
    private int lastScanChunkZ = Integer.MIN_VALUE;
    private boolean active = false;
    private int tickCounter = 0;

    private static final int SCAN_RADIUS = 4; // chunks
    private static final int CLUSTER_RADIUS = 8; // blocks
    private static final int MAX_CLUSTERS = 50;

    private static final Set<String> VALUABLE_BLOCKS = Set.of(
        "chest", "trapped_chest", "spawner", "barrel", "ender_chest", "beacon",
        "shulker_box", "white_shulker_box", "orange_shulker_box", "magenta_shulker_box",
        "light_blue_shulker_box", "yellow_shulker_box", "lime_shulker_box", "pink_shulker_box",
        "gray_shulker_box", "light_gray_shulker_box", "cyan_shulker_box", "purple_shulker_box",
        "blue_shulker_box", "brown_shulker_box", "green_shulker_box", "red_shulker_box",
        "black_shulker_box"
    );

    public boolean isActive() { return active; }
    public List<BlockCluster> getClusters() { return clusters; }
    public int getTotalFound() { return foundBlocks.size(); }

    public void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) return;

        tickCounter++;

        // Auto-activate when freecam is active or player below y50
        boolean freecam = BaseFinder.getInstance().isFreecamActive();
        boolean underground = mc.player.getY() < 50;
        active = freecam || underground;

        if (!active) return;

        // Get scan center
        BlockPos scanPos = getScanPos(mc);
        int cx = scanPos.getX() >> 4;
        int cz = scanPos.getZ() >> 4;

        // Only rescan when camera moves to new chunk (or every 40 ticks for new chunks loading)
        boolean newChunk = (cx != lastScanChunkX || cz != lastScanChunkZ);
        boolean periodicRescan = (tickCounter % 40 == 0);

        if (!newChunk && !periodicRescan) return;

        lastScanChunkX = cx;
        lastScanChunkZ = cz;

        // Scan chunks around position
        boolean foundNew = false;
        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
            for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
                long key = chunkKey(cx + dx, cz + dz);
                if (scannedChunks.contains(key)) continue;
                scannedChunks.add(key);
                if (scanChunk(mc, cx + dx, cz + dz)) {
                    foundNew = true;
                }
            }
        }

        if (foundNew) {
            rebuildClusters();
        }

        // Remove clusters too far from scan position (> 256 blocks)
        clusters.removeIf(c -> {
            double dist = Math.sqrt(
                Math.pow(c.centerX - scanPos.getX(), 2) +
                Math.pow(c.centerZ - scanPos.getZ(), 2)
            );
            return dist > 256;
        });
    }

    private boolean scanChunk(Minecraft mc, int cx, int cz) {
        try {
            LevelChunk chunk = mc.level.getChunk(cx, cz);
            if (chunk == null) return false;

            boolean found = false;
            LevelChunkSection[] sections = chunk.getSections();
            for (int si = 0; si < sections.length; si++) {
                LevelChunkSection section = sections[si];
                if (section == null || section.hasOnlyAir()) continue;

                int baseY = (si - 4) * 16; // -4 for overworld
                for (int x = 0; x < 16; x++) {
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            BlockState state = section.getBlockState(x, y, z);
                            if (state.isAir()) continue;

                            String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                            BlockType type = classifyBlock(name);
                            if (type != null) {
                                BlockPos pos = new BlockPos(cx * 16 + x, baseY + y, cz * 16 + z);
                                foundBlocks.add(new FoundBlock(pos, type));
                                found = true;
                            }
                        }
                    }
                }
            }
            return found;
        } catch (Exception ignored) {
            return false;
        }
    }

    private BlockType classifyBlock(String name) {
        if (!VALUABLE_BLOCKS.contains(name)) return null;
        if (name.equals("spawner")) return BlockType.SPAWNER;
        if (name.equals("chest") || name.equals("trapped_chest")) return BlockType.CHEST;
        if (name.contains("shulker")) return BlockType.SHULKER;
        if (name.equals("ender_chest")) return BlockType.ENDER_CHEST;
        if (name.equals("barrel")) return BlockType.BARREL;
        if (name.equals("beacon")) return BlockType.BEACON;
        return null;
    }

    /** Group nearby blocks into clusters */
    private void rebuildClusters() {
        clusters.clear();

        // Filter out hoppers from clustering (too common in farms)
        List<FoundBlock> valuable = new ArrayList<>();
        for (FoundBlock b : foundBlocks) {
            if (b.type != BlockType.HOPPER) {
                valuable.add(b);
            }
        }

        boolean[] clustered = new boolean[valuable.size()];

        for (int i = 0; i < valuable.size(); i++) {
            if (clustered[i]) continue;

            BlockCluster cluster = new BlockCluster();
            cluster.addBlock(valuable.get(i));
            clustered[i] = true;

            // Find all blocks within CLUSTER_RADIUS
            for (int j = i + 1; j < valuable.size(); j++) {
                if (clustered[j]) continue;
                FoundBlock b = valuable.get(j);
                double dist = Math.sqrt(
                    Math.pow(b.pos.getX() - cluster.centerX, 2) +
                    Math.pow(b.pos.getY() - cluster.centerY, 2) +
                    Math.pow(b.pos.getZ() - cluster.centerZ, 2)
                );
                if (dist < CLUSTER_RADIUS) {
                    cluster.addBlock(b);
                    clustered[j] = true;
                }
            }

            clusters.add(cluster);
            if (clusters.size() >= MAX_CLUSTERS) break;
        }

        // Sort: most valuable first (shulkers > spawners > chests)
        clusters.sort((a, b) -> {
            int scoreA = getClusterScore(a);
            int scoreB = getClusterScore(b);
            return scoreB - scoreA;
        });
    }

    private int getClusterScore(BlockCluster c) {
        int score = 0;
        for (var entry : c.blockCounts.entrySet()) {
            switch (entry.getKey()) {
                case SHULKER: score += entry.getValue() * 100; break;
                case SPAWNER: score += entry.getValue() * 50; break;
                case ENDER_CHEST: score += entry.getValue() * 40; break;
                case CHEST: score += entry.getValue() * 10; break;
                case BARREL: score += entry.getValue() * 5; break;
                case BEACON: score += entry.getValue() * 200; break;
                default: break;
            }
        }
        return score;
    }

    public void clear() {
        foundBlocks.clear();
        clusters.clear();
        scannedChunks.clear();
        lastScanChunkX = Integer.MIN_VALUE;
        lastScanChunkZ = Integer.MIN_VALUE;
        active = false;
    }

    private BlockPos getScanPos(Minecraft mc) {
        try {
            var camera = mc.gameRenderer.mainCamera();
            if (camera != null) {
                var pos = camera.position();
                BlockPos camBlock = new BlockPos((int) pos.x, (int) pos.y, (int) pos.z);
                if (mc.player != null) {
                    double dist = Math.sqrt(mc.player.blockPosition().distSqr(camBlock));
                    if (dist > 16.0) return camBlock; // freecam position
                }
            }
        } catch (Exception ignored) {}
        return mc.player != null ? mc.player.blockPosition() : BlockPos.ZERO;
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
}
