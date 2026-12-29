package com.playermod.render;

import com.playermod.PlayerMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * BaseFinderHUD v50 — CLEAN: No panels, no beams, no projected labels.
 * All detections go to CHAT only.
 * Only renders: tiny "v50" label + auto-loop indicator.
 */
public class BaseFinderHUD {

    private static final int PURPLE   = 0xFFFF55FF;
    private static final int ORANGE   = 0xFFFFAA00;
    private static final int YELLOW   = 0xFFFFFF55;
    private static final int BG       = 0x88000000;

    private long frameCount = 0;

    public void render(GuiGraphicsExtractor gfx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        frameCount++;
        var font = mc.font;
        int screenW = mc.getWindow().getGuiScaledWidth();
        int screenH = mc.getWindow().getGuiScaledHeight();

        // === Tiny version label top-left ===
        gfx.fill(2, 2, font.width("v50") + 8, 14, BG);
        gfx.text(font, "v50", 5, 4, PURPLE);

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
}
