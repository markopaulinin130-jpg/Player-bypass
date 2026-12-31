package com.playermod.render;

import com.playermod.PlayerMod;
import com.playermod.scanner.LootDropFinder;
import com.playermod.scanner.PresenceFinder;
import com.playermod.scanner.SeedSusChunkBypass;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v54 — PRESENCE FINDER primary display.
 *
 * Shows:
 * 1. PRESENCE ZONES — beams + labels with "Player was here Xm ago"
 * 2. SeedSusChunk highlights (secondary, dimmer)
 * 3. Auto-loop indicator
 *
 * Optimized: rect-based lines, cached projections, max 10 zones + 10 chunks.
 */
public class BaseFinderHUD {

    // Presence colors (cyan/blue theme — distinct from red base finder)
    private static final int CYAN       = 0xFF00FFFF;
    private static final int CYAN_DIM   = 0xAA00CCCC;
    private static final int GREEN      = 0xFF55FF55;
    private static final int RED_BRIGHT = 0xFFFF5555;
    private static final int ORANGE     = 0xFFFFAA00;
    private static final int YELLOW     = 0xFFFFFF55;
    private static final int PURPLE     = 0xFFFF55FF;
    private static final int WHITE      = 0xFFFFFFFF;
    private static final int BG         = 0x88000000;
    private static final int BG_ALERT   = 0xCC000000;

    // SusChunk colors (dimmer red — secondary)
    private static final int RED_DIM    = 0x44FF2222;
    private static final int RED_BEAM   = 0x44FF0000;

    // LootDrop colors (gold/yellow theme)
    private static final int GOLD       = 0xFFFFAA00;
    private static final int GOLD_BEAM  = 0xCCFFAA00;
    private static final int GOLD_DIM   = 0x88FF8800;
    private static final int PREDICT_BEAM = 0x6600AAFF; // blue-ish for predictions

    private long frameCount = 0;

    // Cache — recalculate every 20 frames
    private PresenceFinder.PresenceZone[] cachedZones = null;
    private SeedSusChunkBypass.SusChunkData[] cachedChunks = null;
    private LootDropFinder.DropWaypoint[] cachedWaypoints = null;
    private long lastCacheFrame = -100;

