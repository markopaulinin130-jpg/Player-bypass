package com.playermod.scanner;

import com.playermod.anticheat.StealthMode;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * BaseFinder v19.0 — LOCKED PINPOINT + TRAVEL CHAMBER FILTER.
 *
 * v19.0 fixes:
 * - CENTROID LOCKING: Once PINPOINTED, centroid LOCKS in place. No more drifting.
 *   Only moves if a MUCH stronger signal appears nearby.
 * - TRAVEL CHAMBER FILTER: Detects and ignores travel chambers (small obsidian/
 *   portal structures with no real base indicators)
 * - CONFIDENCE STABILIZATION: Uses EMA (exponential moving average) so confidence
 *   doesn't jump around frame by frame
 * - STRICTER PLAYER-ONLY MODE: Only pinpoints when there's strong evidence of
 *   an ACTIVE player, not just static structures
 * - Detection threshold 25 — only strong confirmed signals
 * - Only triggers on live activity (light changes, block updates, movement)
 *
 * DonutSMP seed: 6608149111735331168
 */
public class BaseFinder {

    private static final BaseFinder INSTANCE = new BaseFinder();

    /** DonutSMP overworld seed (from Specter Client source). */
    public static final long DONUT_SEED = 6608149111735331168L;

    // === BYPASS STATE MACHINE ===
    public enum BypassState {
        SCANNING,       // After RTP, scanning loaded chunks
        NOTHING,        // No signal found — RTP again
        BYPASS_DETECTED,// First strong signal — bypass chunk found!
        NARROWING,      // Flying around, area shrinking
        PINPOINTED      // Cluster tight enough — player/base below
    }

    private BypassState bypassState = BypassState.SCANNING;
    private double bypassCentroidX = 0;
    private double bypassCentroidZ = 0;
    private double bypassSpreadRadius = 999;
    private int bypassConfidence = 0;
    private int scanTicksElapsed = 0;
    private int nothingDisplayTicks = 0;
    private static final int SCAN_TIMEOUT_TICKS = 300; // 15 seconds scan
    private static final int NOTHING_DISPLAY_TICKS = 20; // 1 sec display — fast RTP cycle
    private static final double PINPOINT_RADIUS = 36.0; // ~2 chunks = pinpointed (easier threshold)
    private static final double NARROW_RADIUS = 96.0;   // 6 chunks = narrowing (triggers earlier)
    private static final int TOP_N_CHUNKS = 4; // Only top 4 for centroid (even tighter)
    private static final double CLUSTER_RADIUS = 160.0; // 10 chunks — scan wider area for render bubbles
    private static final int CLUSTER_MIN_POINTS = 1; // Single strong chunk can be a cluster (solo player)

    // === CENTROID LOCKING (v19) ===
    private boolean centroidLocked = false;
    private double lockedCentroidX = 0;
    private double lockedCentroidZ = 0;
    private int smoothedConfidence = 0; // EMA smoothed confidence
    private static final double CONFIDENCE_EMA = 0.15; // Slow smoothing for stability
    private static final double CENTROID_LOCK_DRIFT = 24.0; // Max drift in PINPOINTED (1.5 chunks)

    // === TRAVEL CHAMBER FILTER (v19) ===
    private static final Set<Block> TRAVEL_BLOCKS = new HashSet<>();

    // === INHABITED TIME ===
    private final Map<Long, Long> inhabitedChunks = new ConcurrentHashMap<>();

    // === DUG CHECKER ===
    private final DugChecker dugChecker = new DugChecker();

    // === NewChunks tracking ===
    private final Set<Long> newChunks = ConcurrentHashMap.newKeySet();

    // === All chunks we've loaded (this RTP) ===
    private final Set<Long> allSeen = ConcurrentHashMap.newKeySet();

    // === PERSISTENT MEMORY — survives nearby RTPs ===
    private final Map<Long, Double> persistentSignals = new ConcurrentHashMap<>();
    private double lastRtpX = 0, lastRtpZ = 0;
    private static final double MEMORY_RANGE = 1000.0; // Keep signals within 1000 blocks

    // === Block scoring per chunk ===
    private final Map<Long, Integer> chunkScores = new ConcurrentHashMap<>();

    // === Activity tracking (block updates per chunk) ===
    private final Map<Long, Integer> blockUpdates = new ConcurrentHashMap<>();

    // === v19.1: REAL PLAYER UPDATES (non-redstone, non-farm) ===
    // Farm updates (hoppers, observers, pistons, redstone) are NOT player signals
    private final Map<Long, Integer> playerBlockUpdates = new ConcurrentHashMap<>();

    // === v19.7: RENDER BUBBLE ONLY counter ===
    // ONLY counts blocks below y=0 in loaded chunks after grace period
    // Separate from playerBlockUpdates to avoid false positives from light/block updates
    private final Map<Long, Integer> renderBubbleHits = new ConcurrentHashMap<>();

    // === SPAWNER FINDER ===
    private final Set<Long> spawnerPositions = ConcurrentHashMap.newKeySet();
    private final Map<Long, Integer> spawnersByChunk = new ConcurrentHashMap<>();

    // === CONTAINER TRACKING (chests, barrels etc) ===
    private final Map<Long, Integer> containersByChunk = new ConcurrentHashMap<>();

    // === REDSTONE COMPONENTS per chunk ===
    private final Map<Long, Integer> redstoneByChunk = new ConcurrentHashMap<>();

    // === TRAVEL CHAMBER DETECTION ===
    private final Map<Long, Integer> travelBlocksByChunk = new ConcurrentHashMap<>();
    private final Set<Long> travelChamberChunks = ConcurrentHashMap.newKeySet();

    // === GUARANTEED PLAYER BLOCK TRACKING (v19) ===
    // Chunks that contain blocks that NEVER appear in structures (beacon, conduit, shulker etc)
    private final Set<Long> guaranteedPlayerChunks = ConcurrentHashMap.newKeySet();

    // === v19.2: RENDER BUBBLE ESP (timestamps kept for legacy) ===
    private final Map<Long, long[]> renderBubbleTimestamps = new ConcurrentHashMap<>();
    private static final int RENDER_BUBBLE_WINDOW_MS = 8000;
    private static final int RENDER_BUBBLE_THRESHOLD = 3;
    private volatile boolean renderBubbleDetected = false;
    private volatile double renderBubbleX = 0, renderBubbleZ = 0;

    // === v19.3: SOUND PACKET DETECTION ===
    // Anti-ESP blocks block data but NOT sound packets!
    // Player sounds below y=0 = 100% player with EXACT coordinates
    private volatile boolean soundPlayerDetected = false;
    private volatile double soundPlayerX = 0, soundPlayerY = 0, soundPlayerZ = 0;
    private final List<long[]> soundTimestamps = new CopyOnWriteArrayList<>(); // [timestamp, x*1000, z*1000]
    private static final Set<String> PLAYER_SOUNDS = new HashSet<>();

    // === LIGHT CHANGE DETECTION ===
    private final Map<Long, Integer> lightChanges = new ConcurrentHashMap<>();
    private final Map<Long, long[]> lightChangeTimestamps = new ConcurrentHashMap<>();
    private static final int LIGHT_WINDOW_MS = 15000; // 15s window (more time to detect)
    private static final int RAPID_LIGHT_THRESHOLD = 2; // 2+ light changes = activity

    // === PLAYER MOVEMENT DETECTION ===
    // Track block update positions over time to detect MOVING signal centers
    // Moving center = LIVE PLAYER (not static base)
    private final List<TimedUpdate> recentUpdates = new CopyOnWriteArrayList<>();
    private static final int MOVEMENT_WINDOW_MS = 30000; // 30 second window (was 15, too short)
    private static final int MOVEMENT_SLOTS = 5; // Split window into 5 time slots (was 3)
    private static final double MOVEMENT_THRESHOLD = 3.0; // 3+ blocks center shift = movement (was 8, too strict)
    private boolean playerMovementDetected = false;
    private double movementSpeed = 0; // blocks per second
    private double movementAngle = 0; // direction player is moving

    // === PLAYER FINDER ===
    private final List<PlayerFind> playerFinds = new CopyOnWriteArrayList<>();

    // === Results ===
    private final List<ChunkResult> topResults = new CopyOnWriteArrayList<>();

    // === Trail detection ===
    private double trailAngle = 0;
    private int trailLength = 0;

    // === Teleport detection ===
    private BlockPos lastPos = null;
    private long tickCount = 0;

    // === Cluster result (best cluster from DBSCAN) ===
    private List<Long> bestCluster = new ArrayList<>();

    // === Chunk key helpers ===
    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
    private static int keyX(long key) { return (int) (key >> 32); }
    private static int keyZ(long key) { return (int) key; }

    // Block score lookup
    private static final Map<Block, Integer> SCORES = new HashMap<>();

    // Container blocks (storage = player base)
    private static final Set<Block> CONTAINERS = new HashSet<>();

    // Redstone blocks (farms/machines)
    private static final Set<Block> REDSTONE = new HashSet<>();

    // === RENDER BUBBLE BLOCKS ===
    // Natural terrain blocks that indicate render bubble leaking through anti-ESP
    // When these appear as block updates below y=0, it's the ~3 block render around a player
    private static final Set<Block> RENDER_BUBBLE_BLOCKS = new HashSet<>();

    // Light-emitting blocks
    private static final Set<Block> LIGHT_BLOCKS = new HashSet<>();

