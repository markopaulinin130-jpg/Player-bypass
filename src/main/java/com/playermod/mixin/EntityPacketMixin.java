package com.playermod.mixin;

import com.playermod.tracker.PacketDetector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class EntityPacketMixin {

    /**
     * Intercept entity spawn packets — if an entity spawns far away,
     * something is loading that area (another player).
     */
    @Inject(method = "handleAddEntity", at = @At("HEAD"))
    private void onAddEntity(ClientboundAddEntityPacket packet, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;

            double entityX = packet.getX();
            double entityZ = packet.getZ();
            double playerX = mc.player.getX();
            double playerZ = mc.player.getZ();

            PacketDetector.getInstance().onEntityPacket(entityX, entityZ, playerX, playerZ);
        } catch (Exception ignored) {}
    }

    /**
     * Intercept entity teleport packets — if an entity teleports to
     * a position outside view distance, it hints at player activity there.
     */
    @Inject(method = "handleTeleportEntity", at = @At("HEAD"))
    private void onTeleportEntity(ClientboundTeleportEntityPacket packet, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;

            // TeleportEntityPacket has position data
            double playerX = mc.player.getX();
            double playerZ = mc.player.getZ();

            // Try to get entity position from packet
            // In 26.3 the packet has getX/getZ or position methods
            PacketDetector.getInstance().onEntityPacket(
                packet.getX(), packet.getZ(), playerX, playerZ
            );
        } catch (Exception ignored) {}
    }
}
