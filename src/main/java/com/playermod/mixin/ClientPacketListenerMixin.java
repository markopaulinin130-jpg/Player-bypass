package com.playermod.mixin;

import com.playermod.tracker.PacketDetector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {

    /**
     * Intercept chunk data packets — the main detection method.
     * If we receive a chunk outside our view distance, another player is loading it.
     */
    @Inject(method = "handleLevelChunkWithLight", at = @At("HEAD"))
    private void onChunkData(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;

            int chunkX = packet.getX();
            int chunkZ = packet.getZ();
            int playerChunkX = mc.player.chunkPosition().x();
            int playerChunkZ = mc.player.chunkPosition().z();

            PacketDetector.getInstance().onChunkPacket(chunkX, chunkZ, playerChunkX, playerChunkZ);
        } catch (Exception ignored) {}
    }

    /**
     * Intercept single block updates — if blocks change outside view distance,
     * a player is there modifying blocks.
     */
    @Inject(method = "handleBlockUpdate", at = @At("HEAD"))
    private void onBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;

            BlockPos pos = packet.getPos();
            int playerChunkX = mc.player.chunkPosition().x();
            int playerChunkZ = mc.player.chunkPosition().z();

            PacketDetector.getInstance().onBlockUpdate(pos.getX(), pos.getZ(), playerChunkX, playerChunkZ);
        } catch (Exception ignored) {}
    }

    /**
     * Intercept multi-block updates in a section.
     */
    @Inject(method = "handleChunkBlocksUpdate", at = @At("HEAD"))
    private void onSectionBlocksUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;

            // SectionPos from the packet gives us the chunk coordinates
            int playerChunkX = mc.player.chunkPosition().x();
            int playerChunkZ = mc.player.chunkPosition().z();

            // We can't easily get the section pos without reflection, so we'll rely on
            // the block positions from the forEach
            packet.runUpdates((pos, state) -> {
                PacketDetector.getInstance().onBlockUpdate(pos.getX(), pos.getZ(), playerChunkX, playerChunkZ);
            });
        } catch (Exception ignored) {}
    }

    /**
     * Capture the server's view distance when it's sent to us.
     */
    @Inject(method = "handleSetChunkCacheRadius", at = @At("HEAD"))
    private void onSetViewDistance(ClientboundSetChunkCacheRadiusPacket packet, CallbackInfo ci) {
        try {
            PacketDetector.getInstance().setServerViewDistance(packet.getRadius());
        } catch (Exception ignored) {}
    }
}
