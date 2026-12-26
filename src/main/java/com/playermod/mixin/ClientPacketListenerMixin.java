package com.playermod.mixin;

import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts packets for:
 * 1. Block updates — NewChunks, activity, spawner detection
 * 2. Light updates — player detection (torches, redstone = light changes)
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

    @Inject(method = "handleLightUpdatePacket", at = @At("TAIL"), require = 0)
    private void playermod$onLightUpdate(ClientboundLightUpdatePacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            // Light updates contain sky and block light changes
            // Block light changes are caused by players (placing/breaking torches, redstone, etc.)
            var lightData = packet.getLightData();
            boolean hasBlockChanges = !lightData.getBlockYMask().isEmpty();
            boolean hasSkyChanges = !lightData.getSkyYMask().isEmpty();
            BaseFinder.getInstance().onLightUpdate(packet.getX(), packet.getZ(), hasSkyChanges, hasBlockChanges);
        } catch (Exception ignored) {}
    }
}
