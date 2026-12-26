package com.playermod.render;

import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BaseFinder.ChunkResult;
import com.playermod.scanner.BaseFinder.PlayerFind;
import com.playermod.scanner.DugChecker;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.List;

/**
 * BaseFinderHUD v14 — Specter-style projected display.
 *
 * Instead of a list in the corner, renders:
 * - In-world projected labels at detection points ("Possible 1  5%  43m")
 * - Screen-edge arrows for off-screen detections
 * - Vertical beam lines at detection points
 * - Small status bar in corner (scan count + confidence)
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
    private static final int MAGENTA  = 0xFFFF55FF;
    private static final int BG       = 0x88000000;
    private static final int BEAM_COLOR = 0x44AACCFF; // translucent beam

    private static final String[] COMPASS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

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

        // ===== SMALL STATUS BAR (top-left corner) =====
        int sx = 4, sy = 4;
        int lineH = 10;
        int barW = 160;

        gfx.fill(sx - 2, sy - 1, sx + barW, sy + lineH + 1, BG);
        gfx.text(font, "\u00a7l\u00a7dPlayerFinder \u00a7rv14", sx, sy, WHITE);
        sy += lineH + 2;

        // Scan count
        int total = finder.getTotalScanned();
        int spawners = finder.getSpawnerCount();
        gfx.fill(sx - 2, sy - 1, sx + barW, sy + lineH + 1, BG);
        String statsLine = String.format("Scanned: %d", total);
        if (spawners > 0) statsLine += String.format(" | Spawners: %d", spawners);
        gfx.text(font, statsLine, sx, sy, GRAY);
        sy += lineH + 2;

        // Dug check status
        DugChecker dug = finder.getDugChecker();
        if (dug.hasDetection()) {
            int conf = dug.getConfidence();
            int color = conf >= 90 ? GREEN : conf >= 70 ? YELLOW : ORANGE;
            String status = conf >= 90 ? "BASE FOUND" : conf >= 70 ? "Base likely" : "Narrowing...";
            gfx.fill(sx - 2, sy - 1, sx + barW, sy + lineH + 1, BG);
            gfx.text(font, String.format("\u00a76DUG: %s %d%%  R:%.0f  %d chunks",
                status, conf, dug.getNarrowRadius(), dug.getModifiedCount()), sx, sy, color);
            sy += lineH + 2;
        }

        // ===== PROJECTED DETECTIONS =====
        // 1. Dug check centroid (main detection)
        if (dug.hasDetection()) {
            double targetX = dug.getCentroidX();
            double targetZ = dug.getCentroidZ();
            double targetY = 64; // surface level estimate

            int conf = dug.getConfidence();
            int dist = (int) Math.sqrt(
                (targetX - playerX) * (targetX - playerX) +
                (targetZ - playerZ) * (targetZ - playerZ));

            String label1 = String.format("Possible %d%%", conf);
            String label2 = String.format("%dm", dist);

            int color = conf >= 90 ? GREEN : conf >= 70 ? YELLOW : CYAN;

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                targetX, targetY, targetZ, screenW, screenH,
                label1, label2, color, true);
        }

        // 2. Player finds
        List<PlayerFind> finds = finder.getPlayerFinds();
        for (int i = 0; i < finds.size() && i < 5; i++) {
            PlayerFind f = finds.get(i);

            String label1 = String.format("Possible %d  %d%%", f.findNumber, f.confidence);
            String label2 = String.format("%dm", (int) f.distance);

            int color = f.confidence >= 70 ? GREEN : f.confidence >= 40 ? YELLOW : ORANGE;

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                f.blockX, 64, f.blockZ, screenW, screenH,
                label1, label2, color, f.findNumber <= 2);
        }

        // 3. Top chunk targets (if no dug check and no player finds)
        if (!dug.hasDetection() && finds.isEmpty()) {
            List<ChunkResult> results = finder.getTopResults();
            for (int i = 0; i < results.size() && i < 3; i++) {
                ChunkResult r = results.get(i);
                if (r.score < 15) continue;

                String label1 = String.format("Target %d  s:%d", i + 1, r.score);
                String label2 = String.format("%dm", (int) r.distance);

                int color = r.score >= 50 ? GREEN : r.score >= 25 ? YELLOW : ORANGE;

                renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    r.blockX(), 64, r.blockZ(), screenW, screenH,
                    label1, label2, color, false);
            }
        }

        // ===== "FLY LOWER" indicator at top =====
        if (mc.player.getY() > 90 && (dug.hasDetection() || !finds.isEmpty())) {
            String flyMsg = "\u2193 " + (int)(mc.player.getY() - 64) + "m  fly lower";
            int fw = font.width(flyMsg);
            gfx.fill(screenW / 2 - fw / 2 - 4, 2, screenW / 2 + fw / 2 + 4, 16, BG);
            gfx.text(font, flyMsg, screenW / 2 - fw / 2, 4, CYAN);
        }
    }

    /**
     * Renders a Specter-style projected label at a world position.
     * If the target is on-screen: renders floating text + vertical beam line.
     * If off-screen: renders an arrow at the screen edge pointing toward it.
     */
    private void renderProjectedLabel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double worldX, double worldY, double worldZ,
                                       int screenW, int screenH,
                                       String line1, String line2, int color,
                                       boolean drawBeam) {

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

        // viewZ > 0 means in front of camera (MC uses -Z forward, but after rotation Z is forward)
        boolean inFront = viewZ > 0;

        if (inFront) {
            // Project to screen
            double fov = mc.options.fov().get();
            double aspect = (double) screenW / screenH;
            double tanHalfFov = Math.tan(Math.toRadians(fov / 2.0));

            double ndcX = viewX / (viewZ * tanHalfFov * aspect);
            double ndcY = viewY / (viewZ * tanHalfFov);

            // NDC to screen coords (-1..1 → 0..screenW/H)
            int sx = (int) ((1.0 - ndcX) * screenW / 2.0);
            int sy = (int) ((1.0 - ndcY) * screenH / 2.0);

            // Check if on screen (with margin)
            if (sx >= -50 && sx <= screenW + 50 && sy >= -50 && sy <= screenH + 50) {
                // Clamp to screen
                sx = Math.max(10, Math.min(sx, screenW - 10));
                sy = Math.max(20, Math.min(sy, screenH - 40));

                // Draw vertical beam line (Specter-style)
                if (drawBeam) {
                    int beamX = sx;
                    gfx.fill(beamX - 1, 0, beamX + 1, screenH, BEAM_COLOR);
                }

                // Draw label centered at projected position
                int w1 = font.width(line1);
                int w2 = font.width(line2);
                int maxW = Math.max(w1, w2);

                // Background
                gfx.fill(sx - maxW / 2 - 3, sy - 2, sx + maxW / 2 + 3, sy + 22, BG);

                // Text
                gfx.text(font, line1, sx - w1 / 2, sy, color);
                gfx.text(font, line2, sx - w2 / 2, sy + 11, GRAY);

                return;
            }
        }

        // Off-screen or behind camera → draw edge arrow
        // Calculate angle from screen center to target
        double angle;
        if (inFront) {
            angle = Math.atan2(-viewX, viewZ);
        } else {
            // Behind camera — flip
            angle = Math.atan2(viewX, -viewZ);
        }

        // Arrow position on screen edge
        int centerX = screenW / 2;
        int centerY = screenH / 2;
        int margin = 20;

        double cos = Math.cos(angle);
        double sin = Math.sin(angle);

        // Find intersection with screen edge
        double edgeX, edgeY;
        double halfW = centerX - margin;
        double halfH = centerY - margin;

        if (Math.abs(cos) * halfH > Math.abs(sin) * halfW) {
            // Hits top or bottom
            edgeY = sin > 0 ? margin : screenH - margin;
            edgeX = centerX - cos * halfH / Math.abs(sin);
        } else {
            // Hits left or right
            edgeX = cos < 0 ? screenW - margin : margin;
            edgeY = centerY - sin * halfW / Math.abs(cos);
        }

        edgeX = Math.max(margin, Math.min(edgeX, screenW - margin));
        edgeY = Math.max(margin, Math.min(edgeY, screenH - margin));

        int ax = (int) edgeX;
        int ay = (int) edgeY;

        // Draw arrow triangle pointing toward target
        // Simple: draw a small filled diamond/arrow
        int arrowSize = 6;
        double arrowAngle = Math.atan2(centerY - ay, ax - centerX);

        // Draw arrow head
        gfx.fill(ax - arrowSize, ay - arrowSize, ax + arrowSize, ay + arrowSize, color & 0x88FFFFFF);
        // Inner
        gfx.fill(ax - arrowSize + 1, ay - arrowSize + 1, ax + arrowSize - 1, ay + arrowSize - 1, color);

        // Distance label next to arrow
        int dist = (int) Math.sqrt(
            (worldX - mc.player.getX()) * (worldX - mc.player.getX()) +
            (worldZ - mc.player.getZ()) * (worldZ - mc.player.getZ()));

        // Compass direction
        double worldAngle = Math.atan2(worldX - mc.player.getX(), -(worldZ - mc.player.getZ()));
        int compassIdx = (int) Math.round(Math.toDegrees(worldAngle) / 45.0) & 7;

        String edgeLabel = String.format("%dm %s", dist, COMPASS[compassIdx]);
        int labelX = ax + (ax < centerX ? arrowSize + 2 : -font.width(edgeLabel) - arrowSize - 2);
        int labelY = ay - 4;

        gfx.fill(labelX - 2, labelY - 1, labelX + font.width(edgeLabel) + 2, labelY + 10, BG);
        gfx.text(font, edgeLabel, labelX, labelY, color);
    }
}
