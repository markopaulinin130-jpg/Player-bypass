package com.playermod.render;

import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.Map;

/**
 * ChunkOverlayRenderer — draws a minimap-style chunk grid on the HUD.
 *
 * Shows chunks around the player colored by detection type:
 * - RED: Player Find (high confidence)
 * - ORANGE: Spawner chunks (2+)
 * - YELLOW: High block score
 * - CYAN: NewChunk
 * - GREEN: Light change activity
 * - DARK GRAY: Loaded but nothing special
 *
 * Renders as a grid in top-right corner using GuiGraphicsExtractor (HUD rendering).
 */
public class ChunkOverlayRenderer {

    // Grid settings
    private static final int GRID_SIZE = 17;  // 17x17 chunks around player
    private static final int CELL_SIZE = 4;   // 4px per chunk cell
    private static final int PADDING = 4;
    private static final int GRID_PX = GRID_SIZE * CELL_SIZE;

    // ARGB colors
    private static final int COL_BG       = 0xAA000000;
    private static final int COL_EMPTY    = 0xFF1A1A1A;
    private static final int COL_SEEN     = 0xFF333333;
    private static final int COL_NEWCHUNK = 0xFF00AAAA;
    private static final int COL_SCORE    = 0xFFAAAA00;
    private static final int COL_SPAWNER  = 0xFFFF8800;
    private static final int COL_LIGHT    = 0xFF33CC33;
    private static final int COL_PLAYER   = 0xFFFF3333;
    private static final int COL_PLAYER3  = 0xFFAA2222; // 3x3 around player find
    private static final int COL_CENTER   = 0xFFFFFFFF; // Player position

    public static void register() {
        // No-op — rendering done via renderMinimap called from HUD
    }

    public static void tickRender() {
        // No-op — rendering done via renderMinimap
    }

    /**
     * Draw the chunk minimap on the HUD.
     * Called from BaseFinderHUD.render().
     */
    public static void renderMinimap(GuiGraphicsExtractor gui, int screenWidth) {
        if (!PlayerMod.enabled) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        BaseFinder finder = BaseFinder.getInstance();
        int playerCX = mc.player.getBlockX() >> 4;
        int playerCZ = mc.player.getBlockZ() >> 4;

        int mapX = screenWidth - GRID_PX - PADDING - 2;
        int mapY = PADDING;

        // Background
        gui.fill(mapX - 1, mapY - 1, mapX + GRID_PX + 1, mapY + GRID_PX + 1, COL_BG);

        int halfGrid = GRID_SIZE / 2;

        for (int dx = -halfGrid; dx <= halfGrid; dx++) {
            for (int dz = -halfGrid; dz <= halfGrid; dz++) {
                int cx = playerCX + dx;
                int cz = playerCZ + dz;
                long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);

                int cellX = mapX + (dx + halfGrid) * CELL_SIZE;
                int cellY = mapY + (dz + halfGrid) * CELL_SIZE;

                // Determine color by priority (highest wins)
                int color = COL_EMPTY;

                // Check if chunk was seen
                if (finder.getAllSeen().contains(key)) {
                    color = COL_SEEN;
                }

                // NewChunk
                if (finder.getNewChunksSet().contains(key)) {
                    color = COL_NEWCHUNK;
                }

                // Light changes (2+)
                Integer lightCount = finder.getLightChanges().get(key);
                if (lightCount != null && lightCount >= 2) {
                    color = COL_LIGHT;
                }

                // Block score (15+)
                Integer score = finder.getChunkScores().get(key);
                if (score != null && score >= 15) {
                    color = COL_SCORE;
                }

                // Spawner chunks (2+)
                Integer spawners = finder.getSpawnersByChunk().get(key);
                if (spawners != null && spawners >= 2) {
                    color = COL_SPAWNER;
                }

                // Player Find 3x3 area
                for (BaseFinder.PlayerFind find : finder.getPlayerFinds()) {
                    if (Math.abs(cx - find.cx) <= 1 && Math.abs(cz - find.cz) <= 1) {
                        color = COL_PLAYER3;
                    }
                }

                // Player Find center
                for (BaseFinder.PlayerFind find : finder.getPlayerFinds()) {
                    if (cx == find.cx && cz == find.cz) {
                        color = COL_PLAYER;
                    }
                }

                // Draw cell
                gui.fill(cellX, cellY, cellX + CELL_SIZE - 1, cellY + CELL_SIZE - 1, color);
            }
        }

        // Draw player position marker (center, white dot)
        int centerX = mapX + halfGrid * CELL_SIZE;
        int centerY = mapY + halfGrid * CELL_SIZE;
        gui.fill(centerX, centerY, centerX + CELL_SIZE - 1, centerY + CELL_SIZE - 1, COL_CENTER);

        // Label
        gui.text(mc.font, "\u00a77Chunks", mapX, mapY + GRID_PX + 3, 0xFFAAAAAA);
    }
}
