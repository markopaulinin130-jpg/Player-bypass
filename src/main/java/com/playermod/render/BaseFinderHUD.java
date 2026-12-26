package com.playermod.render;

import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BaseFinder.BypassState;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v16 — Specter-style bypass chunk workflow display.
 *
 * Shows bypass state progression:
 * - SCANNING: "Scanning..." at top center
 * - NOTHING: "No signal — RTP" briefly shown
 * - BYPASS_DETECTED: Beam + "Bypass chunk!" label
 * - NARROWING: Beam + "Possible XX% YYm" (like Specter)
 * - PINPOINTED: Strong beam + "Player XX% YYm" + "BELOW"
 *
 * NO corner HUD, NO status bars, NO arrows.
 */
public class BaseFinderHUD {

    // ARGB colors
    private static final int WHITE    = 0xFFFFFFFF;
    private static final int GRAY     = 0xFFAAAAAA;
    private static final int GREEN    = 0xFF55FF55;
    private static final int YELLOW   = 0xFFFFFF55;
    private static final int ORANGE   = 0xFFFFAA00;
    private static final int RED      = 0xFFFF5555;
    private static final int CYAN     = 0xFF55FFFF;
    private static final int BG       = 0x88000000;
    private static final int BEAM_WEAK   = 0x33AACCFF;
    private static final int BEAM_STRONG = 0x66AAFFCC;
    private static final int BEAM_PIN    = 0x8855FF55;

    private final BaseFinder finder = BaseFinder.getInstance();

    public void render(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        var font = mc.font;
        int screenW = mc.getWindow().getGuiScaledWidth();
        int screenH = mc.getWindow().getGuiScaledHeight();

        Camera camera = mc.gameRenderer.mainCamera();
        double camX = camera.position().x;
        double camY = camera.position().y;
        double camZ = camera.position().z;
        float yaw = camera.yRot();
        float pitch = camera.xRot();

        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        BypassState state = finder.getBypassState();

        switch (state) {
            case SCANNING:
                renderScanningIndicator(gfx, font, screenW);
                break;

            case NOTHING:
                if (finder.getNothingDisplayTicks() > 0) {
                    renderNothingIndicator(gfx, font, screenW);
                }
                break;

            case BYPASS_DETECTED:
                renderBypassDetected(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                break;

            case NARROWING:
                renderNarrowing(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                break;

            case PINPOINTED:
                renderPinpointed(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                break;
        }

        // "fly lower" indicator (any detection state)
        if (state == BypassState.BYPASS_DETECTED || state == BypassState.NARROWING || state == BypassState.PINPOINTED) {
            if (mc.player.getY() > 90) {
                String flyMsg = "\u2193 " + (int)(mc.player.getY() - 64) + "m  fly lower";
                int fw = font.width(flyMsg);
                gfx.fill(screenW / 2 - fw / 2 - 4, 2, screenW / 2 + fw / 2 + 4, 16, BG);
                gfx.text(font, flyMsg, screenW / 2 - fw / 2, 4, CYAN);
            }
        }
    }

    // ===== SCANNING =====
    private void renderScanningIndicator(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font, int screenW) {
        int scanned = finder.getTotalScanned();
        String msg = "Scanning...  " + scanned + " chunks";
        int w = font.width(msg);
        int x = screenW / 2 - w / 2;
        gfx.fill(x - 4, 20, x + w + 4, 34, BG);
        gfx.text(font, msg, x, 22, GRAY);
    }

    // ===== NOTHING =====
    private void renderNothingIndicator(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font, int screenW) {
        String msg = "No signal \u2014 RTP";
        int w = font.width(msg);
        int x = screenW / 2 - w / 2;
        gfx.fill(x - 4, 20, x + w + 4, 34, BG);
        gfx.text(font, msg, x, 22, ORANGE);
    }

    // ===== BYPASS DETECTED =====
    private void renderBypassDetected(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        double targetX = finder.getBypassCentroidX();
        double targetZ = finder.getBypassCentroidZ();
        int conf = finder.getBypassConfidence();
        int dist = (int) Math.sqrt(
            (targetX - playerX) * (targetX - playerX) +
            (targetZ - playerZ) * (targetZ - playerZ));

        String label1 = "Bypass chunk!";
        String label2 = conf + "%  " + dist + "m";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, YELLOW, BEAM_WEAK);

        // Show spread info
        String spread = "Fly around to narrow  (" + (int) finder.getBypassSpreadRadius() + "m spread)";
        int sw = font.width(spread);
        gfx.fill(screenW / 2 - sw / 2 - 4, screenH - 30, screenW / 2 + sw / 2 + 4, screenH - 16, BG);
        gfx.text(font, spread, screenW / 2 - sw / 2, screenH - 28, GRAY);
    }

    // ===== NARROWING =====
    private void renderNarrowing(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                  Minecraft mc, Camera camera,
                                  double camX, double camY, double camZ,
                                  float yaw, float pitch,
                                  double playerX, double playerZ,
                                  int screenW, int screenH) {
        double targetX = finder.getBypassCentroidX();
        double targetZ = finder.getBypassCentroidZ();
        int conf = finder.getBypassConfidence();
        int dist = (int) Math.sqrt(
            (targetX - playerX) * (targetX - playerX) +
            (targetZ - playerZ) * (targetZ - playerZ));

        String label1 = "Possible " + conf + "%";
        String label2 = dist + "m";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, CYAN, BEAM_STRONG);

        // Show narrowing progress
        int spread = (int) finder.getBypassSpreadRadius();
        String info = "Narrowing...  " + spread + "m spread";
        int iw = font.width(info);
        gfx.fill(screenW / 2 - iw / 2 - 4, screenH - 30, screenW / 2 + iw / 2 + 4, screenH - 16, BG);
        gfx.text(font, info, screenW / 2 - iw / 2, screenH - 28, YELLOW);
    }

    // ===== PINPOINTED =====
    private void renderPinpointed(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                   Minecraft mc, Camera camera,
                                   double camX, double camY, double camZ,
                                   float yaw, float pitch,
                                   double playerX, double playerZ,
                                   int screenW, int screenH) {
        double targetX = finder.getBypassCentroidX();
        double targetZ = finder.getBypassCentroidZ();
        int conf = finder.getBypassConfidence();
        int dist = (int) Math.sqrt(
            (targetX - playerX) * (targetX - playerX) +
            (targetZ - playerZ) * (targetZ - playerZ));

        String label1 = "Player " + conf + "%";
        String label2 = dist + "m";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, GREEN, BEAM_PIN);

        // "BELOW" indicator at bottom center
        String below = "\u2193 BELOW \u2193";
        int bw = font.width(below);
        gfx.fill(screenW / 2 - bw / 2 - 6, screenH - 30, screenW / 2 + bw / 2 + 6, screenH - 14, 0xAA004400);
        gfx.text(font, below, screenW / 2 - bw / 2, screenH - 28, GREEN);
    }

