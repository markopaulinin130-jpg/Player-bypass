package com.playermod.render;

import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TrackedPlayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * HUD renderer:
 * - Compact corner panel (title + status)
 * - Screen-edge arrows pointing toward hidden player (NOT in corner)
 */
public class PlayerESP {

    private static final int BG = 0xCC000000;
    private static final int BORDER = 0xFFFF6600;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFF999999;
    private static final int DARK = 0xFF555555;
    private static final int ORANGE = 0xFFFF8800;
    private static final int GREEN = 0xFF55FF55;
    private static final int RED = 0xFFFF5555;
    private static final int YELLOW = 0xFFFFFF55;
    private static final int MAGENTA = 0xFFFF55FF;
    private static final int CYAN = 0xFF00FFCC;

    public void renderHud(GuiGraphicsExtractor gfx, PlayerTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Font font = mc.font;
        long tick = mc.level.getGameTime();
        Vec3 pos = mc.player.position();
        float yaw = mc.player.getYRot();
        ChunkPos playerChunk = mc.player.chunkPosition();

        // === Find target (same logic as InWorldRenderer) ===
        Vec3 targetPos = null;
        int chunkDist = 0;
        int chunkCount = 0;
        boolean pinpointed = false;
        String timeStr = "";
        double confidence = 0;

        TrackedPlayer best = null;
        for (TrackedPlayer tp : tracker.getTrackedPlayers()) {
            if (best == null || tp.getConfidence() > best.getConfidence()) best = tp;
        }

        if (best != null && best.getEstimatedPos() != null) {
            targetPos = best.getEstimatedPos();
            chunkDist = best.getChunkDistance(pos);
            chunkCount = best.getSuspiciousChunks().size();
            pinpointed = best.isPinpointed();
            timeStr = best.formatTime(tick);
            confidence = best.getConfidence();
        } else {
            ChunkMonitor monitor = tracker.getChunkMonitor();
            Set<ChunkPos> susChunks = monitor.getSuspiciousChunks();
            ChunkPos bestChunk = null;
            long bestAge = 0;
            for (ChunkPos cp : susChunks) {
                int dx = Math.abs(cp.x() - playerChunk.x());
                int dz = Math.abs(cp.z() - playerChunk.z());
                int d = Math.max(dx, dz);
                if (d >= 2 && d <= 12) {
                    long age = monitor.getChunkAge(cp, tick);
                    if (age > bestAge) { bestAge = age; bestChunk = cp; }
                }
            }
            if (bestChunk != null) {
                int bx = bestChunk.x() * 16 + 8;
                int bz = bestChunk.z() * 16 + 8;
                targetPos = new Vec3(bx, 0, bz);
                double dx2 = bx - pos.x;
                double dz2 = bz - pos.z;
                chunkDist = (int)(Math.sqrt(dx2 * dx2 + dz2 * dz2) / 16);
                chunkCount = 1;
                timeStr = (bestAge / 20) + " sec";
            }
        }

        boolean hasTarget = targetPos != null;

        // === 1. COMPACT CORNER HUD ===
        int x = 3, y = 3, w = 130;
        int lines = 1;
        if (hasTarget) lines += 1;
        if (best != null) lines += 1;
        int totalH = lines * 10 + 6;

        gfx.fill(x, y, x + w, y + 2, BORDER);
        gfx.fill(x, y + 2, x + w, y + totalH, BG);

        int ty = y + 4;
        gfx.text(font, "PlayerBypass", x + 3, ty, ORANGE, false);
        String status = hasTarget ? (pinpointed ? "\u2713 PINPOINT" : "tracking") : "scanning";
        int sCol = pinpointed ? MAGENTA : (hasTarget ? GREEN : GRAY);
        gfx.text(font, status, x + w - font.width(status) - 3, ty, sCol, false);
        ty += 10;

        if (hasTarget) {
            int col = chunkDist <= 3 ? GREEN : (chunkDist <= 6 ? YELLOW : (chunkDist <= 9 ? ORANGE : RED));
            String info = chunkDist + "c \u00b7 " + chunkCount + " chunks \u00b7 " + timeStr;
            gfx.text(font, info, x + 3, ty, col, false);
            ty += 10;
        }

        if (best != null && !pinpointed) {
            // Confidence bar
            int barW = 40, barH = 4, bx = x + 3, by = ty + 2;
            gfx.fill(bx, by, bx + barW, by + barH, 0xFF222222);
            int filled = (int)(barW * confidence / 100.0);
            int barCol = confidence >= 70 ? GREEN : (confidence >= 40 ? YELLOW : RED);
            gfx.fill(bx, by, bx + filled, by + barH, barCol);
            gfx.text(font, String.format("%.0f%%", confidence), bx + barW + 3, ty, barCol, false);
        } else if (best != null && pinpointed && best.getEstimatedPos() != null) {
            String pinText = "@ " + (int)best.getEstimatedPos().x + ", " + (int)best.getEstimatedPos().z;
            gfx.text(font, pinText, x + 3, ty, CYAN, false);
        }

        // === 2. SCREEN-EDGE ARROW ===
        if (hasTarget) {
            renderScreenArrow(gfx, font, mc, targetPos, pos, yaw, chunkDist, pinpointed);
        }
    }

