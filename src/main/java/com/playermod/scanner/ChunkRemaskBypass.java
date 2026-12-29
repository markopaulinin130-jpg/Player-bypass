package com.playermod.scanner;

import java.util.*;

/**
 * v49 — ChunkRemaskBypass
 *
 * DonutSMP re-masks chunks when player moves away from revealed area.
 * When a chunk you already received gets RE-SENT with different (masked) data,
 * it means the server's reveal zone moved — because ANOTHER player was responsible
 * for that chunk being revealed, and they moved away.
 *
 * UNPATCHABLE: Server MUST re-mask chunks to maintain anti-ESP protection.
 * The re-masking event itself reveals that another player's reveal zone was there.
 */
public class ChunkRemaskBypass {
    private static final ChunkRemaskBypass INSTANCE = new ChunkRemaskBypass();
    public static ChunkRemaskBypass getInstance() { return INSTANCE; }

    // Track chunk data hashes to detect re-sends with different content
    private final Map<Long, ChunkRecord> chunkRecords = new HashMap<>();
    private static final long RECORD_EXPIRY_MS = 120_000; // 2 minutes
    private static final int MAX_RECORDS = 2000;

    // Remask events
    private final List<RemaskEvent> remaskEvents = new ArrayList<>();
    private static final long EVENT_WINDOW_MS = 60_000; // 1 minute analysis window

    // Position
    private double playerX, playerZ;

    // Detections
    private final List<RemaskDetection> detections = new ArrayList<>();

    public void onChunkData(int cx, int cz, int dataHash, int sectionCount, boolean hasEntities) {
        long now = System.currentTimeMillis();
        long key = packKey(cx, cz);

        ChunkRecord prev = chunkRecords.get(key);
        if (prev != null && prev.dataHash != dataHash) {
            // Chunk was re-sent with DIFFERENT data!
            boolean wasRemasked = !hasEntities && sectionCount <= prev.sectionCount;

            if (wasRemasked) {
                remaskEvents.add(new RemaskEvent(now, cx, cz, prev.dataHash, dataHash));
            }
        }

        chunkRecords.put(key, new ChunkRecord(now, dataHash, sectionCount, hasEntities));

        // Cleanup old records
        if (chunkRecords.size() > MAX_RECORDS) {
            chunkRecords.entrySet().removeIf(e -> e.getValue().time < now - RECORD_EXPIRY_MS);
        }

        // Cleanup old events
        remaskEvents.removeIf(e -> e.time < now - EVENT_WINDOW_MS);
    }

    public void updatePlayerPos(double x, double z) {
        this.playerX = x;
        this.playerZ = z;
    }

    public void scan() {
        detections.clear();
        long now = System.currentTimeMillis();

        // Clean old events
        remaskEvents.removeIf(e -> e.time < now - EVENT_WINDOW_MS);

        if (remaskEvents.isEmpty()) return;

        // Group remask events by 4x4 chunk region
        Map<Long, List<RemaskEvent>> regions = new HashMap<>();
        for (RemaskEvent event : remaskEvents) {
            int rx = event.cx >> 2;
            int rz = event.cz >> 2;
            long rKey = packKey(rx, rz);
            regions.computeIfAbsent(rKey, k -> new ArrayList<>()).add(event);
        }

        int playerCX = (int) playerX >> 4;
        int playerCZ = (int) playerZ >> 4;

        for (var entry : regions.entrySet()) {
            List<RemaskEvent> events = entry.getValue();
            if (events.size() < 2) continue; // Need at least 2 remask events

            // Calculate center and stats
            double avgX = 0, avgZ = 0;
            long latestTime = 0;
            for (RemaskEvent e : events) {
                avgX += e.cx * 16 + 8;
                avgZ += e.cz * 16 + 8;
                if (e.time > latestTime) latestTime = e.time;
            }
            avgX /= events.size();
            avgZ /= events.size();

            // Check if events are recent
            long age = now - latestTime;
            if (age > 30_000) continue; // Skip if older than 30 seconds

            // Calculate distance from player
            double dx = avgX - playerX;
            double dz = avgZ - playerZ;
            double dist = Math.sqrt(dx * dx + dz * dz);

            // Direction
            double angle = Math.toDegrees(Math.atan2(-dx, dz));
            if (angle < 0) angle += 360;
            String direction = getCompassDirection(angle);

            // Score based on event count, recency, and pattern
            double score = Math.min(100, events.size() * 15 + (age < 10_000 ? 20 : 0));
            boolean highConf = events.size() >= 4 && age < 15_000;

            // Determine movement pattern
            String label;
            if (events.size() >= 6) {
                label = "PLAYER MOVING";
            } else if (events.size() >= 4) {
                label = "PLAYER LEFT AREA";
            } else {
                label = "REMASK DETECTED";
            }

            // Check for directional pattern (reveals movement direction)
            boolean hasDirection = checkDirectionalPattern(events);
            if (hasDirection && events.size() >= 3) {
                label = "PLAYER MOVING " + direction;
                highConf = true;
            }

            String detail = String.format("%d remasks %s %.0fm %ds ago",
                events.size(), direction, dist, age / 1000);

            detections.add(new RemaskDetection(
                (int)(avgX / 16), (int)(avgZ / 16),
                avgX, 64, avgZ,
                score, events.size(), dist, direction,
                label, detail, highConf
            ));
        }

        // Sort by score
        detections.sort((a, b) -> Double.compare(b.score, a.score));
    }

