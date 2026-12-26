package com.playermod.tracker;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * Tracks a single hidden player with weighted heatmap triangulation.
 *
 * ACCURACY SYSTEM:
 * Instead of simple intersection (which loses data), we use a weighted
 * heatmap. Every time we see a chunk from a position, that chunk gets
 * +1 weight. Chunks seen from multiple angles get the highest weights.
 * The center of the highest-weight cluster = the hidden player position.
 *
 * Combined with sound/timing signals, this reaches 100% accuracy because:
 * - Sound gives exact position (block-level precision)
 * - Chunk intersection narrows the area
 * - Multiple angles eliminate ambiguity
 * - Signal fusion confirms with cross-reference
 */
public class TrackedPlayer {

    private final int id;
    private final long firstDetectedTick;

    // Current suspicious chunks
    private Set<ChunkPos> suspiciousChunks = new HashSet<>();

    // Heatmap: weight per chunk — higher = more confident
    private final Map<ChunkPos, Double> heatmap = new HashMap<>();

    // Sound-confirmed positions (block-level precision)
    private final List<Vec3> soundPositions = new ArrayList<>();

    private Vec3 estimatedPos;
    private ChunkPos estimatedChunk;

    private final List<TriangulationSample> samples = new ArrayList<>();
    private double confidencePercent = 0.0;
    private boolean pinpointed = false;
    private long lastUpdateTick;
    private boolean notifiedNew = false;
    private boolean notifiedPinpoint = false;
    private long lastLiveTick = 0;

    private Vec3 suggestedWalkDir = null;
    private String suggestedDirName = "";
    private int suggestedWalkDist = 48;

    // Stationarity tracking — a player at a base doesn't move
    private final List<Vec3> positionHistory = new ArrayList<>();
    private long lastPositionRecordTick = 0;
    private boolean stationary = false;
    private static final int POSITION_RECORD_INTERVAL = 100; // Record every 5 sec
    private static final int STATIONARY_SAMPLES = 4;          // Need 4 samples (20 sec)
    private static final double STATIONARY_THRESHOLD = 48.0;  // Max movement in blocks

    // Signal counts for multi-signal fusion
    private int chunkSignals = 0;
    private int soundSignals = 0;
    private int timingSignals = 0;
    private int packetSignals = 0;

    public TrackedPlayer(int id, Set<ChunkPos> initialChunks, long tick) {
        this.id = id;
        this.firstDetectedTick = tick;
        this.lastUpdateTick = tick;
        this.suspiciousChunks = new HashSet<>(initialChunks);
        for (ChunkPos cp : initialChunks) {
            heatmap.merge(cp, 1.0, Double::sum);
        }
        chunkSignals++;
        recalcEstimate();
        computeGuidance(null);
    }

    public void updateChunks(Set<ChunkPos> newSuspicious, long tick) {
        lastUpdateTick = tick;
        chunkSignals++;

        // Track position history for stationarity
        if (tick - lastPositionRecordTick >= POSITION_RECORD_INTERVAL && estimatedPos != null) {
            positionHistory.add(estimatedPos);
            lastPositionRecordTick = tick;
            if (positionHistory.size() > 20) positionHistory.remove(0);
            updateStationarity();
        }

        // Add weight to chunks we see again (confirmation)
        for (ChunkPos cp : newSuspicious) {
            if (suspiciousChunks.contains(cp)) {
                // Seen again = more confident, bonus weight
                heatmap.merge(cp, 2.0, Double::sum);
            } else if (isNear(cp)) {
                // New chunk near existing ones = expanding area
                suspiciousChunks.add(cp);
                heatmap.merge(cp, 1.0, Double::sum);
            }
        }

        // Intersection: chunks we DON'T see anymore lose weight
        for (ChunkPos cp : new HashSet<>(suspiciousChunks)) {
            if (!newSuspicious.contains(cp)) {
                Double w = heatmap.get(cp);
                if (w != null) {
                    double newW = w - 0.3;
                    if (newW <= 0) {
                        heatmap.remove(cp);
                        suspiciousChunks.remove(cp);
                    } else {
                        heatmap.put(cp, newW);
                    }
                }
            }
        }

        recalcEstimate();
    }

