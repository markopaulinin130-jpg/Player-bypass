package com.playermod.render;

import com.playermod.tracker.BlockScanner;
import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TrackedPlayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * HUD renderer v5 — Sober-style block scanning + chunk loading fusion.
 *
 * Priority:
 * 1. BlockScanner activity (most reliable — real player-placed blocks)
 * 2. TrackedPlayer (chunk loading + live breathing confirmed)
 * 3. Live chunks (chunk loading only)
 *
 * Shows:
 * - Compact corner HUD with scan status
 * - BIG screen-edge arrows with triangular pointer
 * - Activity categories when block-scanned (LIGHT+STORAGE+CRAFTING etc)
 */
public class PlayerESP {

    private static final int BG = 0xCC000000;
    private static final int BORDER = 0xFFFF6600;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFF999999;
    private static final int ORANGE = 0xFFFF8800;
    private static final int GREEN = 0xFF55FF55;
    private static final int RED = 0xFFFF5555;
    private static final int YELLOW = 0xFFFFFF55;
    private static final int MAGENTA = 0xFFFF55FF;
    private static final int CYAN = 0xFF00FFCC;
    private static final int LIME = 0xFF00FF00;

    // Track notifications to avoid spam
    private final Set<ChunkPos> notifiedChunks = new HashSet<>();
    private long lastNotifyTick = 0;

