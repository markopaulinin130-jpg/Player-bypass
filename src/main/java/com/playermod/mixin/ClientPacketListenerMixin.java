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
 * v26.0 — CHUNK PACKET ANALYSIS (UNPATCHABLE METHOD #13)
 *
 * Intercepts ClientboundLevelChunkWithLightPacket BEFORE processing.
 * Records arrival time (nanoTime) and estimates data size via reflection.
 *
 * UNPATCHABLE: server MUST send chunk data, timing leaks player presence.
 */
@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {

    // Intercept chunk data packets — CORE of Method #13
    @Inject(method = "handleLevelChunkWithLight", at = @At("HEAD"), require = 0)
    private void playermod$onChunkPacket(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        try {
            int chunkX = packet.getX();
            int chunkZ = packet.getZ();
            long arrivalNano = System.nanoTime();

            // Try to extract data size and block entity count via reflection
            // These fields exist in all MC versions with this packet
            int dataSize = 0;
            int blockEntityCount = 0;

            try {
                ClientboundLevelChunkPacketData chunkData = packet.getChunkData();
                if (chunkData != null) {
                    // Try getBuffer() — returns byte[] of chunk section data
                    try {
                        java.lang.reflect.Method getBuffer = chunkData.getClass().getMethod("getBuffer");
                        byte[] buf = (byte[]) getBuffer.invoke(chunkData);
                        if (buf != null) dataSize = buf.length;
                    } catch (Exception e1) {
                        // Try direct field access
                        try {
                            for (java.lang.reflect.Field f : chunkData.getClass().getDeclaredFields()) {
                                if (f.getType() == byte[].class) {
                                    f.setAccessible(true);
                                    byte[] buf = (byte[]) f.get(chunkData);
                                    if (buf != null) dataSize = buf.length;
                                    break;
                                }
                            }
                        } catch (Exception ignored) {}
                    }

                    // Try to get block entity count
                    try {
                        java.lang.reflect.Method getBE = chunkData.getClass().getMethod("getBlockEntitiesData");
                        Object list = getBE.invoke(chunkData);
                        if (list instanceof java.util.List<?> l) blockEntityCount = l.size();
                    } catch (Exception e2) {
                        // Try blockEntitiesData field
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
            } catch (Exception ignored) {
                // getChunkData() may not exist in some versions
            }

            // Report to BaseFinder — timing is always available even if size extraction fails
            BaseFinder.getInstance().onChunkPacketReceived(
                chunkX, chunkZ, dataSize, blockEntityCount, arrivalNano
            );
        } catch (Exception ignored) {
            // Safety — never crash from analysis
        }
    }

    // Block update hooks kept for anti-cheat stealth
    @Inject(method = "handleBlockUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {}

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onMultiBlockUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {}

    @Inject(method = "handleSoundEvent", at = @At("TAIL"), require = 0)
    private void playermod$onSound(ClientboundSoundPacket packet, CallbackInfo ci) {}
}
