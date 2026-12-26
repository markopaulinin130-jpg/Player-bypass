package com.playermod.mixin;

import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts packets for player detection:
 * 1. Block updates (activity tracking)
 * 2. Sound packets (player sounds below y=0)
 * 3. LIGHT UPDATE PACKETS — KEY DETECTION METHOD
 *    Anti-ESP blocks block data but may NOT block light updates.
 *    When a player places/breaks torches underground, light updates are sent.
 *    This is what Specter's PrimeChunkFinder uses.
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

    // === v19.4: CHUNK LOAD TRACKING ===
    // Track when chunks are loaded so we can ignore initial light data
    @Inject(method = "handleLevelChunkWithLight", at = @At("TAIL"), require = 0)
    private void playermod$onChunkLoad(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            BaseFinder.getInstance().onChunkLoaded(packet.getX(), packet.getZ());
        } catch (Exception ignored) {}
    }

    // === v19.4: LIGHT UPDATE PACKET INTERCEPTION ===
    // THIS IS THE KEY METHOD — what Specter's PrimeChunkFinder uses.
    // Anti-ESP blocks BLOCK data below y=0 but may NOT block light updates.
    // When a player places/breaks a torch underground, the server sends
    // ClientboundLightUpdatePacket with the chunk coordinates.
    // Just RECEIVING a light update for a chunk = player activity there.
    @Inject(method = "handleLightUpdatePacket", at = @At("TAIL"), require = 0)
    private void playermod$onLightUpdate(ClientboundLightUpdatePacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            BaseFinder.getInstance().onLightUpdatePacket(packet.getX(), packet.getZ());
        } catch (Exception ignored) {}
    }
}
