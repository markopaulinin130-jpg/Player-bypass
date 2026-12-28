package com.playermod.render;

import com.playermod.PlayerMod;
import com.playermod.scanner.ActivityScore;
import com.playermod.scanner.AmethystBypass;
import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BaseFinder.BypassState;
import com.playermod.scanner.BlockESP;
import com.playermod.scanner.HeightmapBypass;
import com.playermod.scanner.LightBypass;
import com.playermod.scanner.MobIdBypass;
import com.playermod.scanner.TallGrassBypass;
import com.playermod.scanner.SusChunkFinder;
import com.playermod.scanner.SusChunkFinder.SusLocation;
import com.playermod.scanner.SusChunkFinder.SusType;
import com.playermod.scanner.SusChunkFinder.MobIndicator;
import com.playermod.scanner.SusChunkFinder.MobType;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v29.0 — Dual mode: Player Bypass + SusChunk Finder + Block ESP + Beams
 *
 * M key toggles between PLAYER mode and SUSCHUNK mode.
 * SUSCHUNK mode shows:
 * - Scan progress
 * - Best unraided base candidate with arrows
 * - Confidence % and block types found
 * - UNRAIDED / RAIDED / STRUCTURE labels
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
    private static final int BEAM_WEAK   = 0x44AACCFF;
    private static final int BEAM_STRONG = 0x77AAFFCC;
    private static final int BEAM_PIN    = 0x9955FF55;
    private static final int BEAM_SUS    = 0x77FFAA00;
    private static final int BEAM_UNRAID = 0x9900FF88;

    private final BaseFinder finder = BaseFinder.getInstance();
    private final SusChunkFinder susFinder = SusChunkFinder.getInstance();
    private final LightBypass lightBypass = LightBypass.getInstance();
    private final BlockESP blockESP = BlockESP.getInstance();
    private final MobIdBypass mobIdBypass = MobIdBypass.getInstance();
    private final TallGrassBypass tallGrassBypass = TallGrassBypass.getInstance();
    private long frameCount = 0;

    // Mode toggle
    private boolean susMode = false;
    public boolean isSusMode() { return susMode; }
    public void toggleSusMode() { susMode = !susMode; }
    public void setSusMode(boolean v) { susMode = v; }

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

        if (susMode) {
            renderSusMode(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                playerX, playerZ, screenW, screenH);
        } else {
            renderPlayerMode(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                playerX, playerZ, screenW, screenH);
        }

        // Mode indicator — top right
        String mode = susMode ? "SUS" : "PLR";
        int modeColor = susMode ? ORANGE : CYAN;
        int mw = font.width(mode);
        gfx.fill(screenW - mw - 8, 2, screenW - 2, 14, BG);
        gfx.text(font, mode, screenW - mw - 5, 4, modeColor);

        // ===== LIGHT BYPASS — always active, both modes =====
        renderLightBypass(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // ===== MOB ID BYPASS — right side panel =====
        renderMobIdPanel(gfx, font, screenW, screenH);

        // ===== TALL GRASS BYPASS — below mob ID =====
        renderTallGrassPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // ===== AMETHYST BYPASS — below tall grass =====
        renderAmethystPanel(gfx, font, screenW, screenH);

        // ===== HEIGHTMAP BYPASS — below amethyst =====
        renderHeightmapPanel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            playerX, playerZ, screenW, screenH);

        // ===== ACTIVITY SCORE — top center =====
        renderActivityScore(gfx, font, screenW, screenH);

        // Block ESP rendering (always, when active)
        if (blockESP.isActive()) {
            renderBlockESP(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch, screenW, screenH);
        }

        // RTP timer — bottom left
        int rtpSecs = finder.getRtpElapsedSecs();
        if (rtpSecs > 0) {
            int mins = rtpSecs / 60;
            int secs = rtpSecs % 60;
            String timer = mins > 0 ? mins + "m" + String.format("%02d", secs) + "s" : rtpSecs + "s";
            int tw = font.width(timer);
            gfx.fill(2, screenH - 14, tw + 8, screenH - 2, BG);
            gfx.text(font, timer, 5, screenH - 12, GRAY);
        }
    }

    // ==========================================
    // SUS CHUNK MODE
    // ==========================================

    private void renderSusMode(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                Minecraft mc, Camera camera,
                                double camX, double camY, double camZ,
                                float yaw, float pitch,
                                double playerX, double playerZ,
                                int screenW, int screenH) {

        susFinder.tick(); // Drive scan processing

        if (susFinder.isScanning()) {
            // Scan in progress
            int pct = susFinder.getScanPercent();
            String msg = "SCANNING " + pct + "%";
            int w = font.width(msg);
            int x = screenW / 2 - w / 2;
            gfx.fill(x - 4, 20, x + w + 4, 32, BG);
            gfx.text(font, msg, x, 22, ORANGE);

            // Progress bar
            int barW = 80;
            int barX = screenW / 2 - barW / 2;
            gfx.fill(barX, 34, barX + barW, 38, 0x44FFFFFF);
            int filled = (int) (barW * pct / 100.0);
            gfx.fill(barX, 34, barX + filled, 38, 0xAAFFAA00);

        } else if (susFinder.isScanComplete()) {
            // Show results
            SusLocation best = susFinder.getBestUnraided();

            if (best == null) {
                // Nothing found
                String msg = "CLEAN — no bases";
                int w = font.width(msg);
                gfx.fill(screenW / 2 - w / 2 - 4, 20, screenW / 2 + w / 2 + 4, 32, BG);
                gfx.text(font, msg, screenW / 2 - w / 2, 22, GRAY);
            } else {
                // Show best candidate
                double dist = susFinder.getDistanceTo(playerX, playerZ, best);
                int conf = best.unraidedConfidence;

                // BASE LOCATION label — show coords prominently
                int labelColor = 0xFFFF4444; // red
                String info1 = "\u2620 BASE X:" + (int)best.centerX + " Z:" + (int)best.centerZ;
                String info2 = (int) dist + "m  " + conf + "%";

                // Show which mobs detected
                if (best.nearbyMobs != null && !best.nearbyMobs.isEmpty()) {
                    int pillagers = 0, traders = 0, llamas = 0, golems = 0;
                    for (MobIndicator m : best.nearbyMobs) {
                        if (m.type == MobType.PILLAGER || m.type == MobType.VINDICATOR || m.type == MobType.EVOKER || m.type == MobType.RAVAGER) pillagers++;
                        else if (m.type == MobType.WANDERING_TRADER) traders++;
                        else if (m.type == MobType.TRADER_LLAMA) llamas++;
                        else if (m.type == MobType.IRON_GOLEM) golems++;
                    }
                    if (pillagers > 0) info2 += "  " + pillagers + "\u2694pill";
                    if (traders > 0) info2 += "  " + traders + "\u263Ctrader";
                    if (llamas > 0) info2 += "  " + llamas + "\u2655llama";
                    if (golems > 0) info2 += "  " + golems + "\u2694golem";
                }

                // Projected label toward target
                int beamC = best.type == SusType.UNRAIDED_BASE ? BEAM_UNRAID : BEAM_SUS;
                renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    best.centerX, 64, best.centerZ, screenW, screenH,
                    info1, info2, labelColor, beamC);

                // Floor arrows
                renderSusFloorArrows(gfx, mc, playerX, playerZ, yaw, screenW, screenH,
                    best, labelColor);

                // Bottom status — base coords + mob summary
                String bottomInfo = "BASE: X:" + (int)best.centerX + " Z:" + (int)best.centerZ;
                bottomInfo += "  (" + best.nearbyMobs.size() + " mobs nearby)";
                int bw = font.width(bottomInfo);
                gfx.fill(screenW / 2 - bw / 2 - 4, screenH - 30, screenW / 2 + bw / 2 + 4, screenH - 16, BG);
                gfx.text(font, bottomInfo, screenW / 2 - bw / 2, screenH - 28, GRAY);

                // If close, show DIG DOWN
                if (dist < 32) {
                    double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.1);
                    int bgAlpha = (int)(0xAA * pulse);
                    String dig = "\u2193\u2193\u2193 DIG DOWN \u2193\u2193\u2193";
                    int dw = font.width(dig);
                    gfx.fill(screenW / 2 - dw / 2 - 6, screenH - 48, screenW / 2 + dw / 2 + 6, screenH - 32,
                        (bgAlpha << 24) | 0x004400);
                    gfx.text(font, dig, screenW / 2 - dw / 2, screenH - 44, GREEN);
                }
            }

            // Show result counts — top left
            var allLocs = susFinder.getSusLocations();
            int total = allLocs.size();
            int raidedCount = 0;
            int goodCount = 0;
            for (var loc : allLocs) {
                if (loc.type == SusType.LIKELY_RAIDED) raidedCount++;
                else if (loc.type == SusType.UNRAIDED_BASE || loc.type == SusType.HIDDEN_BASE) goodCount++;
            }
            // Count mob indicators and chunk loads separately
            int mobCount = 0, chunkLoadCount = 0;
            for (var loc : allLocs) {
                if (loc.type == SusType.MOB_INDICATOR) mobCount++;
                else if (loc.type == SusType.CHUNK_LOAD) chunkLoadCount++;
            }

            if (total > 0 || susFinder.getMobIndicatorCount() > 0) {
                int y = 2;

                // Show base locations found
                int totalMobs = susFinder.getMobIndicatorCount();
                if (totalMobs > 0) {
                    String mobMsg = "\u2620 " + totalMobs + " mobs = BASE NEARBY";
                    gfx.fill(2, y, font.width(mobMsg) + 8, y + 12, 0xAA440000);
                    gfx.text(font, mobMsg, 5, y + 2, 0xFFFF4444);
                    y += 14;
                }

                // Show each base location with coords
                int locIdx = 0;
                for (var loc : allLocs) {
                    if (locIdx >= 5) break; // max 5
                    String locMsg = "#" + (locIdx + 1) + " X:" + (int)loc.centerX + " Z:" + (int)loc.centerZ
                        + "  " + loc.unraidedConfidence + "%"
                        + "  (" + loc.nearbyMobs.size() + " mobs)";
                    gfx.fill(2, y, font.width(locMsg) + 8, y + 12, BG);
                    gfx.text(font, locMsg, 5, y + 2, locIdx == 0 ? GREEN : YELLOW);
                    y += 14;
                    locIdx++;
                }
            }

            // ===== CHUNK HIGHLIGHT + TARGET CIRCLE =====
            if (susFinder.getBestUnraided() != null) {
                SusLocation bestLoc = susFinder.getBestUnraided();
                // Target circle around best location
                renderTargetCircle(gfx, mc, camera, camX, camY, camZ, yaw, pitch,
                    bestLoc.centerX, bestLoc.centerZ, screenW, screenH,
                    bestLoc.type == SusType.UNRAIDED_BASE ? 0x88FF55FF : 0x88FFAA00);
            }
            // Render beams toward each base location (not individual mobs)
            for (var loc : susFinder.getSusLocations()) {
                String baseLabel = "\u2620 BASE X:" + (int)loc.centerX + " Z:" + (int)loc.centerZ;
                double locDist = susFinder.getDistanceTo(playerX, playerZ, loc);
                String baseDist = (int) locDist + "m  " + loc.nearbyMobs.size() + " mobs";
                renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    loc.centerX, 64, loc.centerZ, screenW, screenH,
                    baseLabel, baseDist, 0xFFFF4444, 0x77FF4444);
            }

            // Highlight all sus chunk areas
            for (var loc : susFinder.getSusLocations()) {
                if (loc.type == SusType.LIKELY_RAIDED || loc.type == SusType.STRUCTURE) continue;
                int highlightColor;
                switch (loc.type) {
                    case MOB_INDICATOR: highlightColor = 0x44FF4444; break;  // red
                    case CHUNK_LOAD: highlightColor = 0x4444FFFF; break;     // cyan
                    case UNRAIDED_BASE: highlightColor = 0x33FF55FF; break;  // pink
                    case HIDDEN_BASE: highlightColor = 0x338800FF; break;    // purple
                    case POSSIBLE_BASE: highlightColor = 0x33FFAA00; break;  // orange
                    default: highlightColor = 0x2200AAFF; break;             // blue
                }
                renderChunkHighlight(gfx, mc, camera, camX, camY, camZ, yaw, pitch,
                    loc.centerX, loc.centerZ, loc.chunkCount, screenW, screenH, highlightColor);
            }

            // Auto-RTP loop indicator
            PlayerMod pm = PlayerMod.getInstance();
            if (pm != null && pm.isSusAutoLoop()) {
                int y2 = screenH - 46;
                long elapsed = pm.getSusAutoLoopElapsedSecs();
                int mins = (int)(elapsed / 60);
                int secs = (int)(elapsed % 60);
                String loopMsg = "\u00a76AUTO-LOOP #" + pm.getSusAutoLoopRtpCount();
                if (mins > 0) loopMsg += " " + mins + "m" + String.format("%02d", secs) + "s";
                else loopMsg += " " + secs + "s";

                // Flashing animation
                double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.15);
                int loopColor = pulse > 0.5 ? ORANGE : YELLOW;

                String plain = "AUTO-LOOP #" + pm.getSusAutoLoopRtpCount();
                if (mins > 0) plain += " " + mins + "m" + String.format("%02d", secs) + "s";
                else plain += " " + secs + "s";
                int lw = font.width(plain);
                gfx.fill(screenW / 2 - lw / 2 - 4, y2, screenW / 2 + lw / 2 + 4, y2 + 12, 0xAA442200);
                gfx.text(font, plain, screenW / 2 - lw / 2, y2 + 2, loopColor);
            } else if (pm != null && pm.isSusAutoLoopFoundBase()) {
                int y2 = screenH - 46;
                String found = "BASE FOUND! Check coords above";
                int fw2 = font.width(found);
                double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.2);
                gfx.fill(screenW / 2 - fw2 / 2 - 4, y2, screenW / 2 + fw2 / 2 + 4, y2 + 12, 0xAA004400);
                gfx.text(font, found, screenW / 2 - fw2 / 2, y2 + 2, pulse > 0.5 ? GREEN : YELLOW);
            }
        }
    }

    // ==========================================
    // PLAYER MODE (unchanged from v23)
    // ==========================================

    private void renderPlayerMode(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                   Minecraft mc, Camera camera,
                                   double camX, double camY, double camZ,
                                   float yaw, float pitch,
                                   double playerX, double playerZ,
                                   int screenW, int screenH) {
        BypassState state = finder.getBypassState();

        // Show FREECAM indicator when ghost freecam is detected
        if (finder.isFreecamActive()) {
            String fcMsg = "\u00a7bFREECAM SCAN";
            int fcW = font.width("FREECAM SCAN");
            gfx.fill(screenW / 2 - fcW / 2 - 4, 2, screenW / 2 + fcW / 2 + 4, 14, 0xAA0088FF);
            gfx.text(font, "FREECAM SCAN", screenW / 2 - fcW / 2, 4, CYAN);
        }

        switch (state) {
            case SCANNING:
                renderScanningIndicator(gfx, font, screenW);
                break;

            case NOTHING:
                if (finder.getNothingDisplayTicks() > 0) {
                    renderNothingIndicator(gfx, font, screenW);
                }
                break;

            case BYPASS_DETECTED:
                renderBypassDetected(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                renderFloorArrows(gfx, mc, playerX, playerZ, yaw, screenW, screenH, YELLOW, 0xFFFFCC00);
                break;

            case NARROWING:
                renderNarrowing(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                renderFloorArrows(gfx, mc, playerX, playerZ, yaw, screenW, screenH, CYAN, 0xFF00CCCC);
                break;

            case PINPOINTED:
                renderPinpointed(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                    playerX, playerZ, screenW, screenH);
                renderFloorArrows(gfx, mc, playerX, playerZ, yaw, screenW, screenH, GREEN, 0xFF00CC00);
                break;
        }

        // "fly lower" indicator
        if (state == BypassState.BYPASS_DETECTED || state == BypassState.NARROWING || state == BypassState.PINPOINTED) {
            if (mc.player.getY() > 90) {
                String flyMsg = "\u2193 " + (int)(mc.player.getY() - 64) + "m  fly lower";
                int fw = font.width(flyMsg);
                gfx.fill(screenW / 2 - fw / 2 - 4, 2, screenW / 2 + fw / 2 + 4, 16, BG);
                gfx.text(font, flyMsg, screenW / 2 - fw / 2, 4, CYAN);
            }
        }
    }

    // ===== SCANNING =====
    private void renderScanningIndicator(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font, int screenW) {
        boolean landing = finder.isLandingMode();
        boolean spawnTracking = finder.isSpawnRateTracking();

        if (landing) {
            int secsLeft = finder.getLandingSecsLeft();
            String msg = secsLeft + "s";
            int w = font.width(msg);
            int x = screenW / 2 - w / 2;
            gfx.fill(x - 4, 22, x + w + 4, 34, BG);
            gfx.text(font, msg, x, 24, GRAY);
        } else if (spawnTracking) {
            int secsLeft = finder.getSpawnTrackSecsLeft();
            int newSpawns = finder.getNewSpawnsTotal();
            String msg = secsLeft + "s +" + newSpawns;
            int w = font.width(msg);
            int x = screenW / 2 - w / 2;
            gfx.fill(x - 4, 22, x + w + 4, 34, BG);
            gfx.text(font, msg, x, 24, CYAN);
        }

        if (finder.isAutoRtpEnabled()) {
            String artp = "#" + finder.getAutoRtpCount();
            int aw = font.width(artp);
            int yOff = (landing || spawnTracking) ? 36 : 22;
            gfx.fill(screenW / 2 - aw / 2 - 3, yOff, screenW / 2 + aw / 2 + 3, yOff + 12, BG);
            gfx.text(font, artp, screenW / 2 - aw / 2, yOff + 2, GREEN);
        }
    }

    // ===== NOTHING =====
    private void renderNothingIndicator(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font, int screenW) {
        if (finder.isAutoRtpEnabled()) {
            String artp = "#" + finder.getAutoRtpCount();
            int aw = font.width(artp);
            gfx.fill(screenW / 2 - aw / 2 - 3, 22, screenW / 2 + aw / 2 + 3, 34, BG);
            gfx.text(font, artp, screenW / 2 - aw / 2, 24, CYAN);
        }
    }

    // ===== BYPASS DETECTED =====
    private void renderBypassDetected(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double playerX, double playerZ,
                                       int screenW, int screenH) {
        double targetX = finder.getBypassCentroidX();
        double targetZ = finder.getBypassCentroidZ();
        int conf = finder.getBypassConfidence();
        int dist = (int) finder.getDistanceTo(playerX, playerZ);

        String ageStr = "";
        int signCount = 0;
        for (BaseFinder.FindRecord find : finder.getFinds()) {
            if (find.signCount > signCount) {
                signCount = find.signCount;
                if (find.maxAgeSeconds > 60) {
                    ageStr = "  " + (int)(find.maxAgeSeconds / 60) + "min old";
                } else {
                    ageStr = "  " + (int)find.maxAgeSeconds + "s old";
                }
            }
        }

        String typeLabel = "PLAYER";
        int labelColor = YELLOW;
        if (finder.isPlayerMoving()) {
            typeLabel = "PLAYER MOVING";
            labelColor = GREEN;
        } else if (finder.isRtpMemoryMatch()) {
            labelColor = GREEN;
        }
        int methods = finder.getMethodsTriggered();
        String methodStr = methods > 1 ? " [" + methods + "M]" : "";
        String label1 = typeLabel + " " + conf + "%" + methodStr;
        String label2 = dist + "m  " + signCount + " signs" + ageStr;

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, labelColor, BEAM_WEAK);

        String extra = "";
        if (finder.isRtpMemoryMatch()) extra = " [SEEN x" + (finder.getRtpMemoryMatchCount() + 1) + "]";
        if (finder.hasChunkTimingHit()) extra += " \u26a1FAST";
        if (finder.hasMiningHit()) extra += " \u26cfMINE" + finder.getMiningHotCount();
        if (finder.hasSoundHit()) extra += " \u266bSND";
        if (finder.hasChunkPacketHit()) extra += " \u25a3PKT" + finder.getChunkPacketHotCount();
        if (finder.getMobDesertCount() > 0) extra += " \u25cb" + finder.getMobDesertCount() + "empty";
        if (finder.getAnimalHotCount() > 0) extra += " \u2764" + finder.getAnimalHotCount() + "anim";
        if (finder.getMethodFusionCount() > 0) extra += " \u2605MULTI";
        String spread = "Fly toward arrows  (" + (int) finder.getBypassSpreadRadius() + "m spread)" + extra;
        int sw = font.width(spread);
        gfx.fill(screenW / 2 - sw / 2 - 4, screenH - 30, screenW / 2 + sw / 2 + 4, screenH - 16, BG);
        gfx.text(font, spread, screenW / 2 - sw / 2, screenH - 28, finder.isRtpMemoryMatch() ? GREEN : GRAY);
    }

    // ===== NARROWING =====
    private void renderNarrowing(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                  Minecraft mc, Camera camera,
                                  double camX, double camY, double camZ,
                                  float yaw, float pitch,
                                  double playerX, double playerZ,
                                  int screenW, int screenH) {
        double targetX = finder.getBypassCentroidX();
        double targetZ = finder.getBypassCentroidZ();
        int conf = finder.getBypassConfidence();
        int dist = (int) finder.getDistanceTo(playerX, playerZ);

        String typeLabel = finder.isPlayerMoving() ? "PLAYER MOVING" : "PLAYER";
        int lc = finder.isPlayerMoving() ? GREEN : CYAN;
        int methods = finder.getMethodsTriggered();
        String methodStr = methods > 1 ? " [" + methods + "M]" : "";
        String label1 = typeLabel + " " + conf + "%" + methodStr;
        String label2 = dist + "m  narrowing";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, lc, BEAM_STRONG);

        int spreadVal = (int) finder.getBypassSpreadRadius();
        String extra2 = "";
        if (finder.isRtpMemoryMatch()) extra2 = " [SEEN x" + (finder.getRtpMemoryMatchCount() + 1) + "]";
        if (finder.isPlayerMoving()) extra2 += " MOVING";
        String info = "Narrowing...  " + spreadVal + "m spread" + extra2;
        int iw = font.width(info);
        gfx.fill(screenW / 2 - iw / 2 - 4, screenH - 30, screenW / 2 + iw / 2 + 4, screenH - 16, BG);
        gfx.text(font, info, screenW / 2 - iw / 2, screenH - 28, finder.isPlayerMoving() ? GREEN : YELLOW);
    }

    // ===== PINPOINTED =====
    private void renderPinpointed(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                   Minecraft mc, Camera camera,
                                   double camX, double camY, double camZ,
                                   float yaw, float pitch,
                                   double playerX, double playerZ,
                                   int screenW, int screenH) {
        double targetX = finder.getBypassCentroidX();
        double targetZ = finder.getBypassCentroidZ();
        int conf = finder.getBypassConfidence();
        int dist = (int) finder.getDistanceTo(playerX, playerZ);

        String typeLabel = finder.isPlayerMoving() ? "PLAYER MOVING" : "PLAYER";
        int methods = finder.getMethodsTriggered();
        String methodStr = methods > 1 ? " [" + methods + "M]" : "";
        String label1 = typeLabel + " " + conf + "%" + methodStr;
        String label2 = dist + "m  \u279c DIG DOWN";
        if (finder.isCentroidLocked()) label2 += "  \u25c9";

        renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, 64, targetZ, screenW, screenH,
            label1, label2, GREEN, BEAM_PIN);

        double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.1);
        int bgAlpha = (int)(0xAA * pulse);
        String below = "\u2193\u2193\u2193 DIG DOWN \u2193\u2193\u2193";
        if (finder.isRtpMemoryMatch()) below = "\u2193\u2193\u2193 PLAYER BELOW x" + (finder.getRtpMemoryMatchCount() + 1) + " \u2193\u2193\u2193";
        int bw = font.width(below);
        gfx.fill(screenW / 2 - bw / 2 - 6, screenH - 32, screenW / 2 + bw / 2 + 6, screenH - 14,
            (bgAlpha << 24) | 0x004400);
        gfx.text(font, below, screenW / 2 - bw / 2, screenH - 28, GREEN);
    }

    // ===== SUS FLOOR ARROWS =====
    private void renderSusFloorArrows(GuiGraphicsExtractor gfx, Minecraft mc,
                                       double playerX, double playerZ,
                                       float playerYaw, int screenW, int screenH,
                                       SusLocation target, int color) {
        double dist = susFinder.getDistanceTo(playerX, playerZ, target);
        if (dist < 5) return;

        double dx = target.centerX - playerX;
        double dz = target.centerZ - playerZ;

        double worldAngle = Math.toDegrees(Math.atan2(-dx, dz));
        double relativeAngle = worldAngle - playerYaw;
        while (relativeAngle > 180) relativeAngle -= 360;
        while (relativeAngle < -180) relativeAngle += 360;

        double animPhase = (frameCount % 40) / 40.0;
        int floorY = screenH - 52;
        int centerX = screenW / 2;

        var font = mc.font;

        if (Math.abs(relativeAngle) <= 100) {
            double screenOffset = (relativeAngle / 90.0) * (screenW / 3.0);
            int arrowX = centerX + (int) screenOffset;
            arrowX = Math.max(30, Math.min(arrowX, screenW - 30));

            for (int i = 0; i < 5; i++) {
                double t = (i + animPhase) / 5.0;
                int chevY = floorY - (int)(t * 28);
                double fade = 1.0 - (i * 0.18);
                int alpha = (int)(200 * fade);
                if (alpha < 40) alpha = 40;
                int chevColor = (alpha << 24) | (color & 0x00FFFFFF);
                int halfW = 8 - i;
                if (halfW < 3) halfW = 3;

                gfx.fill(arrowX - halfW, chevY + 3, arrowX - 1, chevY + 5, chevColor);
                gfx.fill(arrowX + 1, chevY + 3, arrowX + halfW, chevY + 5, chevColor);
                gfx.fill(arrowX - 1, chevY, arrowX + 1, chevY + 3, chevColor);
            }

            String distTxt = (int) dist + "m";
            int tw = font.width(distTxt);
            gfx.text(font, distTxt, arrowX - tw / 2, floorY + 4, (0xCC << 24) | (color & 0x00FFFFFF));

        } else {
            String turnMsg;
            if (relativeAngle > 0) {
                turnMsg = "\u00ab\u00ab TURN LEFT  " + (int) dist + "m";
            } else {
                turnMsg = "TURN RIGHT \u00bb\u00bb  " + (int) dist + "m";
            }
            int tw = font.width(turnMsg);
            gfx.fill(centerX - tw / 2 - 4, floorY - 2, centerX + tw / 2 + 4, floorY + 12, BG);
            gfx.text(font, turnMsg, centerX - tw / 2, floorY, ORANGE);
        }
    }

    // ===== PLAYER MODE FLOOR ARROWS =====
    private void renderFloorArrows(GuiGraphicsExtractor gfx, Minecraft mc,
                                    double playerX, double playerZ,
                                    float playerYaw, int screenW, int screenH,
                                    int color, int dimColor) {
        double dist = finder.getDistanceTo(playerX, playerZ);
        if (dist < 5) return;

        double dx = finder.getBypassCentroidX() - playerX;
        double dz = finder.getBypassCentroidZ() - playerZ;

        double worldAngle = Math.toDegrees(Math.atan2(-dx, dz));
        double relativeAngle = worldAngle - playerYaw;
        while (relativeAngle > 180) relativeAngle -= 360;
        while (relativeAngle < -180) relativeAngle += 360;

        double animPhase = (frameCount % 40) / 40.0;
        int floorY = screenH - 52;
        int centerX = screenW / 2;

        if (Math.abs(relativeAngle) <= 100) {
            double screenOffset = (relativeAngle / 90.0) * (screenW / 3.0);
            int arrowX = centerX + (int) screenOffset;
            arrowX = Math.max(30, Math.min(arrowX, screenW - 30));

            for (int i = 0; i < 5; i++) {
                double t = (i + animPhase) / 5.0;
                int chevY = floorY - (int)(t * 28);
                double fade = 1.0 - (i * 0.18);
                int alpha = (int)(200 * fade);
                if (alpha < 40) alpha = 40;
                int chevColor = (alpha << 24) | (color & 0x00FFFFFF);
                int halfW = 8 - i;
                if (halfW < 3) halfW = 3;

                gfx.fill(arrowX - halfW, chevY + 3, arrowX - 1, chevY + 5, chevColor);
                gfx.fill(arrowX + 1, chevY + 3, arrowX + halfW, chevY + 5, chevColor);
                gfx.fill(arrowX - 1, chevY, arrowX + 1, chevY + 3, chevColor);
            }

            var font = mc.font;
            String distTxt = (int) dist + "m";
            int tw = font.width(distTxt);
            gfx.text(font, distTxt, arrowX - tw / 2, floorY + 4, (0xCC << 24) | (color & 0x00FFFFFF));

        } else {
            var font = mc.font;
            String turnMsg;
            if (relativeAngle > 0) {
                turnMsg = "\u00ab\u00ab TURN LEFT  " + (int) dist + "m";
            } else {
                turnMsg = "TURN RIGHT \u00bb\u00bb  " + (int) dist + "m";
            }
            int tw = font.width(turnMsg);
            gfx.fill(centerX - tw / 2 - 4, floorY - 2, centerX + tw / 2 + 4, floorY + 12, BG);
            gfx.text(font, turnMsg, centerX - tw / 2, floorY, ORANGE);
        }
    }

    // ===== LIGHT BYPASS RENDERING =====
    private static final int LIGHT_COLOR = 0xFFFF00FF; // magenta
    private static final int LIGHT_BEAM  = 0x99FF00FF;

    private void renderLightBypass(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                    Minecraft mc, Camera camera,
                                    double camX, double camY, double camZ,
                                    float yaw, float pitch,
                                    double playerX, double playerZ,
                                    int screenW, int screenH) {

        if (!lightBypass.hasDetections()) return;

        var detections = lightBypass.getDetections();

        // Top-right light bypass counter (below mode indicator)
        String lightLabel = "\u2600LIGHT " + lightBypass.getTotalFlagged() + "/" + lightBypass.getTotalAnalyzed();
        int lw = font.width(lightLabel);
        int ly = 16;
        // If Block ESP is active, shift down
        if (blockESP.isActive()) ly = 30;
        gfx.fill(screenW - lw - 8, ly, screenW - 2, ly + 12, 0xAA440044);
        gfx.text(font, lightLabel, screenW - lw - 5, ly + 2, LIGHT_COLOR);

        // Render each light detection as beam + label
        int rendered = 0;
        for (var det : detections) {
            if (rendered >= 10) break;

            double dist = lightBypass.getDistanceTo(playerX, playerZ, det);
            String line1 = "\u2620 LIGHT BASE X:" + det.centerX + " Z:" + det.centerZ;
            String line2 = (int) dist + "m  " + det.flaggedSections + " sections";

            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, 64, det.centerZ, screenW, screenH,
                line1, line2, LIGHT_COLOR, LIGHT_BEAM);

            // Target circle around light detection
            renderTargetCircle(gfx, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerZ, screenW, screenH, 0x88FF00FF);

            // Chunk highlight
            renderChunkHighlight(gfx, mc, camera, camX, camY, camZ, yaw, pitch,
                det.centerX, det.centerZ, 1, screenW, screenH, 0x44FF00FF);

            rendered++;
        }

        // Best light detection — show prominently at bottom
        var best = lightBypass.getBestDetection();
        if (best != null) {
            double bestDist = lightBypass.getDistanceTo(playerX, playerZ, best);
            String bottomMsg = "\u2600 LIGHT BASE: X:" + best.centerX + " Z:" + best.centerZ
                + "  " + (int) bestDist + "m  (" + best.flaggedSections + " sections)";
            int bmw = font.width(bottomMsg);
            int by = screenH - 44;
            gfx.fill(screenW / 2 - bmw / 2 - 4, by, screenW / 2 + bmw / 2 + 4, by + 12, 0xAA440044);
            gfx.text(font, bottomMsg, screenW / 2 - bmw / 2, by + 2, LIGHT_COLOR);

            // Floor arrows toward light base
            renderSusFloorArrowsToPoint(gfx, mc, playerX, playerZ, yaw, screenW, screenH,
                best.centerX, best.centerZ, LIGHT_COLOR);
        }
    }

    // Helper — floor arrows to arbitrary point
    private void renderSusFloorArrowsToPoint(GuiGraphicsExtractor gfx, Minecraft mc,
                                              double playerX, double playerZ,
                                              float playerYaw, int screenW, int screenH,
                                              double targetX, double targetZ, int color) {
        double dx = targetX - playerX;
        double dz = targetZ - playerZ;
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < 5) return;

        double worldAngle = Math.toDegrees(Math.atan2(-dx, dz));
        double relativeAngle = worldAngle - playerYaw;
        while (relativeAngle > 180) relativeAngle -= 360;
        while (relativeAngle < -180) relativeAngle += 360;

        double animPhase = (frameCount % 40) / 40.0;
        int floorY = screenH - 60; // higher up to not overlap other arrows
        int centerX = screenW / 2;
        var font = mc.font;

        if (Math.abs(relativeAngle) <= 100) {
            double screenOffset = (relativeAngle / 90.0) * (screenW / 3.0);
            int arrowX = centerX + (int) screenOffset;
            arrowX = Math.max(30, Math.min(arrowX, screenW - 30));

            for (int i = 0; i < 5; i++) {
                double t = (i + animPhase) / 5.0;
                int chevY = floorY - (int)(t * 28);
                double fade = 1.0 - (i * 0.18);
                int alpha = (int)(200 * fade);
                if (alpha < 40) alpha = 40;
                int chevColor = (alpha << 24) | (color & 0x00FFFFFF);
                int halfW = 8 - i;
                if (halfW < 3) halfW = 3;
                gfx.fill(arrowX - halfW, chevY + 3, arrowX - 1, chevY + 5, chevColor);
                gfx.fill(arrowX + 1, chevY + 3, arrowX + halfW, chevY + 5, chevColor);
                gfx.fill(arrowX - 1, chevY, arrowX + 1, chevY + 3, chevColor);
            }

            String distTxt = (int) dist + "m";
            int tw = font.width(distTxt);
            gfx.text(font, distTxt, arrowX - tw / 2, floorY + 4, (0xCC << 24) | (color & 0x00FFFFFF));
        }
    }

    // ===== PROJECTED LABEL + BEAM =====
    // ===== BLOCK ESP — Beams + Labels for valuable blocks =====
    private void renderBlockESP(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                 Minecraft mc, Camera camera,
                                 double camX, double camY, double camZ,
                                 float yaw, float pitch,
                                 int screenW, int screenH) {

        var clusters = blockESP.getClusters();
        if (clusters.isEmpty()) return;

        // ESP counter — top right below mode
        String espLabel = "\u2726ESP " + blockESP.getTotalFound();
        int ew = font.width(espLabel);
        gfx.fill(screenW - ew - 8, 16, screenW - 2, 28, BG);
        gfx.text(font, espLabel, screenW - ew - 5, 18, PURPLE);

        // Render each cluster as a beam + label
        int rendered = 0;
        for (BlockESP.BlockCluster cluster : clusters) {
            if (rendered >= 20) break; // max 20 visible

            double dx = cluster.centerX - camX;
            double dy = cluster.centerY - camY;
            double dz = cluster.centerZ - camZ;

            double yawRad = Math.toRadians(yaw);
            double pitchRad = Math.toRadians(pitch);

            double rotX = dx * Math.cos(-yawRad) - dz * Math.sin(-yawRad);
            double rotZ = dx * Math.sin(-yawRad) + dz * Math.cos(-yawRad);
            double rotY = dy;

            double viewZ = rotZ * Math.cos(-pitchRad) - rotY * Math.sin(-pitchRad);
            double viewY = rotZ * Math.sin(-pitchRad) + rotY * Math.cos(-pitchRad);
            double viewX = rotX;

            if (viewZ <= 0) continue; // behind camera

            double fov = mc.options.fov().get();
            double aspect = (double) screenW / screenH;
            double tanHalfFov = Math.tan(Math.toRadians(fov / 2.0));

            double ndcX = viewX / (viewZ * tanHalfFov * aspect);
            double ndcY = viewY / (viewZ * tanHalfFov);

            int sx = (int) ((1.0 - ndcX) * screenW / 2.0);
            int sy = (int) ((1.0 - ndcY) * screenH / 2.0);

            if (sx < -100 || sx > screenW + 100 || sy < -100 || sy > screenH + 100) continue;

            sx = Math.max(10, Math.min(sx, screenW - 10));
            sy = Math.max(20, Math.min(sy, screenH - 40));

            int color = cluster.primaryColor;
            double dist3d = cluster.distanceTo(camX, camY, camZ);

            // === VERTICAL BEAM — yellow/colored column from top to bottom ===
            double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.06 + cluster.centerX * 0.1);
            int beamAlpha;
            int beamWidth;

            // Bigger beam for shulkers/spawners/beacons
            boolean highValue = cluster.blockCounts.containsKey(BlockESP.BlockType.SHULKER)
                             || cluster.blockCounts.containsKey(BlockESP.BlockType.BEACON)
                             || cluster.blockCounts.containsKey(BlockESP.BlockType.SPAWNER);

            if (highValue) {
                beamAlpha = (int)(180 * pulse);
                beamWidth = dist3d < 32 ? 4 : dist3d < 64 ? 3 : 2;
            } else {
                beamAlpha = (int)(120 * pulse);
                beamWidth = dist3d < 32 ? 3 : dist3d < 64 ? 2 : 1;
            }

            int beamColor = (beamAlpha << 24) | (color & 0x00FFFFFF);
            gfx.fill(sx - beamWidth, 0, sx + beamWidth, screenH, beamColor);

            // === LABEL — block type + count + distance ===
            String line1 = cluster.getLabel();
            String line2 = (int) dist3d + "m";
            if (cluster.totalBlocks > 1) line2 += "  x" + cluster.totalBlocks;

            int w1 = font.width(line1);
            int w2 = font.width(line2);
            int maxW = Math.max(w1, w2);

            gfx.fill(sx - maxW / 2 - 4, sy - 3, sx + maxW / 2 + 4, sy + 23, BG);
            gfx.text(font, line1, sx - w1 / 2, sy, color);
            gfx.text(font, line2, sx - w2 / 2, sy + 11, GRAY);

            rendered++;
        }
    }

    // ===== CHUNK HIGHLIGHT — colored overlay on sus chunks =====
    private void renderChunkHighlight(GuiGraphicsExtractor gfx, Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double centerX, double centerZ, int chunkCount,
                                       int screenW, int screenH, int color) {
        // Project chunk area corners to screen
        double halfSize = Math.max(8, chunkCount * 8); // size based on cluster
        double surfaceY = mc.player != null ? mc.player.getY() : 64;

        // 4 corners of the highlighted area
        double[][] corners = {
            {centerX - halfSize, surfaceY, centerZ - halfSize},
            {centerX + halfSize, surfaceY, centerZ - halfSize},
            {centerX + halfSize, surfaceY, centerZ + halfSize},
            {centerX - halfSize, surfaceY, centerZ + halfSize}
        };

        int[] sx = new int[4], sy = new int[4];
        boolean allVisible = true;

        for (int i = 0; i < 4; i++) {
            int[] projected = projectToScreen(mc, camera, camX, camY, camZ, yaw, pitch,
                corners[i][0], corners[i][1], corners[i][2], screenW, screenH);
            if (projected == null) { allVisible = false; break; }
            sx[i] = projected[0];
            sy[i] = projected[1];
        }

        if (allVisible) {
            // Draw filled quad as overlapping triangles using fill
            // Approximate with bounding box
            int minX = Math.max(0, Math.min(Math.min(sx[0], sx[1]), Math.min(sx[2], sx[3])));
            int maxX = Math.min(screenW, Math.max(Math.max(sx[0], sx[1]), Math.max(sx[2], sx[3])));
            int minY = Math.max(0, Math.min(Math.min(sy[0], sy[1]), Math.min(sy[2], sy[3])));
            int maxY = Math.min(screenH, Math.max(Math.max(sy[0], sy[1]), Math.max(sy[2], sy[3])));

            if (maxX - minX > 2 && maxY - minY > 2 && maxX - minX < screenW && maxY - minY < screenH) {
                // Pulsing
                double pulse = 0.5 + 0.5 * Math.sin(frameCount * 0.08);
                int alpha = (int)(((color >> 24) & 0xFF) * pulse);
                int pulsedColor = (alpha << 24) | (color & 0x00FFFFFF);

                gfx.fill(minX, minY, maxX, maxY, pulsedColor);

                // Border
                int borderAlpha = Math.min(255, alpha * 3);
                int borderColor = (borderAlpha << 24) | (color & 0x00FFFFFF);
                gfx.fill(minX, minY, maxX, minY + 1, borderColor);
                gfx.fill(minX, maxY - 1, maxX, maxY, borderColor);
                gfx.fill(minX, minY, minX + 1, maxY, borderColor);
                gfx.fill(maxX - 1, minY, maxX, maxY, borderColor);
            }
        }
    }

    // ===== TARGET CIRCLE — concentric rings around base =====
    private void renderTargetCircle(GuiGraphicsExtractor gfx, Minecraft mc, Camera camera,
                                     double camX, double camY, double camZ,
                                     float yaw, float pitch,
                                     double targetX, double targetZ,
                                     int screenW, int screenH, int color) {
        double surfaceY = mc.player != null ? mc.player.getY() : 64;

        // Draw 3 concentric rings
        int[] radii = {6, 12, 20};
        int segments = 16;

        for (int ring = 0; ring < 3; ring++) {
            int radius = radii[ring];
            double animOffset = (frameCount * 0.03) * (ring % 2 == 0 ? 1 : -1); // alternate rotation

            int ringAlpha = (int)(200 - ring * 50);
            double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.1 + ring);
            ringAlpha = (int)(ringAlpha * pulse);
            int ringColor = (ringAlpha << 24) | (color & 0x00FFFFFF);

            int[] prevScreen = null;
            for (int i = 0; i <= segments; i++) {
                double angle = animOffset + (2 * Math.PI * i / segments);
                double wx = targetX + radius * Math.cos(angle);
                double wz = targetZ + radius * Math.sin(angle);

                int[] screen = projectToScreen(mc, camera, camX, camY, camZ, yaw, pitch,
                    wx, surfaceY, wz, screenW, screenH);

                if (screen != null && prevScreen != null) {
                    // Draw line segment as thin rectangle
                    int x1 = prevScreen[0], y1 = prevScreen[1];
                    int x2 = screen[0], y2 = screen[1];
                    drawLine(gfx, x1, y1, x2, y2, ringColor, screenW, screenH);
                }
                prevScreen = screen;
            }
        }

        // Center crosshair
        int[] center = projectToScreen(mc, camera, camX, camY, camZ, yaw, pitch,
            targetX, surfaceY, targetZ, screenW, screenH);
        if (center != null) {
            int cx = center[0], cy = center[1];
            int chAlpha = (int)(220 * (0.5 + 0.5 * Math.sin(frameCount * 0.15)));
            int chColor = (chAlpha << 24) | (color & 0x00FFFFFF);
            gfx.fill(cx - 4, cy, cx + 4, cy + 1, chColor);
            gfx.fill(cx, cy - 4, cx + 1, cy + 4, chColor);
        }
    }

    // ===== PROJECT WORLD → SCREEN =====
    private int[] projectToScreen(Minecraft mc, Camera camera,
                                   double camX, double camY, double camZ,
                                   float yaw, float pitch,
                                   double worldX, double worldY, double worldZ,
                                   int screenW, int screenH) {
        double dx = worldX - camX;
        double dy = worldY - camY;
        double dz = worldZ - camZ;

        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);

        double rotX = dx * Math.cos(-yawRad) - dz * Math.sin(-yawRad);
        double rotZ = dx * Math.sin(-yawRad) + dz * Math.cos(-yawRad);
        double rotY = dy;

        double viewZ = rotZ * Math.cos(-pitchRad) - rotY * Math.sin(-pitchRad);
        double viewY = rotZ * Math.sin(-pitchRad) + rotY * Math.cos(-pitchRad);
        double viewX = rotX;

        if (viewZ <= 0) return null;

        double fov = mc.options.fov().get();
        double aspect = (double) screenW / screenH;
        double tanHalfFov = Math.tan(Math.toRadians(fov / 2.0));

        double ndcX = viewX / (viewZ * tanHalfFov * aspect);
        double ndcY = viewY / (viewZ * tanHalfFov);

        int sx = (int) ((1.0 - ndcX) * screenW / 2.0);
        int sy = (int) ((1.0 - ndcY) * screenH / 2.0);

        if (sx < -100 || sx > screenW + 100 || sy < -100 || sy > screenH + 100) return null;

        return new int[]{
            Math.max(0, Math.min(sx, screenW)),
            Math.max(0, Math.min(sy, screenH))
        };
    }

    // ===== DRAW LINE (Bresenham-like using fill) =====
    private void drawLine(GuiGraphicsExtractor gfx, int x1, int y1, int x2, int y2,
                           int color, int screenW, int screenH) {
        // Clamp
        x1 = Math.max(0, Math.min(x1, screenW));
        x2 = Math.max(0, Math.min(x2, screenW));
        y1 = Math.max(0, Math.min(y1, screenH));
        y2 = Math.max(0, Math.min(y2, screenH));

        int dx = Math.abs(x2 - x1), dy = Math.abs(y2 - y1);
        int steps = Math.max(dx, dy);
        if (steps == 0) { gfx.fill(x1, y1, x1 + 1, y1 + 1, color); return; }
        if (steps > 300) return; // prevent huge lines

        double stepX = (double)(x2 - x1) / steps;
        double stepY = (double)(y2 - y1) / steps;

        for (int i = 0; i <= steps; i++) {
            int px = (int)(x1 + stepX * i);
            int py = (int)(y1 + stepY * i);
            gfx.fill(px, py, px + 2, py + 2, color);
        }
    }

    private void renderProjectedLabel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                       Minecraft mc, Camera camera,
                                       double camX, double camY, double camZ,
                                       float yaw, float pitch,
                                       double worldX, double worldY, double worldZ,
                                       int screenW, int screenH,
                                       String line1, String line2, int color,
                                       int beamColor) {

        double dx = worldX - camX;
        double dy = worldY - camY;
        double dz = worldZ - camZ;

        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);

        double rotX = dx * Math.cos(-yawRad) - dz * Math.sin(-yawRad);
        double rotZ = dx * Math.sin(-yawRad) + dz * Math.cos(-yawRad);
        double rotY = dy;

        double viewZ = rotZ * Math.cos(-pitchRad) - rotY * Math.sin(-pitchRad);
        double viewY = rotZ * Math.sin(-pitchRad) + rotY * Math.cos(-pitchRad);
        double viewX = rotX;

        if (viewZ > 0) {
            double fov = mc.options.fov().get();
            double aspect = (double) screenW / screenH;
            double tanHalfFov = Math.tan(Math.toRadians(fov / 2.0));

            double ndcX = viewX / (viewZ * tanHalfFov * aspect);
            double ndcY = viewY / (viewZ * tanHalfFov);

            int sx = (int) ((1.0 - ndcX) * screenW / 2.0);
            int sy = (int) ((1.0 - ndcY) * screenH / 2.0);

            if (sx >= -50 && sx <= screenW + 50 && sy >= -50 && sy <= screenH + 50) {
                sx = Math.max(10, Math.min(sx, screenW - 10));
                sy = Math.max(20, Math.min(sy, screenH - 40));

                double pulse = 0.6 + 0.4 * Math.sin(frameCount * 0.07);
                int beamAlpha = (int)(((beamColor >> 24) & 0xFF) * pulse);
                int pulsedBeam = (beamAlpha << 24) | (beamColor & 0x00FFFFFF);

                double pX = mc.player != null ? mc.player.getX() : camX;
                double pZ = mc.player != null ? mc.player.getZ() : camZ;
                double bDx = worldX - pX, bDz = worldZ - pZ;
                double bDist = Math.sqrt(bDx * bDx + bDz * bDz);
                int beamW = bDist < 32 ? 3 : bDist < 64 ? 2 : 1;

                gfx.fill(sx - beamW, 0, sx + beamW, screenH, pulsedBeam);

                int w1 = font.width(line1);
                int w2 = font.width(line2);
                int maxW = Math.max(w1, w2);

                gfx.fill(sx - maxW / 2 - 4, sy - 3, sx + maxW / 2 + 4, sy + 23, BG);
                gfx.text(font, line1, sx - w1 / 2, sy, color);
                gfx.text(font, line2, sx - w2 / 2, sy + 11, GRAY);
            }
        }
    }

    // ==========================================
    // MOB ID BYPASS PANEL
    // ==========================================

    private void renderMobIdPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
                                   int screenW, int screenH) {
        var snap = mobIdBypass.getCurrentSnapshot();
        if (snap == null) return;

        int panelW = 140;
        int panelX = screenW - panelW - 4;
        int y = 18;

        // Header
        int score = mobIdBypass.getSuspicionScore();
        int scoreColor = score > 60 ? RED : score > 30 ? ORANGE : score > 10 ? YELLOW : GREEN;
        String header = "\u2609 MobID " + score + "%";
        gfx.fill(panelX - 2, y, panelX + panelW, y + 12, BG);
        gfx.text(font, header, panelX, y + 2, scoreColor);
        y += 13;

        // ID range
        String range = "IDs: " + snap.minId + "-" + snap.maxId;
        gfx.fill(panelX - 2, y, panelX + panelW, y + 11, BG);
        gfx.text(font, range, panelX, y + 2, GRAY);
        y += 12;

        // Entity count + gaps
        String stats = snap.entityCount + " ent | " + snap.gapCount + " gaps";
        gfx.fill(panelX - 2, y, panelX + panelW, y + 11, BG);
        gfx.text(font, stats, panelX, y + 2, GRAY);
        y += 12;

        // Density
        String dens = String.format("Density: %.0f%%", snap.density * 100);
        int densColor = snap.density < 0.3 ? RED : snap.density < 0.6 ? YELLOW : GREEN;
        gfx.fill(panelX - 2, y, panelX + panelW, y + 11, BG);
        gfx.text(font, dens, panelX, y + 2, densColor);
        y += 12;

        // Largest gap
        if (snap.largestGap > 5) {
            String gapText = "Max gap: " + snap.largestGap;
            gfx.fill(panelX - 2, y, panelX + panelW, y + 11, BG);
            gfx.text(font, gapText, panelX, y + 2, snap.largestGap > 20 ? ORANGE : GRAY);
            y += 12;
        }

        // Anomalies
        for (var a : mobIdBypass.getAnomalies()) {
            if (y > screenH / 2) break;
            int ac = a.score > 20 ? ORANGE : YELLOW;
            String aText = a.description;
            if (aText.length() > 22) aText = aText.substring(0, 22);
            gfx.fill(panelX - 2, y, panelX + panelW, y + 11, BG);
            gfx.text(font, aText, panelX, y + 2, ac);
            y += 12;
        }
    }

    // ==========================================
    // TALL GRASS BYPASS PANEL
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

        // Header
        String header = "\u2618 TallGrass " + tallGrassBypass.getSuspiciousChunks() + " sus";
        gfx.fill(panelX - 2, y, panelX + panelW, y + 12, BG);
        gfx.text(font, header, panelX, y + 2, tallGrassBypass.getSuspiciousChunks() > 0 ? ORANGE : GREEN);
        y += 13;

        // Stats
        String stats = tallGrassBypass.getTotalChunksScanned() + " chunks scanned";
        gfx.fill(panelX - 2, y, panelX + panelW, y + 11, BG);
        gfx.text(font, stats, panelX, y + 2, GRAY);
        y += 12;

        // Top anomalies
        int shown = 0;
        for (var anomaly : anomalies) {
            if (shown >= 3 || y > screenH - 40) break;

            int ac = anomaly.score > 50 ? RED : anomaly.score > 25 ? ORANGE : YELLOW;
            String locText = "X:" + (int)anomaly.centerX + " Z:" + (int)anomaly.centerZ + " " + anomaly.score + "%";
            gfx.fill(panelX - 2, y, panelX + panelW, y + 11, BG);
            gfx.text(font, locText, panelX, y + 2, ac);
            y += 12;

            // Show what was found
            StringBuilder details = new StringBuilder();
            if (anomaly.holeCount > 0) details.append(anomaly.holeCount).append("hole ");
            if (anomaly.torchCount > 0) details.append(anomaly.torchCount).append("torch ");
            if (anomaly.dirtCount > 0) details.append(anomaly.dirtCount).append("dirt ");
            if (anomaly.placedBlockCount > 0) details.append(anomaly.placedBlockCount).append("placed ");
            if (anomaly.pathCount > 0) details.append(anomaly.pathCount).append("path ");

            if (details.length() > 0) {
                String d = details.toString().trim();
                if (d.length() > 22) d = d.substring(0, 22);
                gfx.fill(panelX - 2, y, panelX + panelW, y + 11, BG);
                gfx.text(font, d, panelX, y + 2, GRAY);
                y += 12;
            }
            shown++;
        }

        // Render beams to best anomaly
        var best = tallGrassBypass.getBestAnomaly();
        if (best != null && best.score > 20) {
            String grassLabel = "\u2618 GRASS X:" + (int)best.centerX + " Z:" + (int)best.centerZ;
            String grassInfo = best.score + "% | " + best.holeCount + " holes " + best.torchCount + " torches";
            if (best.farmCount > 0) grassInfo += " " + best.farmCount + " farm";
            if (best.plantCount > 0) grassInfo += " " + best.plantCount + " plants";
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                best.centerX, 70, best.centerZ, screenW, screenH,
                grassLabel, grassInfo, 0xFF88FF88, 0x6688FF88);
        }
    }

    // ==========================================
    // AMETHYST BYPASS PANEL
    // ==========================================

    private void renderAmethystPanel(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
            int screenW, int screenH) {
        AmethystBypass amethyst = AmethystBypass.getInstance();
        var anomalies = amethyst.getAnomalies();
        if (anomalies.isEmpty()) return;

        int panelW = 160;
        int panelX = screenW - panelW - 4;
        // Position below mob ID and tall grass panels (approximate)
        int panelY = screenH / 2 + 60;

        // Header
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, "\u2666 AMETHYST BYPASS", panelX, panelY + 2, PURPLE);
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
    // HEIGHTMAP BYPASS PANEL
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
        // Position below amethyst panel
        int panelY = screenH / 2 + 140;

        // Header
        gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 12, BG);
        gfx.text(font, "\u25A6 HEIGHTMAP (" + hmap.getTotalCoveredColumns() + " cols)", panelX, panelY + 2, CYAN);
        panelY += 14;

        int shown = 0;
        for (var a : anomalies) {
            if (shown >= 5) break;
            String line = a.type + " X:" + (int)a.centerX + " Z:" + (int)a.centerZ;
            int color = a.score >= 60 ? RED : a.score >= 30 ? ORANGE : YELLOW;
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, line, panelX, panelY + 2, color);
            panelY += 12;

            String detail = a.coveredColumns + " covered " + a.shaftColumns + " shaft " + a.score + "%";
            gfx.fill(panelX - 2, panelY, panelX + panelW, panelY + 11, BG);
            gfx.text(font, detail, panelX + 4, panelY + 2, GRAY);
            panelY += 12;
            shown++;
        }

        // Beam to best heightmap anomaly
        var best = hmap.getBestAnomaly();
        if (best != null && best.score > 25) {
            renderProjectedLabel(gfx, font, mc, camera, camX, camY, camZ, yaw, pitch,
                best.centerX, 60, best.centerZ, screenW, screenH,
                "\u25A6 " + best.type + " X:" + (int)best.centerX + " Z:" + (int)best.centerZ,
                best.coveredColumns + " covered " + best.shaftColumns + " shaft " + best.score + "%",
                0xFF55FFFF, 0x6655FFFF);
        }
    }

    // ==========================================
    // ACTIVITY SCORE — TOP CENTER (BEST/WORST SPOT)
    // ==========================================

    private void renderActivityScore(GuiGraphicsExtractor gfx, net.minecraft.client.gui.Font font,
            int screenW, int screenH) {
        ActivityScore activity = ActivityScore.getInstance();
        var clusters = activity.getClusters();
        if (clusters.isEmpty()) return;

        // === BEST SPOT — top center ===
        var best = activity.getBestCluster();
        if (best != null && best.totalScore > 20) {
            String bestLabel = "BEST SPOT - " + activity.getTotalGrades() + " GRADES "
                + best.gradeCount + " " + clusters.size() + " CLUSTERS";
            int bw = font.width(bestLabel);
            int bx = (screenW - bw) / 2;
            int by = 20;

            // Green background box
            gfx.fill(bx - 4, by - 2, bx + bw + 4, by + 12, 0x88005500);
            gfx.text(font, bestLabel, bx, by, GREEN);

            // Label underneath with cluster info
            String info = best.getLabel() + " X:" + (int)best.centerX + " Z:" + (int)best.centerZ
                + " (" + best.totalScore + " pts, " + best.sourceCount + " sources)";
            int iw = font.width(info);
            int ix = (screenW - iw) / 2;
            gfx.fill(ix - 4, by + 13, ix + iw + 4, by + 25, BG);
            gfx.text(font, info, ix, by + 15, YELLOW);
        }

        // === WORST SPOT — below best ===
        var worst = activity.getWorstCluster();
        if (worst != null && clusters.size() > 1) {
            String worstLabel = "WORST SPOT - " + worst.gradeCount + " GRADES "
                + worst.totalScore + " " + worst.getLabel();
            int ww = font.width(worstLabel);
            int wx = (screenW - ww) / 2;
            int wy = 40;

            gfx.fill(wx - 4, wy - 2, wx + ww + 4, wy + 12, 0x88550000);
            gfx.text(font, worstLabel, wx, wy, RED);
        }
    }
}
