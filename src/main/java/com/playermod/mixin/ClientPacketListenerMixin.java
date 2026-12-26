package com.playermod.mixin;

import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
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

    // Light updates are tracked via block updates of light-emitting blocks
    // (torches, lanterns, redstone lamps, etc.) in BaseFinder.onBlockUpdate()
    // No need for separate light packet interception — block changes are more reliable
}
