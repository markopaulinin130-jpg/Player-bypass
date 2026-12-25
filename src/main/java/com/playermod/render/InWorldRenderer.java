package com.playermod.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import com.playermod.PlayerMod;
import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TrackedPlayer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.*;

/**
 * Renders chunk outlines and floating text in the 3D world,
 * like Specter's "Hidden Player #1" display.
 */
public class InWorldRenderer {

    private final PlayerTracker tracker;

    public InWorldRenderer(PlayerTracker tracker) {
        this.tracker = tracker;
    }

    public void init() {
        try {
            WorldRenderEvents.AFTER_TRANSLUCENT.register(this::onRender);
        } catch (Exception e) {
            System.err.println("[PlayerBypass] In-world renderer failed to init: " + e.getMessage());
        }
    }

    private void onRender(WorldRenderContext context) {
        if (!PlayerMod.enabled) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        try {
            doRender(context, mc);
        } catch (Exception ignored) {
            // In-world rendering is optional — don't crash
        }
    }

    private void doRender(WorldRenderContext context, Minecraft mc) {
        Camera camera = context.camera();
        Vec3 camPos = camera.getPosition();
        long tick = mc.level.getGameTime();
        ChunkPos playerChunk = mc.player.chunkPosition();

        // === Find target ===
        Vec3 targetPos = null;
        boolean pinpointed = false;
        String timeStr = "";
        int chunkCount = 0;
        Set<ChunkPos> targetChunks = null;

        // Check tracked players first
        TrackedPlayer best = null;
        for (TrackedPlayer tp : tracker.getTrackedPlayers()) {
            if (best == null || tp.getConfidence() > best.getConfidence()) best = tp;
        }

        if (best != null && best.getEstimatedPos() != null) {
            targetPos = best.getEstimatedPos();
            pinpointed = best.isPinpointed();
            timeStr = best.formatTime(tick);
            chunkCount = best.getSuspiciousChunks().size();
            targetChunks = best.getSuspiciousChunks();
        } else {
            // Fall back to best suschunk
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
                targetPos = new Vec3(cp.x() * 16 + 8, 0, cp.z() * 16 + 8);
                timeStr = (monitor.getChunkAge(cp, tick) / 20) + " sec";
                chunkCount = 1;
                targetChunks = new HashSet<>();
                targetChunks.add(cp);
            }
        }

        if (targetPos == null || targetChunks == null || targetChunks.isEmpty()) return;

        // === Bounding box of target chunks ===
        int minCX = Integer.MAX_VALUE, maxCX = Integer.MIN_VALUE;
        int minCZ = Integer.MAX_VALUE, maxCZ = Integer.MIN_VALUE;
        for (ChunkPos cp : targetChunks) {
            minCX = Math.min(minCX, cp.x());
            maxCX = Math.max(maxCX, cp.x());
            minCZ = Math.min(minCZ, cp.z());
            maxCZ = Math.max(maxCZ, cp.z());
        }

        // Camera-relative coords for the box
        float x0 = (float)(minCX * 16 - camPos.x);
        float z0 = (float)(minCZ * 16 - camPos.z);
        float x1 = (float)((maxCX + 1) * 16 - camPos.x);
        float z1 = (float)((maxCZ + 1) * 16 - camPos.z);
        float y0 = (float)(-64 - camPos.y);
        float y1 = (float)(2 - camPos.y);

        // Orange if tracking, magenta if pinpointed
        float cr, cg, cb;
        if (pinpointed) { cr = 1.0f; cg = 0.33f; cb = 1.0f; }
        else { cr = 1.0f; cg = 0.6f; cb = 0.0f; }

        // === DRAW BOX OUTLINE ===
        PoseStack ps = context.matrixStack();
        ps.pushPose();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.lineWidth(2.0f);

        Tesselator tess = Tesselator.getInstance();
        BufferBuilder buf = tess.begin(VertexFormat.Mode.DEBUG_LINES, DefaultVertexFormat.POSITION_COLOR);
        Matrix4f matrix = ps.last().pose();

