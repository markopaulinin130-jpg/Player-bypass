package com.playermod.render;

import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BaseFinder.BypassState;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v17 — Specter-style bypass + floor arrows.
 *
 * v17 changes:
 * - FLOOR ARROWS: Chevron arrows rendered at bottom of screen pointing toward target
 *   Like arrows painted on the ground showing which way to fly
 * - Better beam rendering with pulsing intensity
 * - Improved projected labels
 *
 * NO corner HUD, NO status bars, NO screen-edge arrows.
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
                renderFloorArrows(gfx, font, mc, playerX, playerZ, yaw, screenW, screenH, YELLOW);
                break;

            case NARROWING:
                renderNarrowing(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                renderFloorArrows(gfx, font, mc, playerX, playerZ, yaw, screenW, screenH, CYAN);
                break;

            case PINPOINTED:
                renderPinpointed(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                renderFloorArrows(gfx, font, mc, playerX, playerZ, yaw, screenW, screenH, GREEN);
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
        int dist = (int) finder.getDistanceTo(playerX, playerZ);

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
        int dist = (int) finder.getDistanceTo(playerX, playerZ);

        String label1 = "Possible " + conf + "%";
        String label2 = dist + "m";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, CYAN, BEAM_STRONG);

        // Show narrowing progress
        int spreadVal = (int) finder.getBypassSpreadRadius();
        String info = "Narrowing...  " + spreadVal + "m spread";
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
        int dist = (int) finder.getDistanceTo(playerX, playerZ);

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

    // ===== FLOOR ARROWS =====
    /**
     * Renders chevron arrows at the bottom portion of the screen that look like
     * they're painted on the ground, pointing toward the target.
     * Uses player yaw to calculate relative direction.
     */
    private void renderFloorArrows(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                    Minecraft mc, double playerX, double playerZ,
                                    float playerYaw, int screenW, int screenH,
                                    int color) {
        double dist = finder.getDistanceTo(playerX, playerZ);
        if (dist < 8) return; // Too close, no arrows needed

        // Calculate angle from player to target relative to player's facing direction
        double dx = finder.getBypassCentroidX() - playerX;
        double dz = finder.getBypassCentroidZ() - playerZ;

        // Minecraft yaw: 0 = south (+Z), 90 = west (-X), 180/-180 = north (-Z), -90 = east (+X)
        double worldAngle = Math.toDegrees(Math.atan2(-dx, dz)); // angle in MC coords
        double relativeAngle = worldAngle - playerYaw; // relative to where player is looking

        // Normalize to -180..180
        while (relativeAngle > 180) relativeAngle -= 360;
        while (relativeAngle < -180) relativeAngle += 360;

        // Convert relative angle to screen position
        // -90 = left side, 0 = center, +90 = right side
        // Beyond ±90 = behind player

        // Pulsing animation
        double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.08);
        int alpha = (int)(180 * pulse);
        int arrowColor = (alpha << 24) | (color & 0x00FFFFFF);
        int arrowColorDim = ((alpha / 2) << 24) | (color & 0x00FFFFFF);

        // Floor area: bottom 25% of screen, above hotbar
        int floorTop = screenH - 55;
        int floorBottom = screenH - 35;
        int centerX = screenW / 2;

        if (Math.abs(relativeAngle) <= 120) {
            // Target is roughly in front — show chevron arrows on the floor

            // Map angle to screen X position
            // ±90 degrees maps to ±screenW/3
            double screenOffset = (relativeAngle / 90.0) * (screenW / 3.0);
            int arrowX = centerX + (int) screenOffset;
            arrowX = Math.max(20, Math.min(arrowX, screenW - 20));

            // Draw 3 chevron arrows (>>>) pointing toward the target
            // Chevrons are "V" shapes rotated to point in the right direction
            for (int i = 0; i < 3; i++) {
                int offsetY = i * 7;
                int chevronColor = i == 0 ? arrowColor : arrowColorDim;

                // Forward chevrons: top of floor area, stacked down
                // Each chevron: two lines forming a "V" pointing forward
                int cy = floorTop + offsetY;

                // Draw "V" pointing toward the target direction
                // Left arm of V
                gfx.fill(arrowX - 6 - i, cy, arrowX - 1, cy + 2, chevronColor);
                // Right arm of V
                gfx.fill(arrowX + 1, cy, arrowX + 6 + i, cy + 2, chevronColor);
                // Point of V
                gfx.fill(arrowX - 1, cy + 2, arrowX + 1, cy + 4, chevronColor);
            }

            // Distance text below arrows
            String distText = (int) dist + "m";
            int tw = font.width(distText);
            gfx.text(font, distText, arrowX - tw / 2, floorBottom - 2, arrowColor);

        } else {
            // Target is behind — show "BEHIND" indicator with left/right hint
            String behindMsg;
            int behindColor;
            if (relativeAngle > 0) {
                behindMsg = "\u2190 BEHIND  " + (int) dist + "m";
                behindColor = ORANGE;
            } else {
                behindMsg = "BEHIND \u2192  " + (int) dist + "m";
                behindColor = ORANGE;
            }
            int bw = font.width(behindMsg);
            gfx.fill(centerX - bw / 2 - 4, floorTop, centerX + bw / 2 + 4, floorTop + 14, BG);
            gfx.text(font, behindMsg, centerX - bw / 2, floorTop + 2, behindColor);
        }

        // Compass-style direction text at top of floor area
        String dirChar = getCompassDir(relativeAngle);
        int dcw = font.width(dirChar);
        gfx.text(font, dirChar, centerX - dcw / 2, floorTop - 10, arrowColorDim);
    }

    private String getCompassDir(double relAngle) {
        if (Math.abs(relAngle) <= 20) return "\u2191"; // ahead
        if (relAngle > 20 && relAngle <= 70) return "\u2196"; // front-left
        if (relAngle > 70 && relAngle <= 110) return "\u2190"; // left
        if (relAngle > 110) return "\u2199"; // back-left
        if (relAngle < -20 && relAngle >= -70) return "\u2197"; // front-right
        if (relAngle < -70 && relAngle >= -110) return "\u2192"; // right
        return "\u2198"; // back-right
    }

    /**
     * Renders a projected label at a world position with a vertical beam line.
     * Off-screen targets are silently skipped.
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

                // Draw vertical beam line (pulsing)
                double pulse = 0.7 + 0.3 * Math.sin(frameCount * 0.06);
                int beamAlpha = (int)(((beamColor >> 24) & 0xFF) * pulse);
                int pulsedBeam = (beamAlpha << 24) | (beamColor & 0x00FFFFFF);
                gfx.fill(sx - 1, 0, sx + 1, screenH, pulsedBeam);

                // Draw label
                int w1 = font.width(line1);
                int w2 = font.width(line2);
                int maxW = Math.max(w1, w2);

                gfx.fill(sx - maxW / 2 - 3, sy - 2, sx + maxW / 2 + 3, sy + 22, BG);
                gfx.text(font, line1, sx - w1 / 2, sy, color);
                gfx.text(font, line2, sx - w2 / 2, sy + 11, GRAY);
            }
        }
        // Off-screen → floor arrows handle direction
    }
}