    private void renderScreenArrow(GuiGraphicsExtractor gfx, Font font, Minecraft mc,
                                     Vec3 target, Vec3 player, float yaw,
                                     int chunkDist, boolean pinpointed) {
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        int cx = sw / 2;
        int cy = sh / 2;

        double dx = target.x - player.x;
        double dz = target.z - player.z;
        double worldAngle = Math.toDegrees(Math.atan2(-dx, dz));
        double relAngle = worldAngle - yaw;
        while (relAngle > 180) relAngle -= 360;
        while (relAngle < -180) relAngle += 360;

        // Screen direction: relAngle 0=ahead(up), 90=right, -90=left, 180=behind(down)
        double rad = Math.toRadians(relAngle);
        double sdx = Math.sin(rad);    // positive = right
        double sdy = -Math.cos(rad);   // negative = up (ahead)

        // Find screen edge intersection
        int margin = 35;
        double halfW = cx - margin;
        double halfH = cy - margin;

        double t;
        if (Math.abs(sdx) < 0.001 && Math.abs(sdy) < 0.001) {
            return; // exactly on player, skip
        }
        if (Math.abs(sdx) * halfH > Math.abs(sdy) * halfW) {
            t = halfW / Math.abs(sdx);
        } else {
            t = halfH / Math.abs(sdy);
        }

        int arrowX = cx + (int)(sdx * t);
        int arrowY = cy + (int)(sdy * t);

        // Color
        int col;
        if (pinpointed) col = MAGENTA;
        else if (chunkDist <= 3) col = GREEN;
        else if (chunkDist <= 6) col = YELLOW;
        else if (chunkDist <= 9) col = ORANGE;
        else col = RED;

        // Arrow character
        String arrow = dirArrow(relAngle);

        // === Draw indicator panel at screen edge ===
        int pw = 46, ph = 20;
        int px = arrowX - pw / 2;
        int py = arrowY - ph / 2;

        // Background
        gfx.fill(px, py, px + pw, py + ph, 0xCC000000);
        // Colored border (top)
        gfx.fill(px, py, px + pw, py + 2, col);
        // Colored border (bottom)
        gfx.fill(px, py + ph - 1, px + pw, py + ph, col);

        // Arrow + distance
        String label = arrow + " " + chunkDist + "c";
        int textW = font.width(label);
        gfx.text(font, label, arrowX - textW / 2, arrowY - 4, col, true);

        // === Draw guide line from center toward arrow ===
        drawGuideLine(gfx, cx, cy, arrowX, arrowY, col, margin);
    }

    /**
     * Draws a dashed colored line from near-center toward the arrow indicator.
     */
    private void drawGuideLine(GuiGraphicsExtractor gfx, int cx, int cy,
                                int targetX, int targetY, int color, int startOffset) {
        double dx = targetX - cx;
        double dy = targetY - cy;
        double len = Math.sqrt(dx * dx + dy * dy);
        if (len < 1) return;

        double ndx = dx / len;
        double ndy = dy / len;

        // Draw dashes from 60% to 85% of the way
        int segments = 6;
        double dashLen = 4;
        double gapLen = 6;

        for (int i = 0; i < segments; i++) {
            double startT = 0.55 + (0.30 * i / segments);
            double endT = startT + 0.30 / segments * 0.6;

            int sx = cx + (int)(ndx * len * startT);
            int sy = cy + (int)(ndy * len * startT);
            int ex = cx + (int)(ndx * len * endT);
            int ey = cy + (int)(ndy * len * endT);

            // Draw 2px thick line segment
            int minLx = Math.min(sx, ex);
            int minLy = Math.min(sy, ey);
            int maxLx = Math.max(sx, ex) + 2;
            int maxLy = Math.max(sy, ey) + 2;
            gfx.fill(minLx, minLy, maxLx, maxLy, (color & 0x00FFFFFF) | 0x88000000);
        }
    }

    private String dirArrow(double a) {
        if (a >= -22.5 && a < 22.5) return "\u2191";
        if (a >= 22.5 && a < 67.5) return "\u2197";
        if (a >= 67.5 && a < 112.5) return "\u2192";
        if (a >= 112.5 && a < 157.5) return "\u2198";
        if (a >= 157.5 || a < -157.5) return "\u2193";
        if (a >= -157.5 && a < -112.5) return "\u2199";
        if (a >= -112.5 && a < -67.5) return "\u2190";
        if (a >= -67.5 && a < -22.5) return "\u2196";
        return "?";
    }
}
