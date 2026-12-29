package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * EntityIdGapBypass v48 — PLAYER DETECTION via Entity ID Gaps
 *
 * THEORY: Entity IDs are globally sequential (Entity.CURRENT_ID).
 * Every entity spawned server-wide increments it. When you receive
 * entity IDs with GAPS (e.g., 1000, 1001, 1005, 1012), the missing
 * IDs (1002-1004, 1006-1011) are entities YOU CAN'T SEE — hidden
 * players, their items, projectiles, mobs in their loaded chunks.
 *
 * LARGE GAPS appearing while you're stationary = another player
 * is active nearby, spawning entities you can't see.
 *
 * UNPATCHABLE: Entity IDs are fundamental to the networking protocol.
 * Server CANNOT randomize them without breaking vanilla mechanics.
 *
 * Maps gap events to your position → triangulates where the hidden
 * entities are being spawned.
 */
public class EntityIdGapBypass {

    private static final EntityIdGapBypass INSTANCE = new EntityIdGapBypass();
    public static EntityIdGapBypass getInstance() { return INSTANCE; }

    // Track last N entity IDs to detect gaps
    private final List<IdEvent> recentIds = new ArrayList<>();
    private static final int MAX_EVENTS = 500;
    private int lastSeenId = -1;
    private long lastEventTime = 0;

    // Gap events grouped by region
    private final Map<Long, GapRegion> regions = new HashMap<>();
    private final List<GapDetection> detections = new CopyOnWriteArrayList<>();

    // Player position when gaps occur
    private double playerX, playerZ;

    // Settings
    private static final int MIN_GAP_SIZE = 3;      // Gaps smaller than this are normal
    private static final int LARGE_GAP = 15;         // Large gap = significant hidden activity
    private static final int HUGE_GAP = 50;          // Huge gap = definite player/farm
    private static final int REGION_SIZE = 64;       // Group by 64-block regions (4 chunks)
    private static final long WINDOW_MS = 30_000;    // 30-second analysis window
    private static final int MIN_GAPS_FOR_DETECT = 3; // Need 3+ gap events to detect

    public void onEntitySpawn(int entityId) {
        long now = System.currentTimeMillis();

        if (lastSeenId > 0 && entityId > lastSeenId) {
            int gap = entityId - lastSeenId - 1;
            if (gap >= MIN_GAP_SIZE) {
                // Significant gap detected!
                IdEvent event = new IdEvent();
                event.gapSize = gap;
                event.entityId = entityId;
                event.prevId = lastSeenId;
                event.timestamp = now;
                event.playerX = playerX;
                event.playerZ = playerZ;

                recentIds.add(event);
                if (recentIds.size() > MAX_EVENTS) {
                    recentIds.remove(0);
                }

                // Add to region
                long regionKey = getRegionKey(playerX, playerZ);
                regions.computeIfAbsent(regionKey, k -> new GapRegion()).addEvent(event);
            }
        }

        // Handle ID wrapping or server restart (IDs reset)
        if (entityId < lastSeenId - 1000) {
            // Likely server restart or ID wrap — reset tracking
            lastSeenId = entityId;
            return;
        }

        lastSeenId = Math.max(lastSeenId, entityId);
        lastEventTime = now;
    }

    public void updatePlayerPos(double x, double z) {
        this.playerX = x;
        this.playerZ = z;
    }

    private long getRegionKey(double x, double z) {
        int rx = (int) Math.floor(x) / REGION_SIZE;
        int rz = (int) Math.floor(z) / REGION_SIZE;
        return ((long) rx << 32) | (rz & 0xFFFFFFFFL);
    }

    public void scan() {
        detections.clear();
        long now = System.currentTimeMillis();

        for (var entry : regions.entrySet()) {
            GapRegion region = entry.getValue();
            region.pruneOld(now - WINDOW_MS);

            if (region.events.size() < MIN_GAPS_FOR_DETECT) continue;

            // Calculate gap statistics
            int totalGap = 0;
            int maxGap = 0;
            int gapCount = region.events.size();
            double sumX = 0, sumZ = 0;

            for (IdEvent e : region.events) {
                totalGap += e.gapSize;
                maxGap = Math.max(maxGap, e.gapSize);
                sumX += e.playerX;
                sumZ += e.playerZ;
            }

            double avgGap = (double) totalGap / gapCount;
            double centerX = sumX / gapCount;
            double centerZ = sumZ / gapCount;

            // Score based on gap patterns
            int score = 0;
            String label;
            boolean highConf = false;

            if (maxGap >= HUGE_GAP) {
                // Huge gap = definite large-scale hidden activity
                score = 60 + Math.min(40, maxGap / 2);
                label = "PLAYER NEARBY";
                highConf = true;
            } else if (maxGap >= LARGE_GAP) {
                // Large gaps = significant hidden entity spawning
                score = 30 + Math.min(30, totalGap / 5);
                label = "HIDDEN ENTITIES";
                highConf = avgGap > 20;
            } else if (gapCount >= 5 && avgGap >= 5) {
                // Many small gaps = consistent hidden activity
                score = 20 + gapCount * 2;
                label = "ENTITY GAPS";
                highConf = false;
            } else {
                // Marginal gaps
                score = 10 + totalGap / 10;
                label = "MINOR GAPS";
            }

            // Gap frequency bonus — many gaps in short time = active player
            long timeSpan = 0;
            if (region.events.size() >= 2) {
                timeSpan = region.events.get(region.events.size() - 1).timestamp
                         - region.events.get(0).timestamp;
            }
            if (timeSpan > 0 && timeSpan < 10_000 && gapCount >= 4) {
                score += 20; // Rapid gaps = very active player
                if (!highConf) {
                    label = "ACTIVE PLAYER";
                    highConf = true;
                }
            }

            GapDetection det = new GapDetection();
            det.chunkX = (int) Math.floor(centerX) >> 4;
            det.chunkZ = (int) Math.floor(centerZ) >> 4;
            det.centerX = centerX;
            det.centerY = 40; // underground estimate
            det.centerZ = centerZ;
            det.score = score;
            det.totalGap = totalGap;
            det.maxGap = maxGap;
            det.gapCount = gapCount;
            det.avgGap = avgGap;
            det.label = label;
            det.detail = gapCount + " gaps, max=" + maxGap + " avg=" + String.format("%.0f", avgGap);
            det.highConf = highConf;

            detections.add(det);
        }

        // Sort by score
        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    public void resetAll() {
        recentIds.clear();
        regions.clear();
        detections.clear();
        lastSeenId = -1;
    }

    public List<GapDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }
    public int getLastSeenId() { return lastSeenId; }
    public int getRecentGapCount() { return recentIds.size(); }

    // === Data classes ===

    static class IdEvent {
        int gapSize;
        int entityId, prevId;
        long timestamp;
        double playerX, playerZ;
    }

    static class GapRegion {
        List<IdEvent> events = new ArrayList<>();

        void addEvent(IdEvent e) {
            events.add(e);
            if (events.size() > 100) events.remove(0);
        }

        void pruneOld(long cutoff) {
            events.removeIf(e -> e.timestamp < cutoff);
        }
    }

    public static class GapDetection {
        public int chunkX, chunkZ;
        public double centerX, centerY, centerZ;
        public int score;
        public int totalGap, maxGap, gapCount;
        public double avgGap;
        public String label, detail;
        public boolean highConf;
    }
}
