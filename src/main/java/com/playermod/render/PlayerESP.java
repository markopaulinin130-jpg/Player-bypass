package com.playermod.render;

import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PacketDetector;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.SoundDetector;
import com.playermod.tracker.TimingAnalyzer;
import com.playermod.tracker.TrackedPlayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;

public class PlayerESP {

    private static final int BG_COLOR = 0xCC000000;
    private static final int BORDER = 0xFFFF8800;
    private static final int TITLE_COLOR = 0xFFFFAA00;
    private static final int TEXT_WHITE = 0xFFFFFFFF;
    private static final int TEXT_GRAY = 0xFFAAAAAA;
    private static final int TEXT_DARK = 0xFF666666;
    private static final int GREEN = 0xFF44FF44;
    private static final int ORANGE = 0xFFFFAA00;
    private static final int CYAN = 0xFF44FFFF;
    private static final int RED = 0xFFFF4444;

    public void renderHud(GuiGraphicsExtractor gfx, PlayerTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Collection<TrackedPlayer> players = tracker.getTrackedPlayers();
        ChunkMonitor monitor = tracker.getChunkMonitor();
        Font font = mc.font;
        long tick = mc.level.getGameTime();

        int x = 4;
        int y = 4;
        int w = 170;

        // Header
        drawRect(gfx, x - 2, y - 2, x + w + 2, y + 12, BORDER);
        drawRect(gfx, x - 1, y - 1, x + w + 1, y + 11, BG_COLOR);
        String header = players.isEmpty()
                ? "PlayerBypass - Scanning..."
                : "PlayerBypass - " + players.size() + " Found";
        gfx.text(font, header, x + 2, y + 1, TITLE_COLOR, false);
        y += 14;

        // Stats line
        int suspicious = monitor.getDebugSuspiciousCount();
        int fakeF = monitor.getDebugFakeFiltered();
        PacketDetector pd = PacketDetector.getInstance();
        SoundDetector sd = SoundDetector.getInstance();
        int svd = pd.getServerViewDistance();
        int lvd = monitor.getLearnedViewDist();
        String vd = svd > 0 ? String.valueOf(svd) : (lvd > 0 ? String.valueOf(lvd) : "?");

        drawRect(gfx, x - 2, y - 1, x + w + 2, y + 9, 0x99000000);
        gfx.text(font, "Chunks:" + suspicious + " Fake:" + fakeF + " VD:" + vd, x + 2, y, TEXT_DARK, false);
        y += 11;

        if (players.isEmpty()) {
            drawRect(gfx, x - 2, y - 1, x + w + 2, y + 10, BG_COLOR);
            String msg = suspicious > 0 ? suspicious + " suspicious chunks" : "No hidden players";
            gfx.text(font, msg, x + 3, y + 1, suspicious > 0 ? ORANGE : TEXT_GRAY, false);
            return;
        }

        Vec3 pos = mc.player.position();
        float yaw = mc.player.getYRot();

        for (TrackedPlayer tp : players) {
            drawRect(gfx, x - 2, y - 1, x + w + 2, y + 48, BG_COLOR);
            drawRect(gfx, x - 2, y - 1, x, y + 48, BORDER);

            // Title
            int tc = tp.isPinpointed() ? CYAN : TITLE_COLOR;
            gfx.text(font, "Hidden Player #" + tp.getId(), x + 3, y + 1, tc, false);
            y += 11;

            // Direction + distance
            double angle = tp.getAngleTo(pos, yaw);
            int dist = tp.getChunkDistance(pos);
            gfx.text(font, dirArrow(angle) + " " + dist + " chunks " + dirLabel(angle), x + 4, y, TEXT_WHITE, false);
            y += 10;

            // Time
            gfx.text(font, "Time: " + tp.formatTime(tick), x + 4, y, TEXT_GRAY, false);
            y += 10;

            // Pinpoint
            double conf = tp.getConfidence();
            if (tp.isPinpointed() && tp.getEstimatedPos() != null) {
                String p = "\u2714 PINPOINTED @ " + (int) tp.getEstimatedPos().x + ", " + (int) tp.getEstimatedPos().z;
                gfx.text(font, p, x + 4, y, CYAN, false);
            } else {
                int cc = conf >= 70 ? GREEN : (conf >= 40 ? ORANGE : RED);
                gfx.text(font, makeBar(conf) + " " + String.format("%.0f%%", conf), x + 4, y, cc, false);
            }

            y += 16;
        }
    }

    private String makeBar(double pct) {
        int f = (int)(pct / 10);
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 10; i++) sb.append(i < f ? "|" : ".");
        sb.append("]");
        return sb.toString();
    }

    private void drawRect(GuiGraphicsExtractor gfx, int x1, int y1, int x2, int y2, int c) {
        gfx.fill(x1, y1, x2, y2, c);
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

    private String dirLabel(double a) {
        if (a >= -22.5 && a < 22.5) return "Ahead";
        if (a >= 22.5 && a < 67.5) return "Front-R";
        if (a >= 67.5 && a < 112.5) return "Right";
        if (a >= 112.5 && a < 157.5) return "Back-R";
        if (a >= 157.5 || a < -157.5) return "Behind";
        if (a >= -157.5 && a < -112.5) return "Back-L";
        if (a >= -112.5 && a < -67.5) return "Left";
        if (a >= -67.5 && a < -22.5) return "Front-L";
        return "?";
    }
}
