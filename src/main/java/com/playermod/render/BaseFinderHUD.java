package com.playermod.render;

import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BaseFinder.ChunkResult;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.List;

/**
 * BaseFinderHUD v12 — Clean, useful display.
 *
 * Shows:
 * - Status bar: chunks scanned, old vs new ratio
 * - Trail direction: compass arrow pointing toward old chunk clusters
 * - Top 5 results: ranked by score with distance, arrow, breakdown
 * - Color coded: green=base likely, yellow=activity, gray=new chunk
 */
public class BaseFinderHUD {

    // ARGB colors (MC 26.3 requires alpha channel)
    private static final int WHITE    = 0xFFFFFFFF;
    private static final int GRAY     = 0xFFAAAAAA;
    private static final int GREEN    = 0xFF55FF55;
    private static final int YELLOW   = 0xFFFFFF55;
    private static final int ORANGE   = 0xFFFFAA00;
    private static final int RED      = 0xFFFF5555;
    private static final int CYAN     = 0xFF55FFFF;
    private static final int BG       = 0xAA000000; // semi-transparent black
    private static final int BG_ENTRY = 0x66000000;

    private final BaseFinder finder = BaseFinder.getInstance();

    public void render(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        var font = mc.font;
        int x = 4;
        int y = 4;
        int lineH = 11;

        // ===== HEADER =====
        gfx.fill(x - 2, y - 2, x + 180, y + lineH, BG);
        gfx.text(font, "\u00a7l\u00a7eBaseFinder \u00a7rv12", x, y, WHITE);
        y += lineH + 2;

        // ===== STATS BAR =====
        int total = finder.getTotalScanned();
        int oldCount = finder.getOldChunkCount();
        int newCount = finder.getNewChunkCount();

        gfx.fill(x - 2, y - 1, x + 180, y + lineH * 2 + 2, BG);

        String statsLine = String.format("Scanned: %d | Old: %d | New: %d", total, oldCount, newCount);
        gfx.text(font, statsLine, x, y, GRAY);
        y += lineH;

        // Old chunk percentage bar
        if (total > 0) {
            int oldPct = (oldCount * 100) / total;
            int barWidth = 140;
            int barHeight = 6;
            int barX = x;

            // Background bar
            gfx.fill(barX, y + 1, barX + barWidth, y + 1 + barHeight, 0xFF333333);

            // Old chunk fill (green = good, more old = more player activity)
            int fillW = (oldCount * barWidth) / total;
            int barColor = oldPct > 60 ? GREEN : oldPct > 30 ? YELLOW : RED;
            gfx.fill(barX, y + 1, barX + fillW, y + 1 + barHeight, barColor);

            gfx.text(font, oldPct + "% old", barX + barWidth + 4, y, barColor);
        }
        y += lineH + 4;

        // ===== TRAIL DIRECTION =====
        int trailLen = finder.getTrailLength();
        if (trailLen > 0) {
            gfx.fill(x - 2, y - 1, x + 180, y + lineH + 1, BG);
            double angle = finder.getTrailAngle();
            String arrow = BaseFinder.directionArrow(angle);
            String dir = BaseFinder.directionName(angle);
            String trailText = String.format("Trail: %s %s (%d chunks)", arrow, dir, trailLen);
            gfx.text(font, trailText, x, y, CYAN);
            y += lineH + 4;
        }

        // ===== TOP RESULTS =====
        List<ChunkResult> results = finder.getTopResults();
        if (results.isEmpty()) {
            gfx.fill(x - 2, y - 1, x + 180, y + lineH + 1, BG);
            gfx.text(font, "No targets yet — fly around to scan", x, y, GRAY);
            return;
        }

        gfx.fill(x - 2, y - 1, x + 180, y + lineH + 1, BG);
        gfx.text(font, "\u00a7lTOP TARGETS:", x, y, WHITE);
        y += lineH + 2;

        double px = mc.player.getX();
        double pz = mc.player.getZ();

        int shown = 0;
        for (ChunkResult r : results) {
            if (shown >= 8) break;

            // Direction from player to target
            double dx = r.blockX() - px;
            double dz = r.blockZ() - pz;
            double angle = Math.atan2(dz, dx) * 180 / Math.PI;
            String arrow = BaseFinder.directionArrow(angle);

            // Color based on score
            int color;
            if (r.score >= 30) color = GREEN;
            else if (r.score >= 15) color = YELLOW;
            else if (r.score >= 8) color = ORANGE;
            else color = GRAY;

            // Entry background
            gfx.fill(x - 2, y - 1, x + 180, y + lineH * 2 + 2, BG_ENTRY);

            // Line 1: rank, coords, arrow, distance
            String line1 = String.format("%d. [%d, %d] %s %dm",
                shown + 1, r.blockX(), r.blockZ(), arrow, (int) r.distance);
            gfx.text(font, line1, x, y, color);
            y += lineH;

            // Line 2: score breakdown — confidence label
            String conf = r.score >= 30 ? "\u00a7aBASE?" : r.score >= 15 ? "\u00a7ePLAYER" : "\u00a77maybe";
            String line2 = String.format("   %s \u00a77Score:%.0f%s",
                conf, r.score,
                r.isNew ? " \u00a7cNEW" : "");
            gfx.text(font, line2, x, y, GRAY);
            y += lineH + 2;

            shown++;
        }
    }
}
