package com.playermod.mixin;

import net.minecraft.client.ClientBrandRetriever;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Spoofs client brand to "vanilla" — prevents brand-based mod detection.
 *
 * DonutSMP + AntiSpoof + CheatDetector + BrandBlock all check the
 * minecraft:brand custom payload. Fabric changes it to "fabric",
 * which instantly flags modded client.
 *
 * This makes it return "vanilla" — identical to unmodified MC.
 * Based on OpSec/NullTrace/ld-debrand approach.
 */
@Mixin(ClientBrandRetriever.class)
public class ClientBrandMixin {

    @Inject(method = "getClientModName", at = @At("HEAD"), cancellable = true)
    private static void playermod$spoofBrand(CallbackInfoReturnable<String> cir) {
        cir.setReturnValue("vanilla");
    }
}