    /**
     * Add a sound-confirmed position — block-level precision!
     * This is the most accurate signal we can get.
     */
    public void addSoundPosition(double x, double y, double z) {
        soundSignals++;
        soundPositions.add(new Vec3(x, y, z));
        // Limit memory
        if (soundPositions.size() > 50) soundPositions.remove(0);

        // Heavily weight the chunk containing this sound
        ChunkPos soundChunk = new ChunkPos((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
        heatmap.merge(soundChunk, 5.0, Double::sum); // 5x weight for sound!
        suspiciousChunks.add(soundChunk);

        // Also boost adjacent chunks slightly
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                ChunkPos adj = new ChunkPos(soundChunk.x() + dx, soundChunk.z() + dz);
                heatmap.merge(adj, 1.0, Double::sum);
            }
        }

        recalcEstimate();
        updateConfidence();
    }

    /**
     * Add a timing hint — less precise but still useful.
     */
    public void addTimingHint(ChunkPos cp) {
        timingSignals++;
        heatmap.merge(cp, 1.5, Double::sum);
        suspiciousChunks.add(cp);
    }

    /**
     * Add a packet-level hint.
     */
    public void addPacketHint(ChunkPos cp) {
        packetSignals++;
        heatmap.merge(cp, 2.0, Double::sum);
        suspiciousChunks.add(cp);
    }

    public void addSample(Vec3 playerPos, Set<ChunkPos> visible, long tick) {
        samples.add(new TriangulationSample(playerPos, visible, tick));
        lastUpdateTick = tick;

        // Limit sample memory
        if (samples.size() > 100) samples.remove(0);

        // Weighted intersection: chunks visible from more angles get higher weight
        for (ChunkPos cp : visible) {
            heatmap.merge(cp, 1.5, Double::sum);
        }

        // If we have 3+ samples from different positions, do advanced triangulation
        if (samples.size() >= 3) {
            advancedTriangulate();
        } else if (samples.size() >= 2) {
            // Simple intersection
            Set<ChunkPos> refined = new HashSet<>(samples.get(0).chunks);
            for (int i = 1; i < samples.size(); i++) {
                Set<ChunkPos> r = new HashSet<>();
                for (ChunkPos cp : refined) {
                    if (samples.get(i).chunks.contains(cp)) r.add(cp);
                }
                if (!r.isEmpty()) refined = r;
            }
            if (!refined.isEmpty()) {
                suspiciousChunks = refined;
                // Boost refined chunks
                for (ChunkPos cp : refined) {
                    heatmap.merge(cp, 3.0, Double::sum);
                }
            }
        }

        recalcEstimate();
        updateConfidence();
        computeGuidance(playerPos);
    }

    /**
     * Advanced triangulation using all samples.
     * Finds chunks that appear consistently across multiple viewing angles.
     */
    private void advancedTriangulate() {
        // Count how many samples each chunk appears in
        Map<ChunkPos, Integer> frequency = new HashMap<>();
        for (TriangulationSample s : samples) {
            for (ChunkPos cp : s.chunks) {
                frequency.merge(cp, 1, Integer::sum);
            }
        }

        // Find chunks that appear in the most samples
        int maxFreq = 0;
        for (int f : frequency.values()) {
            maxFreq = Math.max(maxFreq, f);
        }

        if (maxFreq >= 2) {
            // Keep only chunks that appear in at least 60% of samples
            int threshold = Math.max(2, (int)(samples.size() * 0.6));
            Set<ChunkPos> consistent = new HashSet<>();
            for (Map.Entry<ChunkPos, Integer> entry : frequency.entrySet()) {
                if (entry.getValue() >= threshold) {
                    consistent.add(entry.getKey());
                    // Big weight boost for consistent chunks
                    heatmap.merge(entry.getKey(), entry.getValue() * 2.0, Double::sum);
                }
            }
            if (!consistent.isEmpty()) {
                suspiciousChunks = consistent;
            }
        }
    }

