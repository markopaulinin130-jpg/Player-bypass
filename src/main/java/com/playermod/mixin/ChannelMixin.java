package com.playermod.mixin;

import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Filters outgoing packets that reveal Fabric/mod presence.
 *
 * DonutSMP + AntiSpoof + CheatDetector detect mods via:
 * 1. Fabric API registers channels like "fabric-networking-api-v1:register"
 * 2. Mod channels reveal installed mods
 *
 * This intercepts outgoing packets and blocks custom payloads
 * that contain Fabric or mod identifiers.
 *
 * Target: ClientCommonPacketListenerImpl.send — the common send method
 * used by both configuration and play phases.
 * require=0 makes it safe if the method signature doesn't match.
 */
@Mixin(ClientCommonPacketListenerImpl.class)
public class ChannelMixin {

    @Inject(method = "send", at = @At("HEAD"), cancellable = true, require = 0)
    private void playermod$filterChannels(Packet<?> packet, CallbackInfo ci) {
        try {
            String className = packet.getClass().getSimpleName();
            // Block Fabric registry sync and custom payload packets that leak mod info
            if (className.contains("CustomPayload")) {
                String packetStr = packet.toString();
                if (packetStr.contains("fabric") ||
                    packetStr.contains("playermod") ||
                    packetStr.contains("modmenu") ||
                    packetStr.contains("fabric-networking") ||
                    packetStr.contains("fabric-registry")) {
                    ci.cancel();
                }
            }
        } catch (Exception ignored) {
            // Safety: never crash on packet inspection failure
        }
    }
}
