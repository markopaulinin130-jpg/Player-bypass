package com.playermod;

import com.playermod.scanner.BaseFinder;
import com.playermod.render.BaseFinderHUD;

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
 * PlayerFinder v15 — Clean HUD + RTP fix + full AC bypass.
 *
 * Detection:
 * - Dug Check v2 — no more false flags from natural caves/RTP
 * - Spawner, NewChunks, Block Scoring, Light Detection, Player Finder
 * - Specter-style projected HUD (no corner clutter)
 *
 * Anti-cheat bypass:
 * - Sign translation guard (MC-265322)
 * - Client brand spoof → "vanilla"
 * - Fabric channel filtering
 * - Keybind detection guard
 *
 * Controls: Right Shift = toggle, K = clear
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
