package com.playermod.render;

import com.playermod.tracker.DeepChunkScanner;
import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TickDetector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * HUD renderer v7 — CLEAN version with colored chunks.
 *
 * 3 detection modules only:
 *  1. TickDetector (HIGHEST) — sheep/grass/crops = 100% player
 *  2. DeepChunkScanner — non-natural blocks underground = base
 *  3. ChunkMonitor — suspicious chunk loading patterns
 *
 * Features:
 *  - Color-coded chunks by distance (green→yellow→orange→red)
 *  - Bright colored status indicators
 *  - Screen-edge arrows with triangle pointers
 *  - Pulsing effect when close
 *  - Single notification per detection
 */
public class PlayerESP {

    // Background & borders
    private static final int BG = 0xCC000000;
    private static final int BORDER = 0xFFFF6600;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFF999999;

    // Detection colors
    private static final int BRIGHT_CYAN = 0xFF00FFFF;
    private static final int MAGENTA = 0xFFFF55FF;
    private static final int PURPLE = 0xFFBB55FF;

    // Distance colors (chunk coloring)
    private static final int DIST_CLOSE = 0xFF00FF00;    // Green  — 1-3c
    private static final int DIST_MID = 0xFFFFFF00;      // Yellow — 4-6c
    private static final int DIST_FAR = 0xFFFF8800;      // Orange — 7-9c
    private static final int DIST_EDGE = 0xFFFF3333;     // Red    — 10-12c

    // Live activity
    private static final int LIVE_COLOR = 0xFF00FFCC;    // Teal for LIVE
    private static final int SUS_COLOR = 0xFFAAAAFF;     // Light blue for SUS

    private final Set<ChunkPos> notifiedChunks = new HashSet<>();
    private long lastNotifyTick = 0;

