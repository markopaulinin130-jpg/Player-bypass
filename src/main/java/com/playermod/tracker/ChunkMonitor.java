package com.playermod.tracker;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Monitors chunk load/unload events to detect hidden players.
 *
 * ANTI-FAKE SYSTEM:
 * DonutSMP sends fake "decoy" chunks on RTP to fool player bypass mods.
 * We distinguish real from fake by:
 * 1. BURST DETECTION: Fake chunks arrive in large bursts (5+ at once) during RTP.
 *    Real hidden player chunks trickle in 1-3 at a time as the player moves.
 * 2. PERSISTENCE: Real player chunks stay loaded as long as the player is there.
 *    Fake decoy chunks disappear quickly (within seconds).
 * 3. MOVEMENT: Real player chunks shift position gradually as the player moves/mines.
 *    Fake chunks are static — they appear and vanish, never move.
 * 4. CORRELATION: Real player chunks correlate with sound/timing signals.
 *    Fake chunks have zero correlation with other detection methods.
 */
public class ChunkMonitor {

    private final ConcurrentHashMap<ChunkPos, Long> suspiciousChunks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkPos, Long> allLoadedChunks = new ConcurrentHashMap<>();

    // Anti-fake tracking
    private final ConcurrentHashMap<ChunkPos, ChunkRecord> chunkRecords = new ConcurrentHashMap<>();
    private final LinkedList<Long> recentSuspiciousLoadTimes = new LinkedList<>();
    private int burstCount = 0;
    private long lastBurstTick = 0;

    // View distance learning
    private int learnedViewDist = -1;
    private int maxObservedDist = 0;
    private long learningUntilTick = -1;

    // Debug counters
    private int debugTotalLoaded = 0;
    private int debugSuspiciousCount = 0;
    private int debugFakeFiltered = 0;
    private int debugConfirmedReal = 0;

    // Thresholds
    private static final int BURST_THRESHOLD = 4;       // 4+ suspicious chunks in 10 ticks = burst (fake)
    private static final int BURST_WINDOW_TICKS = 10;    // Window for burst detection
    private static final int MIN_PERSIST_TICKS = 100;    // Real chunks persist at least 5 sec (100 ticks)
    private static final int MOVEMENT_CHECK_TICKS = 200; // Check for movement pattern after 10 sec
    private static final int MAX_STALE_TICKS = 6000;     // Remove old records after 5 min

    public void init() {
        ClientChunkEvents.CHUNK_LOAD.register(this::onChunkLoad);
        ClientChunkEvents.CHUNK_UNLOAD.register(this::onChunkUnload);
    }

    private void onChunkLoad(ClientLevel world, LevelChunk chunk) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        ChunkPos cp = chunk.getPos();
        long tick = world.getGameTime();
        allLoadedChunks.put(cp, tick);
        debugTotalLoaded = allLoadedChunks.size();

        if (learningUntilTick == -1) {
            learningUntilTick = tick + 200;
        }

        ChunkPos playerChunk = mc.player.chunkPosition();
        int dx = Math.abs(cp.x() - playerChunk.x());
        int dz = Math.abs(cp.z() - playerChunk.z());
        int chebDist = Math.max(dx, dz);

        if (tick < learningUntilTick) {
            maxObservedDist = Math.max(maxObservedDist, chebDist);
            return;
        }

        if (learnedViewDist == -1) {
            learnedViewDist = maxObservedDist + 1;
        }

        int viewDist = getEffectiveViewDist(mc);

