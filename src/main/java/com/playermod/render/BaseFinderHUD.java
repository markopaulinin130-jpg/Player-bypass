package com.playermod.render;

import com.playermod.PlayerMod;
import com.playermod.scanner.ActivityScore;
import com.playermod.scanner.AmethystBypass;
import com.playermod.scanner.HeightmapBypass;
import com.playermod.scanner.LightBypass;
import com.playermod.scanner.NetherPortalFinder;
import com.playermod.scanner.PacketPlayerFinder;
import com.playermod.scanner.ActivityFinder;
import com.playermod.scanner.SunflowerBypass;
import com.playermod.scanner.SheepBypass;
import com.playermod.scanner.LeavesBypass;
import com.playermod.scanner.TallGrassBypass;
import com.playermod.scanner.ChunkPacketSizeBypass;
import com.playermod.scanner.BlockPaletteEntropyBypass;
import com.playermod.scanner.BlockEntityDensityBypass;
import com.playermod.scanner.MobIdBypass;
import com.playermod.scanner.ParticleLeakBypass;
import com.playermod.scanner.ChunkLoadTimingBypass;
import com.playermod.scanner.SoundPatternBypass;
import com.playermod.scanner.KeepAliveLatencyBypass;
import com.playermod.scanner.BlockUpdateLeakBypass;
import com.playermod.scanner.GameTickBypass;
import com.playermod.scanner.EntityIdGapBypass;
import com.playermod.scanner.StationaryChunkBypass;
import com.playermod.scanner.TablistBypass;
import com.playermod.scanner.PacketRateBypass;
import com.playermod.scanner.ChunkRemaskBypass;
import com.playermod.scanner.ServerResponseBypass;
import com.playermod.scanner.NetherRoofAnalyzer;
import com.playermod.scanner.SeedSusChunkBypass;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v37.0 — Clean: Light + Grass + Amethyst + Heightmap + PlayerFinder + ActivityScore
 *
 * No more SUS/PLAYER mode toggle.
 * Shows all bypass panels + player finder flags.
 */
public class BaseFinderHUD {

    private static final int WHITE    = 0xFFFFFFFF;
    private static final int GRAY     = 0xFFAAAAAA;
    private static final int GREEN    = 0xFF55FF55;
    private static final int YELLOW   = 0xFFFFFF55;
    private static final int ORANGE   = 0xFFFFAA00;
    private static final int RED      = 0xFFFF5555;
    private static final int CYAN     = 0xFF55FFFF;
    private static final int PURPLE   = 0xFFFF55FF;
    private static final int BG       = 0x88000000;
    private static final int BLUE     = 0xFF5555FF;
    private static final int GOLD     = 0xFFFFD700;
    private static final int LIME     = 0xFF00FF00;
    private static final int DARKGREEN = 0xFF228B22;
    private static final int TEAL     = 0xFF008B8B;
    private static final int MAGENTA  = 0xFFFF00FF;
    private static final int SALMON   = 0xFFFA8072;

    private final LightBypass lightBypass = LightBypass.getInstance();
    private final TallGrassBypass tallGrassBypass = TallGrassBypass.getInstance();
    private final PacketPlayerFinder playerFinder = PacketPlayerFinder.getInstance();
    private long frameCount = 0;

