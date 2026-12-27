package com.playermod.render;

import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BaseFinder.BypassState;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v20.0 — Specter-style entity ID detection display.
 *
 * Shows:
 * - Scanning status with entity counter + rate
 * - Detection with sign count and age
 * - Direction arrows to find location
 * - Pinpoint with DIG DOWN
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

        // RTP timer — bottom left, always visible after RTP
        int rtpSecs = finder.getRtpElapsedSecs();
        if (rtpSecs > 0) {
            int mins = rtpSecs / 60;
            int secs = rtpSecs % 60;
            String timer = mins > 0 ? mins + "m" + String.format("%02d", secs) + "s" : rtpSecs + "s";
            int tw = font.width(timer);
            gfx.fill(2, screenH - 14, tw + 8, screenH - 2, BG);
            gfx.text(font, timer, 5, screenH - 12, GRAY);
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
        boolean landing = finder.isLandingMode();
        boolean spawnTracking = finder.isSpawnRateTracking();

        if (landing) {
            // Show countdown during landing
            int secsLeft = finder.getLandingSecsLeft();
            String msg = secsLeft + "s";
            int w = font.width(msg);
            int x = screenW / 2 - w / 2;
            gfx.fill(x - 4, 22, x + w + 4, 34, BG);
            gfx.text(font, msg, x, 24, GRAY);
        } else if (spawnTracking) {
            // Show spawn rate tracking countdown — small indicator
            int secsLeft = finder.getSpawnTrackSecsLeft();
            int newSpawns = finder.getNewSpawnsTotal();
            String msg = secsLeft + "s +" + newSpawns;
            int w = font.width(msg);
            int x = screenW / 2 - w / 2;
            gfx.fill(x - 4, 22, x + w + 4, 34, BG);
            gfx.text(font, msg, x, 24, CYAN);
        }

        // Auto-RTP counter only
        if (finder.isAutoRtpEnabled()) {
            String artp = "#" + finder.getAutoRtpCount();
            int aw = font.width(artp);
            int yOff = (landing || spawnTracking) ? 36 : 22;
            gfx.fill(screenW / 2 - aw / 2 - 3, yOff, screenW / 2 + aw / 2 + 3, yOff + 12, BG);
            gfx.text(font, artp, screenW / 2 - aw / 2, yOff + 2, GREEN);
        }
    }

    // ===== NOTHING =====
    private void renderNothingIndicator(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font, int screenW) {
        if (finder.isAutoRtpEnabled()) {
            // Auto-RTP: just show count, no text clutter
            String artp = "#" + finder.getAutoRtpCount();
            int aw = font.width(artp);
            gfx.fill(screenW / 2 - aw / 2 - 3, 22, screenW / 2 + aw / 2 + 3, 34, BG);
            gfx.text(font, artp, screenW / 2 - aw / 2, 24, CYAN);
        }
        // No auto-RTP: show nothing, just RTP manually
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

        // Get best find info
        String ageStr = "";
        int signCount = 0;
        for (BaseFinder.FindRecord find : finder.getFinds()) {
            if (find.signCount > signCount) {
                signCount = find.signCount;
                if (find.maxAgeSeconds > 60) {
                    ageStr = "  " + (int)(find.maxAgeSeconds / 60) + "min old";
                } else {
                    ageStr = "  " + (int)find.maxAgeSeconds + "s old";
                }
            }
        }

        // Show PLAYER (moving/memory) or just confidence
        String typeLabel = "PLAYER";
        int labelColor = YELLOW;
        if (finder.isPlayerMoving()) {
            typeLabel = "PLAYER MOVING";
            labelColor = GREEN;
        } else if (finder.isRtpMemoryMatch()) {
            typeLabel = "PLAYER";
            labelColor = GREEN;
        }
        int methods = finder.getMethodsTriggered();
        String methodStr = methods > 1 ? " [" + methods + " methods]" : "";
        String label1 = typeLabel + " " + conf + "%" + methodStr;
        String label2 = dist + "m  " + signCount + " signs" + ageStr;

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, labelColor, BEAM_WEAK);

        // Bottom info
        String extra = "";
        if (finder.isRtpMemoryMatch()) extra = " [SEEN BEFORE x" + (finder.getRtpMemoryMatchCount() + 1) + "]";
        if (finder.hasChunkTimingHit()) extra += " \u26a1FAST";
        String spread = "Fly toward arrows  (" + (int) finder.getBypassSpreadRadius() + "m spread)" + extra;
        int sw = font.width(spread);
        gfx.fill(screenW / 2 - sw / 2 - 4, screenH - 30, screenW / 2 + sw / 2 + 4, screenH - 16, BG);
        gfx.text(font, spread, screenW / 2 - sw / 2, screenH - 28, finder.isRtpMemoryMatch() ? GREEN : GRAY);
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

        String typeLabel = finder.isPlayerMoving() ? "PLAYER MOVING" :
                           finder.isRtpMemoryMatch() ? "PLAYER" : "PLAYER";
        int lc = finder.isPlayerMoving() ? GREEN : CYAN;
        int methods = finder.getMethodsTriggered();
        String methodStr = methods > 1 ? " [" + methods + "M]" : "";
        String label1 = typeLabel + " " + conf + "%" + methodStr;
        String label2 = dist + "m  narrowing";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, lc, BEAM_STRONG);

        int spreadVal = (int) finder.getBypassSpreadRadius();
        String extra2 = "";
        if (finder.isRtpMemoryMatch()) extra2 = " [SEEN x" + (finder.getRtpMemoryMatchCount() + 1) + "]";
        if (finder.isPlayerMoving()) extra2 += " MOVING";
        String info = "Narrowing...  " + spreadVal + "m spread" + extra2;
        int iw = font.width(info);
        gfx.fill(screenW / 2 - iw / 2 - 4, screenH - 30, screenW / 2 + iw / 2 + 4, screenH - 16, BG);
        gfx.text(font, info, screenW / 2 - iw / 2, screenH - 28, finder.isPlayerMoving() ? GREEN : YELLOW);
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

        String typeLabel = finder.isPlayerMoving() ? "PLAYER MOVING" : "PLAYER";
        int methods = finder.getMethodsTriggered();
        String methodStr = methods > 1 ? " [" + methods + "M]" : "";
        String label1 = typeLabel + " " + conf + "%" + methodStr;
        String label2 = dist + "m  \u279c DIG DOWN";
        if (finder.isCentroidLocked()) label2 += "  \u25c9";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, GREEN, BEAM_PIN);

        // Pulsing "BELOW" indicator with extra info
        double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.1);
        int bgAlpha = (int)(0xAA * pulse);
        String below = "\u2193\u2193\u2193 DIG DOWN \u2193\u2193\u2193";
        if (finder.isRtpMemoryMatch()) below = "\u2193\u2193\u2193 PLAYER BELOW x" + (finder.getRtpMemoryMatchCount() + 1) + " \u2193\u2193\u2193";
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

        double animPhase = (frameCount % 40) / 40.0;

        int floorY = screenH - 52;
        int centerX = screenW / 2;

        if (Math.abs(relativeAngle) <= 100) {
            double screenOffset = (relativeAngle / 90.0) * (screenW / 3.0);
            int arrowX = centerX + (int) screenOffset;
            arrowX = Math.max(30, Math.min(arrowX, screenW - 30));

            for (int i = 0; i < 5; i++) {
                double t = (i + animPhase) / 5.0;
                int chevY = floorY - (int)(t * 28);
                double fade = 1.0 - (i * 0.18);
                int alpha = (int)(200 * fade);
                if (alpha < 40) alpha = 40;
                int chevColor = (alpha << 24) | (color & 0x00FFFFFF);
                int halfW = 8 - i;
                if (halfW < 3) halfW = 3;

                gfx.fill(arrowX - halfW, chevY + 3, arrowX - 1, chevY + 5, chevColor);
                gfx.fill(arrowX + 1, chevY + 3, arrowX + halfW, chevY + 5, chevColor);
                gfx.fill(arrowX - 1, chevY, arrowX + 1, chevY + 3, chevColor);
            }

            var font = mc.font;
            String distTxt = (int) dist + "m";
            int tw = font.width(distTxt);
            gfx.text(font, distTxt, arrowX - tw / 2, floorY + 4, (0xCC << 24) | (color & 0x00FFFFFF));

        } else {
            var font = mc.font;
            String turnMsg;
            if (relativeAngle > 0) {
                turnMsg = "\u00ab\u00ab TURN LEFT  " + (int) dist + "m";
            } else {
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

                double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.07);
                int beamAlpha = (int)(((beamColor >> 24) & 0xFF) * pulse);
                int pulsedBeam = (beamAlpha << 24) | (beamColor & 0x00FFFFFF);

                double bDist = finder.getDistanceTo(
                    mc.player != null ? mc.player.getX() : camX,
                    mc.player != null ? mc.player.getZ() : camZ);
                int beamW = bDist < 32 ? 3 : bDist < 64 ? 2 : 1;

                gfx.fill(sx - beamW, 0, sx + beamW, screenH, pulsedBeam);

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
