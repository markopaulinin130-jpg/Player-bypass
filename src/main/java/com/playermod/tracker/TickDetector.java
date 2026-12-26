package com.playermod.tracker;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * TickDetector — UNFAKEABLE player detection via game mechanics.
 *
 * Theory: chunks around a player get random ticks from the server.
 * These ticks cause:
 * 1. Crops to grow (wheat age increases)
 * 2. Dirt to turn back to grass_block
 * 3. Sheep to eat grass (triggers eat animation)
 * 4. Baby animals to grow
 *
 * If ANY of these happen in chunks OUTSIDE our simulation distance,
 * there MUST be another player loading those chunks.
 *
 * This is 100% UNFAKEABLE — the server can't prevent random ticks
 * from affecting blocks near a player without breaking core gameplay.
 */
public class TickDetector {

    private static final TickDetector INSTANCE = new TickDetector();
    public static TickDetector getInstance() { return INSTANCE; }

    // Track surface state at chunk load time
    private final ConcurrentHashMap<Long, ChunkSnapshot> snapshots = new ConcurrentHashMap<>();
    // Confirmed ticking chunks = another player MUST be there
    private final ConcurrentHashMap<Long, TickEvidence> tickingChunks = new ConcurrentHashMap<>();
    // Track sheep eating
    private final Set<Integer> eatingEntities = new HashSet<>();

    private ClientLevel level;
    private int ticks;

    // How many ticks outside our range before we start checking for changes
    private static final int SETTLE_TIME = 60; // 3 sec after load
    private static final int CHECK_INTERVAL = 100; // Check every 5 sec
    private static final int SELF_IGNORE = 3; // Ignore chunks within 3c
    private static final int MAX_RANGE = 12;

    public void init() {
        ClientChunkEvents.CHUNK_LOAD.register(this::onChunkLoad);
        ClientChunkEvents.CHUNK_UNLOAD.register(this::onChunkUnload);
    }

    private void onChunkLoad(ClientLevel world, LevelChunk chunk) {
        if (level != world) {
            level = world;
            snapshots.clear();
            tickingChunks.clear();
            eatingEntities.clear();
        }
        ChunkPos cp = chunk.getPos();
        long key = key(cp.x(), cp.z());
        // Take a surface snapshot after a short delay (entities need to load)
        snapshots.put(key, new ChunkSnapshot(chunk, world.getGameTime()));
    }

    private void onChunkUnload(ClientLevel world, LevelChunk chunk) {
        if (level == world) {
            long key = key(chunk.getPos().x(), chunk.getPos().z());
            snapshots.remove(key);
        }
    }

    public void tick(Minecraft mc) {
        if (mc.level == null || mc.player == null) return;
        if (level != mc.level) {
            level = mc.level;
            snapshots.clear();
            tickingChunks.clear();
            eatingEntities.clear();
        }

        ticks++;
        long gameTick = mc.level.getGameTime();
        ChunkPos playerChunk = mc.player.chunkPosition();
        int simDist = mc.level.getServerSimulationDistance();

        // === SHEEP EATING DETECTION (every tick) ===
        watchSheep(mc, playerChunk, simDist, gameTick);

        // === SURFACE CHANGE DETECTION (every 5 sec) ===
        if (ticks % CHECK_INTERVAL == 0) {
            checkSurfaceChanges(mc, playerChunk, simDist, gameTick);
        }

        // === TAKE INITIAL SNAPSHOTS (3 sec after load) ===
        if (ticks % 20 == 0) { // Every second
            for (Map.Entry<Long, ChunkSnapshot> e : snapshots.entrySet()) {
                ChunkSnapshot snap = e.getValue();
                if (!snap.initialized && gameTick - snap.loadTick >= SETTLE_TIME) {
                    snap.initialize(mc.level);
                    snap.initialized = true;
                }
            }
        }

        // Clean old data
        if (ticks % 1200 == 0) {
            tickingChunks.entrySet().removeIf(e -> gameTick - e.getValue().lastEvidence > 6000);
        }
    }

