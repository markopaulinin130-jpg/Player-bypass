package com.playermod.render;

import com.playermod.PlayerMod;
import com.playermod.scanner.SeedSusChunkBypass;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v50.1 — CLEAN screen.
 * Only renders: tiny "v50" label, auto-loop bar, red chunk highlights at Y=64.
 * All detections go to CHAT.
 */
public class BaseFinderHUD {

    private static final int PURPLE   = 0xFFFF55FF;
    private static final int ORANGE   = 0xFFFFAA00;
    private static final int YELLOW   = 0xFFFFFF55;
    private static final int BG       = 0x88000000;
    private static final int RED_FILL = 0x44FF0000; // transparent red for chunk highlight
    private static final int RED_BORDER = 0xAAFF0000;

    private long frameCount = 0;

    public void render(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        frameCount++;
        var font = mc.font;
        int screenW = mc.getWindow().getGuiScaledWidth();
        int screenH = mc.getWindow().getGuiScaledHeight();

        Camera camera = mc.gameRenderer.mainCamera();
        double camX = camera.position().x;
        double camY = camera.position().y;
        double camZ = camera.position().z;
        float yaw = camera.yRot();
        float pitch = camera.xRot();

        // === Tiny version label top-left ===
        gfx.fill(2, 2, font.width("v50") + 8, 14, BG);
        gfx.text(font, "v50", 5, 4, PURPLE);

        // === RED CHUNK HIGHLIGHTS at Y=64 ===
        renderChunkHighlights(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch, screenW, screenH);

        // === AUTO-LOOP indicator ===
        PlayerMod pm = PlayerMod.getInstance();
        if (pm != null && pm.isAutoLoop()) {
            long elapsed = pm.getAutoLoopElapsedSecs();
            int mins = (int)(elapsed / 60);
            int secs = (int)(elapsed % 60);
            String loopMsg = "AUTO-LOOP #" + pm.getAutoLoopRtpCount();
            if (mins > 0) loopMsg += " " + mins + "m" + String.format("%02d", secs) + "s";
            else loopMsg += " " + secs + "s";
            double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.15);
            int loopColor = pulse > 0.5 ? ORANGE : YELLOW;
            int lw = font.width(loopMsg);
            int ly = screenH - 46;
            gfx.fill(screenW / 2 - lw / 2 - 4, ly, screenW / 2 + lw / 2 + 4, ly + 12, 0xAA442200);
            gfx.text(font, loopMsg, screenW / 2 - lw / 2, ly + 2, loopColor);
        }
    }

    // ==========================================
    // RED CHUNK HIGHLIGHTS — projected at Y=64
    // ==========================================

    private void renderChunkHighlights(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                        Minecraft mc, Camera camera,
                                        double camX, double camY, double camZ,
                                        float yaw, float pitch,
                                        int screenW, int screenH) {
        SeedSusChunkBypass ssc = SeedSusChunkBypass.getInstance();
        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        for (var entry : ssc.getSusChunks().entrySet()) {
            var chunk = entry.getValue();
            if (chunk.score < 50) continue;

            // Chunk corners at Y=64
            int cx = chunk.chunkX * 16;
            int cz = chunk.chunkZ * 16;
            double dist = Math.sqrt(Math.pow(cx + 8 - playerX, 2) + Math.pow(cz + 8 - playerZ, 2));
            if (dist > 2000) continue; // too far, skip

            // Project all 4 corners of the chunk at Y=64
            float[] c1 = projectToScreen(cx, 64, cz, camX, camY, camZ, yaw, pitch, screenW, screenH, mc);
            float[] c2 = projectToScreen(cx + 16, 64, cz, camX, camY, camZ, yaw, pitch, screenW, screenH, mc);
            float[] c3 = projectToScreen(cx + 16, 64, cz + 16, camX, camY, camZ, yaw, pitch, screenW, screenH, mc);
            float[] c4 = projectToScreen(cx, 64, cz + 16, camX, camY, camZ, yaw, pitch, screenW, screenH, mc);

            // If at least 2 corners are visible, draw bounding box
            int visible = 0;
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
            float maxX = Float.MIN_VALUE, maxY = Float.MIN_VALUE;
            float[][] corners = {c1, c2, c3, c4};
            for (float[] c : corners) {
                if (c != null) {
                    visible++;
                    minX = Math.min(minX, c[0]);
                    minY = Math.min(minY, c[1]);
                    maxX = Math.max(maxX, c[0]);
                    maxY = Math.max(maxY, c[1]);
                }
            }

            if (visible >= 2) {
                // Clamp to screen
                int x1 = Math.max(0, (int)minX);
                int y1 = Math.max(0, (int)minY);
                int x2 = Math.min(screenW, (int)maxX);
                int y2 = Math.min(screenH, (int)maxY);

                if (x2 > x1 && y2 > y1 && (x2 - x1) > 2 && (y2 - y1) > 2) {
                    // Red transparent fill
                    int alpha = chunk.score >= 100 ? 0x55 : 0x33;
                    int fillColor = (alpha << 24) | 0xFF0000;
                    gfx.fill(x1, y1, x2, y2, fillColor);

                    // Red border lines
                    gfx.fill(x1, y1, x2, y1 + 1, RED_BORDER); // top
                    gfx.fill(x1, y2 - 1, x2, y2, RED_BORDER); // bottom
                    gfx.fill(x1, y1, x1 + 1, y2, RED_BORDER); // left
                    gfx.fill(x2 - 1, y1, x2, y2, RED_BORDER); // right
                }
            }
        }
    }

    /**
     * Project a world point to screen coordinates.
     * Returns [screenX, screenY] or null if behind camera.
     */
    private float[] projectToScreen(double worldX, double worldY, double worldZ,
                                     double camX, double camY, double camZ,
                                     float yaw, float pitch,
                                     int screenW, int screenH, Minecraft mc) {
        double dx = worldX - camX;
        double dy = worldY - camY;
        double dz = worldZ - camZ;

        // Rotate by camera yaw (around Y)
        double yawRad = Math.toRadians(yaw + 180);
        double cosY = Math.cos(yawRad);
        double sinY = Math.sin(yawRad);
        double rx = dx * cosY + dz * sinY;
        double rz = -dx * sinY + dz * cosY;

        // Rotate by camera pitch (around X)
        double pitchRad = Math.toRadians(pitch);
        double cosP = Math.cos(pitchRad);
        double sinP = Math.sin(pitchRad);
        double ry = dy * cosP - rz * sinP;
        double rz2 = dy * sinP + rz * cosP;

        // Behind camera
        if (rz2 <= 0.1) return null;

        // Perspective projection
        double fov;
        try {
            fov = Math.toRadians(mc.options.fov().get() / 2.0);
        } catch (Exception e) {
            fov = Math.toRadians(35.0); // default 70/2
        }
        double scale = 1.0 / Math.tan(fov);
        double aspect = (double)screenW / screenH;

        double sx = (rx * scale / (aspect * rz2) + 1.0) * screenW / 2.0;
        double sy = (-ry * scale / rz2 + 1.0) * screenH / 2.0;

        // Off screen (with margin)
        if (sx < -200 || sx > screenW + 200 || sy < -200 || sy > screenH + 200) return null;

        return new float[]{(float)sx, (float)sy};
    }
}
