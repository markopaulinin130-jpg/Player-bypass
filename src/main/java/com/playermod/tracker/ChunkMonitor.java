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
 * ULTRA-STRICT anti-fake filtering to prevent false positives.
 */
public class ChunkMonitor {

    private final ConcurrentHashMap<ChunkPos, Long> suspiciousChunks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkPos, Long> allLoadedChunks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkPos, ChunkRecord> chunkRecords = new ConcurrentHashMap<>();
    private final LinkedList<Long> recentSuspiciousLoadTimes = new LinkedList<>();
    private long lastBurstTick = 0;

    private int learnedViewDist = -1;
    private int maxObservedDist = 0;
    private long learningUntilTick = -1;

    private int debugTotalLoaded = 0;
    private int debugSuspiciousCount = 0;
    private int debugFakeFiltered = 0;
    private int debugConfirmedReal = 0;

    // Strict thresholds — only detect REAL players with bases
    private static final int BURST_THRESHOLD = 3;           // 3+ suspicious in 10 ticks = burst (RTP)
    private static final int BURST_WINDOW_TICKS = 10;
    private static final int BURST_COOLDOWN_TICKS = 100;    // 5 sec cooldown after burst
    private static final int MIN_PERSIST_TICKS = 400;       // 20 sec minimum — real base = chunk stays loaded LONG
    private static final int CONFIRM_DELAY_TICKS = 100;     // 5 sec before chunk counts as suspicious
    private static final int MOVEMENT_CHECK_TICKS = 200;
    private static final int MAX_STALE_TICKS = 6000;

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

