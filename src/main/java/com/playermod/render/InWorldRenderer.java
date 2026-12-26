package com.playermod.render;

import com.playermod.PlayerMod;

/**
 * In-world renderer stub for MC 26.3.
 * All rendering now handled by PlayerESP HUD overlay.
 */
public class InWorldRenderer {

    private static final InWorldRenderer INSTANCE = new InWorldRenderer();
    public static InWorldRenderer getInstance() { return INSTANCE; }

    public void init() {
        System.out.println("[PlayerBypass] InWorldRenderer initialized (HUD-only mode)");
    }
}
