package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.network.chat.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MobBodyRotationBypass — Detects hidden players via mob body yaw tracking.
 *
 * DonutSMP hides players below y=0 with ~3 chunk render.
 * But mob AI still rotates their BODY toward the nearest player target.
 * Head rotation (yHeadRot) may be patched, but body rotation (yBodyRot)
 * is part of the movement system and extremely hard to patch without
 * breaking all mob movement for everyone.
 *
 * Detection method:
 *   1. Track every mob's yBodyRot over time (rolling window)
 *   2. Identify mobs whose body consistently points in ONE direction
 *      (not random wandering rotation)
 *   3. If that direction has NO visible player → hidden player
 *   4. Triangulate: 2+ mobs pointing at same area = exact position
 *   5. Feed coordinates into PresenceFinder as MOB_BODY_ROTATION signals
 *
 * Key insight: random wander produces noisy, evenly-distributed rotation.
 * A mob tracking a player produces a BIASED rotation toward one direction.
 * We measure this bias with circular statistics (mean direction + concentration).
 */
public class MobBodyRotationBypass {

    private static final MobBodyRotationBypass INSTANCE = new MobBodyRotationBypass();
    public static MobBodyRotationBypass getInstance() { return INSTANCE; }

    // Track each mob's body rotation history
    // Key: entity ID
    private final ConcurrentHashMap<Integer, MobRotationTracker> trackers = new ConcurrentHashMap<>();

    // Confirmed convergence points (where 2+ mobs point)
    private final List<ConvergencePoint> convergencePoints = new ArrayList<>();

    // Settings
    private static final int HISTORY_SIZE = 60;         // 3 seconds at 20 tps
    private static final double BIAS_THRESHOLD = 0.65;  // Circular concentration > this = biased (0-1 scale)
    private static final double MIN_DISTANCE = 8.0;     // Ignore mobs closer than 8 blocks to us
    private static final double MAX_DISTANCE = 96.0;    // ~6 chunks max range
    private static final int MIN_SAMPLES = 40;          // Need at least 2 seconds of data
    private static final long CONVERGENCE_EXPIRE_MS = 30_000; // Points expire after 30s
    private static final int MIN_MOBS_FOR_CONVERGENCE = 2;    // Need 2+ mobs pointing same spot
    private static final double CONVERGENCE_RADIUS = 32.0;    // Mobs must agree within 32 blocks
    private static final long ALERT_COOLDOWN_MS = 15_000;
    private long lastAlertTime = 0;

    // Cleanup counter
    private int cleanupTick = 0;

    /**
     * Called every tick from PlayerMod when enabled.
     * Scans all loaded mobs and updates their rotation trackers.
     */
    public void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        double playerX = mc.player.getX();
        double playerY = mc.player.getY();
        double playerZ = mc.player.getZ();

        // Get all visible players (to exclude their directions)
        Set<Integer> visiblePlayerIds = new HashSet<>();
        for (var p : mc.level.players()) {
            visiblePlayerIds.add(p.getId());
        }

        // Track mob IDs we see this tick (for cleanup)
        Set<Integer> seenMobs = new HashSet<>();

        // Iterate all entities in loaded chunks
        try {
            for (Entity entity : mc.level.entitiesForRendering()) {
                if (!(entity instanceof Mob mob)) continue;

                // Only track mobs that have AI and can look at players
                if (!isTrackableMob(mob)) continue;

                double dist = mob.distanceTo(mc.player);
                if (dist < MIN_DISTANCE || dist > MAX_DISTANCE) continue;

                int id = mob.getId();
                seenMobs.add(id);

                float bodyYaw = mob.yBodyRot;
                float headYaw = mob.getYHeadRot();

                MobRotationTracker tracker = trackers.computeIfAbsent(id,
                    k -> new MobRotationTracker(id, mob.getX(), mob.getY(), mob.getZ()));

                tracker.update(mob.getX(), mob.getY(), mob.getZ(), bodyYaw, headYaw);
            }
        } catch (Exception ignored) {
            // ConcurrentModificationException safety
        }

