package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * MobIdBypass v1.0 — Entity ID Gap Analysis
 *
 * Every entity on the server gets a sequential network ID.
 * When you RTP, check the IDs of visible mobs:
 *   - If IDs have GAPS → entities exist in other chunks (near other players)
 *   - If IDs are VERY HIGH → many entities spawned on server (many players online loading chunks)
 *   - Track ID ranges across RTPs to find clusters of "missing" entities
 *
 * CANNOT BE PATCHED — entity IDs are required for the protocol to work.
 */
public class MobIdBypass {

    private static final MobIdBypass INSTANCE = new MobIdBypass();
    public static MobIdBypass getInstance() { return INSTANCE; }

    // Collected entity ID snapshots per RTP
    private final List<IdSnapshot> snapshots = new CopyOnWriteArrayList<>();
    private IdSnapshot currentSnapshot = null;

    // Global tracking
    private int highestIdSeen = 0;
    private int lowestIdSeen = Integer.MAX_VALUE;
    private int totalEntitiesSeen = 0;

    // Results
    private final List<IdAnomaly> anomalies = new CopyOnWriteArrayList<>();
    private int suspicionScore = 0;
    private String statusText = "Idle";

    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        currentSnapshot = new IdSnapshot();
        currentSnapshot.playerX = mc.player.getX();
        currentSnapshot.playerZ = mc.player.getZ();
        currentSnapshot.timestamp = System.currentTimeMillis();

        List<Integer> ids = new ArrayList<>();
        Map<Integer, String> idToType = new HashMap<>();
        Map<Integer, double[]> idToPos = new HashMap<>();

        for (Entity entity : mc.level.entitiesForRendering()) {
            int netId = entity.getId();
            ids.add(netId);

            String typeName;
            try {
                var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
                typeName = key != null ? key.getPath() : "unknown";
            } catch (Exception e) { typeName = "unknown"; }

            idToType.put(netId, typeName);
            idToPos.put(netId, new double[]{entity.getX(), entity.getY(), entity.getZ()});

            if (netId > highestIdSeen) highestIdSeen = netId;
            if (netId < lowestIdSeen) lowestIdSeen = netId;
            totalEntitiesSeen++;
        }

        if (ids.isEmpty()) {
            statusText = "No entities visible";
            return;
        }

        Collections.sort(ids);
        currentSnapshot.ids = ids;
        currentSnapshot.idToType = idToType;
        currentSnapshot.idToPos = idToPos;
        currentSnapshot.minId = ids.get(0);
        currentSnapshot.maxId = ids.get(ids.size() - 1);
        currentSnapshot.entityCount = ids.size();

        // Calculate gaps
        int totalGap = 0;
        int largestGap = 0;
        int gapCount = 0;

        for (int i = 1; i < ids.size(); i++) {
            int gap = ids.get(i) - ids.get(i - 1) - 1;
            if (gap > 0) {
                totalGap += gap;
                gapCount++;
                if (gap > largestGap) largestGap = gap;
            }
        }

        currentSnapshot.totalGap = totalGap;
        currentSnapshot.largestGap = largestGap;
        currentSnapshot.gapCount = gapCount;

        // ID range = max - min. If range >> entityCount, many entities exist elsewhere
        int range = currentSnapshot.maxId - currentSnapshot.minId + 1;
        double density = (double) currentSnapshot.entityCount / range;
        currentSnapshot.density = density;

        // Analyze for anomalies
        analyzeSnapshot(currentSnapshot);

        snapshots.add(currentSnapshot);
        if (snapshots.size() > 50) snapshots.remove(0);

        // Cross-RTP analysis
        if (snapshots.size() >= 2) {
            crossAnalyze();
        }

