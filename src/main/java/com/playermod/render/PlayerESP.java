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
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;
import java.util.Set;

public class PlayerESP {

    private static final int BG_COLOR = 0xCC000000;
    private static final int BORDER_ORANGE = 0xFFFF8800;
    private static final int TITLE_ORANGE = 0xFFFFAA00;
    private static final int TEXT_WHITE = 0xFFFFFFFF;
    private static final int TEXT_GRAY = 0xFFAAAAAA;
    private static final int TEXT_DARK_GRAY = 0xFF666666;
    private static final int GREEN = 0xFF44FF44;
    private static final int ORANGE = 0xFFFFAA00;
    private static final int CYAN = 0xFF44FFFF;
    private static final int RED = 0xFFFF4444;
    private static final int PINK = 0xFFFF66FF;

    // Grid colors (like Activity v4)
    private static final int GRID_EMPTY = 0xFF1A1A2E;       // Dark blue-black (not loaded)
    private static final int GRID_LOADED = 0xFF2A2A3E;      // Slightly lighter (normal loaded)
    private static final int GRID_SUSPICIOUS = 0xFFDD6600;   // Orange (suspicious chunk)
    private static final int GRID_CONFIRMED = 0xFFFF4400;    // Bright orange-red (confirmed real)
    private static final int GRID_SOUND = 0xFFFF00FF;        // Magenta (sound detected here)
    private static final int GRID_PINPOINT = 0xFF00FFFF;     // Cyan (pinpointed)
    private static final int GRID_PLAYER = 0xFF44FF44;       // Green (you)
    private static final int GRID_FAKE = 0xFF442244;         // Dark purple (filtered fake)
    private static final int GRID_BORDER = 0xFF333355;       // Grid line color

    // Grid settings
    private static final int GRID_SIZE = 21;    // 21x21 chunks shown
    private static final int CELL_SIZE = 6;     // pixels per cell
    private static final int GRID_HALF = GRID_SIZE / 2;