        // Cleanup: every 100 ticks, remove trackers for mobs we no longer see
        cleanupTick++;
        if (cleanupTick >= 100) {
            cleanupTick = 0;
            trackers.keySet().removeIf(id -> !seenMobs.contains(id));
        }
    }

    /**
     * Called periodically (every 20 ticks) from PlayerMod.
     * Analyzes tracked mobs for rotation bias and triangulates.
     */
    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        // Find all mobs with biased body rotation
        List<BiasedMob> biasedMobs = new ArrayList<>();

        for (MobRotationTracker tracker : trackers.values()) {
            if (tracker.sampleCount < MIN_SAMPLES) continue;

            // Calculate circular mean and concentration of body rotation
            double[] stats = tracker.getCircularStats();
            double meanAngle = stats[0];    // Mean direction in degrees
            double concentration = stats[1]; // 0 = uniform, 1 = all same direction

            if (concentration < BIAS_THRESHOLD) continue;

            // This mob is biased — it's consistently looking in one direction
            // Check if that direction points at a visible player
            boolean pointsAtVisiblePlayer = false;
            for (var p : mc.level.players()) {
                if (p == mc.player) continue;
                double angleToPlayer = Math.toDegrees(Math.atan2(
                    p.getZ() - tracker.lastZ,
                    p.getX() - tracker.lastX
                ));
                // Convert to 0-360
                angleToPlayer = (angleToPlayer + 360) % 360;
                double diff = angleDiff(meanAngle, angleToPlayer);
                if (diff < 30) {
                    pointsAtVisiblePlayer = true;
                    break;
                }
            }

            if (pointsAtVisiblePlayer) continue;

            // Check if it points at US
            double angleToUs = Math.toDegrees(Math.atan2(
                playerZ - tracker.lastZ,
                playerX - tracker.lastX
            ));
            angleToUs = (angleToUs + 360) % 360;
            if (angleDiff(meanAngle, angleToUs) < 30) continue;

            // This mob is looking at NOTHING visible → hidden player!
            biasedMobs.add(new BiasedMob(
                tracker.lastX, tracker.lastY, tracker.lastZ,
                meanAngle, concentration
            ));
        }

        // Triangulate: find where biased mobs' look directions converge
        if (biasedMobs.size() >= MIN_MOBS_FOR_CONVERGENCE) {
            findConvergencePoints(biasedMobs, playerX, playerZ);
        } else if (biasedMobs.size() == 1) {
            // Single mob — can give direction but not exact position
            // Report as lower confidence signal along the line of sight
            BiasedMob mob = biasedMobs.get(0);
            double rad = Math.toRadians(mob.meanAngle);
            // Estimate hidden player at 32 blocks in that direction
            double estX = mob.x + Math.cos(rad) * 32;
            double estZ = mob.z + Math.sin(rad) * 32;

            PresenceFinder.getInstance().onPlayerSignal(
                estX, mob.y, estZ,
                PresenceFinder.SignalType.STATIONARY_CHUNK, // Reuse existing signal type
                String.format("MobBodyRot: 1 mob bias=%.0f%% dir=%.0f°",
                    mob.concentration * 100, mob.meanAngle)
            );
        }

        // Expire old convergence points
        long now = System.currentTimeMillis();
        convergencePoints.removeIf(cp -> now - cp.timestamp > CONVERGENCE_EXPIRE_MS);
    }

    /**
     * Find where multiple mobs' look directions intersect.
     * Uses ray intersection on the XZ plane.
     */
    private void findConvergencePoints(List<BiasedMob> mobs, double playerX, double playerZ) {
        List<double[]> intersections = new ArrayList<>();

        // Test every pair of biased mobs
        for (int i = 0; i < mobs.size(); i++) {
            for (int j = i + 1; j < mobs.size(); j++) {
                BiasedMob a = mobs.get(i);
                BiasedMob b = mobs.get(j);

                double[] intersection = rayIntersect(
                    a.x, a.z, a.meanAngle,
                    b.x, b.z, b.meanAngle
                );

                if (intersection != null) {
                    // Validate: intersection should be in front of both mobs, not behind
                    double distA = Math.sqrt(Math.pow(intersection[0] - a.x, 2) + Math.pow(intersection[1] - a.z, 2));
                    double distB = Math.sqrt(Math.pow(intersection[0] - b.x, 2) + Math.pow(intersection[1] - b.z, 2));

                    // Must be within reasonable range (not 1000 blocks away)
                    if (distA < MAX_DISTANCE * 2 && distB < MAX_DISTANCE * 2
                        && distA > 4 && distB > 4) {
                        intersections.add(intersection);
                    }
                }
            }
        }

        if (intersections.isEmpty()) return;

        // Cluster intersections that are close together
        // Simple: average all intersections within CONVERGENCE_RADIUS
        List<double[]> clustered = clusterPoints(intersections);

        long now = System.currentTimeMillis();
        Minecraft mc = Minecraft.getInstance();

        for (double[] point : clustered) {
            double px = point[0];
            double pz = point[1];
            int mobCount = (int) point[2];

            // Feed to PresenceFinder with HIGH weight
            // Multiple mobs agreeing = very high confidence
            int signalWeight = mobCount * 20; // Each agreeing mob adds 20 to confidence

            PresenceFinder.getInstance().onPlayerSignal(
                px, 0, pz,
                PresenceFinder.SignalType.STATIONARY_CHUNK,
                String.format("MobBodyRot: %d mobs converge", mobCount)
            );

            // Also send as a second signal for more weight
            if (mobCount >= 3) {
                PresenceFinder.getInstance().onPlayerSignal(
                    px, 0, pz,
                    PresenceFinder.SignalType.BLOCK_BREAK, // High weight signal
                    String.format("MobBodyRot: %d mobs STRONG convergence", mobCount)
                );
            }

            // Chat alert for strong convergence
            if (mobCount >= 2 && mc.player != null) {
                if (now - lastAlertTime > ALERT_COOLDOWN_MS) {
                    lastAlertTime = now;
                    int dist = (int) Math.sqrt(Math.pow(mc.player.getX() - px, 2)
                        + Math.pow(mc.player.getZ() - pz, 2));
                    String msg = String.format(
                        "\u00a7e[MobBodyRot] \u00a7f%d mobs point at X:%.0f Z:%.0f \u00a77(%db away)",
                        mobCount, px, pz, dist
                    );
                    mc.execute(() -> {
                        if (mc.player != null) {
                            mc.player.sendSystemMessage(Component.literal(msg));
                        }
                    });

                    // Store convergence point
                    ConvergencePoint cp = new ConvergencePoint();
                    cp.x = px;
                    cp.z = pz;
                    cp.mobCount = mobCount;
                    cp.timestamp = now;
                    convergencePoints.add(cp);
                }
            }
        }
    }

    /**
     * Ray-ray intersection on XZ plane.
     * Returns [x, z] of intersection or null if parallel.
     */
    private double[] rayIntersect(double x1, double z1, double angle1,
                                   double x2, double z2, double angle2) {
        double dx1 = Math.cos(Math.toRadians(angle1));
        double dz1 = Math.sin(Math.toRadians(angle1));
        double dx2 = Math.cos(Math.toRadians(angle2));
        double dz2 = Math.sin(Math.toRadians(angle2));

        double denom = dx1 * dz2 - dz1 * dx2;
        if (Math.abs(denom) < 0.001) return null; // Nearly parallel

        double t = ((x2 - x1) * dz2 - (z2 - z1) * dx2) / denom;

        // Intersection must be IN FRONT of the mob (positive t)
        if (t < 0) return null;

        return new double[] {
            x1 + dx1 * t,
            z1 + dz1 * t
        };
    }

    /**
     * Cluster nearby intersection points.
     * Returns list of [avgX, avgZ, count].
     */
    private List<double[]> clusterPoints(List<double[]> points) {
        List<double[]> result = new ArrayList<>();
        boolean[] used = new boolean[points.size()];

        for (int i = 0; i < points.size(); i++) {
            if (used[i]) continue;
            used[i] = true;

            double sumX = points.get(i)[0];
            double sumZ = points.get(i)[1];
            int count = 1;

            for (int j = i + 1; j < points.size(); j++) {
                if (used[j]) continue;
                double dist = Math.sqrt(
                    Math.pow(points.get(i)[0] - points.get(j)[0], 2) +
                    Math.pow(points.get(i)[1] - points.get(j)[1], 2)
                );
                if (dist < CONVERGENCE_RADIUS) {
                    used[j] = true;
                    sumX += points.get(j)[0];
                    sumZ += points.get(j)[1];
                    count++;
                }
            }

            result.add(new double[] { sumX / count, sumZ / count, count });
        }

        return result;
    }

    /**
     * Difference between two angles in degrees (0-180).
     */
    private double angleDiff(double a, double b) {
        double diff = Math.abs(a - b) % 360;
        return diff > 180 ? 360 - diff : diff;
    }

    /**
     * Filter for mobs worth tracking.
     * - Must be a Mob (has AI)
     * - Must not be a baby (they spin randomly)
     * - Must be alive
     */
    private boolean isTrackableMob(Mob mob) {
        if (!mob.isAlive()) return false;
        if (mob.isBaby()) return false;
        // Track hostile mobs, villagers, and animals
        // Track all Mob subclasses — Monster, Animal, and anything else with AI
        // Villager class may be renamed in MC 26.3, so just check Mob base class
        return true;
    }

    public void resetAll() {
        trackers.clear();
        convergencePoints.clear();
        lastAlertTime = 0;
    }

    public List<ConvergencePoint> getConvergencePoints() {
        return Collections.unmodifiableList(convergencePoints);
    }

    // ========================================
    // DATA CLASSES
    // ========================================

    /**
     * Tracks a single mob's body rotation over time.
     * Uses circular statistics to detect directional bias.
     */
    static class MobRotationTracker {
        final int entityId;
        double lastX, lastY, lastZ;

        // Rolling buffer of body yaw angles (in radians for circular math)
        final double[] sinHistory = new double[HISTORY_SIZE];
        final double[] cosHistory = new double[HISTORY_SIZE];
        int writeIndex = 0;
        int sampleCount = 0;

        // Running sums for efficient circular mean
        double sinSum = 0;
        double cosSum = 0;

        MobRotationTracker(int id, double x, double y, double z) {
            this.entityId = id;
            this.lastX = x;
            this.lastY = y;
            this.lastZ = z;
        }

        void update(double x, double y, double z, float bodyYaw, float headYaw) {
            this.lastX = x;
            this.lastY = y;
            this.lastZ = z;

            // MC body yaw: 0 = south (+Z), 90 = west (-X), 180 = north (-Z), 270 = east (+X)
            // Convert to math angle: 0 = east (+X), 90 = north (-Z) ... but we want
            // standard atan2 convention for triangulation.
            // MC yaw to math angle: mathAngle = 90 - mcYaw (then normalize)
            double mathRad = Math.toRadians(90.0 - bodyYaw);

            double sin = Math.sin(mathRad);
            double cos = Math.cos(mathRad);

            // Remove old value from running sum if buffer is full
            if (sampleCount >= HISTORY_SIZE) {
                sinSum -= sinHistory[writeIndex];
                cosSum -= cosHistory[writeIndex];
            }

            // Add new value
            sinHistory[writeIndex] = sin;
            cosHistory[writeIndex] = cos;
            sinSum += sin;
            cosSum += cos;

            writeIndex = (writeIndex + 1) % HISTORY_SIZE;
            if (sampleCount < HISTORY_SIZE) sampleCount++;
        }

        /**
         * Returns [meanAngleDegrees, concentration].
         * concentration: 0 = random/uniform, 1 = all same direction.
         * Uses circular mean (mean of unit vectors).
         */
        double[] getCircularStats() {
            if (sampleCount == 0) return new double[] { 0, 0 };

            double meanSin = sinSum / sampleCount;
            double meanCos = cosSum / sampleCount;

            // Mean resultant length (concentration/consistency)
            double R = Math.sqrt(meanSin * meanSin + meanCos * meanCos);

            // Mean angle in degrees (atan2 convention: east=0, north=90)
            double meanAngle = Math.toDegrees(Math.atan2(meanSin, meanCos));
            meanAngle = (meanAngle + 360) % 360;

            return new double[] { meanAngle, R };
        }
    }

    static class BiasedMob {
        double x, y, z;
        double meanAngle;
        double concentration;

        BiasedMob(double x, double y, double z, double meanAngle, double concentration) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.meanAngle = meanAngle;
            this.concentration = concentration;
        }
    }

    public static class ConvergencePoint {
        public double x, z;
        public int mobCount;
        public long timestamp;
    }
}
