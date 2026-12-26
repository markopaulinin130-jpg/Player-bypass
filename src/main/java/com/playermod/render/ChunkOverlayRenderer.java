package com.playermod.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.Map;
import java.util.Set;

/**
 * ChunkOverlayRenderer — draws colored chunk borders/fills in the world.
 *
 * Colors:
 * - RED: Player Find (high confidence player activity)
 * - ORANGE: Spawner chunks (3+ spawners)
 * - YELLOW: High block score (player base)
 * - CYAN: NewChunk (untouched, fluid-detected)
 * - GREEN: Light change activity
 *
 * Uses LINE_STRIP render type which still works in MC 26.3.
 */
public class ChunkOverlayRenderer {

    private static final float RENDER_Y = 1.0f; // Height to render overlay at (just above bedrock/ground)
    private static final int MAX_RENDER_DIST = 32; // Only render within 32 chunks

    public static void register() {
        WorldRenderEvents.AFTER_TRANSLUCENT.register(ChunkOverlayRenderer::onWorldRender);
    }

    private static void onWorldRender(WorldRenderContext context) {
        if (!PlayerMod.enabled) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        BaseFinder finder = BaseFinder.getInstance();

        PoseStack poseStack = context.matrixStack();
        Vec3 cam = context.camera().getPosition();
        int playerCX = mc.player.getBlockX() >> 4;
        int playerCZ = mc.player.getBlockZ() >> 4;

        // Get vertex consumer from context or render buffers
        VertexConsumer lineConsumer;
        try {
            // Try Fabric's WorldRenderContext consumers first
            var consumers = context.consumers();
            if (consumers == null) return;
            lineConsumer = consumers.getBuffer(RenderType.lines());
        } catch (Exception e) {
            return;
        }

        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f matrix = poseStack.last().pose();

        // 1. Draw Player Find chunks (RED — highest priority)
        for (BaseFinder.PlayerFind find : finder.getPlayerFinds()) {
            int cx = find.cx();
            int cz = find.cz();
            if (Math.abs(cx - playerCX) > MAX_RENDER_DIST || Math.abs(cz - playerCZ) > MAX_RENDER_DIST) continue;
            float alpha = Math.min(0.8f, find.confidence() / 100f);
            drawChunkOutline(lineConsumer, matrix, cx, cz, mc.player.getBlockY(),
                    1.0f, 0.2f, 0.2f, alpha); // Red
            // Draw surrounding 3x3
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    drawChunkOutline(lineConsumer, matrix, cx + dx, cz + dz, mc.player.getBlockY(),
                            1.0f, 0.3f, 0.3f, alpha * 0.4f); // Faded red
                }
            }
        }

        // 2. Spawner chunks (ORANGE)
        for (Map.Entry<Long, Integer> entry : finder.getSpawnersByChunk().entrySet()) {
            if (entry.getValue() < 2) continue; // Only show 2+ spawners
            int cx = BaseFinder.keyToX(entry.getKey());
            int cz = BaseFinder.keyToZ(entry.getKey());
            if (Math.abs(cx - playerCX) > MAX_RENDER_DIST || Math.abs(cz - playerCZ) > MAX_RENDER_DIST) continue;
            drawChunkOutline(lineConsumer, matrix, cx, cz, mc.player.getBlockY(),
                    1.0f, 0.65f, 0.0f, 0.6f); // Orange
        }

        // 3. High score chunks (YELLOW)
        for (Map.Entry<Long, Integer> entry : finder.getChunkScores().entrySet()) {
            if (entry.getValue() < 15) continue; // Only show significant scores
            int cx = BaseFinder.keyToX(entry.getKey());
            int cz = BaseFinder.keyToZ(entry.getKey());
            if (Math.abs(cx - playerCX) > MAX_RENDER_DIST || Math.abs(cz - playerCZ) > MAX_RENDER_DIST) continue;
            drawChunkOutline(lineConsumer, matrix, cx, cz, mc.player.getBlockY(),
                    1.0f, 1.0f, 0.2f, 0.5f); // Yellow
        }

        // 4. NewChunks (CYAN)
        Set<Long> newChunks = finder.getNewChunksSet();
        for (long key : newChunks) {
            int cx = BaseFinder.keyToX(key);
            int cz = BaseFinder.keyToZ(key);
            if (Math.abs(cx - playerCX) > MAX_RENDER_DIST || Math.abs(cz - playerCZ) > MAX_RENDER_DIST) continue;
            drawChunkOutline(lineConsumer, matrix, cx, cz, mc.player.getBlockY(),
                    0.0f, 1.0f, 1.0f, 0.3f); // Cyan
        }

        // 5. Light activity chunks (GREEN)
        for (Map.Entry<Long, Integer> entry : finder.getLightChanges().entrySet()) {
            if (entry.getValue() < 2) continue;
            int cx = BaseFinder.keyToX(entry.getKey());
            int cz = BaseFinder.keyToZ(entry.getKey());
            if (Math.abs(cx - playerCX) > MAX_RENDER_DIST || Math.abs(cz - playerCZ) > MAX_RENDER_DIST) continue;
            drawChunkOutline(lineConsumer, matrix, cx, cz, mc.player.getBlockY(),
                    0.2f, 1.0f, 0.2f, 0.4f); // Green
        }

        poseStack.popPose();

        // No manual flush needed — context handles it
    }

    /**
     * Draw a chunk outline (rectangle at player Y level).
     * Uses line rendering which works in MC 26.3.
     */
    private static void drawChunkOutline(VertexConsumer consumer, Matrix4f matrix,
                                          int cx, int cz, int playerY,
                                          float r, float g, float b, float a) {
        float x0 = cx * 16;
        float z0 = cz * 16;
        float x1 = x0 + 16;
        float z1 = z0 + 16;
        float y = playerY + 0.1f; // Slightly above player feet level

        // Draw 4 edges of the chunk
        // Each line needs two vertices with normals
        // Bottom edge
        line(consumer, matrix, x0, y, z0, x1, y, z0, r, g, b, a);
        // Right edge
        line(consumer, matrix, x1, y, z0, x1, y, z1, r, g, b, a);
        // Top edge
        line(consumer, matrix, x1, y, z1, x0, y, z1, r, g, b, a);
        // Left edge
        line(consumer, matrix, x0, y, z1, x0, y, z0, r, g, b, a);

        // Also draw an X through the center for visibility
        line(consumer, matrix, x0, y, z0, x1, y, z1, r, g, b, a * 0.5f);
        line(consumer, matrix, x1, y, z0, x0, y, z1, r, g, b, a * 0.5f);
    }

    /**
     * Draw a single line segment.
     */
    private static void line(VertexConsumer consumer, Matrix4f matrix,
                              float x1, float y1, float z1,
                              float x2, float y2, float z2,
                              float r, float g, float b, float a) {
        // Normal direction for the line
        float dx = x2 - x1;
        float dy = y2 - y1;
        float dz = z2 - z1;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 0.0001f) return;
        float nx = dx / len;
        float ny = dy / len;
        float nz = dz / len;

        try {
            consumer.addVertex(matrix, x1, y1, z1).setColor(r, g, b, a).setNormal(nx, ny, nz);
            consumer.addVertex(matrix, x2, y2, z2).setColor(r, g, b, a).setNormal(nx, ny, nz);
        } catch (Exception ignored) {
            // Fallback if method signatures differ
        }
    }
}
