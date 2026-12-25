package com.playermod.render;

import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TrackedPlayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;

public class PlayerESP {

    private static final int BG_COLOR = 0xCC000000;
    private static final int BORDER_PINK = 0xFFDD44DD;
    private static final int TITLE_PINK = 0xFFFF66FF;
    private static final int TEXT_WHITE = 0xFFFFFFFF;
    private static final int TEXT_GRAY = 0xFFAAAAAA;
    private static final int GREEN = 0xFF44FF44;
    private static final int ORANGE = 0xFFFFAA00;
    private static final int CYAN = 0xFF44FFFF;

    public void renderHud(GuiGraphics gfx, PlayerTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Collection<TrackedPlayer> players = tracker.getTrackedPlayers();
        Font font = mc.font;
        long tick = mc.level.getGameTime();

        int x = 4;
        int y = 4;
        int w = 170;

        // Header bar
        drawRect(gfx, x - 2, y - 2, x + w + 2, y + 12, BORDER_PINK);
        drawRect(gfx, x - 1, y - 1, x + w + 1, y + 11, BG_COLOR);
        String header = "PLAYERMOD";
        if (players.isEmpty()) {
            header += " - Scanning...";
        } else {
            header += " - " + players.size() + " Player(s)";
        }
        gfx.drawString(font, header, x + 2, y + 1, TITLE_PINK, false);
        y += 14;

        if (players.isEmpty()) {
            drawRect(gfx, x - 2, y - 1, x + w + 2, y + 11, BG_COLOR);
            gfx.drawString(font, "No hidden players found", x + 4, y + 1, TEXT_GRAY, false);
            return;
        }

        Vec3 playerPos = mc.player.position();
        float playerYaw = mc.player.getYRot();

        for (TrackedPlayer tp : players) {
            int entryStart = y;
            int entryH = 56;

            // Background
            drawRect(gfx, x - 2, y - 1, x + w + 2, y + entryH, BG_COLOR);
            // Pink left accent
            drawRect(gfx, x - 2, y - 1, x, y + entryH, BORDER_PINK);

            // "Hidden Player #N"
            gfx.drawString(font, "Hidden Player #" + tp.getId(), x + 3, y + 1, TITLE_PINK, false);
            y += 11;

            // Direction arrow + distance
            double angle = tp.getAngleTo(playerPos, playerYaw);
            String arrow = dirArrow(angle);
            String compass = dirLabel(angle);
            int chunkDist = tp.getChunkDistance(playerPos);
            String distStr = chunkDist + " chunks away";

            gfx.drawString(font, arrow + " " + compass + "  " + distStr, x + 5, y + 1, TEXT_WHITE, false);
            y += 10;

            // Time
            gfx.drawString(font, "Time: " + tp.formatTime(tick), x + 5, y + 1, TEXT_WHITE, false);
            y += 10;

            // Pinpoint %
            double conf = tp.getConfidence();
            int confColor = conf >= 95 ? CYAN : (conf >= 50 ? GREEN : ORANGE);
            if (tp.isPinpointed()) {
                gfx.drawString(font, "PINPOINTED!", x + 5, y + 1, CYAN, false);
            } else {
                gfx.drawString(font, "Pinpoint: " + String.format("%.0f%%", conf), x + 5, y + 1, confColor, false);
            }
            y += 10;

            // Walk guidance or coords
            if (tp.isPinpointed() && tp.getEstimatedPos() != null) {
                String pos = "@ " + (int) tp.getEstimatedPos().x + ", " + (int) tp.getEstimatedPos().z;
                gfx.drawString(font, pos, x + 5, y + 1, CYAN, false);
            } else if (!tp.getSuggestedDirName().isEmpty()) {
                String walk = "> Walk " + tp.getSuggestedDirName() + " ~" + tp.getSuggestedWalkDist() + "b";
                gfx.drawString(font, walk, x + 5, y + 1, ORANGE, false);
            }

            y += 16;
        }
    }

    private void drawRect(GuiGraphics gfx, int x1, int y1, int x2, int y2, int color) {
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
