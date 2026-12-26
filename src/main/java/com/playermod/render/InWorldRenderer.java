package com.playermod.render;

import com.playermod.PlayerMod;
import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TrackedPlayer;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * In-world chunk outline renderer for MC 26.3.
 * Uses LevelRenderEvents (renamed from WorldRenderEvents in 26.1+).
 *
 * MC 26.3 completely replaced the old rendering pipeline:
 * - Tesselator, BufferBuilder, BufferUploader → REMOVED
 * - RenderSystem.enableBlend/disableBlend/lineWidth → REMOVED
 * - MultiBufferSource → REMOVED
 * - New pipeline: StagedVertexBuffer + RenderPipeline + RenderPass
 *
 * Currently uses HUD overlay (PlayerESP) for visual feedback.
 * In-world 3D outlines will be added when pipeline API is confirmed.
 */
public class InWorldRenderer {

    private final PlayerTracker tracker;
    private static InWorldRenderer INSTANCE;

    // Render state - shared with PlayerESP for screen arrows
    private volatile RenderData currentData = null;

    public InWorldRenderer(PlayerTracker tracker) {
        this.tracker = tracker;
        INSTANCE = this;
    }

    public static InWorldRenderer getInstance() {
        return INSTANCE;
    }

    public void init() {
        try {
            // Register for level render events (renamed from WorldRenderEvents in 26.1+)
            LevelRenderEvents.AFTER_TRANSLUCENT_TERRAIN.register(context -> {
                if (!PlayerMod.enabled) return;
                Minecraft mc = Minecraft.getInstance();
                if (mc.player == null || mc.level == null) return;

                try {
                    updateRenderData(mc);
                } catch (Exception ignored) {
                    // Don't crash the render loop
                }
            });

            System.out.println("[PlayerBypass] In-world renderer initialized (LevelRenderEvents)");
        } catch (Exception | NoClassDefFoundError e) {
            System.err.println("[PlayerBypass] In-world renderer init failed: " + e.getMessage());
            System.err.println("[PlayerBypass] HUD overlay will still work");
        }
    }

    /**
     * Update render data each frame for use by PlayerESP screen arrows.
     */
    private void updateRenderData(Minecraft mc) {
        long tick = mc.level.getGameTime();
        ChunkPos playerChunk = mc.player.chunkPosition();

        // Find best tracked player
        TrackedPlayer best = null;
        for (TrackedPlayer tp : tracker.getTrackedPlayers()) {
            if (best == null || tp.getConfidence() > best.getConfidence()) best = tp;
        }

        if (best != null && best.getEstimatedPos() != null) {
            Set<ChunkPos> chunks = best.getSuspiciousChunks();
            if (!chunks.isEmpty()) {
                // Compute bounding box center
                int minCX = Integer.MAX_VALUE, maxCX = Integer.MIN_VALUE;
                int minCZ = Integer.MAX_VALUE, maxCZ = Integer.MIN_VALUE;
                for (ChunkPos cp : chunks) {
                    minCX = Math.min(minCX, cp.x());
                    maxCX = Math.max(maxCX, cp.x());
                    minCZ = Math.min(minCZ, cp.z());
                    maxCZ = Math.max(maxCZ, cp.z());
                }

                currentData = new RenderData(
                    chunks,
                    best.getEstimatedPos(),
                    best.isPinpointed(),
                    best.formatTime(tick),
                    best.getChunkRadius(),
                    minCX, maxCX, minCZ, maxCZ
                );
                return;
            }
        }

        // Fall back to best suschunk from monitor
        ChunkMonitor monitor = tracker.getChunkMonitor();
        Set<ChunkPos> susChunks = monitor.getSuspiciousChunks();
        List<ChunkPos> near = new ArrayList<>();
        for (ChunkPos cp : susChunks) {
            int dx = Math.abs(cp.x() - playerChunk.x());
            int dz = Math.abs(cp.z() - playerChunk.z());
            int d = Math.max(dx, dz);
            if (d >= 2 && d <= 12) near.add(cp);
        }

        if (!near.isEmpty()) {
            near.sort((a, b) -> Long.compare(
                monitor.getChunkAge(b, tick), monitor.getChunkAge(a, tick)));
            ChunkPos cp = near.get(0);
            Set<ChunkPos> singleSet = new HashSet<>();
            singleSet.add(cp);
            currentData = new RenderData(
                singleSet,
                new Vec3(cp.x() * 16 + 8, 0, cp.z() * 16 + 8),
                false,
                (monitor.getChunkAge(cp, tick) / 20) + "s",
                1,
                cp.x(), cp.x(), cp.z(), cp.z()
            );
        } else {
            currentData = null;
        }
    }

    /**
     * Get current render data for PlayerESP to use.
     */
    public RenderData getCurrentData() {
        return currentData;
    }

    public PlayerTracker getTracker() {
        return tracker;
    }

    /**
     * Immutable snapshot of render state, shared between render thread and HUD.
     */
    public record RenderData(
        Set<ChunkPos> chunks,
        Vec3 targetPos,
        boolean pinpointed,
        String timeStr,
        int chunkRadius,
        int minCX, int maxCX, int minCZ, int maxCZ
    ) {}
}
