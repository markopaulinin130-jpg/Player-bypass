package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * PresenceFinder v55.0 — Specter-style ADVANCED Player Detection
 *
 * UPGRADED with Specter V3 techniques:
 *   1. PER-MOB TRACKING — Track each entity individually (position, head, sleep)
 *   2. HEAD ROTATION ANALYSIS — Mobs looking toward hidden player = pinpoint
 *   3. SLEEP/AWAKE ANALYSIS — Hostile mob AI reveals player proximity
 *   4. NANOSECOND PRECISION — Fine-grained timing for move/head events
 *   5. TRUTH AGGREGATION — Combine all evidence for final verdict
 *   6. WHOLE AREA SCORING — Cross-reference sleep + head data
 *
 * Detection hierarchy:
 *   - HeadWatch: Multiple mobs' heads converging on same point → PINPOINT
 *   - AwakeWatch: Hostile mobs active without visible players → ZONE
 *   - PacketSignals: Sounds, blocks, particles → ZONE
 *   - ChunkSignals: Stationary loads, timing, remask → AREA
 *
 * Based on decompiled analysis of Specter V3's PresenceFinder, HeadWatch,
 * SleepWatch, AwakeWatch, WholeArea, HeadVeto, and Truth classes.
 */
public class PresenceFinder {

    private static final PresenceFinder INSTANCE = new PresenceFinder();
    public static PresenceFinder getInstance() { return INSTANCE; }

    // === PRESENCE ZONES ===
    private final ConcurrentHashMap<Long, PresenceZone> zones = new ConcurrentHashMap<>();
    private final List<PresenceZone> rankedZones = new CopyOnWriteArrayList<>();
    private PresenceZone bestZone = null;
    private boolean active = false;

    // === MOB TRACKER — Specter-style per-mob tracking ===
    private final MobTracker mobTracker = MobTracker.getInstance();

    // Zone grid: 64 blocks per zone
    private static final int ZONE_SIZE = 64;
    // Zones expire after 10 minutes
    private static final long ZONE_EXPIRE_MS = 600_000;

    // === SIGNAL WEIGHTS ===
    // Direct player evidence (sounds, blocks)
    private static final int W_SOUND = 30;
    private static final int W_BLOCK_BREAK = 40;
    private static final int W_BLOCK_PLACE = 35;
    private static final int W_BLOCK_UPDATE = 20;
    private static final int W_PARTICLE = 15;
    // Chunk-level signals
    private static final int W_STATIONARY_CHUNK = 25;
    private static final int W_TIMING_SPIKE = 20;
    private static final int W_LATENCY_SPIKE = 15;
    private static final int W_REMASK = 35;
    private static final int W_PACKET_BURST = 10;
    // v55.0 — MOB BEHAVIOR SIGNALS (from Specter analysis)
    private static final int W_HEAD_TRACK = 45;     // Mob head pointing at hidden player
    private static final int W_MOB_AWAKE = 35;      // Hostile mob active without visible player
    private static final int W_HEAD_CONVERGE = 60;  // Multiple mobs looking at same spot

    // Thresholds
    private static final int THRESHOLD_LIKELY = 50;
    private static final int THRESHOLD_FOUND = 100;

    // Chat alert throttling
    private long lastAlertTime = 0;
    private static final long ALERT_COOLDOWN_MS = 10_000;
    private final Set<Long> alertedZones = ConcurrentHashMap.newKeySet();

    // v55.0 — Mob analysis tick counter (run every 40 ticks = 2 seconds)
    private int mobAnalysisTicks = 0;
    private static final int MOB_ANALYSIS_INTERVAL = 40;

    // ========================================
    // SIGNAL INTAKE — called from bypasses
    // ========================================

