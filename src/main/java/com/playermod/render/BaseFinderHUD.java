package com.playermod.render;

import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BaseFinder.BypassState;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v19.0 — LOCKED PINPOINT + STABLE DISPLAY.
 *
 * v19 improvements:
 * - LOCKED centroid: pinpoint stays in place, no drifting
 * - STABLE confidence: EMA smoothing, no jumping numbers
 * - Travel chamber filter shown in HUD
 * - Cleaner labels
 *
 * NO corner HUD, NO status bars, NO screen-edge arrows.
 */
public class BaseFinderHUD {

    private static final int WHITE    = 0xFFFFFFFF;
    private static final int GRAY     = 0xFFAAAAAA;
    private static final int GREEN    = 0xFF55FF55;
    private static final int YELLOW   = 0xFFFFFF55;
    private static final int ORANGE   = 0xFFFFAA00;
    private static final int RED      = 0xFFFF5555;
    private static final int CYAN     = 0xFF55FFFF;
    private static final int BG       = 0x88000000;
    private static final int BEAM_WEAK   = 0x44AACCFF;
    private static final int BEAM_STRONG = 0x77AAFFCC;
    private static final int BEAM_PIN    = 0x9955FF55;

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
                renderFloorArrows(gfx, mc, playerX, playerZ, yaw, screenW, screenH, YELLOW, 0xFFFFCC00);
                break;

            case NARROWING:
                renderNarrowing(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                renderFloorArrows(gfx, mc, playerX, playerZ, yaw, screenW, screenH, CYAN, 0xFF00CCCC);
                break;

            case PINPOINTED:
                renderPinpointed(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                renderFloorArrows(gfx, mc, playerX, playerZ, yaw, screenW, screenH, GREEN, 0xFF00CC00);
                break;
        }

        // "fly lower" indicator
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
        int mem = finder.getMemorySize();
        String msg = "Scanning...  " + scanned + " chunks";
        if (mem > 0) msg += "  +" + mem + " memory";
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
        int cluster = finder.getClusterSize();

        boolean moving = finder.isPlayerMovementDetected();
        // v19.4: Signal detected = dig down
        String label1 = moving ? "PLAYER " + conf + "%" : "BYPASS " + conf + "%";
        String label2 = dist + "m";
        if (cluster > 1) label2 += "  [" + cluster + "]";
        if (moving) label2 += "  \u279c LIVE";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, YELLOW, BEAM_WEAK);

        String spread = "Fly toward arrows  (" + (int) finder.getBypassSpreadRadius() + "m spread)";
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

