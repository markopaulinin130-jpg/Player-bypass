package com.playermod.tracker;

import net.minecraft.world.level.ChunkPos;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * TargetManager — stores CONFIRMED targets as FIXED world coordinates.
 *
 * Problem before: suspicious chunks shift as you walk toward them,
 * so arrows keep pointing further away. This class LOCKS targets
 * in place once confirmed, so arrows guide you to a fixed spot.
 *
 * Triangulation: takes readings from multiple positions and
 * calculates where the detected player/base actually is.
 */
public class TargetManager {

    private static final TargetManager INSTANCE = new TargetManager();
    public static TargetManager getInstance() { return INSTANCE; }

    // LOCKED targets — fixed world coordinates that DON'T MOVE
    private final ConcurrentHashMap<Long, LockedTarget> targets = new ConcurrentHashMap<>();

    // Triangulation readings
    private final List<TriReading> readings = new ArrayList<>();
    private static final int MAX_READINGS = 20;
    private static final double MIN_READING_DIST = 32.0; // Min 2 chunks between readings
    private static final int TRIANGULATION_THRESHOLD = 3; // Need 3+ readings to triangulate

    // Voting grid for triangulation (each cell = 1 chunk)
    private final ConcurrentHashMap<Long, Integer> voteGrid = new ConcurrentHashMap<>();

    private long nextId = 1;

    /**
     * Lock a target from deep scan (non-natural blocks found underground).
     * These are PERMANENT — the blocks are there, the base is real.
     */
    public LockedTarget lockDeepTarget(ChunkPos cp, String categories, int blockCount, long tick) {
        long key = chunkKey(cp);
        LockedTarget existing = targets.get(key);
        if (existing != null) {
            // Update if more blocks found
            if (blockCount > existing.blockCount) {
                existing.blockCount = blockCount;
                existing.categories = categories;
            }
            existing.lastSeen = tick;
            return existing;
        }

        LockedTarget t = new LockedTarget();
        t.id = nextId++;
        t.worldX = cp.x() * 16 + 8;
        t.worldZ = cp.z() * 16 + 8;
        t.chunkX = cp.x();
        t.chunkZ = cp.z();
        t.type = TargetType.BASE;
        t.categories = categories;
        t.blockCount = blockCount;
        t.firstSeen = tick;
        t.lastSeen = tick;
        t.confidence = 100; // Deep scan = 100% confirmed
        targets.put(key, t);
        return t;
    }

    /**
     * Lock a target from tick detection (sheep/grass/crops).
     * These are HIGH confidence — game mechanics don't lie.
     */
    public LockedTarget lockTickTarget(ChunkPos cp, String evidence, long tick) {
        long key = chunkKey(cp);
        LockedTarget existing = targets.get(key);
        if (existing != null) {
            existing.lastSeen = tick;
            existing.confidence = Math.min(100, existing.confidence + 10);
            if (existing.type == TargetType.SUSPECT) {
                existing.type = TargetType.PLAYER;
            }
            return existing;
        }

        LockedTarget t = new LockedTarget();
        t.id = nextId++;
        t.worldX = cp.x() * 16 + 8;
        t.worldZ = cp.z() * 16 + 8;
        t.chunkX = cp.x();
        t.chunkZ = cp.z();
        t.type = TargetType.PLAYER;
        t.categories = evidence;
        t.firstSeen = tick;
        t.lastSeen = tick;
        t.confidence = 90;
        targets.put(key, t);
        return t;
    }

    /**
     * Add a triangulation reading — record your position + direction to cluster.
     * Call this periodically as the player moves around.
     */
    public void addReading(double playerX, double playerZ, Set<ChunkPos> susChunks, long tick) {
        if (susChunks.isEmpty()) return;

        // Calculate cluster center
        double cx = 0, cz = 0;
        for (ChunkPos cp : susChunks) {
            cx += cp.x() * 16 + 8;
            cz += cp.z() * 16 + 8;
        }
        cx /= susChunks.size();
        cz /= susChunks.size();

        // Don't add if too close to last reading
        if (!readings.isEmpty()) {
            TriReading last = readings.get(readings.size() - 1);
            double dist = Math.sqrt((playerX - last.playerX) * (playerX - last.playerX) +
                                     (playerZ - last.playerZ) * (playerZ - last.playerZ));
            if (dist < MIN_READING_DIST) return;
        }

        TriReading r = new TriReading();
        r.playerX = playerX;
        r.playerZ = playerZ;
        r.clusterX = cx;
        r.clusterZ = cz;
        r.tick = tick;
        r.chunkCount = susChunks.size();
        readings.add(r);

        if (readings.size() > MAX_READINGS) {
            readings.remove(0);
        }

        // Vote on the grid — each reading votes for chunks along its direction
        voteOnGrid(r);

        // Try triangulation if enough readings
        if (readings.size() >= TRIANGULATION_THRESHOLD) {
            tryTriangulate(tick);
        }
    }

    /**
     * Each reading votes: the suspicious chunks are NEAR another player,
     * so the direction from player → cluster center points toward them.
     * Vote for all chunks along that ray.
     */
    private void voteOnGrid(TriReading r) {
        double dx = r.clusterX - r.playerX;
        double dz = r.clusterZ - r.playerZ;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 16) return;

        // The target is roughly at or near the cluster center
        // Vote for the cluster center area (±2 chunks)
        int centerCX = (int) Math.floor(r.clusterX / 16);
        int centerCZ = (int) Math.floor(r.clusterZ / 16);

