package com.playermod.render;

import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BaseFinder.ChunkResult;
import com.playermod.scanner.BaseFinder.PlayerFind;
import com.playermod.scanner.DugChecker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.List;

/**
 * BaseFinderHUD v14 — Dug check + player finder display.
 *
 * Shows:
 * - DUG CHECK: base detection with narrowing centroid and confidence %
 * - Spawner count
 * - Player Finder results with confidence %
 * - Trail direction
 * - Top targets
 */
public class BaseFinderHUD {

    // ARGB colors
    private static final int WHITE    = 0xFFFFFFFF;
    private static final int GRAY     = 0xFFAAAAAA;
    private static final int GREEN    = 0xFF55FF55;
    private static final int YELLOW   = 0xFFFFFF55;
    private static final int ORANGE   = 0xFFFFAA00;
    private static final int RED      = 0xFFFF5555;
    private static final int CYAN     = 0xFF55FFFF;
    private static final int MAGENTA  = 0xFFFF55FF;
    private static final int PINK     = 0xFFFF88CC;
    private static final int BG       = 0xAA000000;
    private static final int BG_ENTRY = 0x66000000;
    private static final int BG_FIND  = 0x88220044;
    private static final int BG_DUG   = 0x88442200; // dark orange for dug check

    private final BaseFinder finder = BaseFinder.getInstance();

