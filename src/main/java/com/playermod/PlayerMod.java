package com.playermod;

import com.playermod.scanner.BaseFinder;
import com.playermod.render.BaseFinderHUD;
import com.playermod.render.ChunkOverlayRenderer;
import com.playermod.anticheat.TranslationGuard;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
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
 * PlayerFinder v13 — Specter-style player detection.
 *
 * Full detection engine:
 * - Spawner Finder — scans all loaded chunks for mob spawners
 * - NewChunks — fluid-flow detection at chunk boundaries
 * - Block Scoring — player-only blocks per chunk
 * - Light Change Detection — detects player activity via light updates
 * - Player Finder — combines signals with confidence % like Specter
 * - Trail Detection — old chunk cluster direction
 *
 * DonutSMP seed: 6608149111735331168
 * + DonutSMP anti-cheat bypass (sign translation MC-265322)
 *
 * Controls:
 *   Right Shift — toggle ON/OFF
 *   K — clear all data
 */
public class PlayerMod implements ClientModInitializer {

    public static boolean enabled = false;

    private static final BaseFinder finder = BaseFinder.getInstance();
    private static final BaseFinderHUD hud = new BaseFinderHUD();

    private static final KeyMapping.Category PLAYERMOD_CATEGORY =
        KeyMapping.Category.register(Identifier.fromNamespaceAndPath("playermod", "playermod"));

    private KeyMapping toggleKey;
    private KeyMapping clearKey;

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

        // Initialize scanner (registers chunk load event)
        finder.init();

        // Register in-world chunk overlay renderer
        ChunkOverlayRenderer.register();

        // Tick handler
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            // Anti-cheat bypass always active
            TranslationGuard.tick();

            // Toggle
            if (toggleKey.consumeClick()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7d[PlayerFinder] " + (enabled ? "\u00a7aON" : "\u00a7cOFF"))
                    );
                    if (enabled) {
                        client.player.sendSystemMessage(
                            Component.literal("\u00a77Scanning spawners, light changes, player blocks...")
                        );
                    }
                }
            }

            // Clear
            if (clearKey.consumeClick()) {
                finder.resetAll();
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7d[PlayerFinder] \u00a7fCleared all data")
                    );
                }
            }

            // Tick the scanner
            if (enabled && client.level != null && client.player != null) {
                finder.tick(client);
                // Render chunk overlays (fallback if event registration failed)
                ChunkOverlayRenderer.tickRender();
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
