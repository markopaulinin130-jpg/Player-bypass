package com.playermod.render;

import com.playermod.tracker.DeepChunkScanner;
import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TargetManager;
import com.playermod.tracker.TargetManager.LockedTarget;
import com.playermod.tracker.TargetManager.TargetType;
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
 * PlayerESP v8 — ULTIMATE EDITION
 *
 * FIXES:
 * - Arrows no longer run away! Targets are LOCKED at fixed world coordinates.
 * - Shows up to 5 targets simultaneously with separate arrows.
 * - Triangulation: walk around and position narrows down.
 * - Deep scan results are PERMANENT (bases don't move).
 * - Bigger, more visible arrows with glow effect.
 *
 * DISPLAY:
 * - Top-left: compact HUD with scan stats + target count
 * - Screen edges: BIG colored arrows for each target (up to 5)
 * - Each arrow shows: type icon + distance in blocks + category
 * - Colors: Cyan=PLAYER, Magenta=BASE, Green=TRIANGULATED, Blue=SUS
 */
public class PlayerESP {

    // Background & borders
    private static final int BG = 0xCC000000;
    private static final int BG_LIGHT = 0x88000000;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFF999999;
    private static final int DARK_GRAY = 0xFF555555;

    // Target type colors (match TargetType)
    private static final int COL_PLAYER = 0xFF00FFFF;    // Cyan
    private static final int COL_BASE = 0xFFFF55FF;      // Magenta
    private static final int COL_TRI = 0xFF00FF88;       // Green
    private static final int COL_SUS = 0xFFAAAAFF;       // Light blue

    // Distance sub-colors for arrow glow
    private static final int GLOW_CLOSE = 0xFF00FF00;    // Green ≤48 blocks
    private static final int GLOW_MID = 0xFFFFFF00;      // Yellow 49-96
    private static final int GLOW_FAR = 0xFFFF8800;      // Orange 97-144
    private static final int GLOW_EDGE = 0xFFFF3333;     // Red 145+

    // Status colors
    private static final int ORANGE = 0xFFFF6600;

    private final Set<Long> notifiedTargets = new HashSet<>();
    private long lastNotifyTick = 0;

    // Feed locked targets from detectors
    private long lastFeedTick = 0;
    private long lastTriTick = 0;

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
        TargetManager tm = TargetManager.getInstance();

        // === FEED DETECTORS INTO TARGET MANAGER ===
        if (tick - lastFeedTick >= 20) { // Every second
            lastFeedTick = tick;
            feedTargets(deep, tickDet, monitor, playerChunk, tick);
        }

        // === TRIANGULATION: add reading every 3 seconds while moving ===
        if (tick - lastTriTick >= 60) {
            lastTriTick = tick;
            Set<ChunkPos> sus = monitor.getSuspiciousChunks();
            if (!sus.isEmpty()) {
                tm.addReading(pos.x, pos.z, sus, tick);
            }
        }

        // === GET LOCKED TARGETS ===
        List<LockedTarget> allTargets = tm.getTargets(pos.x, pos.z, tick);
        List<LockedTarget> arrowTargets = tm.getArrowTargets(pos.x, pos.z, tick);

        // Count by type
        int playerCount = 0, baseCount = 0, triCount = 0, susCount = 0;
        for (LockedTarget t : allTargets) {
            switch (t.type) {
                case PLAYER -> playerCount++;
                case BASE -> baseCount++;
                case TRIANGULATED -> triCount++;
                case SUSPECT -> susCount++;
            }
        }

        boolean hasTargets = !allTargets.isEmpty();

        // === 1. COMPACT CORNER HUD ===
        int x = 3, y = 3, w = 170;
        int lines = 3;
        if (hasTargets) lines += 1; // Closest target info
        int totalH = lines * 10 + 8;

        // Top border color based on best target
        int topCol = ORANGE;
        if (playerCount > 0) topCol = COL_PLAYER;
        else if (baseCount > 0) topCol = COL_BASE;
        else if (triCount > 0) topCol = COL_TRI;
        else if (susCount > 0) topCol = COL_SUS;

        gfx.fill(x, y, x + w, y + 3, topCol);
        gfx.fill(x, y + 3, x + w, y + totalH, BG);

        int ty = y + 5;

        // Title + status
        gfx.text(font, "PlayerBypass", x + 3, ty, ORANGE, false);
        String status;
        int sCol;
        if (playerCount > 0) { status = "\u2605 PLAYER"; sCol = COL_PLAYER; }
        else if (baseCount > 0) { status = "\u2605 BASE"; sCol = COL_BASE; }
        else if (triCount > 0) { status = "\u25C6 LOCKED"; sCol = COL_TRI; }
        else if (susCount > 0) { status = "DETECTED"; sCol = COL_SUS; }
        else { status = "scanning..."; sCol = GRAY; }
        gfx.text(font, status, x + w - font.width(status) - 3, ty, sCol, false);
        ty += 10;

        // Scan stats line
        int tickCount = tickDet.getTickingCount();
        int deepCount = deep.getDeepCount();
        int monSus = monitor.getSuspiciousChunks().size();

        String scanLine = "Scn:" + tracker.getDebugScanCount();
        gfx.text(font, scanLine, x + 3, ty, GRAY, false);
        int ox = x + 3 + font.width(scanLine) + 3;

        gfx.text(font, "T:", ox, ty, GRAY, false);
        ox += font.width("T:");
        gfx.text(font, String.valueOf(tickCount), ox, ty, tickCount > 0 ? COL_PLAYER : DARK_GRAY, false);
        ox += font.width(String.valueOf(tickCount)) + 3;

        gfx.text(font, "D:", ox, ty, GRAY, false);
        ox += font.width("D:");
        gfx.text(font, String.valueOf(deepCount), ox, ty, deepCount > 0 ? COL_BASE : DARK_GRAY, false);
        ox += font.width(String.valueOf(deepCount)) + 3;

        gfx.text(font, "S:", ox, ty, GRAY, false);
        ox += font.width("S:");
        gfx.text(font, String.valueOf(monSus), ox, ty, monSus > 0 ? COL_SUS : DARK_GRAY, false);
        ty += 10;

        // Target count + triangulation readings
        String targetLine = "\u25CF " + allTargets.size() + " targets";
        gfx.text(font, targetLine, x + 3, ty, hasTargets ? WHITE : GRAY, false);

        int readCount = tm.getReadingCount();
        if (readCount > 0) {
            String triLine = "Tri:" + readCount;
            gfx.text(font, triLine, x + w - font.width(triLine) - 3, ty, COL_TRI, false);
        }
        ty += 10;

        // Closest target details
        if (hasTargets) {
            LockedTarget closest = allTargets.get(0);
            int distCol = distGlow((int) closest.distBlocks);
            String tInfo = closest.type.label + " " + (int) closest.distBlocks + "b";
            gfx.text(font, tInfo, x + 3, ty, closest.type.color, false);
            if (!closest.categories.isEmpty()) {
                String cat = " " + closest.categories;
                int catW = font.width(cat);
                if (font.width(tInfo) + catW < w - 10) {
                    gfx.text(font, cat, x + 3 + font.width(tInfo), ty, GRAY, false);
                }
            }
            // Coordinates
            String coords = "@ " + (int) closest.worldX + ", " + (int) closest.worldZ;
            gfx.text(font, coords, x + w - font.width(coords) - 3, ty, distCol, false);
        }

        // === 2. BIG SCREEN-EDGE ARROWS FOR ALL TARGETS ===
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();

        for (int i = 0; i < arrowTargets.size(); i++) {
            LockedTarget t = arrowTargets.get(i);
            Vec3 targetPos = new Vec3(t.worldX, pos.y, t.worldZ);
            renderBigArrow(gfx, font, mc, sw, sh, targetPos, pos, yaw, t, tick, i);
        }

        // === 3. NOTIFICATIONS ===
        for (LockedTarget t : allTargets) {
            if (!notifiedTargets.contains(t.id) && tick - lastNotifyTick > 100) {
                notifiedTargets.add(t.id);
                lastNotifyTick = tick;
                String msg = switch (t.type) {
                    case PLAYER -> "\u00a7e[PlayerBypass] \u00a7b\u2605\u2605 PLAYER LOCKED \u00a77" +
                        (int) t.worldX + ", " + (int) t.worldZ + " \u00a7f(" + t.categories + ")";
                    case BASE -> "\u00a7e[PlayerBypass] \u00a7d\u2605 BASE FOUND \u00a77" +
                        (int) t.worldX + ", " + (int) t.worldZ + " \u00a7f(" + t.blockCount + " blocks: " + t.categories + ")";
                    case TRIANGULATED -> "\u00a7e[PlayerBypass] \u00a7a\u25C6 POSITION LOCKED \u00a77" +
                        (int) t.worldX + ", " + (int) t.worldZ;
                    case SUSPECT -> "\u00a7e[PlayerBypass] \u00a79\u25CF DETECTED \u00a77" +
                        (int) t.worldX + ", " + (int) t.worldZ;
                };
                if (mc.player != null) {
                    mc.player.sendSystemMessage(Component.literal(msg));
                    float pitch = t.type == TargetType.PLAYER ? 2.5f :
                                  t.type == TargetType.BASE ? 2.0f :
                                  t.type == TargetType.TRIANGULATED ? 1.5f : 1.0f;
                    try { mc.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, pitch); }
                    catch (Exception ignored) {}
                }
            }
        }
    }

    /**
     * Feed detector results into TargetManager as locked targets.
     */
    private void feedTargets(DeepChunkScanner deep, TickDetector tickDet,
                             ChunkMonitor monitor, ChunkPos playerChunk, long tick) {
        TargetManager tm = TargetManager.getInstance();

        // Lock ALL deep scan results (bases are permanent)
        for (Map.Entry<ChunkPos, DeepChunkScanner.DeepActivity> e : deep.getAllDeep().entrySet()) {
            DeepChunkScanner.DeepActivity da = e.getValue();
            if (da.nonNaturalCount >= 2) { // At least 2 non-natural blocks
                tm.lockDeepTarget(e.getKey(), da.getSummary(), da.nonNaturalCount, tick);
            }
        }

        // Lock ALL tick detections (players confirmed)
        for (Map.Entry<Long, TickDetector.TickEvidence> e : tickDet.getAllTicking().entrySet()) {
            TickDetector.TickEvidence ev = e.getValue();
            if (ev.events >= 1) {
                tm.lockTickTarget(ev.pos, ev.getSummary(), tick);
            }
        }

        // Lock persistent suspicious chunks (high confidence only)
        Set<ChunkPos> sus = monitor.getSuspiciousChunks();
        for (ChunkPos cp : sus) {
            long age = monitor.getChunkAge(cp, tick);
            if (age >= 400) { // 20+ seconds = probably real
                int conf = Math.min(80, (int)(age / 100) * 10 + 30);
                tm.lockSuspect(cp, tick, conf);
            }
        }
    }

    private void renderBigArrow(GuiGraphicsExtractor gfx, Font font, Minecraft mc,
                                 int sw, int sh, Vec3 target, Vec3 player, float yaw,
                                 LockedTarget t, long tick, int index) {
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

        // Offset each arrow slightly so they don't overlap
        int margin = 35 + index * 8;
        double halfW = cx - margin;
        double halfH = cy - margin;
        if (Math.abs(sdx) < 0.001 && Math.abs(sdy) < 0.001) return;

        double tt;
        if (Math.abs(sdx) * halfH > Math.abs(sdy) * halfW) {
            tt = halfW / Math.abs(sdx);
        } else {
            tt = halfH / Math.abs(sdy);
        }

        int arrowX = cx + (int)(sdx * tt);
        int arrowY = cy + (int)(sdy * tt);

        int col = t.type.color;
        int distBlk = (int) t.distBlocks;
        int glowCol = distGlow(distBlk);

        // Pulsing for close targets
        int alpha = 0xEE;
        if (distBlk < 48) {
            double pulse = 0.6 + 0.4 * Math.sin(tick * 0.2);
            alpha = (int)(0xFF * pulse);
        }
        int bgCol = (alpha << 24) | 0x000000;

        // === BIG ARROW PANEL ===
        int pw = 80, ph = 32;
        // First arrow is biggest
        if (index == 0) { pw = 90; ph = 36; }

        int px = Math.max(2, Math.min(sw - pw - 2, arrowX - pw / 2));
        int py = Math.max(2, Math.min(sh - ph - 2, arrowY - ph / 2));

        // Don't overlap with HUD (top-left corner)
        if (px < 180 && py < 60) {
            py = 62;
        }

        // Background with colored border
        gfx.fill(px, py, px + pw, py + ph, bgCol);

        // Thick colored border (3px)
        // Top
        gfx.fill(px, py, px + pw, py + 3, col);
        // Bottom
        gfx.fill(px, py + ph - 3, px + pw, py + ph, col);
        // Left
        gfx.fill(px, py, px + 3, py + ph, col);
        // Right
        gfx.fill(px + pw - 3, py, px + pw, py + ph, col);

        // Glow border (1px outside, semi-transparent)
        int glowAlpha = (int)(0x88 * (0.5 + 0.5 * Math.sin(tick * 0.1)));
        int glow = (glowAlpha << 24) | (col & 0x00FFFFFF);
        gfx.fill(px - 1, py - 1, px + pw + 1, py, glow);
        gfx.fill(px - 1, py + ph, px + pw + 1, py + ph + 1, glow);
        gfx.fill(px - 1, py, px, py + ph, glow);
        gfx.fill(px + pw, py, px + pw + 1, py + ph, glow);

        // Direction arrow character
        String arrow = dirArrow(relAngle);
        int arrowCx = px + pw / 2;

        // Type label + arrow
        String typeLabel = t.type.label;
        gfx.text(font, arrow, arrowCx - font.width(arrow) / 2, py + 4, col, true);

        // Distance in blocks (colored by distance)
        String distStr = distBlk + "b " + typeLabel;
        gfx.text(font, distStr, arrowCx - font.width(distStr) / 2, py + 15, glowCol, true);

        // Confidence bar at bottom (if not 100%)
        if (t.confidence < 100) {
            int barW = (int)((pw - 8) * t.confidence / 100.0);
            gfx.fill(px + 4, py + ph - 7, px + pw - 4, py + ph - 5, DARK_GRAY);
            gfx.fill(px + 4, py + ph - 7, px + 4 + barW, py + ph - 5, col);
        }

        // Coordinates at very bottom
        if (index == 0 && ph >= 36) {
            String coords = (int) t.worldX + "," + (int) t.worldZ;
            gfx.text(font, coords, arrowCx - font.width(coords) / 2, py + 25, GRAY, true);
        }

        // Triangle pointer
        drawTrianglePointer(gfx, px, py, pw, ph, sdx, sdy, col);

        // Dashed guide line from center to arrow
        drawGuideLine(gfx, cx, cy, px + pw / 2, py + ph / 2, col, index == 0);
    }

    private void drawTrianglePointer(GuiGraphicsExtractor gfx, int px, int py, int pw, int ph,
                                      double dirX, double dirY, int color) {
        int s = 9; // Bigger triangle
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

    private void drawGuideLine(GuiGraphicsExtractor gfx, int cx, int cy, int tx, int ty,
                                int color, boolean primary) {
        double dx = tx - cx, dy = ty - cy;
        double len = Math.sqrt(dx*dx + dy*dy);
        if (len < 20) return;
        double nx = dx/len, ny = dy/len;

        int dashCount = primary ? 12 : 6;
        int semi = (color & 0x00FFFFFF) | (primary ? 0xAA000000 : 0x55000000);
        int thickness = primary ? 2 : 1;

        for (int i = 0; i < dashCount; i++) {
            double s = 0.25 + 0.55 * i / dashCount;
            double e = s + 0.55 / (dashCount * 2);
            int x1 = (int)(cx + nx * len * s);
            int y1 = (int)(cy + ny * len * s);
            int x2 = (int)(cx + nx * len * e);
            int y2 = (int)(cy + ny * len * e);
            gfx.fill(Math.min(x1, x2), Math.min(y1, y2),
                     Math.max(x1, x2) + thickness, Math.max(y1, y2) + thickness, semi);
        }
    }

    /** Distance-based glow color */
    private int distGlow(int blocks) {
        if (blocks <= 48) return GLOW_CLOSE;    // Green  — ≤3 chunks
        if (blocks <= 96) return GLOW_MID;      // Yellow — 4-6 chunks
        if (blocks <= 144) return GLOW_FAR;     // Orange — 7-9 chunks
        return GLOW_EDGE;                        // Red    — 10+ chunks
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
