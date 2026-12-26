package com.playermod.mixin;

import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts block update packets for:
 * 1. NewChunks fluid detection
 * 2. Block activity tracking
 * 3. Spawner detection from block updates
 * 4. Light-emitting block changes (player signal)
 */
@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {

    @Inject(method = "handleBlockUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            BaseFinder.getInstance().onBlockUpdate(packet.getPos(), packet.getBlockState());
        } catch (Exception ignored) {}
    }

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onMultiBlockUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            packet.runUpdates((BlockPos pos, BlockState state) -> {
                BaseFinder.getInstance().onBlockUpdate(pos, state);
            });
        } catch (Exception ignored) {}
    }

    // === v19.3: SOUND PACKET INTERCEPTION ===
    // Anti-ESP blocks BLOCK data below y=0, but NOT sound packets!
    // Player sounds (footsteps, mining, eating, damage) include EXACT coordinates.
    // If we hear player sounds from below y=0 = 100% PLAYER there.
    @Inject(method = "handleSoundEvent", at = @At("TAIL"), require = 0)
    private void playermod$onSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            BaseFinder.getInstance().onSoundPacket(
                packet.getX(), packet.getY(), packet.getZ(),
                packet.getSound().value().location().getPath()
            );
        } catch (Exception ignored) {}
    }
}