    static {
        // === GUARANTEED PLAYER (never in any structure) ===
        SCORES.put(Blocks.BEACON, 60);
        SCORES.put(Blocks.CONDUIT, 50);
        SCORES.put(Blocks.LODESTONE, 45);
        SCORES.put(Blocks.RESPAWN_ANCHOR, 45);
        SCORES.put(Blocks.ENDER_CHEST, 40);
        // NOTE: Enchanting table REMOVED from guaranteed — appears in raided bases
        SCORES.put(Blocks.ENCHANTING_TABLE, 15);

        // === VERY LIKELY PLAYER ===
        SCORES.put(Blocks.ANVIL, 20);
        SCORES.put(Blocks.CHIPPED_ANVIL, 20);
        SCORES.put(Blocks.DAMAGED_ANVIL, 20);
        SCORES.put(Blocks.BREWING_STAND, 18);
        SCORES.put(Blocks.JUKEBOX, 10);
        SCORES.put(Blocks.NOTE_BLOCK, 6);
        SCORES.put(Blocks.CAMPFIRE, 7);
        SCORES.put(Blocks.SOUL_CAMPFIRE, 7);
        SCORES.put(Blocks.TARGET, 10);
        SCORES.put(Blocks.DAYLIGHT_DETECTOR, 12);

        // === MODERATE CONFIDENCE ===
        SCORES.put(Blocks.STONECUTTER, 5);
        SCORES.put(Blocks.GRINDSTONE, 5);
        SCORES.put(Blocks.LOOM, 4);
        SCORES.put(Blocks.CARTOGRAPHY_TABLE, 4);
        SCORES.put(Blocks.FLETCHING_TABLE, 4);
        SCORES.put(Blocks.LADDER, 2);
        SCORES.put(Blocks.FARMLAND, 3);
        SCORES.put(Blocks.BEE_NEST, 3);
        SCORES.put(Blocks.BEEHIVE, 8);

        // === CONTAINERS (storage = player base) ===
        CONTAINERS.add(Blocks.CHEST);
        CONTAINERS.add(Blocks.TRAPPED_CHEST);
        CONTAINERS.add(Blocks.BARREL);
        CONTAINERS.add(Blocks.DISPENSER);
        CONTAINERS.add(Blocks.BREWING_STAND);

        // === REDSTONE (farms/machines) ===
        REDSTONE.add(Blocks.HOPPER);
        REDSTONE.add(Blocks.DROPPER);
        REDSTONE.add(Blocks.OBSERVER);
        REDSTONE.add(Blocks.COMPARATOR);
        REDSTONE.add(Blocks.REPEATER);
        REDSTONE.add(Blocks.STICKY_PISTON);
        REDSTONE.add(Blocks.PISTON);
        REDSTONE.add(Blocks.REDSTONE_WIRE);
        REDSTONE.add(Blocks.REDSTONE_LAMP);
        REDSTONE.add(Blocks.REDSTONE_TORCH);
        REDSTONE.add(Blocks.REDSTONE_WALL_TORCH);
        REDSTONE.add(Blocks.REDSTONE_BLOCK);
        REDSTONE.add(Blocks.DISPENSER);

        // === TRAVEL CHAMBER BLOCKS (filter these out) ===
        TRAVEL_BLOCKS.add(Blocks.OBSIDIAN);
        TRAVEL_BLOCKS.add(Blocks.CRYING_OBSIDIAN);
        TRAVEL_BLOCKS.add(Blocks.END_PORTAL_FRAME);
        TRAVEL_BLOCKS.add(Blocks.END_STONE_BRICKS);
        TRAVEL_BLOCKS.add(Blocks.PURPUR_BLOCK);
        TRAVEL_BLOCKS.add(Blocks.PURPUR_PILLAR);
        TRAVEL_BLOCKS.add(Blocks.NETHER_PORTAL);

        // === LIGHT-EMITTING BLOCKS ===
        LIGHT_BLOCKS.add(Blocks.TORCH);
        LIGHT_BLOCKS.add(Blocks.WALL_TORCH);
        LIGHT_BLOCKS.add(Blocks.SOUL_TORCH);
        LIGHT_BLOCKS.add(Blocks.SOUL_WALL_TORCH);
        LIGHT_BLOCKS.add(Blocks.LANTERN);
        LIGHT_BLOCKS.add(Blocks.SOUL_LANTERN);
        LIGHT_BLOCKS.add(Blocks.GLOWSTONE);
        LIGHT_BLOCKS.add(Blocks.SEA_LANTERN);
        // REDSTONE_LAMP REMOVED — toggles from redstone farms, not players
        LIGHT_BLOCKS.add(Blocks.SHROOMLIGHT);
        LIGHT_BLOCKS.add(Blocks.END_ROD);
        LIGHT_BLOCKS.add(Blocks.CAMPFIRE);
        LIGHT_BLOCKS.add(Blocks.SOUL_CAMPFIRE);
        LIGHT_BLOCKS.add(Blocks.JACK_O_LANTERN);

        // === RENDER BUBBLE BLOCKS ===
        // Natural terrain that the anti-ESP leaks around players
        // When these update below y=0, it's the render bubble
        RENDER_BUBBLE_BLOCKS.add(Blocks.STONE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DEEPSLATE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DIRT);
        RENDER_BUBBLE_BLOCKS.add(Blocks.COARSE_DIRT);
        RENDER_BUBBLE_BLOCKS.add(Blocks.GRAVEL);
        RENDER_BUBBLE_BLOCKS.add(Blocks.GRANITE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DIORITE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.ANDESITE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.TUFF);
        RENDER_BUBBLE_BLOCKS.add(Blocks.CALCITE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DRIPSTONE_BLOCK);
        RENDER_BUBBLE_BLOCKS.add(Blocks.COAL_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.IRON_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.GOLD_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DIAMOND_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.LAPIS_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.REDSTONE_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.EMERALD_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.COPPER_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DEEPSLATE_COAL_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DEEPSLATE_IRON_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DEEPSLATE_GOLD_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DEEPSLATE_DIAMOND_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DEEPSLATE_LAPIS_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DEEPSLATE_REDSTONE_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DEEPSLATE_EMERALD_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.DEEPSLATE_COPPER_ORE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.BEDROCK);
        RENDER_BUBBLE_BLOCKS.add(Blocks.OBSIDIAN);
        RENDER_BUBBLE_BLOCKS.add(Blocks.AMETHYST_BLOCK);
        RENDER_BUBBLE_BLOCKS.add(Blocks.SMOOTH_BASALT);
        RENDER_BUBBLE_BLOCKS.add(Blocks.CLAY);
        RENDER_BUBBLE_BLOCKS.add(Blocks.SAND);
        RENDER_BUBBLE_BLOCKS.add(Blocks.SANDSTONE);
        RENDER_BUBBLE_BLOCKS.add(Blocks.MUD);

        // === PLAYER SOUNDS — sounds ONLY a player makes ===
        // These sounds below y=0 = 100% player
        PLAYER_SOUNDS.add("entity.player.hurt");
        PLAYER_SOUNDS.add("entity.player.death");
        PLAYER_SOUNDS.add("entity.player.attack.strong");
        PLAYER_SOUNDS.add("entity.player.attack.weak");
        PLAYER_SOUNDS.add("entity.player.attack.sweep");
        PLAYER_SOUNDS.add("entity.player.attack.crit");
        PLAYER_SOUNDS.add("entity.player.attack.knockback");
        PLAYER_SOUNDS.add("entity.player.attack.nodamage");
        PLAYER_SOUNDS.add("entity.player.burp");
        PLAYER_SOUNDS.add("entity.player.breath");
        PLAYER_SOUNDS.add("entity.player.swim");
        PLAYER_SOUNDS.add("entity.player.splash");
        PLAYER_SOUNDS.add("entity.player.splash.high_speed");
        PLAYER_SOUNDS.add("entity.player.big_fall");
        PLAYER_SOUNDS.add("entity.player.small_fall");
        PLAYER_SOUNDS.add("entity.player.levelup");
        // Mining/placing sounds — could be player
        PLAYER_SOUNDS.add("entity.item.pickup");
        PLAYER_SOUNDS.add("entity.experience_orb.pickup");
        // Armor/equip
        PLAYER_SOUNDS.add("item.armor.equip_netherite");
        PLAYER_SOUNDS.add("item.armor.equip_diamond");
        PLAYER_SOUNDS.add("item.armor.equip_iron");
        PLAYER_SOUNDS.add("item.armor.equip_gold");
        PLAYER_SOUNDS.add("item.armor.equip_chain");
        PLAYER_SOUNDS.add("item.armor.equip_leather");
        PLAYER_SOUNDS.add("item.armor.equip_elytra");
        // Eating/drinking
        PLAYER_SOUNDS.add("entity.generic.eat");
        PLAYER_SOUNDS.add("entity.generic.drink");
        // Chest/container interaction
        PLAYER_SOUNDS.add("block.chest.open");
        PLAYER_SOUNDS.add("block.chest.close");
        PLAYER_SOUNDS.add("block.ender_chest.open");
        PLAYER_SOUNDS.add("block.ender_chest.close");
        PLAYER_SOUNDS.add("block.barrel.open");
        PLAYER_SOUNDS.add("block.barrel.close");
        PLAYER_SOUNDS.add("block.shulker_box.open");
        PLAYER_SOUNDS.add("block.shulker_box.close");
        // Crafting/anvil
        PLAYER_SOUNDS.add("block.anvil.use");
        PLAYER_SOUNDS.add("block.enchantment_table.use");
        PLAYER_SOUNDS.add("block.brewing_stand.brew");
        // Totem
        PLAYER_SOUNDS.add("item.totem.use");
        // Elytra
        PLAYER_SOUNDS.add("item.elytra.flying");
        // Trident
        PLAYER_SOUNDS.add("item.trident.throw");
        PLAYER_SOUNDS.add("item.trident.return");
        // Crossbow/bow
        PLAYER_SOUNDS.add("item.crossbow.shoot");
        PLAYER_SOUNDS.add("entity.arrow.shoot");
        PLAYER_SOUNDS.add("item.crossbow.loading_start");
        PLAYER_SOUNDS.add("item.crossbow.loading_middle");
        PLAYER_SOUNDS.add("item.crossbow.loading_end");
    }

    public static BaseFinder getInstance() {
        return INSTANCE;
    }