    /**
     * Renders a projected label at a world position with a vertical beam line.
     * Off-screen targets are silently skipped (no arrows).
     */
    private void renderProjectedLabel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double worldX, double worldY, double worldZ,
                                       int screenW, int screenH,
                                       String line1, String line2, int color,
                                       int beamColor) {

        // Calculate relative position
        double dx = worldX - camX;
        double dy = worldY - camY;
        double dz = worldZ - camZ;

        // Rotate by camera yaw/pitch to get view-space coords
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);

        // Yaw rotation (around Y axis)
        double rotX = dx * Math.cos(-yawRad) - dz * Math.sin(-yawRad);
        double rotZ = dx * Math.sin(-yawRad) + dz * Math.cos(-yawRad);
        double rotY = dy;

        // Pitch rotation (around X axis)
        double viewZ = rotZ * Math.cos(-pitchRad) - rotY * Math.sin(-pitchRad);
        double viewY = rotZ * Math.sin(-pitchRad) + rotY * Math.cos(-pitchRad);
        double viewX = rotX;

        boolean inFront = viewZ > 0;

        if (inFront) {
            // Project to screen
            double fov = mc.options.fov().get();
            double aspect = (double) screenW / screenH;
            double tanHalfFov = Math.tan(Math.toRadians(fov / 2.0));

            double ndcX = viewX / (viewZ * tanHalfFov * aspect);
            double ndcY = viewY / (viewZ * tanHalfFov);

            int sx = (int) ((1.0 - ndcX) * screenW / 2.0);
            int sy = (int) ((1.0 - ndcY) * screenH / 2.0);

            if (sx >= -50 && sx <= screenW + 50 && sy >= -50 && sy <= screenH + 50) {
                sx = Math.max(10, Math.min(sx, screenW - 10));
                sy = Math.max(20, Math.min(sy, screenH - 40));

                // Draw vertical beam line
                gfx.fill(sx - 1, 0, sx + 1, screenH, beamColor);

                // Draw label
                int w1 = font.width(line1);
                int w2 = font.width(line2);
                int maxW = Math.max(w1, w2);

                gfx.fill(sx - maxW / 2 - 3, sy - 2, sx + maxW / 2 + 3, sy + 22, BG);
                gfx.text(font, line1, sx - w1 / 2, sy, color);
                gfx.text(font, line2, sx - w2 / 2, sy + 11, GRAY);
            }
        }
        // Off-screen → silently skipped
    }
}