        if (dx > viewDist || dz > viewDist) {
            // Burst detection
            recentSuspiciousLoadTimes.add(tick);
            while (!recentSuspiciousLoadTimes.isEmpty() &&
                   tick - recentSuspiciousLoadTimes.peek() > BURST_WINDOW_TICKS) {
                recentSuspiciousLoadTimes.poll();
            }

            // BURST: multiple suspicious chunks at once = fake RTP
            if (recentSuspiciousLoadTimes.size() >= BURST_THRESHOLD) {
                lastBurstTick = tick;
                debugFakeFiltered++;
                chunkRecords.put(cp, new ChunkRecord(tick, true, false));
                return;
            }

            // Cooldown after burst — anything loading soon after is also fake
            if (tick - lastBurstTick < BURST_COOLDOWN_TICKS) {
                debugFakeFiltered++;
                chunkRecords.put(cp, new ChunkRecord(tick, true, false));
                return;
            }

            // Record as PENDING — not suspicious yet, needs to persist
            chunkRecords.put(cp, new ChunkRecord(tick, false, false));
            // DON'T add to suspiciousChunks yet — wait for confirmation
        }
    }

    private void onChunkUnload(ClientLevel world, LevelChunk chunk) {
        ChunkPos cp = chunk.getPos();
        long tick = world.getGameTime();
        allLoadedChunks.remove(cp);
        debugTotalLoaded = allLoadedChunks.size();

        ChunkRecord rec = chunkRecords.get(cp);
        if (rec != null) {
            long lifetime = tick - rec.loadTick;
            if (lifetime < MIN_PERSIST_TICKS) {
                // Short-lived = fake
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
     * Called each tick to promote pending chunks to suspicious after CONFIRM_DELAY.
     * Only chunks that have been loaded for 3+ seconds get counted.
     */
    public void tickConfirmation(long currentTick) {
        for (Map.Entry<ChunkPos, ChunkRecord> entry : chunkRecords.entrySet()) {
            ChunkRecord rec = entry.getValue();
            if (rec.markedFake) continue;
            if (rec.promoted) continue;

            long age = currentTick - rec.loadTick;
            if (age >= CONFIRM_DELAY_TICKS) {
                // Check it's still loaded
                if (allLoadedChunks.containsKey(entry.getKey())) {
                    suspiciousChunks.put(entry.getKey(), rec.loadTick);
                    rec.promoted = true;
                    debugSuspiciousCount = suspiciousChunks.size();
                } else {
                    // Was unloaded before confirmation — fake
                    rec.markedFake = true;
                    debugFakeFiltered++;
                }
            }
        }
    }

    public Set<ChunkPos> scanLoadedChunks(Minecraft mc) {
        if (mc.level == null || mc.player == null) return Collections.emptySet();

        Set<ChunkPos> suspicious = new HashSet<>();
        ChunkPos playerChunk = mc.player.chunkPosition();
        int viewDist = getEffectiveViewDist(mc);
        int scanR = Math.min(viewDist + 12, 12); // Max 12 chunks away

        for (int cx = playerChunk.x() - scanR; cx <= playerChunk.x() + scanR; cx++) {
            for (int cz = playerChunk.z() - scanR; cz <= playerChunk.z() + scanR; cz++) {
                int dx = Math.abs(cx - playerChunk.x());
                int dz = Math.abs(cz - playerChunk.z());
                if (dx <= viewDist && dz <= viewDist) continue;

                try {
                    if (mc.level.getChunkSource().hasChunk(cx, cz)) {
                        ChunkPos cp = new ChunkPos(cx, cz);
                        ChunkRecord rec = chunkRecords.get(cp);
                        if (rec != null && rec.markedFake) continue;
                        // Only count if promoted (confirmed persistent)
                        if (rec != null && rec.promoted) {
                            suspicious.add(cp);
                        }
                    }
                } catch (Exception ignored) {}
            }
        }

        debugSuspiciousCount = suspiciousChunks.size();
        return suspicious;
    }

    public void analyzeMovement(long currentTick) {
        int movingClusters = 0;

        for (Map.Entry<ChunkPos, ChunkRecord> entry : chunkRecords.entrySet()) {
            ChunkRecord rec = entry.getValue();
            if (rec.markedFake || currentTick - rec.loadTick < MOVEMENT_CHECK_TICKS) continue;

            ChunkPos cp = entry.getKey();
            for (Map.Entry<ChunkPos, ChunkRecord> other : chunkRecords.entrySet()) {
                if (other.getKey().equals(cp)) continue;
                ChunkRecord otherRec = other.getValue();
                if (otherRec.markedFake) continue;

                int dx = Math.abs(cp.x() - other.getKey().x());
                int dz = Math.abs(cp.z() - other.getKey().z());
                if (dx <= 3 && dz <= 3 && otherRec.loadTick > rec.loadTick) {
                    rec.confirmedReal = true;
                    movingClusters++;
                    break;
                }
            }
        }

        debugConfirmedReal = movingClusters;
    }

    public void confirmChunkReal(ChunkPos cp) {
        ChunkRecord rec = chunkRecords.get(cp);
        if (rec != null) {
            rec.confirmedReal = true;
            rec.markedFake = false;
            rec.promoted = true;
            if (!suspiciousChunks.containsKey(cp)) {
                suspiciousChunks.put(cp, rec.loadTick);
                debugSuspiciousCount = suspiciousChunks.size();
            }
        }
    }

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
        lastBurstTick = 0;
        debugTotalLoaded = 0;
        debugSuspiciousCount = 0;
        debugFakeFiltered = 0;
        debugConfirmedReal = 0;
    }

    public long getChunkAge(ChunkPos cp, long currentTick) {
        Long loadTime = suspiciousChunks.get(cp);
        if (loadTime != null) return currentTick - loadTime;
        ChunkRecord rec = chunkRecords.get(cp);
        if (rec != null) return currentTick - rec.loadTick;
        return 0;
    }

    public int getDebugTotalLoaded() { return debugTotalLoaded; }
    public int getDebugSuspiciousCount() { return debugSuspiciousCount; }
    public int getLearnedViewDist() { return learnedViewDist; }
    public int getDebugFakeFiltered() { return debugFakeFiltered; }
    public int getDebugConfirmedReal() { return debugConfirmedReal; }

    private static class ChunkRecord {
        final long loadTick;
        boolean markedFake;
        boolean confirmedReal;
        boolean promoted; // passed confirmation delay

        ChunkRecord(long loadTick, boolean markedFake, boolean confirmedReal) {
            this.loadTick = loadTick;
            this.markedFake = markedFake;
            this.confirmedReal = confirmedReal;
            this.promoted = false;
        }
    }
}
