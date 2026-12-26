package com.playermod.render;

import com.playermod.tracker.UltimateScanner;
import com.playermod.tracker.UltimateScanner.LockedTarget;
import com.playermod.tracker.UltimateScanner.TargetType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * PlayerESP v9 — ULTIMATE single-module HUD.
 *
 * Uses only UltimateScanner (one module for everything).
 * - Multi-target arrows (up to 5)
 * - Locked targets that DON'T run away
 * - Big arrows with glow + confidence bars
 * - Distance in blocks
 */
public class PlayerESP {

    private static final int BG = 0xCC000000;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFF999999;
    private static final int DARK_GRAY = 0xFF555555;
    private static final int ORANGE = 0xFFFF6600;

    private static final int GLOW_CLOSE = 0xFF00FF00;
    private static final int GLOW_MID = 0xFFFFFF00;
    private static final int GLOW_FAR = 0xFFFF8800;
    private static final int GLOW_EDGE = 0xFFFF3333;

    private final Set<Long> notified = new HashSet<>();
    private long lastNotifyTick = 0;

    public void renderHud(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Font font = mc.font;
        long tick = mc.level.getGameTime();
        Vec3 pos = mc.player.position();
        float yaw = mc.player.getYRot();

        UltimateScanner sc = UltimateScanner.getInstance();
        List<LockedTarget> allTargets = sc.getTargets(pos.x, pos.z, tick);
        List<LockedTarget> arrowTargets = sc.getArrowTargets(pos.x, pos.z, tick);

        int playerC = 0, baseC = 0, triC = 0, susC = 0;
        for (LockedTarget t : allTargets) {
            switch (t.type) { case PLAYER -> playerC++; case BASE -> baseC++;
                case TRIANGULATED -> triC++; case SUSPECT -> susC++; }
        }
        boolean hasTargets = !allTargets.isEmpty();

        // === CORNER HUD ===
        int x = 3, y = 3, w = 170;
        int lines = hasTargets ? 5 : 4;
        int totalH = lines * 10 + 8;

        int topCol = playerC > 0 ? 0xFF00FFFF : baseC > 0 ? 0xFFFF55FF :
                     triC > 0 ? 0xFF00FF88 : susC > 0 ? 0xFFAAAAFF : ORANGE;
        gfx.fill(x, y, x + w, y + 3, topCol);
        gfx.fill(x, y + 3, x + w, y + totalH, BG);

        int ty = y + 5;

        // Title
        gfx.text(font, "PlayerBypass", x + 3, ty, ORANGE, false);
        String status = playerC > 0 ? "\u2605 PLAYER" : baseC > 0 ? "\u2605 BASE" :
                        triC > 0 ? "\u25C6 LOCKED" : susC > 0 ? "DETECTED" : "scanning...";
        int sCol = topCol;
        gfx.text(font, status, x + w - font.width(status) - 3, ty, sCol, false);
        ty += 10;

        // Scan stats
        String stats = "Scn:" + sc.getScanCount();
        gfx.text(font, stats, x + 3, ty, GRAY, false);
        int ox = x + 3 + font.width(stats) + 3;

        drawStat(gfx, font, "T:", sc.getTickCount(), 0xFF00FFFF, ox, ty);
        ox += font.width("T:" + sc.getTickCount()) + 3;
        drawStat(gfx, font, "D:", sc.getDeepCount(), 0xFFFF55FF, ox, ty);
        ox += font.width("D:" + sc.getDeepCount()) + 3;
        drawStat(gfx, font, "S:", sc.getSusCount(), 0xFFAAAAFF, ox, ty);
        ox += font.width("S:" + sc.getSusCount()) + 3;
        drawStat(gfx, font, "U:", sc.getUpdateCount(), 0xFFFFAA00, ox, ty);
        ox += font.width("U:" + sc.getUpdateCount()) + 3;
        drawStat(gfx, font, "E:", sc.getEntityLeakCount(), 0xFFFF5555, ox, ty);
        ty += 10;

        // Storage + NewChunk stats (second line)
        int sx2 = x + 3;
        drawStat(gfx, font, "\u2302:", sc.getStorageCount(), 0xFFFF55FF, sx2, ty);
        sx2 += font.width("\u2302:" + sc.getStorageCount()) + 3;
        drawStat(gfx, font, "Stash:", sc.getStorageHitCount(), 0xFFFFAA55, sx2, ty);
        sx2 += font.width("Stash:" + sc.getStorageHitCount()) + 3;
        drawStat(gfx, font, "New:", sc.getNewChunkCount(), 0xFF55FF55, sx2, ty);
        sx2 += font.width("New:" + sc.getNewChunkCount()) + 3;
        drawStat(gfx, font, "Old:", sc.getOldChunkCount(), 0xFFAAAAAA, sx2, ty);
        ty += 10;

        // Targets + tri
        gfx.text(font, "\u25CF " + allTargets.size() + " targets", x + 3, ty,
                 hasTargets ? WHITE : GRAY, false);
        int rc = sc.getReadingCount();
        if (rc > 0) {
            String tri = "Tri:" + rc;
            gfx.text(font, tri, x + w - font.width(tri) - 3, ty, 0xFF00FF88, false);
        }
        ty += 10;

        // Closest target
        if (hasTargets) {
            LockedTarget cl = allTargets.get(0);
            String info = cl.type.label + " " + (int) cl.distBlocks + "b";
            gfx.text(font, info, x + 3, ty, cl.type.color, false);
            if (!cl.categories.isEmpty()) {
                String cat = " " + cl.categories;
                if (font.width(info + cat) < w - 50)
                    gfx.text(font, cat, x + 3 + font.width(info), ty, GRAY, false);
            }
            String coords = (int) cl.worldX + "," + (int) cl.worldZ;
            gfx.text(font, coords, x + w - font.width(coords) - 3, ty, distGlow((int) cl.distBlocks), false);
        }

        // === SCREEN ARROWS ===
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        for (int i = 0; i < arrowTargets.size(); i++) {
            renderArrow(gfx, font, sw, sh, pos, yaw, arrowTargets.get(i), tick, i);
        }

        // === NOTIFICATIONS ===
        for (LockedTarget t : allTargets) {
            if (!notified.contains(t.id) && tick - lastNotifyTick > 100) {
                notified.add(t.id);
                lastNotifyTick = tick;
                String msg = switch (t.type) {
                    case PLAYER -> "\u00a7e[PB] \u00a7b\u2605\u2605 PLAYER LOCKED \u00a77" +
                        (int)t.worldX + "," + (int)t.worldZ + " \u00a7f(" + t.categories + ")";
                    case BASE -> "\u00a7e[PB] \u00a7d\u2605 BASE FOUND \u00a77" +
                        (int)t.worldX + "," + (int)t.worldZ + " \u00a7f(" + t.blockCount + "blk " + t.categories + ")";
                    case TRIANGULATED -> "\u00a7e[PB] \u00a7a\u25C6 LOCKED \u00a77" +
                        (int)t.worldX + "," + (int)t.worldZ;
                    case SUSPECT -> "\u00a7e[PB] \u00a79\u25CF SUS \u00a77" +
                        (int)t.worldX + "," + (int)t.worldZ;
                };
                if (mc.player != null) {
                    mc.player.sendSystemMessage(Component.literal(msg));
                    float pitch = t.type == TargetType.PLAYER ? 2.5f : t.type == TargetType.BASE ? 2.0f :
                                  t.type == TargetType.TRIANGULATED ? 1.5f : 1.0f;
                    try { mc.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, pitch); }
                    catch (Exception ignored) {}
                }
            }
        }
    }

    private void drawStat(GuiGraphicsExtractor gfx, Font font, String label, int val, int col, int x, int y) {
        gfx.text(font, label, x, y, GRAY, false);
        gfx.text(font, String.valueOf(val), x + font.width(label), y, val > 0 ? col : DARK_GRAY, false);
    }

    private void renderArrow(GuiGraphicsExtractor gfx, Font font, int sw, int sh,
                              Vec3 player, float yaw, LockedTarget t, long tick, int idx) {
        int cx = sw / 2, cy = sh / 2;
        double dx = t.worldX - player.x, dz = t.worldZ - player.z;
        double worldAngle = Math.toDegrees(Math.atan2(-dx, dz));
        double rel = worldAngle - yaw;
        while (rel > 180) rel -= 360;
        while (rel < -180) rel += 360;

        double rad = Math.toRadians(rel);
        double sdx = Math.sin(rad), sdy = -Math.cos(rad);

        int margin = 35 + idx * 10;
        double halfW = cx - margin, halfH = cy - margin;
        if (Math.abs(sdx) < 0.001 && Math.abs(sdy) < 0.001) return;

        double tt = Math.abs(sdx) * halfH > Math.abs(sdy) * halfW ?
                    halfW / Math.abs(sdx) : halfH / Math.abs(sdy);

        int ax = cx + (int)(sdx * tt), ay = cy + (int)(sdy * tt);
        int col = t.type.color;
        int distB = (int) t.distBlocks;

        // Pulsing
        int alpha = 0xEE;
        if (distB < 48) {
            double p = 0.6 + 0.4 * Math.sin(tick * 0.2);
            alpha = (int)(0xFF * p);
        }

        // Panel size (first = biggest)
        int pw = idx == 0 ? 90 : 76;
        int ph = idx == 0 ? 36 : 28;
        int px = Math.max(2, Math.min(sw - pw - 2, ax - pw / 2));
        int py = Math.max(2, Math.min(sh - ph - 2, ay - ph / 2));
        if (px < 180 && py < 60) py = 62; // Don't cover HUD

        // Background
        gfx.fill(px, py, px + pw, py + ph, (alpha << 24) | 0x000000);

        // Thick border (3px)
        gfx.fill(px, py, px + pw, py + 3, col);
        gfx.fill(px, py + ph - 3, px + pw, py + ph, col);
        gfx.fill(px, py, px + 3, py + ph, col);
        gfx.fill(px + pw - 3, py, px + pw, py + ph, col);

        // Outer glow
        int ga = (int)(0x88 * (0.5 + 0.5 * Math.sin(tick * 0.1)));
        int glow = (ga << 24) | (col & 0x00FFFFFF);
        gfx.fill(px - 1, py - 1, px + pw + 1, py, glow);
        gfx.fill(px - 1, py + ph, px + pw + 1, py + ph + 1, glow);
        gfx.fill(px - 1, py, px, py + ph, glow);
        gfx.fill(px + pw, py, px + pw + 1, py + ph, glow);

        int acx = px + pw / 2;

        // Arrow character
        String arrow = dirArrow(rel);
        gfx.text(font, arrow, acx - font.width(arrow) / 2, py + 4, col, true);

        // Distance + type
        String distStr = distB + "b " + t.type.label;
        gfx.text(font, distStr, acx - font.width(distStr) / 2, py + 15, distGlow(distB), true);

        // Confidence bar
        if (t.confidence < 100) {
            int barW = (int)((pw - 8) * t.confidence / 100.0);
            gfx.fill(px + 4, py + ph - 7, px + pw - 4, py + ph - 5, DARK_GRAY);
            gfx.fill(px + 4, py + ph - 7, px + 4 + barW, py + ph - 5, col);
        }

        // Coordinates on first arrow
        if (idx == 0 && ph >= 36) {
            String coords = (int) t.worldX + "," + (int) t.worldZ;
            gfx.text(font, coords, acx - font.width(coords) / 2, py + 25, GRAY, true);
        }

        // Triangle pointer
        int s = 9;
        if (Math.abs(sdx) > Math.abs(sdy)) {
            if (sdx > 0) { for (int i=0;i<s;i++){int h=s-i;gfx.fill(px+pw+i,py+ph/2-h,px+pw+i+1,py+ph/2+h,col);} }
            else { for (int i=0;i<s;i++){int h=s-i;gfx.fill(px-i-1,py+ph/2-h,px-i,py+ph/2+h,col);} }
        } else {
            if (sdy > 0) { for (int i=0;i<s;i++){int w2=s-i;gfx.fill(px+pw/2-w2,py+ph+i,px+pw/2+w2,py+ph+i+1,col);} }
            else { for (int i=0;i<s;i++){int w2=s-i;gfx.fill(px+pw/2-w2,py-i-1,px+pw/2+w2,py-i,col);} }
        }

        // Guide line
        int dashN = idx == 0 ? 12 : 6;
        int semi = (col & 0x00FFFFFF) | (idx == 0 ? 0xAA000000 : 0x55000000);
        int thick = idx == 0 ? 2 : 1;
        double len = Math.sqrt((double)(px+pw/2-cx)*(px+pw/2-cx)+(double)(py+ph/2-cy)*(py+ph/2-cy));
        if (len > 20) {
            double nx = (px+pw/2-cx)/len, ny = (py+ph/2-cy)/len;
            for (int i=0;i<dashN;i++) {
                double ss=0.25+0.55*i/dashN, ee=ss+0.55/(dashN*2);
                gfx.fill(Math.min((int)(cx+nx*len*ss),(int)(cx+nx*len*ee)),
                         Math.min((int)(cy+ny*len*ss),(int)(cy+ny*len*ee)),
                         Math.max((int)(cx+nx*len*ss),(int)(cx+nx*len*ee))+thick,
                         Math.max((int)(cy+ny*len*ss),(int)(cy+ny*len*ee))+thick, semi);
            }
        }
    }

    private int distGlow(int b) {
        if (b <= 48) return GLOW_CLOSE;
        if (b <= 96) return GLOW_MID;
        if (b <= 144) return GLOW_FAR;
        return GLOW_EDGE;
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
