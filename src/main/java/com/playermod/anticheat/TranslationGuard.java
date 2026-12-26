package com.playermod.anticheat;

import java.util.Set;

/**
 * TranslationGuard — protects against MC-265322 sign translation vulnerability.
 *
 * DonutSMP's anti-cheat sends fake signs with mod-specific translation keys:
 * - TRANSLATE mode: checks keys like "sodium.option_impact.low", "playermod.xxx"
 * - KEYBIND mode: checks keys like "key.playermod.toggle", "key.meteor.openGui"
 * - METEOR mode: Meteor-client specific detection
 *
 * This guard tracks when the sign editor is open and blocks non-vanilla
 * translation/keybind resolution, returning fallback text instead.
 * Result: server sees identical response to a vanilla client.
 */
public class TranslationGuard {

    private static volatile boolean signEditing = false;
    private static volatile long guardDownTick = -1;
    private static volatile long currentTick = 0;

    // Grace period: keep guard up for 5 ticks after sign close
    // DonutSMP opens/closes in same tick, so this covers edge cases
    private static final int GUARD_GRACE_TICKS = 5;

    // === Vanilla namespace prefixes (never block these) ===
    private static final String[] VANILLA_KEY_PREFIXES = {
        "block.", "item.", "entity.", "biome.", "effect.", "enchantment.",
        "container.", "commands.", "argument.", "chat.", "death.",
        "deathScreen.", "demo.", "difficulty.", "disconnect.", "event.",
        "gameMode.", "gui.", "inventory.", "itemGroup.", "key.",
        "language.", "lanServer.", "menu.", "merchant.", "mount.",
        "multiplayer.", "narrator.", "options.", "parsing.", "particle.",
        "potion.", "recipe.", "record.", "resourcePack.", "screenshot.",
        "selectServer.", "selectWorld.", "soundCategory.", "spectatorMenu.",
        "stat.", "structure_block.", "subtitles.", "tile.", "translation.",
        "tutorial.", "addServer.", "advMode.", "attribute.", "book.",
        "build.", "createWorld.", "dataPack.", "debug.", "flat_world_preset.",
        "filled_map.", "generator.", "gamerule.", "hang_up.", "jigsaw_block.",
        "lectern.", "mco.", "mcoServer.", "pack.", "permissions.",
        "realms.", "recipe_book.", "sign.", "sleep.", "slot.",
        "telemetry.", "title.",
        // MC 26.x additions
        "accessibility.", "bundle.", "painting.", "trim.",
        "advancements.", "advancement.", "color.", "instrument.",
        "trial_spawner.", "vault.", "wolf.",
    };

    // Vanilla keybind prefixes — real MC keybinds
    private static final String[] VANILLA_KEYBIND_PREFIXES = {
        "key.attack", "key.use", "key.forward", "key.left",
        "key.back", "key.right", "key.jump", "key.sneak",
        "key.sprint", "key.drop", "key.inventory", "key.chat",
        "key.playerlist", "key.pickItem", "key.command",
        "key.socialInteractions", "key.screenshot", "key.togglePerspective",
        "key.smoothCamera", "key.fullscreen", "key.spectatorOutlines",
        "key.swapOffhand", "key.saveToolbarActivator",
        "key.loadToolbarActivator", "key.advancements",
        "key.hotbar.", // key.hotbar.1 through key.hotbar.9
        "key.categories.",
    };

    public static void setSignEditing(boolean editing) {
        signEditing = editing;
        if (editing) {
            guardDownTick = -1; // Cancel any scheduled guard-down
        }
    }

    public static void scheduleGuardDown() {
        // Don't turn off immediately — keep guard up for grace period
        guardDownTick = currentTick + GUARD_GRACE_TICKS;
    }

    /**
     * Called every client tick to manage guard timing.
     */
    public static void tick() {
        currentTick++;
        if (guardDownTick > 0 && currentTick >= guardDownTick) {
            signEditing = false;
            guardDownTick = -1;
        }
    }

    /**
     * Returns true if sign editing protection is active.
     * During this time, non-vanilla translations/keybinds return fallback.
     */
    public static boolean isSignEditing() {
        return signEditing || (guardDownTick > 0 && currentTick < guardDownTick);
    }

    /**
     * Check if a translation key belongs to vanilla Minecraft.
     * Non-vanilla keys (from mods like playermod, sodium, meteor, etc.)
     * will NOT be resolved during sign editing.
     */
    public static boolean isVanillaKey(String key) {
        if (key == null) return true;
        for (String prefix : VANILLA_KEY_PREFIXES) {
            if (key.startsWith(prefix)) return true;
        }
        // Also allow keys that start with "minecraft."
        if (key.startsWith("minecraft.")) return true;
        return false;
    }

    /**
     * Check if a keybind name belongs to vanilla Minecraft.
     * Non-vanilla keybinds (like key.playermod.toggle) will NOT be
     * resolved during sign editing.
     */
    public static boolean isVanillaKeybind(String name) {
        if (name == null) return true;
        for (String prefix : VANILLA_KEYBIND_PREFIXES) {
            if (name.startsWith(prefix)) return true;
        }
        return false;
    }
}
