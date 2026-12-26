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
 * HUD renderer v3:
 * - Compact corner panel (title + status + base indicator)
 * - BIG screen-edge arrows with triangular pointer
 * - Pulsing effect when close
 * - "BASE" label when player is stationary (high chance of base)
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

        // === Find target ===
        Vec3 targetPos = null;
        int chunkDist = 0;
        int chunkCount = 0;
        boolean pinpointed = false;
        boolean isStationary = false;
        boolean isLive = false;
        String timeStr = "";
        double confidence = 0;

        TrackedPlayer best = null;
        for (TrackedPlayer tp : tracker.getTrackedPlayers()) {
            if (best == null || tp.getConfidence() > best.getConfidence()) best = tp;
        }

        ChunkMonitor monitor = tracker.getChunkMonitor();

        if (best != null && best.getEstimatedPos() != null) {
            targetPos = best.getEstimatedPos();
            // Use CHEBYSHEV distance (chunk distance), NOT Euclidean — fixes 13c bug
            if (best.getEstimatedChunk() != null) {
                chunkDist = Math.max(
                    Math.abs(best.getEstimatedChunk().x() - playerChunk.x()),
                    Math.abs(best.getEstimatedChunk().z() - playerChunk.z())
                );
            }
            chunkDist = Math.min(chunkDist, 12); // HARD CAP
            chunkCount = best.getSuspiciousChunks().size();
            pinpointed = best.isPinpointed();
            timeStr = best.formatTime(tick);
            confidence = best.getConfidence();
            isStationary = best.isStationary();
            if (best.getEstimatedChunk() != null) {
                isLive = monitor.isLiveNear(best.getEstimatedChunk(), tick);
            }
        } else {
            // ONLY show LIVE chunks — don't show random suspicious chunks
            Set<ChunkPos> liveChunks = monitor.getLiveChunks(tick);
            if (!liveChunks.isEmpty()) {
                ChunkPos bestChunk = null;
                long bestAge = 0;
                for (ChunkPos cp : liveChunks) {
                    int d = Math.max(
                        Math.abs(cp.x() - playerChunk.x()),
                        Math.abs(cp.z() - playerChunk.z())
                    );
                    if (d >= 3 && d <= 12) {
                        long age = monitor.getChunkAge(cp, tick);
                        if (age > bestAge) { bestAge = age; bestChunk = cp; }
                    }
                }
                if (bestChunk != null) {
                    int bx = bestChunk.x() * 16 + 8;
                    int bz = bestChunk.z() * 16 + 8;
                    targetPos = new Vec3(bx, 0, bz);
                    chunkDist = Math.max(
                        Math.abs(bestChunk.x() - playerChunk.x()),
                        Math.abs(bestChunk.z() - playerChunk.z())
                    );
                    chunkDist = Math.min(chunkDist, 12); // HARD CAP
                    chunkCount = 1;
                    timeStr = (bestAge / 20) + "s";
                    isStationary = bestAge >= 600;
                    isLive = true; // It's from live chunks
                }
            }
        }

        boolean hasTarget = targetPos != null;

        // === 1. COMPACT CORNER HUD ===
        int x = 3, y = 3, w = 140;
        int lines = 1;
        if (hasTarget) lines += 1;
        if (best != null || (hasTarget && isStationary)) lines += 1;
        int totalH = lines * 10 + 6;

        gfx.fill(x, y, x + w, y + 2, BORDER);
        gfx.fill(x, y + 2, x + w, y + totalH, BG);

        int ty = y + 4;
        gfx.text(font, "PlayerBypass", x + 3, ty, ORANGE, false);
        String status;
        int sCol;
        if (pinpointed) {
            status = isLive ? "\u2713 LIVE BASE" : (isStationary ? "\u2713 BASE" : "\u2713 PINPOINT");
            sCol = isLive ? CYAN : MAGENTA;
        } else if (hasTarget) {
            status = isLive ? "LIVE" : (isStationary ? "base?" : "tracking");
            sCol = isLive ? CYAN : GREEN;
        } else {
            status = "scanning";
            sCol = GRAY;
        }
        gfx.text(font, status, x + w - font.width(status) - 3, ty, sCol, false);
        ty += 10;

        if (hasTarget) {
            int col = distColor(chunkDist);
            String info = chunkDist + "c \u00b7 " + chunkCount + "ch \u00b7 " + timeStr;
            gfx.text(font, info, x + 3, ty, col, false);
            ty += 10;
        }

        if (best != null && !pinpointed) {
            // Confidence bar
            int barW = 50, barH = 4, bx2 = x + 3, by2 = ty + 2;
            gfx.fill(bx2, by2, bx2 + barW, by2 + barH, 0xFF222222);
            int filled = (int)(barW * confidence / 100.0);
            int barCol = confidence >= 70 ? GREEN : (confidence >= 40 ? YELLOW : RED);
            gfx.fill(bx2, by2, bx2 + filled, by2 + barH, barCol);
            gfx.text(font, String.format("%.0f%%", confidence), bx2 + barW + 3, ty, barCol, false);
        } else if (pinpointed && targetPos != null) {
            String pinText = "@ " + (int)targetPos.x + ", " + (int)targetPos.z;
            gfx.text(font, pinText, x + 3, ty, CYAN, false);
        } else if (isStationary && hasTarget) {
            gfx.text(font, "\u26a0 Player at base", x + 3, ty, CYAN, false);
        }

        // === 2. BIG SCREEN-EDGE ARROW ===
        if (hasTarget) {
            liveFlag = isLive;
            renderBigArrow(gfx, font, mc, targetPos, pos, yaw, chunkDist, pinpointed, isStationary, tick);
        }
    }

    private boolean liveFlag = false;
    public void setLiveFlag(boolean v) { liveFlag = v; }

    private void renderBigArrow(GuiGraphicsExtractor gfx, Font font, Minecraft mc,
                                 Vec3 target, Vec3 player, float yaw,
                                 int chunkDist, boolean pinpointed, boolean isStationary, long tick) {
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

        double rad = Math.toRadians(relAngle);
        double sdx = Math.sin(rad);
        double sdy = -Math.cos(rad);

        // Find screen edge intersection
        int margin = 40;
        double halfW = cx - margin;
        double halfH = cy - margin;

        double t;
        if (Math.abs(sdx) < 0.001 && Math.abs(sdy) < 0.001) return;
        if (Math.abs(sdx) * halfH > Math.abs(sdy) * halfW) {
            t = halfW / Math.abs(sdx);
        } else {
            t = halfH / Math.abs(sdy);
        }

        int arrowX = cx + (int)(sdx * t);
        int arrowY = cy + (int)(sdy * t);

        // Color
        int col = pinpointed ? MAGENTA : distColor(chunkDist);
        if (isStationary && !pinpointed) col = CYAN;

        // Pulsing alpha when close (< 4 chunks)
        int alpha = 0xDD;
        if (chunkDist <= 3) {
            double pulse = 0.7 + 0.3 * Math.sin(tick * 0.15);
            alpha = (int)(0xFF * pulse);
        }
        int bgCol = (alpha << 24) | 0x000000;

        // === BIGGER arrow panel ===
        int pw = 60, ph = 28;
        int px = arrowX - pw / 2;
        int py = arrowY - ph / 2;

        // Clamp to screen
        px = Math.max(2, Math.min(sw - pw - 2, px));
        py = Math.max(2, Math.min(sh - ph - 2, py));

        // Background
        gfx.fill(px, py, px + pw, py + ph, bgCol);
        // Colored borders (all 4 sides)
        gfx.fill(px, py, px + pw, py + 2, col);           // top
        gfx.fill(px, py + ph - 2, px + pw, py + ph, col); // bottom
        gfx.fill(px, py, px + 2, py + ph, col);            // left
        gfx.fill(px + pw - 2, py, px + pw, py + ph, col);  // right

        // Arrow character (big)
        String arrow = dirArrow(relAngle);
        int arrowCx = px + pw / 2;
        int arrowCy = py + 4;
        gfx.text(font, arrow, arrowCx - font.width(arrow) / 2, arrowCy, col, true);

        // Distance + label
        String label = chunkDist + "c";
        if (liveFlag) label = "LIVE " + chunkDist + "c";
        else if (isStationary) label = "BASE " + chunkDist + "c";
        else if (pinpointed) label = "HERE " + chunkDist + "c";
        int textW = font.width(label);
        gfx.text(font, label, arrowCx - textW / 2, arrowCy + 11, WHITE, true);

        // === Triangle pointer from arrow panel toward target ===
        drawTrianglePointer(gfx, px, py, pw, ph, sdx, sdy, col);

        // === Draw guide line from crosshair toward arrow ===
        drawGuideLine(gfx, cx, cy, px + pw / 2, py + ph / 2, col);
    }

    /**
     * Draw a small filled triangle outside the arrow panel, pointing toward the target.
     */
    private void drawTrianglePointer(GuiGraphicsExtractor gfx, int px, int py, int pw, int ph,
                                      double dirX, double dirY, int color) {
        // Determine which edge the triangle should be on
        int triSize = 6;

        if (Math.abs(dirX) > Math.abs(dirY)) {
            // Left or right edge
            if (dirX > 0) {
                // Right: triangle pointing right
                int tx = px + pw;
                int tcy = py + ph / 2;
                for (int i = 0; i < triSize; i++) {
                    int halfH = triSize - i;
                    gfx.fill(tx + i, tcy - halfH, tx + i + 1, tcy + halfH, color);
                }
            } else {
                // Left: triangle pointing left
                int tx = px;
                int tcy = py + ph / 2;
                for (int i = 0; i < triSize; i++) {
                    int halfH = triSize - i;
                    gfx.fill(tx - i - 1, tcy - halfH, tx - i, tcy + halfH, color);
                }
            }
        } else {
            // Top or bottom edge
            if (dirY > 0) {
                // Bottom: triangle pointing down
                int ty = py + ph;
                int tcx = px + pw / 2;
                for (int i = 0; i < triSize; i++) {
                    int halfW = triSize - i;
                    gfx.fill(tcx - halfW, ty + i, tcx + halfW, ty + i + 1, color);
                }
            } else {
                // Top: triangle pointing up
                int ty = py;
                int tcx = px + pw / 2;
                for (int i = 0; i < triSize; i++) {
                    int halfW = triSize - i;
                    gfx.fill(tcx - halfW, ty - i - 1, tcx + halfW, ty - i, color);
                }
            }
        }
    }

    /**
     * Dashed colored line from crosshair toward the arrow indicator.
     */
    private void drawGuideLine(GuiGraphicsExtractor gfx, int cx, int cy,
                                int targetX, int targetY, int color) {
        double dx = targetX - cx;
        double dy = targetY - cy;
        double len = Math.sqrt(dx * dx + dy * dy);
        if (len < 20) return;

        double ndx = dx / len;
        double ndy = dy / len;

        // Draw dashes from 40% to 80% of the way
        int segments = 8;
        int semiAlpha = (color & 0x00FFFFFF) | 0x88000000;

        for (int i = 0; i < segments; i++) {
            double startT = 0.35 + (0.45 * i / segments);
            double endT = startT + 0.45 / segments * 0.5;

            int sx = cx + (int)(ndx * len * startT);
            int sy = cy + (int)(ndy * len * startT);
            int ex = cx + (int)(ndx * len * endT);
            int ey = cy + (int)(ndy * len * endT);

            int minLx = Math.min(sx, ex);
            int minLy = Math.min(sy, ey);
            int maxLx = Math.max(sx, ex) + 2;
            int maxLy = Math.max(sy, ey) + 2;
            gfx.fill(minLx, minLy, maxLx, maxLy, semiAlpha);
        }
    }

    private int distColor(int chunkDist) {
        if (chunkDist <= 3) return GREEN;
        if (chunkDist <= 6) return YELLOW;
        if (chunkDist <= 9) return ORANGE;
        return RED;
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
