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
    private static final int MAGENTA = 0xFFFF55FF;

    private long lastScanTick = -1;
    private static final int SCAN_INTERVAL_TICKS = 200;

    public void renderHud(GuiGraphicsExtractor gfx, PlayerTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Collection<TrackedPlayer> players = tracker.getTrackedPlayers();
        ChunkMonitor monitor = tracker.getChunkMonitor();
        Font font = mc.font;
        long tick = mc.level.getGameTime();
        Vec3 pos = mc.player.position();
        float yaw = mc.player.getYRot();
        ChunkPos playerChunk = mc.player.chunkPosition();

        int x = 3;
        int y = 3;
        int w = 200;

        // Get suspicious chunks within 12c, exclude self (within 2c)
        Set<ChunkPos> susChunks = monitor.getSuspiciousChunks();
        List<ChunkPos> nearChunks = new ArrayList<>();
        for (ChunkPos cp : susChunks) {
            int dx = Math.abs(cp.x() - playerChunk.x());
            int dz = Math.abs(cp.z() - playerChunk.z());
            int chebDist = Math.max(dx, dz);
            // Skip chunks too close (that's YOU) or too far
            if (chebDist >= 2 && chebDist <= 12) {
                nearChunks.add(cp);
            }
        }

        // Pick the 1 best suschunk — oldest persistent
        if (nearChunks.size() > 1) {
            nearChunks.sort((a, b) -> {
                long ageA = monitor.getChunkAge(a, tick);
                long ageB = monitor.getChunkAge(b, tick);
                return Long.compare(ageB, ageA);
            });
            nearChunks = new ArrayList<>(nearChunks.subList(0, 1));
        }

        boolean hasSusChunk = !nearChunks.isEmpty();
        boolean hasPlayer = !players.isEmpty();

        // Timer
        if (lastScanTick < 0 || tick - lastScanTick >= SCAN_INTERVAL_TICKS) lastScanTick = tick;
        int scanSec = Math.max(0, (int)((SCAN_INTERVAL_TICKS - (tick - lastScanTick)) / 20));

        // Height calc
        int lines = 1; // title
        if (hasSusChunk) lines += 1; // suschunk line
        if (hasPlayer) {
            // Only show 1 tracked player (the highest confidence one)
            lines += 2; // arrow + pinpoint/confidence
        }
        if (!hasSusChunk && !hasPlayer) lines += 1; // "no players"
        int totalH = lines * 11 + 8;

        // Background
        gfx.fill(x, y, x + w, y + 2, BORDER_TOP);
        gfx.fill(x, y + 2, x + w, y + totalH, BG);
        gfx.fill(x, y + 2, x + 1, y + totalH, BORDER_SIDE);
        gfx.fill(x + w - 1, y + 2, x + w, y + totalH, BORDER_SIDE);
        gfx.fill(x, y + totalH - 1, x + w, y + totalH, BORDER_SIDE);

        int ty = y + 4;

        // Title
        gfx.text(font, "PlayerBypass", x + 3, ty, ORANGE, false);
        String scanTxt = "scan " + scanSec + "s";
        gfx.text(font, scanTxt, x + w - font.width(scanTxt) - 4, ty, DARK, false);
        ty += 11;

        // === SUSCHUNK — the main display ===
        if (hasSusChunk) {
            ChunkPos cp = nearChunks.get(0);
            int blockX = cp.x() * 16 + 8;
            int blockZ = cp.z() * 16 + 8;
            int dist = Math.max(Math.abs(cp.x() - playerChunk.x()),
                                Math.abs(cp.z() - playerChunk.z()));

            // Arrow toward suschunk from player POV
            double dx2 = blockX - pos.x;
            double dz2 = blockZ - pos.z;
            double worldAngle = Math.toDegrees(Math.atan2(-dx2, dz2));
            double relAngle = worldAngle - yaw;
            while (relAngle > 180) relAngle -= 360;
            while (relAngle < -180) relAngle += 360;
            String arrow = dirArrow(relAngle);

            // Color: green if close, yellow mid, orange far, red edge
            int color;
            if (dist <= 3) color = GREEN;
            else if (dist <= 6) color = YELLOW;
            else if (dist <= 9) color = ORANGE;
            else color = RED;

            // "↗ suschunk 131704, 37544 (5c)"
            String susText = arrow + " suschunk " + blockX + ", " + blockZ + " (" + dist + "c)";
            gfx.text(font, susText, x + 3, ty, color, false);
            ty += 11;
        }

        // === TRACKED PLAYER (best 1 only) ===
        if (hasPlayer) {
            // Pick the highest confidence player
            TrackedPlayer best = null;
            for (TrackedPlayer tp : players) {
                if (best == null || tp.getConfidence() > best.getConfidence()) best = tp;
            }

            if (best != null) {
                double angle = best.getAngleTo(pos, yaw);
                int dist = best.getChunkDistance(pos);
                double conf = best.getConfidence();
                String arrow = dirArrow(angle);
                String dir = dirTag(angle);
                String time = best.formatTime(tick);

                int distColor = dist <= 3 ? GREEN : (dist <= 10 ? YELLOW : WHITE);
                gfx.text(font, arrow + " " + dist + "c " + dir, x + 3, ty, distColor, false);
                gfx.text(font, time, x + w - font.width(time) - 4, ty, DARK, false);
                ty += 11;

                if (best.isPinpointed() && best.getEstimatedPos() != null) {
                    String pinText = "@ " + (int) best.getEstimatedPos().x + ", " + (int) best.getEstimatedPos().z;
                    gfx.text(font, pinText, x + 4, ty, CYAN, false);
                } else {
                    // Confidence bar
                    int barW = 50, barH = 5, bx = x + 4, by = ty + 3;
                    gfx.fill(bx, by, bx + barW, by + barH, 0xFF222222);
                    int filled = (int) (barW * conf / 100.0);
                    int barColor = conf >= 70 ? GREEN : (conf >= 40 ? YELLOW : RED);
                    gfx.fill(bx, by, bx + filled, by + barH, barColor);
                    gfx.text(font, String.format("%.0f%%", conf), bx + barW + 3, ty, barColor, false);
                }
                ty += 11;
            }
        }

        // Nothing found
        if (!hasSusChunk && !hasPlayer) {
            gfx.text(font, "no players", x + 4, ty, GRAY, false);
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