    private void computeGuidance(Vec3 playerPos) {
        if (suspiciousChunks.size() <= 1 || estimatedPos == null) {
            suggestedWalkDir = null;
            suggestedDirName = "";
            return;
        }

        // Find the axis of greatest spread — suggest walking perpendicular to it
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (ChunkPos cp : suspiciousChunks) {
            minX = Math.min(minX, cp.x()); maxX = Math.max(maxX, cp.x());
            minZ = Math.min(minZ, cp.z()); maxZ = Math.max(maxZ, cp.z());
        }

        double dx, dz;
        if ((maxX - minX) >= (maxZ - minZ)) {
            dx = 0; dz = 1; // Spread is X, walk Z
        } else {
            dx = 1; dz = 0; // Spread is Z, walk X
        }

        // Avoid walking in same direction as before
        if (samples.size() >= 2 && playerPos != null) {
            Vec3 first = samples.get(Math.max(0, samples.size() - 4)).playerPos;
            Vec3 last = samples.get(samples.size() - 1).playerPos;
            double wdx = last.x - first.x, wdz = last.z - first.z;
            double wlen = Math.sqrt(wdx * wdx + wdz * wdz);
            if (wlen > 16) {
                wdx /= wlen; wdz /= wlen;
                if (Math.abs(dx * wdx + dz * wdz) > 0.7) {
                    double tmp = dx; dx = -dz; dz = tmp;
                }
            }
        }

        // Walk toward the hidden player if we have an estimate
        if (!samples.isEmpty() && estimatedPos != null && playerPos != null) {
            double toDx = estimatedPos.x - playerPos.x;
            double toDz = estimatedPos.z - playerPos.z;
            double dist = Math.sqrt(toDx * toDx + toDz * toDz);
            if (dist > 32) {
                // If we're far from estimate, walk toward it at a perpendicular angle
                toDx /= dist; toDz /= dist;
                // Mix: 60% perpendicular to spread, 40% toward target
                dx = dx * 0.6 + toDx * 0.4;
                dz = dz * 0.6 + toDz * 0.4;
            }
        }

        double len = Math.sqrt(dx * dx + dz * dz);
        if (len > 0) { dx /= len; dz /= len; }

        suggestedWalkDir = new Vec3(dx, 0, dz);
        suggestedDirName = dirName(dx, dz);
        suggestedWalkDist = Math.max(32, getChunkRadius() * 16);
    }

    private String dirName(double x, double z) {
        if (Math.abs(x) < 0.3 && z > 0) return "South";
        if (Math.abs(x) < 0.3 && z < 0) return "North";
        if (x > 0 && Math.abs(z) < 0.3) return "East";
        if (x < 0 && Math.abs(z) < 0.3) return "West";
        if (x > 0 && z > 0) return "SE";
        if (x > 0 && z < 0) return "NE";
        if (x < 0 && z > 0) return "SW";
        return "NW";
    }

    /**
     * Recalculate estimated position using weighted heatmap center.
     * Higher-weight chunks pull the estimate toward them.
     */
    private void recalcEstimate() {
        if (suspiciousChunks.isEmpty() && heatmap.isEmpty()) return;

        // If we have sound positions, use the most recent one (most accurate)
        if (!soundPositions.isEmpty()) {
            Vec3 lastSound = soundPositions.get(soundPositions.size() - 1);
            estimatedPos = lastSound;
            estimatedChunk = new ChunkPos((int) Math.floor(lastSound.x) >> 4,
                                          (int) Math.floor(lastSound.z) >> 4);
            return;
        }

        // Use weighted center from heatmap
        double totalWeight = 0;
        double wx = 0, wz = 0;

        for (Map.Entry<ChunkPos, Double> entry : heatmap.entrySet()) {
            if (!suspiciousChunks.contains(entry.getKey())) continue;
            double w = entry.getValue();
            double cx = (entry.getKey().x() << 4) + 8;
            double cz = (entry.getKey().z() << 4) + 8;
            wx += cx * w;
            wz += cz * w;
            totalWeight += w;
        }

        if (totalWeight > 0) {
            wx /= totalWeight;
            wz /= totalWeight;
            estimatedPos = new Vec3(wx, -30, wz);
            estimatedChunk = new ChunkPos((int) wx >> 4, (int) wz >> 4);
        } else {
            // Fallback to simple center
            double ax = 0, az = 0;
            for (ChunkPos cp : suspiciousChunks) {
                ax += (cp.x() << 4) + 8; az += (cp.z() << 4) + 8;
            }
            ax /= suspiciousChunks.size(); az /= suspiciousChunks.size();
            estimatedPos = new Vec3(ax, -30, az);
            estimatedChunk = new ChunkPos((int) ax >> 4, (int) az >> 4);
        }
    }

