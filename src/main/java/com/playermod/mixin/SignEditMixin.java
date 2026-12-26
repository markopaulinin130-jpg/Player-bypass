package com.playermod.mixin;

import com.playermod.anticheat.TranslationGuard;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks when the sign editor is open so TranslationGuard knows when
 * to suppress non-vanilla translation/keybind resolution.
 *
 * DonutSMP opens and closes the sign editor in a SINGLE TICK.
 * We need to detect both the open and the close to protect during
 * the entire sign editing lifetime.
 */
@Mixin(AbstractSignEditScreen.class)
public class SignEditMixin {

    @Inject(method = "init", at = @At("HEAD"))
    private void playermod$onSignOpen(CallbackInfo ci) {
        TranslationGuard.setSignEditing(true);
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void playermod$onSignClose(CallbackInfo ci) {
        // Keep guard up for a few more ticks to cover same-tick open/close
        TranslationGuard.scheduleGuardDown();
    }
}
