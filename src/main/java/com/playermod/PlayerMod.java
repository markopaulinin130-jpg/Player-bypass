package com.playermod;

import com.playermod.scanner.ActivityScore;
import com.playermod.scanner.AmethystBypass;
import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BlockESP;
import com.playermod.scanner.HeightmapBypass;
import com.playermod.scanner.LightBypass;
import com.playermod.scanner.MobIdBypass;
import com.playermod.scanner.TallGrassBypass;
import com.playermod.scanner.SusChunkFinder;
import com.playermod.render.BaseFinderHUD;

import com.playermod.anticheat.TranslationGuard;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.sounds.SoundEvents;

/**
 * PlayerMod v36.0 — Full Bypass Suite: Light + MobID + TallGrass + Amethyst + Heightmap + ActivityScore
 *
 * Controls:
 *   Right Shift = toggle ON/OFF
 *   J = auto-RTP (player mode)
 *   M = toggle SUS/PLAYER mode
 *   K = clear all data
 *
 * SUS mode: After RTP, scans all chunks for surface blocks, entrances,
 * NewChunks analysis. Finds unraided bases by block detection.
 *
 * PLAYER mode: Entity-based player detection (density, spawn rate, etc.)
 */
public class PlayerMod implements ClientModInitializer {

    public static boolean enabled = false;

    private static final BaseFinder finder = BaseFinder.getInstance();
    private static final SusChunkFinder susFinder = SusChunkFinder.getInstance();
    private static final LightBypass lightBypass = LightBypass.getInstance();
    private static final BlockESP blockESP = BlockESP.getInstance();
    private static final MobIdBypass mobIdBypass = MobIdBypass.getInstance();
    private static final TallGrassBypass tallGrassBypass = TallGrassBypass.getInstance();
    private static final AmethystBypass amethystBypass = AmethystBypass.getInstance();
    private static final HeightmapBypass heightmapBypass = HeightmapBypass.getInstance();
    private static final ActivityScore activityScore = ActivityScore.getInstance();
    private static final BaseFinderHUD hud = new BaseFinderHUD();

    private static final KeyMapping.Category PLAYERMOD_CATEGORY =
        KeyMapping.Category.register(Identifier.fromNamespaceAndPath("playermod", "playermod"));

    private KeyMapping toggleKey;
    private KeyMapping clearKey;
    private KeyMapping autoRtpKey;
    private KeyMapping susModeKey;

    // Track last position for RTP detection in sus mode
    private double lastX, lastZ;
    private boolean susRtpPending = false;
    private int susScanDelay = 0;

    // ======= AUTO-RTP LOOP FOR SUS MODE =======
    private boolean susAutoLoop = false;
    private int susAutoLoopDelay = 0;        // ticks until next /rtp
    private int susAutoLoopRtpCount = 0;     // how many RTPs done in this loop
    private long susAutoLoopStartTime = 0;   // when loop started
    private boolean susAutoLoopFoundBase = false; // found a good base, stop
    private static final int SUS_LOOP_WAIT_AFTER_SCAN = 40;   // 2s after scan completes before next /rtp
    private static final int SUS_LOOP_WAIT_AFTER_RTP = 80;    // 4s after /rtp to let chunks load
    private static final int SUS_LOOP_MIN_CONFIDENCE = 40;    // stop if unraided confidence >= this

