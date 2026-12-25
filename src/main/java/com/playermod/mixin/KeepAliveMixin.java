package com.playermod.mixin;

import com.playermod.tracker.TimingAnalyzer;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundKeepAlivePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class KeepAliveMixin {

    @Unique
    private long playermod_lastKeepAliveTime = 0;

    /**
     * Track keep-alive round trip time.
     * Server lag from hidden player activity causes timing anomalies.
     */
    @Inject(method = "handleKeepAlive", at = @At("HEAD"))
    private void onKeepAlive(ClientboundKeepAlivePacket packet, CallbackInfo ci) {
        try {
            long now = System.currentTimeMillis();
            if (playermod_lastKeepAliveTime > 0) {
                long interval = now - playermod_lastKeepAliveTime;
                TimingAnalyzer.getInstance().onKeepAliveResponse(interval);
            }
            playermod_lastKeepAliveTime = now;
        } catch (Exception ignored) {}
    }
}