    public void render(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        frameCount++;
        var font = mc.font;
        int screenW = mc.getWindow().getGuiScaledWidth();
        int screenH = mc.getWindow().getGuiScaledHeight();

        Camera camera = mc.gameRenderer.mainCamera();
        double camX = camera.position().x;
        double camY = camera.position().y;
        double camZ = camera.position().z;
        float yaw = camera.yRot();
        float pitch = camera.xRot();
        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        // === TOP LEFT: Version + status ===
        String title = "\u00a7dPlayerBypass v50";
        gfx.fill(2, 2, font.width("PlayerBypass v50") + 8, 14, BG);
        gfx.text(font, "PlayerBypass v50", 5, 4, PURPLE);

        // === PLAYER FINDER — FLAGS (top left below title) ===
        renderPlayerFinderPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === LIGHT BYPASS — beams + labels ===
        renderLightBypass(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === TALL GRASS — left side ===
        renderTallGrassPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === AMETHYST — right side ===
        renderAmethystPanel(gfx, font, screenW, screenH);

        // === HEIGHTMAP — right side below amethyst ===
        renderHeightmapPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === NETHER PORTAL — beams + panel ===
        renderPortalPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === ACTIVITY FINDER — blue beams ===
        renderActivityFinderPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === SUNFLOWER BYPASS — gold beams ===
        renderSunflowerPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === SHEEP BYPASS — green beams ===
        renderSheepPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === LEAVES BYPASS — dark green beams ===
        renderLeavesPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === CHUNK PACKET SIZE — teal beams ===
        renderChunkSizePanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === BLOCK PALETTE ENTROPY — magenta beams ===
        renderEntropyPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === BLOCK ENTITY DENSITY — salmon beams ===
        renderTileDensityPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);
        renderMobIdPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === v47 NEW BYPASSES ===
        renderParticleLeakPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);
        renderTimingPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);
        renderSoundPatternPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === v48 UNPATCHABLE BYPASSES ===
        renderKeepAlivePanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);
        renderBlockUpdatePanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);
        renderGameTickPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === v48.1 PLAYER-FOCUSED BYPASSES ===
        renderEntityGapPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);
        renderStationaryChunkPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);
        renderTablistPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === v49 NEW BYPASSES ===
        renderPacketRatePanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);
        renderChunkRemaskPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);
        renderServerResponsePanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === v49 NETHER ROOF ANALYZER ===
        renderNetherRoofPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === v50 SEED SUS CHUNK — Specter-style banner + beams ===
        renderSeedSusChunkBanner(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === ACTIVITY SCORE — top center ===
        renderActivityScore(gfx, font, screenW, screenH);

        // === PINPOINT — precise base location ===
        renderPinpoint(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // === AUTO-LOOP indicator ===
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
            int lw = font.width(loopMsg);
            int ly = screenH - 46;
            gfx.fill(screenW / 2 - lw / 2 - 4, ly, screenW / 2 + lw / 2 + 4, ly + 12, 0xAA442200);
            gfx.text(font, loopMsg, screenW / 2 - lw / 2, ly + 2, loopColor);
        }
    }

    // ==========================================
    // PLAYER FINDER — FLAGS panel + beams
    // ==========================================

    private void renderPlayerFinderPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                          Minecraft mc, Camera camera,
                                          double camX, double camY, double camZ,
                                          float yaw, float pitch,
                                          double playerX, double playerZ,
                                          int screenW, int screenH) {
        int y = 16;
        int panelX = 4;

        // Header: PLAYER FINDER X FLAGS
        int activeFlags = playerFinder.getActiveFlags();
        int totalFlags = playerFinder.getTotalFlags();
        String header = "\u2694 PLAYER FINDER " + activeFlags + " FLAGS";
        int headerColor = activeFlags >= 3 ? RED : activeFlags >= 1 ? ORANGE : GREEN;
        gfx.fill(panelX - 2, y, panelX + font.width(header) + 6, y + 12, BG);
        gfx.text(font, header, panelX, y + 2, headerColor);
        y += 14;

        // Show clusters
        var clusters = playerFinder.getClusters();
        int shown = 0;
        for (var cluster : clusters) {
            if (shown >= 5 || y > screenH / 3) break;

            String label = cluster.getLabel();
            int flagCount = cluster.flagCount;
            int secsAgo = cluster.getSecondsAgo();

            int cc = flagCount >= 3 ? RED : flagCount >= 2 ? ORANGE : YELLOW;
            String line = label + " " + flagCount + "F  X:" + (int)cluster.centerX
                + " Z:" + (int)cluster.centerZ + "  " + secsAgo + "s ago";
            if (line.length() > 40) line = line.substring(0, 40);
            gfx.fill(panelX - 2, y, panelX + font.width(line) + 6, y + 11, BG);
            gfx.text(font, line, panelX, y + 2, cc);
            y += 12;

            // Show details (max 3)
            int detailShown = 0;
            for (String detail : cluster.details) {
                if (detailShown >= 3) break;
                String d = detail.length() > 35 ? detail.substring(0, 35) : detail;
                gfx.fill(panelX - 2, y, panelX + font.width(d) + 10, y + 11, BG);
                gfx.text(font, "  " + d, panelX, y + 2, GRAY);
                y += 11;
                detailShown++;
            }
            shown++;
        }

        // Render beams to player clusters
        for (var cluster : clusters) {
            double dist = Math.sqrt((cluster.centerX - playerX) * (cluster.centerX - playerX)
                + (cluster.centerZ - playerZ) * (cluster.centerZ - playerZ));
            int beamColor = cluster.flagCount >= 3 ? 0x99FF5555 : 0x77FFAA00;
            String line1 = "\u2694 " + cluster.getLabel() + " " + cluster.flagCount + " FLAGS";
            String line2 = (int)dist + "m  X:" + (int)cluster.centerX + " Z:" + (int)cluster.centerZ;
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                cluster.centerX, cluster.centerY, cluster.centerZ, screenW, screenH,
                line1, line2, cluster.flagCount >= 3 ? RED : ORANGE, beamColor);
        }

        // Recent flags list (bottom-left, last 5)
        var flags = playerFinder.getFlags();
        if (!flags.isEmpty()) {
            int fy = screenH - 80;
            int fShown = 0;
            for (int i = flags.size() - 1; i >= 0 && fShown < 5; i--) {
                var flag = flags.get(i);
                int age = (int)((System.currentTimeMillis() - flag.timestamp) / 1000);
                String fLine = flag.type + " " + age + "s " + (int)flag.x + "," + (int)flag.z;
                if (fLine.length() > 35) fLine = fLine.substring(0, 35);
                gfx.fill(panelX - 2, fy, panelX + font.width(fLine) + 6, fy + 10, BG);
                gfx.text(font, fLine, panelX, fy + 1, 0xFFBBBBBB);
                fy -= 11;
                fShown++;
            }
        }
    }

    // ==========================================
    // LIGHT BYPASS
    // ==========================================

    private void renderLightBypass(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                    Minecraft mc, Camera camera,
                                    double camX, double camY, double camZ,
                                    float yaw, float pitch,
                                    double playerX, double playerZ,
                                    int screenW, int screenH) {
        if (!lightBypass.hasDetections()) return;

        // Top-right label
        String lightLabel = "\u2600LIGHT " + lightBypass.getTotalFlagged() + "/" + lightBypass.getTotalAnalyzed();
        int lw = font.width(lightLabel);
        int ly = 2;
        gfx.fill(screenW - lw - 8, ly, screenW - 2, ly + 12, 0xAA440044);
        gfx.text(font, lightLabel, screenW - lw - 5, ly + 2, PURPLE);

        // Beams to detections
        int rendered = 0;
        for (var det : lightBypass.getDetections()) {
            if (rendered >= 10) break;
            double dist = lightBypass.getDistanceTo(playerX, playerZ, det);
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, 64, det.centerZ, screenW, screenH,
                "\u2620 LIGHT X:" + det.centerX + " Z:" + det.centerZ,
                (int)dist + "m  " + det.flaggedSections + " sections",
                PURPLE, 0x99FF00FF);
            rendered++;
        }

        // Best light — bottom bar
        var best = lightBypass.getBestDetection();
        if (best != null) {
            double bestDist = lightBypass.getDistanceTo(playerX, playerZ, best);
            String msg = "\u2600 LIGHT: X:" + best.centerX + " Z:" + best.centerZ
                + "  " + (int)bestDist + "m";
            int mw = font.width(msg);
            gfx.fill(screenW / 2 - mw / 2 - 4, screenH - 44, screenW / 2 + mw / 2 + 4, screenH - 32, 0xAA440044);
            gfx.text(font, msg, screenW / 2 - mw / 2, screenH - 42, PURPLE);
        }
    }

    // ==========================================
    // TALL GRASS PANEL
    // ==========================================

    private void renderTallGrassPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        var anomalies = tallGrassBypass.getAnomalies();
        if (anomalies.isEmpty() && tallGrassBypass.getTotalChunksScanned() == 0) return;

        int panelW = 140;
        int panelX = 4;
        int y = screenH / 2 + 20;

        String header = "\u2618 TallGrass " + tallGrassBypass.getSuspiciousChunks() + " sus";
        gfx.fill(panelX - 2, y, panelX + panelW, y + 12, BG);
        gfx.text(font, header, panelX, y + 2, tallGrassBypass.getSuspiciousChunks() > 0 ? ORANGE : GREEN);
        y += 13;

        int shown = 0;
        for (var anomaly : anomalies) {
            if (shown >= 3 || y > screenH - 40) break;
            int ac = anomaly.score > 50 ? RED : anomaly.score > 25 ? ORANGE : YELLOW;
            String locText = "X:" + (int)anomaly.centerX + " Z:" + (int)anomaly.centerZ + " " + anomaly.score + "%";
            gfx.fill(panelX - 2, y, panelX + panelW, y + 11, BG);
            gfx.text(font, locText, panelX, y + 2, ac);
            y += 12;
            shown++;
        }

        // Beam to best
        var best = tallGrassBypass.getBestAnomaly();
        if (best != null && best.score > 20) {
            String grassInfo = best.score + "% | " + best.holeCount + "h " + best.torchCount + "t";
            if (best.farmCount > 0) grassInfo += " " + best.farmCount + "farm";
            if (best.plantCount > 0) grassInfo += " " + best.plantCount + "plant";
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                best.centerX, 70, best.centerZ, screenW, screenH,
                "\u2618 GRASS X:" + (int)best.centerX + " Z:" + (int)best.centerZ,
                grassInfo, 0xFF88FF88, 0x6688FF88);
        }
    }

    // ==========================================
    // AMETHYST PANEL
    // ==========================================

    private void renderAmethystPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                      int screenW, int screenH) {
        AmethystBypass amethyst = AmethystBypass.getInstance();
        var anomalies = amethyst.getAnomalies();
        if (anomalies.isEmpty()) return;

        int panelW = 160;
        int panelX = screenW - panelW - 4;
        int panelY = 16;

        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, "\u2666 AMETHYST", panelX, panelY + 2, PURPLE);
        panelY += 14;

        int shown = 0;
        for (var a : anomalies) {
            if (shown >= 5) break;
            String line = "X:" + (int)a.centerX + " Z:" + (int)a.centerZ
                + " " + a.score + "% " + a.type;
            int color = a.score >= 50 ? RED : a.score >= 30 ? ORANGE : YELLOW;
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }
    }

    // ==========================================
    // HEIGHTMAP PANEL
    // ==========================================

    private void renderHeightmapPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        HeightmapBypass hmap = HeightmapBypass.getInstance();
        var anomalies = hmap.getAnomalies();
        if (anomalies.isEmpty()) return;

        int panelW = 170;
        int panelX = screenW - panelW - 4;
        int panelY = screenH / 2;

        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, "\u25A6 HEIGHTMAP (" + hmap.getTotalCoveredColumns() + " cols)", panelX, panelY + 2, CYAN);
        panelY += 14;

        int shown = 0;
        for (var a : anomalies) {
            if (shown >= 5) break;
            String line = a.type + " X:" + (int)a.centerX + " Z:" + (int)a.centerZ + " " + a.score + "%";
            int color = a.score >= 60 ? RED : a.score >= 30 ? ORANGE : YELLOW;
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }

        // Beam to best
        var best = hmap.getBestAnomaly();
        if (best != null && best.score > 25) {
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                best.centerX, 60, best.centerZ, screenW, screenH,
                "\u25A6 " + best.type + " X:" + (int)best.centerX + " Z:" + (int)best.centerZ,
                best.coveredColumns + " covered " + best.score + "%",
                CYAN, 0x6655FFFF);
        }
    }

    // ==========================================
    // ACTIVITY SCORE — TOP CENTER
    // ==========================================

    private void renderActivityScore(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                      int screenW, int screenH) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        double playerX = mc.player.getX();
        double playerZ = mc.player.getZ();

        ActivityScore activity = ActivityScore.getInstance();
        var clusters = activity.getClusters();
        if (clusters.isEmpty()) return;

        var best = activity.getBestCluster();
        if (best != null && best.totalScore > 50) { // v45: raised from 20 to 50
            // CONFIRMED tag only if high-conf sources agree
            String confirmedTag = best.confirmed ? "\u2605 CONFIRMED " : "";
            String bestLabel = confirmedTag + "BEST SPOT " + activity.getTotalGrades() + " GRADES "
                + clusters.size() + " CLUSTERS";
            int bw = font.width(bestLabel);
            int bx = (screenW - bw) / 2;
            int by = 20;
            int bgCol = best.confirmed ? 0xAA004400 : 0x88005500;
            gfx.fill(bx - 4, by - 2, bx + bw + 4, by + 12, bgCol);
            gfx.text(font, bestLabel, bx, by, best.confirmed ? LIME : GREEN);

            // Distance sorted: show nearest distance
            double bestDist = best.getPinDistance(playerX, playerZ);
            String info = best.getLabel() + " X:" + (int)best.pinX + " Z:" + (int)best.pinZ
                + " (" + best.totalScore + "pts " + best.sourceCount + "src "
                + (int)bestDist + "m)";
            int iw = font.width(info);
            gfx.fill((screenW - iw) / 2 - 4, by + 13, (screenW + iw) / 2 + 4, by + 25, BG);
            gfx.text(font, info, (screenW - iw) / 2, by + 15, YELLOW);
        }

        // Show NEAREST cluster (distance-sorted), if different from best
        var nearestClusters = activity.getClustersByDistance(playerX, playerZ);
        if (!nearestClusters.isEmpty() && nearestClusters.get(0) != best) {
            var nearest = nearestClusters.get(0);
            double nearDist = nearest.getPinDistance(playerX, playerZ);
            String nearLabel = "NEAREST: " + nearest.getLabel() + " "
                + (int)nearDist + "m  " + nearest.totalScore + "pts";
            int nw = font.width(nearLabel);
            gfx.fill((screenW - nw) / 2 - 4, 50, (screenW + nw) / 2 + 4, 62, 0x88003355);
            gfx.text(font, nearLabel, (screenW - nw) / 2, 52, CYAN);
        }

        var worst = activity.getWorstCluster();
        if (worst != null && clusters.size() > 1) {
            String worstLabel = "WORST SPOT " + worst.gradeCount + " GRADES " + worst.totalScore + " " + worst.getLabel();
            int ww = font.width(worstLabel);
            int wy = nearestClusters.size() > 0 && nearestClusters.get(0) != best ? 65 : 38;
            gfx.fill((screenW - ww) / 2 - 4, wy, (screenW + ww) / 2 + 4, wy + 14, 0x88550000);
            gfx.text(font, worstLabel, (screenW - ww) / 2, wy + 2, RED);
        }
    }

    // ==========================================
    // ACTIVITY FINDER — blue beams like Vasty
    // ==========================================

    private void renderActivityFinderPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                            Minecraft mc, Camera camera,
                                            double camX, double camY, double camZ,
                                            float yaw, float pitch,
                                            double playerX, double playerZ,
                                            int screenW, int screenH) {
        ActivityFinder af = ActivityFinder.getInstance();
        var detections = af.getDetections();

        // Panel — left side below tallgrass
        int panelW = 155;
        int panelX = 4;
        int y = screenH / 2 + 80;

        int found = af.getTotalDetections();
        String header = "\u25C6 ACTIVITY " + found + " found / " + af.getTotalChunksScanned() + " scanned";
        int headerColor = found >= 3 ? RED : found >= 1 ? ORANGE : GREEN;
        gfx.fill(panelX - 2, y, panelX + panelW + 20, y + 12, BG);
        gfx.text(font, header, panelX, y + 2, headerColor);
        y += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 4 || y > screenH - 50) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " " + det.score + "% X:" + (int)det.centerX + " Z:" + (int)det.centerZ;
            if (line.length() > 38) line = line.substring(0, 38);
            gfx.fill(panelX - 2, y, panelX + panelW + 20, y + 11, BG);
            gfx.text(font, line, panelX, y + 2, color);
            y += 12;

            // Show what was found (1 line detail)
            if (!det.foundTypes.isEmpty()) {
                StringBuilder sb = new StringBuilder("  ");
                int typeCount = 0;
                for (String type : det.foundTypes) {
                    if (typeCount >= 4) { sb.append("..."); break; }
                    if (typeCount > 0) sb.append(",");
                    sb.append(type);
                    typeCount++;
                }
                String detail = sb.toString();
                if (detail.length() > 40) detail = detail.substring(0, 40);
                gfx.fill(panelX - 2, y, panelX + font.width(detail) + 10, y + 10, BG);
                gfx.text(font, detail, panelX, y + 1, GRAY);
                y += 11;
            }
            shown++;
        }

        // Blue beams to detections (like Vasty's blue diamond beams)
        for (var det : detections) {
            double dist = af.getDistanceTo(playerX, playerZ, det);
            int beamColor = det.score >= 50 ? 0x995555FF : 0x775577FF; // blue beams
            String l1 = "\u25C6 " + det.label + " " + det.score + "%";
            String l2 = (int)dist + "m  " + det.totalBlocks + " blocks  Y:" + (int)det.centerY;
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, det.score >= 50 ? RED : BLUE, beamColor);
        }
    }

    // ==========================================
    // NETHER PORTAL PANEL
    // ==========================================

    private void renderPortalPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                    Minecraft mc, Camera camera,
                                    double camX, double camY, double camZ,
                                    float yaw, float pitch,
                                    double playerX, double playerZ,
                                    int screenW, int screenH) {
        NetherPortalFinder portal = NetherPortalFinder.getInstance();
        var detections = portal.getDetections();
        if (detections.isEmpty()) return;

        // Panel on right side, below heightmap area
        int panelW = 170;
        int panelX = screenW - panelW - 4;
        int panelY = screenH / 2 + 100;

        int portalColor = 0xFF9955FF; // Purple for portals
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, "\u2593 PORTALS " + portal.getTotalPortalsFound() + " found", panelX, panelY + 2, portalColor);
        panelY += 14;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 4) break;
            int color = det.hasActivePortal ? RED : det.obsidianCount >= 10 ? ORANGE : YELLOW;
            String line = det.label + " X:" + (int)det.centerX + " Z:" + (int)det.centerZ
                + " " + det.obsidianCount + "obs";
            if (det.portalCount > 0) line += " " + det.portalCount + "ptl";
            if (!det.linkedDimension.isEmpty()) {
                line += " \u2192" + det.linkedDimension.charAt(0)
                    + ":" + (int)det.linkedX + "," + (int)det.linkedZ;
            }
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }

        // Beams to portal detections
        for (var det : detections) {
            double dist = portal.getDistanceTo(playerX, playerZ, det);
            int beamColor = det.hasActivePortal ? 0x99FF55FF : 0x779955FF;
            String l1 = "\u2593 " + det.label + " X:" + (int)det.centerX + " Z:" + (int)det.centerZ;
            String l2 = (int)dist + "m  " + det.obsidianCount + " obsidian Y:" + det.minY;
            if (det.portalCount > 0) l2 += " " + det.portalCount + " portal";
            if (!det.linkedDimension.isEmpty()) {
                l2 += " \u2192" + det.linkedDimension + " " + (int)det.linkedX + "," + (int)det.linkedZ;
            }
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, det.hasActivePortal ? RED : portalColor, beamColor);
        }
    }

    // ==========================================
    // SUNFLOWER BYPASS — gold beams
    // ==========================================

    private void renderSunflowerPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        SunflowerBypass sf = SunflowerBypass.getInstance();
        var detections = sf.getDetections();
        if (detections.isEmpty() && sf.getTotalChunksScanned() == 0) return;

        int panelW = 155;
        int panelX = screenW - panelW - 4;
        int panelY = screenH / 2 + 55;

        String header = "\u2740 SUNFLOWER " + sf.getTotalDetections() + " / " + sf.getTotalChunksScanned();
        int hc = sf.getTotalDetections() > 0 ? GOLD : GREEN;
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, header, panelX, panelY + 2, hc);
        panelY += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 3) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " " + det.score + "% X:" + (int)det.centerX + " Z:" + (int)det.centerZ;
            if (line.length() > 35) line = line.substring(0, 35);
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }

        // Gold beams
        for (var det : detections) {
            double dist = sf.getDistanceTo(playerX, playerZ, det);
            String l1 = "\u2740 " + det.label + " " + det.score + "%";
            String l2 = (int)dist + "m  " + det.sunflowerCount + " sunflowers";
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, GOLD, 0x88FFD700);
        }
    }

    // ==========================================
    // SHEEP BYPASS — green beams
    // ==========================================

    private void renderSheepPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                   Minecraft mc, Camera camera,
                                   double camX, double camY, double camZ,
                                   float yaw, float pitch,
                                   double playerX, double playerZ,
                                   int screenW, int screenH) {
        SheepBypass sh = SheepBypass.getInstance();
        var detections = sh.getDetections();
        if (detections.isEmpty() && sh.getTotalSheepScanned() == 0) return;

        int panelW = 155;
        int panelX = 4;
        int y = screenH / 2 - 40;

        String header = "\u2638 SHEEP " + sh.getTotalDetections() + " / " + sh.getTotalSheepScanned() + " scanned";
        int hc = sh.getTotalDetections() > 0 ? LIME : GREEN;
        gfx.fill(panelX - 2, y, panelX + panelW + 10, y + 12, BG);
        gfx.text(font, header, panelX, y + 2, hc);
        y += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 3) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " " + det.score + "% " + det.sheepCount + "sheep";
            if (line.length() > 38) line = line.substring(0, 38);
            gfx.fill(panelX - 2, y, panelX + panelW + 10, y + 11, BG);
            gfx.text(font, line, panelX, y + 2, color);
            y += 12;
            shown++;
        }

        // Green beams
        for (var det : detections) {
            double dist = sh.getDistanceTo(playerX, playerZ, det);
            String l1 = "\u2638 " + det.label + " " + det.score + "%";
            String l2 = (int)dist + "m  " + det.sheepCount + " sheep";
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, LIME, 0x7700FF00);
        }
    }

    // ==========================================
    // LEAVES BYPASS — dark green beams (NOVEL)
    // ==========================================

    private void renderLeavesPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                    Minecraft mc, Camera camera,
                                    double camX, double camY, double camZ,
                                    float yaw, float pitch,
                                    double playerX, double playerZ,
                                    int screenW, int screenH) {
        LeavesBypass lv = LeavesBypass.getInstance();
        var detections = lv.getDetections();
        if (detections.isEmpty() && lv.getTotalChunksScanned() == 0) return;

        int panelW = 155;
        int panelX = 4;
        int y = screenH / 2 - 90;

        String header = "\u2766 LEAVES " + lv.getTotalDetections() + " / " + lv.getTotalPersistentLeaves() + " persistent";
        int hc = lv.getTotalDetections() > 0 ? DARKGREEN : GREEN;
        gfx.fill(panelX - 2, y, panelX + panelW + 20, y + 12, BG);
        gfx.text(font, header, panelX, y + 2, hc);
        y += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 3) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " " + det.score + "% X:" + (int)det.centerX + " Z:" + (int)det.centerZ;
            if (line.length() > 38) line = line.substring(0, 38);
            gfx.fill(panelX - 2, y, panelX + panelW + 20, y + 11, BG);
            gfx.text(font, line, panelX, y + 2, color);
            y += 12;
            shown++;
        }

        // Dark green beams
        for (var det : detections) {
            double dist = lv.getDistanceTo(playerX, playerZ, det);
            String l1 = "\u2766 " + det.label + " " + det.score + "%";
            String l2 = (int)dist + "m  " + det.persistentCount + " persistent Y:" + (int)det.centerY;
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, DARKGREEN, 0x77228B22);
        }
    }

    // ==========================================
    // CHUNK PACKET SIZE — teal beams (W4 exploit)
    // ==========================================

    private void renderChunkSizePanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        ChunkPacketSizeBypass cs = ChunkPacketSizeBypass.getInstance();
        var detections = cs.getDetections();
        if (detections.isEmpty() && cs.getTotalChunksRecorded() == 0) return;

        int panelW = 165;
        int panelX = screenW - panelW - 4;
        int panelY = 80;

        String header = "\u25CF NET " + cs.getTotalDetections() + " / " + cs.getTotalChunksRecorded()
            + " avg:" + (int)cs.getRollingAverage() + "B";
        int hc = cs.getTotalDetections() > 0 ? TEAL : GREEN;
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, header, panelX, panelY + 2, hc);
        panelY += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 3) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " " + det.score + "% z=" + String.format("%.1f", det.avgZScore) + " "
                + det.totalBlockEntities + "te";
            if (line.length() > 35) line = line.substring(0, 35);
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }

        // Teal beams
        for (var det : detections) {
            double dist = cs.getDistanceTo(playerX, playerZ, det);
            String l1 = "\u25CF " + det.label + " " + det.score + "%";
            String l2 = (int)dist + "m  z=" + String.format("%.1f", det.avgZScore) + " "
                + det.totalBlockEntities + " tiles";
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, 40, det.centerZ, screenW, screenH,
                l1, l2, TEAL, 0x77008B8B);
        }
    }

    // ==========================================
    // BLOCK PALETTE ENTROPY — magenta beams (W1 exploit)
    // ==========================================

    private void renderEntropyPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                     Minecraft mc, Camera camera,
                                     double camX, double camY, double camZ,
                                     float yaw, float pitch,
                                     double playerX, double playerZ,
                                     int screenW, int screenH) {
        BlockPaletteEntropyBypass ep = BlockPaletteEntropyBypass.getInstance();
        var detections = ep.getDetections();
        if (detections.isEmpty() && ep.getTotalSectionsScanned() == 0) return;

        int panelW = 165;
        int panelX = screenW - panelW - 4;
        int panelY = 140;

        String header = "\u25B2 ENTROPY " + ep.getTotalHighEntropy() + " / " + ep.getTotalSectionsScanned() + " sec";
        int hc = ep.getTotalHighEntropy() > 0 ? MAGENTA : GREEN;
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, header, panelX, panelY + 2, hc);
        panelY += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 3) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " " + det.score + "% " + det.maxUniqueBlocks + "types "
                + det.totalNonNaturalBlocks + "NN";
            if (line.length() > 35) line = line.substring(0, 35);
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }

        // Magenta beams
        for (var det : detections) {
            double dist = ep.getDistanceTo(playerX, playerZ, det);
            String l1 = "\u25B2 " + det.label + " " + det.score + "%";
            String l2 = (int)dist + "m  " + det.maxUniqueBlocks + " unique " + det.totalNonNaturalBlocks + " placed";
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, MAGENTA, 0x77FF00FF);
        }
    }

    // ==========================================
    // BLOCK ENTITY DENSITY — salmon beams (W1 exploit)
    // ==========================================

    private void renderTileDensityPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                         Minecraft mc, Camera camera,
                                         double camX, double camY, double camZ,
                                         float yaw, float pitch,
                                         double playerX, double playerZ,
                                         int screenW, int screenH) {
        BlockEntityDensityBypass td = BlockEntityDensityBypass.getInstance();
        var detections = td.getDetections();
        if (detections.isEmpty() && td.getTotalChunksScanned() == 0) return;

        int panelW = 165;
        int panelX = screenW - panelW - 4;
        int panelY = 200;

        String header = "\u25A0 TILES " + td.getTotalBlockEntitiesFound() + " / " + td.getTotalChunksScanned() + " ch";
        int hc = td.getTotalDetections() > 0 ? SALMON : GREEN;
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, header, panelX, panelY + 2, hc);
        panelY += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 3) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " " + det.score + "% " + det.totalBlockEntities + "te "
                + det.totalHighValue + "hv";
            if (line.length() > 35) line = line.substring(0, 35);
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }

        // Salmon beams
        for (var det : detections) {
            double dist = td.getDistanceTo(playerX, playerZ, det);
            String l1 = "\u25A0 " + det.label + " " + det.score + "%";
            String l2 = (int)dist + "m  " + det.totalBlockEntities + " tiles " + det.totalHighValue + " storage";
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, SALMON, 0x77FA8072);
        }
    }

    // ==========================================
    // v47: PARTICLE LEAK BYPASS — cyan/purple beams
    // ==========================================

    private void renderParticleLeakPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                          Minecraft mc, Camera camera,
                                          double camX, double camY, double camZ,
                                          float yaw, float pitch,
                                          double playerX, double playerZ,
                                          int screenW, int screenH) {
        ParticleLeakBypass pl = ParticleLeakBypass.getInstance();
        var detections = pl.getDetections();
        if (detections.isEmpty() && !pl.hasDetections()) return;

        int panelW = 165;
        int panelX = screenW - panelW - 4;
        int panelY = 260;

        int found = detections.size();
        String header = "\u2728 PARTICLES " + found + " leaks";
        int hc = found > 0 ? CYAN : GREEN;
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, header, panelX, panelY + 2, hc);
        panelY += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 3) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " " + det.score + "% " + det.particleCount + "ptcl";
            if (line.length() > 35) line = line.substring(0, 35);
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }

        // Cyan beams to particle detections
        for (var det : detections) {
            double dist = Math.sqrt((det.centerX - playerX) * (det.centerX - playerX)
                + (det.centerZ - playerZ) * (det.centerZ - playerZ));
            String l1 = "\u2728 " + det.label + " " + det.score + "%";
            String l2 = (int)dist + "m  " + det.particleCount + " particles";
            int beamColor = det.highConf ? 0x9900FFFF : 0x7755DDDD;
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, det.highConf ? CYAN : TEAL, beamColor);
        }
    }

    // ==========================================
    // v47: CHUNK LOAD TIMING — gold/orange beams
    // ==========================================

    private void renderTimingPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                    Minecraft mc, Camera camera,
                                    double camX, double camY, double camZ,
                                    float yaw, float pitch,
                                    double playerX, double playerZ,
                                    int screenW, int screenH) {
        ChunkLoadTimingBypass ct = ChunkLoadTimingBypass.getInstance();
        var detections = ct.getDetections();
        if (detections.isEmpty() && !ct.hasDetections()) return;

        int panelW = 165;
        int panelX = screenW - panelW - 4;
        int panelY = 320;

        int found = detections.size();
        String header = "\u23F1 TIMING " + found + " slow  avg:"
            + String.format("%.1f", ct.getRollingMeanGapMs()) + "ms";
        int hc = found > 0 ? GOLD : GREEN;
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, header, panelX, panelY + 2, hc);
        panelY += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 3) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " z=" + String.format("%.1f", det.zScore)
                + " " + String.format("%.0f", det.gapMs) + "ms";
            if (det.orderAnomaly) line += " OOO";
            if (line.length() > 35) line = line.substring(0, 35);
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }

        // Gold beams
        for (var det : detections) {
            double dist = Math.sqrt((det.centerX - playerX) * (det.centerX - playerX)
                + (det.centerZ - playerZ) * (det.centerZ - playerZ));
            String l1 = "\u23F1 " + det.label + " z=" + String.format("%.1f", det.zScore);
            String l2 = (int)dist + "m  " + String.format("%.0f", det.gapMs) + "ms "
                + det.dataSize + "B";
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, GOLD, 0x88FFD700);
        }
    }

    // ==========================================
    // v47: SOUND PATTERN — orange/red beams
    // ==========================================

    private void renderSoundPatternPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                          Minecraft mc, Camera camera,
                                          double camX, double camY, double camZ,
                                          float yaw, float pitch,
                                          double playerX, double playerZ,
                                          int screenW, int screenH) {
        SoundPatternBypass sp = SoundPatternBypass.getInstance();
        var detections = sp.getDetections();
        if (detections.isEmpty() && !sp.hasDetections()) return;

        int panelW = 165;
        int panelX = screenW - panelW - 4;
        int panelY = 380;

        int found = detections.size();
        String header = "\u266B SOUNDS " + found + " patterns";
        int hc = found > 0 ? ORANGE : GREEN;
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, header, panelX, panelY + 2, hc);
        panelY += 13;

        int shown = 0;
        for (var det : detections) {
            if (shown >= 3) break;
            int color = det.score >= 60 ? RED : det.score >= 30 ? ORANGE : YELLOW;
            String line = det.label + " " + det.score + "% " + det.soundCount + "snd";
            if (line.length() > 35) line = line.substring(0, 35);
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;
            shown++;
        }

        // Orange/red beams
        for (var det : detections) {
            double dist = Math.sqrt((det.centerX - playerX) * (det.centerX - playerX)
                + (det.centerZ - playerZ) * (det.centerZ - playerZ));
            String l1 = "\u266B " + det.label + " " + det.score + "%";
            String l2 = (int)dist + "m  " + det.soundCount + " sounds";
            int beamColor = det.highConf ? 0x99FF4400 : 0x77FF8800;
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ, screenW, screenH,
                l1, l2, det.highConf ? RED : ORANGE, beamColor);
        }
    }

    // ==========================================
    // PROJECTED LABEL + BEAM
    // ==========================================

    // ==========================================
    // PINPOINT — precise base location with compass
    // ==========================================

    private void renderPinpoint(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                 Minecraft mc, Camera camera,
                                 double camX, double camY, double camZ,
                                 float yaw, float pitch,
                                 double playerX, double playerZ,
                                 int screenW, int screenH) {
        ActivityScore activity = ActivityScore.getInstance();
        var best = activity.getBestCluster();
        if (best == null || best.totalScore < 30) return;

        double dist = best.getPinDistance(playerX, playerZ);
        String compass = best.getCompass(playerX, playerZ);
        int bearing = best.getBearing(playerX, playerZ);
        // ROTATING arrow — follows player yaw!
        String rotArrow = best.getRotatingArrow(playerX, playerZ, yaw);
        // NARROWING radius
        String radius = best.getNarrowingRadius(playerX, playerZ);

        // Pinpoint panel — bottom center, above hotbar — WIDER for more info
        int panelW = 220;
        int panelX = (screenW - panelW) / 2;
        int panelY = screenH - 84; // slightly higher for 3 lines

        // Background
        int bgColor = best.confidence >= 70 ? 0xBB003300 : best.confidence >= 40 ? 0xBB333300 : 0xBB330000;
        gfx.fill(panelX, panelY, panelX + panelW, panelY + 44, bgColor);

        // Border based on confidence — pulsing for CONFIRMED
        double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.1);
        int borderColor;
        if (best.confirmed) {
            // Pulsing bright green for confirmed bases
            int alpha = (int)(0xCC + 0x33 * pulse);
            borderColor = (alpha << 24) | 0x00FF00;
        } else {
            borderColor = best.confidence >= 70 ? 0xFF00FF00 : best.confidence >= 40 ? 0xFFFFFF00 : 0xFFFF5500;
        }
        gfx.fill(panelX, panelY, panelX + panelW, panelY + 1, borderColor);
        gfx.fill(panelX, panelY + 43, panelX + panelW, panelY + 44, borderColor);
        gfx.fill(panelX, panelY, panelX + 1, panelY + 44, borderColor);
        gfx.fill(panelX + panelW - 1, panelY, panelX + panelW, panelY + 44, borderColor);

        // Line 1: PINPOINT + rotating arrow + compass + bearing + distance + confidence
        String confirmed = best.confirmed ? "\u2605 " : "\u25CE ";
        String line1 = confirmed + "PINPOINT " + rotArrow + " " + compass + " " + bearing
            + "\u00B0  " + (int)dist + "m  " + best.confidence + "%";
        int l1w = font.width(line1);
        gfx.text(font, line1, panelX + (panelW - l1w) / 2, panelY + 3, borderColor);

        // Line 2: exact coordinates + Y depth + label
        String line2 = "X:" + (int)best.pinX + " Y:" + (int)best.pinY + " Z:" + (int)best.pinZ
            + "  " + best.getLabel();
        int l2w = font.width(line2);
        gfx.text(font, line2, panelX + (panelW - l2w) / 2, panelY + 16, WHITE);

        // Line 3: narrowing radius + source count + chunk count
        String line3 = radius + "  " + best.sourceCount + "src  "
            + best.chunkCount + "chunks  " + best.gradeCount + "grades";
        int l3w = font.width(line3);
        int radiusColor = dist < 50 ? LIME : dist < 100 ? GREEN : dist < 200 ? YELLOW : GRAY;
        gfx.text(font, line3, panelX + (panelW - l3w) / 2, panelY + 29, radiusColor);

        // NARROWING chunk highlight — size and color change with distance
        renderNarrowingPinpoint(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            best.pinX, best.pinY, best.pinZ, dist, screenW, screenH,
            confirmed + "PINPOINT " + best.confidence + "%",
            (int)dist + "m " + compass + " Y:" + (int)best.pinY,
            borderColor);
    }

    /**
     * Render a NARROWING highlight around the pinpoint.
     * - FAR (500m+): full 48x48 block area, RED
     * - MEDIUM (200-500m): 32x32 area, ORANGE
     * - CLOSE (100-200m): 16x16 area (1 chunk), YELLOW
     * - NEAR (50-100m): 8x8 area, GREEN
     * - HERE (<50m): 4x4 area, BRIGHT GREEN pulsing
     */
    private void renderNarrowingPinpoint(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                          Minecraft mc, Camera camera,
                                          double camX, double camY, double camZ,
                                          float yaw, float pitch,
                                          double pinX, double pinY, double pinZ,
                                          double dist, int screenW, int screenH,
                                          String line1, String line2, int textColor) {
        // Determine area size and color based on distance
        double halfSize;
        int fillColor;
        if (dist > 500) {
            halfSize = 12; // 24x24 blocks
            fillColor = 0x55FF0000;
        } else if (dist > 200) {
            halfSize = 8; // 16x16 blocks
            fillColor = 0x66FF6600;
        } else if (dist > 100) {
            halfSize = 4; // 8x8 blocks
            fillColor = 0x77FFFF00;
        } else if (dist > 50) {
            halfSize = 2; // 4x4 blocks
            fillColor = 0x8800FF00;
        } else {
            halfSize = 1; // 2x2 blocks — exact spot
            fillColor = 0xAA00FF00;
        }

        // Smooth interpolation for size transitions
        double smoothSize;
        if (dist > 500) smoothSize = 12;
        else if (dist > 200) smoothSize = 8 + (dist - 200) / 300.0 * 4;
        else if (dist > 100) smoothSize = 4 + (dist - 100) / 100.0 * 4;
        else if (dist > 50) smoothSize = 2 + (dist - 50) / 50.0 * 2;
        else smoothSize = 1 + dist / 50.0 * 1;

        // Build corners around pinpoint with smoothSize
        double bx1 = pinX - smoothSize;
        double bz1 = pinZ - smoothSize;
        double bx2 = pinX + smoothSize;
        double bz2 = pinZ + smoothSize;

        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double fov = mc.options.fov().get();
        double aspect = (double) screenW / screenH;
        double tanHalfFov = Math.tan(Math.toRadians(fov / 2.0));

        double[][] corners = {
            {bx1, pinY, bz1}, {bx2, pinY, bz1},
            {bx2, pinY, bz2}, {bx1, pinY, bz2}
        };

        int minSX = Integer.MAX_VALUE, maxSX = Integer.MIN_VALUE;
        int minSY = Integer.MAX_VALUE, maxSY = Integer.MIN_VALUE;
        int validCorners = 0;
        long sumSX = 0, sumSY = 0;

        for (double[] corner : corners) {
            double dx = corner[0] - camX;
            double dy = corner[1] - camY;
            double dz = corner[2] - camZ;

            double rotX = dx * Math.cos(-yawRad) - dz * Math.sin(-yawRad);
            double rotZ = dx * Math.sin(-yawRad) + dz * Math.cos(-yawRad);
            double rotY = dy;

            double viewZ = rotZ * Math.cos(-pitchRad) - rotY * Math.sin(-pitchRad);
            double viewY = rotZ * Math.sin(-pitchRad) + rotY * Math.cos(-pitchRad);
            double viewX = rotX;

            if (viewZ > 0.5) {
                double ndcX = viewX / (viewZ * tanHalfFov * aspect);
                double ndcY = viewY / (viewZ * tanHalfFov);

                int sx = (int) ((1.0 - ndcX) * screenW / 2.0);
                int sy = (int) ((1.0 - ndcY) * screenH / 2.0);

                minSX = Math.min(minSX, sx);
                maxSX = Math.max(maxSX, sx);
                minSY = Math.min(minSY, sy);
                maxSY = Math.max(maxSY, sy);
                sumSX += sx;
                sumSY += sy;
                validCorners++;
            }
        }

        if (validCorners >= 2) {
            minSX = Math.max(-20, minSX);
            maxSX = Math.min(screenW + 20, maxSX);
            minSY = Math.max(-20, minSY);
            maxSY = Math.min(screenH + 20, maxSY);

            if (maxSX - minSX < 6) { minSX -= 3; maxSX += 3; }
            if (maxSY - minSY < 6) { minSY -= 3; maxSY += 3; }

            // Pulsing — faster when closer
            double pulseSpeed = dist < 50 ? 0.2 : dist < 100 ? 0.12 : 0.07;
            double pulse = 0.5 + 0.5 * Math.sin(frameCount * pulseSpeed);
            int fillAlpha = (int) (((fillColor >> 24) & 0xFF) * pulse);
            int pulsedFill = (fillAlpha << 24) | (fillColor & 0x00FFFFFF);

            // Filled area
            gfx.fill(minSX, minSY, maxSX, maxSY, pulsedFill);

            // Border — color matches distance
            int borderAlpha = (int) (0xDD * pulse);
            int brdColor = (borderAlpha << 24) | (textColor & 0x00FFFFFF);
            gfx.fill(minSX, minSY, maxSX, minSY + 2, brdColor);
            gfx.fill(minSX, maxSY - 2, maxSX, maxSY, brdColor);
            gfx.fill(minSX, minSY, minSX + 2, maxSY, brdColor);
            gfx.fill(maxSX - 2, minSY, maxSX, maxSY, brdColor);

            // Crosshair at exact pinpoint center when close
            if (dist < 100) {
                int cxS = (int) (sumSX / validCorners);
                int cyS = (int) (sumSY / validCorners);
                cxS = Math.max(10, Math.min(cxS, screenW - 10));
                cyS = Math.max(10, Math.min(cyS, screenH - 10));
                int crossColor = (borderAlpha << 24) | 0x00FFFFFF;
                gfx.fill(cxS - 6, cyS, cxS + 6, cyS + 1, crossColor); // horizontal
                gfx.fill(cxS, cyS - 6, cxS + 1, cyS + 6, crossColor); // vertical
            }

            // Label
            int labelX = (int) (sumSX / validCorners);
            int labelY = (int) (sumSY / validCorners);
            labelX = Math.max(10, Math.min(labelX, screenW - 10));
            labelY = Math.max(20, Math.min(labelY, screenH - 40));

            int w1 = font.width(line1);
            int w2 = font.width(line2);
            int maxW = Math.max(w1, w2);

            gfx.fill(labelX - maxW / 2 - 4, labelY - 14, labelX + maxW / 2 + 4, labelY + 12, BG);
            gfx.text(font, line1, labelX - w1 / 2, labelY - 11, textColor);
            gfx.text(font, line2, labelX - w2 / 2, labelY, GRAY);
        }
    }

    /**
     * Project a world position to screen and render a chunk-sized colored highlight
     * instead of a vertical beam column. The highlight covers the 16x16 chunk area.
     */
    private void renderProjectedLabel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double worldX, double worldY, double worldZ,
                                       int screenW, int screenH,
                                       String line1, String line2, int textColor, int fillColor) {
        // Get chunk boundaries (16x16 area)
        int cx = (int) Math.floor(worldX) >> 4;
        int cz = (int) Math.floor(worldZ) >> 4;
        double bx1 = cx * 16.0;
        double bz1 = cz * 16.0;
        double bx2 = bx1 + 16.0;
        double bz2 = bz1 + 16.0;

        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double fov = mc.options.fov().get();
        double aspect = (double) screenW / screenH;
        double tanHalfFov = Math.tan(Math.toRadians(fov / 2.0));

        // Project all 4 corners of the chunk at detection Y level
        double[][] corners = {
            {bx1, worldY, bz1}, {bx2, worldY, bz1},
            {bx2, worldY, bz2}, {bx1, worldY, bz2}
        };

        int minSX = Integer.MAX_VALUE, maxSX = Integer.MIN_VALUE;
        int minSY = Integer.MAX_VALUE, maxSY = Integer.MIN_VALUE;
        int validCorners = 0;
        long sumSX = 0, sumSY = 0;

        for (double[] corner : corners) {
            double dx = corner[0] - camX;
            double dy = corner[1] - camY;
            double dz = corner[2] - camZ;

            double rotX = dx * Math.cos(-yawRad) - dz * Math.sin(-yawRad);
            double rotZ = dx * Math.sin(-yawRad) + dz * Math.cos(-yawRad);
            double rotY = dy;

            double viewZ = rotZ * Math.cos(-pitchRad) - rotY * Math.sin(-pitchRad);
            double viewY = rotZ * Math.sin(-pitchRad) + rotY * Math.cos(-pitchRad);
            double viewX = rotX;

            if (viewZ > 0.5) {
                double ndcX = viewX / (viewZ * tanHalfFov * aspect);
                double ndcY = viewY / (viewZ * tanHalfFov);

                int sx = (int) ((1.0 - ndcX) * screenW / 2.0);
                int sy = (int) ((1.0 - ndcY) * screenH / 2.0);

                minSX = Math.min(minSX, sx);
                maxSX = Math.max(maxSX, sx);
                minSY = Math.min(minSY, sy);
                maxSY = Math.max(maxSY, sy);
                sumSX += sx;
                sumSY += sy;
                validCorners++;
            }
        }

        if (validCorners >= 2) {
            // Clamp to screen with margin
            minSX = Math.max(-20, minSX);
            maxSX = Math.min(screenW + 20, maxSX);
            minSY = Math.max(-20, minSY);
            maxSY = Math.min(screenH + 20, maxSY);

            // Ensure minimum visible size
            if (maxSX - minSX < 6) { minSX -= 3; maxSX += 3; }
            if (maxSY - minSY < 6) { minSY -= 3; maxSY += 3; }

            // Pulsing chunk fill
            double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.07);
            int fillAlpha = (int) (((fillColor >> 24) & 0xFF) * pulse);
            int pulsedFill = (fillAlpha << 24) | (fillColor & 0x00FFFFFF);

            // Draw filled chunk rectangle (the main highlight)
            gfx.fill(minSX, minSY, maxSX, maxSY, pulsedFill);

            // Draw chunk border outline (brighter, thicker)
            int borderAlpha = (int) (0xCC * pulse);
            int borderColor = (borderAlpha << 24) | (textColor & 0x00FFFFFF);
            gfx.fill(minSX, minSY, maxSX, minSY + 2, borderColor);     // top
            gfx.fill(minSX, maxSY - 2, maxSX, maxSY, borderColor);     // bottom
            gfx.fill(minSX, minSY, minSX + 2, maxSY, borderColor);     // left
            gfx.fill(maxSX - 2, minSY, maxSX, maxSY, borderColor);     // right

            // Label at projected center
            int labelX = (int) (sumSX / validCorners);
            int labelY = (int) (sumSY / validCorners);
            labelX = Math.max(10, Math.min(labelX, screenW - 10));
            labelY = Math.max(20, Math.min(labelY, screenH - 40));

            int w1 = font.width(line1);
            int w2 = font.width(line2);
            int maxW = Math.max(w1, w2);

            gfx.fill(labelX - maxW / 2 - 4, labelY - 3, labelX + maxW / 2 + 4, labelY + 23, BG);
            gfx.text(font, line1, labelX - w1 / 2, labelY, textColor);
            gfx.text(font, line2, labelX - w2 / 2, labelY + 11, GRAY);
        }
    }

    // === MOB ID / ENTITY RATE PANEL ===
    private void renderMobIdPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
            Minecraft mc, Camera camera, double camX, double camY, double camZ,
            float yaw, float pitch, double playerX, double playerZ, int screenW, int screenH) {

        MobIdBypass mobId = MobIdBypass.getInstance();
        double rate = mobId.getAvgIdRate();
        int maxId = mobId.getMaxIdSeen();
        int flagged = mobId.getTotalFlagged();
        int scanned = mobId.getTotalScanned();

        if (scanned == 0 && mobId.getSampleCount() == 0) return;

        // Panel position — bottom right, above other panels
        int panelX = screenW - 170;
        int panelY = screenH - 115;

        // Rate color
        int rateColor;
        String rateLabel;
        if (rate >= 40) {
            rateColor = 0xFFFF3333; // red = farm
            rateLabel = "FARM";
        } else if (rate >= 15) {
            rateColor = 0xFFFF8800; // orange = suspicious
            rateLabel = "SUS";
        } else {
            rateColor = 0xFF44FF44; // green = normal
            rateLabel = "OK";
        }

        gfx.fill(panelX - 4, panelY - 3, panelX + 164, panelY + 42, BG);
        gfx.text(font, "EntityID " + rateLabel, panelX, panelY, rateColor);
        gfx.text(font, String.format("%.1f/s max=%d", rate, maxId), panelX, panelY + 11, GRAY);

        if (flagged > 0) {
            gfx.text(font, flagged + " FLAGS " + scanned + " ent", panelX, panelY + 22, 0xFFFFFF00);
        } else {
            gfx.text(font, scanned + " entities", panelX, panelY + 22, GRAY);
        }

        // Render chunk highlights for density detections
        for (var det : mobId.getDetections()) {
            if (det.type == MobIdBypass.DetectionType.DENSITY) {
                renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    det.centerX, det.centerY, det.centerZ,
                    screenW, screenH,
                    det.label, det.detail, 0xFFFF8800, 0x80FF6600);
            }
        }
    }

    // ==========================================
    // v48: KEEPALIVE LATENCY BYPASS — red/pink highlights
    // ==========================================

    private void renderKeepAlivePanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        KeepAliveLatencyBypass ka = KeepAliveLatencyBypass.getInstance();
        if (!ka.hasDetections()) return;

        var dets = ka.getDetections();
        int panelX = screenW - 180;
        int panelY = 180; // below other right-side panels

        gfx.fill(panelX - 2, panelY - 2, panelX + 170, panelY + 10 + Math.min(dets.size(), 5) * 10, 0xAA220000);
        gfx.text(font, "\u00a7c\u00a7lKEEP-ALIVE " + dets.size() + " RTT:" + String.format("%.0fms", ka.getRollingMeanMs()), panelX, panelY, 0xFFFF3333);

        int i = 0;
        for (var det : dets) {
            if (i >= 5) break;
            String line = det.label + " z=" + String.format("%.1f", det.zScore) + " " + String.format("%.0fms", det.avgRttMs);
            int color = det.highConf ? 0xFFFF4444 : 0xFFCC6666;
            gfx.text(font, line, panelX, panelY + 12 + i * 10, color);

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ,
                screenW, screenH,
                det.label, det.detail, 0xFFFF3333, 0x80CC0000);
            i++;
        }
    }

    // ==========================================
    // v48: BLOCK UPDATE LEAK — green/lime highlights
    // ==========================================

    private void renderBlockUpdatePanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                         Minecraft mc, Camera camera,
                                         double camX, double camY, double camZ,
                                         float yaw, float pitch,
                                         double playerX, double playerZ,
                                         int screenW, int screenH) {
        BlockUpdateLeakBypass bu = BlockUpdateLeakBypass.getInstance();
        if (!bu.hasDetections()) return;

        var dets = bu.getDetections();
        int panelX = screenW - 180;
        int panelY = 250;

        gfx.fill(panelX - 2, panelY - 2, panelX + 170, panelY + 10 + Math.min(dets.size(), 5) * 10, 0xAA002200);
        gfx.text(font, "\u00a7a\u00a7lBLOCK LEAK " + dets.size(), panelX, panelY, 0xFF33FF33);

        int i = 0;
        for (var det : dets) {
            if (i >= 5) break;
            String line = det.label + " " + det.updateCount + "upd s=" + det.score;
            int color = det.highConf ? 0xFF44FF44 : 0xFF66CC66;
            gfx.text(font, line, panelX, panelY + 12 + i * 10, color);

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ,
                screenW, screenH,
                det.label, det.detail, 0xFF33FF33, 0x8000CC00);
            i++;
        }
    }

    // ==========================================
    // v48: GAME TICK BYPASS — yellow/gold highlights
    // ==========================================

    private void renderGameTickPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                      Minecraft mc, Camera camera,
                                      double camX, double camY, double camZ,
                                      float yaw, float pitch,
                                      double playerX, double playerZ,
                                      int screenW, int screenH) {
        GameTickBypass gt = GameTickBypass.getInstance();
        if (!gt.hasDetections()) return;

        var dets = gt.getDetections();
        int panelX = screenW - 180;
        int panelY = 320;

        String tps = String.format("%.1f", gt.getEstimatedTPS());
        gfx.fill(panelX - 2, panelY - 2, panelX + 170, panelY + 10 + Math.min(dets.size(), 5) * 10, 0xAA222200);
        gfx.text(font, "\u00a7e\u00a7lGAME TICK " + dets.size() + " TPS:" + tps, panelX, panelY, 0xFFFFFF33);

        int i = 0;
        for (var det : dets) {
            if (i >= 5) break;
            String line = det.label + " z=" + String.format("%.1f", det.zScore) + " " + String.format("%.0fms", det.avgIntervalMs);
            int color = det.highConf ? 0xFFFFFF44 : 0xFFCCCC66;
            gfx.text(font, line, panelX, panelY + 12 + i * 10, color);

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ,
                screenW, screenH,
                det.label, det.detail, 0xFFFFFF33, 0x80CCCC00);
            i++;
        }
    }

    // ==========================================
    // v48.1: ENTITY ID GAP — magenta/purple highlights
    // ==========================================

    private void renderEntityGapPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        EntityIdGapBypass eg = EntityIdGapBypass.getInstance();
        if (!eg.hasDetections()) return;

        var dets = eg.getDetections();
        int panelX = 4;
        int panelY = screenH / 2 - 80;

        gfx.fill(panelX - 2, panelY - 2, panelX + 170, panelY + 10 + Math.min(dets.size(), 4) * 10, 0xAA220022);
        gfx.text(font, "\u00a7d\u00a7lENTITY GAPS " + dets.size() + " lastID:" + eg.getLastSeenId(), panelX, panelY, 0xFFFF33FF);

        int i = 0;
        for (var det : dets) {
            if (i >= 4) break;
            String line = det.label + " max=" + det.maxGap + " x" + det.gapCount;
            int color = det.highConf ? 0xFFFF44FF : 0xFFCC66CC;
            gfx.text(font, line, panelX, panelY + 12 + i * 10, color);

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ,
                screenW, screenH,
                det.label, det.detail, 0xFFFF33FF, 0x80CC00CC);
            i++;
        }
    }

    // ==========================================
    // v48.1: STATIONARY CHUNK LOAD — bright white/cyan
    // ==========================================

    private void renderStationaryChunkPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                             Minecraft mc, Camera camera,
                                             double camX, double camY, double camZ,
                                             float yaw, float pitch,
                                             double playerX, double playerZ,
                                             int screenW, int screenH) {
        StationaryChunkBypass sc = StationaryChunkBypass.getInstance();
        if (!sc.hasDetections()) return;

        var dets = sc.getDetections();
        int panelX = 4;
        int panelY = screenH / 2 - 20;

        String status = sc.isPlayerStationary() ? "\u00a7aSTATIONARY" : "\u00a77MOVING";
        gfx.fill(panelX - 2, panelY - 2, panelX + 180, panelY + 10 + Math.min(dets.size(), 4) * 10, 0xAA002233);
        gfx.text(font, "\u00a7b\u00a7lPLAYER DETECT " + dets.size() + " " + status, panelX, panelY, 0xFF33FFFF);

        int i = 0;
        for (var det : dets) {
            if (i >= 4) break;
            String line = det.label + " " + det.direction + " " + (int) det.distance + "m " + det.chunkCount + "ch";
            int color = det.highConf ? 0xFF44FFFF : 0xFF66CCCC;
            gfx.text(font, line, panelX, panelY + 12 + i * 10, color);

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ,
                screenW, screenH,
                det.label, det.detail, 0xFF33FFFF, 0x8000CCCC);
            i++;
        }
    }

    // ==========================================
    // v48.1: TABLIST PING — white/gold player names
    // ==========================================

    private void renderTablistPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                     Minecraft mc, Camera camera,
                                     double camX, double camY, double camZ,
                                     float yaw, float pitch,
                                     double playerX, double playerZ,
                                     int screenW, int screenH) {
        TablistBypass tb = TablistBypass.getInstance();
        if (!tb.hasDetections()) return;

        var dets = tb.getDetections();
        int panelX = 4;
        int panelY = screenH / 2 + 40;

        gfx.fill(panelX - 2, panelY - 2, panelX + 190, panelY + 10 + Math.min(dets.size(), 4) * 10, 0xAA332200);
        gfx.text(font, "\u00a76\u00a7lNEARBY PLAYERS " + dets.size() + " tracking:" + tb.getTrackedPlayerCount(), panelX, panelY, 0xFFFFAA00);

        int i = 0;
        for (var det : dets) {
            if (i >= 4) break;
            String line = det.playerName + " " + det.label + " r=" + String.format("%.2f", det.correlation);
            int color = det.highConf ? 0xFFFFCC44 : 0xFFCCAA66;
            gfx.text(font, line, panelX, panelY + 12 + i * 10, color);
            i++;
        }
    }

    // ==========================================
    // v49: PACKET RATE — orange/amber highlights
    // ==========================================

    private void renderPacketRatePanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        PacketRateBypass pr = PacketRateBypass.getInstance();
        if (!pr.hasDetections()) return;

        var dets = pr.getDetections();
        int panelX = screenW - 180;
        int panelY = screenH / 2 - 80;

        gfx.fill(panelX - 2, panelY - 2, panelX + 176, panelY + 10 + Math.min(dets.size(), 4) * 10, 0xAA221100);
        String header = "\u00a76\u00a7lPACKET RATE " + String.format("%.0f/s", pr.getCurrentRate())
            + " base=" + String.format("%.0f", pr.getBaselineRate());
        gfx.text(font, header, panelX, panelY, 0xFFFF8800);

        int i = 0;
        for (var det : dets) {
            if (i >= 4) break;
            String line = det.label + " z=" + String.format("%.1f", det.zScore) + " pk=" + String.format("%.0f", det.peakRate);
            int color = det.highConf ? 0xFFFF9900 : 0xFFCC7700;
            gfx.text(font, line, panelX, panelY + 12 + i * 10, color);

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ,
                screenW, screenH,
                det.label, det.detail, 0xFFFF8800, 0x80CC6600);
            i++;
        }
    }

    // ==========================================
    // v49: CHUNK REMASK — bright blue/teal highlights
    // ==========================================

    private void renderChunkRemaskPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        ChunkRemaskBypass cr = ChunkRemaskBypass.getInstance();
        if (!cr.hasDetections()) return;

        var dets = cr.getDetections();
        int panelX = screenW - 180;
        int panelY = screenH / 2 - 20;

        gfx.fill(panelX - 2, panelY - 2, panelX + 176, panelY + 10 + Math.min(dets.size(), 4) * 10, 0xAA001122);
        String header = "\u00a7b\u00a7lREMASK " + dets.size() + " tracked=" + cr.getTrackedChunks() + " events=" + cr.getRemaskCount();
        gfx.text(font, header, panelX, panelY, 0xFF44DDFF);

        int i = 0;
        for (var det : dets) {
            if (i >= 4) break;
            String line = det.label + " " + det.direction + " x" + det.remaskCount;
            int color = det.highConf ? 0xFF44EEFF : 0xFF2299CC;
            gfx.text(font, line, panelX, panelY + 12 + i * 10, color);

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ,
                screenW, screenH,
                det.label, det.detail, 0xFF44DDFF, 0x802299AA);
            i++;
        }
    }

    // ==========================================
    // v49: SERVER RESPONSE — warm yellow/brown highlights
    // ==========================================

    private void renderServerResponsePanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        ServerResponseBypass sr = ServerResponseBypass.getInstance();
        if (!sr.hasDetections()) return;

        var dets = sr.getDetections();
        int panelX = screenW - 180;
        int panelY = screenH / 2 + 40;

        gfx.fill(panelX - 2, panelY - 2, panelX + 176, panelY + 10 + Math.min(dets.size(), 4) * 10, 0xAA221100);
        String header = "\u00a7e\u00a7lSERVER RTT avg=" + String.format("%.1f", sr.getGlobalMeanMs()) + "ms n=" + sr.getSampleCount();
        gfx.text(font, header, panelX, panelY, 0xFFEECC44);

        int i = 0;
        for (var det : dets) {
            if (i >= 4) break;
            String line = det.label + " rtt=" + String.format("%.1f", det.regionRtt) + "ms z=" + String.format("%.1f", det.zScore);
            int color = det.highConf ? 0xFFEEDD44 : 0xFFBBAA33;
            gfx.text(font, line, panelX, panelY + 12 + i * 10, color);

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerY, det.centerZ,
                screenW, screenH,
                det.label, det.detail, 0xFFEECC44, 0x80AA9922);
            i++;
        }
    }

    // ==========================================
    // v49: NETHER ROOF WORLD ANALYZER — bright green/gold
    // Shows aggregated activity + lootdrop coords
    // ==========================================

    private void renderNetherRoofPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        NetherRoofAnalyzer nra = NetherRoofAnalyzer.getInstance();
        if (!PlayerMod.getInstance().isAnalyzerEnabled()) return;
        if (!nra.hasDetections()) return;

        var dets = nra.getDetections();
        int panelX = screenW / 2 - 100;
        int panelY = 20;

        // Show NETHER ROOF MODE banner if on nether roof
        if (nra.isOnNetherRoof()) {
            String roofBanner = "\u00a7a\u00a7lNETHER ROOF MODE";
            gfx.fill(panelX - 2, panelY - 12, panelX + 200, panelY, 0xCC003300);
            gfx.text(font, roofBanner, panelX, panelY - 10, 0xFF44FF44);
        }

        gfx.fill(panelX - 2, panelY, panelX + 200, panelY + 12 + Math.min(dets.size(), 6) * 10, 0xCC002200);
        String header = "\u00a7a\u00a7lWORLD ANALYZER " + dets.size() + " spots | " +
            nra.getHotspotCount() + " hot | " + nra.getLootDropCount() + " drops";
        gfx.text(font, header, panelX, panelY + 2, 0xFF44FF44);

        int i = 0;
        for (var det : dets) {
            if (i >= 6) break;

            String coordStr;
            if (nra.isOnNetherRoof()) {
                coordStr = "OW:" + det.overworldX + "," + det.overworldZ +
                    " (N:" + det.netherX + "," + det.netherZ + ")";
            } else {
                coordStr = det.overworldX + "," + det.overworldZ;
            }

            String line = det.label + " " + coordStr;
            int color;
            if ("LOOTDROP".equals(det.label)) {
                color = 0xFFFFDD00; // bright gold for lootdrops
            } else if (det.highConf) {
                color = 0xFF44FF44; // bright green for confirmed
            } else {
                color = 0xFF22AA22; // dim green
            }
            gfx.text(font, line, panelX, panelY + 14 + i * 10, color);

            // Project label in world if close enough
            double dist = Math.sqrt(
                Math.pow(det.overworldX - playerX, 2) +
                Math.pow(det.overworldZ - playerZ, 2));
            if (dist < 2000 || nra.isOnNetherRoof()) {
                double projX = nra.isOnNetherRoof() ? det.netherX : det.overworldX;
                double projZ = nra.isOnNetherRoof() ? det.netherZ : det.overworldZ;
                renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    projX, 128, projZ,
                    screenW, screenH,
                    det.label, coordStr,
                    "LOOTDROP".equals(det.label) ? 0xFFFFDD00 : 0xFF44FF44,
                    "LOOTDROP".equals(det.label) ? 0x80CCAA00 : 0x80228822);
            }
            i++;
        }
    }

    // ==========================================
    // v50 SEED SUS CHUNK — Specter-style display
    // ==========================================

    private void renderSeedSusChunkBanner(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                           Minecraft mc, Camera camera,
                                           double camX, double camY, double camZ,
                                           float yaw, float pitch,
                                           double playerX, double playerZ,
                                           int screenW, int screenH) {
        SeedSusChunkBypass ssc = SeedSusChunkBypass.getInstance();
        int totalScanned = ssc.getTotalScanned();
        int susCount = ssc.getSusCount();
        double searchPct = ssc.getSearchPercentage();
        var bestChunk = ssc.getBestSusChunk();

        // === TOP BANNER: "Search here X b — X%" like Specter ===
        if (bestChunk != null) {
            double bestDist = Math.sqrt(
                Math.pow(bestChunk.getBlockX() - playerX, 2) +
                Math.pow(bestChunk.getBlockZ() - playerZ, 2));
            String searchLine = "[SEED SUS CHUNKS] Search here " + (int)bestDist + " b \u2014 " + String.format("%.0f", searchPct) + "%";
            int sw = font.width(searchLine);
            int sx = (screenW - sw) / 2;
            int sy = screenH - 70; // above auto-loop bar

            // Pulsing pink background like Specter
            double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.1);
            int bgAlpha = (int)(0x60 + 0x40 * pulse);
            int bgColor = (bgAlpha << 24) | 0x660033;
            gfx.fill(sx - 6, sy - 2, sx + sw + 6, sy + 12, bgColor);
            gfx.text(font, searchLine, sx, sy, MAGENTA);

            // "Most likely here" label if score is high
            if (bestChunk.score >= 100) {
                String mostLikely = "Most likely here " + (int)bestDist + " b \u2014 100%";
                int mw = font.width(mostLikely);
                gfx.fill((screenW - mw) / 2 - 6, sy - 16, (screenW + mw) / 2 + 6, sy - 4, 0xAA440022);
                gfx.text(font, mostLikely, (screenW - mw) / 2, sy - 14, 0xFFFF66AA);
            }
        }

        // === FLY INSTRUCTION: "X% searched, fly North" ===
        String flyInstr = ssc.getFlyInstruction();
        String arrow = ssc.getDirectionArrow();
        String flyLine = String.format("%.0f", searchPct) + "% searched, " + flyInstr + " " + arrow;
        int fw = font.width(flyLine);
        int fy = screenH - 82;
        gfx.fill((screenW - fw) / 2 - 4, fy - 1, (screenW + fw) / 2 + 4, fy + 11, 0x88220044);
        gfx.text(font, flyLine, (screenW - fw) / 2, fy, PURPLE);

        // === BOTTOM LEFT: Sus chunk list panel ===
        if (susCount > 0) {
            var topChunks = ssc.getTopSusChunks(5);
            int panelX = 4;
            int panelY = screenH - 140;

            String header = "\u00a7d[SEED SUS CHUNKS] " + susCount + " sus / " + totalScanned + " scanned";
            gfx.fill(panelX - 2, panelY - 2, panelX + font.width("[SEED SUS CHUNKS] " + susCount + " sus / " + totalScanned + " scanned") + 6, panelY + 12 + topChunks.size() * 11, 0x88220033);
            gfx.text(font, header, panelX, panelY, MAGENTA);

            int ci = 0;
            for (var chunk : topChunks) {
                String label = chunk.getLabel();
                String line = label + " X:" + chunk.getBlockX() + " Z:" + chunk.getBlockZ()
                    + " (" + String.format("%.0f", chunk.score) + "pts " + chunk.topBlock + "x" + chunk.topBlockCount + ")";

                int color;
                if (chunk.score >= 100) color = RED;
                else if (chunk.score >= 50) color = ORANGE;
                else color = YELLOW;

                gfx.text(font, line, panelX + 2, panelY + 13 + ci * 11, color);

                // Project label in world
                double chunkDist = Math.sqrt(
                    Math.pow(chunk.getBlockX() - playerX, 2) +
                    Math.pow(chunk.getBlockZ() - playerZ, 2));
                if (chunkDist < 3000) {
                    renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                        chunk.getBlockX(), 128, chunk.getBlockZ(),
                        screenW, screenH,
                        label, "X:" + chunk.getBlockX() + " Z:" + chunk.getBlockZ(),
                        chunk.score >= 100 ? RED : MAGENTA,
                        chunk.score >= 100 ? 0x80AA0000 : 0x80660033);
                }

                ci++;
            }
        }
    }
}
