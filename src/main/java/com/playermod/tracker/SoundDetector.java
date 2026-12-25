package com.playermod.tracker;

import net.minecraft.world.level.ChunkPos;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Detects sound/particle packets from outside the player's view distance.
 * Hidden players still generate sounds (footsteps, mining, eating)
 * and the server may send these even if the player is "invisible".
 *
 * DonutVanish can disable block detection but sounds often leak through.
 */
public class SoundDetector {

    private static final SoundDetector INSTANCE = new SoundDetector();

    // Player-related sound IDs to watch for
    private static final Set<String> PLAYER_SOUNDS = Set.of(
        "entity.player.hurt",
        "entity.player.attack",
        "entity.player.swim",
        "entity.player.splash",
        "entity.player.breath",
        "block.stone.break",
        "block.stone.place",
        "block.stone.hit",
        "block.deepslate.break",
        "block.deepslate.place",
        "block.deepslate.hit",
        "block.gravel.break",
        "block.gravel.step",
        "block.wood.break",
        "block.wood.place",
        "block.chest.open",
        "block.chest.close",
        "block.barrel.open",
        "block.barrel.close",
        "entity.item.pickup",
        "entity.experience_orb.pickup",
        "block.anvil.use",
        "block.anvil.land",
        "block.brewing_stand.brew",
        "block.furnace.fire_crackle",
        "entity.generic.eat",
        "entity.generic.drink",
        "entity.generic.explode",
        "entity.generic.swim",
        "entity.generic.splash",
        "item.armor.equip",
        "item.shield.block",
        "item.trident.throw",
        "item.crossbow.shoot",
        "entity.arrow.shoot",
        "entity.ender_pearl.throw",
        "entity.enderman.teleport",
        "block.portal.travel"
    );

    private final ConcurrentLinkedQueue<SoundHit> recentHits = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<ChunkPos> soundHintChunks = new ConcurrentLinkedQueue<>();
    private int totalHits = 0;

    public static SoundDetector getInstance() { return INSTANCE; }

    /**
     * Called from Mixin when a sound packet arrives.
     * Checks if the sound is player-related and outside view distance.
     */
    public void onSoundPacket(String soundId, double x, double y, double z,
                               double playerX, double playerZ, int viewDist) {
        // Check if sound is player-related
        boolean isPlayerSound = false;
        for (String s : PLAYER_SOUNDS) {
            if (soundId.contains(s)) {
                isPlayerSound = true;
                break;
            }
        }
        if (!isPlayerSound) return;

        // Check distance
        int soundChunkX = (int) Math.floor(x) >> 4;
        int soundChunkZ = (int) Math.floor(z) >> 4;
        int playerChunkX = (int) Math.floor(playerX) >> 4;
        int playerChunkZ = (int) Math.floor(playerZ) >> 4;

        int dx = Math.abs(soundChunkX - playerChunkX);
        int dz = Math.abs(soundChunkZ - playerChunkZ);

        // Sound outside view distance + margin = suspicious
        if (dx > viewDist + 2 || dz > viewDist + 2) {
            ChunkPos cp = new ChunkPos(soundChunkX, soundChunkZ);
            soundHintChunks.add(cp);
            recentHits.add(new SoundHit(soundId, x, y, z, System.currentTimeMillis()));
            totalHits++;

            // Keep recent hits list manageable
            while (recentHits.size() > 50) recentHits.poll();
        }

        // Also detect sounds from underground (y < 0) even within view distance
        if (y < 0 && (dx <= viewDist + 2 && dz <= viewDist + 2)) {
            ChunkPos cp = new ChunkPos(soundChunkX, soundChunkZ);
            soundHintChunks.add(cp);
            recentHits.add(new SoundHit(soundId, x, y, z, System.currentTimeMillis()));
            totalHits++;
            while (recentHits.size() > 50) recentHits.poll();
        }
    }

    public Set<ChunkPos> drainSoundHints() {
        Set<ChunkPos> result = new HashSet<>();
        ChunkPos cp;
        while ((cp = soundHintChunks.poll()) != null) result.add(cp);
        return result;
    }

    public int getTotalHits() { return totalHits; }

    /**
     * Get the most recent sound position (block-level precision).
     * Returns [x, y, z] or null if no recent hits.
     */
    public double[] getLastSoundPosition() {
        SoundHit last = null;
        for (SoundHit h : recentHits) {
            last = h; // ConcurrentLinkedQueue iterates in FIFO order, last = newest
        }
        if (last != null) {
            return new double[]{last.x, last.y, last.z};
        }
        return null;
    }

    public List<SoundHit> getRecentHits() {
        return new ArrayList<>(recentHits);
    }

    public void reset() {
        recentHits.clear();
        soundHintChunks.clear();
        totalHits = 0;
    }

    public static class SoundHit {
        public final String soundId;
        public final double x, y, z;
        public final long timestamp;

        SoundHit(String id, double x, double y, double z, long ts) {
            this.soundId = id;
            this.x = x; this.y = y; this.z = z;
            this.timestamp = ts;
        }
    }
}
