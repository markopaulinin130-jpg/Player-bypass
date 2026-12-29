package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * StationaryChunkBypass v48 — PLAYER DETECTION via Stationary Chunk Loads
 *
 * THEORY: After you stop moving, NO NEW chunks should load for you —
 * your render distance is fully loaded. If the client receives NEW
 * chunk data while you are STATIONARY, it means:
 *   1. Another player moved nearby, causing chunk loads you overlap with
 *   2. A farm or redstone machine loaded new chunks
 *   3. Server pre-loading for some reason
 *
 * Case 1 is the gold mine — another player MOVING near you causes
 * the server to load chunks in THEIR render distance, and if those
 * overlap with YOUR render distance, you receive the chunk packets.
 *
 * UNPATCHABLE: The server MUST send chunk data to players. If it
 * withholds chunks that another player caused to load, it would
 * break terrain rendering.
 *
 * Also detects CHUNK UNLOAD then RELOAD patterns — when you receive
 * a chunk, then it unloads, then reloads. This means another player
 * moved away and came back, or is moving in circles.
 */
public class StationaryChunkBypass {

    private static final StationaryChunkBypass INSTANCE = new StationaryChunkBypass();
    public static StationaryChunkBypass getInstance() { return INSTANCE; }

    // Player movement tracking
    private double playerX, playerZ;
    private double lastMoveX, lastMoveZ;
    private long lastMoveTime = 0;
    private boolean isStationary = false;
    private static final double MOVE_THRESHOLD = 2.0; // blocks
    private static final long STATIONARY_TIME_MS = 5000; // 5 seconds still = stationary

    // Chunk tracking
    private final Set<Long> loadedChunks = new HashSet<>();        // Currently known chunks
    private final Set<Long> initialChunks = new HashSet<>();       // Chunks at time of becoming stationary
    private final Map<Long, ChunkEvent> stationaryLoads = new HashMap<>(); // Chunks loaded while stationary
    private final Map<Long, Integer> reloadCounts = new HashMap<>(); // Chunk reload tracking

    // Detection output
    private final List<ChunkDetection> detections = new CopyOnWriteArrayList<>();

    // Settings
    private static final int MIN_STATIONARY_LOADS = 2;  // Need 2+ unexpected chunk loads
    private static final long ANALYSIS_WINDOW_MS = 60_000; // 60-second window
    private static final int CLUSTER_DISTANCE = 48;      // Cluster nearby detections

    public void updatePlayerPos(double x, double z) {
        double dx = x - playerX;
        double dz = z - playerZ;
        double moved = Math.sqrt(dx * dx + dz * dz);

        if (moved > MOVE_THRESHOLD) {
            lastMoveTime = System.currentTimeMillis();
            lastMoveX = x;
            lastMoveZ = z;

            if (isStationary) {
                // Player started moving again — clear stationary data
                isStationary = false;
                stationaryLoads.clear();
            }
        } else if (!isStationary && System.currentTimeMillis() - lastMoveTime > STATIONARY_TIME_MS) {
            // Player has been still for 5+ seconds — mark stationary
            isStationary = true;
            initialChunks.clear();
            initialChunks.addAll(loadedChunks);
            stationaryLoads.clear();
        }

        playerX = x;
        playerZ = z;
    }

    public void onChunkLoad(int cx, int cz) {
        long key = chunkKey(cx, cz);
        boolean wasLoaded = loadedChunks.contains(key);
        loadedChunks.add(key);

        if (isStationary && !initialChunks.contains(key)) {
            // This chunk loaded while we're stationary and wasn't in our initial set!
            ChunkEvent event = new ChunkEvent();
            event.cx = cx;
            event.cz = cz;
            event.timestamp = System.currentTimeMillis();
            event.isReload = wasLoaded; // Was previously loaded = reload
            stationaryLoads.put(key, event);

            // Track reloads
            if (wasLoaded) {
                reloadCounts.merge(key, 1, Integer::sum);
            }
        }
    }

    public void onChunkUnload(int cx, int cz) {
        long key = chunkKey(cx, cz);
        // Don't remove from loadedChunks immediately — track for reload detection
        // The key stays so we can detect re-loads
    }

