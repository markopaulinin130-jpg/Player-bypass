package com.playermod.render;

import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TrackedPlayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

public class PlayerESP {

    private static final int BG = 0xFF000000;
    private static final int BORDER_TOP = 0xFFFF6600;
    private static final int BORDER_SIDE = 0xFF222222;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFF999999;
    private static final int DARK = 0xFF555555;
    private static final int ORANGE = 0xFFFF8800;
    private static final int CYAN = 0xFF00FFCC;
    private static final int GREEN = 0xFF55FF55;
    private static final int RED = 0xFFFF5555;
    private static final int YELLOW = 0xFFFFFF55;

    // Suschunk colors by age/state
    private static final int SUS_NEW = 0xFFFFFF55;       // yellow - just found
    private static final int SUS_PERSIST = 0xFFFF8800;    // orange - persisting
    private static final int SUS_CONFIRMED = 0xFFFF3333;  // red - confirmed real
    private static final int SUS_SOUND = 0xFFFF55FF;      // magenta - sound correlated

    private long lastScanTick = 0;
    private static final int SCAN_INTERVAL_TICKS = 200;

    public void renderHud(GuiGraphicsExtractor gfx, PlayerTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Collection<TrackedPlayer> players = tracker.getTrackedPlayers();
        ChunkMonitor monitor = tracker.getChunkMonitor();
        Font font = mc.font;
        long tick = mc.level.getGameTime();

        int x = 3;
        int y = 3;
        int w = 160;

        Set<ChunkPos> susChunks = monitor.getSuspiciousChunks();
        Set<ChunkPos> confirmedChunks = monitor.getConfirmedRealChunks();
        int susCount = susChunks.size();

        long elapsed = tick - lastScanTick;
        if (elapsed >= SCAN_INTERVAL_TICKS) lastScanTick = tick;
        int scanSec = (int)((SCAN_INTERVAL_TICKS - (tick - lastScanTick)) / 20);

        List<ChunkPos> chunkList = new ArrayList<>(susChunks);
        int maxChunks = Math.min(chunkList.size(), 6);

        int lines = 1;
        if (!players.isEmpty()) lines += players.size() * 3;
        else if (susCount > 0) lines += maxChunks + (susCount > maxChunks ? 1 : 0);
        else lines += 1;
        int totalH = lines * 10 + 6;

        gfx.fill(x, y, x + w, y + 2, BORDER_TOP);
        gfx.fill(x, y + 2, x + w, y + totalH, BG);
        gfx.fill(x, y + 2, x + 1, y + totalH, BORDER_SIDE);
        gfx.fill(x + w - 1, y + 2, x + w, y + totalH, BORDER_SIDE);
        gfx.fill(x, y + totalH - 1, x + w, y + totalH, BORDER_SIDE);

        int ty = y + 4;

        gfx.text(font, "PlayerBypass", x + 3, ty, ORANGE, false);
        String scanTxt = "scan " + scanSec + "s";
        gfx.text(font, scanTxt, x + w - font.width(scanTxt) - 4, ty, DARK, false);
        ty += 11;

        // Suschunk list with COLORS
        if (susCount > 0 && players.isEmpty()) {
            for (int i = 0; i < maxChunks; i++) {
                ChunkPos cp = chunkList.get(i);
                int blockX = cp.x() * 16 + 8;
                int blockZ = cp.z() * 16 + 8;

                // Pick color based on chunk state
                int color;
                if (confirmedChunks.contains(cp)) {
                    color = SUS_CONFIRMED; // red = confirmed real player
                } else {
                    // Check age
                    long age = monitor.getChunkAge(cp, tick);
                    if (age > 400) {
                        color = SUS_PERSIST; // orange = been there a while
                    } else {
                        color = SUS_NEW; // yellow = just appeared
                    }
                }

                // Color dot + coords
                String dot = "\u25CF ";
                gfx.text(font, dot, x + 3, ty, color, false);
                gfx.text(font, blockX + ", " + blockZ, x + 3 + font.width(dot), ty, color, false);
                ty += 10;
            }
            if (susCount > maxChunks) {
                gfx.text(font, "+" + (susCount - maxChunks) + " more", x + 4, ty, DARK, false);
            }
            return;
        }

        if (players.isEmpty()) {
            gfx.text(font, "no players", x + 4, ty, GRAY, false);
            return;
        }

        Vec3 pos = mc.player.position();
        float yaw = mc.player.getYRot();

        for (TrackedPlayer tp : players) {
            double angle = tp.getAngleTo(pos, yaw);
            int dist = tp.getChunkDistance(pos);
            double conf = tp.getConfidence();

            String arrow = dirArrow(angle);
            String dir = dirTag(angle);
            int distColor = dist <= 3 ? GREEN : (dist <= 10 ? YELLOW : WHITE);
            gfx.text(font, arrow, x + 3, ty, ORANGE, false);
            gfx.text(font, " " + dist + "c " + dir, x + 3 + font.width(arrow), ty, distColor, false);
            String time = tp.formatTime(tick);
            gfx.text(font, time, x + w - font.width(time) - 4, ty, DARK, false);
            ty += 10;

            if (tp.isPinpointed() && tp.getEstimatedPos() != null) {
                gfx.text(font, "@ " + (int)tp.getEstimatedPos().x + ", " + (int)tp.getEstimatedPos().z, x + 4, ty, CYAN, false);
            } else {
                int barW = 50, barH = 5, bx = x + 4, by = ty + 2;
                gfx.fill(bx, by, bx + barW, by + barH, 0xFF222222);
                int filled = (int)(barW * conf / 100.0);
                int barColor = conf >= 70 ? GREEN : (conf >= 40 ? YELLOW : RED);
                gfx.fill(bx, by, bx + filled, by + barH, barColor);
                gfx.text(font, String.format("%.0f%%", conf), bx + barW + 3, ty, barColor, false);
            }
            ty += 10;

            gfx.fill(x + 3, ty + 2, x + w - 3, ty + 3, 0xFF222222);
            ty += 10;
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

    private String dirTag(double a) {
        if (a >= -22.5 && a < 22.5) return "ahead";
        if (a >= 22.5 && a < 67.5) return "FR";
        if (a >= 67.5 && a < 112.5) return "right";
        if (a >= 112.5 && a < 157.5) return "BR";
        if (a >= 157.5 || a < -157.5) return "behind";
        if (a >= -157.5 && a < -112.5) return "BL";
        if (a >= -112.5 && a < -67.5) return "left";
        if (a >= -67.5 && a < -22.5) return "FL";
        return "?";
    }
}