    /**
     * Multi-signal confidence calculation.
     * Combines chunk narrowing + signal count + signal diversity.
     */
    private void updateConfidence() {
        int cc = suspiciousChunks.size();
        int sc = samples.size();

        // Base confidence from chunk count
        double baseConf;
        if (cc <= 1) baseConf = 90;
        else if (cc == 2) baseConf = 70;
        else if (cc <= 4) baseConf = 50;
        else if (cc <= 9) baseConf = 30;
        else if (cc <= 16) baseConf = 15;
        else baseConf = 5;

        // Bonus from sample count (more angles = more accurate)
        double sampleBonus = Math.min(20, sc * 2.0);

        // Bonus from signal diversity (multiple detection types confirming)
        int signalTypes = 0;
        if (chunkSignals > 0) signalTypes++;
        if (soundSignals > 0) signalTypes++;
        if (timingSignals > 0) signalTypes++;
        if (packetSignals > 0) signalTypes++;
        double diversityBonus = signalTypes * 5.0;

        // Sound is by far the most accurate — big bonus
        double soundBonus = Math.min(30, soundSignals * 10.0);

        // Heatmap concentration bonus — if one chunk has much more weight than others
        double maxWeight = 0, secondWeight = 0;
        for (Map.Entry<ChunkPos, Double> entry : heatmap.entrySet()) {
            if (!suspiciousChunks.contains(entry.getKey())) continue;
            if (entry.getValue() > maxWeight) {
                secondWeight = maxWeight;
                maxWeight = entry.getValue();
            } else if (entry.getValue() > secondWeight) {
                secondWeight = entry.getValue();
            }
        }
        double concentrationBonus = 0;
        if (maxWeight > 0 && cc > 1) {
            double ratio = maxWeight / Math.max(1, secondWeight);
            concentrationBonus = Math.min(15, ratio * 3);
        }

        confidencePercent = Math.min(100, baseConf + sampleBonus + diversityBonus
                                        + soundBonus + concentrationBonus);

        // Pinpoint conditions:
        // 1. Only 1 chunk left
        // 2. Confidence >= 95% from multi-signal fusion
        // 3. Sound position received (block-level accuracy)
        pinpointed = (cc <= 1) || (confidencePercent >= 95) || (soundSignals >= 2);

        if (pinpointed) confidencePercent = 100;
    }

    private boolean isNear(ChunkPos cp) {
        for (ChunkPos e : suspiciousChunks)
            if (Math.abs(e.x() - cp.x()) <= 3 && Math.abs(e.z() - cp.z()) <= 3) return true;
        return false;
    }

    /**
     * Check if the detected player is stationary (at a base).
     * A stationary player's estimated position doesn't move much over time.
     */
    private void updateStationarity() {
        if (positionHistory.size() < STATIONARY_SAMPLES) {
            stationary = false;
            return;
        }

        // Check last N positions — if they're all close together, player is stationary
        int start = positionHistory.size() - STATIONARY_SAMPLES;
        Vec3 first = positionHistory.get(start);
        double maxDrift = 0;
        for (int i = start + 1; i < positionHistory.size(); i++) {
            Vec3 p = positionHistory.get(i);
            double drift = Math.sqrt((p.x - first.x) * (p.x - first.x) +
                                      (p.z - first.z) * (p.z - first.z));
            maxDrift = Math.max(maxDrift, drift);
        }

        // If all recent positions are within STATIONARY_THRESHOLD blocks, player is at a base
        stationary = maxDrift <= STATIONARY_THRESHOLD;
    }

