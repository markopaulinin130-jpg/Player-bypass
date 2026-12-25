package com.playermod.mixin;

import com.playermod.tracker.TimingAnalyzer;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPingPacket;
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
     * Track keep-alive/ping round trip time.
     * Try multiple method names since MC 26.3 may have renamed them.
     */
    @Inject(method = "handlePing", at = @At("HEAD"))
    private void onPing(ClientboundPingPacket packet, CallbackInfo ci) {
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
