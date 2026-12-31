package com.playermod.scanner;

import net.minecraft.client.Minecraft;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MobTracker v55.0 — Specter-style PER-MOB TRACKING
 *
 * Tracks each entity individually:
 *   - Position + movement history
 *   - Head rotation (yaw changes)
 *   - Sleep/awake cycles (AI behavior)
 *   - Nanosecond-precision timestamps
 *
 * Mobs near hidden players behave differently:
 *   1. HEAD ROTATION — zombies/skeletons look TOWARD hidden player
 *   2. AWAKE STATE — hostile mobs stay "active" near players (they don't go idle)
 *   3. MOVEMENT PATTERNS — mobs pathfind toward hidden player
 *
 * This is based on decompiled analysis of Specter V3's HeadWatch, SleepWatch,
 * AwakeWatch, BeatWatch, and WholeArea classes.
 */
public class MobTracker {

    private static final MobTracker INSTANCE = new MobTracker();
    public static MobTracker getInstance() { return INSTANCE; }

    // === ALL TRACKED MOBS ===
    private final ConcurrentHashMap<Integer, TrackedMob> mobs = new ConcurrentHashMap<>();

    // Mob types that have player-detection AI (zombies track players)
    private static final Set<String> HOSTILE_TYPES = Set.of(
        "zombie", "skeleton", "drowned", "husk", "stray",
        "wither_skeleton", "zombified_piglin", "piglin",
        "spider", "cave_spider", "enderman", "creeper",
        "vindicator", "pillager", "witch", "evoker",
        "phantom", "blaze", "ghast", "warden"
    );

    // Mobs that are calm/passive — not useful for detection
    private static final Set<String> CALM_TYPES = Set.of(
        "cow", "pig", "chicken", "sheep", "horse",
        "donkey", "mule", "rabbit", "cat", "wolf",
        "fox", "parrot", "bat", "squid", "glow_squid",
        "cod", "salmon", "tropical_fish", "pufferfish",
        "turtle", "frog", "tadpole", "allay",
        "axolotl", "sniffer", "armadillo", "camel"
    );

    // === HEAD ROTATION TRACKING ===
    // If a mob's head consistently points toward a spot = player there
    private static final double HEAD_TRACK_ANGLE_THRESHOLD = 30.0; // degrees
    private static final int HEAD_TRACK_MIN_SAMPLES = 3;
    private static final long HEAD_TRACK_WINDOW_MS = 10_000; // 10 seconds

    // === SLEEP/AWAKE TRACKING ===
    // Mobs "sleep" (stop moving/rotating) when no player nearby
    // If a mob stays awake in a chunk with no visible players = hidden player
    private static final long AWAKE_THRESHOLD_MS = 5_000; // 5s without movement = sleeping
    private static final int AWAKE_MIN_MOVES = 3; // minimum moves in window to be "awake"
    private static final long AWAKE_WINDOW_MS = 15_000; // 15 second window

    // === MOB EXPIRY ===
    private static final long MOB_EXPIRE_MS = 120_000; // 2 minutes no updates = remove

    // ========================================
    // ENTITY LIFECYCLE
    // ========================================

    public void onEntityAdd(int entityId, String type, double x, double y, double z) {
        TrackedMob mob = new TrackedMob(entityId, type, x, y, z);
        mobs.put(entityId, mob);
    }

    public void onEntityRemove(int entityId) {
        mobs.remove(entityId);
    }

    public void onEntityRemoveBatch(int[] entityIds) {
        for (int id : entityIds) {
            mobs.remove(id);
        }
    }

    // ========================================
    // POSITION UPDATES
    // ========================================

    public void onEntityMove(int entityId, double dx, double dy, double dz, boolean hasPos, boolean hasRot) {
        TrackedMob mob = mobs.get(entityId);
        if (mob == null) return;

        long nowMs = System.currentTimeMillis();
        long nowNs = System.nanoTime();

        if (hasPos) {
            mob.x += dx;
            mob.y += dy;
            mob.z += dz;
            mob.lastMoveMs = nowMs;
            mob.lastMoveNs = nowNs;
            mob.moveCount++;

            // Record movement for sleep analysis
            mob.recentMoves.add(new MoveEvent(nowMs, nowNs, dx, dy, dz));
            // Keep last 60 seconds of moves
            mob.recentMoves.removeIf(m -> nowMs - m.ms > 60_000);
        }

        mob.lastUpdateMs = nowMs;
        mob.lastUpdateNs = nowNs;
    }

    public void onEntityTeleport(int entityId, double x, double y, double z) {
        TrackedMob mob = mobs.get(entityId);
        if (mob == null) return;

        mob.x = x;
        mob.y = y;
        mob.z = z;
        mob.lastMoveMs = System.currentTimeMillis();
        mob.lastMoveNs = System.nanoTime();
        mob.lastUpdateMs = mob.lastMoveMs;
        mob.lastUpdateNs = mob.lastMoveNs;
        mob.moveCount++;
    }

    // ========================================
    // HEAD ROTATION — KEY SPECTER TECHNIQUE
    // ========================================

    /**
     * When server sends head rotation for a mob, it means the mob's AI
     * is tracking something. If multiple mobs look toward the same point,
     * there's a hidden player there.
     */
    public void onEntityHeadRotation(int entityId, float headYaw) {
        TrackedMob mob = mobs.get(entityId);
        if (mob == null) return;

        long nowMs = System.currentTimeMillis();

        // Calculate change in head yaw
        float yawDelta = Math.abs(headYaw - mob.lastHeadYaw);
        if (yawDelta > 180) yawDelta = 360 - yawDelta;
        boolean turned = yawDelta > 5.0f; // significant head turn

        mob.lastHeadYaw = headYaw;
        mob.headYaw = headYaw;
        mob.lastHeadUpdateMs = nowMs;

        if (turned) {
            mob.headTurnCount++;
            mob.lastHeadTurnMs = nowMs;

            // Record head rotation sample
            mob.headSamples.add(new HeadSample(nowMs, headYaw, mob.x, mob.y, mob.z));
            // Keep last 30 seconds
            mob.headSamples.removeIf(s -> nowMs - s.ms > 30_000);
        }

        mob.lastUpdateMs = nowMs;
    }

    // ========================================
    // ENTITY DATA (metadata updates)
    // ========================================

    public void onEntityData(int entityId) {
        TrackedMob mob = mobs.get(entityId);
        if (mob == null) return;
        mob.dataUpdateCount++;
        mob.lastDataUpdateMs = System.currentTimeMillis();
        mob.lastUpdateMs = mob.lastDataUpdateMs;
    }

    // ========================================
    // ANALYSIS METHODS — Called by PresenceFinder
    // ========================================

    /**
     * HEAD WATCH — Find mobs whose heads are tracking a consistent direction.
     * Returns list of TrackedMobs that appear to be looking at a hidden player.
     *
     * Specter's HeadWatch tracks per-mob: type, x/y/z, cx/cz, ms, turned, landing, score, quick, find, explained
     */
    public List<HeadTrackResult> analyzeHeadTracking() {
        List<HeadTrackResult> results = new ArrayList<>();
        long now = System.currentTimeMillis();

        for (TrackedMob mob : mobs.values()) {
            // Only analyze hostile mobs (they track players)
            if (!HOSTILE_TYPES.contains(mob.type)) continue;
            // Need recent head rotation data
            if (mob.headSamples.size() < HEAD_TRACK_MIN_SAMPLES) continue;
            // Must have recent data
            if (now - mob.lastHeadUpdateMs > HEAD_TRACK_WINDOW_MS) continue;

            // Analyze head rotation convergence
            // If head turns toward same direction multiple times = tracking something
            List<HeadSample> recent = mob.headSamples.stream()
                .filter(s -> now - s.ms < HEAD_TRACK_WINDOW_MS)
                .toList();

            if (recent.size() < HEAD_TRACK_MIN_SAMPLES) continue;

            // Calculate average look direction
            double avgYaw = 0;
            for (HeadSample s : recent) avgYaw += s.yaw;
            avgYaw /= recent.size();

            // Check consistency — are turns converging to same direction?
            double variance = 0;
            for (HeadSample s : recent) {
                double diff = s.yaw - avgYaw;
                if (diff > 180) diff -= 360;
                if (diff < -180) diff += 360;
                variance += diff * diff;
            }
            variance /= recent.size();
            double stddev = Math.sqrt(variance);

            // Low variance = mob consistently looking in same direction
            if (stddev < HEAD_TRACK_ANGLE_THRESHOLD) {
                // Calculate where the mob is looking
                double lookRad = Math.toRadians(avgYaw);
                // MC yaw: 0=south, 90=west, 180=north, 270=east
                double lookX = mob.x - Math.sin(lookRad) * 32; // 32 blocks ahead
                double lookZ = mob.z + Math.cos(lookRad) * 32;

                double score = Math.max(0, 1.0 - stddev / HEAD_TRACK_ANGLE_THRESHOLD);
                score *= Math.min(1.0, recent.size() / 5.0); // More samples = higher score

                results.add(new HeadTrackResult(mob, lookX, mob.y, lookZ, score, recent.size()));
            }
        }

        return results;
    }

    /**
     * SLEEP WATCH — Find mobs that are "awake" (actively moving/rotating)
     * in areas where no visible player exists.
     *
     * Hostile mobs have AI that activates within ~48 blocks of a player.
     * If a zombie is active but no player is visible = hidden player nearby.
     *
     * Specter's SleepWatch tracks: Mob(type, x/y/z), State(sleeping, moves, data)
     */
    public List<AwakeResult> analyzeAwakeMobs() {
        List<AwakeResult> results = new ArrayList<>();
        long now = System.currentTimeMillis();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return results;

        for (TrackedMob mob : mobs.values()) {
            // Only hostile mobs
            if (!HOSTILE_TYPES.contains(mob.type)) continue;
            // Must have enough tracking data
            if (now - mob.addedMs < AWAKE_WINDOW_MS) continue;

            // Count recent moves in window
            long windowStart = now - AWAKE_WINDOW_MS;
            int recentMoveCount = (int) mob.recentMoves.stream()
                .filter(m -> m.ms > windowStart).count();

            // Also count head turns
            int recentHeadTurns = (int) mob.headSamples.stream()
                .filter(s -> s.ms > windowStart).count();

            int totalActivity = recentMoveCount + recentHeadTurns;

            // Is this mob "awake" (actively moving)?
            boolean isAwake = totalActivity >= AWAKE_MIN_MOVES;

            if (isAwake) {
                // Check if any VISIBLE player is near this mob
                boolean visiblePlayerNear = false;
                for (var player : mc.level.players()) {
                    if (player == mc.player) continue;
                    double dist = Math.sqrt(
                        Math.pow(player.getX() - mob.x, 2) +
                        Math.pow(player.getZ() - mob.z, 2)
                    );
                    if (dist < 48) { // AI activation range
                        visiblePlayerNear = true;
                        break;
                    }
                }

                // Awake mob with NO visible player = hidden player signal
                if (!visiblePlayerNear) {
                    // Higher activity = higher score
                    double score = Math.min(1.0, totalActivity / 10.0);
                    // Hostile mobs being active is more significant
                    if (mob.type.contains("zombie") || mob.type.contains("skeleton")) {
                        score *= 1.3; // These mobs clearly track players
                    }
                    score = Math.min(1.0, score);

                    results.add(new AwakeResult(mob, score, totalActivity, recentMoveCount, recentHeadTurns));
                }
            }
        }

        return results;
    }

    /**
     * Get all tracked mobs in a chunk area for zone analysis.
     */
    public List<TrackedMob> getMobsInArea(double centerX, double centerZ, double radius) {
        List<TrackedMob> result = new ArrayList<>();
        for (TrackedMob mob : mobs.values()) {
            double dist = Math.sqrt(Math.pow(mob.x - centerX, 2) + Math.pow(mob.z - centerZ, 2));
            if (dist <= radius) result.add(mob);
        }
        return result;
    }

    /**
     * Cleanup expired mobs
     */
    public void tick() {
        long now = System.currentTimeMillis();
        mobs.values().removeIf(m -> now - m.lastUpdateMs > MOB_EXPIRE_MS);
    }

    public void clear() {
        mobs.clear();
    }

    public int getTrackedMobCount() { return mobs.size(); }

    // ========================================
    // DATA CLASSES
    // ========================================

    public static class TrackedMob {
        public final int entityId;
        public final String type;
        public double x, y, z;
        public float headYaw;
        public float lastHeadYaw;
        public final long addedMs;
        public final long addedNs;
        public long lastUpdateMs;
        public long lastUpdateNs;
        public long lastMoveMs;
        public long lastMoveNs;
        public long lastHeadUpdateMs;
        public long lastHeadTurnMs;
        public long lastDataUpdateMs;
        public int moveCount;
        public int headTurnCount;
        public int dataUpdateCount;

        // Movement history for sleep analysis
        public final List<MoveEvent> recentMoves = new ArrayList<>();
        // Head rotation samples for head tracking
        public final List<HeadSample> headSamples = new ArrayList<>();

        TrackedMob(int entityId, String type, double x, double y, double z) {
            this.entityId = entityId;
            this.type = type;
            this.x = x;
            this.y = y;
            this.z = z;
            this.addedMs = System.currentTimeMillis();
            this.addedNs = System.nanoTime();
            this.lastUpdateMs = addedMs;
            this.lastUpdateNs = addedNs;
        }

        public int chunkX() { return (int) Math.floor(x) >> 4; }
        public int chunkZ() { return (int) Math.floor(z) >> 4; }
    }

    public record MoveEvent(long ms, long ns, double dx, double dy, double dz) {}
    public record HeadSample(long ms, float yaw, double mobX, double mobY, double mobZ) {}

    public record HeadTrackResult(
        TrackedMob mob,
        double lookAtX, double lookAtY, double lookAtZ,
        double score, // 0-1
        int sampleCount
    ) {}

    public record AwakeResult(
        TrackedMob mob,
        double score, // 0-1
        int totalActivity,
        int moveCount,
        int headTurnCount
    ) {}
}
