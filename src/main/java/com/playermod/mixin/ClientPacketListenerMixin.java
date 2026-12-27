package com.playermod.mixin;

import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * v26.1 — CHUNK PACKET ANALYSIS (UNPATCHABLE METHOD #13)
 *
 * Uses FULL REFLECTION for MC 26.3 compatibility — no direct method calls.
 * Intercepts chunk packets, records timing + data size + block entities.
 *
 * UNPATCHABLE: server MUST send chunk data, timing leaks player presence.
 */
@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {

    // Intercept chunk data packets — CORE of Method #13
    @Inject(method = "handleLevelChunkWithLight", at = @At("HEAD"), require = 0)
    private void playermod$onChunkPacket(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        try {
            long arrivalNano = System.nanoTime();

            // ALL access via reflection — MC 26.3 may rename/remove accessors
            int chunkX = 0;
            int chunkZ = 0;
            int dataSize = 0;
            int blockEntityCount = 0;

            // Extract chunkX — try methods first, then fields
            chunkX = extractInt(packet, "getX", "x");
            chunkZ = extractInt(packet, "getZ", "z");

            // Try to get chunk data object for size + block entities
            try {
                Object chunkData = extractObject(packet, "getChunkData", "chunkData");
                if (chunkData != null) {
                    // Extract buffer size
                    try {
                        Object buf = extractObject(chunkData, "getBuffer", null);
                        if (buf instanceof byte[] b) {
                            dataSize = b.length;
                        }
                    } catch (Exception e1) {
                        // Try finding any byte[] field
                        try {
                            for (java.lang.reflect.Field f : chunkData.getClass().getDeclaredFields()) {
                                if (f.getType() == byte[].class) {
                                    f.setAccessible(true);
                                    byte[] b = (byte[]) f.get(chunkData);
                                    if (b != null) dataSize = b.length;
                                    break;
                                }
                            }
                        } catch (Exception ignored) {}
                    }

                    // Extract block entity count
                    try {
                        Object list = extractObject(chunkData, "getBlockEntitiesData", "blockEntitiesData");
                        if (list instanceof java.util.List<?> l) {
                            blockEntityCount = l.size();
                        }
                    } catch (Exception e2) {
                        // Try finding any List field
                        try {
                            for (java.lang.reflect.Field f : chunkData.getClass().getDeclaredFields()) {
                                if (java.util.List.class.isAssignableFrom(f.getType())) {
                                    f.setAccessible(true);
                                    Object list = f.get(chunkData);
                                    if (list instanceof java.util.List<?> l) {
                                        blockEntityCount = l.size();
                                        break;
                                    }
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                }
            } catch (Exception ignored) {}

            // Report to BaseFinder — timing is ALWAYS available
            BaseFinder.getInstance().onChunkPacketReceived(
                chunkX, chunkZ, dataSize, blockEntityCount, arrivalNano
            );
        } catch (Exception ignored) {
            // Safety — never crash from analysis
        }
    }

    /**
     * Extract int value: try named method, then try named field, then try all int fields
     */
    private static int extractInt(Object obj, String methodName, String fieldName) {
        // Try method
        try {
            java.lang.reflect.Method m = obj.getClass().getMethod(methodName);
            return (int) m.invoke(obj);
        } catch (Exception ignored) {}

        // Try getDeclaredMethod (private/protected)
        try {
            java.lang.reflect.Method m = obj.getClass().getDeclaredMethod(methodName);
            m.setAccessible(true);
            return (int) m.invoke(obj);
        } catch (Exception ignored) {}

        // Try field by name
        if (fieldName != null) {
            try {
                java.lang.reflect.Field f = obj.getClass().getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.getInt(obj);
            } catch (Exception ignored) {}
        }

        // Try record accessor (MC 26.3 uses records)
        if (fieldName != null) {
            try {
                java.lang.reflect.Method m = obj.getClass().getMethod(fieldName);
                return (int) m.invoke(obj);
            } catch (Exception ignored) {}
        }

        return 0;
    }

    /**
     * Extract object: try named method, then named field, then scan fields by type
     */
    private static Object extractObject(Object obj, String methodName, String fieldName) {
        // Try method
        try {
            java.lang.reflect.Method m = obj.getClass().getMethod(methodName);
            return m.invoke(obj);
        } catch (Exception ignored) {}

        // Try getDeclaredMethod
        try {
            java.lang.reflect.Method m = obj.getClass().getDeclaredMethod(methodName);
            m.setAccessible(true);
            return m.invoke(obj);
        } catch (Exception ignored) {}

        // Try field by name
        if (fieldName != null) {
            try {
                java.lang.reflect.Field f = obj.getClass().getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(obj);
            } catch (Exception ignored) {}

            // Try record accessor
            try {
                java.lang.reflect.Method m = obj.getClass().getMethod(fieldName);
                return m.invoke(obj);
            } catch (Exception ignored) {}
        }

        return null;
    }

    // Block update hooks kept for anti-cheat stealth
    @Inject(method = "handleBlockUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {}

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onMultiBlockUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {}

    @Inject(method = "handleSoundEvent", at = @At("TAIL"), require = 0)
    private void playermod$onSound(ClientboundSoundPacket packet, CallbackInfo ci) {}
}