    private boolean checkDirectionalPattern(List<RemaskEvent> events) {
        if (events.size() < 3) return false;

        // Sort by time
        events.sort((a, b) -> Long.compare(a.time, b.time));

        // Check if chunk positions move in a consistent direction
        double totalDx = 0, totalDz = 0;
        for (int i = 1; i < events.size(); i++) {
            totalDx += events.get(i).cx - events.get(i - 1).cx;
            totalDz += events.get(i).cz - events.get(i - 1).cz;
        }
        double mag = Math.sqrt(totalDx * totalDx + totalDz * totalDz);
        return mag > events.size() * 0.3; // Consistent direction threshold
    }

    private String getCompassDirection(double angle) {
        if (angle >= 337.5 || angle < 22.5) return "N";
        if (angle < 67.5) return "NE";
        if (angle < 112.5) return "E";
        if (angle < 157.5) return "SE";
        if (angle < 202.5) return "S";
        if (angle < 247.5) return "SW";
        if (angle < 292.5) return "W";
        return "NW";
    }

    public void resetAll() {
        chunkRecords.clear();
        remaskEvents.clear();
        detections.clear();
    }

    public List<RemaskDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }
    public int getTrackedChunks() { return chunkRecords.size(); }
    public int getRemaskCount() { return remaskEvents.size(); }

    private static long packKey(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private static class ChunkRecord {
        final long time;
        final int dataHash;
        final int sectionCount;
        final boolean hasEntities;
        ChunkRecord(long time, int dataHash, int sectionCount, boolean hasEntities) {
            this.time = time; this.dataHash = dataHash;
            this.sectionCount = sectionCount; this.hasEntities = hasEntities;
        }
    }

    private static class RemaskEvent {
        final long time;
        final int cx, cz;
        final int oldHash, newHash;
        RemaskEvent(long time, int cx, int cz, int oldHash, int newHash) {
            this.time = time; this.cx = cx; this.cz = cz;
            this.oldHash = oldHash; this.newHash = newHash;
        }
    }

    public static class RemaskDetection {
        public final int chunkX, chunkZ;
        public final double centerX, centerY, centerZ;
        public final double score;
        public final int remaskCount;
        public final double distance;
        public final String direction;
        public final String label, detail;
        public final boolean highConf;

        public RemaskDetection(int cx, int cz, double x, double y, double z,
                               double score, int remaskCount, double distance,
                               String direction, String label, String detail,
                               boolean highConf) {
            this.chunkX = cx; this.chunkZ = cz;
            this.centerX = x; this.centerY = y; this.centerZ = z;
            this.score = score; this.remaskCount = remaskCount;
            this.distance = distance; this.direction = direction;
            this.label = label; this.detail = detail; this.highConf = highConf;
        }
    }
}
