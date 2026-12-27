package com.playermod.mixin;

import com.playermod.PlayerMod;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * v20.0 — Simplified. Main entity detection is now in ClientLevelMixin.
 * This mixin is kept minimal for anti-cheat compatibility.
 */
@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {

    // Block update hooks kept for anti-cheat stealth only (no detection logic)
    @Inject(method = "handleBlockUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        // No-op in v20 — detection is entity-ID based now
    }

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onMultiBlockUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        // No-op in v20
    }

    @Inject(method = "handleSoundEvent", at = @At("TAIL"), require = 0)
    private void playermod$onSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        // No-op in v20 — entity ID detection doesn't need sound
    }
}
