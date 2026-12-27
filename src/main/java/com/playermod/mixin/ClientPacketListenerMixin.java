package com.playermod.mixin;

import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.*;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts packets for player detection:
 * 1. Block updates (activity tracking)
 * 2. Sound packets (player sounds below y=0)
 * 3. LIGHT UPDATE PACKETS — KEY DETECTION METHOD
 *    Anti-ESP blocks block data but may NOT block light updates.
 *    When a player places/breaks torches underground, light updates are sent.
 *    This is what Specter's PrimeChunkFinder uses.
 */
@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {

    @Inject(method = "handleBlockUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            BaseFinder.getInstance().onBlockUpdate(packet.getPos(), packet.getBlockState());
        } catch (Exception ignored) {}
    }

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onMultiBlockUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            packet.runUpdates((BlockPos pos, BlockState state) -> {
                BaseFinder.getInstance().onBlockUpdate(pos, state);
            });
        } catch (Exception ignored) {}
    }

    // === v19.3: SOUND PACKET INTERCEPTION ===
    @Inject(method = "handleSoundEvent", at = @At("TAIL"), require = 0)
    private void playermod$onSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            BaseFinder.getInstance().onSoundPacket(
                packet.getX(), packet.getY(), packet.getZ(),
                packet.getSound().value().location().getPath()
            );
        } catch (Exception ignored) {}
    }

    // === v19.8: ENTITY PACKET INTERCEPTION ===
    // Anti-ESP blocks BLOCKS below y=0 but may NOT block ENTITIES.
    // Bases have armor stands, item frames, villagers, animals, minecarts.
    // If we see ANY entity below y=0, something is there.
    @Inject(method = "handleAddEntity", at = @At("TAIL"), require = 0)
    private void playermod$onAddEntity(ClientboundAddEntityPacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            double y = getDoubleField(packet, "y");
            if (y < 0) {
                double x = getDoubleField(packet, "x");
                double z = getDoubleField(packet, "z");
                String type = "";
                try {
                    // Try to get entity type name
                    Object entityType = packet.getType();
                    if (entityType != null) {
                        type = entityType.toString();
                    }
                } catch (Exception ignored) {}
                BaseFinder.getInstance().onEntityBelowY0(x, y, z, type);
            }
        } catch (Exception ignored) {}
    }

    // === v19.4: CHUNK LOAD TRACKING ===
    @Inject(method = "handleLevelChunkWithLight", at = @At("TAIL"), require = 0)
    private void playermod$onChunkLoad(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            int cx = getIntField(packet, "x", "chunkX");
            int cz = getIntField(packet, "z", "chunkZ");
            BaseFinder.getInstance().onChunkLoaded(cx, cz);
        } catch (Exception ignored) {}
    }

    // === v19.4: LIGHT UPDATE PACKET — KEY DETECTION ===
    // Anti-ESP blocks block data below y=0 but may NOT block light updates.
    // When a player places/breaks torches underground, server sends light packets.
    @Inject(method = "handleLightUpdatePacket", at = @At("TAIL"), require = 0)
    private void playermod$onLightUpdate(ClientboundLightUpdatePacket packet, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            int cx = getIntField(packet, "x", "chunkX");
            int cz = getIntField(packet, "z", "chunkZ");
            BaseFinder.getInstance().onLightUpdatePacket(cx, cz);
        } catch (Exception ignored) {}
    }

    private static double getDoubleField(Object obj, String name) throws Exception {
        try {
            java.lang.reflect.Field f = obj.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.getDouble(obj);
        } catch (NoSuchFieldException ignored) {}
        try {
            String getter = "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
            java.lang.reflect.Method m = obj.getClass().getDeclaredMethod(getter);
            return (double) m.invoke(obj);
        } catch (NoSuchMethodException ignored) {}
        try {
            java.lang.reflect.Method m = obj.getClass().getDeclaredMethod(name);
            return (double) m.invoke(obj);
        } catch (NoSuchMethodException ignored) {}
        throw new RuntimeException("No double field: " + name);
    }

    // MC 26.3 packet field names may vary — try multiple names via reflection
    private static int getIntField(Object obj, String... names) throws Exception {
        for (String name : names) {
            try {
                java.lang.reflect.Field f = obj.getClass().getDeclaredField(name);
                f.setAccessible(true);
                return f.getInt(obj);
            } catch (NoSuchFieldException ignored) {}
        }
        // Last resort: try getter methods
        for (String name : names) {
            try {
                String getter = "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
                java.lang.reflect.Method m = obj.getClass().getDeclaredMethod(getter);
                return (int) m.invoke(obj);
            } catch (NoSuchMethodException ignored) {}
            try {
                // Record-style accessor
                java.lang.reflect.Method m = obj.getClass().getDeclaredMethod(name);
                return (int) m.invoke(obj);
            } catch (NoSuchMethodException ignored) {}
        }
        throw new RuntimeException("No field found");
    }
}
