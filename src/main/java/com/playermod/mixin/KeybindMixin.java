package com.playermod.mixin;

import com.playermod.anticheat.TranslationGuard;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.KeybindContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * Prevents keybind-based mod detection (MC-265322 KEYBIND mode).
 *
 * DonutSMP's CheckHacks checks for non-vanilla keybinds like
 * "key.meteor.openGui" or "key.freecam.toggle". When a sign editor is active,
 * this mixin makes non-vanilla keybinds return their raw name string,
 * which is what a vanilla client returns for unregistered keybinds.
 *
 * Uses the ContentConsumer visitor — the standard Component visitor pattern
 * that definitely exists in all MC versions.
 */
@Mixin(KeybindContents.class)
public class KeybindMixin {

    @Shadow @Final private String name;

    /**
     * Intercept the keybind content visitor.
     * During sign editing, non-vanilla keybinds return the raw keybind name
     * (e.g., "key.playermod.toggle") instead of the resolved display string
     * (e.g., "Right Shift"). This matches vanilla behavior for unknown keybinds.
     */
    @Inject(method = "visit(Lnet/minecraft/network/chat/FormattedText$ContentConsumer;)Ljava/util/Optional;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private <T> void playermod$blockModKeybind(
            net.minecraft.network.chat.FormattedText.ContentConsumer<T> consumer,
            CallbackInfoReturnable<Optional<T>> cir) {
        if (TranslationGuard.isSignEditing() && !TranslationGuard.isVanillaKeybind(name)) {
            // Return raw keybind name — same as what vanilla returns for unknown keybinds
            cir.setReturnValue(consumer.accept(name));
        }
    }
}