        // Chunk is outside our view distance = potentially suspicious
        if (dx > viewDist || dz > viewDist) {
            // Track load time for burst detection
            recentSuspiciousLoadTimes.add(tick);
            while (!recentSuspiciousLoadTimes.isEmpty() &&
                   tick - recentSuspiciousLoadTimes.peek() > BURST_WINDOW_TICKS) {
                recentSuspiciousLoadTimes.poll();
            }

            // BURST DETECTION: If many suspicious chunks load at once, it's likely fake
            if (recentSuspiciousLoadTimes.size() >= BURST_THRESHOLD) {
                burstCount++;
                lastBurstTick = tick;
                debugFakeFiltered++;
                // Mark as potentially fake but still record for later analysis
                chunkRecords.put(cp, new ChunkRecord(tick, true, false));
                return; // Don't add to suspicious yet
            }

            // If we just had a burst, chunks loading right after are likely also fake
            if (tick - lastBurstTick < 40) { // 2 seconds after burst
                debugFakeFiltered++;
                chunkRecords.put(cp, new ChunkRecord(tick, true, false));
                return;
            }

            // Looks like a real suspicious chunk — record and track
            suspiciousChunks.put(cp, tick);
            chunkRecords.put(cp, new ChunkRecord(tick, false, false));
            debugSuspiciousCount = suspiciousChunks.size();
        }
    }

    private void onChunkUnload(ClientLevel world, LevelChunk chunk) {
        ChunkPos cp = chunk.getPos();
        long tick = world.getGameTime();
        allLoadedChunks.remove(cp);
        debugTotalLoaded = allLoadedChunks.size();

        // Check if this was a short-lived chunk (likely fake)
        ChunkRecord rec = chunkRecords.get(cp);
        if (rec != null) {
            long lifetime = tick - rec.loadTick;
            if (lifetime < MIN_PERSIST_TICKS) {
                // Short-lived = fake decoy, remove from suspicious
                suspiciousChunks.remove(cp);
                rec.markedFake = true;
                debugFakeFiltered++;
                debugSuspiciousCount = suspiciousChunks.size();
            }
        }
    }

    private int getEffectiveViewDist(Minecraft mc) {
        int clientDist = mc.options.renderDistance().get();
        if (learnedViewDist > 0) {
            return Math.min(clientDist, learnedViewDist);
        }
        return clientDist + 1;
    }

    /**
     * Full scan of loaded chunks, also with fake detection.
     */
    public Set<ChunkPos> scanLoadedChunks(Minecraft mc) {
        if (mc.level == null || mc.player == null) return Collections.emptySet();

        Set<ChunkPos> suspicious = new HashSet<>();
        ChunkPos playerChunk = mc.player.chunkPosition();
        int viewDist = getEffectiveViewDist(mc);
        int scanR = viewDist + 16;

        for (int cx = playerChunk.x() - scanR; cx <= playerChunk.x() + scanR; cx++) {
            for (int cz = playerChunk.z() - scanR; cz <= playerChunk.z() + scanR; cz++) {
                int dx = Math.abs(cx - playerChunk.x());
                int dz = Math.abs(cz - playerChunk.z());

                if (dx <= viewDist && dz <= viewDist) continue;

                try {
                    if (mc.level.getChunkSource().hasChunk(cx, cz)) {
                        ChunkPos cp = new ChunkPos(cx, cz);

                        // Check if this chunk has been flagged as fake
                        ChunkRecord rec = chunkRecords.get(cp);
                        if (rec != null && rec.markedFake) continue;

                        suspicious.add(cp);
                        if (!suspiciousChunks.containsKey(cp)) {
                            suspiciousChunks.put(cp, mc.level.getGameTime());
                        }
                    }
                } catch (Exception ignored) {}
            }
        }

        debugSuspiciousCount = suspiciousChunks.size();
        return suspicious;
    }

    /**
     * Analyze chunks for movement patterns.
     * Real players cause chunks to shift over time; fake ones are static.
     * Call this periodically (every ~200 ticks).
     */
    public void analyzeMovement(long currentTick) {
        // Count how many confirmed-real chunks have nearby neighbors that loaded later
        // This indicates a moving player (new chunks load as old ones are left behind)
        int movingClusters = 0;

        for (Map.Entry<ChunkPos, ChunkRecord> entry : chunkRecords.entrySet()) {
            ChunkRecord rec = entry.getValue();
            if (rec.markedFake || currentTick - rec.loadTick < MOVEMENT_CHECK_TICKS) continue;

            ChunkPos cp = entry.getKey();
            // Check if newer suspicious chunks appeared near this one
            for (Map.Entry<ChunkPos, ChunkRecord> other : chunkRecords.entrySet()) {
                if (other.getKey().equals(cp)) continue;
                ChunkRecord otherRec = other.getValue();
                if (otherRec.markedFake) continue;

                int dx = Math.abs(cp.x() - other.getKey().x());
                int dz = Math.abs(cp.z() - other.getKey().z());
                // Adjacent chunk loaded later = movement
                if (dx <= 3 && dz <= 3 && otherRec.loadTick > rec.loadTick) {
                    rec.confirmedReal = true;
                    movingClusters++;
                    break;
                }
            }
        }

        debugConfirmedReal = movingClusters;
    }

    /**
     * Confirm a chunk as real based on correlation with other detection methods.
     * Called by PlayerTracker when sound/timing also points to this area.
     */
    public void confirmChunkReal(ChunkPos cp) {
        ChunkRecord rec = chunkRecords.get(cp);
        if (rec != null) {
            rec.confirmedReal = true;
            rec.markedFake = false;
            // Re-add to suspicious if it was filtered
            if (!suspiciousChunks.containsKey(cp)) {
                suspiciousChunks.put(cp, rec.loadTick);
                debugSuspiciousCount = suspiciousChunks.size();
            }
        }
    }

    /**
     * Check if a position correlates with any suspicious chunk.
     * Used for cross-referencing sound/timing detections.
     */
    public boolean hasChunkNear(double x, double z, int radius) {
        int chunkX = (int) Math.floor(x) >> 4;
        int chunkZ = (int) Math.floor(z) >> 4;

        for (ChunkPos cp : suspiciousChunks.keySet()) {
            if (Math.abs(cp.x() - chunkX) <= radius && Math.abs(cp.z() - chunkZ) <= radius) {
                return true;
            }
        }
        return false;
    }

    public void cleanup(long currentTick) {
        suspiciousChunks.entrySet().removeIf(e -> currentTick - e.getValue() > MAX_STALE_TICKS);
        chunkRecords.entrySet().removeIf(e -> currentTick - e.getValue().loadTick > MAX_STALE_TICKS);
        debugSuspiciousCount = suspiciousChunks.size();
    }

    public Set<ChunkPos> getSuspiciousChunks() {
        return new HashSet<>(suspiciousChunks.keySet());
    }

    /**
     * Get only chunks confirmed as real by persistence + movement + correlation.
     */
    public Set<ChunkPos> getConfirmedRealChunks() {
        Set<ChunkPos> real = new HashSet<>();
        for (Map.Entry<ChunkPos, ChunkRecord> entry : chunkRecords.entrySet()) {
            if (entry.getValue().confirmedReal && !entry.getValue().markedFake) {
                real.add(entry.getKey());
            }
        }
        return real;
    }

    public void reset() {
        suspiciousChunks.clear();
        allLoadedChunks.clear();
        chunkRecords.clear();
        recentSuspiciousLoadTimes.clear();
        learnedViewDist = -1;
        maxObservedDist = 0;
        learningUntilTick = -1;
        burstCount = 0;
        lastBurstTick = 0;
        debugTotalLoaded = 0;
        debugSuspiciousCount = 0;
        debugFakeFiltered = 0;
        debugConfirmedReal = 0;
    }

    public int getDebugTotalLoaded() { return debugTotalLoaded; }
    public int getDebugSuspiciousCount() { return debugSuspiciousCount; }
    public int getLearnedViewDist() { return learnedViewDist; }
    public int getDebugFakeFiltered() { return debugFakeFiltered; }
    public int getDebugConfirmedReal() { return debugConfirmedReal; }

    /**
     * Internal record for tracking chunk lifecycle.
     */
    private static class ChunkRecord {
        final long loadTick;
        boolean markedFake;
        boolean confirmedReal;

        ChunkRecord(long loadTick, boolean markedFake, boolean confirmedReal) {
            this.loadTick = loadTick;
            this.markedFake = markedFake;
            this.confirmedReal = confirmedReal;
        }
    }
}