    public void renderHud(GuiGraphicsExtractor gfx, PlayerTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Collection<TrackedPlayer> players = tracker.getTrackedPlayers();
        ChunkMonitor monitor = tracker.getChunkMonitor();
        Font font = mc.font;
        long tick = mc.level.getGameTime();
        ChunkPos playerChunk = mc.player.chunkPosition();

        // Get all chunk sets
        Set<ChunkPos> suspiciousChunks = monitor.getSuspiciousChunks();
        Set<ChunkPos> confirmedChunks = monitor.getConfirmedRealChunks();

        int x = 4;
        int y = 4;

        // === CHUNK GRID (Activity v4 style) ===
        int gridW = GRID_SIZE * CELL_SIZE;
        int gridH = GRID_SIZE * CELL_SIZE;

        // Grid background + border
        drawRect(gfx, x - 2, y - 2, x + gridW + 2, y + gridH + 2, BORDER_ORANGE);
        drawRect(gfx, x - 1, y - 1, x + gridW + 1, y + gridH + 1, BG_COLOR);

        // Draw chunk cells
        for (int gx = 0; gx < GRID_SIZE; gx++) {
            for (int gz = 0; gz < GRID_SIZE; gz++) {
                int chunkX = playerChunk.x() + gx - GRID_HALF;
                int chunkZ = playerChunk.z() + gz - GRID_HALF;
                ChunkPos cp = new ChunkPos(chunkX, chunkZ);

                int cellX = x + gx * CELL_SIZE;
                int cellY = y + gz * CELL_SIZE;

                // Determine cell color
                int color;
                if (gx == GRID_HALF && gz == GRID_HALF) {
                    // Player position = green
                    color = GRID_PLAYER;
                } else if (isPinpointChunk(cp, players)) {
                    color = GRID_PINPOINT;
                } else if (hasSoundAt(cp)) {
                    color = GRID_SOUND;
                } else if (confirmedChunks.contains(cp)) {
                    color = GRID_CONFIRMED;
                } else if (suspiciousChunks.contains(cp)) {
                    color = GRID_SUSPICIOUS;
                } else {
                    // Check if chunk is actually loaded
                    boolean loaded = false;
                    try {
                        loaded = mc.level.getChunkSource().hasChunk(chunkX, chunkZ);
                    } catch (Exception ignored) {}
                    color = loaded ? GRID_LOADED : GRID_EMPTY;
                }

                // Draw cell
                drawRect(gfx, cellX, cellY, cellX + CELL_SIZE - 1, cellY + CELL_SIZE - 1, color);
            }
        }

        // Grid title
        int gridBottom = y + gridH + 4;
        
        // "activity v4" style title overlay at bottom of grid
        String title = "activity v4";
        int titleW = font.width(title);
        gfx.text(font, title, x + (gridW - titleW) / 2, y + gridH - 10, TITLE_ORANGE, false);

        // Coordinate label under grid
        String coordLabel = playerChunk.x() + ", " + playerChunk.z();
        gfx.text(font, coordLabel, x + 2, gridBottom, TEXT_DARK_GRAY, false);

        // Legend under grid
        int ly = gridBottom + 10;
        drawRect(gfx, x, ly, x + 4, ly + 4, GRID_SUSPICIOUS);
        gfx.text(font, "Sus", x + 6, ly - 1, TEXT_DARK_GRAY, false);
        drawRect(gfx, x + 28, ly, x + 32, ly + 4, GRID_CONFIRMED);
        gfx.text(font, "Real", x + 34, ly - 1, TEXT_DARK_GRAY, false);
        drawRect(gfx, x + 60, ly, x + 64, ly + 4, GRID_SOUND);
        gfx.text(font, "Snd", x + 66, ly - 1, TEXT_DARK_GRAY, false);
        drawRect(gfx, x + 92, ly, x + 96, ly + 4, GRID_PINPOINT);
        gfx.text(font, "Pin", x + 98, ly - 1, TEXT_DARK_GRAY, false);

        // === PLAYER INFO PANEL (below grid) ===
        int panelX = x;
        int panelY = ly + 12;
        int panelW = gridW;

        // Debug stats
        PacketDetector pd = PacketDetector.getInstance();
        SoundDetector sd = SoundDetector.getInstance();
        TimingAnalyzer ta = TimingAnalyzer.getInstance();
        int suspicious = monitor.getDebugSuspiciousCount();
        int fakeF = monitor.getDebugFakeFiltered();
        int svd = pd.getServerViewDistance();
        int lvd = monitor.getLearnedViewDist();
        String vdStr = svd > 0 ? String.valueOf(svd) : (lvd > 0 ? String.valueOf(lvd) : "?");

        drawRect(gfx, panelX - 1, panelY - 1, panelX + panelW + 1, panelY + 10, 0x99000000);
        String stats = "S:" + suspicious + " F:" + fakeF + " VD:" + vdStr;
        gfx.text(font, stats, panelX + 2, panelY + 1, TEXT_DARK_GRAY, false);
        panelY += 12;

        if (players.isEmpty()) {
            drawRect(gfx, panelX - 1, panelY - 1, panelX + panelW + 1, panelY + 10, BG_COLOR);
            if (suspicious > 0) {
                gfx.text(font, suspicious + " chunks scanning...", panelX + 2, panelY + 1, ORANGE, false);
            } else {
                gfx.text(font, "No hidden players", panelX + 2, panelY + 1, TEXT_GRAY, false);
            }
            return;
        }

        Vec3 playerPos = mc.player.position();
        float playerYaw = mc.player.getYRot();

        for (TrackedPlayer tp : players) {
            // Background
            drawRect(gfx, panelX - 1, panelY - 1, panelX + panelW + 1, panelY + 46, BG_COLOR);
            drawRect(gfx, panelX - 1, panelY - 1, panelX + 1, panelY + 46, BORDER_ORANGE);

            // "Hidden Player #N"
            int titleColor = tp.isPinpointed() ? CYAN : TITLE_ORANGE;
            gfx.text(font, "Hidden Player #" + tp.getId(), panelX + 4, panelY + 1, titleColor, false);
            panelY += 10;

            // Direction + distance
            double angle = tp.getAngleTo(playerPos, playerYaw);
            String arrow = dirArrow(angle);
            String compass = dirLabel(angle);
            int chunkDist = tp.getChunkDistance(playerPos);
            gfx.text(font, arrow + " " + chunkDist + "ch " + compass, panelX + 4, panelY + 1, TEXT_WHITE, false);
            panelY += 9;

            // Time + signals
            String timeStr = tp.formatTime(tick) + " Sig:" + tp.getSignalCount();
            gfx.text(font, timeStr, panelX + 4, panelY + 1, TEXT_GRAY, false);
            panelY += 9;

            // Pinpoint or progress
            double conf = tp.getConfidence();
            if (tp.isPinpointed() && tp.getEstimatedPos() != null) {
                String pos = "\u2714 " + (int) tp.getEstimatedPos().x + ", " + (int) tp.getEstimatedPos().z;
                gfx.text(font, pos, panelX + 4, panelY + 1, CYAN, false);
            } else {
                int confColor = conf >= 70 ? GREEN : (conf >= 40 ? ORANGE : RED);
                String bar = makeBar(conf);
                gfx.text(font, bar + " " + String.format("%.0f%%", conf), panelX + 4, panelY + 1, confColor, false);
            }
            panelY += 12;

            panelY += 4;
        }
    }

    /**
     * Check if a chunk is the pinpointed location of any tracked player.
     */
    private boolean isPinpointChunk(ChunkPos cp, Collection<TrackedPlayer> players) {
        for (TrackedPlayer tp : players) {
            if (tp.isPinpointed() && tp.getEstimatedChunk() != null) {
                if (tp.getEstimatedChunk().x() == cp.x() && tp.getEstimatedChunk().z() == cp.z()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Check if any recent sound was detected at this chunk.
     */
    private boolean hasSoundAt(ChunkPos cp) {
        SoundDetector sd = SoundDetector.getInstance();
        for (SoundDetector.SoundHit hit : sd.getRecentHits()) {
            int sx = (int) Math.floor(hit.x) >> 4;
            int sz = (int) Math.floor(hit.z) >> 4;
            if (sx == cp.x() && sz == cp.z()) return true;
        }
        return false;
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