    public void renderHud(GuiGraphicsExtractor gfx, PlayerTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        Font font = mc.font;
        long tick = mc.level.getGameTime();
        Vec3 pos = mc.player.position();
        float yaw = mc.player.getYRot();
        ChunkPos playerChunk = mc.player.chunkPosition();

        BlockScanner scanner = BlockScanner.getInstance();
        ChunkMonitor monitor = tracker.getChunkMonitor();

        // === PRIORITY 1: Block-scanned activity chunks ===
        Vec3 targetPos = null;
        int chunkDist = 0;
        String label = "";
        String categories = "";
        int confidence = 0;
        boolean isBlockScanned = false;
        boolean isLive = false;
        boolean isPinpointed = false;

        // Get best block-scanned chunk
        ChunkPos bestActivity = scanner.getBestActivityChunk(playerChunk);
        if (bestActivity != null) {
            BlockScanner.ChunkActivity act = scanner.getActivity(bestActivity);
            if (act != null) {
                int bx = bestActivity.x() * 16 + 8;
                int bz = bestActivity.z() * 16 + 8;
                targetPos = new Vec3(bx, 0, bz);
                chunkDist = Math.max(
                    Math.abs(bestActivity.x() - playerChunk.x()),
                    Math.abs(bestActivity.z() - playerChunk.z())
                );
                chunkDist = Math.min(chunkDist, 12);
                categories = act.getCategorySummary();
                confidence = Math.min(100, act.categoryCount * 25);
                isBlockScanned = true;
                isPinpointed = act.categoryCount >= 3;

                // Also check if chunk loading confirms live player
                isLive = monitor.isLiveNear(bestActivity, tick);

                // Notification — once per chunk
                if (!notifiedChunks.contains(bestActivity) && tick - lastNotifyTick > 200) {
                    notifiedChunks.add(bestActivity);
                    lastNotifyTick = tick;
                    if (mc.player != null) {
                        String msg = "\u00a7e[PlayerBypass] \u00a7a\u2713 BASE FOUND \u00a77" +
                            (bestActivity.x() * 16) + ", " + (bestActivity.z() * 16) +
                            " \u00a7f(" + act.categoryCount + " signs: " + categories + ")";
                        mc.player.sendSystemMessage(
                            net.minecraft.network.chat.Component.literal(msg)
                        );
                        try {
                            mc.player.playSound(
                                net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(),
                                1.0f, 1.5f
                            );
                        } catch (Exception ignored) {}
                    }
                }
            }
        }

        // === PRIORITY 2: TrackedPlayer (chunk loading confirmed) ===
        if (targetPos == null) {
            TrackedPlayer best = null;
            for (TrackedPlayer tp : tracker.getTrackedPlayers()) {
                if (best == null || tp.getConfidence() > best.getConfidence()) best = tp;
            }

            if (best != null && best.getEstimatedPos() != null) {
                targetPos = best.getEstimatedPos();
                if (best.getEstimatedChunk() != null) {
                    chunkDist = Math.max(
                        Math.abs(best.getEstimatedChunk().x() - playerChunk.x()),
                        Math.abs(best.getEstimatedChunk().z() - playerChunk.z())
                    );
                }
                chunkDist = Math.min(chunkDist, 12);
                confidence = (int) best.getConfidence();
                isPinpointed = best.isPinpointed();
                isLive = best.getEstimatedChunk() != null &&
                         monitor.isLiveNear(best.getEstimatedChunk(), tick);
                label = isLive ? "LIVE" : (best.isStationary() ? "BASE?" : "TRACK");
            }
        }

        // === PRIORITY 3: Live chunks only ===
        if (targetPos == null) {
            Set<ChunkPos> liveChunks = monitor.getLiveChunks(tick);
            if (!liveChunks.isEmpty()) {
                ChunkPos bestChunk = null;
                long bestAge = 0;
                for (ChunkPos cp : liveChunks) {
                    int d = Math.max(
                        Math.abs(cp.x() - playerChunk.x()),
                        Math.abs(cp.z() - playerChunk.z())
                    );
                    if (d >= 3 && d <= 12) {
                        long age = monitor.getChunkAge(cp, tick);
                        if (age > bestAge) { bestAge = age; bestChunk = cp; }
                    }
                }
                if (bestChunk != null) {
                    int bx = bestChunk.x() * 16 + 8;
                    int bz = bestChunk.z() * 16 + 8;
                    targetPos = new Vec3(bx, 0, bz);
                    chunkDist = Math.max(
                        Math.abs(bestChunk.x() - playerChunk.x()),
                        Math.abs(bestChunk.z() - playerChunk.z())
                    );
                    chunkDist = Math.min(chunkDist, 12);
                    label = "LIVE";
                    isLive = true;
                }
            }
        }

        boolean hasTarget = targetPos != null;

        // === 1. COMPACT CORNER HUD ===
        int x = 3, y = 3, w = 150;
        int lines = 2;
        if (hasTarget) lines += 1;
        if (isBlockScanned) lines += 1;
        int totalH = lines * 10 + 6;

        gfx.fill(x, y, x + w, y + 2, BORDER);
        gfx.fill(x, y + 2, x + w, y + totalH, BG);

        int ty = y + 4;

        // Title line
        gfx.text(font, "PlayerBypass", x + 3, ty, ORANGE, false);
        String status;
        int sCol;
        if (isBlockScanned && isPinpointed) {
            status = isLive ? "\u2713 LIVE BASE" : "\u2713 BASE";
            sCol = isLive ? LIME : CYAN;
        } else if (isBlockScanned) {
            status = "ACTIVITY";
            sCol = GREEN;
        } else if (hasTarget) {
            status = isLive ? "LIVE" : "tracking";
            sCol = isLive ? CYAN : GREEN;
        } else {
            status = "scanning";
            sCol = GRAY;
        }
        gfx.text(font, status, x + w - font.width(status) - 3, ty, sCol, false);
        ty += 10;

        // Scan info line
        String scanInfo = "Scn:" + scanner.getScannedCount() +
                          " Act:" + scanner.getActivityCount();
        gfx.text(font, scanInfo, x + 3, ty, GRAY, false);
        ty += 10;

        // Target info
        if (hasTarget) {
            int col = distColor(chunkDist);
            String dist = chunkDist + "c";
            if (isBlockScanned) {
                dist += " \u00b7 " + categories;
            }
            gfx.text(font, dist, x + 3, ty, col, false);
            ty += 10;
        }

        // Block categories detail
        if (isBlockScanned && bestActivity != null) {
            BlockScanner.ChunkActivity act = scanner.getActivity(bestActivity);
            if (act != null) {
                String coords = "@ " + (bestActivity.x() * 16) + ", " + (bestActivity.z() * 16);
                gfx.text(font, coords, x + 3, ty, WHITE, false);
            }
        }

        // === 2. BIG SCREEN-EDGE ARROW ===
        if (hasTarget) {
            String arrowLabel;
            if (isBlockScanned) {
                arrowLabel = (isPinpointed ? "BASE " : "ACT ") + chunkDist + "c";
            } else if (isLive) {
                arrowLabel = "LIVE " + chunkDist + "c";
            } else {
                arrowLabel = chunkDist + "c";
            }
            int col = isBlockScanned ? LIME : (isLive ? CYAN : distColor(chunkDist));
            if (isPinpointed) col = MAGENTA;
            renderBigArrow(gfx, font, mc, targetPos, pos, yaw, chunkDist,
                          isPinpointed, isBlockScanned, col, arrowLabel, tick);
        }
    }