        for (int ox = -2; ox <= 2; ox++) {
            for (int oz = -2; oz <= 2; oz++) {
                int weight = 3 - Math.max(Math.abs(ox), Math.abs(oz)); // Center gets more votes
                if (weight > 0) {
                    long key = chunkKey(centerCX + ox, centerCZ + oz);
                    voteGrid.merge(key, weight, Integer::sum);
                }
            }
        }
    }

    /**
     * Find the chunk with the most votes = most likely player location.
     */
    private void tryTriangulate(long tick) {
        if (voteGrid.isEmpty()) return;

        long bestKey = 0;
        int bestVotes = 0;
        for (Map.Entry<Long, Integer> e : voteGrid.entrySet()) {
            if (e.getValue() > bestVotes) {
                bestVotes = e.getValue();
                bestKey = e.getKey();
            }
        }

        if (bestVotes >= TRIANGULATION_THRESHOLD * 2) {
            int cx = (int)(bestKey >> 32);
            int cz = (int)(long) bestKey;

            // Lock as triangulated target
            long tKey = chunkKey(cx, cz);
            LockedTarget existing = targets.get(tKey);
            if (existing == null) {
                LockedTarget t = new LockedTarget();
                t.id = nextId++;
                t.worldX = cx * 16 + 8;
                t.worldZ = cz * 16 + 8;
                t.chunkX = cx;
                t.chunkZ = cz;
                t.type = TargetType.TRIANGULATED;
                t.categories = "TRI×" + bestVotes;
                t.firstSeen = tick;
                t.lastSeen = tick;
                t.confidence = Math.min(95, 50 + bestVotes * 5);
                targets.put(tKey, t);
            } else {
                existing.lastSeen = tick;
                existing.confidence = Math.min(100, existing.confidence + 5);
            }
        }
    }

    /**
     * Lock a suspicious chunk that persisted long enough.
     */
    public LockedTarget lockSuspect(ChunkPos cp, long tick, int confidence) {
        long key = chunkKey(cp);
        LockedTarget existing = targets.get(key);
        if (existing != null) {
            existing.lastSeen = tick;
            return existing;
        }

        LockedTarget t = new LockedTarget();
        t.id = nextId++;
        t.worldX = cp.x() * 16 + 8;
        t.worldZ = cp.z() * 16 + 8;
        t.chunkX = cp.x();
        t.chunkZ = cp.z();
        t.type = TargetType.SUSPECT;
        t.firstSeen = tick;
        t.lastSeen = tick;
        t.confidence = confidence;
        targets.put(key, t);
        return t;
    }

    /**
     * Get ALL locked targets, sorted by priority (closest confirmed first).
     */
    public List<LockedTarget> getTargets(double playerX, double playerZ, long currentTick) {
        List<LockedTarget> result = new ArrayList<>();
        for (LockedTarget t : targets.values()) {
            // Don't expire deep scan results (bases stay)
            if (t.type != TargetType.BASE && currentTick - t.lastSeen > 12000) continue;
            double dx = t.worldX - playerX;
            double dz = t.worldZ - playerZ;
            t.distBlocks = Math.sqrt(dx * dx + dz * dz);
            t.distChunks = (int) Math.ceil(t.distBlocks / 16.0);
            result.add(t);
        }

        // Sort: PLAYER > BASE > TRIANGULATED > SUSPECT, then by distance
        result.sort((a, b) -> {
            int typeCmp = a.type.priority - b.type.priority;
            if (typeCmp != 0) return typeCmp;
            return Double.compare(a.distBlocks, b.distBlocks);
        });

        return result;
    }

    /**
     * Get targets within render range for arrows.
     */
    public List<LockedTarget> getArrowTargets(double playerX, double playerZ, long currentTick) {
        List<LockedTarget> all = getTargets(playerX, playerZ, currentTick);
        List<LockedTarget> arrows = new ArrayList<>();
        for (LockedTarget t : all) {
            if (t.distBlocks < 8) continue; // Too close, you're on top of it
            if (arrows.size() >= 5) break; // Max 5 arrows
            arrows.add(t);
        }
        return arrows;
    }

    public int getTargetCount() { return targets.size(); }
    public int getReadingCount() { return readings.size(); }

    public void reset() {
        targets.clear();
        readings.clear();
        voteGrid.clear();
        nextId = 1;
    }

    /**
     * Clear only non-base targets (keep discovered bases).
     */
    public void clearPlayers() {
        targets.entrySet().removeIf(e -> e.getValue().type != TargetType.BASE);
        readings.clear();
        voteGrid.clear();
    }

    private static long chunkKey(ChunkPos cp) {
        return chunkKey(cp.x(), cp.z());
    }
    private static long chunkKey(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    // === Types ===

    public enum TargetType {
        PLAYER(1, "PLAYER", 0xFF00FFFF),       // Cyan — confirmed via tick detection
        BASE(2, "BASE", 0xFFFF55FF),            // Magenta — underground blocks found
        TRIANGULATED(3, "TRI", 0xFF00FF88),     // Green — triangulated position
        SUSPECT(4, "SUS", 0xFFAAAAFF);          // Light blue — chunk loading pattern

        public final int priority;
        public final String label;
        public final int color;

        TargetType(int priority, String label, int color) {
            this.priority = priority;
            this.label = label;
            this.color = color;
        }
    }

    public static class LockedTarget {
        public long id;
        public double worldX, worldZ;
        public int chunkX, chunkZ;
        public TargetType type;
        public String categories = "";
        public int blockCount;
        public long firstSeen, lastSeen;
        public int confidence;
        // Computed each frame
        public double distBlocks;
        public int distChunks;
    }

    private static class TriReading {
        double playerX, playerZ;
        double clusterX, clusterZ;
        long tick;
        int chunkCount;
    }
}