        updateStatus();
    }

    private void analyzeSnapshot(IdSnapshot snap) {
        anomalies.clear();
        suspicionScore = 0;

        // 1. ID density check — low density = many hidden entities
        if (snap.density < 0.3 && snap.entityCount > 5) {
            IdAnomaly a = new IdAnomaly();
            a.type = AnomalyType.LOW_DENSITY;
            a.score = (int) ((1.0 - snap.density) * 50);
            a.description = String.format("ID density %.1f%% — %d hidden entities estimated",
                snap.density * 100, snap.totalGap);
            anomalies.add(a);
            suspicionScore += a.score;
        }

        // 2. Large gap detection — single large gap = concentrated player area
        if (snap.largestGap > 20) {
            IdAnomaly a = new IdAnomaly();
            a.type = AnomalyType.LARGE_GAP;
            a.score = Math.min(40, snap.largestGap / 2);
            a.description = String.format("Gap of %d IDs — cluster of entities elsewhere", snap.largestGap);
            anomalies.add(a);
            suspicionScore += a.score;
        }

        // 3. High max ID — many entities loaded on server
        if (snap.maxId > 500) {
            IdAnomaly a = new IdAnomaly();
            a.type = AnomalyType.HIGH_MAX_ID;
            a.score = Math.min(30, snap.maxId / 100);
            a.description = String.format("Max entity ID: %d — heavy server activity", snap.maxId);
            anomalies.add(a);
            suspicionScore += a.score;
        }

        // 4. Multiple gap clusters — multiple players online
        if (snap.gapCount > 5) {
            IdAnomaly a = new IdAnomaly();
            a.type = AnomalyType.MULTI_GAP;
            a.score = Math.min(25, snap.gapCount * 3);
            a.description = String.format("%d ID gaps — %d+ player areas", snap.gapCount, snap.gapCount);
            anomalies.add(a);
            suspicionScore += a.score;
        }

        suspicionScore = Math.min(99, suspicionScore);
    }

    private void crossAnalyze() {
        // Compare current snapshot IDs to previous snapshots
        // If we see overlapping ID ranges across different positions,
        // those entities are persistent (player bases)
        if (snapshots.size() < 2) return;

        IdSnapshot prev = snapshots.get(snapshots.size() - 2);
        IdSnapshot curr = snapshots.get(snapshots.size() - 1);

        // Check for IDs that appear in both snapshots (persistent entities)
        Set<Integer> prevSet = new HashSet<>(prev.ids);
        Set<Integer> currSet = new HashSet<>(curr.ids);
        Set<Integer> overlap = new HashSet<>(prevSet);
        overlap.retainAll(currSet);

        if (!overlap.isEmpty() && overlap.size() < Math.min(prev.entityCount, curr.entityCount) / 2) {
            // Some persistent entities — likely near a base
            IdAnomaly a = new IdAnomaly();
            a.type = AnomalyType.PERSISTENT_IDS;
            a.score = Math.min(30, overlap.size() * 5);
            a.description = String.format("%d persistent entity IDs across RTPs", overlap.size());
            anomalies.add(a);
            suspicionScore = Math.min(99, suspicionScore + a.score);
        }

        // ID range shift — if min ID jumped significantly, server spawned many entities
        int minShift = Math.abs(curr.minId - prev.minId);
        if (minShift > 50) {
            IdAnomaly a = new IdAnomaly();
            a.type = AnomalyType.ID_SHIFT;
            a.score = Math.min(20, minShift / 10);
            a.description = String.format("ID range shifted by %d between RTPs", minShift);
            anomalies.add(a);
            suspicionScore = Math.min(99, suspicionScore + a.score);
        }
    }

    private void updateStatus() {
        if (currentSnapshot == null) {
            statusText = "No data";
            return;
        }
        statusText = String.format("IDs: %d-%d | %d entities | %d gaps | Score: %d%%",
            currentSnapshot.minId, currentSnapshot.maxId,
            currentSnapshot.entityCount, currentSnapshot.gapCount,
            suspicionScore);
    }

    public void resetAll() {
        snapshots.clear();
        anomalies.clear();
        currentSnapshot = null;
        highestIdSeen = 0;
        lowestIdSeen = Integer.MAX_VALUE;
        totalEntitiesSeen = 0;
        suspicionScore = 0;
        statusText = "Idle";
    }

    // ======= GETTERS =======
    public int getSuspicionScore() { return suspicionScore; }
    public String getStatusText() { return statusText; }
    public List<IdAnomaly> getAnomalies() { return anomalies; }
    public IdSnapshot getCurrentSnapshot() { return currentSnapshot; }
    public int getSnapshotCount() { return snapshots.size(); }
    public int getHighestIdSeen() { return highestIdSeen; }
    public int getTotalEntitiesSeen() { return totalEntitiesSeen; }

    // ======= DATA CLASSES =======

    public enum AnomalyType {
        LOW_DENSITY,    // Few entities visible relative to ID range
        LARGE_GAP,      // Big gap in sequential IDs
        HIGH_MAX_ID,    // Very high entity IDs = busy server
        MULTI_GAP,      // Many small gaps = many player areas
        PERSISTENT_IDS, // Same IDs seen across RTPs
        ID_SHIFT        // ID range shifted between RTPs
    }

    public static class IdSnapshot {
        public double playerX, playerZ;
        public long timestamp;
        public List<Integer> ids = new ArrayList<>();
        public Map<Integer, String> idToType = new HashMap<>();
        public Map<Integer, double[]> idToPos = new HashMap<>();
        public int minId, maxId;
        public int entityCount;
        public int totalGap;
        public int largestGap;
        public int gapCount;
        public double density; // entityCount / (maxId - minId + 1)
    }

    public static class IdAnomaly {
        public AnomalyType type;
        public int score;
        public String description;
    }
}
