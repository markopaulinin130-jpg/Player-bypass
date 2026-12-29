package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * PresenceFinder v54 — Specter-style PACKET-BASED Player Detection
 *
 * This is the PRIMARY detection system. It aggregates signals from ALL
 * packet-based bypasses to find HIDDEN PLAYERS, not bases.
 *
 * DonutSMP hides players below y=0 with ~3 block render distance.
 * But the server STILL sends packets around hidden players:
 *   - Sound packets (footsteps, chest opens, block breaks)
 *   - Block update packets (interactions, door toggles)
 *   - Block destruction packets (mining cracks)
 *   - Particle packets (sprinting, campfire, enchanting)
 *   - Chunk load anomalies (stationary loads, timing spikes)
 *   - KeepAlive latency spikes (server processing more near players)
 *   - Chunk re-masking (server re-hiding chunks = someone moved)
 *   - Packet rate anomalies (burst of packets = player activity)
 *
 * Each signal type adds to a PRESENCE ZONE.
 * Multiple signals in the same area = "PLAYER FOUND"
 * Shows "Player was here Xm ago" with timestamps + beams.
 */
public class PresenceFinder {

    private static final PresenceFinder INSTANCE = new PresenceFinder();
    public static PresenceFinder getInstance() { return INSTANCE; }

    // === PRESENCE ZONES ===
    // A zone is a 64x64 block area where packet signals cluster
    private final ConcurrentHashMap<Long, PresenceZone> zones = new ConcurrentHashMap<>();
    private final List<PresenceZone> rankedZones = new CopyOnWriteArrayList<>();
    private PresenceZone bestZone = null;
    private boolean active = false;

    // Zone grid: 64 blocks per zone
    private static final int ZONE_SIZE = 64;
    // Zones expire after 10 minutes
    private static final long ZONE_EXPIRE_MS = 600_000;
    // Signal types — weight for each
    private static final int W_SOUND = 30;           // Footsteps, chest open = definite player
    private static final int W_BLOCK_BREAK = 40;     // Mining = definite player activity
    private static final int W_BLOCK_PLACE = 35;     // Placing blocks = player
    private static final int W_BLOCK_UPDATE = 20;    // Generic block state change
    private static final int W_PARTICLE = 15;        // Sprint/break particles
    private static final int W_STATIONARY_CHUNK = 25;// Chunk loaded without player movement
    private static final int W_TIMING_SPIKE = 20;    // Chunk arrived unusually fast
    private static final int W_LATENCY_SPIKE = 15;   // KeepAlive RTT spike
    private static final int W_REMASK = 35;          // Server re-hiding chunks = player moved away
    private static final int W_PACKET_BURST = 10;    // Burst of packets in area

    // Minimum score to consider as "player detected"
    private static final int THRESHOLD_LIKELY = 50;
    private static final int THRESHOLD_FOUND = 100;

    // Chat alert throttling — max 1 alert per 10 seconds
    private long lastAlertTime = 0;
    private static final long ALERT_COOLDOWN_MS = 10_000;
    // Track which zones we already alerted about
    private final Set<Long> alertedZones = ConcurrentHashMap.newKeySet();

    // ========================================
    // SIGNAL INTAKE — called from bypasses
    // ========================================