    private long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    public void scan() {
        detections.clear();
        long now = System.currentTimeMillis();

        if (!isStationary) return; // Only detect while stationary
        if (stationaryLoads.size() < MIN_STATIONARY_LOADS) return;

        // Prune old events
        stationaryLoads.entrySet().removeIf(e -> now - e.getValue().timestamp > ANALYSIS_WINDOW_MS);
        if (stationaryLoads.size() < MIN_STATIONARY_LOADS) return;

        // Cluster nearby chunk events
        List<ChunkEvent> events = new ArrayList<>(stationaryLoads.values());
        boolean[] clustered = new boolean[events.size()];

        for (int i = 0; i < events.size(); i++) {
            if (clustered[i]) continue;

            List<ChunkEvent> cluster = new ArrayList<>();
            cluster.add(events.get(i));
            clustered[i] = true;

            for (int j = i + 1; j < events.size(); j++) {
                if (clustered[j]) continue;
                ChunkEvent seed = events.get(i);
                ChunkEvent cand = events.get(j);
                double dist = Math.sqrt(
                    Math.pow((seed.cx - cand.cx) * 16.0, 2) +
                    Math.pow((seed.cz - cand.cz) * 16.0, 2)
                );
                if (dist <= CLUSTER_DISTANCE) {
                    cluster.add(cand);
                    clustered[j] = true;
                }
            }

            if (cluster.size() < MIN_STATIONARY_LOADS) continue;

            // Analyze cluster
            double sumX = 0, sumZ = 0;
            int reloads = 0;
            long firstTime = Long.MAX_VALUE, lastTime = 0;

            for (ChunkEvent e : cluster) {
                sumX += e.cx * 16.0 + 8;
                sumZ += e.cz * 16.0 + 8;
                if (e.isReload) reloads++;
                firstTime = Math.min(firstTime, e.timestamp);
                lastTime = Math.max(lastTime, e.timestamp);
            }

            double centerX = sumX / cluster.size();
            double centerZ = sumZ / cluster.size();
            long timeSpan = lastTime - firstTime;

            // Determine what's happening
            int score;
            String label;
            boolean highConf = false;

            if (reloads > 0 && cluster.size() >= 3) {
                // Chunks reloading = player moving back and forth!
                score = 70 + reloads * 10;
                label = "PLAYER MOVING";
                highConf = true;
            } else if (cluster.size() >= 5) {
                // Many chunks loading while stationary = player approaching
                score = 50 + cluster.size() * 5;
                label = "PLAYER APPROACHING";
                highConf = true;
            } else if (timeSpan > 0 && timeSpan < 5000 && cluster.size() >= 3) {
                // Rapid chunk loads in short time = fast player movement
                score = 60 + cluster.size() * 3;
                label = "FAST APPROACH";
                highConf = true;
            } else {
                // Some stationary chunk loads — could be player
                score = 20 + cluster.size() * 8;
                label = "CHUNK ANOMALY";
            }

            // Distance from player — closer = more relevant
            double distToPlayer = Math.sqrt(
                Math.pow(centerX - playerX, 2) + Math.pow(centerZ - playerZ, 2)
            );

            // Direction calculation
            double angle = Math.toDegrees(Math.atan2(centerX - playerX, -(centerZ - playerZ)));
            if (angle < 0) angle += 360;
            String direction = getCompass(angle);

            ChunkDetection det = new ChunkDetection();
            det.chunkX = (int) Math.floor(centerX) >> 4;
            det.chunkZ = (int) Math.floor(centerZ) >> 4;
            det.centerX = centerX;
            det.centerY = 64; // surface estimate — player likely above ground
            det.centerZ = centerZ;
            det.score = score;
            det.chunkCount = cluster.size();
            det.reloadCount = reloads;
            det.distance = distToPlayer;
            det.direction = direction;
            det.label = label;
            det.detail = cluster.size() + "ch " + direction + " " + (int) distToPlayer + "m"
                + (reloads > 0 ? " " + reloads + "reload" : "");
            det.highConf = highConf;

            detections.add(det);
        }

        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    private String getCompass(double angle) {
        if (angle < 22.5 || angle >= 337.5) return "N";
        if (angle < 67.5) return "NE";
        if (angle < 112.5) return "E";
        if (angle < 157.5) return "SE";
        if (angle < 202.5) return "S";
        if (angle < 247.5) return "SW";
        if (angle < 292.5) return "W";
        return "NW";
    }

    public void resetAll() {
        loadedChunks.clear();
        initialChunks.clear();
        stationaryLoads.clear();
        reloadCounts.clear();
        detections.clear();
        isStationary = false;
        lastMoveTime = 0;
    }

    public List<ChunkDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }
    public boolean isPlayerStationary() { return isStationary; }
    public int getStationaryLoadCount() { return stationaryLoads.size(); }

    // === Data classes ===

    static class ChunkEvent {
        int cx, cz;
        long timestamp;
        boolean isReload;
    }

    public static class ChunkDetection {
        public int chunkX, chunkZ;
        public double centerX, centerY, centerZ;
        public int score;
        public int chunkCount, reloadCount;
        public double distance;
        public String direction;
        public String label, detail;
        public boolean highConf;
    }
}
