package com.playermod.tracker;

import net.minecraft.world.level.ChunkPos;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Collects suspicious chunk positions from packet-level Mixin hooks.
 * Mixins inject data here; PlayerTracker reads it.
 */
public class PacketDetector {

    private static final PacketDetector INSTANCE = new PacketDetector();

    // Chunks received via network that are outside view distance
    private final ConcurrentLinkedQueue<ChunkPos> suspiciousPacketChunks = new ConcurrentLinkedQueue<>();
    // Entity-related packets from unusual positions
    private final ConcurrentLinkedQueue<ChunkPos> entityHintChunks = new ConcurrentLinkedQueue<>();
    // Block update packets from outside view distance
    private final ConcurrentLinkedQueue<ChunkPos> blockUpdateHints = new ConcurrentLinkedQueue<>();

    private volatile int serverViewDistance = -1;
    private int packetChunkCount = 0;
    private int entityHintCount = 0;
    private int blockHintCount = 0;

    public static PacketDetector getInstance() { return INSTANCE; }

    public void onChunkPacket(int chunkX, int chunkZ, int playerChunkX, int playerChunkZ) {
        int dx = Math.abs(chunkX - playerChunkX);
        int dz = Math.abs(chunkZ - playerChunkZ);
        int viewDist = getEffectiveViewDist();

        if (dx > viewDist || dz > viewDist) {
            suspiciousPacketChunks.add(new ChunkPos(chunkX, chunkZ));
            packetChunkCount++;
        }
    }

    public void onEntityPacket(double entityX, double entityZ, double playerX, double playerZ) {
        int chunkX = (int) Math.floor(entityX) >> 4;
        int chunkZ = (int) Math.floor(entityZ) >> 4;
        int playerChunkX = (int) Math.floor(playerX) >> 4;
        int playerChunkZ = (int) Math.floor(playerZ) >> 4;

        int dx = Math.abs(chunkX - playerChunkX);
        int dz = Math.abs(chunkZ - playerChunkZ);
        int viewDist = getEffectiveViewDist();

        if (dx > viewDist || dz > viewDist) {
            entityHintChunks.add(new ChunkPos(chunkX, chunkZ));
            entityHintCount++;
        }
    }

    public void onBlockUpdate(int blockX, int blockZ, int playerChunkX, int playerChunkZ) {
        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;
        int dx = Math.abs(chunkX - playerChunkX);
        int dz = Math.abs(chunkZ - playerChunkZ);
        int viewDist = getEffectiveViewDist();

        if (dx > viewDist || dz > viewDist) {
            blockUpdateHints.add(new ChunkPos(chunkX, chunkZ));
            blockHintCount++;
        }
    }

    public void setServerViewDistance(int dist) {
        this.serverViewDistance = dist;
    }

    private int getEffectiveViewDist() {
        if (serverViewDistance > 0) return serverViewDistance + 1;
        return 12; // Safe default
    }

    /**
     * Drain all collected suspicious positions.
     */
    public Set<ChunkPos> drainAll() {
        Set<ChunkPos> result = new HashSet<>();
        ChunkPos cp;
        while ((cp = suspiciousPacketChunks.poll()) != null) result.add(cp);
        while ((cp = entityHintChunks.poll()) != null) result.add(cp);
        while ((cp = blockUpdateHints.poll()) != null) result.add(cp);
        return result;
    }

    public int getPacketChunkCount() { return packetChunkCount; }
    public int getEntityHintCount() { return entityHintCount; }
    public int getBlockHintCount() { return blockHintCount; }
    public int getServerViewDistance() { return serverViewDistance; }

    public void reset() {
        suspiciousPacketChunks.clear();
        entityHintChunks.clear();
        blockUpdateHints.clear();
        packetChunkCount = 0;
        entityHintCount = 0;
        blockHintCount = 0;
        serverViewDistance = -1;
    }
}