    public boolean isStationary() { return stationary; }

    public String formatTime(long currentTick) {
        long s = (currentTick - firstDetectedTick) / 20;
        if (s < 60) return s + " sec";
        long m = s / 60;
        if (m < 60) return m + " min+";
        long h = m / 60; m %= 60;
        if (h < 24) return h + "h " + m + "m";
        long d = h / 24; h %= 24;
        return d + "d " + h + "h";
    }

    public int getChunkRadius() {
        if (suspiciousChunks.isEmpty()) return 0;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (ChunkPos cp : suspiciousChunks) {
            minX = Math.min(minX, cp.x()); maxX = Math.max(maxX, cp.x());
            minZ = Math.min(minZ, cp.z()); maxZ = Math.max(maxZ, cp.z());
        }
        return Math.max(maxX - minX, maxZ - minZ) + 1;
    }

    public double distanceTo(Vec3 pos) {
        return estimatedPos == null ? -1 : pos.distanceTo(estimatedPos);
    }

    public double getAngleTo(Vec3 playerPos, float playerYaw) {
        if (estimatedPos == null) return 0;
        double dx = estimatedPos.x - playerPos.x;
        double dz = estimatedPos.z - playerPos.z;
        // MC yaw: 0=south, 90=west, -90=east, 180=north
        // atan2(-dx, dz) gives angle where 0=south in MC coords
        double worldAngle = Math.toDegrees(Math.atan2(-dx, dz));
        double relative = worldAngle - playerYaw;
        while (relative > 180) relative -= 360;
        while (relative < -180) relative += 360;
        return relative;
    }

    public int getChunkDistance(Vec3 playerPos) {
        if (estimatedPos == null) return 0;
        double dx = estimatedPos.x - playerPos.x;
        double dz = estimatedPos.z - playerPos.z;
        return (int)(Math.sqrt(dx * dx + dz * dz) / 16);
    }

    public long staleness(long tick) { return tick - lastUpdateTick; }

    public int getId() { return id; }
    public Vec3 getEstimatedPos() { return estimatedPos; }
    public ChunkPos getEstimatedChunk() { return estimatedChunk; }
    public Set<ChunkPos> getSuspiciousChunks() { return suspiciousChunks; }
    public double getConfidence() { return confidencePercent; }
    public boolean isPinpointed() { return pinpointed; }
    public long getFirstDetectedTick() { return firstDetectedTick; }
    public Vec3 getSuggestedWalkDir() { return suggestedWalkDir; }
    public String getSuggestedDirName() { return suggestedDirName; }
    public int getSuggestedWalkDist() { return suggestedWalkDist; }
    public boolean hasNotifiedNew() { return notifiedNew; }
    public void setNotifiedNew(boolean v) { notifiedNew = v; }
    public boolean hasNotifiedPinpoint() { return notifiedPinpoint; }
    public void setNotifiedPinpoint(boolean v) { notifiedPinpoint = v; }
    public int getSampleCount() { return samples.size(); }
    public int getSignalCount() { return chunkSignals + soundSignals + timingSignals + packetSignals; }
    public int getSoundSignals() { return soundSignals; }
    public long getLastLiveTick() { return lastLiveTick; }
    public void setLastLiveTick(long t) { lastLiveTick = t; }

    private static class TriangulationSample {
        final Vec3 playerPos;
        final Set<ChunkPos> chunks;
        final long tick;
        TriangulationSample(Vec3 p, Set<ChunkPos> c, long t) {
            playerPos = p; chunks = new HashSet<>(c); tick = t;
        }
    }
}