    public void render(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        var font = mc.font;
        int x = 4;
        int y = 4;
        int lineH = 11;
        int panelW = 210;

        // ===== HEADER =====
        gfx.fill(x - 2, y - 2, x + panelW, y + lineH, BG);
        gfx.text(font, "\u00a7l\u00a7dPlayerFinder \u00a7rv14", x, y, WHITE);
        y += lineH + 2;

        // ===== SPAWNER COUNT =====
        int spawnerCount = finder.getSpawnerCount();
        if (spawnerCount > 0) {
            gfx.fill(x - 2, y - 1, x + panelW, y + lineH + 1, BG);
            String spawnerText;
            if (spawnerCount >= 1000) {
                spawnerText = String.format("%.1fk spawners found", spawnerCount / 1000.0);
            } else {
                spawnerText = spawnerCount + " spawners found";
            }
            gfx.text(font, "\u00a7b" + spawnerText, x, y, CYAN);
            y += lineH + 2;
        }

        // ===== STATS BAR =====
        int total = finder.getTotalScanned();
        int oldCount = finder.getOldChunkCount();
        int newCount = finder.getNewChunkCount();

        gfx.fill(x - 2, y - 1, x + panelW, y + lineH + 2, BG);
        String statsLine = String.format("Chunks: %d | Old: %d | New: %d", total, oldCount, newCount);
        gfx.text(font, statsLine, x, y, GRAY);
        y += lineH + 4;

        // ===== DUG CHECK RESULTS =====
        DugChecker dug = finder.getDugChecker();
        if (dug.hasDetection()) {
            int dugConf = dug.getConfidence();
            int dugColor = dugConf >= 90 ? GREEN : dugConf >= 70 ? YELLOW : ORANGE;

            gfx.fill(x - 2, y - 1, x + panelW, y + lineH + 1, BG_DUG);
            gfx.text(font, "\u00a7l\u00a76DUG CHECK:", x, y, ORANGE);
            y += lineH + 2;

            // Main detection line
            gfx.fill(x - 2, y - 1, x + panelW, y + lineH * 2 + 3, BG_DUG);
            String status;
            if (dugConf >= 90) {
                status = "\u00a7aBASE FOUND!";
            } else if (dugConf >= 70) {
                status = "\u00a7eBase likely";
            } else {
                status = "\u00a76Scanning...";
            }

            // Show centroid coordinates and confidence
            gfx.text(font, String.format("%s %d%% \u2014 [%d, %d]",
                status, dugConf,
                (int) dug.getCentroidX(), (int) dug.getCentroidZ()),
                x, y, dugColor);
            y += lineH;

            // Distance from player to centroid
            double dx = dug.getCentroidX() - mc.player.getX();
            double dz = dug.getCentroidZ() - mc.player.getZ();
            double dist = Math.sqrt(dx * dx + dz * dz);
            double angle = Math.atan2(dz, dx) * 180 / Math.PI;
            String arrow = BaseFinder.directionArrow(angle);

            String detailLine = String.format("  %s %dm | R:%.0f | %d chunks",
                arrow, (int) dist, dug.getNarrowRadius(), dug.getModifiedCount());
            gfx.text(font, detailLine, x, y, GRAY);
            y += lineH + 4;
        }

        // ===== PLAYER FINDER RESULTS =====
        List<PlayerFind> finds = finder.getPlayerFinds();
        if (!finds.isEmpty()) {
            gfx.fill(x - 2, y - 1, x + panelW, y + lineH + 1, BG);
            gfx.text(font, "\u00a7l\u00a7dPLAYER FINDER:", x, y, MAGENTA);
            y += lineH + 2;

            for (PlayerFind f : finds) {
                if (f.findNumber > 3) break;

                gfx.fill(x - 2, y - 1, x + panelW, y + lineH * 2 + 3, BG_FIND);

                double fdx = f.blockX - mc.player.getX();
                double fdz = f.blockZ - mc.player.getZ();
                double fAngle = Math.atan2(fdz, fdx) * 180 / Math.PI;
                String fArrow = BaseFinder.directionArrow(fAngle);

                int confColor = f.confidence >= 70 ? GREEN : f.confidence >= 40 ? YELLOW : ORANGE;

                String line1 = String.format("Find %d: %s %dm (%d%%)",
                    f.findNumber, fArrow, (int) f.distance, f.confidence);
                gfx.text(font, line1, x, y, confColor);
                y += lineH;

                StringBuilder details = new StringBuilder();
                details.append(String.format("  [%d, %d]", f.blockX, f.blockZ));
                if (f.hasDug) details.append(" \u00a76DUG");
                if (f.hasSpawners) details.append(" \u00a7bSPWN");
                if (f.hasBlocks) details.append(" \u00a7aBLK");
                if (f.hasLightActivity) details.append(" \u00a7eLIGHT");
                gfx.text(font, details.toString(), x, y, GRAY);
                y += lineH + 3;
            }
            y += 2;
        }

        // ===== TRAIL DIRECTION =====
        int trailLen = finder.getTrailLength();
        if (trailLen > 0) {
            gfx.fill(x - 2, y - 1, x + panelW, y + lineH + 1, BG);
            double tAngle = finder.getTrailAngle();
            String tArrow = BaseFinder.directionArrow(tAngle);
            String dir = BaseFinder.directionName(tAngle);
            gfx.text(font, String.format("Trail: %s %s (%d chunks)", tArrow, dir, trailLen), x, y, CYAN);
            y += lineH + 4;
        }

        // ===== TOP TARGETS =====
        List<ChunkResult> results = finder.getTopResults();
        if (results.isEmpty() && !dug.hasDetection()) {
            gfx.fill(x - 2, y - 1, x + panelW, y + lineH + 1, BG);
            gfx.text(font, "Scanning... move around to detect", x, y, GRAY);
            return;
        }

        if (!results.isEmpty()) {
            gfx.fill(x - 2, y - 1, x + panelW, y + lineH + 1, BG);
            gfx.text(font, "\u00a7lTARGETS:", x, y, WHITE);
            y += lineH + 2;

            double px = mc.player.getX();
            double pz = mc.player.getZ();

            int shown = 0;
            for (ChunkResult r : results) {
                if (shown >= 5) break;

                double rdx = r.blockX() - px;
                double rdz = r.blockZ() - pz;
                double rAngle = Math.atan2(rdz, rdx) * 180 / Math.PI;
                String rArrow = BaseFinder.directionArrow(rAngle);

                int color;
                String label;
                if (r.score >= 50) { color = GREEN; label = "\u00a7aBASE"; }
                else if (r.score >= 25) { color = YELLOW; label = "\u00a7ePLAYER"; }
                else if (r.score >= 10) { color = ORANGE; label = "\u00a76maybe"; }
                else { color = GRAY; label = "\u00a77weak"; }

                gfx.fill(x - 2, y - 1, x + panelW, y + lineH + 1, BG_ENTRY);

                StringBuilder tags = new StringBuilder();
                if (r.spawnerCount > 0) tags.append(" \u00a7bS:" + r.spawnerCount);
                if (r.lightChanges > 0) tags.append(" \u00a7eL:" + r.lightChanges);
                if (r.isNew) tags.append(" \u00a7cNEW");

                String line = String.format("%s [%d,%d] %s %dm%s",
                    label, r.blockX(), r.blockZ(), rArrow, (int) r.distance,
                    tags);
                gfx.text(font, line, x, y, color);
                y += lineH + 1;

                shown++;
            }
        }
    }
}
