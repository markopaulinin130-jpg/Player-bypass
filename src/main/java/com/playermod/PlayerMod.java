package com.playermod;

import com.playermod.tracker.PlayerTracker;
import com.playermod.render.PlayerESP;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import com.mojang.blaze3d.platform.InputConstants;

public class PlayerMod implements ClientModInitializer {

    public static boolean enabled = false;
    private static final PlayerTracker tracker = new PlayerTracker();
    private static final PlayerESP esp = new PlayerESP();

    private KeyMapping toggleKey;
    private KeyMapping clearKey;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "Toggle Player Detector",
            InputConstants.KEY_RSHIFT,
            "PlayerMod"
        ));

        clearKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "Clear Detections",
            InputConstants.KEY_K,
            "PlayerMod"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (toggleKey.consumeClick()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.displayClientMessage(
                        Component.literal("\u00a7e[PlayerMod] " + (enabled ? "\u00a7aEnabled" : "\u00a7cDisabled")),
                        false
                    );
                }
            }

            if (clearKey.consumeClick()) {
                tracker.clearAll();
                if (client.player != null) {
                    client.player.displayClientMessage(
                        Component.literal("\u00a7e[PlayerMod] \u00a7fCleared all tracked players"),
                        false
                    );
                }
            }

            if (enabled && client.level != null && client.player != null) {
                tracker.tick(client);
            }
        });

        HudElementRegistry.attachElementAfter(
            VanillaHudElements.CHAT,
            ResourceLocation.fromNamespaceAndPath("playermod", "overlay"),
            PlayerMod::renderHud
        );
    }

    private static void renderHud(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {
        if (enabled) {
            try {
                esp.renderHud(guiGraphics, tracker);
            } catch (Exception e) {
                // Silently prevent rendering crashes
            }
        }
    }

    public static PlayerTracker getTracker() {
        return tracker;
    }
}
