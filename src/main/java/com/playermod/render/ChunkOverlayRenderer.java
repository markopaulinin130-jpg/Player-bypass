package com.playermod.render;

import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.debug.DebugRenderer;
import net.minecraft.world.phys.AABB;

import java.util.Map;

/**
 * ChunkOverlayRenderer — draws colored chunk boxes in the world.
 *
 * Colors:
 * - RED: Player Find (high confidence)
 * - ORANGE: Spawner chunks (2+)
 * - YELLOW: High block score
 * - CYAN: NewChunk
 * - GREEN: Light change activity
 *
 * Uses DebugRenderer.renderFilledBox — stable across versions.
 * Called from LevelRenderEvents or as fallback from tick.
 */
public class ChunkOverlayRenderer {

    private static final int MAX_RENDER_DIST = 32;
    private static boolean renderRegistered = false;

    public static void register() {
        // Try to register with LevelRenderEvents (MC 26.3 Fabric API)
        try {
            registerLevelRender();
            renderRegistered = true;
        } catch (Throwable ignored) {
            // Fallback: will be called from tick
            renderRegistered = false;
        }
    }

    private static void registerLevelRender() {
        // MC 26.3: WorldRenderEvents renamed to LevelRenderEvents
        net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents.AFTER_TRANSLUCENT
            .register(context -> render());
    }

    /** Called from tick as fallback if event registration failed */
    public static void tickRender() {
        if (!renderRegistered) {
            render();
        }
    }

    public static void render() {
        if (!PlayerMod.enabled) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        BaseFinder finder = BaseFinder.getInstance();
        int playerCX = mc.player.getBlockX() >> 4;
        int playerCZ = mc.player.getBlockZ() >> 4;
        int playerY = mc.player.getBlockY();

        // 1. Player Find chunks (RED — highest priority)
        for (BaseFinder.PlayerFind find : finder.getPlayerFinds()) {
            if (Math.abs(find.cx - playerCX) > MAX_RENDER_DIST ||
                Math.abs(find.cz - playerCZ) > MAX_RENDER_DIST) continue;

            float alpha = Math.min(0.6f, find.confidence / 100f);
            renderChunkBox(find.cx, find.cz, playerY, 1.0f, 0.2f, 0.2f, alpha);
            // 3x3 area around find
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    renderChunkBox(find.cx + dx, find.cz + dz, playerY,
                            1.0f, 0.3f, 0.3f, alpha * 0.3f);
                }
            }
        }

        // 2. Spawner chunks (ORANGE)
        for (Map.Entry<Long, Integer> entry : finder.getSpawnersByChunk().entrySet()) {
            if (entry.getValue() < 2) continue;
            int cx = BaseFinder.keyToX(entry.getKey());
            int cz = BaseFinder.keyToZ(entry.getKey());
            if (Math.abs(cx - playerCX) > MAX_RENDER_DIST ||
                Math.abs(cz - playerCZ) > MAX_RENDER_DIST) continue;
            renderChunkBox(cx, cz, playerY, 1.0f, 0.65f, 0.0f, 0.4f);
        }

        // 3. High score chunks (YELLOW)
        for (Map.Entry<Long, Integer> entry : finder.getChunkScores().entrySet()) {
            if (entry.getValue() < 15) continue;
            int cx = BaseFinder.keyToX(entry.getKey());
            int cz = BaseFinder.keyToZ(entry.getKey());
            if (Math.abs(cx - playerCX) > MAX_RENDER_DIST ||
                Math.abs(cz - playerCZ) > MAX_RENDER_DIST) continue;
            renderChunkBox(cx, cz, playerY, 1.0f, 1.0f, 0.2f, 0.35f);
        }

        // 4. NewChunks (CYAN)
        for (long key : finder.getNewChunksSet()) {
            int cx = BaseFinder.keyToX(key);
            int cz = BaseFinder.keyToZ(key);
            if (Math.abs(cx - playerCX) > MAX_RENDER_DIST ||
                Math.abs(cz - playerCZ) > MAX_RENDER_DIST) continue;
            renderChunkBox(cx, cz, playerY, 0.0f, 1.0f, 1.0f, 0.2f);
        }

        // 5. Light activity chunks (GREEN)
        for (Map.Entry<Long, Integer> entry : finder.getLightChanges().entrySet()) {
            if (entry.getValue() < 2) continue;
            int cx = BaseFinder.keyToX(entry.getKey());
            int cz = BaseFinder.keyToZ(entry.getKey());
            if (Math.abs(cx - playerCX) > MAX_RENDER_DIST ||
                Math.abs(cz - playerCZ) > MAX_RENDER_DIST) continue;
            renderChunkBox(cx, cz, playerY, 0.2f, 1.0f, 0.2f, 0.3f);
        }
    }

    private static void renderChunkBox(int cx, int cz, int playerY,
                                        float r, float g, float b, float a) {
        try {
            double x0 = cx * 16;
            double z0 = cz * 16;
            double x1 = x0 + 16;
            double z1 = z0 + 16;
            double y0 = playerY - 0.5;
            double y1 = playerY + 0.5;

            DebugRenderer.renderFilledBox(
                new AABB(x0, y0, z0, x1, y1, z1),
                r, g, b, a
            );
        } catch (Exception ignored) {}
    }
}
