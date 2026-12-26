package com.playermod.render;

import com.playermod.tracker.BlockScanner;
import com.playermod.tracker.DeepChunkScanner;
import com.playermod.tracker.ChunkMonitor;
import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.TrackedPlayer;
import com.playermod.tracker.TickDetector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * HUD renderer v6 — Specter-style: show ANY chunk outside view distance IMMEDIATELY.
 *
 * Changes from v5:
 * - Shows ALL suspicious chunks, not just confirmed/live ones
 * - No waiting for breathing or activity confirmation
 * - Any chunk outside view dist = potential player → show arrow
 * - Block scanner results shown with higher priority
 * - Much more responsive like Specter client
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
        DeepChunkScanner deep = DeepChunkScanner.getInstance();
        TickDetector tickDet = TickDetector.getInstance();
        ChunkMonitor monitor = tracker.getChunkMonitor();

        Vec3 targetPos = null;
        int chunkDist = 0;
        String arrowLabel = "";
        int arrowCol = GREEN;
        boolean hasBlockScan = false;
        boolean hasDeepScan = false;
        boolean hasTickDetect = false;
        String categories = "";
        int susCount = 0;

        // === PRIORITY -1: TICK DETECTION (ABSOLUTE STRONGEST — 100% unfakeable) ===
        ChunkPos bestTick = tickDet.getBestTickingChunk(playerChunk);
        if (bestTick != null) {
            TickDetector.TickEvidence ev = tickDet.getEvidence(bestTick);
            if (ev != null) {
                targetPos = new Vec3(bestTick.x() * 16 + 8, 0, bestTick.z() * 16 + 8);
                chunkDist = Math.min(12, Math.max(
                    Math.abs(bestTick.x() - playerChunk.x()),
                    Math.abs(bestTick.z() - playerChunk.z())
                ));
                categories = ev.getSummary();
                hasTickDetect = true;
                arrowLabel = "PLAYER " + chunkDist + "c";
                arrowCol = 0xFF00FFFF; // BRIGHT CYAN

                if (!notifiedChunks.contains(bestTick) && tick - lastNotifyTick > 200) {
                    notifiedChunks.add(bestTick);
                    lastNotifyTick = tick;
                    mc.player.sendSystemMessage(Component.literal(
                        "\u00a7e[PlayerBypass] \u00a7b\u2605\u2605 CONFIRMED PLAYER \u00a77" +
                        (bestTick.x() * 16) + ", " + (bestTick.z() * 16) +
                        " \u00a7f(" + categories + ")"
                    ));
                    try { mc.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2.5f); }
                    catch (Exception ignored) {}
                }
            }
        }

        // === PRIORITY 0: Deep chunk scanner (non-natural blocks underground) ===
        ChunkPos bestDeep = (targetPos == null) ? deep.getBestDeepChunk(playerChunk) : null;
        if (bestDeep != null) {
            DeepChunkScanner.DeepActivity da = deep.getDeepActivity(bestDeep);
            if (da != null) {
                targetPos = new Vec3(bestDeep.x() * 16 + 8, 0, bestDeep.z() * 16 + 8);
                chunkDist = Math.min(12, Math.max(
                    Math.abs(bestDeep.x() - playerChunk.x()),
                    Math.abs(bestDeep.z() - playerChunk.z())
                ));
                categories = da.getSummary();
                hasDeepScan = true;
                arrowLabel = "DIG " + chunkDist + "c";
                arrowCol = MAGENTA;

                if (!notifiedChunks.contains(bestDeep) && tick - lastNotifyTick > 200) {
                    notifiedChunks.add(bestDeep);
                    lastNotifyTick = tick;
                    mc.player.sendSystemMessage(Component.literal(
                        "\u00a7e[PlayerBypass] \u00a7d\u2605 UNDERGROUND BASE \u00a77" +
                        (bestDeep.x() * 16) + ", " + (bestDeep.z() * 16) +
                        " \u00a7f(" + da.nonNaturalCount + " blocks: " + categories + ")"
                    ));
                    try { mc.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 2.0f); }
                    catch (Exception ignored) {}
                }
            }
        }

        // === PRIORITY 1: Block-scanned activity ===
        ChunkPos bestActivity = (targetPos == null) ? scanner.getBestActivityChunk(playerChunk) : null;
        if (bestActivity != null) {
            BlockScanner.ChunkActivity act = scanner.getActivity(bestActivity);
            if (act != null) {
                targetPos = new Vec3(bestActivity.x() * 16 + 8, 0, bestActivity.z() * 16 + 8);
                chunkDist = Math.min(12, Math.max(
                    Math.abs(bestActivity.x() - playerChunk.x()),
                    Math.abs(bestActivity.z() - playerChunk.z())
                ));
                categories = act.getCategorySummary();
                hasBlockScan = true;
                arrowLabel = (act.categoryCount >= 3 ? "BASE " : "ACT ") + chunkDist + "c";
                arrowCol = act.categoryCount >= 3 ? MAGENTA : LIME;

                if (!notifiedChunks.contains(bestActivity) && tick - lastNotifyTick > 200) {
                    notifiedChunks.add(bestActivity);
                    lastNotifyTick = tick;
                    mc.player.sendSystemMessage(Component.literal(
                        "\u00a7e[PlayerBypass] \u00a7a\u2713 BASE \u00a77" +
                        (bestActivity.x() * 16) + ", " + (bestActivity.z() * 16) +
                        " \u00a7f(" + categories + ")"
                    ));
                    try { mc.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.5f); }
                    catch (Exception ignored) {}
                }
            }
        }

        // === PRIORITY 2: ANY suspicious chunk (Specter-style — no confirmation needed) ===
        if (targetPos == null) {
            // Get ALL suspicious chunks — show the best one
            Set<ChunkPos> allSus = monitor.getSuspiciousChunks();
            susCount = allSus.size();

            // Also scan currently loaded chunks outside view distance
            Set<ChunkPos> scanned = monitor.scanLoadedChunks(mc);
            allSus.addAll(scanned);

            // Find the CLOSEST suspicious chunk (most likely to be a real player)
            ChunkPos bestSus = null;
            int bestDist = Integer.MAX_VALUE;
            long bestAge = 0;

            for (ChunkPos cp : allSus) {
                int d = Math.max(
                    Math.abs(cp.x() - playerChunk.x()),
                    Math.abs(cp.z() - playerChunk.z())
                );
                if (d < 3 || d > 12) continue;

                long age = monitor.getChunkAge(cp, tick);
                // Prefer longer-lived chunks (more likely real)
                // But also consider distance (closer = more interesting)
                if (bestSus == null || age > bestAge) {
                    bestAge = age;
                    bestSus = cp;
                    bestDist = d;
                }
            }

            if (bestSus != null) {
                targetPos = new Vec3(bestSus.x() * 16 + 8, 0, bestSus.z() * 16 + 8);
                chunkDist = Math.min(12, bestDist);

                boolean live = monitor.isLiveNear(bestSus, tick);
                if (live) {
                    arrowLabel = "LIVE " + chunkDist + "c";
                    arrowCol = CYAN;
                } else {
                    arrowLabel = "SUS " + chunkDist + "c";
                    arrowCol = distColor(chunkDist);
                }

                // Notify for persistent chunks (10+ sec)
                if (bestAge >= 200 && !notifiedChunks.contains(bestSus) && tick - lastNotifyTick > 400) {
                    notifiedChunks.add(bestSus);
                    lastNotifyTick = tick;
                    mc.player.sendSystemMessage(Component.literal(
                        "\u00a7e[PlayerBypass] \u00a7b\u25cf PLAYER DETECTED \u00a77" +
                        chunkDist + "c away \u00a7f@ " +
                        (bestSus.x() * 16) + ", " + (bestSus.z() * 16)
                    ));
                    try { mc.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1f, 1.0f); }
                    catch (Exception ignored) {}
                }
            }
        }

        // === PRIORITY 3: TrackedPlayer (old system, as backup) ===
        if (targetPos == null) {
            TrackedPlayer best = null;
            for (TrackedPlayer tp : tracker.getTrackedPlayers()) {
                if (best == null || tp.getConfidence() > best.getConfidence()) best = tp;
            }
            if (best != null && best.getEstimatedPos() != null) {
                targetPos = best.getEstimatedPos();
                if (best.getEstimatedChunk() != null) {
                    chunkDist = Math.min(12, Math.max(
                        Math.abs(best.getEstimatedChunk().x() - playerChunk.x()),
                        Math.abs(best.getEstimatedChunk().z() - playerChunk.z())
                    ));
                }
                arrowLabel = "TRACK " + chunkDist + "c";
                arrowCol = YELLOW;
            }
        }

        boolean hasTarget = targetPos != null;

        // === 1. COMPACT CORNER HUD ===
        int x = 3, y = 3, w = 155;
        int lines = 2;
        if (hasTarget) lines++;
        if (hasBlockScan || hasDeepScan) lines++;
        int totalH = lines * 10 + 6;

        gfx.fill(x, y, x + w, y + 2, BORDER);
        gfx.fill(x, y + 2, x + w, y + totalH, BG);

        int ty = y + 4;

        // Title + status
        gfx.text(font, "PlayerBypass", x + 3, ty, ORANGE, false);
        String status;
        int sCol;
        if (hasTickDetect) {
            status = "\u2605\u2605 PLAYER HERE";
            sCol = CYAN;
        } else if (hasDeepScan) {
            status = "\u2605 DIG DOWN";
            sCol = MAGENTA;
        } else if (hasBlockScan) {
            status = "\u2713 BASE FOUND";
            sCol = LIME;
        } else if (hasTarget) {
            status = "DETECTED";
            sCol = CYAN;
        } else {
            status = "scanning";
            sCol = GRAY;
        }
        gfx.text(font, status, x + w - font.width(status) - 3, ty, sCol, false);
        ty += 10;

        // Scan counts
        String info = "Scn:" + deep.getDeepScanned() +
                      " Tick:" + tickDet.getTickingCount() +
                      " Deep:" + deep.getDeepCount() +
                      " Sus:" + monitor.getSuspiciousChunks().size();
        gfx.text(font, info, x + 3, ty, GRAY, false);
        ty += 10;

        // Target info
        if (hasTarget) {
            gfx.text(font, arrowLabel, x + 3, ty, arrowCol, false);
            if (hasBlockScan) {
                gfx.text(font, categories, x + 3 + font.width(arrowLabel) + 5, ty, WHITE, false);
            }
            ty += 10;
        }

        // Coordinates
        if (hasDeepScan && bestDeep != null) {
            String coords = "@ " + (bestDeep.x() * 16) + ", " + (bestDeep.z() * 16);
            gfx.text(font, coords, x + 3, ty, MAGENTA, false);
        } else if (hasBlockScan && bestActivity != null) {
            String coords = "@ " + (bestActivity.x() * 16) + ", " + (bestActivity.z() * 16);
            gfx.text(font, coords, x + 3, ty, WHITE, false);
        } else if (hasTarget && targetPos != null) {
            String coords = "@ " + (int) targetPos.x + ", " + (int) targetPos.z;
            gfx.text(font, coords, x + 3, ty, GRAY, false);
        }

        // === 2. BIG SCREEN-EDGE ARROW ===
        if (hasTarget) {
            renderBigArrow(gfx, font, mc, targetPos, pos, yaw, chunkDist,
                          arrowCol, arrowLabel, tick);
        }
    }

    private void renderBigArrow(GuiGraphicsExtractor gfx, Font font, Minecraft mc,
                                 Vec3 target, Vec3 player, float yaw,
                                 int chunkDist, int col, String label, long tick) {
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
        if (Math.abs(sdx) < 0.001 && Math.abs(sdy) < 0.001) return;

        double t;
        if (Math.abs(sdx) * halfH > Math.abs(sdy) * halfW) {
            t = halfW / Math.abs(sdx);
        } else {
            t = halfH / Math.abs(sdy);
        }

        int arrowX = cx + (int)(sdx * t);
        int arrowY = cy + (int)(sdy * t);

        int alpha = 0xDD;
        if (chunkDist <= 3) {
            double pulse = 0.7 + 0.3 * Math.sin(tick * 0.15);
            alpha = (int)(0xFF * pulse);
        }
        int bgCol = (alpha << 24) | 0x000000;

        int pw = 64, ph = 28;
        int px = Math.max(2, Math.min(sw - pw - 2, arrowX - pw / 2));
        int py = Math.max(2, Math.min(sh - ph - 2, arrowY - ph / 2));

        gfx.fill(px, py, px + pw, py + ph, bgCol);
        gfx.fill(px, py, px + pw, py + 2, col);
        gfx.fill(px, py + ph - 2, px + pw, py + ph, col);
        gfx.fill(px, py, px + 2, py + ph, col);
        gfx.fill(px + pw - 2, py, px + pw, py + ph, col);

        String arrow = dirArrow(relAngle);
        int arrowCx = px + pw / 2;
        gfx.text(font, arrow, arrowCx - font.width(arrow) / 2, py + 4, col, true);
        gfx.text(font, label, arrowCx - font.width(label) / 2, py + 15, WHITE, true);

        drawTrianglePointer(gfx, px, py, pw, ph, sdx, sdy, col);
        drawGuideLine(gfx, cx, cy, px + pw / 2, py + ph / 2, col);
    }

    private void drawTrianglePointer(GuiGraphicsExtractor gfx, int px, int py, int pw, int ph,
                                      double dirX, double dirY, int color) {
        int s = 6;
        if (Math.abs(dirX) > Math.abs(dirY)) {
            if (dirX > 0) {
                for (int i = 0; i < s; i++) { int h = s-i; gfx.fill(px+pw+i, py+ph/2-h, px+pw+i+1, py+ph/2+h, color); }
            } else {
                for (int i = 0; i < s; i++) { int h = s-i; gfx.fill(px-i-1, py+ph/2-h, px-i, py+ph/2+h, color); }
            }
        } else {
            if (dirY > 0) {
                for (int i = 0; i < s; i++) { int w = s-i; gfx.fill(px+pw/2-w, py+ph+i, px+pw/2+w, py+ph+i+1, color); }
            } else {
                for (int i = 0; i < s; i++) { int w = s-i; gfx.fill(px+pw/2-w, py-i-1, px+pw/2+w, py-i, color); }
            }
        }
    }

    private void drawGuideLine(GuiGraphicsExtractor gfx, int cx, int cy, int tx, int ty, int color) {
        double dx = tx - cx, dy = ty - cy;
        double len = Math.sqrt(dx*dx + dy*dy);
        if (len < 20) return;
        double nx = dx/len, ny = dy/len;
        int semi = (color & 0x00FFFFFF) | 0x88000000;
        for (int i = 0; i < 8; i++) {
            double s = 0.35 + 0.45*i/8.0, e = s + 0.45/16.0;
            gfx.fill(Math.min((int)(cx+nx*len*s),(int)(cx+nx*len*e)),
                     Math.min((int)(cy+ny*len*s),(int)(cy+ny*len*e)),
                     Math.max((int)(cx+nx*len*s),(int)(cx+nx*len*e))+2,
                     Math.max((int)(cy+ny*len*s),(int)(cy+ny*len*e))+2, semi);
        }
    }

    private int distColor(int d) {
        if (d <= 3) return GREEN;
        if (d <= 6) return YELLOW;
        if (d <= 9) return ORANGE;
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