        // Bottom edges
        ln(buf, matrix, x0, y0, z0, x1, y0, z0, cr, cg, cb);
        ln(buf, matrix, x1, y0, z0, x1, y0, z1, cr, cg, cb);
        ln(buf, matrix, x1, y0, z1, x0, y0, z1, cr, cg, cb);
        ln(buf, matrix, x0, y0, z1, x0, y0, z0, cr, cg, cb);
        // Top edges
        ln(buf, matrix, x0, y1, z0, x1, y1, z0, cr, cg, cb);
        ln(buf, matrix, x1, y1, z0, x1, y1, z1, cr, cg, cb);
        ln(buf, matrix, x1, y1, z1, x0, y1, z1, cr, cg, cb);
        ln(buf, matrix, x0, y1, z1, x0, y1, z0, cr, cg, cb);
        // Vertical edges
        ln(buf, matrix, x0, y0, z0, x0, y1, z0, cr, cg, cb);
        ln(buf, matrix, x1, y0, z0, x1, y1, z0, cr, cg, cb);
        ln(buf, matrix, x1, y0, z1, x1, y1, z1, cr, cg, cb);
        ln(buf, matrix, x0, y0, z1, x0, y1, z1, cr, cg, cb);
        // Beacon line upward from center
        float midX = (x0 + x1) / 2f;
        float midZ = (z0 + z1) / 2f;
        ln(buf, matrix, midX, y1, midZ, midX, y1 + 60, midZ, cr, cg, cb);

        try {
            BufferUploader.drawWithShader(buf.buildOrThrow());
        } catch (Exception e) {
            try { BufferUploader.drawWithShader(buf.build()); } catch (Exception ignored) {}
        }

        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
        RenderSystem.lineWidth(1.0f);

        // === FLOATING TEXT ===
        float textX = (x0 + x1) / 2f;
        float textY = y1 + 4;
        float textZ = (z0 + z1) / 2f;

        ps.pushPose();
        ps.translate(textX, textY, textZ);
        ps.mulPose(camera.rotation());
        float dist = (float) camPos.distanceTo(targetPos);
        float scale = 0.025f * Math.max(1.0f, dist / 25.0f);
        ps.scale(-scale, -scale, scale);

        Font font = mc.font;
        MultiBufferSource.BufferSource src = mc.renderBuffers().bufferSource();
        int textCol = pinpointed ? 0xFFFF55FF : 0xFFFF8800;

        String line1 = "Hidden Player #1";
        String line2 = pinpointed ? "pinpointed" : "within " + Math.max(1, chunkCount) + " chunks";
        String line3 = "here " + timeStr;

        drawText(font, line1, -font.width(line1) / 2f, -24, textCol, ps, src);
        drawText(font, line2, -font.width(line2) / 2f, -12, 0xFFFFFFFF, ps, src);
        drawText(font, line3, -font.width(line3) / 2f, 0, 0xFF999999, ps, src);

        src.endBatch();
        ps.popPose();
        ps.popPose();
    }

    private void drawText(Font font, String text, float x, float y, int color,
                           PoseStack ps, MultiBufferSource src) {
        try {
            font.drawInBatch(text, x, y, color, false,
                ps.last().pose(), src, Font.DisplayMode.SEE_THROUGH, 0x44000000, 15728880);
        } catch (Exception e) {
            // Try alternative signature if DisplayMode doesn't exist
            try {
                font.drawInBatch(text, x, y, color, false,
                    ps.last().pose(), src, Font.DisplayMode.NORMAL, 0x44000000, 15728880);
            } catch (Exception ignored) {}
        }
    }

    private void ln(BufferBuilder buf, Matrix4f m,
                     float x1, float y1, float z1,
                     float x2, float y2, float z2,
                     float r, float g, float b) {
        buf.addVertex(m, x1, y1, z1).setColor(r, g, b, 0.9f);
        buf.addVertex(m, x2, y2, z2).setColor(r, g, b, 0.9f);
    }
}
