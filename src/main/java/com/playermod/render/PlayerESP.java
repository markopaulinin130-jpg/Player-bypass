package com.playermod.render;

import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PacketDetector;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.SoundDetector;
import com.playermod.tracker.TrackedPlayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;

public class PlayerESP {

    private static final int BG = 0xAA000000;
    private static final int BORDER_TOP = 0xFFFF6600;
    private static final int BORDER_SIDE = 0xFF332200;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFF999999;
    private static final int DARK = 0xFF555555;
    private static final int ORANGE = 0xFFFF8800;
    private static final int CYAN = 0xFF00FFCC;
    private static final int GREEN = 0xFF55FF55;
    private static final int RED = 0xFFFF5555;
    private static final int YELLOW = 0xFFFFFF55;

    public void renderHud(GuiGraphicsExtractor gfx, PlayerTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Collection<TrackedPlayer> players = tracker.getTrackedPlayers();
        ChunkMonitor monitor = tracker.getChunkMonitor();
        Font font = mc.font;
        long tick = mc.level.getGameTime();

        int x = 3;
        int y = 3;
        int w = 145;

        int suspicious = monitor.getDebugSuspiciousCount();
        int fakeF = monitor.getDebugFakeFiltered();
        PacketDetector pd = PacketDetector.getInstance();
        int svd = pd.getServerViewDistance();
        int lvd = monitor.getLearnedViewDist();
        String vd = svd > 0 ? String.valueOf(svd) : (lvd > 0 ? String.valueOf(lvd) : "?");

        // Calculate total height
        int headerH = 10;
        int statsH = 9;
        int playerH = players.isEmpty() ? 9 : players.size() * 30;
        int totalH = headerH + statsH + playerH + 6;

        // Background + border
        gfx.fill(x, y, x + w, y + 2, BORDER_TOP);
        gfx.fill(x, y + 2, x + w, y + totalH, BG);
        gfx.fill(x, y + 2, x + 1, y + totalH, BORDER_SIDE);
        gfx.fill(x + w - 1, y + 2, x + w, y + totalH, BORDER_SIDE);

        // Title
        int ty = y + 3;
        String title = "PlayerBypass";
        int count = players.size();
        gfx.text(font, title, x + 3, ty, ORANGE, false);
        if (count > 0) {
            String ct = " " + count;
            gfx.text(font, ct, x + 3 + font.width(title), ty, WHITE, false);
        }
        ty += headerH + 1;

        // Stats
        String stats = "C:" + suspicious + " F:" + fakeF + " VD:" + vd;
        gfx.text(font, stats, x + 3, ty, DARK, false);
        ty += statsH + 2;

        if (players.isEmpty()) {
            gfx.text(font, suspicious > 0 ? "scanning..." : "no players", x + 3, ty, GRAY, false);
            return;
        }

        Vec3 pos = mc.player.position();
        float yaw = mc.player.getYRot();

        for (TrackedPlayer tp : players) {
            double angle = tp.getAngleTo(pos, yaw);
            int dist = tp.getChunkDistance(pos);
            double conf = tp.getConfidence();

            // Arrow + distance
            String arrow = dirArrow(angle);
            String dir = dirTag(angle);
            int distColor = dist <= 3 ? GREEN : (dist <= 10 ? YELLOW : WHITE);
            gfx.text(font, arrow, x + 3, ty, ORANGE, false);
            gfx.text(font, " " + dist + "c " + dir, x + 3 + font.width(arrow), ty, distColor, false);

            // Time on right side
            String time = tp.formatTime(tick);
            gfx.text(font, time, x + w - font.width(time) - 3, ty, DARK, false);
            ty += 10;

            // Confidence or pinpoint
            if (tp.isPinpointed() && tp.getEstimatedPos() != null) {
                String pin = "@ " + (int) tp.getEstimatedPos().x + ", " + (int) tp.getEstimatedPos().z;
                gfx.text(font, pin, x + 3, ty, CYAN, false);
            } else {
                // Mini bar
                int barW = 50;
                int barH = 5;
                int bx = x + 3;
                int by = ty + 2;
                gfx.fill(bx, by, bx + barW, by + barH, 0xFF222222);
                int filled = (int) (barW * conf / 100.0);
                int barColor = conf >= 70 ? GREEN : (conf >= 40 ? YELLOW : RED);
                gfx.fill(bx, by, bx + filled, by + barH, barColor);
                gfx.text(font, String.format("%.0f%%", conf), bx + barW + 3, ty, barColor, false);
            }

            ty += 12;
            // Separator
            gfx.fill(x + 3, ty, x + w - 3, ty + 1, 0xFF222222);
            ty += 8;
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