    public void onPlayerSignal(double x, double y, double z, SignalType type, String detail) {
        if (!active) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        // Ignore signals from ourselves (within 8 blocks)
        double dist = Math.sqrt(
            Math.pow(mc.player.getX() - x, 2) +
            Math.pow(mc.player.getY() - y, 2) +
            Math.pow(mc.player.getZ() - z, 2)
        );
        if (dist < 8) return;

        int weight = switch (type) {
            case SOUND_FOOTSTEP, SOUND_CHEST, SOUND_DOOR, SOUND_EAT -> W_SOUND;
            case SOUND_COMBAT -> W_SOUND + 10;
            case BLOCK_BREAK, BLOCK_DESTRUCTION -> W_BLOCK_BREAK;
            case BLOCK_PLACE -> W_BLOCK_PLACE;
            case BLOCK_UPDATE, BLOCK_INTERACT -> W_BLOCK_UPDATE;
            case PARTICLE_SPRINT, PARTICLE_BREAK -> W_PARTICLE;
            case PARTICLE_CAMPFIRE, PARTICLE_PORTAL -> W_PARTICLE + 5;
            case STATIONARY_CHUNK -> W_STATIONARY_CHUNK;
            case TIMING_SPIKE -> W_TIMING_SPIKE;
            case LATENCY_SPIKE -> W_LATENCY_SPIKE;
            case CHUNK_REMASK -> W_REMASK;
            case PACKET_BURST -> W_PACKET_BURST;
            // v55.0 — Mob behavior signals
            case MOB_HEAD_TRACK -> W_HEAD_TRACK;
            case MOB_AWAKE -> W_MOB_AWAKE;
            case MOB_HEAD_CONVERGE -> W_HEAD_CONVERGE;
        };

        addSignal(x, y, z, type, detail, weight);
    }

    public void onChunkSignal(int chunkX, int chunkZ, SignalType type, String detail) {
        if (!active) return;
        double worldX = chunkX * 16 + 8;
        double worldZ = chunkZ * 16 + 8;
        int weight = switch (type) {
            case STATIONARY_CHUNK -> W_STATIONARY_CHUNK;
            case TIMING_SPIKE -> W_TIMING_SPIKE;
            case CHUNK_REMASK -> W_REMASK;
            case PACKET_BURST -> W_PACKET_BURST;
            default -> 10;
        };
        addSignal(worldX, 0, worldZ, type, detail, weight);
    }

