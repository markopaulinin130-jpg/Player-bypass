package com.playermod;

import com.playermod.tracker.PlayerTracker;
import com.playermod.render.PlayerESP;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

public class PlayerMod implements ClientModInitializer {

    public static final String MOD_ID = "playermod";
    private static PlayerMod instance;

    private PlayerTracker tracker;
    private PlayerESP esp;
    private boolean enabled = true;

    private KeyBinding toggleKey;
    private KeyBinding clearKey;

    @Override
    public void onInitializeClient() {
        instance = this;
        tracker = new PlayerTracker();
        esp = new PlayerESP(tracker);

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "Toggle Player Detector", InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_RIGHT_SHIFT, "PlayerMod"
        ));

        clearKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "Clear Detections", InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_K, "PlayerMod"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (toggleKey.wasPressed()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.sendMessage(Text.literal(
                            "§6§l[PlayerMod] §f" + (enabled ? "§aEnabled" : "§cDisabled")), true);
                }
            }

            if (clearKey.wasPressed()) {
                tracker.clear();
                if (client.player != null) {
                    client.player.sendMessage(Text.literal(
                            "§6§l[PlayerMod] §fDetections cleared"), true);
                }
            }

            if (enabled && client.player != null && client.world != null) {
                tracker.tick(client);
            }
        });

        WorldRenderEvents.LAST.register(context -> {
            if (enabled) esp.render(context);
        });
    }

    public static PlayerMod getInstance() { return instance; }
    public PlayerTracker getTracker() { return tracker; }
    public boolean isEnabled() { return enabled; }
}