    /**
     * Direct player activity signal — sound, block break, etc.
     * These are HIGH CONFIDENCE because they're caused by a player.
     */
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
        };

        addSignal(x, y, z, type, detail, weight);
    }

    /**
     * Chunk-level signal — from bypasses that detect at chunk granularity.
     * Position is chunk center.
     */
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

        // Chat alert for new high-confidence zones
        if (zone.totalScore >= THRESHOLD_FOUND && !alertedZones.contains(zoneKey)) {
            long now = System.currentTimeMillis();
            if (now - lastAlertTime > ALERT_COOLDOWN_MS) {
                lastAlertTime = now;
                alertedZones.add(zoneKey);
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    int dist = (int) Math.sqrt(Math.pow(mc.player.getX() - zone.centerX, 2)
                        + Math.pow(mc.player.getZ() - zone.centerZ, 2));
                    mc.execute(() -> {
                        if (mc.player != null) {
                            mc.player.sendSystemMessage(Component.literal(
                                "\u00a7b[PresenceFinder] \u00a7f" + zone.getLabel()
                                + " \u00a7b" + zone.getConfidence() + "% \u00a77— "
                                + dist + "b away — " + zone.signalTypes.size() + " signal types"
                            ));
                        }
                    });
                }
            }
        }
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
     * Called from tick handler every ~20 ticks to aggregate bypass detections.
     */
    public void collectFromBypasses() {
        if (!active) return;

        // Collect from StationaryChunkBypass
        StationaryChunkBypass scb = StationaryChunkBypass.getInstance();
        if (scb.hasDetections()) {
            for (var det : scb.getDetections()) {
                onChunkSignal(det.chunkX, det.chunkZ, SignalType.STATIONARY_CHUNK,
                    "Stationary load (" + det.chunkCount + " chunks, " + det.reloadCount + " reloads)");
            }
        }

        // Collect from ChunkLoadTimingBypass
        ChunkLoadTimingBypass clt = ChunkLoadTimingBypass.getInstance();
        if (clt.hasDetections()) {
            for (var det : clt.getDetections()) {
                onChunkSignal(det.chunkX, det.chunkZ, SignalType.TIMING_SPIKE,
                    "Timing anomaly (" + String.format("%.1f", det.zScore) + " sigma)");
            }
        }

        // Collect from KeepAliveLatencyBypass
        KeepAliveLatencyBypass kal = KeepAliveLatencyBypass.getInstance();
        if (kal.hasDetections()) {
            for (var det : kal.getDetections()) {
                onPlayerSignal(det.centerX, det.centerY, det.centerZ, SignalType.LATENCY_SPIKE,
                    "Latency spike (" + String.format("%.0f", det.avgRttMs) + "ms, " +
                    String.format("%.1f", det.zScore) + " sigma)");
            }
        }

        // Collect from ChunkRemaskBypass
        ChunkRemaskBypass crb = ChunkRemaskBypass.getInstance();
        if (crb.hasDetections()) {
            for (var det : crb.getDetections()) {
                onPlayerSignal(det.centerX, det.centerY, det.centerZ, SignalType.CHUNK_REMASK,
                    "Chunk re-masked (" + det.remaskCount + " times)");
            }
        }

        // Collect from BlockUpdateLeakBypass
        BlockUpdateLeakBypass bul = BlockUpdateLeakBypass.getInstance();
        if (bul.hasDetections()) {
            for (var det : bul.getDetections()) {
                onPlayerSignal(det.centerX, det.centerY, det.centerZ, SignalType.BLOCK_UPDATE,
                    "Block update leak (" + det.updateCount + " updates)");
            }
        }

        // Collect from PacketRateBypass
        PacketRateBypass prb = PacketRateBypass.getInstance();
        if (prb.hasDetections()) {
            for (var det : prb.getDetections()) {
                onChunkSignal(det.chunkX, det.chunkZ, SignalType.PACKET_BURST,
                    "Packet burst (peak:" + det.peakRate + " base:" + String.format("%.0f", det.baselineRate) + ")");
            }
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

    // ========================================
    // SIGNAL TYPES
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
        LATENCY_SPIKE, PACKET_BURST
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
        public double bestX, bestY, bestZ; // Most precise location within zone
        public int totalScore;
        public int signalCount;
        public long firstSignalTime;
        public long lastSignalTime;
        public final List<Signal> signals = new ArrayList<>();
        public final Set<SignalType> signalTypes = new HashSet<>();

        // Confidence label
        private String label = "ACTIVITY";
        private int confidence = 0; // 0-100%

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

            // Track best (most precise) position — sounds and block events have exact coords
            if (type == SignalType.SOUND_FOOTSTEP || type == SignalType.SOUND_CHEST
                || type == SignalType.BLOCK_BREAK || type == SignalType.BLOCK_DESTRUCTION
                || type == SignalType.BLOCK_PLACE) {
                bestX = x;
                bestY = y;
                bestZ = z;
            }
        }

        void recalculate(long now) {
            // Remove signals older than 10 minutes
            signals.removeIf(s -> now - s.timestamp > ZONE_EXPIRE_MS);

            // Recalculate score with time decay
            totalScore = 0;
            signalTypes.clear();
            for (Signal s : signals) {
                // Time decay: full weight for first 30s, linear decay to 20% over 10 minutes
                double age = (now - s.timestamp) / 1000.0; // seconds
                double decay = age < 30 ? 1.0 : Math.max(0.2, 1.0 - (age - 30) / 570.0);
                totalScore += (int) (s.weight * decay);
                signalTypes.add(s.type);
            }

            // Calculate confidence
            int typeCount = signalTypes.size();
            boolean hasDirect = signalTypes.contains(SignalType.SOUND_FOOTSTEP)
                || signalTypes.contains(SignalType.SOUND_CHEST)
                || signalTypes.contains(SignalType.SOUND_COMBAT)
                || signalTypes.contains(SignalType.BLOCK_BREAK)
                || signalTypes.contains(SignalType.BLOCK_DESTRUCTION);

            if (hasDirect && typeCount >= 3) {
                label = "PLAYER FOUND";
                confidence = Math.min(100, 60 + typeCount * 10);
            } else if (hasDirect) {
                label = "PLAYER LIKELY";
                confidence = Math.min(90, 40 + typeCount * 15);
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
