package com.playermod.mixin;

import com.playermod.tracker.PacketDetector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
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

            int chunkX = packet.x();
            int chunkZ = packet.z();
            int playerChunkX = mc.player.chunkPosition().x();
            int playerChunkZ = mc.player.chunkPosition().z();

            PacketDetector.getInstance().onChunkPacket(chunkX, chunkZ, playerChunkX, playerChunkZ);
        } catch (Exception ignored) {}
    }
}
