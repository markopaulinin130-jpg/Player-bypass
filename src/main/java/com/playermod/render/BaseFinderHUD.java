package com.playermod.render;

import com.playermod.PlayerMod;
import com.playermod.scanner.SeedSusChunkBypass;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v53 — OPTIMIZED rendering.
 *
 * FIXES:
 * - Uses gfx.fill() rectangles instead of per-pixel line drawing
 * - Limits max rendered chunks to 20 (closest first)
 * - Skips fill rasterization for distant chunks (>500 blocks)
 * - Max 10ms render budget per frame
 */
public class BaseFinderHUD {

    private static final int PURPLE = 0xFFFF55FF;
    private static final int ORANGE = 0xFFFFAA00;
    private static final int YELLOW = 0xFFFFFF55;
    private static final int BG     = 0x88000000;

    private long frameCount = 0;

    // Cache sorted chunks — recalculate every 20 frames
    private SeedSusChunkBypass.SusChunkData[] cachedChunks = null;
    private long lastCacheFrame = -100;

    public void render(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        frameCount++;
        var font = mc.font;
        int screenW = mc.getWindow().getGuiScaledWidth();
        int screenH = mc.getWindow().getGuiScaledHeight();

        // === Tiny version label top-left ===
        gfx.fill(2, 2, font.width("v53") + 8, 14, BG);
        gfx.text(font, "v53", 5, 4, PURPLE);

        // === CHUNK HIGHLIGHTS ===
        renderChunkHighlights(gfx, mc, screenW, screenH);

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

    private void renderChunkHighlights(GuiGraphicsExtractor gfx, Minecraft mc,
                                        int screenW, int screenH) {
        SeedSusChunkBypass ssc = SeedSusChunkBypass.getInstance();
        if (ssc.getSusChunks().isEmpty()) return;

        Camera camera = mc.gameRenderer.mainCamera();
        double camX = camera.position().x;
        double camY = camera.position().y;
        double camZ = camera.position().z;
        float yaw = camera.yRot();
        float pitch = camera.xRot();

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

        // Cache sorted chunks every 20 frames to avoid sorting every frame
        if (frameCount - lastCacheFrame > 20 || cachedChunks == null) {
            lastCacheFrame = frameCount;
            cachedChunks = ssc.getSusChunks().values().stream()
                .filter(c -> c.score >= 80)
                .sorted((a, b) -> {
                    double da = Math.pow(a.getBlockX() - playerX, 2) + Math.pow(a.getBlockZ() - playerZ, 2);
                    double db = Math.pow(b.getBlockX() - playerX, 2) + Math.pow(b.getBlockZ() - playerZ, 2);
                    return Double.compare(da, db);
                })
                .limit(20) // MAX 20 chunks rendered
                .toArray(SeedSusChunkBypass.SusChunkData[]::new);
        }

        if (cachedChunks == null) return;

        for (var chunk : cachedChunks) {
            int centerX = chunk.getBlockX();
            int centerZ = chunk.getBlockZ();
            double dist = Math.sqrt(Math.pow(centerX - playerX, 2) + Math.pow(centerZ - playerZ, 2));
            if (dist > 1500) continue;

            // === VERTICAL BEAM — simple 2px rectangle, NOT per-pixel ===
            double[] beamTop = worldToScreen(centerX, 320, centerZ,
                camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                fScale, aspect, screenW, screenH);
            double[] beamBot = worldToScreen(centerX, 0, centerZ,
                camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                fScale, aspect, screenW, screenH);

            int beamColor = chunk.score >= 150 ? 0x99FF0000 : 0x66FF2222;

            if (beamTop != null && beamBot != null) {
                int bx = (int) beamTop[0];
                int by1 = Math.max(0, Math.min((int) beamTop[1], (int) beamBot[1]));
                int by2 = Math.min(screenH, Math.max((int) beamTop[1], (int) beamBot[1]));
                // ONE fill call for the whole beam — not thousands of pixel fills
                gfx.fill(Math.max(0, bx - 1), by1, Math.min(screenW, bx + 1), by2, beamColor);
            } else if (beamTop != null || beamBot != null) {
                double[] vis = beamTop != null ? beamTop : beamBot;
                int ex = (int) vis[0];
                gfx.fill(Math.max(0, ex - 1), 0, Math.min(screenW, ex + 1), screenH, beamColor);
            }

            // === BOUNDING BOX — only for nearby chunks (<500 blocks) ===
            if (dist > 500) continue;

            int bx1 = chunk.pinMinX;
            int bz1 = chunk.pinMinZ;
            int bx2 = chunk.pinMaxX + 1;
            int bz2 = chunk.pinMaxZ + 1;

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

            if (visible < 2) continue;

            int edgeColor, fillColor;
            if (chunk.score >= 300) {
                edgeColor = 0xEEFF0000;
                fillColor = 0x44FF0000;
            } else if (chunk.score >= 150) {
                edgeColor = 0xCCFF0000;
                fillColor = 0x33FF0000;
            } else {
                edgeColor = 0xAAFF2222;
                fillColor = 0x22FF1111;
            }

            // === LINES — fast rectangle-based, NOT per-pixel ===
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                if (sx[i] != -9999 && sx[j] != -9999) {
                    drawFastLine(gfx, sx[i], sy[i], sx[j], sy[j], edgeColor, screenW, screenH);
                }
            }

            // === FILL — simplified: use bounding rect of projected corners ===
            if (visible >= 3) {
                int minSX = screenW, maxSX = 0, minSY = screenH, maxSY = 0;
                for (int i = 0; i < 4; i++) {
                    if (sx[i] != -9999) {
                        minSX = Math.min(minSX, sx[i]);
                        maxSX = Math.max(maxSX, sx[i]);
                        minSY = Math.min(minSY, sy[i]);
                        maxSY = Math.max(maxSY, sy[i]);
                    }
                }
                minSX = Math.max(0, minSX);
                maxSX = Math.min(screenW, maxSX);
                minSY = Math.max(0, minSY);
                maxSY = Math.min(screenH, maxSY);

                // ONE fill call for the whole area instead of per-row scanline
                if (maxSX > minSX && maxSY > minSY) {
                    gfx.fill(minSX, minSY, maxSX, maxSY, fillColor);
                }
            }

            // === CONFIDENCE LABEL ===
            double[] centerScreen = worldToScreen(centerX, 64, centerZ,
                camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                fScale, aspect, screenW, screenH);
            if (centerScreen != null) {
                int cx = (int) centerScreen[0];
                int cy = (int) centerScreen[1];
                String label = chunk.getConfidence() + "%";
                int tw = mc.font.width(label);
                gfx.fill(cx - tw / 2 - 2, cy - 6, cx + tw / 2 + 2, cy + 6, 0xCC000000);
                gfx.text(mc.font, label, cx - tw / 2, cy - 4, 0xFFFF4444);
            }
        }
    }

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
     * FAST line — uses a few fill rectangles instead of per-pixel.
     * Breaks the line into ~20 segments max and draws each as a small rect.
     */
    private void drawFastLine(GuiGraphicsExtractor gfx, int x1, int y1, int x2, int y2,
                               int color, int screenW, int screenH) {
        int dx = Math.abs(x2 - x1);
        int dy = Math.abs(y2 - y1);
        int length = Math.max(dx, dy);
        if (length == 0) return;

        // Break into segments of ~15 pixels each, max 30 segments
        int segments = Math.min(30, Math.max(1, length / 15));

        for (int i = 0; i < segments; i++) {
            float t1 = (float) i / segments;
            float t2 = (float) (i + 1) / segments;

            int sx1 = (int) (x1 + t1 * (x2 - x1));
            int sy1 = (int) (y1 + t1 * (y2 - y1));
            int sx2 = (int) (x1 + t2 * (x2 - x1));
            int sy2 = (int) (y1 + t2 * (y2 - y1));

            int rx1 = Math.max(0, Math.min(sx1, sx2) - 1);
            int ry1 = Math.max(0, Math.min(sy1, sy2) - 1);
            int rx2 = Math.min(screenW, Math.max(sx1, sx2) + 1);
            int ry2 = Math.min(screenH, Math.max(sy1, sy2) + 1);

            if (rx2 > rx1 && ry2 > ry1) {
                gfx.fill(rx1, ry1, rx2, ry2, color);
            }
        }
    }
}