    public void renderHud(GuiGraphicsExtractor gfx, PlayerTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Font font = mc.font;
        long tick = mc.level.getGameTime();
        Vec3 pos = mc.player.position();
        float yaw = mc.player.getYRot();
        ChunkPos playerChunk = mc.player.chunkPosition();

        DeepChunkScanner deep = DeepChunkScanner.getInstance();
        TickDetector tickDet = TickDetector.getInstance();
        ChunkMonitor monitor = tracker.getChunkMonitor();

        Vec3 targetPos = null;
        int chunkDist = 0;
        String arrowLabel = "";
        int arrowCol = DIST_CLOSE;
        boolean hasDeepScan = false;
        boolean hasTickDetect = false;
        String categories = "";

        // === PRIORITY 1: TICK DETECTION (100% unfakeable) ===
        ChunkPos bestTick = tickDet.getBestTickingChunk(playerChunk);
        if (bestTick != null) {
            TickDetector.TickEvidence ev = tickDet.getEvidence(bestTick);
            if (ev != null) {
                targetPos = new Vec3(bestTick.x() * 16 + 8, 0, bestTick.z() * 16 + 8);
                chunkDist = chunkDist(bestTick, playerChunk);
                categories = ev.getSummary();
                hasTickDetect = true;
                arrowLabel = "\u2605 PLAYER " + chunkDist + "c";
                arrowCol = BRIGHT_CYAN;

                notifyOnce(mc, bestTick, tick,
                    "\u00a7e[PlayerBypass] \u00a7b\u2605\u2605 CONFIRMED PLAYER \u00a77" +
                    (bestTick.x() * 16) + ", " + (bestTick.z() * 16) +
                    " \u00a7f(" + categories + ")", 2.5f);
            }
        }

        // === PRIORITY 2: Deep chunk scanner (non-natural blocks underground) ===
        ChunkPos bestDeep = (targetPos == null) ? deep.getBestDeepChunk(playerChunk) : null;
        if (bestDeep != null) {
            DeepChunkScanner.DeepActivity da = deep.getDeepActivity(bestDeep);
            if (da != null) {
                targetPos = new Vec3(bestDeep.x() * 16 + 8, 0, bestDeep.z() * 16 + 8);
                chunkDist = chunkDist(bestDeep, playerChunk);
                categories = da.getSummary();
                hasDeepScan = true;
                arrowLabel = "\u2605 DIG " + chunkDist + "c";
                arrowCol = MAGENTA;

                notifyOnce(mc, bestDeep, tick,
                    "\u00a7e[PlayerBypass] \u00a7d\u2605 UNDERGROUND BASE \u00a77" +
                    (bestDeep.x() * 16) + ", " + (bestDeep.z() * 16) +
                    " \u00a7f(" + da.nonNaturalCount + " blocks: " + categories + ")", 2.0f);
            }
        }

        // === PRIORITY 3: ChunkMonitor suspicious chunks ===
        if (targetPos == null) {
            Set<ChunkPos> allSus = monitor.getSuspiciousChunks();
            Set<ChunkPos> scanned = monitor.scanLoadedChunks(mc);
            allSus.addAll(scanned);

            ChunkPos bestSus = null;
            long bestAge = 0;

            for (ChunkPos cp : allSus) {
                int d = chunkDist(cp, playerChunk);
                if (d < 3 || d > 12) continue;
                long age = monitor.getChunkAge(cp, tick);
                if (bestSus == null || age > bestAge) {
                    bestAge = age;
                    bestSus = cp;
                }
            }

            if (bestSus != null) {
                targetPos = new Vec3(bestSus.x() * 16 + 8, 0, bestSus.z() * 16 + 8);
                chunkDist = chunkDist(bestSus, playerChunk);

                boolean live = monitor.isLiveNear(bestSus, tick);
                if (live) {
                    arrowLabel = "LIVE " + chunkDist + "c";
                    arrowCol = LIVE_COLOR;
                } else {
                    arrowLabel = "SUS " + chunkDist + "c";
                    arrowCol = distColor(chunkDist);
                }

                if (bestAge >= 200) {
                    notifyOnce(mc, bestSus, tick,
                        "\u00a7e[PlayerBypass] \u00a7b\u25cf PLAYER DETECTED \u00a77" +
                        chunkDist + "c away \u00a7f@ " +
                        (bestSus.x() * 16) + ", " + (bestSus.z() * 16), 1.0f);
                }
            }
        }

        boolean hasTarget = targetPos != null;

        // === 1. COMPACT CORNER HUD with colored chunk info ===
        int x = 3, y = 3, w = 160;
        int lines = 2;
        if (hasTarget) lines += 2; // label + coords
        int totalH = lines * 10 + 6;

        // Black background with colored top border
        int topBorderCol = hasTickDetect ? BRIGHT_CYAN : hasDeepScan ? MAGENTA : hasTarget ? distColor(chunkDist) : BORDER;
        gfx.fill(x, y, x + w, y + 2, topBorderCol);
        gfx.fill(x, y + 2, x + w, y + totalH, BG);

        int ty = y + 4;

        // Title + status (colored)
        gfx.text(font, "PlayerBypass", x + 3, ty, BORDER, false);
        String status;
        int sCol;
        if (hasTickDetect) {
            status = "\u2605\u2605 PLAYER HERE";
            sCol = BRIGHT_CYAN;
        } else if (hasDeepScan) {
            status = "\u2605 DIG DOWN";
            sCol = MAGENTA;
        } else if (hasTarget) {
            status = "DETECTED";
            sCol = distColor(chunkDist);
        } else {
            status = "scanning...";
            sCol = GRAY;
        }
        gfx.text(font, status, x + w - font.width(status) - 3, ty, sCol, false);
        ty += 10;

        // Scan counts — each colored differently
        int tickCount = tickDet.getTickingCount();
        int deepCount = deep.getDeepCount();
        int susCount = monitor.getSuspiciousChunks().size();

        // Colored counters
        gfx.text(font, "Tick:", x + 3, ty, GRAY, false);
        int tickCol = tickCount > 0 ? BRIGHT_CYAN : GRAY;
        String tickStr = String.valueOf(tickCount);
        gfx.text(font, tickStr, x + 3 + font.width("Tick:"), ty, tickCol, false);

        int ox1 = x + 3 + font.width("Tick:" + tickStr) + 4;
        gfx.text(font, "Deep:", ox1, ty, GRAY, false);
        int deepCol = deepCount > 0 ? MAGENTA : GRAY;
        String deepStr = String.valueOf(deepCount);
        gfx.text(font, deepStr, ox1 + font.width("Deep:"), ty, deepCol, false);

        int ox2 = ox1 + font.width("Deep:" + deepStr) + 4;
        gfx.text(font, "Sus:", ox2, ty, GRAY, false);
        int susCol = susCount > 0 ? SUS_COLOR : GRAY;
        String susStr = String.valueOf(susCount);
        gfx.text(font, susStr, ox2 + font.width("Sus:"), ty, susCol, false);
        ty += 10;

        // Target info — colored by type
        if (hasTarget) {
            // Label in detection color
            gfx.text(font, arrowLabel, x + 3, ty, arrowCol, false);
            if (!categories.isEmpty()) {
                // Categories in lighter color
                String catStr = " " + categories;
                gfx.text(font, catStr, x + 3 + font.width(arrowLabel), ty, WHITE, false);
            }
            ty += 10;

            // Coordinates — colored by distance
            if (targetPos != null) {
                String coords = "\u27A4 " + (int) targetPos.x + ", " + (int) targetPos.z;
                gfx.text(font, coords, x + 3, ty, distColor(chunkDist), false);
            }
        }

        // === 2. BIG SCREEN-EDGE ARROW (colored by distance) ===
        if (hasTarget) {
            renderBigArrow(gfx, font, mc, targetPos, pos, yaw, chunkDist,
                          arrowCol, arrowLabel, tick);
        }
    }

