package com.playermod.render;

import com.playermod.PlayerMod;
import com.playermod.scanner.SeedSusChunkBypass;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v51 — SOLID red highlights, no dotted squares.
 * - Solid red fill on pinpointed area at Y=64
 * - Solid red beam from sky to ground through center
 * - Solid lines (every pixel, not every 3rd)
 * - Only shows score >= 80 chunks (strict mode)
 * - Confidence % label at center of highlight
 */
public class BaseFinderHUD {

    private static final int PURPLE = 0xFFFF55FF;
    private static final int ORANGE = 0xFFFFAA00;
    private static final int YELLOW = 0xFFFFFF55;
    private static final int BG     = 0x88000000;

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
        gfx.fill(2, 2, font.width("v51") + 8, 14, BG);
        gfx.text(font, "v51", 5, 4, PURPLE);

        // === RED CHUNK HIGHLIGHTS ===
        renderChunkHighlights(gfx, mc, camX, camY, camZ, yaw, pitch, screenW, screenH);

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
            int lw = mc.font.width(loopMsg);
            int ly = screenH - 46;
            gfx.fill(screenW / 2 - lw / 2 - 4, ly, screenW / 2 + lw / 2 + 4, ly + 12, 0xAA442200);
            gfx.text(mc.font, loopMsg, screenW / 2 - lw / 2, ly + 2, loopColor);
        }
    }

    // ==========================================
    // CHUNK HIGHLIGHTS — SOLID RED FILL
    // ==========================================

    private void renderChunkHighlights(GuiGraphicsExtractor gfx, Minecraft mc,
                                        double camX, double camY, double camZ,
                                        float yaw, float pitch,
                                        int screenW, int screenH) {
        SeedSusChunkBypass ssc = SeedSusChunkBypass.getInstance();
        if (ssc.getSusChunks().isEmpty()) return;

        double fov;
        try { fov = mc.options.fov().get(); } catch (Exception e) { fov = 70.0; }
        double halfFovRad = Math.toRadians(fov / 2.0);
        double fScale = 1.0 / Math.tan(halfFovRad);
        double aspect = (double) screenW / screenH;

        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double sinYaw = Math.sin(yawRad);
        double cosYaw = Math.cos(yawRad);
        double sinPitch = Math.sin(pitchRad);
        double cosPitch = Math.cos(pitchRad);

        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        for (var entry : ssc.getSusChunks().entrySet()) {
            var chunk = entry.getValue();

            // v51: Only show chunks with score >= 80 (strict)
            if (chunk.score < 80) continue;

            int bx1 = chunk.pinMinX;
            int bz1 = chunk.pinMinZ;
            int bx2 = chunk.pinMaxX + 1;
            int bz2 = chunk.pinMaxZ + 1;
            int centerX = chunk.getBlockX();
            int centerZ = chunk.getBlockZ();
            double dist = Math.sqrt(Math.pow(centerX - playerX, 2) + Math.pow(centerZ - playerZ, 2));
            if (dist > 1500) continue;

            // Project 4 corners at Y=64
            int[][] corners = {{bx1, bz1}, {bx2, bz1}, {bx2, bz2}, {bx1, bz2}};
            int[] sx = new int[4];
            int[] sy = new int[4];
            int visible = 0;

            for (int i = 0; i < 4; i++) {
                double[] projected = worldToScreen(corners[i][0], 64, corners[i][1],
                    camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                    fScale, aspect, screenW, screenH);
                if (projected != null) {
                    sx[i] = (int) projected[0];
                    sy[i] = (int) projected[1];
                    visible++;
                } else {
                    sx[i] = -9999;
                    sy[i] = -9999;
                }
            }

            if (visible >= 2) {
                // === SOLID RED COLOR based on confidence ===
                int edgeColor, fillColor;
                if (chunk.score >= 300) {
                    // CONFIRMED — bright solid red
                    edgeColor = 0xEEFF0000;
                    fillColor = 0x55FF0000;
                } else if (chunk.score >= 150) {
                    // PLAYER BASE — strong red
                    edgeColor = 0xCCFF0000;
                    fillColor = 0x44FF0000;
                } else {
                    // LIKELY — lighter red
                    edgeColor = 0xAAFF2222;
                    fillColor = 0x33FF1111;
                }

                // === SOLID LINES (every pixel, not every 3rd) ===
                for (int i = 0; i < 4; i++) {
                    int j = (i + 1) % 4;
                    if (sx[i] != -9999 && sx[j] != -9999) {
                        drawSolidLine(gfx, sx[i], sy[i], sx[j], sy[j], edgeColor, screenW, screenH);
                    }
                }

                // === SOLID RED FILL (every pixel, not every 2nd) ===
                if (visible >= 3) {
                    int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
                    for (int i = 0; i < 4; i++) {
                        if (sy[i] != -9999) {
                            minY = Math.min(minY, sy[i]);
                            maxY = Math.max(maxY, sy[i]);
                        }
                    }
                    minY = Math.max(0, minY);
                    maxY = Math.min(screenH, maxY);

                    // Fill EVERY row (row += 1 not row += 2)
                    for (int row = minY; row < maxY; row++) {
                        int leftX = screenW, rightX = 0;
                        for (int i = 0; i < 4; i++) {
                            int j = (i + 1) % 4;
                            if (sx[i] == -9999 || sx[j] == -9999) continue;
                            int y1 = sy[i], y2 = sy[j];
                            if ((y1 <= row && row <= y2) || (y2 <= row && row <= y1)) {
                                if (y1 == y2) {
                                    leftX = Math.min(leftX, Math.min(sx[i], sx[j]));
                                    rightX = Math.max(rightX, Math.max(sx[i], sx[j]));
                                } else {
                                    float t = (float)(row - y1) / (y2 - y1);
                                    int ix = (int)(sx[i] + t * (sx[j] - sx[i]));
                                    leftX = Math.min(leftX, ix);
                                    rightX = Math.max(rightX, ix);
                                }
                            }
                        }
                        if (leftX < rightX) {
                            leftX = Math.max(0, leftX);
                            rightX = Math.min(screenW, rightX);
                            gfx.fill(leftX, row, rightX, row + 1, fillColor);
                        }
                    }
                }

                // === CONFIDENCE LABEL at center of highlight ===
                double[] centerScreen = worldToScreen(centerX, 64, centerZ,
                    camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                    fScale, aspect, screenW, screenH);
                if (centerScreen != null) {
                    int cx = (int) centerScreen[0];
                    int cy = (int) centerScreen[1];
                    String label = chunk.getConfidence() + "%";
                    int tw = mc.font.width(label);
                    // Background box
                    gfx.fill(cx - tw / 2 - 2, cy - 6, cx + tw / 2 + 2, cy + 6, 0xCC000000);
                    gfx.text(mc.font, label, cx - tw / 2, cy - 4, 0xFFFF4444);
                }
            }

            // === VERTICAL BEAM — solid red line through center ===
            double[] beamTop = worldToScreen(centerX, 320, centerZ,
                camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                fScale, aspect, screenW, screenH);
            double[] beamBot = worldToScreen(centerX, 0, centerZ,
                camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                fScale, aspect, screenW, screenH);

            int beamColor = chunk.score >= 150 ? 0x99FF0000 : 0x66FF2222;

            if (beamTop != null && beamBot != null) {
                drawSolidLine(gfx, (int)beamTop[0], (int)beamTop[1],
                    (int)beamBot[0], (int)beamBot[1], beamColor, screenW, screenH);
            } else if (beamTop != null || beamBot != null) {
                double[] vis = beamTop != null ? beamTop : beamBot;
                int ex = (int)vis[0];
                // 2px wide solid vertical beam
                gfx.fill(Math.max(0, ex - 1), 0, Math.min(screenW, ex + 1), screenH, beamColor);
            }
        }
    }

    /**
     * Project world coordinates to screen using MC camera math.
     */
    private double[] worldToScreen(double worldX, double worldY, double worldZ,
                                    double camX, double camY, double camZ,
                                    double sinYaw, double cosYaw,
                                    double sinPitch, double cosPitch,
                                    double fScale, double aspect,
                                    int screenW, int screenH) {
        double dx = worldX - camX;
        double dy = worldY - camY;
        double dz = worldZ - camZ;

        double xAfterYaw = dx * cosYaw + dz * sinYaw;
        double zAfterYaw = -dx * sinYaw + dz * cosYaw;

        double camY2 = dy * cosPitch + zAfterYaw * sinPitch;
        double camZ2 = -dy * sinPitch + zAfterYaw * cosPitch;

        if (camZ2 <= 0.5) return null;

        double ndcX = -xAfterYaw / camZ2 * fScale / aspect;
        double ndcY = -camY2 / camZ2 * fScale;

        double sx = (ndcX * 0.5 + 0.5) * screenW;
        double sy = (ndcY * 0.5 + 0.5) * screenH;

        if (sx < -300 || sx > screenW + 300 || sy < -300 || sy > screenH + 300) return null;

        return new double[]{sx, sy};
    }

    /**
     * SOLID line — draws EVERY pixel, not every 3rd.
     * 2px thick for visibility.
     */
    private void drawSolidLine(GuiGraphicsExtractor gfx, int x1, int y1, int x2, int y2,
                                int color, int screenW, int screenH) {
        int dx = Math.abs(x2 - x1);
        int dy = Math.abs(y2 - y1);
        int steps = Math.max(dx, dy);
        if (steps == 0) return;
        if (steps > 3000) return; // safety

        float stepX = (float)(x2 - x1) / steps;
        float stepY = (float)(y2 - y1) / steps;

        // Draw EVERY pixel (i += 1), 2px thick
        for (int i = 0; i < steps; i++) {
            int px = (int)(x1 + stepX * i);
            int py = (int)(y1 + stepY * i);
            if (px >= 0 && px < screenW && py >= 0 && py < screenH) {
                gfx.fill(px - 1, py - 1, px + 1, py + 1, color);
            }
        }
    }
}
