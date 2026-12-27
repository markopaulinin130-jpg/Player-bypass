package com.playermod;

import com.playermod.scanner.BaseFinder;
import com.playermod.scanner.BlockESP;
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

/**
 * PlayerMod v24.0 — Dual mode: Player Bypass + SusChunk Finder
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
    private static final BlockESP blockESP = BlockESP.getInstance();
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

    @Override
    public void onInitializeClient() {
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

        // Chunk load timing
        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            if (enabled) {
                finder.onChunkLoaded(chunk.getPos().x(), chunk.getPos().z());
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

            // Auto-RTP toggle (works in both modes)
            if (autoRtpKey.consumeClick()) {
                finder.toggleAutoRtp();
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7d[PlayerMod] \u00a7fAuto-RTP: " +
                            (finder.isAutoRtpEnabled() ? "\u00a7aON" : "\u00a7cOFF"))
                    );
                }
            }

            // Clear
            if (clearKey.consumeClick()) {
                finder.resetAll();
                susFinder.resetAll();
                blockESP.clear();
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

                // Sus mode: detect RTP and start chunk scan
                if (hud.isSusMode()) {
                    double px = client.player.getX();
                    double pz = client.player.getZ();
                    double moved = Math.sqrt((px - lastX) * (px - lastX) + (pz - lastZ) * (pz - lastZ));

                    if (moved > 128) {
                        // Teleported! Start scan after delay
                        susRtpPending = true;
                        susScanDelay = 60; // 3 seconds to let chunks load
                        susFinder.resetForRtp();
                    }

                    lastX = px;
                    lastZ = pz;

                    if (susRtpPending) {
                        susScanDelay--;
                        if (susScanDelay <= 0) {
                            susRtpPending = false;
                            susFinder.startScan();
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
}