    public void render(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        frameCount++;
        var font = mc.font;
        int screenW = mc.getWindow().getGuiScaledWidth();
        int screenH = mc.getWindow().getGuiScaledHeight();

        // === Version + signal count label ===
        PresenceFinder pf = PresenceFinder.getInstance();
        int zoneCount = pf.getActiveZoneCount();
        int signalCount = pf.getTotalSignalCount();
        int mobCount = pf.getTrackedMobCount();
        String header = "v55 | " + signalCount + "sig | " + zoneCount + "z | " + mobCount + "mob";
        int hw = font.width(header);
        gfx.fill(2, 2, hw + 8, 14, BG);
        gfx.text(font, header, 5, 4, zoneCount > 0 ? CYAN : PURPLE);

        // === Camera setup ===
        Camera camera = mc.gameRenderer.mainCamera();
        double camX = camera.position().x;
        double camY = camera.position().y;
        double camZ = camera.position().z;
        float yaw = camera.yRot();
        float pitch = camera.xRot();

        double fov;
        try { fov = mc.options.fov().get(); } catch (Exception e) { fov = 70.0; }
        double halfFovRad = Math.toRadians(fov / 2.0);
        double fScale = 1.0 / Math.tan(halfFovRad);
        double aspect = (double) screenW / screenH;

        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double sinYaw = Math.sin(yawRad);
        double cosYaw = Math.cos(yawRad);
        double sinPitch = Math.sin(pitchRad);
        double cosPitch = Math.cos(pitchRad);

        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        // Cache every 20 frames
        if (frameCount - lastCacheFrame > 20 || cachedZones == null) {
            lastCacheFrame = frameCount;

            // Cache presence zones — max 1, confidence >= 90%, highest only
            try {
                var zones = pf.getRankedZones();
                cachedZones = zones.stream()
                    .filter(z -> z.getConfidence() >= 90)
                    .sorted((a, b) -> Integer.compare(b.getConfidence(), a.getConfidence()))
                    .limit(1)
                    .toArray(PresenceFinder.PresenceZone[]::new);
            } catch (Exception e) { cachedZones = new PresenceFinder.PresenceZone[0]; }

            // Cache sus chunks (max 3, secondary) — wrapped for thread safety
            try {
                SeedSusChunkBypass ssc = SeedSusChunkBypass.getInstance();
                cachedChunks = ssc.getSusChunks().values().stream()
                    .filter(c -> c.score >= 80)
                    .sorted((a, b) -> {
                        double da = Math.pow(a.getBlockX() - playerX, 2) + Math.pow(a.getBlockZ() - playerZ, 2);
                        double db = Math.pow(b.getBlockX() - playerX, 2) + Math.pow(b.getBlockZ() - playerZ, 2);
                        return Double.compare(da, db);
                    })
                    .limit(3)
                    .toArray(SeedSusChunkBypass.SusChunkData[]::new);
            } catch (Exception e) { cachedChunks = new SeedSusChunkBypass.SusChunkData[0]; }

            // Cache loot drop waypoints (max 3) — wrapped for thread safety
            try {
                var wps = LootDropFinder.getInstance().getActiveWaypoints();
                cachedWaypoints = wps.stream()
                    .sorted((a, b) -> {
                        double da = Math.pow(a.x - playerX, 2) + Math.pow(a.z - playerZ, 2);
                        double db = Math.pow(b.x - playerX, 2) + Math.pow(b.z - playerZ, 2);
                        return Double.compare(da, db);
                    })
                    .limit(3)
                    .toArray(LootDropFinder.DropWaypoint[]::new);
            } catch (Exception e) { cachedWaypoints = new LootDropFinder.DropWaypoint[0]; }
        }

        // === 1. PRESENCE ZONES (PRIMARY — cyan beams + labels) ===
        // Track used label Y positions to avoid overlap
        int[] usedLabelYs = new int[5];
        int usedCount = 0;
        if (cachedZones != null) {
            for (var zone : cachedZones) {
                int[] result = renderPresenceZone(gfx, mc, zone, camX, camY, camZ,
                    sinYaw, cosYaw, sinPitch, cosPitch, fScale, aspect,
                    screenW, screenH, playerX, playerZ, usedLabelYs, usedCount);
                if (result != null && usedCount < usedLabelYs.length) {
                    usedLabelYs[usedCount] = result[0];
                    usedCount++;
                }
            }
        }

        // === 2. SUS CHUNK HIGHLIGHTS (SECONDARY — dim red) ===
        if (cachedChunks != null) {
            for (var chunk : cachedChunks) {
                renderSusChunk(gfx, mc, chunk, camX, camY, camZ,
                    sinYaw, cosYaw, sinPitch, cosPitch, fScale, aspect,
                    screenW, screenH, playerX, playerZ);
            }
        }

        // === 3. LOOT DROP WAYPOINTS (gold beams) ===
        if (cachedWaypoints != null) {
            for (var wp : cachedWaypoints) {
                renderLootDropWaypoint(gfx, mc, wp, camX, camY, camZ,
                    sinYaw, cosYaw, sinPitch, cosPitch, fScale, aspect,
                    screenW, screenH, playerX, playerZ);
            }
        }

        // === 4. BEST ZONE ALERT (bottom center) — only 90%+ ===
        var bestZone = pf.getBestZone();
        if (bestZone != null && bestZone.getConfidence() >= 90) {
            renderAlert(gfx, mc, bestZone, screenW, screenH, playerX, playerZ);
        }

        // === 5. AUTO-LOOP indicator ===
        PlayerMod pm = PlayerMod.getInstance();
        if (pm != null && pm.isAutoLoop()) {
            long elapsed = pm.getAutoLoopElapsedSecs();
            int mins = (int)(elapsed / 60);
            int secs = (int)(elapsed % 60);
            String loopMsg = "AUTO-LOOP #" + pm.getAutoLoopRtpCount();
            if (mins > 0) loopMsg += " " + mins + "m" + String.format("%02d", secs) + "s";
            else loopMsg += " " + secs + "s";
            double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.15);
            int loopColor = pulse > 0.5 ? ORANGE : YELLOW;
            int lw = mc.font.width(loopMsg);
            int ly = screenH - 58;
            gfx.fill(screenW / 2 - lw / 2 - 4, ly, screenW / 2 + lw / 2 + 4, ly + 12, 0xAA442200);
            gfx.text(mc.font, loopMsg, screenW / 2 - lw / 2, ly + 2, loopColor);
        }
    }

    // ==========================================
    // PRESENCE ZONE RENDERING
    // ==========================================

    /**
     * Render a presence zone. Returns label Y position if drawn, null if not.
     */
    private int[] renderPresenceZone(GuiGraphicsExtractor gfx, Minecraft mc,
                                     PresenceFinder.PresenceZone zone,
                                     double camX, double camY, double camZ,
                                     double sinYaw, double cosYaw,
                                     double sinPitch, double cosPitch,
                                     double fScale, double aspect,
                                     int screenW, int screenH,
                                     double playerX, double playerZ,
                                     int[] usedLabelYs, int usedCount) {
        double dist = zone.getDistanceTo(playerX, playerZ);
        if (dist > 2000) return null;

        double worldX = zone.bestX != 0 ? zone.bestX : zone.centerX;
        double worldZ = zone.bestZ != 0 ? zone.bestZ : zone.centerZ;

        // Choose beam color by confidence
        int beamColor;
        int labelColor;
        if (zone.getConfidence() >= 80) {
            beamColor = 0xCC00FFFF;  // Bright cyan
            labelColor = CYAN;
        } else if (zone.getConfidence() >= 60) {
            beamColor = 0x8800CCCC;  // Medium cyan
            labelColor = CYAN_DIM;
        } else {
            beamColor = 0x44009999;  // Very dim cyan
            labelColor = CYAN_DIM;
        }

        // Pulsing beam for high confidence
        if (zone.getConfidence() >= 70) {
            double pulse = 0.7 + 0.3 * Math.sin(frameCount * 0.1);
            int alpha = (int)(0xCC * pulse);
            beamColor = (alpha << 24) | (beamColor & 0x00FFFFFF);
        }

        // === VERTICAL BEAM — only for 90%+ confidence ===
        if (zone.getConfidence() >= 90) {
            double[] beamTop = worldToScreen(worldX, 320, worldZ,
                camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                fScale, aspect, screenW, screenH);
            double[] beamBot = worldToScreen(worldX, -64, worldZ,
                camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                fScale, aspect, screenW, screenH);

            if (beamTop != null && beamBot != null) {
                int bx = (int) beamTop[0];
                int by1 = Math.max(0, Math.min((int) beamTop[1], (int) beamBot[1]));
                int by2 = Math.min(screenH, Math.max((int) beamTop[1], (int) beamBot[1]));
                int halfW = zone.getConfidence() >= 70 ? 2 : 1;
                gfx.fill(Math.max(0, bx - halfW), by1, Math.min(screenW, bx + halfW), by2, beamColor);
            } else if (beamTop != null || beamBot != null) {
                double[] vis = beamTop != null ? beamTop : beamBot;
                int ex = (int) vis[0];
                int halfW = zone.getConfidence() >= 70 ? 2 : 1;
                gfx.fill(Math.max(0, ex - halfW), 0, Math.min(screenW, ex + halfW), screenH, beamColor);
            }
        }

        // === COMPACT LABEL at projected position ===
        double[] labelPos = worldToScreen(worldX, 70, worldZ,
            camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
            fScale, aspect, screenW, screenH);
        if (labelPos != null) {
            int lx = (int) labelPos[0];
            int ly = (int) labelPos[1];

            // Anti-overlap: push label down if too close to existing ones
            for (int i = 0; i < usedCount; i++) {
                if (Math.abs(ly - usedLabelYs[i]) < 24) {
                    ly = usedLabelYs[i] + 26;
                }
            }
            // Clamp to screen
            ly = Math.max(16, Math.min(ly, screenH - 36));

            // Compact 2-line label instead of 3
            String line1 = zone.getConfidence() + "% | " + (int) dist + "b";
            String line2 = zone.getTimeAgo() + " | " + zone.signalCount + "sig";

            int w1 = mc.font.width(line1);
            int w2 = mc.font.width(line2);
            int maxW = Math.max(w1, w2);

            int boxX = lx - maxW / 2 - 3;
            int boxY = ly - 2;

            gfx.fill(boxX, boxY, boxX + maxW + 6, boxY + 22, BG_ALERT);

            gfx.text(mc.font, line1, lx - w1 / 2, ly, labelColor);
            gfx.text(mc.font, line2, lx - w2 / 2, ly + 10, CYAN_DIM);

            return new int[]{ly};
        }
        return null;
    }

    // ==========================================
    // SUS CHUNK RENDERING (SECONDARY — dimmer)
    // ==========================================

    private void renderSusChunk(GuiGraphicsExtractor gfx, Minecraft mc,
                                 SeedSusChunkBypass.SusChunkData chunk,
                                 double camX, double camY, double camZ,
                                 double sinYaw, double cosYaw,
                                 double sinPitch, double cosPitch,
                                 double fScale, double aspect,
                                 int screenW, int screenH,
                                 double playerX, double playerZ) {
        int centerX = chunk.getBlockX();
        int centerZ = chunk.getBlockZ();
        double dist = Math.sqrt(Math.pow(centerX - playerX, 2) + Math.pow(centerZ - playerZ, 2));
        if (dist > 1000) return;

        // Dim red beam
        double[] beamTop = worldToScreen(centerX, 320, centerZ,
            camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
            fScale, aspect, screenW, screenH);
        double[] beamBot = worldToScreen(centerX, 0, centerZ,
            camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
            fScale, aspect, screenW, screenH);

        if (beamTop != null && beamBot != null) {
            int bx = (int) beamTop[0];
            int by1 = Math.max(0, Math.min((int) beamTop[1], (int) beamBot[1]));
            int by2 = Math.min(screenH, Math.max((int) beamTop[1], (int) beamBot[1]));
            gfx.fill(Math.max(0, bx - 1), by1, Math.min(screenW, bx + 1), by2, RED_BEAM);
        }

        // Small label — only if close
        if (dist < 300) {
            double[] labelPos = worldToScreen(centerX, 64, centerZ,
                camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
                fScale, aspect, screenW, screenH);
            if (labelPos != null) {
                int cx = (int) labelPos[0];
                int cy = (int) labelPos[1];
                String label = "BASE " + chunk.getConfidence() + "%";
                int tw = mc.font.width(label);
                gfx.fill(cx - tw / 2 - 2, cy - 2, cx + tw / 2 + 2, cy + 10, 0x88000000);
                gfx.text(mc.font, label, cx - tw / 2, cy, 0xAAFF4444);
            }
        }
    }

    // ==========================================
    // LOOT DROP WAYPOINT RENDERING (gold beams)
    // ==========================================

    private void renderLootDropWaypoint(GuiGraphicsExtractor gfx, Minecraft mc,
                                         LootDropFinder.DropWaypoint wp,
                                         double camX, double camY, double camZ,
                                         double sinYaw, double cosYaw,
                                         double sinPitch, double cosPitch,
                                         double fScale, double aspect,
                                         int screenW, int screenH,
                                         double playerX, double playerZ) {
        int dist = wp.getDistanceTo(playerX, playerZ);
        if (dist > 50000) return; // Show waypoints up to 50k blocks

        boolean isChat = "CHAT".equals(wp.source);
        int beamColor = isChat ? GOLD_BEAM : PREDICT_BEAM;
        int labelColor = isChat ? GOLD : 0xFF55AAFF;

        // Pulsing for chat waypoints
        if (isChat) {
            double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.08);
            int alpha = (int)(0xCC * pulse);
            beamColor = (alpha << 24) | (beamColor & 0x00FFFFFF);
        }

        // === VERTICAL BEAM ===
        double[] beamTop = worldToScreen(wp.x, 320, wp.z,
            camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
            fScale, aspect, screenW, screenH);
        double[] beamBot = worldToScreen(wp.x, -64, wp.z,
            camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
            fScale, aspect, screenW, screenH);

        if (beamTop != null && beamBot != null) {
            int bx = (int) beamTop[0];
            int by1 = Math.max(0, Math.min((int) beamTop[1], (int) beamBot[1]));
            int by2 = Math.min(screenH, Math.max((int) beamTop[1], (int) beamBot[1]));
            int halfW = isChat ? 3 : 1;
            gfx.fill(Math.max(0, bx - halfW), by1, Math.min(screenW, bx + halfW), by2, beamColor);
        } else if (beamTop != null || beamBot != null) {
            double[] vis = beamTop != null ? beamTop : beamBot;
            int ex = (int) vis[0];
            int halfW = isChat ? 3 : 1;
            gfx.fill(Math.max(0, ex - halfW), 0, Math.min(screenW, ex + halfW), screenH, beamColor);
        }

        // === LABEL ===
        double[] labelPos = worldToScreen(wp.x, 100, wp.z,
            camX, camY, camZ, sinYaw, cosYaw, sinPitch, cosPitch,
            fScale, aspect, screenW, screenH);
        if (labelPos != null) {
            int lx = (int) labelPos[0];
            int ly = (int) labelPos[1];

            String line1 = isChat ? "LOOT DROP" : "PREDICT";
            String line2 = "X=" + wp.x + " Z=" + wp.z;
            String line3 = dist + "b | " + wp.getTimeAgo();

            int w1 = mc.font.width(line1);
            int w2 = mc.font.width(line2);
            int w3 = mc.font.width(line3);
            int maxW = Math.max(w1, Math.max(w2, w3));

            int boxX = lx - maxW / 2 - 3;
            int boxY = ly - 4;
            int boxW = maxW + 6;

            int bgCol = isChat ? 0xCC332200 : 0x88001133;
            gfx.fill(boxX, boxY, boxX + boxW, boxY + 32, bgCol);

            gfx.text(mc.font, line1, lx - w1 / 2, ly, labelColor);
            gfx.text(mc.font, line2, lx - w2 / 2, ly + 10, WHITE);
            gfx.text(mc.font, line3, lx - w3 / 2, ly + 20, isChat ? GOLD_DIM : 0xFF5588AA);
        }
    }

    // ==========================================
    // ALERT BANNER (bottom center)
    // ==========================================

    private void renderAlert(GuiGraphicsExtractor gfx, Minecraft mc,
                              PresenceFinder.PresenceZone zone,
                              int screenW, int screenH,
                              double playerX, double playerZ) {
        int dist = zone.getDistanceTo(playerX, playerZ);
        String alertLine = zone.getLabel() + " — " + zone.getConfidence() + "% — "
            + zone.getTimeAgo() + " — " + dist + "b away";

        int alertColor;
        int bgColor;
        if (zone.getConfidence() >= 80) {
            alertColor = CYAN;
            bgColor = 0xCC002233;
            // Pulsing for high confidence
            double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.2);
            if (pulse > 0.7) alertColor = WHITE;
        } else if (zone.getConfidence() >= 80) {
            alertColor = CYAN_DIM;
            bgColor = 0xAA001122;
        } else {
            alertColor = CYAN_DIM;
            bgColor = 0x88001122;
        }

        int aw = mc.font.width(alertLine);
        int ay = screenH - 32;
        gfx.fill(screenW / 2 - aw / 2 - 6, ay - 2, screenW / 2 + aw / 2 + 6, ay + 12, bgColor);
        gfx.text(mc.font, alertLine, screenW / 2 - aw / 2, ay, alertColor);
    }

    // ==========================================
    // PROJECTION
    // ==========================================

    private double[] worldToScreen(double worldX, double worldY, double worldZ,
                                    double camX, double camY, double camZ,
                                    double sinYaw, double cosYaw,
                                    double sinPitch, double cosPitch,
                                    double fScale, double aspect,
                                    int screenW, int screenH) {
        double dx = worldX - camX;
        double dy = worldY - camY;
        double dz = worldZ - camZ;

        double xAfterYaw = dx * cosYaw + dz * sinYaw;
        double zAfterYaw = -dx * sinYaw + dz * cosYaw;

        double camY2 = dy * cosPitch + zAfterYaw * sinPitch;
        double camZ2 = -dy * sinPitch + zAfterYaw * cosPitch;

        if (camZ2 <= 0.5) return null;

        double ndcX = -xAfterYaw / camZ2 * fScale / aspect;
        double ndcY = -camY2 / camZ2 * fScale;

        double sx = (ndcX * 0.5 + 0.5) * screenW;
        double sy = (ndcY * 0.5 + 0.5) * screenH;

        if (sx < -300 || sx > screenW + 300 || sy < -300 || sy > screenH + 300) return null;

        return new double[]{sx, sy};
    }
}