    private void notifyOnce(Minecraft mc, ChunkPos chunk, long tick, String msg, float pitch) {
        if (!notifiedChunks.contains(chunk) && tick - lastNotifyTick > 200) {
            notifiedChunks.add(chunk);
            lastNotifyTick = tick;
            if (mc.player != null) {
                mc.player.sendSystemMessage(Component.literal(msg));
                try { mc.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, pitch); }
                catch (Exception ignored) {}
            }
        }
    }

    private int chunkDist(ChunkPos cp, ChunkPos player) {
        return Math.min(12, Math.max(
            Math.abs(cp.x() - player.x()),
            Math.abs(cp.z() - player.z())
        ));
    }

    private void renderBigArrow(GuiGraphicsExtractor gfx, Font font, Minecraft mc,
                                 Vec3 target, Vec3 player, float yaw,
                                 int chunkDist, int col, String label, long tick) {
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

        int margin = 40;
        double halfW = cx - margin;
        double halfH = cy - margin;
        if (Math.abs(sdx) < 0.001 && Math.abs(sdy) < 0.001) return;

        double t;
        if (Math.abs(sdx) * halfH > Math.abs(sdy) * halfW) {
            t = halfW / Math.abs(sdx);
        } else {
            t = halfH / Math.abs(sdy);
        }

        int arrowX = cx + (int)(sdx * t);
        int arrowY = cy + (int)(sdy * t);

        // Pulsing effect when close
        int alpha = 0xDD;
        if (chunkDist <= 3) {
            double pulse = 0.7 + 0.3 * Math.sin(tick * 0.15);
            alpha = (int)(0xFF * pulse);
        }
        int bgCol = (alpha << 24) | 0x000000;

        // Arrow panel — colored border matches detection type
        int pw = 68, ph = 28;
        int px = Math.max(2, Math.min(sw - pw - 2, arrowX - pw / 2));
        int py = Math.max(2, Math.min(sh - ph - 2, arrowY - ph / 2));

        gfx.fill(px, py, px + pw, py + ph, bgCol);
        // Colored border all around
        gfx.fill(px, py, px + pw, py + 2, col);
        gfx.fill(px, py + ph - 2, px + pw, py + ph, col);
        gfx.fill(px, py, px + 2, py + ph, col);
        gfx.fill(px + pw - 2, py, px + pw, py + ph, col);

        // Direction arrow + label inside
        String arrow = dirArrow(relAngle);
        int arrowCx = px + pw / 2;
        gfx.text(font, arrow, arrowCx - font.width(arrow) / 2, py + 4, col, true);
        gfx.text(font, label, arrowCx - font.width(label) / 2, py + 15, WHITE, true);

        // Triangle pointer sticking out
        drawTrianglePointer(gfx, px, py, pw, ph, sdx, sdy, col);
        // Dashed guide line from center
        drawGuideLine(gfx, cx, cy, px + pw / 2, py + ph / 2, col);
    }

    private void drawTrianglePointer(GuiGraphicsExtractor gfx, int px, int py, int pw, int ph,
                                      double dirX, double dirY, int color) {
        int s = 7;
        if (Math.abs(dirX) > Math.abs(dirY)) {
            if (dirX > 0) {
                for (int i = 0; i < s; i++) { int h = s-i; gfx.fill(px+pw+i, py+ph/2-h, px+pw+i+1, py+ph/2+h, color); }
            } else {
                for (int i = 0; i < s; i++) { int h = s-i; gfx.fill(px-i-1, py+ph/2-h, px-i, py+ph/2+h, color); }
            }
        } else {
            if (dirY > 0) {
                for (int i = 0; i < s; i++) { int w2 = s-i; gfx.fill(px+pw/2-w2, py+ph+i, px+pw/2+w2, py+ph+i+1, color); }
            } else {
                for (int i = 0; i < s; i++) { int w2 = s-i; gfx.fill(px+pw/2-w2, py-i-1, px+pw/2+w2, py-i, color); }
            }
        }
    }

    private void drawGuideLine(GuiGraphicsExtractor gfx, int cx, int cy, int tx, int ty, int color) {
        double dx = tx - cx, dy = ty - cy;
        double len = Math.sqrt(dx*dx + dy*dy);
        if (len < 20) return;
        double nx = dx/len, ny = dy/len;
        int semi = (color & 0x00FFFFFF) | 0x88000000;
        for (int i = 0; i < 8; i++) {
            double s = 0.35 + 0.45*i/8.0, e = s + 0.45/16.0;
            gfx.fill(Math.min((int)(cx+nx*len*s),(int)(cx+nx*len*e)),
                     Math.min((int)(cy+ny*len*s),(int)(cy+ny*len*e)),
                     Math.max((int)(cx+nx*len*s),(int)(cx+nx*len*e))+2,
                     Math.max((int)(cy+ny*len*s),(int)(cy+ny*len*e))+2, semi);
        }
    }

    /** Distance-based chunk color: green→yellow→orange→red */
    private int distColor(int d) {
        if (d <= 3) return DIST_CLOSE;   // Green
        if (d <= 6) return DIST_MID;     // Yellow
        if (d <= 9) return DIST_FAR;     // Orange
        return DIST_EDGE;                // Red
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
