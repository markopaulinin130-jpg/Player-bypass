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

    private long lastScanTick = -1;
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

        // Only show CONFIRMED chunks within 12 chunks
        Set<ChunkPos> confirmedChunks = monitor.getConfirmedRealChunks();
        ChunkPos playerChunk = mc.player.chunkPosition();

        // Filter: only within 12 chunks of player
        List<ChunkPos> nearChunks = new ArrayList<>();
        for (ChunkPos cp : confirmedChunks) {
            int dx = Math.abs(cp.x() - playerChunk.x());
            int dz = Math.abs(cp.z() - playerChunk.z());
            if (Math.max(dx, dz) <= 12) {
                nearChunks.add(cp);
            }
        }
        int chunkCount = nearChunks.size();
        int maxShow = Math.min(chunkCount, 6);

        if (lastScanTick < 0 || tick - lastScanTick >= SCAN_INTERVAL_TICKS) lastScanTick = tick;
        int scanSec = Math.max(0, (int)((SCAN_INTERVAL_TICKS - (tick - lastScanTick)) / 20));

        int lines = 1;
        if (!players.isEmpty()) lines += players.size() * 3;
        else if (chunkCount > 0) lines += 1 + maxShow + (chunkCount > maxShow ? 1 : 0);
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

        // Only confirmed chunks shown
        if (chunkCount > 0 && players.isEmpty()) {
            gfx.text(font, "chunk", x + 4, ty, GRAY, false);
            ty += 10;
            for (int i = 0; i < maxShow; i++) {
                ChunkPos cp = nearChunks.get(i);
                int blockX = cp.x() * 16 + 8;
                int blockZ = cp.z() * 16 + 8;
                int dist = Math.max(Math.abs(cp.x() - playerChunk.x()),
                                    Math.abs(cp.z() - playerChunk.z()));

                // Color by distance
                int color = dist <= 3 ? GREEN : (dist <= 6 ? YELLOW : (dist <= 9 ? ORANGE : RED));

                String dot = "\u25CF ";
                gfx.text(font, dot, x + 3, ty, color, false);
                gfx.text(font, blockX + ", " + blockZ + " (" + dist + "c)", x + 3 + font.width(dot), ty, color, false);
                ty += 10;
            }
            if (chunkCount > maxShow) {
                gfx.text(font, "+" + (chunkCount - maxShow) + " more", x + 4, ty, DARK, false);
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
