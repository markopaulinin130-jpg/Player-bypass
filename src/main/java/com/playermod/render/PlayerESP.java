package com.playermod.render;

import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TrackedPlayer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.*;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

public class PlayerESP {

    private final PlayerTracker tracker;
    // pink tracer color
    private static final float PR = 1.0f, PG = 0.3f, PB = 0.5f;
    // green for guidance arrow
    private static final float GR = 0.2f, GG = 1.0f, GB = 0.4f;

    public PlayerESP(PlayerTracker tracker) {
        this.tracker = tracker;
    }

    public void render(WorldRenderContext context) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.world == null) return;

        Vec3d camera = context.camera().getPos();
        Vec3d playerPos = mc.player.getPos();
        Vec3d eyePos = playerPos.add(0, mc.player.getEyeHeight(mc.player.getPose()), 0);
        MatrixStack matrices = context.matrixStack();
        long tick = mc.world.getTime();

        for (TrackedPlayer tp : tracker.getTrackedPlayers()) {
            Vec3d est = tp.getEstimatedPos();
            if (est == null) continue;

            double dist = tp.distanceTo(playerPos);
            int chunkR = tp.getChunkRadius();

            // === pink tracer from eye to estimated pos ===
            drawLine(matrices, context, camera, eyePos, est, PR, PG, PB, 0.8f);

            // === guidance arrow: green line showing where to walk ===
            Vec3d walkDir = tp.getSuggestedWalkDir();
            if (walkDir != null && !tp.isPinpointed()) {
                Vec3d arrowStart = eyePos.add(0, 1.5, 0);
                Vec3d arrowEnd = arrowStart.add(walkDir.multiply(8)); // 8 blocks long arrow
                drawLine(matrices, context, camera, arrowStart, arrowEnd, GR, GG, GB, 0.9f);

                // arrowhead - two angled lines
                Vec3d back = walkDir.multiply(-2);
                Vec3d perp = new Vec3d(-walkDir.z, 0, walkDir.x).multiply(1.5);
                drawLine(matrices, context, camera, arrowEnd, arrowEnd.add(back).add(perp), GR, GG, GB, 0.9f);
                drawLine(matrices, context, camera, arrowEnd, arrowEnd.add(back).subtract(perp), GR, GG, GB, 0.9f);

                // text at arrow tip: "Walk SE ~48 blocks"
                matrices.push();
                matrices.translate(
                        arrowEnd.x - camera.x,
                        arrowEnd.y - camera.y + 1.0,
                        arrowEnd.z - camera.z
                );
                matrices.multiply(context.camera().getRotation());
                matrices.scale(-0.04f, -0.04f, 0.04f);

                String arrowLabel = "§a→ Walk " + tp.getSuggestedDirName()
                        + " ~" + tp.getSuggestedWalkDist() + " blocks";
                drawCentered(mc.textRenderer, matrices, context, arrowLabel, 0, 0x80000000);

                matrices.pop();
            }

            // === floating label at estimated pos ===
            matrices.push();
            matrices.translate(est.x - camera.x, est.y - camera.y + 4.0, est.z - camera.z);
            matrices.multiply(context.camera().getRotation());

            float scale = (float) Math.max(0.03, Math.min(0.12, dist * 0.0015));
            matrices.scale(-scale, -scale, scale);

            TextRenderer tr = mc.textRenderer;
            int bg = 0x90000000;
            float y = 0;

            // "Hidden Player #N"
            String l1 = "§d§lHidden Player #" + tp.getId();
            drawCentered(tr, matrices, context, l1, y, bg);
            y += 13;

            // "within X chunks · Y m"
            String l2 = "§fwithin " + chunkR + " chunks  ·  " + String.format("%.0f", dist) + " m";
            drawCentered(tr, matrices, context, l2, y, bg);
            y += 13;

            // pinpoint status
            if (tp.isPinpointed()) {
                drawCentered(tr, matrices, context, "§a§lpinpointed", y, bg);
            } else {
                String l3 = "§7go around it to pinpoint §f("
                        + String.format("%.0f", tp.getConfidence()) + "%)";
                drawCentered(tr, matrices, context, l3, y, bg);
            }
            y += 13;

            // "here XX min+"
            drawCentered(tr, matrices, context, "§fhere " + tp.formatTime(tick), y, bg);
            y += 13;

            // sample count
            drawCentered(tr, matrices, context,
                    "§8[" + tp.getSampleCount() + " samples]", y, bg);

            matrices.pop();
        }
    }

    private void drawLine(MatrixStack matrices, WorldRenderContext context,
                          Vec3d camera, Vec3d from, Vec3d to,
                          float r, float g, float b, float a) {
        VertexConsumerProvider consumers = context.consumers();
        if (consumers == null) return;

        matrices.push();
        matrices.translate(-camera.x, -camera.y, -camera.z);
        Matrix4f matrix = matrices.peek().getPositionMatrix();
        VertexConsumer buf = consumers.getBuffer(RenderLayer.getLines());

        float nx = (float) (to.x - from.x);
        float ny = (float) (to.y - from.y);
        float nz = (float) (to.z - from.z);
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 0) { nx /= len; ny /= len; nz /= len; }

        buf.vertex(matrix, (float) from.x, (float) from.y, (float) from.z)
           .color(r, g, b, a)
           .normal(matrices.peek(), nx, ny, nz);
        buf.vertex(matrix, (float) to.x, (float) to.y, (float) to.z)
           .color(r, g, b, a)
           .normal(matrices.peek(), nx, ny, nz);
        matrices.pop();
    }

    private void drawCentered(TextRenderer tr, MatrixStack matrices,
                               WorldRenderContext context, String text, float y, int bg) {
        float w = tr.getWidth(text);
        tr.draw(text, -w / 2f, y, 0xFFFFFF, false,
                matrices.peek().getPositionMatrix(), context.consumers(),
                TextRenderer.TextLayerType.SEE_THROUGH, bg, 15728880);
    }
}
