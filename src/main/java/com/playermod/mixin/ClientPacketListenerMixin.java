package com.playermod.mixin;

import com.playermod.PlayerMod;
import com.playermod.scanner.ChunkPacketSizeBypass;
import com.playermod.scanner.BlockUpdateLeakBypass;
import com.playermod.scanner.ChunkLoadTimingBypass;
import com.playermod.scanner.GameTickBypass;
import com.playermod.scanner.KeepAliveLatencyBypass;
import com.playermod.scanner.LightBypass;
import com.playermod.scanner.PacketPlayerFinder;
import com.playermod.scanner.ParticleLeakBypass;
import com.playermod.scanner.SoundPatternBypass;
import com.playermod.scanner.EntityIdGapBypass;
import com.playermod.scanner.StationaryChunkBypass;
import com.playermod.scanner.TablistBypass;
import com.playermod.scanner.PacketRateBypass;
import com.playermod.scanner.ChunkRemaskBypass;
import com.playermod.scanner.ServerResponseBypass;
import com.playermod.scanner.MobTracker;
// NetherRoofAnalyzer import removed in v54.1
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.network.protocol.common.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.BitSet;
import java.util.List;

/**
 * v27.0 — 15-METHOD PACKET INTERCEPTION
 *
 * Uses FULL REFLECTION for MC 26.3 compatibility — no direct method calls.
 * Intercepts:
 *   - Chunk packets: timing + data size + block entities (Method #13) + ChunkLoadTimingBypass (v47)
 *   - Block destruction packets: mining cracks below y=0 = player mining (Method #14)
 *   - Sound packets: sounds below y=0 = player activity (Method #14 bonus) + SoundPatternBypass (v47)
 *   - Particle packets: particle leak detection (v47 ParticleLeakBypass)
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

            // ===== CHUNK PACKET SIZE BYPASS: Feed raw metrics =====
            ChunkPacketSizeBypass.getInstance().onChunkData(chunkX, chunkZ, dataSize, blockEntityCount);

            // ===== CHUNK LOAD TIMING BYPASS (v47): Feed arrival time + size =====
            ChunkLoadTimingBypass.getInstance().onChunkArrival(chunkX, chunkZ, dataSize, arrivalNano);

            // ===== STATIONARY CHUNK BYPASS (v48.1): Feed chunk load events =====
            StationaryChunkBypass.getInstance().onChunkLoad(chunkX, chunkZ);

            // ===== PACKET RATE BYPASS (v49): Count incoming packet =====
            PacketRateBypass.getInstance().onPacketReceived();

            // ===== CHUNK REMASK BYPASS (v49): Feed chunk data hash for remask detection =====
            int chunkHash = dataSize * 31 + blockEntityCount;
            int sectionCount = 0;
            try {
                Minecraft mc2 = Minecraft.getInstance();
                if (mc2.level != null) sectionCount = mc2.level.getSectionsCount();
            } catch (Exception ignored2) {}
            ChunkRemaskBypass.getInstance().onChunkData(chunkX, chunkZ, chunkHash, sectionCount, blockEntityCount > 0);

            // ===== LIGHT BYPASS: Extract sky light data from chunk packet =====
            extractAndFeedLight(packet, chunkX, chunkZ);
        } catch (Exception ignored) {
            // Safety — never crash from analysis
        }
    }

    // ===== LIGHT UPDATE PACKET (standalone light updates) =====
    @Inject(method = "handleLightUpdatePacket", at = @At("TAIL"), require = 0)
    private void playermod$onLightUpdate(ClientboundLightUpdatePacket packet, CallbackInfo ci) {
        try {
            int chunkX = extractInt(packet, "getX", "x");
            int chunkZ = extractInt(packet, "getZ", "z");
            feedLightData(packet, chunkX, chunkZ);
        } catch (Exception ignored) {}
    }

    /**
     * Extract light data from chunk+light packet and feed to LightBypass
     */
    private void extractAndFeedLight(ClientboundLevelChunkWithLightPacket packet, int chunkX, int chunkZ) {
        try {
            // Get the light data object
            Object lightData = extractObject(packet, "getLightData", "lightData");
            if (lightData == null) return;
            feedLightDataFromObj(lightData, chunkX, chunkZ);
        } catch (Exception ignored) {}
    }

    /**
     * Extract light data from standalone light update packet
     */
    private void feedLightData(ClientboundLightUpdatePacket packet, int chunkX, int chunkZ) {
        try {
            Object lightData = extractObject(packet, "getLightData", "lightData");
            if (lightData == null) return;
            feedLightDataFromObj(lightData, chunkX, chunkZ);
        } catch (Exception ignored) {}
    }

    /**
     * Feed light data object to LightBypass scanner
     */
    @SuppressWarnings("unchecked")
    private void feedLightDataFromObj(Object lightData, int chunkX, int chunkZ) {
        try {
            // Extract sky masks and updates from ClientboundLightUpdatePacketData
            BitSet skyMask = null;
            BitSet emptySkyMask = null;
            List<byte[]> skyUpdates = null;

            // getSkyYMask()
            try {
                Object obj = extractObject(lightData, "getSkyYMask", "skyYMask");
                if (obj instanceof BitSet bs) skyMask = bs;
            } catch (Exception ignored) {}

            // getEmptySkyYMask()
            try {
                Object obj = extractObject(lightData, "getEmptySkyYMask", "emptySkyYMask");
                if (obj instanceof BitSet bs) emptySkyMask = bs;
            } catch (Exception ignored) {}

            // getSkyUpdates()
            try {
                Object obj = extractObject(lightData, "getSkyUpdates", "skyUpdates");
                if (obj instanceof List<?> list) skyUpdates = (List<byte[]>) list;
            } catch (Exception ignored) {}

            if (skyMask == null || skyUpdates == null) return;
            if (emptySkyMask == null) emptySkyMask = new BitSet();

            // Get world section info
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc.level;
            if (level == null) return;

            int sectionCount = level.getSectionsCount();
            int bottomSectionY = level.getMinSectionY();

            // Feed to LightBypass!
            LightBypass.getInstance().onLightData(
                chunkX, chunkZ,
                skyMask, emptySkyMask, skyUpdates,
                sectionCount, bottomSectionY
            );
        } catch (Exception ignored) {}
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

    // ==========================================
    // METHOD #14: BLOCK DESTRUCTION PACKET (MINING CRACKS)
    // When a player mines a block, server sends destruction progress
    // to all nearby players. If the block is below y=0, it means
    // someone is ACTIVELY MINING underground — instant player detection.
    // This is from Sober Client's "Player Finder" method.
    // ==========================================

    @Inject(method = "handleBlockDestruction", at = @At("TAIL"), require = 0)
    private void playermod$onBlockDestruction(ClientboundBlockDestructionPacket packet, CallbackInfo ci) {
        try {
            // Extract position via reflection
            Object blockPos = null;
            int entityId = 0;
            int progress = 0;

            // Try getPos() / pos field for BlockPos
            blockPos = extractObject(packet, "getPos", "pos");
            // Try getId() / id for entity ID doing the mining
            entityId = extractInt(packet, "getId", "id");
            // Try getProgress() / progress for destruction stage (0-9, -1 = cancel)
            progress = extractInt(packet, "getProgress", "progress");

            if (blockPos != null) {
                // Extract Y coordinate from BlockPos
                int blockY = 0;
                try {
                    blockY = extractInt(blockPos, "getY", "y");
                } catch (Exception ignored) {}

                // Extract X and Z for chunk position
                int blockX = 0;
                int blockZ = 0;
                try {
                    blockX = extractInt(blockPos, "getX", "x");
                    blockZ = extractInt(blockPos, "getZ", "z");
                } catch (Exception ignored) {}

                // Forward block destruction to PacketPlayerFinder as BLOCK_BREAK
                if (blockY < 0 && progress >= 0) {
                    PacketPlayerFinder.getInstance().onBlockUpdate(blockX, blockY, blockZ, "block_destruction", null);
                }
            }
        } catch (Exception ignored) {
            // Safety — never crash
        }
    }

    // ==========================================
    // SOUND PACKET INTERCEPTION
    // Sounds below y=0 can leak player activity
    // (footsteps, mining, placing blocks, eating, etc.)
    // ==========================================

    @Inject(method = "handleSoundEvent", at = @At("TAIL"), require = 0)
    private void playermod$onSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        try {
            // Extract sound position — sounds have double x, y, z
            double soundX = 0, soundY = 0, soundZ = 0;

            // Try getX/getY/getZ methods
            try {
                java.lang.reflect.Method mx = packet.getClass().getMethod("getX");
                soundX = ((Number) mx.invoke(packet)).doubleValue();
                java.lang.reflect.Method my = packet.getClass().getMethod("getY");
                soundY = ((Number) my.invoke(packet)).doubleValue();
                java.lang.reflect.Method mz = packet.getClass().getMethod("getZ");
                soundZ = ((Number) mz.invoke(packet)).doubleValue();
            } catch (Exception e1) {
                // Try field access
                try {
                    for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                        f.setAccessible(true);
                        if (f.getType() == double.class) {
                            String name = f.getName().toLowerCase();
                            if (name.contains("x") && soundX == 0) soundX = f.getDouble(packet);
                            else if (name.contains("y") && soundY == 0) soundY = f.getDouble(packet);
                            else if (name.contains("z") && soundZ == 0) soundZ = f.getDouble(packet);
                        }
                    }
                } catch (Exception ignored) {}
            }

            // v49: count packet
            PacketRateBypass.getInstance().onPacketReceived();

            // Forward ALL sounds to PacketPlayerFinder
            if (soundX != 0 || soundZ != 0) {
                String soundId = "unknown";
                try {
                    // Get sound event ID
                    var soundMethod = packet.getClass().getMethod("getSound");
                    var soundObj = soundMethod.invoke(packet);
                    if (soundObj != null) {
                        // Try to get the location/key from the sound event
                        try {
                            var locMethod = soundObj.getClass().getMethod("location");
                            var loc = locMethod.invoke(soundObj);
                            if (loc != null) soundId = loc.toString();
                        } catch (Exception e2) {
                            try {
                                var keyMethod = soundObj.getClass().getMethod("getLocation");
                                var key = keyMethod.invoke(soundObj);
                                if (key != null) soundId = key.toString();
                            } catch (Exception ignored2) {
                                soundId = soundObj.toString();
                            }
                        }
                    }
                } catch (Exception ignored3) {}
                PacketPlayerFinder.getInstance().onSoundPacket(soundX, soundY, soundZ, soundId);

                // ===== SOUND PATTERN BYPASS (v47): Feed sound for pattern analysis =====
                SoundPatternBypass.getInstance().onSoundPacket(soundX, soundY, soundZ, soundId);
            }
        } catch (Exception ignored) {}
    }

    // ==========================================
    // PARTICLE PACKET INTERCEPTION (v47 ParticleLeakBypass)
    // Particles are NOT hidden by anti-entity plugins!
    // Campfire smoke, enchanting, portal, redstone particles leak.
    // ==========================================

    @Inject(method = "handleParticleEvent", at = @At("TAIL"), require = 0)
    private void playermod$onParticle(ClientboundLevelParticlesPacket packet, CallbackInfo ci) {
        try {
            double px = 0, py = 0, pz = 0;
            int count = 1;
            String particleId = "unknown";

            // Extract position via reflection
            try {
                java.lang.reflect.Method mx = packet.getClass().getMethod("getX");
                px = ((Number) mx.invoke(packet)).doubleValue();
                java.lang.reflect.Method my = packet.getClass().getMethod("getY");
                py = ((Number) my.invoke(packet)).doubleValue();
                java.lang.reflect.Method mz = packet.getClass().getMethod("getZ");
                pz = ((Number) mz.invoke(packet)).doubleValue();
            } catch (Exception e1) {
                try {
                    for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                        f.setAccessible(true);
                        if (f.getType() == double.class) {
                            String name = f.getName().toLowerCase();
                            if (name.contains("x") && px == 0) px = f.getDouble(packet);
                            else if (name.contains("y") && py == 0) py = f.getDouble(packet);
                            else if (name.contains("z") && pz == 0) pz = f.getDouble(packet);
                        }
                    }
                } catch (Exception ignored) {}
            }

            // Extract count
            try {
                count = extractInt(packet, "getCount", "count");
            } catch (Exception ignored) {}

            // Extract particle type name
            try {
                var particleMethod = packet.getClass().getMethod("getParticle");
                var particleObj = particleMethod.invoke(packet);
                if (particleObj != null) {
                    try {
                        var typeMethod = particleObj.getClass().getMethod("getType");
                        var typeObj = typeMethod.invoke(particleObj);
                        if (typeObj != null) {
                            // Try to get registry key from particle type
                            try {
                                var keyMethod = typeObj.getClass().getMethod("key");
                                var key = keyMethod.invoke(typeObj);
                                if (key != null) {
                                    try {
                                        var idMethod = key.getClass().getMethod("identifier");
                                        var id = idMethod.invoke(key);
                                        if (id != null) particleId = id.toString();
                                    } catch (Exception e3) {
                                        particleId = key.toString();
                                    }
                                }
                            } catch (Exception e2) {
                                particleId = typeObj.toString();
                            }
                        }
                    } catch (Exception e2) {
                        particleId = particleObj.toString();
                    }
                }
            } catch (Exception ignored) {}

            // Clean up namespace prefix
            if (particleId.contains(":")) {
                particleId = particleId.substring(particleId.lastIndexOf(':') + 1);
            }

            // v49: count packet
            PacketRateBypass.getInstance().onPacketReceived();

            // Feed to ParticleLeakBypass + PacketPlayerFinder (v54)
            if (px != 0 || pz != 0) {
                ParticleLeakBypass.getInstance().onParticlePacket(px, py, pz, particleId, count);
                PacketPlayerFinder.getInstance().onParticlePacket(px, py, pz, particleId);
            }
        } catch (Exception ignored) {}
    }

    // Block update — handled by playermod$onBlockUpdateLeak below (v48)

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onMultiBlockUpdate(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        try {
            // Extract section position for BlockUpdateLeakBypass
            int sectionX = 0, sectionY = 0, sectionZ = 0;
            int count = 0;
            try {
                // Try to get section pos
                Object sectionPos = extractObject(packet, "sectionPos", "sectionPos");
                if (sectionPos != null) {
                    sectionX = extractInt(sectionPos, "x", "x");
                    sectionY = extractInt(sectionPos, "y", "y");
                    sectionZ = extractInt(sectionPos, "z", "z");
                }
            } catch (Exception ignored) {}

            // Count changes
            try {
                for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                    if (f.getType().isArray()) {
                        f.setAccessible(true);
                        Object arr = f.get(packet);
                        if (arr != null) {
                            count = java.lang.reflect.Array.getLength(arr);
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {}

            if (count > 0) {
                BlockUpdateLeakBypass.getInstance().onMultiBlockUpdate(sectionX, sectionY, sectionZ, count);
            }

            // v49: count packet
            PacketRateBypass.getInstance().onPacketReceived();
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v48: KEEPALIVE LATENCY BYPASS
    // Monitor KeepAlive round-trip time — near farms/bases
    // the server processes more and latency increases.
    // COMPLETELY UNPATCHABLE — inherent to networking.
    // ==========================================

    @Inject(method = "handleKeepAlive", at = @At("HEAD"), require = 0)
    private void playermod$onKeepAlive(ClientboundKeepAlivePacket packet, CallbackInfo ci) {
        try {
            long id = 0;
            try {
                java.lang.reflect.Method m = packet.getClass().getMethod("getId");
                id = ((Number) m.invoke(packet)).longValue();
            } catch (Exception e1) {
                try {
                    java.lang.reflect.Method m = packet.getClass().getMethod("id");
                    id = ((Number) m.invoke(packet)).longValue();
                } catch (Exception e2) {
                    for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                        if (f.getType() == long.class) {
                            f.setAccessible(true);
                            id = f.getLong(packet);
                            break;
                        }
                    }
                }
            }

            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                KeepAliveLatencyBypass.getInstance().updatePlayerPos(
                        mc.player.getX(), mc.player.getZ());
            }

            KeepAliveLatencyBypass.getInstance().onKeepAliveSent(id);

            // v49: ServerResponseBypass — outgoing happens implicitly (client replies)
            ServerResponseBypass.getInstance().onOutgoingPacket();

            // v49: count packet + server response timing
            PacketRateBypass.getInstance().onPacketReceived();
            ServerResponseBypass.getInstance().onServerResponse();
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v48: GAME TICK BYPASS
    // ==========================================

    @Inject(method = "handleSetTime", at = @At("HEAD"), require = 0)
    private void playermod$onSetTime(ClientboundSetTimePacket packet, CallbackInfo ci) {
        try {
            long worldTime = 0;
            try {
                java.lang.reflect.Method m = packet.getClass().getMethod("getGameTime");
                worldTime = ((Number) m.invoke(packet)).longValue();
            } catch (Exception e1) {
                try {
                    java.lang.reflect.Method m = packet.getClass().getMethod("gameTime");
                    worldTime = ((Number) m.invoke(packet)).longValue();
                } catch (Exception e2) {
                    for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                        if (f.getType() == long.class) {
                            f.setAccessible(true);
                            worldTime = f.getLong(packet);
                            break;
                        }
                    }
                }
            }

            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                GameTickBypass.getInstance().updatePlayerPos(
                        mc.player.getX(), mc.player.getZ());
            }

            GameTickBypass.getInstance().onTimePacket(worldTime);

            // v49: count packet
            PacketRateBypass.getInstance().onPacketReceived();
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v48: BLOCK UPDATE LEAK — feed individual block updates
    // Many anti-freecam forget to filter these!
    // ==========================================

    @Inject(method = "handleBlockUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onBlockUpdateLeak(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        try {
            var posMethod = packet.getClass().getMethod("getPos");
            var pos = posMethod.invoke(packet);
            if (pos != null) {
                int bx = extractInt(pos, "getX", "x");
                int by = extractInt(pos, "getY", "y");
                int bz = extractInt(pos, "getZ", "z");

                var stateMethod = packet.getClass().getMethod("getBlockState");
                var state = stateMethod.invoke(packet);
                String blockName = "unknown";
                if (state != null) {
                    try {
                        var blockMethod = state.getClass().getMethod("getBlock");
                        var block = blockMethod.invoke(state);
                        if (block != null) {
                            var regKey = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(
                                (net.minecraft.world.level.block.Block) block);
                            if (regKey != null) blockName = regKey.getPath();
                        }
                    } catch (Exception ignored2) {}
                }

                BlockUpdateLeakBypass.getInstance().onBlockUpdate(bx, by, bz, blockName);
                PacketPlayerFinder.getInstance().onBlockUpdate(bx, by, bz, blockName, null);

                // v49: count packet
                PacketRateBypass.getInstance().onPacketReceived();
            }
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v48.1: ENTITY ID GAP BYPASS
    // Track entity IDs from spawn packets to detect hidden entities
    // ==========================================

    @Inject(method = "handleAddEntity", at = @At("TAIL"), require = 0)
    private void playermod$onEntitySpawn(ClientboundAddEntityPacket packet, CallbackInfo ci) {
        try {
            int entityId = extractInt(packet, "getId", "id");
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                EntityIdGapBypass.getInstance().updatePlayerPos(mc.player.getX(), mc.player.getZ());
            }
            EntityIdGapBypass.getInstance().onEntitySpawn(entityId);

            // v55.0: Feed entity spawn to MobTracker
            try {
                double ex = 0, ey = 0, ez = 0;
                String entityType = "unknown";
                try {
                    java.lang.reflect.Method mx = packet.getClass().getMethod("getX");
                    ex = ((Number) mx.invoke(packet)).doubleValue();
                    java.lang.reflect.Method my = packet.getClass().getMethod("getY");
                    ey = ((Number) my.invoke(packet)).doubleValue();
                    java.lang.reflect.Method mz = packet.getClass().getMethod("getZ");
                    ez = ((Number) mz.invoke(packet)).doubleValue();
                } catch (Exception e1) {
                    // Try field-based: x, y, z as double fields
                    for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                        f.setAccessible(true);
                        if (f.getType() == double.class) {
                            String name = f.getName().toLowerCase();
                            if (name.equals("x") && ex == 0) ex = f.getDouble(packet);
                            else if (name.equals("y") && ey == 0) ey = f.getDouble(packet);
                            else if (name.equals("z") && ez == 0) ez = f.getDouble(packet);
                        }
                    }
                }
                // Get entity type
                try {
                    var typeMethod = packet.getClass().getMethod("getType");
                    var typeObj = typeMethod.invoke(packet);
                    if (typeObj != null) {
                        var regKey = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(
                            (net.minecraft.world.entity.EntityType<?>) typeObj);
                        if (regKey != null) entityType = regKey.getPath();
                    }
                } catch (Exception ignored2) {}
                MobTracker.getInstance().onEntityAdd(entityId, entityType, ex, ey, ez);
            } catch (Exception ignored2) {}

            // v49: count packet
            PacketRateBypass.getInstance().onPacketReceived();
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v48.1: TABLIST BYPASS
    // Track player info updates for ping correlation
    // ==========================================

    @Inject(method = "handlePlayerInfoUpdate", at = @At("TAIL"), require = 0)
    private void playermod$onPlayerInfo(ClientboundPlayerInfoUpdatePacket packet, CallbackInfo ci) {
        try {
            // Extract entries from the packet via reflection
            Object entriesObj = extractObject(packet, "entries", "entries");
            if (entriesObj instanceof java.util.List<?> entries) {
                for (Object entry : entries) {
                    if (entry == null) continue;
                    try {
                        // Get UUID
                        java.util.UUID uuid = null;
                        try {
                            var m = entry.getClass().getMethod("profileId");
                            uuid = (java.util.UUID) m.invoke(entry);
                        } catch (Exception e1) {
                            for (java.lang.reflect.Field f : entry.getClass().getDeclaredFields()) {
                                if (f.getType() == java.util.UUID.class) {
                                    f.setAccessible(true);
                                    uuid = (java.util.UUID) f.get(entry);
                                    break;
                                }
                            }
                        }

                        // Get latency
                        int latency = -1;
                        try {
                            var m = entry.getClass().getMethod("latency");
                            latency = ((Number) m.invoke(entry)).intValue();
                        } catch (Exception e1) {
                            for (java.lang.reflect.Field f : entry.getClass().getDeclaredFields()) {
                                if (f.getType() == int.class) {
                                    f.setAccessible(true);
                                    int val = f.getInt(entry);
                                    if (val > 0 && val < 10000) { latency = val; break; }
                                }
                            }
                        }

                        // Get name
                        String name = null;
                        try {
                            var profMethod = entry.getClass().getMethod("profile");
                            var profile = profMethod.invoke(entry);
                            if (profile != null) {
                                var nameMethod = profile.getClass().getMethod("name");
                                name = (String) nameMethod.invoke(profile);
                            }
                        } catch (Exception ignored2) {}

                        if (uuid != null && latency > 0) {
                            TablistBypass.getInstance().onPlayerInfoUpdate(uuid, name, latency);
                        }
                    } catch (Exception ignored2) {}
                }
            }

            // Also record own ping
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                TablistBypass.getInstance().updatePlayerPos(mc.player.getX(), mc.player.getZ());
                // Own ping from player list
                try {
                    var info = mc.getConnection().getPlayerInfo(mc.player.getUUID());
                    if (info != null) {
                        var latMethod = info.getClass().getMethod("getLatency");
                        int ownPing = ((Number) latMethod.invoke(info)).intValue();
                        TablistBypass.getInstance().onOwnPingUpdate(ownPing);
                    }
                } catch (Exception ignored2) {}
            }
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v49: CHAT MESSAGE INTERCEPTION for NetherRoofAnalyzer
    // Captures lootdrop announcements with coordinates
    // ==========================================

    @Inject(method = "handleSystemChat", at = @At("TAIL"), require = 0)
    private void playermod$onSystemChat(ClientboundSystemChatPacket packet, CallbackInfo ci) {
        try {
            String msg = null;
            // Extract message content via reflection
            try {
                var contentMethod = packet.getClass().getMethod("content");
                var component = contentMethod.invoke(packet);
                if (component != null) {
                    var strMethod = component.getClass().getMethod("getString");
                    msg = (String) strMethod.invoke(component);
                }
            } catch (Exception e1) {
                try {
                    for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                        f.setAccessible(true);
                        Object val = f.get(packet);
                        if (val != null && val.getClass().getName().contains("Component")) {
                            try {
                                var strMethod = val.getClass().getMethod("getString");
                                msg = (String) strMethod.invoke(val);
                            } catch (Exception ignored2) {
                                msg = val.toString();
                            }
                            break;
                        }
                    }
                } catch (Exception ignored2) {}
            }

            if (msg != null && !msg.isEmpty()) {
                // v54.1: NetherRoofAnalyzer removed
                com.playermod.scanner.LootDropFinder.getInstance().onChatMessage(msg);
                // v49: count packet
                PacketRateBypass.getInstance().onPacketReceived();
            }
        } catch (Exception ignored) {}
    }

    @Inject(method = "handleDisguisedChat", at = @At("TAIL"), require = 0)
    private void playermod$onDisguisedChat(ClientboundDisguisedChatPacket packet, CallbackInfo ci) {
        try {
            String msg = null;
            try {
                var msgMethod = packet.getClass().getMethod("message");
                var component = msgMethod.invoke(packet);
                if (component != null) {
                    var strMethod = component.getClass().getMethod("getString");
                    msg = (String) strMethod.invoke(component);
                }
            } catch (Exception e1) {
                for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                    f.setAccessible(true);
                    Object val = f.get(packet);
                    if (val != null) {
                        try {
                            var strMethod = val.getClass().getMethod("getString");
                            msg = (String) strMethod.invoke(val);
                            break;
                        } catch (Exception ignored2) {}
                    }
                }
            }
            if (msg != null && !msg.isEmpty()) {
                // v54.1: NetherRoofAnalyzer removed
                com.playermod.scanner.LootDropFinder.getInstance().onChatMessage(msg);
                PacketRateBypass.getInstance().onPacketReceived();
            }
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v55.0: ENTITY MOVE PACKETS — Per-mob position tracking
    // Server sends delta position updates for visible entities.
    // We track movement patterns to detect:
    //   - Mobs pathfinding toward hidden players
    //   - Sleep/awake cycles (idle vs active mobs)
    //
    // MC 26.3: ClientboundMoveEntityPacket has inner classes:
    //   Pos (position only), Rot (rotation only), PosRot (both)
    // All extend ClientboundMoveEntityPacket
    // ==========================================

    @Inject(method = "handleMoveEntity", at = @At("TAIL"), require = 0)
    private void playermod$onEntityMove(net.minecraft.network.protocol.game.ClientboundMoveEntityPacket packet, CallbackInfo ci) {
        try {
            int entityId = extractInt(packet, "getEntityId", "entityId");
            if (entityId == 0) {
                // Try alternative: entity field or getId
                try {
                    entityId = extractInt(packet, "getId", "id");
                } catch (Exception ignored) {}
                if (entityId == 0) {
                    // Try all int fields
                    for (java.lang.reflect.Field f : packet.getClass().getSuperclass().getDeclaredFields()) {
                        if (f.getType() == int.class) {
                            f.setAccessible(true);
                            int val = f.getInt(packet);
                            if (val > 0) { entityId = val; break; }
                        }
                    }
                }
            }

            // Extract deltas — these are encoded as short values (1/4096 of a block)
            boolean hasPos = false;
            boolean hasRot = false;
            double dx = 0, dy = 0, dz = 0;

            try {
                var hpMethod = packet.getClass().getMethod("hasPosition");
                hasPos = (boolean) hpMethod.invoke(packet);
            } catch (Exception e1) {
                // Check class name for Pos/PosRot
                String className = packet.getClass().getSimpleName();
                hasPos = className.contains("Pos");
            }
            try {
                var hrMethod = packet.getClass().getMethod("hasRotation");
                hasRot = (boolean) hrMethod.invoke(packet);
            } catch (Exception e1) {
                String className = packet.getClass().getSimpleName();
                hasRot = className.contains("Rot");
            }

            if (hasPos) {
                // Get delta shorts
                try {
                    short sx = extractShort(packet, "getXa", "xa");
                    short sy = extractShort(packet, "getYa", "ya");
                    short sz = extractShort(packet, "getZa", "za");
                    dx = sx / 4096.0;
                    dy = sy / 4096.0;
                    dz = sz / 4096.0;
                } catch (Exception ignored) {}
            }

            if (entityId > 0) {
                MobTracker.getInstance().onEntityMove(entityId, dx, dy, dz, hasPos, hasRot);
            }

            PacketRateBypass.getInstance().onPacketReceived();
        } catch (Exception ignored) {}
    }

    /**
     * Extract short value from packet via reflection
     */
    private static short extractShort(Object obj, String methodName, String fieldName) {
        try {
            java.lang.reflect.Method m = obj.getClass().getMethod(methodName);
            return ((Number) m.invoke(obj)).shortValue();
        } catch (Exception ignored) {}
        try {
            java.lang.reflect.Method m = obj.getClass().getDeclaredMethod(methodName);
            m.setAccessible(true);
            return ((Number) m.invoke(obj)).shortValue();
        } catch (Exception ignored) {}
        if (fieldName != null) {
            try {
                java.lang.reflect.Field f = obj.getClass().getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.getShort(obj);
            } catch (Exception ignored) {}
            // Try superclass for inherited fields
            try {
                java.lang.reflect.Field f = obj.getClass().getSuperclass().getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.getShort(obj);
            } catch (Exception ignored) {}
            // Try record accessor
            try {
                java.lang.reflect.Method m = obj.getClass().getMethod(fieldName);
                return ((Number) m.invoke(obj)).shortValue();
            } catch (Exception ignored) {}
        }
        return 0;
    }

    // ==========================================
    // v55.0: ENTITY HEAD ROTATION — Specter's key technique
    // When a mob's head turns, it means its AI is tracking something.
    // Multiple mobs tracking the same point = hidden player there.
    //
    // MC 26.3: ClientboundRotateHeadPacket
    //   - entityId (int)
    //   - headYaw (byte, encoded as angle/256*360)
    // ==========================================

    @Inject(method = "handleRotateMob", at = @At("TAIL"), require = 0)
    private void playermod$onHeadRotation(ClientboundRotateHeadPacket packet, CallbackInfo ci) {
        try {
            int entityId = 0;
            byte headYawByte = 0;

            // Extract entity ID
            try {
                entityId = extractInt(packet, "getEntityId", "entityId");
            } catch (Exception e1) {
                try {
                    entityId = extractInt(packet, "getId", "id");
                } catch (Exception ignored) {}
            }
            if (entityId == 0) {
                // Try entity field → getEntity → getId
                try {
                    Object entity = extractObject(packet, "getEntity", "entity");
                    if (entity == null) {
                        // Try to get entity from level using entity ID field
                        for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                            if (f.getType() == int.class) {
                                f.setAccessible(true);
                                entityId = f.getInt(packet);
                                if (entityId > 0) break;
                            }
                        }
                    } else {
                        entityId = extractInt(entity, "getId", "id");
                    }
                } catch (Exception ignored) {}
            }

            // Extract head yaw byte
            try {
                var m = packet.getClass().getMethod("getYHeadRot");
                headYawByte = ((Number) m.invoke(packet)).byteValue();
            } catch (Exception e1) {
                try {
                    var m = packet.getClass().getMethod("yHeadRot");
                    headYawByte = ((Number) m.invoke(packet)).byteValue();
                } catch (Exception e2) {
                    for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                        if (f.getType() == byte.class) {
                            f.setAccessible(true);
                            headYawByte = f.getByte(packet);
                            break;
                        }
                    }
                }
            }

            // Convert byte to degrees (MC encoding: byte * 360/256)
            float headYaw = headYawByte * 360.0f / 256.0f;

            if (entityId > 0) {
                MobTracker.getInstance().onEntityHeadRotation(entityId, headYaw);
            }

            PacketRateBypass.getInstance().onPacketReceived();
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v55.0: ENTITY DATA (METADATA) — Track mob state changes
    // Server sends metadata updates when mob AI state changes.
    // ==========================================

    @Inject(method = "handleSetEntityData", at = @At("TAIL"), require = 0)
    private void playermod$onEntityData(ClientboundSetEntityDataPacket packet, CallbackInfo ci) {
        try {
            int entityId = extractInt(packet, "getId", "id");
            if (entityId == 0) {
                entityId = extractInt(packet, "getEntityId", "entityId");
            }
            if (entityId > 0) {
                MobTracker.getInstance().onEntityData(entityId);
            }
            PacketRateBypass.getInstance().onPacketReceived();
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v55.0: ENTITY REMOVE — Clean up tracked mobs
    // ==========================================

    @Inject(method = "handleRemoveEntities", at = @At("TAIL"), require = 0)
    private void playermod$onRemoveEntities(ClientboundRemoveEntitiesPacket packet, CallbackInfo ci) {
        try {
            // Extract entity IDs — this packet has an IntList
            try {
                var idsMethod = packet.getClass().getMethod("getEntityIds");
                var ids = idsMethod.invoke(packet);
                if (ids instanceof it.unimi.dsi.fastutil.ints.IntList intList) {
                    for (int i = 0; i < intList.size(); i++) {
                        MobTracker.getInstance().onEntityRemove(intList.getInt(i));
                    }
                } else if (ids instanceof java.util.List<?> list) {
                    for (Object id : list) {
                        if (id instanceof Number n) {
                            MobTracker.getInstance().onEntityRemove(n.intValue());
                        }
                    }
                }
            } catch (Exception e1) {
                try {
                    var idsMethod = packet.getClass().getMethod("entityIds");
                    var ids = idsMethod.invoke(packet);
                    if (ids instanceof it.unimi.dsi.fastutil.ints.IntList intList) {
                        for (int i = 0; i < intList.size(); i++) {
                            MobTracker.getInstance().onEntityRemove(intList.getInt(i));
                        }
                    } else if (ids instanceof java.util.List<?> list) {
                        for (Object id : list) {
                            if (id instanceof Number n) {
                                MobTracker.getInstance().onEntityRemove(n.intValue());
                            }
                        }
                    }
                } catch (Exception e2) {
                    // Try scanning int array fields
                    for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                        f.setAccessible(true);
                        if (f.getType() == int[].class) {
                            int[] ids = (int[]) f.get(packet);
                            if (ids != null) {
                                MobTracker.getInstance().onEntityRemoveBatch(ids);
                            }
                            break;
                        }
                    }
                }
            }
            PacketRateBypass.getInstance().onPacketReceived();
        } catch (Exception ignored) {}
    }

    // ==========================================
    // v55.0: ENTITY TELEPORT — Exact position update
    // ==========================================

    @Inject(method = "handleTeleportEntity", at = @At("TAIL"), require = 0)
    private void playermod$onEntityTeleport(ClientboundTeleportEntityPacket packet, CallbackInfo ci) {
        try {
            int entityId = extractInt(packet, "getId", "id");
            if (entityId == 0) entityId = extractInt(packet, "getEntityId", "entityId");

            double tx = 0, ty = 0, tz = 0;
            try {
                java.lang.reflect.Method mx = packet.getClass().getMethod("getX");
                tx = ((Number) mx.invoke(packet)).doubleValue();
                java.lang.reflect.Method my = packet.getClass().getMethod("getY");
                ty = ((Number) my.invoke(packet)).doubleValue();
                java.lang.reflect.Method mz = packet.getClass().getMethod("getZ");
                tz = ((Number) mz.invoke(packet)).doubleValue();
            } catch (Exception e1) {
                for (java.lang.reflect.Field f : packet.getClass().getDeclaredFields()) {
                    f.setAccessible(true);
                    if (f.getType() == double.class) {
                        String name = f.getName().toLowerCase();
                        if (name.equals("x")) tx = f.getDouble(packet);
                        else if (name.equals("y")) ty = f.getDouble(packet);
                        else if (name.equals("z")) tz = f.getDouble(packet);
                    }
                }
            }

            if (entityId > 0) {
                MobTracker.getInstance().onEntityTeleport(entityId, tx, ty, tz);
            }
            PacketRateBypass.getInstance().onPacketReceived();
        } catch (Exception ignored) {}
    }
}
