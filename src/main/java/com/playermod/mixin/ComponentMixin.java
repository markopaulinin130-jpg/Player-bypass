package com.playermod.mixin;

import com.playermod.anticheat.TranslationGuard;
import net.minecraft.client.resources.language.ClientLanguage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Prevents the Sign Translation Vulnerability (MC-265322) from detecting mods.
 *
 * DonutSMP's anti-cheat sends fake signs with mod translation keys.
 * When a sign editor is open, non-vanilla translation keys are made to return
 * their fallback/default value, identical to what a vanilla client returns.
 *
 * Target: ClientLanguage.getOrDefault — the lowest-level translation lookup.
 * This covers ALL translation resolution including nested components.
 */
@Mixin(ClientLanguage.class)
public class ComponentMixin {

    /**
     * Intercept translation lookup with fallback parameter.
     * During sign editing, non-vanilla keys return their fallback text,
     * making the client indistinguishable from vanilla.
     */
    @Inject(method = "getOrDefault", at = @At("HEAD"), cancellable = true)
    private void playermod$blockModTranslation(String key, String defaultValue,
                                                CallbackInfoReturnable<String> cir) {
        if (TranslationGuard.isSignEditing() && !TranslationGuard.isVanillaKey(key)) {
            // Return the fallback — this is what a vanilla client returns
            // for unknown (mod-specific) translation keys
            cir.setReturnValue(defaultValue != null ? defaultValue : key);
        }
    }
}