    private void renderBigArrow(GuiGraphicsExtractor gfx, Font font, Minecraft mc,
                                 Vec3 target, Vec3 player, float yaw,
                                 int chunkDist, boolean pinpointed, boolean blockScanned,
                                 int col, String label, long tick) {
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        int cx = sw / 2;
        int cy = sh / 2;

        double dx = target.x - player.x;
        double dz = target.z - player.z;
        double worldAngle = Math.toDegrees(Math.atan2(-dx, dz));
        double relAngle = worldAngle - yaw;
        while (relAngle > 180) relAngle -= 360;
        while (relAngle < -180) relAngle += 360;

        double rad = Math.toRadians(relAngle);
        double sdx = Math.sin(rad);
        double sdy = -Math.cos(rad);

        int margin = 40;
        double halfW = cx - margin;
        double halfH = cy - margin;

        double t;
        if (Math.abs(sdx) < 0.001 && Math.abs(sdy) < 0.001) return;
        if (Math.abs(sdx) * halfH > Math.abs(sdy) * halfW) {
            t = halfW / Math.abs(sdx);
        } else {
            t = halfH / Math.abs(sdy);
        }

        int arrowX = cx + (int)(sdx * t);
        int arrowY = cy + (int)(sdy * t);

        // Pulsing alpha when close
        int alpha = 0xDD;
        if (chunkDist <= 3) {
            double pulse = 0.7 + 0.3 * Math.sin(tick * 0.15);
            alpha = (int)(0xFF * pulse);
        }
        int bgCol = (alpha << 24) | 0x000000;

        // Panel
        int pw = 64, ph = 28;
        int px = arrowX - pw / 2;
        int py = arrowY - ph / 2;
        px = Math.max(2, Math.min(sw - pw - 2, px));
        py = Math.max(2, Math.min(sh - ph - 2, py));

        gfx.fill(px, py, px + pw, py + ph, bgCol);
        gfx.fill(px, py, px + pw, py + 2, col);
        gfx.fill(px, py + ph - 2, px + pw, py + ph, col);
        gfx.fill(px, py, px + 2, py + ph, col);
        gfx.fill(px + pw - 2, py, px + pw, py + ph, col);

        String arrow = dirArrow(relAngle);
        int arrowCx = px + pw / 2;
        gfx.text(font, arrow, arrowCx - font.width(arrow) / 2, py + 4, col, true);
        int textW = font.width(label);
        gfx.text(font, label, arrowCx - textW / 2, py + 15, WHITE, true);

        drawTrianglePointer(gfx, px, py, pw, ph, sdx, sdy, col);
        drawGuideLine(gfx, cx, cy, px + pw / 2, py + ph / 2, col);
    }

    private void drawTrianglePointer(GuiGraphicsExtractor gfx, int px, int py, int pw, int ph,
                                      double dirX, double dirY, int color) {
        int triSize = 6;
        if (Math.abs(dirX) > Math.abs(dirY)) {
            if (dirX > 0) {
                int tx = px + pw;
                int tcy = py + ph / 2;
                for (int i = 0; i < triSize; i++) {
                    int halfH = triSize - i;
                    gfx.fill(tx + i, tcy - halfH, tx + i + 1, tcy + halfH, color);
                }
            } else {
                int tx = px;
                int tcy = py + ph / 2;
                for (int i = 0; i < triSize; i++) {
                    int halfH = triSize - i;
                    gfx.fill(tx - i - 1, tcy - halfH, tx - i, tcy + halfH, color);
                }
            }
        } else {
            if (dirY > 0) {
                int ty = py + ph;
                int tcx = px + pw / 2;
                for (int i = 0; i < triSize; i++) {
                    int halfW = triSize - i;
                    gfx.fill(tcx - halfW, ty + i, tcx + halfW, ty + i + 1, color);
                }
            } else {
                int ty = py;
                int tcx = px + pw / 2;
                for (int i = 0; i < triSize; i++) {
                    int halfW = triSize - i;
                    gfx.fill(tcx - halfW, ty - i - 1, tcx + halfW, ty - i, color);
                }
            }
        }
    }

    private void drawGuideLine(GuiGraphicsExtractor gfx, int cx, int cy,
                                int targetX, int targetY, int color) {
        double dx = targetX - cx;
        double dy = targetY - cy;
        double len = Math.sqrt(dx * dx + dy * dy);
        if (len < 20) return;

        double ndx = dx / len;
        double ndy = dy / len;
        int segments = 8;
        int semiAlpha = (color & 0x00FFFFFF) | 0x88000000;

        for (int i = 0; i < segments; i++) {
            double startT = 0.35 + (0.45 * i / segments);
            double endT = startT + 0.45 / segments * 0.5;

            int sx = cx + (int)(ndx * len * startT);
            int sy = cy + (int)(ndy * len * startT);
            int ex = cx + (int)(ndx * len * endT);
            int ey = cy + (int)(ndy * len * endT);

            gfx.fill(Math.min(sx, ex), Math.min(sy, ey),
                     Math.max(sx, ex) + 2, Math.max(sy, ey) + 2, semiAlpha);
        }
    }

    private int distColor(int chunkDist) {
        if (chunkDist <= 3) return GREEN;
        if (chunkDist <= 6) return YELLOW;
        if (chunkDist <= 9) return ORANGE;
        return RED;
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
}