        boolean moving = finder.isPlayerMovementDetected();
        // v19.4: Narrowing = keep flying toward
        String label1 = moving ? "PLAYER " + conf + "%" : "BYPASS " + conf + "%";
        String label2 = dist + "m  narrowing";
        if (moving) label2 += "  \u279c LIVE";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, CYAN, BEAM_STRONG);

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

        boolean moving = finder.isPlayerMovementDetected();
        boolean guaranteed = finder.hasGuaranteedBlocks();
        boolean soundDetected = finder.isSoundPlayerDetected();
        String label1;
        if (soundDetected) {
            // SOUND = 100% player, exact coordinates from sound packet
            label1 = "PLAYER " + conf + "%";
        } else if (moving) {
            // Movement detected = 100% player there right now
            label1 = "PLAYER " + conf + "%";
        } else if (guaranteed) {
            // Beacon/conduit/lodestone = player-built, likely unraided
            label1 = "BASE " + conf + "%";
        } else {
            // v19.4: Signal = dig down and check, like every other client
            label1 = "BYPASS " + conf + "%";
        }
        String label2 = dist + "m";
        if (soundDetected) label2 += "  \u279c SOUND";
        else if (moving) label2 += "  \u279c LIVE";
        else if (guaranteed) label2 += "  \u279c UNRAIDED";
        else label2 += "  \u279c DIG";
        if (finder.isCentroidLocked()) label2 += "  \u25c9"; // locked indicator

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, GREEN, BEAM_PIN);

        // Pulsing "BELOW" indicator
        double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.1);
        int bgAlpha = (int)(0xAA * pulse);
        String below = "\u2193\u2193\u2193 BELOW \u2193\u2193\u2193";
        int bw = font.width(below);
        gfx.fill(screenW / 2 - bw / 2 - 6, screenH - 32, screenW / 2 + bw / 2 + 6, screenH - 14,
            (bgAlpha << 24) | 0x004400);
        gfx.text(font, below, screenW / 2 - bw / 2, screenH - 28, GREEN);
    }

    // ===== FLOOR ARROWS (TRAIL) =====
    private void renderFloorArrows(GuiGraphicsExtractor gfx, Minecraft mc,
                                    double playerX, double playerZ,
                                    float playerYaw, int screenW, int screenH,
                                    int color, int dimColor) {
        double dist = finder.getDistanceTo(playerX, playerZ);
        if (dist < 5) return;

        double dx = finder.getBypassCentroidX() - playerX;
        double dz = finder.getBypassCentroidZ() - playerZ;

        double worldAngle = Math.toDegrees(Math.atan2(-dx, dz));
        double relativeAngle = worldAngle - playerYaw;
        while (relativeAngle > 180) relativeAngle -= 360;
        while (relativeAngle < -180) relativeAngle += 360;

        // Animation phase
        double animPhase = (frameCount % 40) / 40.0; // 0-1 cycle every 2 seconds

        // Floor area: above hotbar
        int floorY = screenH - 52;
        int centerX = screenW / 2;

        if (Math.abs(relativeAngle) <= 100) {
            // Target is roughly in front

            double screenOffset = (relativeAngle / 90.0) * (screenW / 3.0);
            int arrowX = centerX + (int) screenOffset;
            arrowX = Math.max(30, Math.min(arrowX, screenW - 30));

            // Draw TRAIL of 5 chevrons, animated moving forward
            for (int i = 0; i < 5; i++) {
                double t = (i + animPhase) / 5.0;
                int chevY = floorY - (int)(t * 28);

                // Fade based on position (front = bright, back = dim)
                double fade = 1.0 - (i * 0.18);
                int alpha = (int)(200 * fade);
                if (alpha < 40) alpha = 40;
                int chevColor = (alpha << 24) | (color & 0x00FFFFFF);

                // Size decreases toward front (perspective)
                int halfW = 8 - i;
                if (halfW < 3) halfW = 3;

                // Draw V-shaped chevron
                // Left arm
                gfx.fill(arrowX - halfW, chevY + 3, arrowX - 1, chevY + 5, chevColor);
                // Right arm
                gfx.fill(arrowX + 1, chevY + 3, arrowX + halfW, chevY + 5, chevColor);
                // Point (tip of V)
                gfx.fill(arrowX - 1, chevY, arrowX + 1, chevY + 3, chevColor);
            }

            // Distance marker
            var font = mc.font;
            String distTxt = (int) dist + "m";
            int tw = font.width(distTxt);
            int distAlpha = 0xCC;
            gfx.text(font, distTxt, arrowX - tw / 2, floorY + 4, (distAlpha << 24) | (color & 0x00FFFFFF));

        } else {
            // Target is behind — show TURN indicator
            var font = mc.font;
            String turnMsg;
            if (relativeAngle > 0) {
                // Turn left
                turnMsg = "\u00ab\u00ab TURN LEFT  " + (int) dist + "m";
            } else {
                // Turn right
                turnMsg = "TURN RIGHT \u00bb\u00bb  " + (int) dist + "m";
            }
            int tw = font.width(turnMsg);
            gfx.fill(centerX - tw / 2 - 4, floorY - 2, centerX + tw / 2 + 4, floorY + 12, BG);
            gfx.text(font, turnMsg, centerX - tw / 2, floorY, ORANGE);
        }
    }

    // ===== PROJECTED LABEL + BEAM =====
    private void renderProjectedLabel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double worldX, double worldY, double worldZ,
                                       int screenW, int screenH,
                                       String line1, String line2, int color,
                                       int beamColor) {

        double dx = worldX - camX;
        double dy = worldY - camY;
        double dz = worldZ - camZ;

        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);

        double rotX = dx * Math.cos(-yawRad) - dz * Math.sin(-yawRad);
        double rotZ = dx * Math.sin(-yawRad) + dz * Math.cos(-yawRad);
        double rotY = dy;

        double viewZ = rotZ * Math.cos(-pitchRad) - rotY * Math.sin(-pitchRad);
        double viewY = rotZ * Math.sin(-pitchRad) + rotY * Math.cos(-pitchRad);
        double viewX = rotX;

        if (viewZ > 0) {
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

                // Pulsing beam
                double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.07);
                int beamAlpha = (int)(((beamColor >> 24) & 0xFF) * pulse);
                int pulsedBeam = (beamAlpha << 24) | (beamColor & 0x00FFFFFF);

                // Beam width based on distance (closer = wider)
                double dist = finder.getDistanceTo(
                    mc.player != null ? mc.player.getX() : camX,
                    mc.player != null ? mc.player.getZ() : camZ);
                int beamW = dist < 32 ? 3 : dist < 64 ? 2 : 1;

                gfx.fill(sx - beamW, 0, sx + beamW, screenH, pulsedBeam);

                // Label
                int w1 = font.width(line1);
                int w2 = font.width(line2);
                int maxW = Math.max(w1, w2);

                gfx.fill(sx - maxW / 2 - 4, sy - 3, sx + maxW / 2 + 4, sy + 23, BG);
                gfx.text(font, line1, sx - w1 / 2, sy, color);
                gfx.text(font, line2, sx - w2 / 2, sy + 11, GRAY);
            }
        }
    }
}
