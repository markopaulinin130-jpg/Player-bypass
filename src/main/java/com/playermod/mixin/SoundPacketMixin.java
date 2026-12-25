package com.playermod.mixin;

import com.playermod.tracker.SoundDetector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class SoundPacketMixin {

    /**
     * Intercept sound packets — hidden players still cause sounds
     * (mining, footsteps, eating) that the server sends to nearby clients.
     * DonutVanish can disable block detection but sounds often leak.
     */
    @Inject(method = "handleSoundEvent", at = @At("HEAD"))
    private void onSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;

            String soundId = packet.getSound().value().location().toString();
            double sx = packet.getX();
            double sy = packet.getY();
            double sz = packet.getZ();
            double px = mc.player.getX();
            double pz = mc.player.getZ();
            int viewDist = mc.options.renderDistance().get();

            SoundDetector.getInstance().onSoundPacket(soundId, sx, sy, sz, px, pz, viewDist);
        } catch (Exception ignored) {}
    }
}