    @Override
    public void onInitializeClient() {
        instance = this;

        // Keybinds
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.playermod.toggle",
            InputConstants.Type.KEYBOARD,
            InputConstants.KEY_RSHIFT,
            PLAYERMOD_CATEGORY
        ));

        clearKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.playermod.clear",
            InputConstants.Type.KEYBOARD,
            InputConstants.KEY_K,
            PLAYERMOD_CATEGORY
        ));

        autoRtpKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.playermod.autortp",
            InputConstants.Type.KEYBOARD,
            InputConstants.KEY_J,
            PLAYERMOD_CATEGORY
        ));

        susModeKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.playermod.susmode",
            InputConstants.Type.KEYBOARD,
            InputConstants.KEY_M,
            PLAYERMOD_CATEGORY
        ));

        // Initialize scanner
        finder.init();

        // Chunk load timing — feed both scanners
        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            if (enabled) {
                finder.onChunkLoaded(chunk.getPos().x(), chunk.getPos().z());
                susFinder.onChunkLoaded(chunk.getPos().x(), chunk.getPos().z());
            }
        });

        // Tick handler
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            // Anti-cheat bypass always active
            TranslationGuard.tick();

            // Toggle ON/OFF
            if (toggleKey.consumeClick()) {
                enabled = !enabled;
                if (client.player != null) {
                    String mode = hud.isSusMode() ? "SusChunk" : "PlayerFinder";
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7d[" + mode + "] " + (enabled ? "\u00a7aON" : "\u00a7cOFF"))
                    );
                    if (enabled && hud.isSusMode()) {
                        client.player.sendSystemMessage(
                            Component.literal("\u00a76SusChunk mode — RTP to scan for bases")
                        );
                    } else if (enabled) {
                        client.player.sendSystemMessage(
                            Component.literal("\u00a77PlayerFinder — RTP to scan for players")
                        );
                    }
                }
            }

            // Sus mode toggle
            if (susModeKey.consumeClick()) {
                hud.toggleSusMode();
                if (client.player != null) {
                    if (hud.isSusMode()) {
                        client.player.sendSystemMessage(
                            Component.literal("\u00a76[SusChunk] \u00a7fMode: \u00a76UNRAIDED BASE FINDER")
                        );
                        client.player.sendSystemMessage(
                            Component.literal("\u00a77RTP → auto-scans surface blocks → shows unraided bases")
                        );
                    } else {
                        client.player.sendSystemMessage(
                            Component.literal("\u00a7d[PlayerFinder] \u00a7fMode: \u00a7dPLAYER DETECTION")
                        );
                    }
                }
            }

            // Auto-RTP toggle
            if (autoRtpKey.consumeClick()) {
                if (hud.isSusMode()) {
                    // SUS MODE: toggle auto-loop
                    susAutoLoop = !susAutoLoop;
                    if (susAutoLoop) {
                        susAutoLoopRtpCount = 0;
                        susAutoLoopStartTime = System.currentTimeMillis();
                        susAutoLoopFoundBase = false;
                        susAutoLoopDelay = 10; // start first RTP in 0.5s
                        if (!enabled) enabled = true; // auto-enable mod
                    }
                    if (client.player != null) {
                        if (susAutoLoop) {
                            client.player.sendSystemMessage(
                                Component.literal("\u00a76[SusChunk] \u00a7fAuto-RTP Loop: \u00a7aON")
                            );
                            client.player.sendSystemMessage(
                                Component.literal("\u00a77Automatski RTP + scan dok ne nađe bazu...")
                            );
                        } else {
                            client.player.sendSystemMessage(
                                Component.literal("\u00a76[SusChunk] \u00a7fAuto-RTP Loop: \u00a7cOFF")
                            );
                        }
                    }
                } else {
                    // PLAYER MODE: original auto-RTP
                    finder.toggleAutoRtp();
                    if (client.player != null) {
                        client.player.sendSystemMessage(
                            Component.literal("\u00a7d[PlayerMod] \u00a7fAuto-RTP: " +
                                (finder.isAutoRtpEnabled() ? "\u00a7aON" : "\u00a7cOFF"))
                        );
                    }
                }
            }

            // Clear
            if (clearKey.consumeClick()) {
                finder.resetAll();
                susFinder.resetAll();
                susFinder.clearChunkLoads();
                lightBypass.resetAll();
                blockESP.clear();
                mobIdBypass.resetAll();
                tallGrassBypass.resetAll();
                amethystBypass.resetAll();
                heightmapBypass.resetAll();
                activityScore.resetAll();
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7d[PlayerMod] \u00a7fCleared all data")
                    );
                }
            }

            // Tick
            if (enabled && client.level != null && client.player != null) {
                // Always tick player finder (for RTP detection)
                finder.tick(client);

                // Block ESP — auto-scans when underground or freecam
                blockESP.tick(client);

                // Sus mode: detect RTP and start chunk scan + mob scanning
                if (hud.isSusMode()) {
                    // Continuous mob scanning every 2 seconds (40 ticks)
                    if (client.level.getGameTime() % 40 == 0) {
                        susFinder.scanMobIndicators();
                    }
                    double px = client.player.getX();
                    double pz = client.player.getZ();
                    double moved = Math.sqrt((px - lastX) * (px - lastX) + (pz - lastZ) * (pz - lastZ));

                    if (moved > 128) {
                        // Teleported! Start scan after delay
                        susRtpPending = true;
                        susScanDelay = 60; // 3 seconds to let chunks load
                        susFinder.resetForRtp();
                        // Scan mob IDs + amethyst + heightmap immediately on RTP
                        mobIdBypass.scan();
                        amethystBypass.scan();
                        heightmapBypass.scan();
                    }

                    lastX = px;
                    lastZ = pz;

                    if (susRtpPending) {
                        susScanDelay--;
                        if (susScanDelay <= 0) {
                            susRtpPending = false;
                            susFinder.startScan();
                            // Also scan tall grass + mob IDs + amethyst after chunks loaded
                            tallGrassBypass.scan();
                            mobIdBypass.scan();
                            amethystBypass.scan();
                            heightmapBypass.scan();
                            // Recalculate combined activity score
                            activityScore.recalculate();
                        }
                    }

                    // ======= AUTO-RTP LOOP =======
                    if (susAutoLoop && !susAutoLoopFoundBase) {
                        if (!susFinder.isScanning() && !susRtpPending) {
                            // Scan finished or not started yet
                            if (susFinder.isScanComplete()) {
                                // Also scan mobs every tick during auto-loop
                                susFinder.scanMobIndicators();
                                activityScore.recalculate();

                                // Check if we found a good base OR mob indicators OR activity cluster
                                var best = susFinder.getBestUnraided();
                                var bestActivity = activityScore.getBestCluster();
                                boolean activityHit = bestActivity != null && bestActivity.totalScore >= 50;
                                if (activityHit || (best != null && (best.unraidedConfidence >= SUS_LOOP_MIN_CONFIDENCE
                                    || best.hasMobIndicator || best.hasOrphanChunks))) {
                                    // FOUND BASE! Stop loop, alert player
                                    susAutoLoopFoundBase = true;
                                    susAutoLoop = false;
                                    if (client.player != null) {
                                        client.player.sendSystemMessage(
                                            Component.literal("\u00a7a\u00a7l[SusChunk] BASE FOUND! Confidence: " +
                                                best.unraidedConfidence + "% | " + best.type)
                                        );
                                        client.player.sendSystemMessage(
                                            Component.literal("\u00a7e  → X:" + (int)best.centerX +
                                                " Z:" + (int)best.centerZ +
                                                " | " + best.playerOnlyBlocks + " player blocks" +
                                                " | " + best.blockTypes.size() + " types" +
                                                " | RTP #" + susAutoLoopRtpCount)
                                        );
                                        client.player.sendSystemMessage(
                                            Component.literal("\u00a76  Auto-RTP Loop stopped. Go check it!")
                                        );
                                        // Play ping sound
                                        try {
                                            client.player.playSound(
                                                net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(),
                                                1.0f, 1.0f
                                            );
                                        } catch (Exception ignored) {}
                                    }
                                } else {
                                    // Nothing good, queue next RTP
                                    susAutoLoopDelay--;
                                    if (susAutoLoopDelay <= 0) {
                                        susAutoLoopDelay = SUS_LOOP_WAIT_AFTER_SCAN;
                                        susAutoLoopRtpCount++;
                                        if (client.player != null) {
                                            client.player.connection.sendCommand("rtp");
                                        }
                                    }
                                }
                            } else {
                                // Not scanning and not complete — first RTP or waiting
                                susAutoLoopDelay--;
                                if (susAutoLoopDelay <= 0) {
                                    susAutoLoopDelay = SUS_LOOP_WAIT_AFTER_RTP;
                                    susAutoLoopRtpCount++;
                                    if (client.player != null) {
                                        client.player.connection.sendCommand("rtp");
                                    }
                                }
                            }
                        }
                    }
                }
            }
        });

        // Register HUD
        HudElementRegistry.attachElementAfter(
            VanillaHudElements.CHAT,
            Identifier.fromNamespaceAndPath("playermod", "overlay"),
            PlayerMod::renderHud
        );
    }

    private static void renderHud(GuiGraphicsExtractor guiGraphics, DeltaTracker deltaTracker) {
        if (enabled) {
            try {
                hud.render(guiGraphics);
            } catch (Exception ignored) {}
        }
    }

    // ======= AUTO-LOOP GETTERS (for HUD) =======
    private static PlayerMod instance;
    public static PlayerMod getInstance() { return instance; }
    public boolean isSusAutoLoop() { return susAutoLoop; }
    public int getSusAutoLoopRtpCount() { return susAutoLoopRtpCount; }
    public boolean isSusAutoLoopFoundBase() { return susAutoLoopFoundBase; }
    public long getSusAutoLoopElapsedSecs() {
        if (!susAutoLoop && susAutoLoopStartTime == 0) return 0;
        return (System.currentTimeMillis() - susAutoLoopStartTime) / 1000;
    }
}
