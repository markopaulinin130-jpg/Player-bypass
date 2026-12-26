package com.playermod.mixin;

import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Connection-level packet filter — blocks ALL outgoing packets that
 * reveal Fabric/mod presence to the server.
 *
 * DonutSMP detection chain:
 * - CheatDetector v3.6: flags "vanilla brand + fabric channels" mismatch
 * - AntiSpoof: flags Fabric channel registrations
 * - FakeModBlocker: plugin message channel detection
 *
 * Solution: intercept at Connection.send() — the LOWEST level where all
 * outgoing packets pass through. We filter out Fabric-namespaced custom
 * payloads while letting vanilla payloads through.
 *
 * This replaces the old ClientCommonPacketListenerImpl approach which
 * silently failed (require=0) because the method signature didn't match.
 *
 * Based on NullTrace/OpSec approach: selective channel filtering.
 */
@Mixin(Connection.class)
public class ChannelMixin {

    /** Identifiers that reveal mod presence */
    @Unique
    private static final String[] BLOCKED_IDS = {
        "fabric:", "fabric-", "fabricloader",
        "playermod", "modmenu",
        "quilt:", "forge:", "neoforge:", "fml:"
    };

    /**
     * Intercept Connection.send(Packet) — primary send method.
     * require=0 so it silently skips if signature doesn't match.
     */
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void playermod$filterSend1(Packet<?> packet, CallbackInfo ci) {
        if (playermod$shouldBlock(packet)) ci.cancel();
    }

    /**
     * Intercept Connection.send(Packet, PacketSendListener) — overload.
     */
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void playermod$filterSend2(Packet<?> packet, Object listener, CallbackInfo ci) {
        if (playermod$shouldBlock(packet)) ci.cancel();
    }

    /**
     * Intercept Connection.send(Packet, PacketSendListener, boolean) — 3-arg overload.
     */
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;Z)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void playermod$filterSend3(Packet<?> packet, Object listener, boolean flush, CallbackInfo ci) {
        if (playermod$shouldBlock(packet)) ci.cancel();
    }

    /**
     * Check if an outgoing packet should be blocked.
     * Only blocks custom payload packets that contain mod identifiers.
     * Vanilla payloads (minecraft: namespace) always pass through.
     */
    @Unique
    private static boolean playermod$shouldBlock(Packet<?> packet) {
        try {
            // Quick check: only inspect custom payload packets
            String className = packet.getClass().getSimpleName();
            if (!className.contains("CustomPayload") &&
                !className.contains("ClientboundCustom") &&
                !className.contains("ServerboundCustom")) {
                return false;
            }

            // Extract payload info using multiple strategies
            String info = playermod$extractInfo(packet);
            if (info == null || info.isEmpty()) return false;

            String lower = info.toLowerCase();

            // NEVER block vanilla minecraft: payloads
            // But DO block if vanilla payload CONTAINS fabric data
            // (e.g., minecraft:register with fabric channel names)
            if (lower.contains("minecraft:brand")) return false;
            if (lower.contains("minecraft:register") || lower.contains("minecraft:unregister")) {
                // Channel registration — block only if it contains fabric channels
                for (String blocked : BLOCKED_IDS) {
                    if (lower.contains(blocked)) return true;
                }
                return false;
            }

            // For non-vanilla payloads, check against blocked list
            for (String blocked : BLOCKED_IDS) {
                if (lower.contains(blocked)) return true;
            }

        } catch (Exception ignored) {
            // Safety: never crash the game
        }
        return false;
    }

    /**
     * Extract identifying information from a custom payload packet.
     * Uses reflection to find payload/type/id fields, falls back to toString.
     */
    @Unique
    private static String playermod$extractInfo(Packet<?> packet) {
        try {
            // Strategy 1: Try payload() method (MC 26.x pattern)
            try {
                java.lang.reflect.Method payloadMethod = packet.getClass().getMethod("payload");
                Object payload = payloadMethod.invoke(packet);
                if (payload != null) {
                    // Try type().id() chain on the payload
                    try {
                        java.lang.reflect.Method typeMethod = payload.getClass().getMethod("type");
                        Object type = typeMethod.invoke(payload);
                        if (type != null) {
                            java.lang.reflect.Method idMethod = type.getClass().getMethod("id");
                            Object id = idMethod.invoke(type);
                            if (id != null) return id.toString() + " " + payload.toString();
                        }
                    } catch (Exception e) {
                        // type().id() chain failed, use payload.toString()
                    }
                    return payload.toString();
                }
            } catch (NoSuchMethodException ignored) {}

            // Strategy 2: Try getData() / data() methods
            for (String methodName : new String[]{"getData", "data"}) {
                try {
                    java.lang.reflect.Method m = packet.getClass().getMethod(methodName);
                    Object result = m.invoke(packet);
                    if (result != null) return result.toString();
                } catch (NoSuchMethodException ignored) {}
            }

            // Strategy 3: Fall back to toString()
            return packet.toString();

        } catch (Exception e) {
            try { return packet.toString(); } catch (Exception ex) { return ""; }
        }
    }
}
