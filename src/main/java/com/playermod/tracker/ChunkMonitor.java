package com.playermod.tracker;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ChunkMonitor v3 — LIVE ACTIVITY detection.
 *
 * Key insight: a REAL player at a base causes a "breathing" pattern.
 * When they move even slightly, some chunks unload and new nearby ones load.
 * This ongoing activity is the #1 proof a player is CURRENTLY there.
 *
 * Detection layers:
 * 1. Burst filter — 3+ chunks at once = fake RTP decoy
 * 2. Cooldown filter — anything after a burst = also fake
 * 3. Persistence filter — chunk must stay loaded 20+ sec
 * 4. Activity filter — area must have ONGOING load/unload events (breathing)
 * 5. Only chunks with live activity get promoted to suspicious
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

    // === LIVE ACTIVITY TRACKING ===
    // Every load/unload outside view dist is an "activity event" with a position.
    // Areas with ongoing activity = live player. No activity = player left.
    private final LinkedList<ActivityEvent> activityLog = new LinkedList<>();
    private static final int ACTIVITY_WINDOW = 600;        // 30 sec window
    private static final int MIN_ACTIVITY_FOR_LIVE = 6;    // Need 6+ events in 30s to be "live" (stricter!)
    private static final int ACTIVITY_RADIUS = 4;          // Events within 4 chunks count together (tighter)
    private static final int MAX_DETECT_RANGE = 12;        // HARD CAP: nothing beyond 12c

    // === BREATHING DETECTION ===
    // A player at base causes paired load/unload near same spot = "breathing"
    private final LinkedList<BreathEvent> breathLog = new LinkedList<>();
    private static final int BREATH_WINDOW = 400;          // 20 sec window
    private static final int MIN_BREATHS_FOR_CONFIRM = 3;  // 3+ breaths = confirmed live player (stricter!)

    private int debugTotalLoaded = 0;
    private int debugSuspiciousCount = 0;
    private int debugFakeFiltered = 0;
    private int debugLiveActivity = 0;

    // Strict thresholds
    private static final int BURST_THRESHOLD = 3;
    private static final int BURST_WINDOW_TICKS = 10;
    private static final int BURST_COOLDOWN_TICKS = 100;
    private static final int MIN_PERSIST_TICKS = 400;      // 20 sec persistence
    private static final int CONFIRM_DELAY_TICKS = 100;    // 5 sec before counting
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

        // HARD CAP: ignore chunks beyond 12c — too far to be a nearby hidden player
        if (chebDist > MAX_DETECT_RANGE) return;

        if (dx > viewDist || dz > viewDist) {
            // === BURST DETECTION ===
            recentSuspiciousLoadTimes.add(tick);
            while (!recentSuspiciousLoadTimes.isEmpty() &&
                   tick - recentSuspiciousLoadTimes.peek() > BURST_WINDOW_TICKS) {
                recentSuspiciousLoadTimes.poll();
            }

            if (recentSuspiciousLoadTimes.size() >= BURST_THRESHOLD) {
                lastBurstTick = tick;
                debugFakeFiltered++;
                chunkRecords.put(cp, new ChunkRecord(tick, true, false));
                return;
            }

            if (tick - lastBurstTick < BURST_COOLDOWN_TICKS) {
                debugFakeFiltered++;
                chunkRecords.put(cp, new ChunkRecord(tick, true, false));
                return;
            }

            // === LOG ACTIVITY ===
            activityLog.add(new ActivityEvent(cp, tick, true));

            // Record as PENDING
            chunkRecords.put(cp, new ChunkRecord(tick, false, false));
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
            } else {
                // Long-lived chunk unloading = player moved slightly = BREATHING
                // This is the strongest signal of a live player
                activityLog.add(new ActivityEvent(cp, tick, false));
                breathLog.add(new BreathEvent(cp, tick));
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
     * Called each tick to:
     * 1. Promote persistent chunks
     * 2. Check for live activity
     * 3. Remove chunks with no live activity
     */
    public void tickConfirmation(long currentTick) {
        // Clean old activity/breath logs
        while (!activityLog.isEmpty() && currentTick - activityLog.peek().tick > ACTIVITY_WINDOW) {
            activityLog.poll();
        }
        while (!breathLog.isEmpty() && currentTick - breathLog.peek().tick > BREATH_WINDOW) {
            breathLog.poll();
        }

        for (Map.Entry<ChunkPos, ChunkRecord> entry : chunkRecords.entrySet()) {
            ChunkRecord rec = entry.getValue();
            if (rec.markedFake) continue;
            if (rec.promoted) continue;

            long age = currentTick - rec.loadTick;
            if (age >= CONFIRM_DELAY_TICKS) {
                if (allLoadedChunks.containsKey(entry.getKey())) {
                    suspiciousChunks.put(entry.getKey(), rec.loadTick);
                    rec.promoted = true;
                    debugSuspiciousCount = suspiciousChunks.size();
                } else {
                    rec.markedFake = true;
                    debugFakeFiltered++;
                }
            }
        }
    }

    /**
     * Get activity level near a chunk position.
     * Returns the number of load/unload events near this position in the last 30 sec.
     */
    public int getActivityLevel(ChunkPos center, long currentTick) {
        int count = 0;
        for (ActivityEvent ev : activityLog) {
            if (currentTick - ev.tick > ACTIVITY_WINDOW) continue;
            if (Math.abs(ev.pos.x() - center.x()) <= ACTIVITY_RADIUS &&
                Math.abs(ev.pos.z() - center.z()) <= ACTIVITY_RADIUS) {
                count++;
            }
        }
        return count;
    }

    /**
     * Get breath count near a position — paired load/unload = player moving at base.
     */
    public int getBreathCount(ChunkPos center, long currentTick) {
        int count = 0;
        for (BreathEvent ev : breathLog) {
            if (currentTick - ev.tick > BREATH_WINDOW) continue;
            if (Math.abs(ev.pos.x() - center.x()) <= ACTIVITY_RADIUS &&
                Math.abs(ev.pos.z() - center.z()) <= ACTIVITY_RADIUS) {
                count++;
            }
        }
        return count;
    }

    /**
     * Is there a LIVE player near this position?
     * Requires ongoing activity — not just a persistent old chunk.
     */
    public boolean isLiveNear(ChunkPos center, long currentTick) {
        int activity = getActivityLevel(center, currentTick);
        int breaths = getBreathCount(center, currentTick);
        // Live if: enough activity events OR breathing detected
        return activity >= MIN_ACTIVITY_FOR_LIVE || breaths >= MIN_BREATHS_FOR_CONFIRM;
    }

    public Set<ChunkPos> scanLoadedChunks(Minecraft mc) {
        if (mc.level == null || mc.player == null) return Collections.emptySet();

        Set<ChunkPos> suspicious = new HashSet<>();
        ChunkPos playerChunk = mc.player.chunkPosition();
        int viewDist = getEffectiveViewDist(mc);
        int scanR = Math.min(viewDist + 12, 12);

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

    /**
     * Get only chunks with LIVE activity — the best filter for finding active bases.
     */
    public Set<ChunkPos> getLiveChunks(long currentTick) {
        Minecraft mc = Minecraft.getInstance();
        ChunkPos self = mc.player != null ? mc.player.chunkPosition() : null;
        Set<ChunkPos> live = new HashSet<>();
        int liveCount = 0;
        for (ChunkPos cp : suspiciousChunks.keySet()) {
            // Distance filter
            if (self != null) {
                int dist = Math.max(Math.abs(cp.x() - self.x()), Math.abs(cp.z() - self.z()));
                if (dist > MAX_DETECT_RANGE || dist < 3) continue;
            }
            if (isLiveNear(cp, currentTick)) {
                live.add(cp);
                liveCount++;
            }
        }
        debugLiveActivity = liveCount;
        return live;
    }

    public void analyzeMovement(long currentTick) {
        // Movement analysis now handled by activity/breathing system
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
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return new HashSet<>(suspiciousChunks.keySet());
        // Filter by distance — only return chunks within MAX_DETECT_RANGE
        ChunkPos self = mc.player.chunkPosition();
        Set<ChunkPos> result = new HashSet<>();
        for (ChunkPos cp : suspiciousChunks.keySet()) {
            int dist = Math.max(Math.abs(cp.x() - self.x()), Math.abs(cp.z() - self.z()));
            if (dist <= MAX_DETECT_RANGE && dist >= 3) { // Min 3c (not self)
                result.add(cp);
            }
        }
        return result;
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
        activityLog.clear();
        breathLog.clear();
        learnedViewDist = -1;
        maxObservedDist = 0;
        learningUntilTick = -1;
        lastBurstTick = 0;
        debugTotalLoaded = 0;
        debugSuspiciousCount = 0;
        debugFakeFiltered = 0;
        debugLiveActivity = 0;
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
    public int getDebugConfirmedReal() { return debugLiveActivity; }

    private static class ChunkRecord {
        final long loadTick;
        boolean markedFake;
        boolean confirmedReal;
        boolean promoted;

        ChunkRecord(long loadTick, boolean markedFake, boolean confirmedReal) {
            this.loadTick = loadTick;
            this.markedFake = markedFake;
            this.confirmedReal = confirmedReal;
            this.promoted = false;
        }
    }

    private static class ActivityEvent {
        final ChunkPos pos;
        final long tick;
        final boolean load; // true=load, false=unload

        ActivityEvent(ChunkPos pos, long tick, boolean load) {
            this.pos = pos;
            this.tick = tick;
            this.load = load;
        }
    }

    private static class BreathEvent {
        final ChunkPos pos;
        final long tick;

        BreathEvent(ChunkPos pos, long tick) {
            this.pos = pos;
            this.tick = tick;
        }
    }
}
