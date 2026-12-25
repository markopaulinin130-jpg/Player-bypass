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
    private static final int BORDER_PINK = 0xFFDD44DD;
    private static final int TITLE_PINK = 0xFFFF66FF;
    private static final int TEXT_WHITE = 0xFFFFFFFF;
    private static final int TEXT_GRAY = 0xFFAAAAAA;
    private static final int TEXT_DARK_GRAY = 0xFF666666;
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
        int w = 180;

        // Header bar
        drawRect(gfx, x - 2, y - 2, x + w + 2, y + 12, BORDER_PINK);
        drawRect(gfx, x - 1, y - 1, x + w + 1, y + 11, BG_COLOR);
        String header;
        if (players.isEmpty()) {
            header = "PLAYERMOD - Scanning...";
        } else {
            header = "PLAYERMOD - " + players.size() + " Player(s)";
        }
        gfx.text(font, header, x + 2, y + 1, TITLE_PINK, false);
        y += 14;

        // Debug info line
        drawRect(gfx, x - 2, y - 1, x + w + 2, y + 10, 0x99000000);
        PacketDetector pd = PacketDetector.getInstance();
        SoundDetector sd = SoundDetector.getInstance();
        TimingAnalyzer ta = TimingAnalyzer.getInstance();
        int suspicious = monitor.getDebugSuspiciousCount();
        int svd = pd.getServerViewDistance();
        int lvd = monitor.getLearnedViewDist();
        String vdStr = svd > 0 ? String.valueOf(svd) : (lvd > 0 ? String.valueOf(lvd) : "?");
        int pktHits = pd.getPacketChunkCount();
        int sndHits = sd.getTotalHits();
        int timAnom = ta.getTickAnomalyCount();
        String learnStr = ta.isLearning() ? " LEARN" : "";
        int fakeF = monitor.getDebugFakeFiltered();
        int confReal = monitor.getDebugConfirmedReal();
        String debug = "S:" + suspicious + " P:" + pktHits + " Snd:" + sndHits
                + " T:" + timAnom + " VD:" + vdStr + learnStr;
        gfx.text(font, debug, x + 3, y + 1, TEXT_DARK_GRAY, false);
        y += 10;
        // Anti-fake stats line
        if (fakeF > 0 || confReal > 0) {
            String afLine = "AF:" + fakeF + " filtered | " + confReal + " confirmed";
            gfx.text(font, afLine, x + 3, y + 1, TEXT_DARK_GRAY, false);
            y += 10;
        }

        if (players.isEmpty()) {
            drawRect(gfx, x - 2, y - 1, x + w + 2, y + 11, BG_COLOR);
            if (suspicious > 0) {
                gfx.text(font, suspicious + " suspicious chunks found", x + 4, y + 1, ORANGE, false);
            } else {
                gfx.text(font, "No hidden players found", x + 4, y + 1, TEXT_GRAY, false);
            }
            return;
        }

        Vec3 playerPos = mc.player.position();
        float playerYaw = mc.player.getYRot();

        for (TrackedPlayer tp : players) {
            int entryH = 58;

            // Background
            drawRect(gfx, x - 2, y - 1, x + w + 2, y + entryH, BG_COLOR);
            // Pink left accent
            drawRect(gfx, x - 2, y - 1, x, y + entryH, BORDER_PINK);

            // "Hidden Player #N"
            int titleColor = tp.isPinpointed() ? CYAN : TITLE_PINK;
            gfx.text(font, "Hidden Player #" + tp.getId(), x + 3, y + 1, titleColor, false);
            y += 11;

            // Direction arrow + distance
            double angle = tp.getAngleTo(playerPos, playerYaw);
            String arrow = dirArrow(angle);
            String compass = dirLabel(angle);
            int chunkDist = tp.getChunkDistance(playerPos);
            String distStr = chunkDist + " chunks " + compass;

            gfx.text(font, arrow + " " + distStr, x + 5, y + 1, TEXT_WHITE, false);
            y += 10;

            // Time + signals
            String timeStr = "Time: " + tp.formatTime(tick) + "  Sig:" + tp.getSignalCount();
            if (tp.getSoundSignals() > 0) timeStr += " \u266A" + tp.getSoundSignals();
            gfx.text(font, timeStr, x + 5, y + 1, TEXT_WHITE, false);
            y += 10;

            // Pinpoint status
            double conf = tp.getConfidence();
            if (tp.isPinpointed()) {
                gfx.text(font, "\u2714 PINPOINTED!", x + 5, y + 1, CYAN, false);
            } else {
                int confColor = conf >= 70 ? GREEN : (conf >= 40 ? ORANGE : RED);
                String bar = makeBar(conf);
                gfx.text(font, "Pinpoint: " + bar + " " + String.format("%.0f%%", conf), x + 5, y + 1, confColor, false);
            }
            y += 10;

            // Walk guidance or coords
            if (tp.isPinpointed() && tp.getEstimatedPos() != null) {
                String pos = "@ " + (int) tp.getEstimatedPos().x + ", " + (int) tp.getEstimatedPos().z;
                gfx.text(font, pos, x + 5, y + 1, CYAN, false);
            } else if (!tp.getSuggestedDirName().isEmpty()) {
                String walk = "\u2192 Walk " + tp.getSuggestedDirName() + " ~" + tp.getSuggestedWalkDist() + "b to narrow";
                gfx.text(font, walk, x + 5, y + 1, ORANGE, false);
            } else {
                gfx.text(font, "\u2192 Move around to triangulate", x + 5, y + 1, TEXT_GRAY, false);
            }

            y += 18;
        }
    }

    private String makeBar(double percent) {
        int filled = (int)(percent / 10);
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 10; i++) {
            sb.append(i < filled ? "|" : ".");
        }
        sb.append("]");
        return sb.toString();
    }

    private void drawRect(GuiGraphicsExtractor gfx, int x1, int y1, int x2, int y2, int color) {
        gfx.fill(x1, y1, x2, y2, color);
    }

    private String dirArrow(double angle) {
        if (angle >= -22.5 && angle < 22.5) return "\u2191";
        if (angle >= 22.5 && angle < 67.5) return "\u2197";
        if (angle >= 67.5 && angle < 112.5) return "\u2192";
        if (angle >= 112.5 && angle < 157.5) return "\u2198";
        if (angle >= 157.5 || angle < -157.5) return "\u2193";
        if (angle >= -157.5 && angle < -112.5) return "\u2199";
        if (angle >= -112.5 && angle < -67.5) return "\u2190";
        if (angle >= -67.5 && angle < -22.5) return "\u2196";
        return "?";
    }

    private String dirLabel(double angle) {
        if (angle >= -22.5 && angle < 22.5) return "Ahead";
        if (angle >= 22.5 && angle < 67.5) return "Front-R";
        if (angle >= 67.5 && angle < 112.5) return "Right";
        if (angle >= 112.5 && angle < 157.5) return "Back-R";
        if (angle >= 157.5 || angle < -157.5) return "Behind";
        if (angle >= -157.5 && angle < -112.5) return "Back-L";
        if (angle >= -112.5 && angle < -67.5) return "Left";
        if (angle >= -67.5 && angle < -22.5) return "Front-L";
        return "?";
    }
}
