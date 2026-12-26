package com.playermod;

import com.playermod.tracker.PlayerTracker;
import com.playermod.tracker.BlockScanner;
import com.playermod.tracker.DeepChunkScanner;
import com.playermod.tracker.TickDetector;
import com.playermod.render.PlayerESP;
import com.playermod.render.InWorldRenderer;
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

public class PlayerMod implements ClientModInitializer {

    public static boolean enabled = false;
    private static final PlayerTracker tracker = new PlayerTracker();
    private static final BlockScanner blockScanner = BlockScanner.getInstance();
    private static final DeepChunkScanner deepScanner = DeepChunkScanner.getInstance();
    private static final TickDetector tickDetector = TickDetector.getInstance();
    private static final PlayerESP esp = new PlayerESP();
    private static final InWorldRenderer worldRenderer = new InWorldRenderer(tracker);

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

        // Initialize chunk monitoring (event-based detection)
        tracker.init();
        tickDetector.init();

        // Initialize in-world rendering (3D chunk outlines + floating text)
        try {
            worldRenderer.init();
        } catch (Exception e) {
            System.err.println("[PlayerBypass] World renderer failed: " + e.getMessage());
        }

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (toggleKey.consumeClick()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7e[PlayerMod] " + (enabled ? "\u00a7aEnabled" : "\u00a7cDisabled"))
                    );
                }
            }

            if (clearKey.consumeClick()) {
                tracker.clearAll();
                blockScanner.reset();
                deepScanner.reset();
                tickDetector.reset();
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7e[PlayerMod] \u00a7fCleared all data")
                    );
                }
            }

            if (enabled && client.level != null && client.player != null) {
                tracker.tick(client);
                blockScanner.tick(client);
                deepScanner.tick(client);
                tickDetector.tick(client);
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
