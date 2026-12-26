package com.playermod;

import com.playermod.tracker.UltimateScanner;
import com.playermod.render.PlayerESP;
import com.playermod.render.InWorldRenderer;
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
 * PlayerBypass v9 — ULTIMATE single-module edition.
 * One scanner. One HUD. Everything in one.
 */
public class PlayerMod implements ClientModInitializer {

    public static boolean enabled = false;
    private static final UltimateScanner scanner = UltimateScanner.getInstance();
    private static final PlayerESP esp = new PlayerESP();

    private static final KeyMapping.Category PLAYERMOD_CATEGORY =
        KeyMapping.Category.register(Identifier.fromNamespaceAndPath("playermod", "playermod"));

    private KeyMapping toggleKey;
    private KeyMapping clearKey;

    @Override
    public void onInitializeClient() {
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

        // Initialize the ONE scanner
        scanner.init();

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            // Anti-cheat: tick the translation guard (MC-265322 bypass)
            TranslationGuard.tick();
            if (toggleKey.consumeClick()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7e[PlayerBypass] " + (enabled ? "\u00a7aON" : "\u00a7cOFF"))
                    );
                }
            }

            if (clearKey.consumeClick()) {
                scanner.resetAll();
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7e[PlayerBypass] \u00a7fCleared all")
                    );
                }
            }

            if (enabled && client.level != null && client.player != null) {
                scanner.tick(client);
            }
        });

        HudElementRegistry.attachElementAfter(
            VanillaHudElements.CHAT,
            Identifier.fromNamespaceAndPath("playermod", "overlay"),
            PlayerMod::renderHud
        );
    }

    private static void renderHud(GuiGraphicsExtractor guiGraphics, DeltaTracker deltaTracker) {
        if (enabled) {
            try { esp.renderHud(guiGraphics); }
            catch (Exception ignored) {}
        }
    }
}