    public void init() {
        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            try {
                onChunkLoad(chunk);
            } catch (Exception e) {
                // Silently ignore
            }
        });
    }

    // ==========================================
    // CHUNK LOAD — scan for everything
    // ==========================================

    private void onChunkLoad(LevelChunk chunk) {
        int cx = chunk.getPos().x();
        int cz = chunk.getPos().z();
        long key = chunkKey(cx, cz);

        if (StealthMode.isNearSpawn(cx, cz)) return;

        allSeen.add(key);

        // === INSTANT BYPASS: Only with significant non-environmental block updates ===
        if (bypassState == BypassState.SCANNING || bypassState == BypassState.NOTHING) {
            // v19.2: Raised from 3 to 10 — leaves/vines won't reach this
            if (playerBlockUpdates.containsKey(key) && playerBlockUpdates.get(key) >= 10) {
                checkInstantBypass(chunk, key);
            }
        }

        // === INHABITED TIME CHECK ===
        try {
            long inhabited = chunk.getInhabitedTime();
            if (inhabited > 200) {
                inhabitedChunks.put(key, inhabited);
            }
        } catch (Exception ignored) {}

        // === DUG CHECK ===
        try {
            dugChecker.analyzeChunk(chunk);
        } catch (Exception ignored) {}

        // === BLOCK SCAN (score + spawners + containers + redstone + travel) ===
        if (!chunkScores.containsKey(key)) {
            int score = 0;
            int spawnerCount = 0;
            int containerCount = 0;
            int redstoneCount = 0;
            int travelCount = 0;
            int uniqueBlockTypes = 0;
            Set<Block> seenBlocks = new HashSet<>();

            for (LevelChunkSection section : chunk.getSections()) {
                if (section == null || section.hasOnlyAir()) continue;

                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        for (int y = 0; y < 16; y++) {
                            BlockState state = section.getStates().get(x, y, z);
                            Block block = state.getBlock();

                            if (block == Blocks.SPAWNER) spawnerCount++;
                            if (CONTAINERS.contains(block)) containerCount++;
                            if (REDSTONE.contains(block)) redstoneCount++;
                            if (TRAVEL_BLOCKS.contains(block)) travelCount++;

                            int bs = getBlockScore(state);
                            if (bs > 0) {
                                score += bs;
                                seenBlocks.add(block);
                            }
                        }
                    }
                }
            }
            uniqueBlockTypes = seenBlocks.size();

            if (score > 0) chunkScores.put(key, score);
            if (spawnerCount > 0) spawnersByChunk.put(key, spawnerCount);
            if (containerCount > 0) containersByChunk.put(key, containerCount);
            if (redstoneCount > 0) redstoneByChunk.put(key, redstoneCount);
            if (travelCount > 0) travelBlocksByChunk.put(key, travelCount);

            // === TRAVEL CHAMBER DETECTION ===
            if (travelCount >= 8 && containerCount <= 1 && redstoneCount <= 2 && uniqueBlockTypes <= 4) {
                travelChamberChunks.add(key);
            }

            // === GUARANTEED PLAYER BLOCK TRACKING ===
            // These blocks NEVER appear in structures — 100% player placed
            // NOTE: Enchanting table REMOVED — too common in raided bases
            for (LevelChunkSection section2 : chunk.getSections()) {
                if (section2 == null || section2.hasOnlyAir()) continue;
                boolean found = false;
                for (int gx = 0; gx < 16 && !found; gx++) {
                    for (int gz = 0; gz < 16 && !found; gz++) {
                        for (int gy = 0; gy < 16 && !found; gy++) {
                            Block gb = section2.getStates().get(gx, gy, gz).getBlock();
                            if (gb == Blocks.BEACON || gb == Blocks.CONDUIT ||
                                gb == Blocks.LODESTONE || gb == Blocks.RESPAWN_ANCHOR) {
                                guaranteedPlayerChunks.add(key);
                                found = true;
                            }
                            // Shulker box
                            if (!found) {
                                try {
                                    String gpath = BuiltInRegistries.BLOCK.getKey(gb).getPath();
                                    if (gpath.contains("shulker_box")) {
                                        guaranteedPlayerChunks.add(key);
                                        found = true;
                                    }
                                } catch (Exception ignored) {}
                            }
                        }
                    }
                }
                if (found) break;
            }
        }
    }

    // ==========================================
    // INSTANT BYPASS — skip scan timer for guaranteed signals
    // ==========================================

    private void checkInstantBypass(LevelChunk chunk, long key) {
        int cx = chunk.getPos().x();
        int cz = chunk.getPos().z();

        boolean hasGuaranteed = false;
        for (LevelChunkSection section : chunk.getSections()) {
            if (section == null || section.hasOnlyAir()) continue;
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = 0; y < 16; y++) {
                        Block block = section.getStates().get(x, y, z).getBlock();
                        // Guaranteed player blocks — NEVER in structures
                        if (block == Blocks.BEACON || block == Blocks.CONDUIT ||
                            block == Blocks.LODESTONE || block == Blocks.RESPAWN_ANCHOR ||
                            block == Blocks.ENDER_CHEST) {
                            hasGuaranteed = true;
                            break;
                        }
                        // Shulker box check
                        try {
                            String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
                            if (path.contains("shulker_box")) {
                                hasGuaranteed = true;
                                break;
                            }
                        } catch (Exception ignored) {}
                    }
                    if (hasGuaranteed) break;
                }
                if (hasGuaranteed) break;
            }
            if (hasGuaranteed) break;
        }

        if (hasGuaranteed) {
            // INSTANT DETECT — no waiting for scan timer
            bypassState = BypassState.BYPASS_DETECTED;
            bypassCentroidX = cx * 16 + 8;
            bypassCentroidZ = cz * 16 + 8;
            bypassSpreadRadius = 16;
            bypassConfidence = 85;

            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.sendSystemMessage(
                    net.minecraft.network.chat.Component.literal(
                        "\u00a7a[Bypass] \u00a7fINSTANT DETECT! Guaranteed player block found!")
                );
                try {
                    mc.player.playSound(
                        net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(),
                        1.0F, 2.5F);
                } catch (Exception ignored) {}
            }
        }
    }

    // ==========================================
    // BLOCK UPDATE — NewChunks + activity + light
    // ==========================================

    public void onBlockUpdate(BlockPos pos, BlockState state) {
        int chunkX = pos.getX() >> 4;
        int chunkZ = pos.getZ() >> 4;
        long chunkKey = chunkKey(chunkX, chunkZ);

        if (StealthMode.isNearSpawn(chunkX, chunkZ)) return;

        blockUpdates.merge(chunkKey, 1, Integer::sum);

        Block block = state.getBlock();
        int blockY = pos.getY();

        // === v19.2: AGGRESSIVE ENVIRONMENTAL FILTER ===
        // ANYTHING that updates on its own WITHOUT a player = NOT a live signal
        // This includes: redstone, farms, nature, weather, gravity, growth, decay
        boolean isAutoBlock = REDSTONE.contains(block) || CONTAINERS.contains(block)
            || block == Blocks.SPAWNER || block == Blocks.WATER || block == Blocks.LAVA
            || block == Blocks.KELP || block == Blocks.KELP_PLANT
            || block == Blocks.SUGAR_CANE || block == Blocks.BAMBOO
            || block == Blocks.CACTUS || block == Blocks.SNOW
            || block == Blocks.ICE || block == Blocks.FROSTED_ICE
            || block == Blocks.FARMLAND || block == Blocks.COMPOSTER
            || block == Blocks.POINTED_DRIPSTONE || block == Blocks.MOSS_BLOCK
            || block == Blocks.MOSS_CARPET || block == Blocks.SCULK
            || block == Blocks.SCULK_SENSOR || block == Blocks.SCULK_CATALYST
            || block == Blocks.SCULK_SHRIEKER || block == Blocks.SCULK_VEIN;
        // String-based check for large groups of similar blocks
        if (!isAutoBlock) {
            try {
                String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
                if (path.contains("fire") || path.contains("bubble") || path.contains("candle")
                    || path.contains("leaves") || path.contains("vine") || path.contains("grass")
                    || path.contains("fern") || path.contains("flower") || path.contains("tulip")
                    || path.contains("daisy") || path.contains("orchid") || path.contains("allium")
                    || path.contains("poppy") || path.contains("dandelion") || path.contains("azure")
                    || path.contains("cornflower") || path.contains("lily") || path.contains("wither_rose")
                    || path.contains("mushroom") || path.contains("sapling") || path.contains("propagule")
                    || path.contains("crop") || path.contains("wheat") || path.contains("carrot")
                    || path.contains("potato") || path.contains("beetroot") || path.contains("melon")
                    || path.contains("pumpkin") || path.contains("cocoa") || path.contains("sweet_berry")
                    || path.contains("snow") || path.contains("sand") || path.contains("gravel")
                    || path.contains("concrete_powder") || path.contains("anvil")
                    || path.contains("dripleaf") || path.contains("hanging_roots")
                    || path.contains("spore_blossom") || path.contains("azalea")
                    || path.contains("moss") || path.contains("lichen")
                    || path.contains("rail") || path.contains("door") || path.contains("gate")
                    || path.contains("pressure_plate") || path.contains("button")
                    || path.contains("tripwire") || path.contains("target")
                    || path.contains("bell") || path.contains("scaffolding")
                    || path.contains("coral") || path.contains("sea_pickle")
                    || path.contains("turtle_egg") || path.contains("frogspawn")
                    || path.contains("suspicious") || path.contains("sniffer")) {
                    isAutoBlock = true;
                }
            } catch (Exception ignored) {}
        }

        if (!isAutoBlock && !state.isAir()) {
            // REAL player-caused update: block placed/broken by player
            playerBlockUpdates.merge(chunkKey, 1, Integer::sum);
        }

        // === PLAYER MOVEMENT: Track ONLY real player updates ===
        if (!isAutoBlock && !state.isAir()) {
            recentUpdates.add(new TimedUpdate(pos.getX(), pos.getZ(), System.currentTimeMillis()));
        }

        // === v19.4.2: RENDER BUBBLE DETECTION v2 ===
        // Anti-ESP sends ~3 block render bubble around hidden players below y=0.
        // If we receive ANY block data below y=0 in a chunk that was loaded 5+ seconds ago,
        // that's NOT chunk loading — it's a player's render bubble!
        // Previous version failed because chunk loading triggered false positives.
        // Now we have chunk load tracking to avoid that.
        if (blockY < 0) {
            Long loadedAt = chunkLoadTime.get(chunkKey);
            long now = System.currentTimeMillis();

            // Only count if chunk was loaded more than 5 seconds ago
            // AND we're not underground ourselves (our own render bubble)
            Minecraft mcBubble = Minecraft.getInstance();
            boolean weAreUnderground = mcBubble.player != null && mcBubble.player.blockPosition().getY() < 0;

            if (loadedAt != null && now - loadedAt > CHUNK_LOAD_GRACE_MS && !weAreUnderground) {
                // Skip blocks near us (within 2 chunks)
                if (mcBubble.player != null) {
                    int pCX = mcBubble.player.blockPosition().getX() >> 4;
                    int pCZ = mcBubble.player.blockPosition().getZ() >> 4;
                    if (Math.abs(chunkX - pCX) <= 2 && Math.abs(chunkZ - pCZ) <= 2) {
                        // Too close — might be our own data
                    } else {
                        // RENDER BUBBLE DETECTED — block below y=0 in loaded chunk!
                        // v19.7: Track in SEPARATE counter — not mixed with other signals
                        renderBubbleHits.merge(chunkKey, 1, Integer::sum);
                        playerBlockUpdates.merge(chunkKey, 10, Integer::sum); // Also add to signal
                        recentUpdates.add(new TimedUpdate(pos.getX(), pos.getZ(), now));
                    }
                }
            }
        }

        if (block == Blocks.SPAWNER) {
            long bpos = BlockPos.asLong(pos.getX(), pos.getY(), pos.getZ());
            if (spawnerPositions.add(bpos)) {
                spawnersByChunk.merge(chunkKey, 1, Integer::sum);
            }
        }

        // Container placed/broken
        if (CONTAINERS.contains(block)) {
            containersByChunk.merge(chunkKey, 1, Integer::sum);
        }

        // Redstone activity
        if (REDSTONE.contains(block)) {
            redstoneByChunk.merge(chunkKey, 1, Integer::sum);
        }

        // Light tracking — EXCLUDE redstone lamps (they toggle automatically in farms!)
        // Only track REAL player light: torches, lanterns, campfires
        if (LIGHT_BLOCKS.contains(block) && block != Blocks.REDSTONE_LAMP) {
            lightChanges.merge(chunkKey, 1, Integer::sum);

            long now = System.currentTimeMillis();
            long[] stamps = lightChangeTimestamps.computeIfAbsent(chunkKey, k -> new long[16]);
            System.arraycopy(stamps, 1, stamps, 0, stamps.length - 1);
            stamps[stamps.length - 1] = now;
        }

        // NewChunks: fluid flow at chunk boundaries
        FluidState fluid = state.getFluidState();
        if (!fluid.isEmpty() && !fluid.isSource()) {
            int localX = pos.getX() & 15;
            int localZ = pos.getZ() & 15;
            if (localX == 0 || localX == 15 || localZ == 0 || localZ == 15) {
                newChunks.add(chunkKey);
            }
        }
    }

    // ==========================================
    // v19.3: SOUND PACKET DETECTION
    // Anti-ESP blocks block data, NOT sound packets!
    // Player sounds below y=0 = 100% PLAYER
    // ==========================================

    // === v19.4: LIGHT UPDATE PACKET — KEY DETECTION ===
    // Anti-ESP may block block data but NOT light updates.
    // A light update packet for a chunk = someone changed light there (torch placed/broken).
    // This is the core of Specter's PrimeChunkFinder.
    // We track which chunks we've already loaded to avoid false positives from initial chunk load.
    private final Set<Long> initiallyLoadedChunks = ConcurrentHashMap.newKeySet();
    private final Map<Long, Long> chunkLoadTime = new ConcurrentHashMap<>();
    private static final long CHUNK_LOAD_GRACE_MS = 5000; // 5s grace — fast detection

    public void onChunkLoaded(int cx, int cz) {
        long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
        initiallyLoadedChunks.add(key);
        chunkLoadTime.put(key, System.currentTimeMillis());
    }

    public void onLightUpdatePacket(int chunkX, int chunkZ) {
        long key = ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);

        // Skip if chunk was just loaded (initial light data, not player activity)
        Long loadedAt = chunkLoadTime.get(key);
        if (loadedAt != null && System.currentTimeMillis() - loadedAt < CHUNK_LOAD_GRACE_MS) {
            return; // Initial chunk load, ignore
        }

        // Skip chunks near the player (our own light changes)
        Minecraft mcLight = Minecraft.getInstance();
        if (mcLight.player != null) {
            int playerCX = mcLight.player.blockPosition().getX() >> 4;
            int playerCZ = mcLight.player.blockPosition().getZ() >> 4;
            int dx = Math.abs(chunkX - playerCX);
            int dz = Math.abs(chunkZ - playerCZ);
            if (dx <= 1 && dz <= 1) return; // Our own torch
        }

        // This is a REAL light update from another player!
        // Record it as a light change with high signal value
        long now = System.currentTimeMillis();

        // Track in lightChangeTimestamps (used by signal scoring)
        long[] stamps = lightChangeTimestamps.computeIfAbsent(key, k -> new long[8]);
        // Find oldest slot
        int oldestIdx = 0;
        long oldestTime = Long.MAX_VALUE;
        for (int i = 0; i < stamps.length; i++) {
            if (stamps[i] < oldestTime) { oldestTime = stamps[i]; oldestIdx = i; }
        }
        stamps[oldestIdx] = now;

        // Also count in lightChanges
        lightChanges.merge(key, 1, Integer::sum);

        // Also add as playerBlockUpdate (high weight)
        playerBlockUpdates.merge(key, 3, Integer::sum); // Each light update = 3 block updates worth
    }

    public void onSoundPacket(double x, double y, double z, String soundPath) {
        // Only care about sounds below y=0 (underground)
        if (y >= 0) return;
        
        // Ignore sounds near US — those are OUR sounds, not another player
        Minecraft mcSound = Minecraft.getInstance();
        if (mcSound.player != null) {
            double dist = Math.sqrt(Math.pow(x - mcSound.player.getX(), 2) +
                Math.pow(y - mcSound.player.getY(), 2) +
                Math.pow(z - mcSound.player.getZ(), 2));
            if (dist < 20) return; // Within 20 blocks = our own sounds
        }

        // Check if it's a player-specific sound
        boolean isPlayerSound = PLAYER_SOUNDS.contains(soundPath);
        
        // Also catch any sound with "player" in the path
        if (!isPlayerSound && soundPath.contains("player")) {
            isPlayerSound = true;
        }
        
        // Also catch step/footstep sounds (walking) — these have block-specific names
        // e.g. block.stone.step, block.deepslate.step, block.wood.step
        if (!isPlayerSound && soundPath.contains(".step")) {
            isPlayerSound = true;
        }
        
        // Also catch block break/place sounds (mining) below y=0
        if (!isPlayerSound && (soundPath.contains(".break") || soundPath.contains(".place"))) {
            isPlayerSound = true;
        }
        
        if (!isPlayerSound) return;
        
        // PLAYER SOUND DETECTED BELOW y=0!
        soundPlayerDetected = true;
        soundPlayerX = x;
        soundPlayerY = y;
        soundPlayerZ = z;
        
        // Track for confirmation (multiple sounds = more certain)
        long now = System.currentTimeMillis();
        soundTimestamps.add(new long[]{now, (long)(x * 1000), (long)(z * 1000)});
        // Clean old timestamps (older than 30s)
        soundTimestamps.removeIf(t -> now - t[0] > 30000);
        
        // INSTANT PINPOINT — sound = player, period
        bypassState = BypassState.PINPOINTED;
        bypassCentroidX = x;
        bypassCentroidZ = z;
        bypassSpreadRadius = 3; // Sound gives exact position
        bypassConfidence = 100;
        smoothedConfidence = 100;
        centroidLocked = true;
        lockedCentroidX = x;
        lockedCentroidZ = z;
        
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendSystemMessage(
                net.minecraft.network.chat.Component.literal(
                    "\u00a7a[SOUND] \u00a7c\u00a7lPLAYER DETECTED! \u00a7fSound: " + soundPath + 
                    " at " + (int)x + ", " + (int)y + ", " + (int)z)
            );
            try {
                mc.player.playSound(
                    net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(),
                    1.0F, 2.5F);
            } catch (Exception ignored) {}
        }
    }

    public boolean isSoundPlayerDetected() { return soundPlayerDetected; }

    /** Returns true if render bubble was detected in current cluster */
    public boolean hasRenderBubbleDetected() {
        // Check if any chunk in current detection has render bubble hits
        for (Map.Entry<Long, Integer> entry : renderBubbleHits.entrySet()) {
            if (entry.getValue() >= 1) return true;
        }
        return false;
    }
    public double getSoundPlayerY() { return soundPlayerY; }

    // ==========================================
    // ENTITY BELOW Y=0 — BASE/STASH DETECTION
    // ==========================================
    // Anti-ESP hides BLOCKS below y=0 but may not hide ENTITIES.
    // If we see entities below y=0, something is there.
    private final Map<Long, Integer> entityHitsBelow = new ConcurrentHashMap<>();

    public void onEntityBelowY0(double x, double y, double z, String type) {
        int chunkX = ((int) x) >> 4;
        int chunkZ = ((int) z) >> 4;
        long key = chunkKey(chunkX, chunkZ);

        if (StealthMode.isNearSpawn(chunkX, chunkZ)) return;

        // Skip player entities — we want bases/stashes, not player detection here
        String lower = type.toLowerCase();
        if (lower.contains("player")) return;

        entityHitsBelow.merge(key, 1, Integer::sum);

        // Also add to signal strength
        playerBlockUpdates.merge(key, 5, Integer::sum);

        // Add to recent updates for centroid
        recentUpdates.add(new TimedUpdate((int) x, (int) z, System.currentTimeMillis()));
    }

    public boolean hasEntityBelow(long chunkKey) {
        Integer hits = entityHitsBelow.get(chunkKey);
        return hits != null && hits >= 1;
    }

    // ==========================================
    // LIGHT UPDATE PACKET
    // ==========================================

    public void onLightUpdate(int chunkX, int chunkZ, boolean hasSkyChanges, boolean hasBlockChanges) {
        if (!hasBlockChanges) return; // Only block light matters

        long chunkKey = chunkKey(chunkX, chunkZ);
        if (StealthMode.isNearSpawn(chunkX, chunkZ)) return;

        lightChanges.merge(chunkKey, 1, Integer::sum);

        // Track for movement detection
        recentUpdates.add(new TimedUpdate(chunkX * 16 + 8, chunkZ * 16 + 8, System.currentTimeMillis()));

        long now = System.currentTimeMillis();
        long[] stamps = lightChangeTimestamps.computeIfAbsent(chunkKey, k -> new long[16]);
        System.arraycopy(stamps, 1, stamps, 0, stamps.length - 1);
        stamps[stamps.length - 1] = now;
    }

    // ==========================================
    // TICK
    // ==========================================

    public void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) return;
        tickCount++;

        BlockPos currentPos = mc.player.blockPosition();

        // Auto-reset on teleport → enter SCANNING
        if (lastPos != null) {
            double dist = Math.sqrt(lastPos.distSqr(currentPos));
            if (dist > 128) {
                // CROSS-RTP MEMORY: Save strong signals before clearing
                saveToMemory(currentPos.getX(), currentPos.getZ());

                resetForRtp();
                bypassState = BypassState.SCANNING;
                scanTicksElapsed = 0;
                nothingDisplayTicks = 0;

                // Load any persistent signals near new position
                loadFromMemory(currentPos.getX(), currentPos.getZ());

                if (mc.player != null) {
                    mc.player.sendSystemMessage(
                        net.minecraft.network.chat.Component.literal(
                            "\u00a7e[Bypass] \u00a7fScanning...")
                    );
                }
            }
        }
        lastPos = currentPos;

        if (tickCount % 10 == 0) { // Update every 0.5s
            detectPlayerMovement(); // Check if signal center is MOVING
            updateResults(currentPos);
            updatePlayerFinds(currentPos);
            updateBypassState(mc, currentPos);
        }

        if (bypassState == BypassState.NOTHING && nothingDisplayTicks > 0) {
            nothingDisplayTicks--;
        }
    }

    // ==========================================
    // PLAYER MOVEMENT DETECTION
    // ==========================================

    /**
     * Detects if the CENTER of block/light updates is MOVING over time.
     * Split recent updates into time slots → compute centroid of each slot
     * → if centroids shift = player is moving = 100% live player.
     * Static base = centroids stay in same place.
     */
    private void detectPlayerMovement() {
        long now = System.currentTimeMillis();

        // Clean old updates
        recentUpdates.removeIf(u -> now - u.timestamp > MOVEMENT_WINDOW_MS);

        if (recentUpdates.size() < 6) {
            playerMovementDetected = false;
            movementSpeed = 0;
            return;
        }

        // Split into time slots
        long slotSize = MOVEMENT_WINDOW_MS / MOVEMENT_SLOTS;
        double[] slotX = new double[MOVEMENT_SLOTS];
        double[] slotZ = new double[MOVEMENT_SLOTS];
        int[] slotCount = new int[MOVEMENT_SLOTS];

        for (TimedUpdate u : recentUpdates) {
            long age = now - u.timestamp;
            int slot = Math.min((int)(age / slotSize), MOVEMENT_SLOTS - 1);
            slotX[slot] += u.x;
            slotZ[slot] += u.z;
            slotCount[slot]++;
        }

        // Compute centroids for slots that have data
        int validSlots = 0;
        double[] centroidX = new double[MOVEMENT_SLOTS];
        double[] centroidZ = new double[MOVEMENT_SLOTS];
        for (int i = 0; i < MOVEMENT_SLOTS; i++) {
            if (slotCount[i] >= 2) {
                centroidX[i] = slotX[i] / slotCount[i];
                centroidZ[i] = slotZ[i] / slotCount[i];
                validSlots++;
            }
        }

        if (validSlots < 2) {
            playerMovementDetected = false;
            movementSpeed = 0;
            return;
        }

        // Find max distance between any two slot centroids
        double maxShift = 0;
        int earliestSlot = -1, latestSlot = -1;
        for (int i = 0; i < MOVEMENT_SLOTS; i++) {
            if (slotCount[i] < 2) continue;
            for (int j = i + 1; j < MOVEMENT_SLOTS; j++) {
                if (slotCount[j] < 2) continue;
                double dx = centroidX[i] - centroidX[j];
                double dz = centroidZ[i] - centroidZ[j];
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist > maxShift) {
                    maxShift = dist;
                    latestSlot = i;  // slot 0 = most recent
                    earliestSlot = j; // higher slot = older
                }
            }
        }

        playerMovementDetected = maxShift >= MOVEMENT_THRESHOLD;
        movementSpeed = maxShift / (MOVEMENT_WINDOW_MS / 1000.0);

        // Direction: from oldest centroid → newest centroid
        if (playerMovementDetected && earliestSlot >= 0 && latestSlot >= 0) {
            double dx = centroidX[latestSlot] - centroidX[earliestSlot];
            double dz = centroidZ[latestSlot] - centroidZ[earliestSlot];
            movementAngle = Math.toDegrees(Math.atan2(-dx, dz));
        }
    }

    // ==========================================
    // CROSS-RTP MEMORY
    // ==========================================

    private void saveToMemory(double px, double pz) {
        Map<Long, Double> signals = computeSignalMap();
        for (Map.Entry<Long, Double> entry : signals.entrySet()) {
            if (entry.getValue() >= 30) {
                // Strong signal — save it
                persistentSignals.merge(entry.getKey(), entry.getValue(), Math::max);
            }
        }
        lastRtpX = px;
        lastRtpZ = pz;
    }

    private void loadFromMemory(double px, double pz) {
        // Load persistent signals that are within range of new position
        Iterator<Map.Entry<Long, Double>> it = persistentSignals.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Double> entry = it.next();
            long key = entry.getKey();
            int cx = keyX(key);
            int cz = keyZ(key);
            double bx = cx * 16 + 8;
            double bz = cz * 16 + 8;
            double dist = Math.sqrt((bx - px) * (bx - px) + (bz - pz) * (bz - pz));

            if (dist <= MEMORY_RANGE) {
                // Within range — this signal is still relevant
                // It will be picked up by computeSignalMap via persistentSignals
            } else {
                // Too far — remove from memory
                it.remove();
            }
        }
    }

    // ==========================================
    // BYPASS STATE MACHINE
    // ==========================================

    private void updateBypassState(Minecraft mc, BlockPos playerPos) {
        double px = playerPos.getX();
        double pz = playerPos.getZ();

        Map<Long, Double> signalMap = computeSignalMap();

        // === DBSCAN CLUSTERING ===
        // Group signals into clusters — find the DENSEST one
        List<List<Long>> clusters = dbscanCluster(signalMap);

        // Find best cluster (highest total signal)
        List<Long> best = null;
        double bestTotal = 0;
        for (List<Long> cluster : clusters) {
            double total = 0;
            for (Long key : cluster) {
                total += signalMap.getOrDefault(key, 0.0);
            }
            if (total > bestTotal) {
                bestTotal = total;
                best = cluster;
            }
        }

        if (best != null && !best.isEmpty()) {
            bestCluster = best;
        }

        // Calculate centroid from BEST CLUSTER only (top N within it)
        double totalWeight = 0;
        double weightedX = 0;
        double weightedZ = 0;
        double maxSignal = 0;
        int strongChunks = 0;

        // Sort cluster by signal strength
        List<Map.Entry<Long, Double>> clusterEntries = new ArrayList<>();
        for (Long key : bestCluster) {
            Double sig = signalMap.get(key);
            if (sig != null) {
                clusterEntries.add(Map.entry(key, sig));
            }
        }
        clusterEntries.sort(Map.Entry.<Long, Double>comparingByValue().reversed());

        int used = 0;
        for (Map.Entry<Long, Double> entry : clusterEntries) {
            double signal = entry.getValue();
            if (signal >= 20) strongChunks++;
            if (signal > maxSignal) maxSignal = signal;

            if (used < TOP_N_CHUNKS) {
                long key = entry.getKey();
                int cx = keyX(key);
                int cz = keyZ(key);
                double bx = cx * 16 + 8;
                double bz = cz * 16 + 8;

                totalWeight += signal;
                weightedX += bx * signal;
                weightedZ += bz * signal;
                used++;
            }
        }

        // Also count all strong chunks across ALL signals (not just cluster)
        int totalStrongChunks = 0;
        for (Double val : signalMap.values()) {
            if (val >= 20) totalStrongChunks++;
        }

        // === v19.2: STRICT LIVE SIGNAL CHECK ===
        // Live signal = PROOF that a player is there RIGHT NOW
        // Must be: player movement detected, OR many non-environmental block updates
        // Light changes alone are NOT enough (torches in old bases, natural light)
        boolean hasLiveSignal = false;

        // TIER 1: Player movement = GUARANTEED live (blocks moving in pattern)
        if (playerMovementDetected) {
            hasLiveSignal = true;
        }

        // TIER 2: Non-environmental block updates in cluster chunks
        if (!hasLiveSignal) {
            int totalPlayerUpdatesInCluster = 0;
            for (Long clKey : bestCluster) {
                Integer pbu = playerBlockUpdates.get(clKey);
                if (pbu != null) totalPlayerUpdatesInCluster += pbu;
            }
            // 5+ REAL block updates (environmental already filtered)
            if (totalPlayerUpdatesInCluster >= 5) {
                hasLiveSignal = true;
            }
        }

        // TIER 3: Rapid light changes in cluster chunks
        if (!hasLiveSignal) {
            long liveCheckNow = System.currentTimeMillis();
            int rapidLightChunks = 0;
            for (Long clKey : bestCluster) {
                long[] stamps = lightChangeTimestamps.get(clKey);
                if (stamps != null) {
                    int recentCount = 0;
                    for (long t : stamps) {
                        if (t > 0 && liveCheckNow - t < LIGHT_WINDOW_MS) recentCount++;
                    }
                    if (recentCount >= 2) rapidLightChunks++;
                }
            }
            // 1+ chunk with rapid light = live signal
            if (rapidLightChunks >= 1) {
                hasLiveSignal = true;
            }
        }

        // TIER 4: Sound detection (if anti-cheat allows sounds below y=0)
        if (!hasLiveSignal && soundPlayerDetected) {
            hasLiveSignal = true;
        }

        // === TRAVEL CHAMBER FILTER ===
        // If best cluster is ONLY travel chamber chunks, ignore it entirely
        boolean clusterIsTravelChamber = false;
        if (!bestCluster.isEmpty()) {
            int travelChunksInCluster = 0;
            int totalChunksInCluster = bestCluster.size();
            for (Long clKey : bestCluster) {
                if (travelChamberChunks.contains(clKey)) travelChunksInCluster++;
            }
            // If majority of cluster is travel chamber blocks, skip it
            if (totalChunksInCluster <= 3 && travelChunksInCluster > 0 &&
                (double) travelChunksInCluster / totalChunksInCluster >= 0.5) {
                clusterIsTravelChamber = true;
            }
        }

        // Compute raw confidence for EMA
        int rawConfidence = computeBypassConfidence(maxSignal, strongChunks, 
            computeSpread(clusterEntries, totalWeight > 0 ? weightedX / totalWeight : bypassCentroidX,
                          totalWeight > 0 ? weightedZ / totalWeight : bypassCentroidZ),
            bestCluster.size());

        // === v19.5: PLAYER-ONLY MODE ===
        // ONLY detect actual players, NOT bases/farms/stashes.
        // Requires hasLiveSignal (movement, render bubble, or sound)
        // Movement = blocks shifting position over time = live player
        // Render bubble = block data below y=0 in already-loaded chunk = player there
        // No live signal = old base/farm = SKIP

        // v19.7: Check DEDICATED render bubble counter — not mixed with other signals
        boolean hasRenderBubble = false;
        for (Long clKey : bestCluster) {
            Integer rbh = renderBubbleHits.get(clKey);
            // Even 1 render bubble block = player (block below y=0 in loaded chunk after 5s)
            if (rbh != null && rbh >= 1) {
                hasRenderBubble = true;
                break;
            }
        }

        // v19.8: Check for entities below y=0 too (bases/stashes)
        boolean hasEntitySignal = false;
        for (Long clKey : bestCluster) {
            if (hasEntityBelow(clKey)) {
                hasEntitySignal = true;
                break;
            }
        }

        // Render bubble = PLAYER, entity = BASE/STASH
        boolean isLivePlayer = hasRenderBubble;
        boolean isBase = hasEntitySignal && !hasRenderBubble;

        switch (bypassState) {
            case SCANNING:
                scanTicksElapsed++;
                // v19.8: Render bubble = player, entity = base/stash
                if (isLivePlayer || isBase) {
                    bypassState = BypassState.BYPASS_DETECTED;
                    bypassCentroidX = weightedX / totalWeight;
                    bypassCentroidZ = weightedZ / totalWeight;
                    bypassSpreadRadius = computeSpread(clusterEntries, bypassCentroidX, bypassCentroidZ);
                    smoothedConfidence = rawConfidence; // Initialize EMA
                    bypassConfidence = smoothedConfidence;
                    centroidLocked = false;
                    if (mc.player != null) {
                        mc.player.sendSystemMessage(
                            net.minecraft.network.chat.Component.literal(
                                "\u00a7a[Bypass] \u00a7fBypass chunk detected! Fly toward arrows.")
                        );
                        try {
                            mc.player.playSound(
                                net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(),
                                1.0F, 2.0F);
                        } catch (Exception ignored) {}
                    }
                } else if (scanTicksElapsed >= SCAN_TIMEOUT_TICKS) {
                    bypassState = BypassState.NOTHING;
                    nothingDisplayTicks = NOTHING_DISPLAY_TICKS;
                }
                break;

            case BYPASS_DETECTED:
            case NARROWING:
                if (strongChunks == 0 && totalStrongChunks == 0) {
                    bypassState = BypassState.SCANNING;
                    scanTicksElapsed = 0;
                    centroidLocked = false;
                    break;
                }
                if (totalWeight > 0) {
                    // Smooth centroid movement (EMA) — no sudden jumps
                    double newX = weightedX / totalWeight;
                    double newZ = weightedZ / totalWeight;
                    bypassCentroidX = bypassCentroidX * 0.7 + newX * 0.3;
                    bypassCentroidZ = bypassCentroidZ * 0.7 + newZ * 0.3;
                }
                bypassSpreadRadius = computeSpread(clusterEntries, bypassCentroidX, bypassCentroidZ);

                // EMA confidence — no jumping
                smoothedConfidence = (int)(smoothedConfidence * (1.0 - CONFIDENCE_EMA) + rawConfidence * CONFIDENCE_EMA);
                bypassConfidence = smoothedConfidence;

                // === v19.5: PLAYER-ONLY PINPOINT ===
                // We only get here with live player proof, so always PLAYER
                // v19.5: Always pinpoint when close enough
                if (bypassSpreadRadius <= PINPOINT_RADIUS && bypassConfidence >= 30) {
                    if (bypassState != BypassState.PINPOINTED) {
                        bypassState = BypassState.PINPOINTED;
                        // === LOCK CENTROID ON PINPOINT ===
                        centroidLocked = true;
                        lockedCentroidX = bypassCentroidX;
                        lockedCentroidZ = bypassCentroidZ;
                        if (mc.player != null) {
                            mc.player.sendSystemMessage(
                                net.minecraft.network.chat.Component.literal(
                                    "\u00a7a[Bypass] \u00a7fPINPOINTED! Player/base below.")
                            );
                            try {
                                mc.player.playSound(
                                    net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(),
                                    1.0F, 2.5F);
                            } catch (Exception ignored) {}
                        }
                    }
                } else if (bypassSpreadRadius <= NARROW_RADIUS) {
                    bypassState = BypassState.NARROWING;
                } else {
                    bypassState = BypassState.BYPASS_DETECTED;
                }
                break;

            case PINPOINTED:
                // === CENTROID IS LOCKED — only micro-adjust ===
                if (centroidLocked && totalWeight > 0) {
                    double newX = weightedX / totalWeight;
                    double newZ = weightedZ / totalWeight;
                    double drift = Math.sqrt((newX - lockedCentroidX) * (newX - lockedCentroidX) +
                                             (newZ - lockedCentroidZ) * (newZ - lockedCentroidZ));
                    if (drift <= CENTROID_LOCK_DRIFT) {
                        // Small drift OK — micro-adjust with heavy smoothing
                        bypassCentroidX = bypassCentroidX * 0.95 + newX * 0.05;
                        bypassCentroidZ = bypassCentroidZ * 0.95 + newZ * 0.05;
                    }
                    // If drift > CENTROID_LOCK_DRIFT, DON'T MOVE AT ALL
                    // The pinpoint stays where it was locked
                }
                bypassSpreadRadius = computeSpread(clusterEntries, bypassCentroidX, bypassCentroidZ);

                // EMA confidence — very slow in pinpoint
                smoothedConfidence = (int)(smoothedConfidence * 0.92 + rawConfidence * 0.08);
                bypassConfidence = smoothedConfidence;

                // If signals completely disappear, go back to scanning
                if (strongChunks == 0 && totalStrongChunks == 0) {
                    bypassState = BypassState.SCANNING;
                    scanTicksElapsed = 0;
                    centroidLocked = false;
                }
                break;

            case NOTHING:
                // v19.8: re-detect on render bubble or entity
                if (isLivePlayer || isBase) {
                    bypassState = BypassState.BYPASS_DETECTED;
                    centroidLocked = false;
                    if (totalWeight > 0) {
                        bypassCentroidX = weightedX / totalWeight;
                        bypassCentroidZ = weightedZ / totalWeight;
                    }
                    bypassSpreadRadius = computeSpread(clusterEntries, bypassCentroidX, bypassCentroidZ);
                    smoothedConfidence = rawConfidence;
                    bypassConfidence = smoothedConfidence;
                }
                break;
        }
    }

    // ==========================================
    // DBSCAN CLUSTERING
    // ==========================================

    private List<List<Long>> dbscanCluster(Map<Long, Double> signals) {
        List<List<Long>> clusters = new ArrayList<>();
        Set<Long> visited = new HashSet<>();

        for (Long key : signals.keySet()) {
            if (visited.contains(key)) continue;
            if (signals.getOrDefault(key, 0.0) < 10) continue; // Lower cluster entry threshold

            // Find neighbors within CLUSTER_RADIUS
            List<Long> neighbors = getNeighbors(key, signals);

            if (neighbors.size() >= CLUSTER_MIN_POINTS) {
                // Start new cluster
                List<Long> cluster = new ArrayList<>();
                expandCluster(key, neighbors, cluster, visited, signals);
                clusters.add(cluster);
            } else {
                visited.add(key);
            }
        }

        // If no clusters, make a single cluster from all strong signals
        if (clusters.isEmpty()) {
            List<Long> fallback = new ArrayList<>();
            for (Map.Entry<Long, Double> entry : signals.entrySet()) {
                if (entry.getValue() >= 10) fallback.add(entry.getKey());
            }
            if (!fallback.isEmpty()) clusters.add(fallback);
        }

        return clusters;
    }

    private void expandCluster(Long point, List<Long> neighbors, List<Long> cluster,
                                Set<Long> visited, Map<Long, Double> signals) {
        visited.add(point);
        cluster.add(point);

        Queue<Long> queue = new LinkedList<>(neighbors);
        while (!queue.isEmpty()) {
            Long next = queue.poll();
            if (visited.contains(next)) continue;
            visited.add(next);
            cluster.add(next);

            List<Long> nextNeighbors = getNeighbors(next, signals);
            if (nextNeighbors.size() >= CLUSTER_MIN_POINTS) {
                queue.addAll(nextNeighbors);
            }
        }
    }

    private List<Long> getNeighbors(Long key, Map<Long, Double> signals) {
        List<Long> result = new ArrayList<>();
        int cx = keyX(key);
        int cz = keyZ(key);
        double bx = cx * 16 + 8;
        double bz = cz * 16 + 8;

        for (Long other : signals.keySet()) {
            if (other.equals(key)) continue;
            if (signals.getOrDefault(other, 0.0) < 10) continue;

            int ox = keyX(other);
            int oz = keyZ(other);
            double obx = ox * 16 + 8;
            double obz = oz * 16 + 8;
            double dist = Math.sqrt((obx - bx) * (obx - bx) + (obz - bz) * (obz - bz));

            if (dist <= CLUSTER_RADIUS) {
                result.add(other);
            }
        }
        return result;
    }

    // ==========================================
    // SIGNAL MAP — merge ALL detection signals
    // ==========================================

    private Map<Long, Double> computeSignalMap() {
        Map<Long, Double> signals = new HashMap<>();

        // ============================================================
        // PRIORITY 1: LIVE SIGNALS (player is actively there NOW)
        // MAX SENSITIVITY — any activity = signal
        // ============================================================

        // 1A. Light changes (LIVE — 3+ in 10s = real player activity)
        long now = System.currentTimeMillis();
        for (Map.Entry<Long, long[]> entry : lightChangeTimestamps.entrySet()) {
            long key = entry.getKey();
            long[] stamps = entry.getValue();
            int recentChanges = 0;
            for (long t : stamps) {
                if (t > 0 && now - t < LIGHT_WINDOW_MS) recentChanges++;
            }
            if (recentChanges >= RAPID_LIGHT_THRESHOLD) {
                signals.merge(key, recentChanges * 80.0, Double::sum);
            }
        }

        // 1B. Block update activity — v19.4: even 2 non-environmental updates = signal
        for (Map.Entry<Long, Integer> entry : playerBlockUpdates.entrySet()) {
            long key = entry.getKey();
            int updates = entry.getValue();
            if (updates >= 2) {
                signals.merge(key, Math.min(updates * 8.0, 200.0), Double::sum);
            }
        }

        // 1C. PLAYER MOVEMENT BONUS — if movement detected, boost ALL live signals
        if (playerMovementDetected) {
            // Movement = 100% player. Triple all existing live signals
            for (Map.Entry<Long, Double> entry : new HashMap<>(signals).entrySet()) {
                signals.put(entry.getKey(), entry.getValue() * 3.0);
            }
        }

        // ============================================================
        // PRIORITY 2: INHABITED TIME (server confirms player was here)
        // ============================================================

        // 2. Inhabited time — only if significant (player spent time here)
        for (Map.Entry<Long, Long> entry : inhabitedChunks.entrySet()) {
            long key = entry.getKey();
            long inhabited = entry.getValue();
            double score = Math.min(inhabited / 300.0, 150.0);
            if (score >= 10) {
                signals.merge(key, score, Double::sum);
            }
        }

        // ============================================================
        // PRIORITY 3: STRUCTURAL EVIDENCE (supports live signals)
        // These alone are NOT enough — they only boost live signals
        // ============================================================

        // 3A. Dug check — contributes signal (boosted if live)
        for (Map.Entry<Long, DugChecker.DugResult> entry : dugChecker.getDugResults().entrySet()) {
            long key = entry.getKey();
            DugChecker.DugResult dug = entry.getValue();
            if (dug.dugScore >= 10) {
                boolean hasLiveSignal = signals.containsKey(key) && signals.get(key) >= 15;
                double score = dug.dugScore * (hasLiveSignal ? 2.0 : 0.8);
                if (dug.flatFloors > 0) score += dug.flatFloors * 15;
                if (dug.placedBlocks > 2) score += dug.placedBlocks * 5;
                signals.merge(key, score, Double::sum);
            }
        }

        // 3B. Block scores — always contribute (boosted with live signal)
        for (Map.Entry<Long, Integer> entry : chunkScores.entrySet()) {
            long key = entry.getKey();
            int bs = entry.getValue();
            if (bs >= 5) {
                boolean hasLiveSignal = signals.containsKey(key) && signals.get(key) >= 15;
                signals.merge(key, bs * (hasLiveSignal ? 1.5 : 0.5), Double::sum);
            }
        }

        // 3C. Containers — only strong if combined with PLAYER activity (not farm)
        for (Map.Entry<Long, Integer> entry : containersByChunk.entrySet()) {
            long key = entry.getKey();
            int count = entry.getValue();
            if (count >= 1) {
                // v19.1: Use playerBlockUpdates — farm hopper/dropper activity doesn't count
                boolean hasActivity = playerBlockUpdates.containsKey(key) && playerBlockUpdates.get(key) >= 3;
                if (hasActivity) {
                    signals.merge(key, count * 25.0, Double::sum);
                } else {
                    signals.merge(key, count * 2.0, Double::sum); // Weak without player activity
                }
            }
        }

        // 3D. Redstone — v19.1: redstone updates are NEVER live signals
        // Active redstone farms generate thousands of updates but NO player
        // Only count if there's also player (non-redstone) block updates
        for (Map.Entry<Long, Integer> entry : redstoneByChunk.entrySet()) {
            long key = entry.getKey();
            int count = entry.getValue();
            if (count >= 3) {
                boolean hasPlayerUpdates = playerBlockUpdates.containsKey(key) && playerBlockUpdates.get(key) >= 5;
                if (hasPlayerUpdates) {
                    // Redstone + player activity = player is AT a farm
                    signals.merge(key, count * 8.0, Double::sum);
                } else {
                    // Redstone alone = just a running farm, NOT a player
                    signals.merge(key, count * 0.5, Double::sum);
                }
            }
        }

        // 3E. Spawners — only if PLAYER activity nearby (not farm activity)
        for (Map.Entry<Long, Integer> entry : spawnersByChunk.entrySet()) {
            long key = entry.getKey();
            int count = entry.getValue();
            if (count >= 2) {
                boolean hasActivity = playerBlockUpdates.containsKey(key) && playerBlockUpdates.get(key) >= 3;
                signals.merge(key, count * (hasActivity ? 12.0 : 1.5), Double::sum);
            }
        }

        // ============================================================
        // BONUSES
        // ============================================================

        // 4. Adjacency bonus — adjacent live chunks = confirmed area
        Map<Long, Double> adjacencyBonus = new HashMap<>();
        for (Map.Entry<Long, Double> entry : signals.entrySet()) {
            if (entry.getValue() < 15) continue; // Only for meaningful signals
            long key = entry.getKey();
            int cx = keyX(key);
            int cz = keyZ(key);

            int adjacentCount = 0;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    long neighborKey = chunkKey(cx + dx, cz + dz);
                    if (signals.containsKey(neighborKey) && signals.get(neighborKey) >= 10) {
                        adjacentCount++;
                    }
                }
            }
            if (adjacentCount >= 1) {
                adjacencyBonus.put(key, entry.getValue() * 0.4 * adjacentCount);
            }
        }
        for (Map.Entry<Long, Double> entry : adjacencyBonus.entrySet()) {
            signals.merge(entry.getKey(), entry.getValue(), Double::sum);
        }

        // 5. Persistent memory from previous RTPs
        for (Map.Entry<Long, Double> entry : persistentSignals.entrySet()) {
            long key = entry.getKey();
            double memSignal = entry.getValue() * 0.4;
            if (memSignal >= 10) {
                signals.merge(key, memSignal, Double::sum);
            }
        }

        // 6. NewChunk penalty — newchunks can't have players
        for (Long key : newChunks) {
            if (signals.containsKey(key)) {
                signals.put(key, signals.get(key) * 0.05);
            }
        }

        // 7. Travel chamber penalty — travel chambers are NOT bases
        for (Long key : travelChamberChunks) {
            if (signals.containsKey(key)) {
                signals.put(key, signals.get(key) * 0.1); // 90% reduction
            }
        }

        // Remove weak signals
        signals.entrySet().removeIf(e -> e.getValue() < 8);

        return signals;
    }

    private double computeSpread(List<Map.Entry<Long, Double>> sortedEntries, double centroidX, double centroidZ) {
        if (sortedEntries.isEmpty()) return 999;

        double totalWeight = 0;
        double weightedDist = 0;
        int used = 0;

        for (Map.Entry<Long, Double> entry : sortedEntries) {
            if (used >= TOP_N_CHUNKS) break;
            if (entry.getValue() < 10) continue;

            long key = entry.getKey();
            double bx = keyX(key) * 16 + 8;
            double bz = keyZ(key) * 16 + 8;
            double dist = Math.sqrt((bx - centroidX) * (bx - centroidX) + (bz - centroidZ) * (bz - centroidZ));
            weightedDist += dist * entry.getValue();
            totalWeight += entry.getValue();
            used++;
        }

        return totalWeight > 0 ? weightedDist / totalWeight : 999;
    }

    private int computeBypassConfidence(double maxSignal, int strongChunks, double spreadRadius, int clusterSize) {
        double conf = Math.min(maxSignal / 1.8, 55);
        conf += Math.min(strongChunks * 5, 20);

        if (spreadRadius < PINPOINT_RADIUS) conf += 20;
        else if (spreadRadius < NARROW_RADIUS) conf += 10;

        if (!inhabitedChunks.isEmpty()) conf += 5;

        // CLUSTER SIZE BONUS
        conf += Math.min(clusterSize * 3, 12);

        // === PLAYER MOVEMENT = GUARANTEED PLAYER ===
        if (playerMovementDetected) {
            conf += 30; // Movement = live player, huge confidence
        }

        // Check if cluster has LIVE activity (NON-FARM block updates/light changes)
        boolean hasLiveActivity = false;
        for (Long key : bestCluster) {
            Integer updates = playerBlockUpdates.get(key);
            Integer lights = lightChanges.get(key);
            if ((updates != null && updates >= 5) || (lights != null && lights >= 3)) {
                hasLiveActivity = true;
                break;
            }
        }
        if (hasLiveActivity) conf += 15;

        // Container + player activity = very likely
        boolean hasActiveContainers = false;
        for (Long key : bestCluster) {
            if (containersByChunk.containsKey(key) && playerBlockUpdates.containsKey(key)) {
                hasActiveContainers = true;
                break;
            }
        }
        if (hasActiveContainers) conf += 8;

        return Math.max(5, Math.min(99, (int) conf));
    }

    // ==========================================
    // PLAYER FINDER
    // ==========================================

    private void updatePlayerFinds(BlockPos playerPos) {
        playerFinds.clear();
        long now = System.currentTimeMillis();
        double px = playerPos.getX();
        double pz = playerPos.getZ();

        Map<Long, Double> playerScores = new HashMap<>();

        // Rapid light changes = active player
        for (Map.Entry<Long, long[]> entry : lightChangeTimestamps.entrySet()) {
            long key = entry.getKey();
            long[] stamps = entry.getValue();
            int recentChanges = 0;
            for (long t : stamps) {
                if (t > 0 && now - t < LIGHT_WINDOW_MS) recentChanges++;
            }
            if (recentChanges >= RAPID_LIGHT_THRESHOLD) {
                double score = recentChanges * 25.0;
                Integer spawners = spawnersByChunk.get(key);
                if (spawners != null && spawners > 0) score += spawners * 15;
                Integer blockScore = chunkScores.get(key);
                if (blockScore != null) score += blockScore;
                Integer containers = containersByChunk.get(key);
                if (containers != null) score += containers * 20;
                if (!newChunks.contains(key)) score += 10;
                playerScores.put(key, score);
            }
        }

        // High spawner counts
        for (Map.Entry<Long, Integer> entry : spawnersByChunk.entrySet()) {
            long key = entry.getKey();
            int count = entry.getValue();
            if (count >= 3 && !playerScores.containsKey(key)) {
                double score = count * 12.0;
                Integer blockScore = chunkScores.get(key);
                if (blockScore != null) score += blockScore;
                if (!newChunks.contains(key)) score += 5;
                playerScores.put(key, score);
            }
        }

        // High block scores
        for (Map.Entry<Long, Integer> entry : chunkScores.entrySet()) {
            long key = entry.getKey();
            int score = entry.getValue();
            if (score >= 20 && !playerScores.containsKey(key)) {
                double ps = score * 1.5;
                if (!newChunks.contains(key)) ps += 10;
                playerScores.put(key, ps);
            }
        }

        // Containers underground = storage = base
        for (Map.Entry<Long, Integer> entry : containersByChunk.entrySet()) {
            long key = entry.getKey();
            int count = entry.getValue();
            if (count >= 2) {
                double existing = playerScores.getOrDefault(key, 0.0);
                playerScores.put(key, existing + count * 20.0);
            }
        }

        // Redstone farms
        for (Map.Entry<Long, Integer> entry : redstoneByChunk.entrySet()) {
            long key = entry.getKey();
            int count = entry.getValue();
            if (count >= 8) {
                double existing = playerScores.getOrDefault(key, 0.0);
                playerScores.put(key, existing + count * 8.0);
            }
        }

        // Dug check
        for (Map.Entry<Long, DugChecker.DugResult> entry : dugChecker.getDugResults().entrySet()) {
            long key = entry.getKey();
            DugChecker.DugResult dug = entry.getValue();
            if (dug.dugScore >= 20) {
                double existing = playerScores.getOrDefault(key, 0.0);
                double dugBonus = dug.dugScore * 2.5;
                if (dug.flatFloors > 0) dugBonus += dug.flatFloors * 25;
                if (dug.placedBlocks > 2) dugBonus += dug.placedBlocks * 10;
                playerScores.put(key, existing + dugBonus);
            }
        }

        // Sort and pick top 5
        List<Map.Entry<Long, Double>> sorted = new ArrayList<>(playerScores.entrySet());
        sorted.sort(Map.Entry.<Long, Double>comparingByValue().reversed());

        int findNum = 0;
        for (Map.Entry<Long, Double> entry : sorted) {
            if (findNum >= 5) break;
            long key = entry.getKey();
            int cx = keyX(key);
            int cz = keyZ(key);
            int blockX = cx * 16 + 8;
            int blockZ = cz * 16 + 8;
            double dist = Math.sqrt((blockX - px) * (blockX - px) + (blockZ - pz) * (blockZ - pz));

            double maxScore = 200.0;
            int confidence = Math.min(99, (int) (entry.getValue() / maxScore * 100));
            if (confidence < 20) confidence = 20;

            boolean hasSpawners = spawnersByChunk.containsKey(key);
            boolean hasBlocks = chunkScores.containsKey(key) && chunkScores.get(key) >= 5;
            boolean hasLightActivity = lightChanges.containsKey(key) && lightChanges.get(key) >= 3;
            DugChecker.DugResult dugResult = dugChecker.getDugResults().get(key);
            boolean hasDug = dugResult != null && dugResult.dugScore >= 20;

            playerFinds.add(new PlayerFind(
                findNum + 1, cx, cz, blockX, blockZ, dist,
                confidence, entry.getValue(),
                hasSpawners, hasBlocks, hasLightActivity, hasDug
            ));
            findNum++;
        }
    }

    // ==========================================
    // RESULTS
    // ==========================================

    private void updateResults(BlockPos playerPos) {
        topResults.clear();
        double px = playerPos.getX();
        double pz = playerPos.getZ();

        Map<Long, Double> combined = new HashMap<>();

        for (Long key : allSeen) {
            double score = 0;
            Integer bs = chunkScores.get(key);
            if (bs != null) score += bs;
            Integer spawners = spawnersByChunk.get(key);
            if (spawners != null) score += spawners * 10;
            Integer containers = containersByChunk.get(key);
            if (containers != null) score += containers * 15;
            Integer redstone = redstoneByChunk.get(key);
            if (redstone != null && redstone >= 5) score += redstone * 5;
            Integer updates = playerBlockUpdates.get(key);
            if (updates != null && updates > 50 && score > 0) score += Math.min(updates * 0.1, 10);
            Integer lights = lightChanges.get(key);
            if (lights != null && lights > 2) score += Math.min(lights * 2, 20);
            if (!newChunks.contains(key) && score > 0) score += 2;
            if (newChunks.contains(key)) score *= 0.05;

            if (score >= 5) combined.put(key, score);
        }

        List<Map.Entry<Long, Double>> sorted = new ArrayList<>(combined.entrySet());
        sorted.sort(Map.Entry.<Long, Double>comparingByValue().reversed());

        int count = 0;
        for (Map.Entry<Long, Double> entry : sorted) {
            if (count >= 20) break;
            long key = entry.getKey();
            int cx = keyX(key);
            int cz = keyZ(key);
            int blockX = cx * 16 + 8;
            int blockZ = cz * 16 + 8;
            double dist = Math.sqrt((blockX - px) * (blockX - px) + (blockZ - pz) * (blockZ - pz));

            topResults.add(new ChunkResult(
                cx, cz, entry.getValue(), dist,
                newChunks.contains(key),
                playerBlockUpdates.getOrDefault(key, 0),
                chunkScores.getOrDefault(key, 0),
                spawnersByChunk.getOrDefault(key, 0),
                lightChanges.getOrDefault(key, 0)
            ));
            count++;
        }

        detectTrail(px, pz);
    }

    // ==========================================
    // TRAIL DETECTION
    // ==========================================

    private void detectTrail(double px, double pz) {
        double sumDx = 0, sumDz = 0;
        int trailCount = 0;

        for (Long key : allSeen) {
            if (newChunks.contains(key)) continue;
            Integer score = chunkScores.get(key);
            if (score == null || score < 5) continue;

            int cx = keyX(key);
            int cz = keyZ(key);
            double dx = (cx * 16 + 8) - px;
            double dz = (cz * 16 + 8) - pz;
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (dist < 16) continue;

            double weight = score / Math.max(dist, 1);
            sumDx += dx * weight;
            sumDz += dz * weight;
            trailCount++;
        }

        if (trailCount > 0) {
            trailAngle = Math.atan2(sumDz, sumDx) * 180 / Math.PI;
            trailLength = trailCount;
        } else {
            trailLength = 0;
        }
    }

    // ==========================================
    // BLOCK SCORING
    // ==========================================

    private int getBlockScore(BlockState state) {
        Block block = state.getBlock();

        Integer s = SCORES.get(block);
        if (s != null) return s;

        try {
            String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
            if (path.contains("shulker_box")) return 50;
            if (path.contains("glazed_terracotta")) return 10;
            if (path.contains("_banner")) return 6;
            if (path.contains("_candle")) return 4;
            if (path.contains("_bed")) return 8;
        } catch (Exception ignored) {}

        return 0;
    }

    // ==========================================
    // RESET — full reset (manual clear key)
    // ==========================================

    public void resetAll() {
        newChunks.clear();
        allSeen.clear();
        chunkScores.clear();
        blockUpdates.clear();
        playerBlockUpdates.clear();
        renderBubbleHits.clear();
        entityHitsBelow.clear();
        topResults.clear();
        spawnerPositions.clear();
        spawnersByChunk.clear();
        containersByChunk.clear();
        redstoneByChunk.clear();
        lightChanges.clear();
        lightChangeTimestamps.clear();
        playerFinds.clear();
        inhabitedChunks.clear();
        persistentSignals.clear(); // Full reset clears memory too
        recentUpdates.clear();
        playerMovementDetected = false;
        movementSpeed = 0;
        renderBubbleHits.clear();
        renderBubbleTimestamps.clear();
        renderBubbleDetected = false;
        soundPlayerDetected = false;
        initiallyLoadedChunks.clear();
        chunkLoadTime.clear();
        soundTimestamps.clear();
        dugChecker.reset();
        trailLength = 0;
        lastPos = null;
        bestCluster.clear();
        travelBlocksByChunk.clear();
        travelChamberChunks.clear();
        guaranteedPlayerChunks.clear();
        bypassState = BypassState.SCANNING;
        bypassCentroidX = 0;
        bypassCentroidZ = 0;
        bypassSpreadRadius = 999;
        bypassConfidence = 0;
        smoothedConfidence = 0;
        centroidLocked = false;
        scanTicksElapsed = 0;
        nothingDisplayTicks = 0;
    }

    /**
     * Reset for RTP — clears current scan data but keeps persistent memory.
     */
    private void resetForRtp() {
        newChunks.clear();
        allSeen.clear();
        chunkScores.clear();
        blockUpdates.clear();
        playerBlockUpdates.clear();
        renderBubbleHits.clear();
        entityHitsBelow.clear();
        topResults.clear();
        spawnerPositions.clear();
        spawnersByChunk.clear();
        containersByChunk.clear();
        redstoneByChunk.clear();
        lightChanges.clear();
        lightChangeTimestamps.clear();
        playerFinds.clear();
        inhabitedChunks.clear();
        dugChecker.reset();
        trailLength = 0;
        bestCluster.clear();
        travelBlocksByChunk.clear();
        travelChamberChunks.clear();
        guaranteedPlayerChunks.clear();
        recentUpdates.clear();
        playerMovementDetected = false;
        movementSpeed = 0;
        renderBubbleHits.clear();
        renderBubbleTimestamps.clear();
        renderBubbleDetected = false;
        soundPlayerDetected = false;
        soundTimestamps.clear();
        // NOTE: persistentSignals is NOT cleared — that's the cross-RTP memory
        bypassCentroidX = 0;
        bypassCentroidZ = 0;
        bypassSpreadRadius = 999;
        bypassConfidence = 0;
        smoothedConfidence = 0;
        centroidLocked = false;
    }

    // ==========================================
    // GETTERS FOR HUD
    // ==========================================

    public List<ChunkResult> getTopResults() { return topResults; }
    public List<PlayerFind> getPlayerFinds() { return playerFinds; }
    public int getNewChunkCount() { return newChunks.size(); }
    public int getOldChunkCount() { return allSeen.size() - newChunks.size(); }
    public int getTotalScanned() { return allSeen.size(); }
    public double getTrailAngle() { return trailAngle; }
    public int getTrailLength() { return trailLength; }
    public int getSpawnerCount() { return spawnerPositions.size(); }
    public int getSpawnerChunkCount() { return spawnersByChunk.size(); }

    // === BYPASS STATE GETTERS ===
    public BypassState getBypassState() { return bypassState; }
    public double getBypassCentroidX() { return bypassCentroidX; }
    public double getBypassCentroidZ() { return bypassCentroidZ; }
    public double getBypassSpreadRadius() { return bypassSpreadRadius; }
    public int getBypassConfidence() { return bypassConfidence; }
    public int getNothingDisplayTicks() { return nothingDisplayTicks; }
    public int getScanTicksElapsed() { return scanTicksElapsed; }
    public int getClusterSize() { return bestCluster.size(); }
    public int getMemorySize() { return persistentSignals.size(); }
    public boolean isPlayerMovementDetected() { return playerMovementDetected; }
    public boolean isCentroidLocked() { return centroidLocked; }
    public boolean hasGuaranteedBlocks() {
        for (Long key : bestCluster) {
            if (guaranteedPlayerChunks.contains(key)) return true;
        }
        return false;
    }
    public double getMovementSpeed() { return movementSpeed; }
    public double getMovementAngle() { return movementAngle; }
    public boolean isRenderBubbleDetected() { return renderBubbleDetected; }

    /**
     * Get angle from player to bypass centroid (MC coords).
     */
    public double getDirectionAngle(double playerX, double playerZ) {
        double dx = bypassCentroidX - playerX;
        double dz = bypassCentroidZ - playerZ;
        return Math.toDegrees(Math.atan2(-dx, dz));
    }

    /**
     * Get distance from player to bypass centroid.
     */
    public double getDistanceTo(double playerX, double playerZ) {
        double dx = bypassCentroidX - playerX;
        double dz = bypassCentroidZ - playerZ;
        return Math.sqrt(dx * dx + dz * dz);
    }

    public boolean isNewChunk(int cx, int cz) {
        return newChunks.contains(chunkKey(cx, cz));
    }

    public Map<Long, Integer> getChunkScores() { return chunkScores; }
    public Map<Long, Integer> getSpawnersByChunk() { return spawnersByChunk; }
    public Map<Long, Integer> getLightChanges() { return lightChanges; }
    public Set<Long> getNewChunksSet() { return newChunks; }
    public Set<Long> getAllSeen() { return allSeen; }
    public DugChecker getDugChecker() { return dugChecker; }

    public static int keyToX(long key) { return (int)(key >> 32); }
    public static int keyToZ(long key) { return (int)(key & 0xFFFFFFFFL); }

    // === TIMED UPDATE FOR MOVEMENT TRACKING ===
    public static class TimedUpdate {
        public final int x, z;
        public final long timestamp;
        public TimedUpdate(int x, int z, long timestamp) {
            this.x = x; this.z = z; this.timestamp = timestamp;
        }
    }


    // ==========================================
    // DIRECTION HELPERS
    // ==========================================

    public static String directionArrow(double angle) {
        if (angle >= -22.5 && angle < 22.5)   return "\u2192";
        if (angle >= 22.5 && angle < 67.5)    return "\u2198";
        if (angle >= 67.5 && angle < 112.5)   return "\u2193";
        if (angle >= 112.5 && angle < 157.5)  return "\u2199";
        if (angle >= 157.5 || angle < -157.5) return "\u2190";
        if (angle >= -157.5 && angle < -112.5) return "\u2196";
        if (angle >= -112.5 && angle < -67.5) return "\u2191";
        if (angle >= -67.5 && angle < -22.5)  return "\u2197";
        return "?";
    }

    public static String directionName(double angle) {
        if (angle >= -22.5 && angle < 22.5)   return "E";
        if (angle >= 22.5 && angle < 67.5)    return "SE";
        if (angle >= 67.5 && angle < 112.5)   return "S";
        if (angle >= 112.5 && angle < 157.5)  return "SW";
        if (angle >= 157.5 || angle < -157.5) return "W";
        if (angle >= -157.5 && angle < -112.5) return "NW";
        if (angle >= -112.5 && angle < -67.5) return "N";
        if (angle >= -67.5 && angle < -22.5)  return "NE";
        return "?";
    }

    // ==========================================
    // RESULT RECORDS
    // ==========================================

    public static class ChunkResult {
        public final int cx, cz;
        public final double score;
        public final double distance;
        public final boolean isNew;
        public final int updates;
        public final int blockScore;
        public final int spawnerCount;
        public final int lightChanges;

        public ChunkResult(int cx, int cz, double score, double distance,
                           boolean isNew, int updates, int blockScore,
                           int spawnerCount, int lightChanges) {
            this.cx = cx;
            this.cz = cz;
            this.score = score;
            this.distance = distance;
            this.isNew = isNew;
            this.updates = updates;
            this.blockScore = blockScore;
            this.spawnerCount = spawnerCount;
            this.lightChanges = lightChanges;
        }

        public int blockX() { return cx * 16 + 8; }
        public int blockZ() { return cz * 16 + 8; }
    }

    public static class PlayerFind {
        public final int findNumber;
        public final int cx, cz;
        public final int blockX, blockZ;
        public final double distance;
        public final int confidence;
        public final double score;
        public final boolean hasSpawners;
        public final boolean hasBlocks;
        public final boolean hasLightActivity;
        public final boolean hasDug;

        public PlayerFind(int findNumber, int cx, int cz, int blockX, int blockZ,
                          double distance, int confidence, double score,
                          boolean hasSpawners, boolean hasBlocks, boolean hasLightActivity,
                          boolean hasDug) {
            this.findNumber = findNumber;
            this.cx = cx;
            this.cz = cz;
            this.blockX = blockX;
            this.blockZ = blockZ;
            this.distance = distance;
            this.confidence = confidence;
            this.score = score;
            this.hasSpawners = hasSpawners;
            this.hasBlocks = hasBlocks;
            this.hasLightActivity = hasLightActivity;
            this.hasDug = hasDug;
        }
    }
}