    /**
     * Watch for sheep eating grass OUTSIDE our simulation range.
     * Sheep only eat when their chunk is being ticked = player nearby.
     */
    private void watchSheep(Minecraft mc, ChunkPos playerChunk, int simDist, long tick) {
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof Sheep sheep)) continue;

            int chunkDist = Math.max(
                Math.abs(e.chunkPosition().x() - playerChunk.x()),
                Math.abs(e.chunkPosition().z() - playerChunk.z())
            );

            // Only care about sheep outside OUR simulation range
            if (chunkDist <= simDist + 1 || chunkDist < SELF_IGNORE || chunkDist > MAX_RANGE) {
                continue;
            }

            // Check if sheep is in eating animation
            if (sheep.getHeadEatPositionScale(1.0f) > 0) {
                if (eatingEntities.add(e.getId())) {
                    // NEW eating event! This sheep started eating outside our range
                    // = another player MUST be ticking this chunk
                    long key = key(e.chunkPosition().x(), e.chunkPosition().z());
                    addEvidence(key, e.chunkPosition(), tick, "SHEEP_EAT");
                }
            } else {
                eatingEntities.remove(e.getId());
            }
        }
    }

    /**
     * Check if surface blocks changed in chunks outside our sim range.
     * - Dirt → Grass = chunk was ticked (grass spreads via random ticks)
     * - Crop age increased = chunk was ticked
     */
    private void checkSurfaceChanges(Minecraft mc, ChunkPos playerChunk, int simDist, long tick) {
        for (Map.Entry<Long, ChunkSnapshot> entry : snapshots.entrySet()) {
            ChunkSnapshot snap = entry.getValue();
            if (!snap.initialized) continue;

            int cx = (int)(entry.getKey() >> 32);
            int cz = (int)(long)entry.getKey();
            int chunkDist = Math.max(
                Math.abs(cx - playerChunk.x()),
                Math.abs(cz - playerChunk.z())
            );

            // Only check chunks OUTSIDE our sim range (but inside detection range)
            if (chunkDist <= simDist + 1 || chunkDist < SELF_IGNORE || chunkDist > MAX_RANGE) {
                continue;
            }

            // Compare current state to snapshot
            LevelChunk chunk = snap.chunk;
            if (chunk == null) continue;

            for (Map.Entry<BlockPos, BlockState> blockEntry : snap.surfaceBlocks.entrySet()) {
                BlockPos pos = blockEntry.getKey();
                BlockState before = blockEntry.getValue();
                BlockState now;
                try {
                    now = chunk.getBlockState(pos);
                } catch (Exception e) {
                    continue;
                }

                // Dirt → Grass = random tick happened = player ticking this chunk
                if (before.is(Blocks.DIRT) && now.is(Blocks.GRASS_BLOCK)) {
                    addEvidence(entry.getKey(), new ChunkPos(cx, cz), tick, "GRASS_GROW");
                }

                // Crop growth
                if (before.getBlock() instanceof CropBlock cropBefore &&
                    now.getBlock() instanceof CropBlock cropNow &&
                    before.is(now.getBlock())) {
                    int ageBefore = cropBefore.getAge(before);
                    int ageNow = cropNow.getAge(now);
                    if (ageNow > ageBefore) {
                        addEvidence(entry.getKey(), new ChunkPos(cx, cz), tick, "CROP_GROW");
                    }
                }
            }

            // Update snapshot with current state
            snap.updateSurface(mc.level);
        }
    }

    private void addEvidence(long key, ChunkPos cp, long tick, String type) {
        TickEvidence existing = tickingChunks.get(key);
        if (existing == null) {
            existing = new TickEvidence(cp, tick);
            tickingChunks.put(key, existing);
        }
        existing.events++;
        existing.lastEvidence = tick;
        existing.types.add(type);
    }

    /**
     * Get the best chunk where we detected ticking activity.
     * This is the STRONGEST evidence — 100% unfakeable.
     */
    public ChunkPos getBestTickingChunk(ChunkPos playerChunk) {
        ChunkPos best = null;
        int bestScore = 0;
        for (Map.Entry<Long, TickEvidence> e : tickingChunks.entrySet()) {
            TickEvidence ev = e.getValue();
            int dist = Math.max(
                Math.abs(ev.pos.x() - playerChunk.x()),
                Math.abs(ev.pos.z() - playerChunk.z())
            );
            if (dist < SELF_IGNORE || dist > MAX_RANGE) continue;
            int score = ev.events * 10 + ev.types.size() * 5 - dist;
            if (score > bestScore) {
                bestScore = score;
                best = ev.pos;
            }
        }
        return best;
    }

    public TickEvidence getEvidence(ChunkPos cp) {
        return tickingChunks.get(key(cp.x(), cp.z()));
    }

    public int getTickingCount() { return tickingChunks.size(); }

    public Map<Long, TickEvidence> getAllTicking() {
        return Collections.unmodifiableMap(tickingChunks);
    }

    public void reset() {
        snapshots.clear();
        tickingChunks.clear();
        eatingEntities.clear();
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    // === Inner classes ===

    private static class ChunkSnapshot {
        final LevelChunk chunk;
        final long loadTick;
        boolean initialized;
        Map<BlockPos, BlockState> surfaceBlocks = new HashMap<>();

        ChunkSnapshot(LevelChunk chunk, long loadTick) {
            this.chunk = chunk;
            this.loadTick = loadTick;
        }

        void initialize(ClientLevel level) {
            takeSurfaceSnapshot();
        }

        void takeSurfaceSnapshot() {
            surfaceBlocks.clear();
            ChunkPos cp = chunk.getPos();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    int y;
                    try {
                        y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                    } catch (Exception e) {
                        continue;
                    }
                    BlockPos pos = new BlockPos(cp.x() * 16 + x, y, cp.z() * 16 + z);
                    BlockState state = chunk.getBlockState(pos);
                    // Track dirt/grass and crops
                    if (state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK) ||
                        state.getBlock() instanceof CropBlock) {
                        surfaceBlocks.put(pos, state);
                    }
                    // Also check block below (grass/dirt might be under short grass)
                    BlockPos below = pos.below();
                    BlockState belowState = chunk.getBlockState(below);
                    if (belowState.is(Blocks.DIRT) || belowState.is(Blocks.GRASS_BLOCK)) {
                        surfaceBlocks.put(below, belowState);
                    }
                }
            }
        }

        void updateSurface(ClientLevel level) {
            takeSurfaceSnapshot();
        }
    }

    public static class TickEvidence {
        public ChunkPos pos;
        public int events;
        public long firstEvidence;
        public long lastEvidence;
        public Set<String> types = new HashSet<>();

        TickEvidence(ChunkPos pos, long tick) {
            this.pos = pos;
            this.firstEvidence = tick;
            this.lastEvidence = tick;
            this.events = 0;
        }

        public String getSummary() {
            return String.join("+", types) + " x" + events;
        }
    }
}
