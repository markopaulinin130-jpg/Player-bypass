package com.playermod.tracker;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Monitors chunk load/unload events to detect chunks loaded outside
 * the player's view distance — indicating another player is nearby.
 */
public class ChunkMonitor {

    private final ConcurrentHashMap<ChunkPos, Long> suspiciousChunks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkPos, Long> allLoadedChunks = new ConcurrentHashMap<>();
    private int learnedViewDist = -1;
    private int maxObservedDist = 0;
    private long learningUntilTick = -1;
    private int debugTotalLoaded = 0;
    private int debugSuspiciousCount = 0;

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

        // Start learning period: first 200 ticks (10 sec), learn actual view distance
        if (learningUntilTick == -1) {
            learningUntilTick = tick + 200;
        }

        ChunkPos playerChunk = mc.player.chunkPosition();
        int dx = Math.abs(cp.x() - playerChunk.x());
        int dz = Math.abs(cp.z() - playerChunk.z());
        int chebDist = Math.max(dx, dz);

        // During learning, track max distance to learn actual server view distance
        if (tick < learningUntilTick) {
            maxObservedDist = Math.max(maxObservedDist, chebDist);
            return;
        }

        // After learning, use the learned distance
        if (learnedViewDist == -1) {
            learnedViewDist = maxObservedDist + 1; // +1 margin
        }

        int viewDist = getEffectiveViewDist(mc);

        // Chunk is outside our view distance = suspicious!
        if (dx > viewDist || dz > viewDist) {
            suspiciousChunks.put(cp, tick);
            debugSuspiciousCount = suspiciousChunks.size();
        }
    }

    private void onChunkUnload(ClientLevel world, LevelChunk chunk) {
        ChunkPos cp = chunk.getPos();
        allLoadedChunks.remove(cp);
        debugTotalLoaded = allLoadedChunks.size();
        // Don't remove from suspicious immediately — keep for tracking
    }

    /**
     * Get effective view distance: the smaller of client setting and learned server distance.
     * Add +1 margin to avoid false positives at the edge.
     */
    private int getEffectiveViewDist(Minecraft mc) {
        int clientDist = mc.options.renderDistance().get();
        if (learnedViewDist > 0) {
            return Math.min(clientDist, learnedViewDist);
        }
        return clientDist + 1;
    }

    /**
     * Also do a full scan of loaded chunks for any we might have missed via events.
     * This catches chunks that were loaded before we registered the listener.
     */
    public Set<ChunkPos> scanLoadedChunks(Minecraft mc) {
        if (mc.level == null || mc.player == null) return Collections.emptySet();

        Set<ChunkPos> suspicious = new HashSet<>();
        ChunkPos playerChunk = mc.player.chunkPosition();
        int viewDist = getEffectiveViewDist(mc);
        int scanR = viewDist + 16; // Scan wider area

        for (int cx = playerChunk.x() - scanR; cx <= playerChunk.x() + scanR; cx++) {
            for (int cz = playerChunk.z() - scanR; cz <= playerChunk.z() + scanR; cz++) {
                int dx = Math.abs(cx - playerChunk.x());
                int dz = Math.abs(cz - playerChunk.z());

                // Skip chunks within view distance
                if (dx <= viewDist && dz <= viewDist) continue;

                try {
                    if (mc.level.getChunkSource().hasChunk(cx, cz)) {
                        ChunkPos cp = new ChunkPos(cx, cz);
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
     * Remove stale suspicious chunks (not seen in a while).
     */
    public void cleanup(long currentTick) {
        suspiciousChunks.entrySet().removeIf(e -> currentTick - e.getValue() > 6000);
        debugSuspiciousCount = suspiciousChunks.size();
    }

    /**
     * Get all currently suspicious chunks.
     */
    public Set<ChunkPos> getSuspiciousChunks() {
        return new HashSet<>(suspiciousChunks.keySet());
    }

    /**
     * Reset learning (call when changing server/world).
     */
    public void reset() {
        suspiciousChunks.clear();
        allLoadedChunks.clear();
        learnedViewDist = -1;
        maxObservedDist = 0;
        learningUntilTick = -1;
        debugTotalLoaded = 0;
        debugSuspiciousCount = 0;
    }

    public int getDebugTotalLoaded() { return debugTotalLoaded; }
    public int getDebugSuspiciousCount() { return debugSuspiciousCount; }
    public int getLearnedViewDist() { return learnedViewDist; }
}