    private void addSignal(double x, double y, double z, SignalType type, String detail, int weight) {
        long zoneKey = getZoneKey(x, z);
        PresenceZone zone = zones.computeIfAbsent(zoneKey, k -> new PresenceZone(zoneKey, x, z));
        zone.addSignal(x, y, z, type, detail, weight);
        recalculate();

        // Chat alert ONLY for 90%+ confidence zones
        if (zone.getConfidence() >= 90 && !alertedZones.contains(zoneKey)) {
            long now = System.currentTimeMillis();
            if (now - lastAlertTime > ALERT_COOLDOWN_MS) {
                lastAlertTime = now;
                alertedZones.add(zoneKey);
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    int d = (int) Math.sqrt(Math.pow(mc.player.getX() - zone.centerX, 2)
                        + Math.pow(mc.player.getZ() - zone.centerZ, 2));
                    String mobInfo = zone.hasMobEvidence ? " \u00a7a[MOB AI]" : "";
                    mc.execute(() -> {
                        if (mc.player != null) {
                            mc.player.sendSystemMessage(Component.literal(
                                "\u00a7b[PresenceFinder] \u00a7f" + zone.getLabel()
                                + " \u00a7b" + zone.getConfidence() + "%" + mobInfo
                                + " \u00a77\u2014 " + d + "b away"
                            ));
                        }
                    });
                }
            }
        }
    }

    // ========================================
    // v55.0 — MOB BEHAVIOR ANALYSIS (Specter-style)
    // ========================================

    /**
     * Run mob behavior analysis — called every 2 seconds from tick handler.
     * This is the core of the Specter-style upgrade:
     *
     * 1. HEAD WATCH — Find mobs tracking a hidden player with head rotation
     * 2. AWAKE WATCH — Find hostile mobs active without visible players
     * 3. WHOLE AREA — Cross-reference both for high-confidence detection
     */
    public void analyzeMobBehavior() {
        if (!active) return;

        // === HEAD WATCH (Specter: HeadWatch + HeadBlock) ===
        List<MobTracker.HeadTrackResult> headResults = mobTracker.analyzeHeadTracking();

        // Check for HEAD CONVERGENCE — multiple mobs looking at same point
        // This is Specter's strongest signal (WholeArea.best())
        if (headResults.size() >= 2) {
            // Group by look-at target (within 32 blocks)
            List<List<MobTracker.HeadTrackResult>> clusters = clusterHeadResults(headResults);

            for (List<MobTracker.HeadTrackResult> cluster : clusters) {
                if (cluster.size() >= 2) {
                    // Multiple mobs looking at same spot — VERY strong signal
                    double avgX = cluster.stream().mapToDouble(r -> r.lookAtX()).average().orElse(0);
                    double avgZ = cluster.stream().mapToDouble(r -> r.lookAtZ()).average().orElse(0);
                    double avgY = cluster.stream().mapToDouble(r -> r.lookAtY()).average().orElse(0);
                    double avgScore = cluster.stream().mapToDouble(r -> r.score()).average().orElse(0);

                    String detail = cluster.size() + " mobs converging (score=" + String.format("%.2f", avgScore) + ")";
                    onPlayerSignal(avgX, avgY, avgZ, SignalType.MOB_HEAD_CONVERGE, detail);

                    // Mark zone as having mob evidence
                    long zoneKey = getZoneKey(avgX, avgZ);
                    PresenceZone zone = zones.get(zoneKey);
                    if (zone != null) {
                        zone.hasMobEvidence = true;
                        zone.headConvergeX = avgX;
                        zone.headConvergeZ = avgZ;
                    }
                }
            }
        }

        // Individual head tracking signals
        for (MobTracker.HeadTrackResult r : headResults) {
            if (r.score() > 0.5) { // Only strong signals
                String detail = r.mob().type + " tracking (yaw-var=" + String.format("%.1f", (1.0 - r.score()) * 30) + "\u00b0)";
                onPlayerSignal(r.lookAtX(), r.lookAtY(), r.lookAtZ(), SignalType.MOB_HEAD_TRACK, detail);
            }
        }

        // === AWAKE WATCH (Specter: AwakeWatch + SleepWatch + SleepDoubt) ===
        List<MobTracker.AwakeResult> awakeResults = mobTracker.analyzeAwakeMobs();

        for (MobTracker.AwakeResult r : awakeResults) {
            if (r.score() > 0.4) { // Filter low confidence
                String detail = r.mob().type + " awake (moves=" + r.moveCount()
                    + " heads=" + r.headTurnCount() + ")";
                onPlayerSignal(r.mob().x, r.mob().y, r.mob().z, SignalType.MOB_AWAKE, detail);
            }
        }

        // === Tick mob tracker cleanup ===
        mobTracker.tick();
    }

    /**
     * Cluster head tracking results — find mobs looking at same point.
     * This implements Specter's WholeArea.promising() logic.
     */
    private List<List<MobTracker.HeadTrackResult>> clusterHeadResults(List<MobTracker.HeadTrackResult> results) {
        List<List<MobTracker.HeadTrackResult>> clusters = new ArrayList<>();
        boolean[] used = new boolean[results.size()];

        for (int i = 0; i < results.size(); i++) {
            if (used[i]) continue;
            List<MobTracker.HeadTrackResult> cluster = new ArrayList<>();
            cluster.add(results.get(i));
            used[i] = true;

            for (int j = i + 1; j < results.size(); j++) {
                if (used[j]) continue;
                // Check if look-at points are close (within 32 blocks)
                double dist = Math.sqrt(
                    Math.pow(results.get(i).lookAtX() - results.get(j).lookAtX(), 2) +
                    Math.pow(results.get(i).lookAtZ() - results.get(j).lookAtZ(), 2)
                );
                if (dist < 32) {
                    cluster.add(results.get(j));
                    used[j] = true;
                }
            }

            if (cluster.size() >= 2) {
                clusters.add(cluster);
            }
        }

        return clusters;
    }

    // ========================================
    // ZONE MANAGEMENT
    // ========================================

    private long getZoneKey(double x, double z) {
        int zx = (int) Math.floor(x / ZONE_SIZE);
        int zz = (int) Math.floor(z / ZONE_SIZE);
        return ((long) zx << 32) | (zz & 0xFFFFFFFFL);
    }

    public void recalculate() {
        long now = System.currentTimeMillis();

        // Remove expired zones
        zones.values().removeIf(z -> now - z.lastSignalTime > ZONE_EXPIRE_MS);

        // Rank zones by score
        rankedZones.clear();
        for (PresenceZone zone : zones.values()) {
            zone.recalculate(now);
            if (zone.totalScore >= THRESHOLD_LIKELY) {
                rankedZones.add(zone);
            }
        }
        rankedZones.sort((a, b) -> Integer.compare(b.totalScore, a.totalScore));
        bestZone = rankedZones.isEmpty() ? null : rankedZones.get(0);
    }

    /**
     * Called every ~20 ticks from main mod tick handler.
     * Collects from bypass scanners + runs mob analysis.
     */
    public void collectFromBypasses() {
        if (!active) return;

        // === Existing bypass collection ===
        StationaryChunkBypass scb = StationaryChunkBypass.getInstance();
        if (scb.hasDetections()) {
            for (var det : scb.getDetections()) {
                onChunkSignal(det.chunkX, det.chunkZ, SignalType.STATIONARY_CHUNK,
                    "Stationary load (" + det.chunkCount + " chunks, " + det.reloadCount + " reloads)");
            }
        }

        ChunkLoadTimingBypass clt = ChunkLoadTimingBypass.getInstance();
        if (clt.hasDetections()) {
            for (var det : clt.getDetections()) {
                onChunkSignal(det.chunkX, det.chunkZ, SignalType.TIMING_SPIKE,
                    "Timing anomaly (" + String.format("%.1f", det.zScore) + " sigma)");
            }
        }

        KeepAliveLatencyBypass kal = KeepAliveLatencyBypass.getInstance();
        if (kal.hasDetections()) {
            for (var det : kal.getDetections()) {
                onPlayerSignal(det.centerX, det.centerY, det.centerZ, SignalType.LATENCY_SPIKE,
                    "Latency spike (" + String.format("%.0f", det.avgRttMs) + "ms, " +
                    String.format("%.1f", det.zScore) + " sigma)");
            }
        }

        ChunkRemaskBypass crb = ChunkRemaskBypass.getInstance();
        if (crb.hasDetections()) {
            for (var det : crb.getDetections()) {
                onPlayerSignal(det.centerX, det.centerY, det.centerZ, SignalType.CHUNK_REMASK,
                    "Chunk re-masked (" + det.remaskCount + " times)");
            }
        }

        BlockUpdateLeakBypass bul = BlockUpdateLeakBypass.getInstance();
        if (bul.hasDetections()) {
            for (var det : bul.getDetections()) {
                onPlayerSignal(det.centerX, det.centerY, det.centerZ, SignalType.BLOCK_UPDATE,
                    "Block update leak (" + det.updateCount + " updates)");
            }
        }

        PacketRateBypass prb = PacketRateBypass.getInstance();
        if (prb.hasDetections()) {
            for (var det : prb.getDetections()) {
                onChunkSignal(det.chunkX, det.chunkZ, SignalType.PACKET_BURST,
                    "Packet burst (peak:" + det.peakRate + " base:" + String.format("%.0f", det.baselineRate) + ")");
            }
        }

        // === v55.0 — MOB BEHAVIOR ANALYSIS (every 2 seconds) ===
        mobAnalysisTicks++;
        if (mobAnalysisTicks >= MOB_ANALYSIS_INTERVAL) {
            mobAnalysisTicks = 0;
            analyzeMobBehavior();
        }
    }

    // ========================================
    // STATE MANAGEMENT
    // ========================================

    public void setActive(boolean active) { this.active = active; }
    public boolean isActive() { return active; }

    public void resetAll() {
        zones.clear();
        rankedZones.clear();
        bestZone = null;
        alertedZones.clear();
        mobTracker.clear();
        mobAnalysisTicks = 0;
    }

    // ========================================
    // GETTERS for HUD
    // ========================================

    public List<PresenceZone> getRankedZones() { return rankedZones; }
    public PresenceZone getBestZone() { return bestZone; }
    public int getActiveZoneCount() { return (int) zones.values().stream()
        .filter(z -> z.totalScore >= THRESHOLD_LIKELY).count(); }
    public int getTotalSignalCount() { return zones.values().stream()
        .mapToInt(z -> z.signals.size()).sum(); }
    public int getTrackedMobCount() { return mobTracker.getTrackedMobCount(); }

    // ========================================
    // SIGNAL TYPES — v55.0 adds MOB signals
    // ========================================

    public enum SignalType {
        // Direct player sounds
        SOUND_FOOTSTEP, SOUND_CHEST, SOUND_DOOR, SOUND_EAT, SOUND_COMBAT,
        // Block interactions
        BLOCK_BREAK, BLOCK_DESTRUCTION, BLOCK_PLACE, BLOCK_UPDATE, BLOCK_INTERACT,
        // Particles
        PARTICLE_SPRINT, PARTICLE_BREAK, PARTICLE_CAMPFIRE, PARTICLE_PORTAL,
        // Chunk-level signals
        STATIONARY_CHUNK, TIMING_SPIKE, CHUNK_REMASK,
        // Network signals
        LATENCY_SPIKE, PACKET_BURST,
        // v55.0 — Mob behavior signals
        MOB_HEAD_TRACK,     // Mob head tracking toward hidden player
        MOB_AWAKE,          // Hostile mob active without visible player
        MOB_HEAD_CONVERGE   // Multiple mobs looking at same point
    }

    // ========================================
    // DATA CLASSES
    // ========================================

    public static class Signal {
        public double x, y, z;
        public SignalType type;
        public String detail;
        public int weight;
        public long timestamp;
    }

    public static class PresenceZone {
        public final long key;
        public double centerX, centerZ;
        public double bestX, bestY, bestZ;
        public int totalScore;
        public int signalCount;
        public long firstSignalTime;
        public long lastSignalTime;
        public final List<Signal> signals = new ArrayList<>();
        public final Set<SignalType> signalTypes = new HashSet<>();

        // v55.0 — Mob evidence tracking
        public boolean hasMobEvidence = false;
        public double headConvergeX, headConvergeZ; // Where mobs are looking

        // Confidence
        private String label = "ACTIVITY";
        private int confidence = 0;

        PresenceZone(long key, double seedX, double seedZ) {
            this.key = key;
            this.centerX = seedX;
            this.centerZ = seedZ;
            this.bestX = seedX;
            this.bestZ = seedZ;
        }

        void addSignal(double x, double y, double z, SignalType type, String detail, int weight) {
            Signal sig = new Signal();
            sig.x = x;
            sig.y = y;
            sig.z = z;
            sig.type = type;
            sig.detail = detail;
            sig.weight = weight;
            sig.timestamp = System.currentTimeMillis();
            signals.add(sig);
            signalTypes.add(type);
            signalCount++;

            if (firstSignalTime == 0) firstSignalTime = sig.timestamp;
            lastSignalTime = sig.timestamp;

            // Update center as weighted average
            centerX = (centerX * (signalCount - 1) + x) / signalCount;
            centerZ = (centerZ * (signalCount - 1) + z) / signalCount;

            // Track best position — head convergence is most precise
            if (type == SignalType.MOB_HEAD_CONVERGE) {
                bestX = x;
                bestY = y;
                bestZ = z;
            } else if (type == SignalType.MOB_HEAD_TRACK
                || type == SignalType.SOUND_FOOTSTEP || type == SignalType.SOUND_CHEST
                || type == SignalType.BLOCK_BREAK || type == SignalType.BLOCK_DESTRUCTION
                || type == SignalType.BLOCK_PLACE) {
                // Only update if no head convergence data
                if (!hasMobEvidence || bestY == 0) {
                    bestX = x;
                    bestY = y;
                    bestZ = z;
                }
            }
        }

        void recalculate(long now) {
            signals.removeIf(s -> now - s.timestamp > ZONE_EXPIRE_MS);

            totalScore = 0;
            signalTypes.clear();
            hasMobEvidence = false;

            for (Signal s : signals) {
                double age = (now - s.timestamp) / 1000.0;
                double decay = age < 30 ? 1.0 : Math.max(0.2, 1.0 - (age - 30) / 570.0);
                totalScore += (int) (s.weight * decay);
                signalTypes.add(s.type);

                if (s.type == SignalType.MOB_HEAD_TRACK || s.type == SignalType.MOB_AWAKE
                    || s.type == SignalType.MOB_HEAD_CONVERGE) {
                    hasMobEvidence = true;
                }
            }

            // === v55.0 TRUTH — Enhanced confidence with mob evidence ===
            int typeCount = signalTypes.size();
            boolean hasDirect = signalTypes.contains(SignalType.SOUND_FOOTSTEP)
                || signalTypes.contains(SignalType.SOUND_CHEST)
                || signalTypes.contains(SignalType.SOUND_COMBAT)
                || signalTypes.contains(SignalType.BLOCK_BREAK)
                || signalTypes.contains(SignalType.BLOCK_DESTRUCTION);

            boolean hasHeadConverge = signalTypes.contains(SignalType.MOB_HEAD_CONVERGE);
            boolean hasHeadTrack = signalTypes.contains(SignalType.MOB_HEAD_TRACK);
            boolean hasAwake = signalTypes.contains(SignalType.MOB_AWAKE);

            // Head convergence = strongest signal (Specter's Truth verdict)
            if (hasHeadConverge && (hasDirect || typeCount >= 3)) {
                label = "PLAYER PINPOINTED";
                confidence = Math.min(100, 75 + typeCount * 5);
            } else if (hasHeadConverge) {
                label = "PLAYER FOUND (AI)";
                confidence = Math.min(95, 65 + typeCount * 5);
            } else if (hasDirect && hasMobEvidence && typeCount >= 3) {
                label = "PLAYER FOUND";
                confidence = Math.min(100, 60 + typeCount * 10);
            } else if (hasDirect && typeCount >= 3) {
                label = "PLAYER FOUND";
                confidence = Math.min(100, 60 + typeCount * 10);
            } else if (hasDirect) {
                label = "PLAYER LIKELY";
                confidence = Math.min(90, 40 + typeCount * 15);
            } else if (hasMobEvidence && totalScore >= THRESHOLD_FOUND) {
                label = "PRESENCE (MOB AI)";
                confidence = Math.min(85, 45 + typeCount * 10);
            } else if (totalScore >= THRESHOLD_FOUND) {
                label = "PRESENCE DETECTED";
                confidence = Math.min(80, 30 + typeCount * 12);
            } else if (totalScore >= THRESHOLD_LIKELY) {
                label = "ACTIVITY";
                confidence = Math.min(50, 15 + typeCount * 8);
            } else {
                label = "FAINT";
                confidence = Math.max(5, typeCount * 5);
            }
        }

        public String getLabel() { return label; }
        public int getConfidence() { return confidence; }

        public int getSecondsAgo() {
            return (int) ((System.currentTimeMillis() - lastSignalTime) / 1000);
        }

        public String getTimeAgo() {
            int secs = getSecondsAgo();
            if (secs < 10) return "just now";
            if (secs < 60) return secs + "s ago";
            int mins = secs / 60;
            if (mins < 60) return mins + "m ago";
            return (mins / 60) + "h ago";
        }

        public int getDistanceTo(double px, double pz) {
            return (int) Math.sqrt(Math.pow(centerX - px, 2) + Math.pow(centerZ - pz, 2));
        }
    }
}
