package com.playermod.tracker;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;

import com.playermod.anticheat.StealthMode;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * UltimateScanner — ALL detection in ONE module.
 *
 * Combines: TickDetector + DeepChunkScanner + ChunkMonitor + TargetManager
 *
 * Detection methods:
 *  1. TICK DETECTION — sheep eating grass, dirt→grass, crop growth (100% unfakeable)
 *  2. DEEP SCAN — non-natural blocks underground = base location
 *  3. CHUNK MONITOR — chunk loading patterns outside view distance
 *  4. TRIANGULATION — walk around, readings narrow down position
 *
 * All targets are LOCKED at fixed world coordinates — arrows don't run away.
 */
public class UltimateScanner {

    private static final UltimateScanner INSTANCE = new UltimateScanner();
    public static UltimateScanner getInstance() { return INSTANCE; }

    // ==================== CONFIG ====================
    private static final int MAX_RANGE = 12;
    private static final int SELF_IGNORE = 2;
    private static final int DEEP_Y_START = -60;
    private static final int DEEP_Y_END = -5;
    private static final int DEEP_CHUNKS_PER_TICK = 10;
    private static final int CHECK_INTERVAL = 100;    // Surface check every 5 sec
    private static final int SETTLE_TIME = 60;        // 3 sec after chunk load
    private static final double TELEPORT_THRESHOLD = 100.0;
    private static final int TELEPORT_COOLDOWN = 200;

    // Chunk monitor thresholds
    private static final int BURST_THRESHOLD = 6;
    private static final int BURST_WINDOW = 3;
    private static final int BURST_COOLDOWN = 40;
    private static final int MIN_PERSIST = 40;
    private static final int CONFIRM_DELAY = 20;
    private static final int MAX_STALE = 6000;
    private static final int ACTIVITY_WINDOW = 600;
    private static final int BREATH_WINDOW = 400;
    private static final int MIN_ACTIVITY = 4;
    private static final int MIN_BREATHS = 2;

    // Block Update Counter (Specter-style)
    private static final int UPDATE_CHECK_INTERVAL = 100; // Every 5 sec
    private static final double UPDATE_RATIO_THRESHOLD = 3.0; // 3x avg = suspicious
    private static final int MIN_UPDATES_TO_FLAG = 8; // Min updates to flag chunk

    // Entity Leak Detection
    private static final int ENTITY_SCAN_INTERVAL = 40; // Every 2 sec
    private static final int ENTITY_Y_THRESHOLD = -5; // Below this = underground entity = base

    // Storage Scanner (Block Entity — Specter's main technique)
    private static final int STORAGE_SCAN_INTERVAL = 60; // Every 3 sec
    private static final int STORAGE_EXTRA_RANGE = 3;    // Specter scans render+3
    private static final int STORAGE_MIN_CONTAINERS = 2; // Min containers to flag chunk
    private static final int STORAGE_Y_UNDERGROUND = 40; // Below y=40 = likely underground base

    // NewChunks Detection
    private static final int NEWCHUNK_SCAN_INTERVAL = 100; // Every 5 sec

    // Triangulation
    private static final double MIN_READING_DIST = 32.0;
    private static final int TRI_THRESHOLD = 3;
    private static final int MAX_READINGS = 20;

    // ==================== STATE ====================

    // --- Locked Targets (FIXED world coordinates) ---
    private final ConcurrentHashMap<Long, LockedTarget> targets = new ConcurrentHashMap<>();
    private long nextTargetId = 1;

    // --- Tick Detection ---
    private final ConcurrentHashMap<Long, ChunkSnapshot> snapshots = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, TickEvidence> tickingChunks = new ConcurrentHashMap<>();
    private final Set<Integer> eatingEntities = new HashSet<>();

    // --- Deep Scan ---
    private final ConcurrentHashMap<ChunkPos, DeepResult> deepChunks = new ConcurrentHashMap<>();
    private final Set<ChunkPos> deepScanned = ConcurrentHashMap.newKeySet();
    private final LinkedList<ChunkPos> deepQueue = new LinkedList<>();

    // --- Chunk Monitor ---
    private final ConcurrentHashMap<ChunkPos, Long> suspiciousChunks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkPos, Long> allLoaded = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkPos, MChunkRec> chunkRecords = new ConcurrentHashMap<>();
    private final LinkedList<Long> recentBurstTimes = new LinkedList<>();
    private final LinkedList<ActivityEvent> activityLog = new LinkedList<>();
    private final LinkedList<BreathEvent> breathLog = new LinkedList<>();
    private long lastBurstTick = 0;
    private int learnedViewDist = -1;
    private int maxObservedDist = 0;
    private long learningUntilTick = -1;

    // --- Block Update Counter ---
    private final ConcurrentHashMap<Long, int[]> blockUpdates = new ConcurrentHashMap<>();
    private int totalUpdateChunks = 0;
    private long totalUpdateSum = 0;

    // --- Entity Leak Detection ---
    private final ConcurrentHashMap<Long, EntityLeak> entityLeaks = new ConcurrentHashMap<>();
    private int entityLeakCount = 0;

    // --- Storage Scanner (Block Entity) ---
    private final ConcurrentHashMap<Long, StorageHit> storageHits = new ConcurrentHashMap<>();
    private int storageCount = 0;

    // --- NewChunks Detection ---
    private final Set<ChunkPos> newChunks = ConcurrentHashMap.newKeySet();
    private final Set<ChunkPos> oldChunks = ConcurrentHashMap.newKeySet();
    private final Set<ChunkPos> newChunkScanned = ConcurrentHashMap.newKeySet();

    // --- Triangulation ---
    private final List<TriReading> readings = new ArrayList<>();
    private final ConcurrentHashMap<Long, Integer> voteGrid = new ConcurrentHashMap<>();
    private long lastTriTick = 0;

    // --- Teleport Detection ---
    private double lastX = Double.NaN, lastZ = Double.NaN;
    private long cooldownUntil = 0;

    // --- Counters ---
    private ClientLevel level;
    private int ticks;
    private int scanCount;

    // ==================== INIT ====================

    public void init() {
        ClientChunkEvents.CHUNK_LOAD.register(this::onChunkLoad);
        ClientChunkEvents.CHUNK_UNLOAD.register(this::onChunkUnload);
    }

    // ==================== MAIN TICK ====================

    public void tick(Minecraft mc) {
        if (mc.level == null || mc.player == null) return;

        if (level != mc.level) {
            level = mc.level;
            resetAll();
        }

        long gameTick = mc.level.getGameTime();
        ChunkPos playerChunk = mc.player.chunkPosition();
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        int simDist = mc.level.getServerSimulationDistance();

        // --- Teleport detection ---
        if (!Double.isNaN(lastX)) {
            double moved = Math.sqrt((px - lastX) * (px - lastX) + (pz - lastZ) * (pz - lastZ));
            if (moved > TELEPORT_THRESHOLD) {
                resetAll();
                cooldownUntil = gameTick + TELEPORT_COOLDOWN;
                lastX = px; lastZ = pz;
                return;
            }
        }
        lastX = px; lastZ = pz;
        if (gameTick < cooldownUntil) return;

        ticks++;

        // --- 1. SHEEP EATING (every tick) ---
        watchSheep(mc, playerChunk, simDist, gameTick);

        // --- 2. SURFACE CHANGES (every 5 sec) ---
        if (ticks % CHECK_INTERVAL == 0) {
            checkSurface(mc, playerChunk, simDist, gameTick);
            scanCount++;
        }

        // --- 3. Initialize snapshots (1 sec after load) ---
        if (ticks % 20 == 0) {
            for (Map.Entry<Long, ChunkSnapshot> e : snapshots.entrySet()) {
                ChunkSnapshot snap = e.getValue();
                if (!snap.initialized && gameTick - snap.loadTick >= SETTLE_TIME) {
                    snap.initialize();
                    snap.initialized = true;
                }
            }
        }

        // --- 4. BLOCK UPDATE COUNTER (Specter-style) ---
        countBlockUpdates(mc, playerChunk, simDist, gameTick);
        if (ticks % UPDATE_CHECK_INTERVAL == 0) {
            analyzeBlockUpdates(playerChunk, gameTick);
        }

        // --- 5. ENTITY LEAK DETECTION ---
        if (ticks % ENTITY_SCAN_INTERVAL == 0) {
            scanEntityLeaks(mc, playerChunk, simDist, gameTick);
        }

        // --- 5b. STORAGE SCANNER (Specter's main technique) ---
        if (ticks % STORAGE_SCAN_INTERVAL == 0) {
            scanStorage(mc, playerChunk, gameTick);
        }

        // --- 5c. NEWCHUNKS DETECTION ---
        if (ticks % NEWCHUNK_SCAN_INTERVAL == 0) {
            detectNewChunks(mc, playerChunk, gameTick);
        }

        // --- 6. DEEP SCAN queue ---
        if (gameTick % 40 == 0) {
            queueDeepScan(mc, playerChunk);
        }
        processDeepQueue(mc, gameTick);

        // --- 7. CHUNK MONITOR confirmation ---
        tickChunkMonitor(gameTick);

        // --- 8. FEED TARGETS (every second) ---
        if (ticks % 20 == 0) {
            feedTargets(playerChunk, gameTick);
        }

        // --- 9. TRIANGULATION (every 3 sec) ---
        if (gameTick - lastTriTick >= 60) {
            lastTriTick = gameTick;
            Set<ChunkPos> sus = getSuspiciousChunks(playerChunk);
            if (!sus.isEmpty()) {
                addTriReading(px, pz, sus, gameTick);
            }
        }

        // --- 10. CLEANUP ---
        if (ticks % 1200 == 0) {
            cleanup(gameTick, playerChunk);
        }
    }

    // ==================== TICK DETECTION ====================

    private void watchSheep(Minecraft mc, ChunkPos playerChunk, int simDist, long tick) {
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof Sheep sheep)) continue;
            int chunkDist = Math.max(
                Math.abs(e.chunkPosition().x() - playerChunk.x()),
                Math.abs(e.chunkPosition().z() - playerChunk.z()));
            if (chunkDist <= simDist + 1 || chunkDist < SELF_IGNORE || chunkDist > MAX_RANGE) continue;

            if (sheep.getHeadEatPositionScale(1.0f) > 0) {
                if (eatingEntities.add(e.getId())) {
                    addTickEvidence(e.chunkPosition(), tick, "SHEEP");
                }
            } else {
                eatingEntities.remove(e.getId());
            }
        }
    }

    private void checkSurface(Minecraft mc, ChunkPos playerChunk, int simDist, long tick) {
        for (Map.Entry<Long, ChunkSnapshot> entry : snapshots.entrySet()) {
            ChunkSnapshot snap = entry.getValue();
            if (!snap.initialized) continue;
            int cx = (int)(entry.getKey() >> 32);
            int cz = (int)(long) entry.getKey();
            int chunkDist = Math.max(Math.abs(cx - playerChunk.x()), Math.abs(cz - playerChunk.z()));
            if (chunkDist <= simDist + 1 || chunkDist < SELF_IGNORE || chunkDist > MAX_RANGE) continue;

            LevelChunk chunk = snap.chunk;
            if (chunk == null) continue;

            for (Map.Entry<BlockPos, BlockState> be : snap.surfaceBlocks.entrySet()) {
                BlockPos pos = be.getKey();
                BlockState before = be.getValue();
                BlockState now;
                try { now = chunk.getBlockState(pos); } catch (Exception e) { continue; }

                if (before.is(Blocks.DIRT) && now.is(Blocks.GRASS_BLOCK)) {
                    addTickEvidence(new ChunkPos(cx, cz), tick, "GRASS");
                }
                if (before.getBlock() instanceof CropBlock cb && now.getBlock() instanceof CropBlock cn
                    && before.is(now.getBlock()) && cn.getAge(now) > cb.getAge(before)) {
                    addTickEvidence(new ChunkPos(cx, cz), tick, "CROP");
                }
            }
            snap.takeSurfaceSnapshot();
        }
    }

    private void addTickEvidence(ChunkPos cp, long tick, String type) {
        long key = chunkKey(cp.x(), cp.z());
        TickEvidence ev = tickingChunks.get(key);
        if (ev == null) {
            ev = new TickEvidence(cp, tick);
            tickingChunks.put(key, ev);
        }
        ev.events++;
        ev.lastEvidence = tick;
        ev.types.add(type);
    }

    // ==================== ENTITY LEAK DETECTION ====================

    /**
     * Scan for entities underground that the server "leaks" to the client.
     * ArmorStands, ItemFrames, Minecarts, Animals below y=-5 = BASE confirmed.
     * Server hides players but often forgets to hide their entities.
     */
    private void scanEntityLeaks(Minecraft mc, ChunkPos playerChunk, int simDist, long tick) {
        if (mc.level == null) return;
        entityLeakCount = 0;

        Map<Long, List<String>> chunkEntities = new HashMap<>();

        for (Entity e : mc.level.entitiesForRendering()) {
            if (e == mc.player) continue;
            if (e.getY() > ENTITY_Y_THRESHOLD) continue; // Only underground

            ChunkPos ecp = e.chunkPosition();
            int dist = Math.max(Math.abs(ecp.x() - playerChunk.x()),
                                Math.abs(ecp.z() - playerChunk.z()));
            if (dist < SELF_IGNORE || dist > MAX_RANGE) continue;

            String type = null;
            int priority = 0;

            if (e instanceof ArmorStand) { type = "ARMOR_STAND"; priority = 95; }
            else if (e instanceof ItemFrame) { type = "ITEM_FRAME"; priority = 90; }
            else if (e instanceof Animal && !(e instanceof Sheep)) { type = "ANIMAL"; priority = 70; }
            else {
                // Check for minecart/vehicle by class name (MC 26.3 renames)
                String cn = e.getClass().getSimpleName().toLowerCase();
                if (cn.contains("minecart") || cn.contains("boat")) { type = "VEHICLE"; priority = 80; }
                else { continue; }
            }

            long key = chunkKey(ecp.x(), ecp.z());
            chunkEntities.computeIfAbsent(key, k -> new ArrayList<>()).add(type);
            entityLeakCount++;

            // Store leak data
            EntityLeak leak = entityLeaks.get(key);
            if (leak == null) {
                leak = new EntityLeak(ecp, tick);
                entityLeaks.put(key, leak);
            }
            leak.entities.add(type);
            leak.lastSeen = tick;
            leak.confidence = Math.max(leak.confidence, priority);
        }

        // Lock targets for entity leaks
        for (Map.Entry<Long, EntityLeak> entry : entityLeaks.entrySet()) {
            EntityLeak leak = entry.getValue();
            if (tick - leak.lastSeen > 200) continue; // Still visible

            Set<String> uniqueTypes = new HashSet<>(leak.entities);
            String cats = String.join("+", uniqueTypes);
            int conf = leak.confidence;

            // Multiple entity types = higher confidence
            if (uniqueTypes.size() >= 2) conf = Math.min(100, conf + 10);

            lockTarget(leak.pos, TargetType.BASE, "ENTITY:" + cats, uniqueTypes.size(), conf, tick);
        }
    }

    // ==================== BLOCK UPDATE COUNTER ====================

    /**
     * Count block state changes per chunk every tick.
     * Chunks near a player get MORE random tick updates (crop growth, leaf decay,
     * fluid flow, fire spread, etc). By counting ALL changes per chunk,
     * we find where players are — even when hidden.
     * This is likely what Specter uses for fast detection.
     */
    private void countBlockUpdates(Minecraft mc, ChunkPos playerChunk, int simDist, long tick) {
        if (mc.level == null) return;

        for (Map.Entry<Long, ChunkSnapshot> entry : snapshots.entrySet()) {
            ChunkSnapshot snap = entry.getValue();
            if (!snap.initialized || snap.chunk == null) continue;

            int cx = (int)(entry.getKey() >> 32);
            int cz = (int)(long) entry.getKey();
            int chunkDist = Math.max(Math.abs(cx - playerChunk.x()), Math.abs(cz - playerChunk.z()));
            if (chunkDist < SELF_IGNORE || chunkDist > MAX_RANGE) continue;

            // Sample random positions in chunk to count changes
            LevelChunk chunk = snap.chunk;
            int changes = 0;

            // Check surface + underground for ANY block change
            for (Map.Entry<BlockPos, BlockState> be : snap.surfaceBlocks.entrySet()) {
                BlockPos pos = be.getKey();
                BlockState before = be.getValue();
                try {
                    BlockState now = chunk.getBlockState(pos);
                    if (!now.equals(before)) changes++;
                } catch (Exception ignored) {}
            }

            // Also sample a few underground positions for random tick detection
            Random rng = new Random(tick * 31 + cx * 7 + cz);
            for (int s = 0; s < 8; s++) {
                int sx = rng.nextInt(16);
                int sy = DEEP_Y_START + rng.nextInt(DEEP_Y_END - DEEP_Y_START);
                int sz = rng.nextInt(16);
                BlockPos sp = new BlockPos(chunk.getPos().getMinBlockX() + sx, sy,
                                           chunk.getPos().getMinBlockZ() + sz);
                try {
                    BlockState state = chunk.getBlockState(sp);
                    // Count blocks that indicate activity (lit furnaces, flowing water changes etc)
                    String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    if (id.contains("lit_") || id.contains("campfire") || id.contains("candle")) {
                        changes += 2; // Lit furnaces = strong signal
                    }
                } catch (Exception ignored) {}
            }

            if (changes > 0) {
                long key = entry.getKey();
                int[] data = blockUpdates.computeIfAbsent(key, k -> new int[]{0, (int) tick});
                data[0] += changes;
            }
        }
    }

    private void analyzeBlockUpdates(ChunkPos playerChunk, long tick) {
        if (blockUpdates.isEmpty()) return;

        // Calculate average updates per chunk
        int total = 0, count = 0;
        for (int[] data : blockUpdates.values()) {
            total += data[0];
            count++;
        }
        if (count == 0) return;
        double avg = (double) total / count;
        if (avg < 1) avg = 1;

        // Flag chunks with significantly more updates than average
        for (Map.Entry<Long, int[]> entry : blockUpdates.entrySet()) {
            int updates = entry.getValue()[0];
            double ratio = updates / avg;

            if (ratio >= UPDATE_RATIO_THRESHOLD && updates >= MIN_UPDATES_TO_FLAG) {
                int cx = (int)(entry.getKey() >> 32);
                int cz = (int)(long) entry.getKey();
                int chunkDist = Math.max(Math.abs(cx - playerChunk.x()), Math.abs(cz - playerChunk.z()));
                if (chunkDist >= SELF_IGNORE && chunkDist <= MAX_RANGE) {
                    ChunkPos cp = new ChunkPos(cx, cz);
                    int conf = Math.min(85, 40 + (int)(ratio * 5));
                    lockTarget(cp, TargetType.PLAYER, "UPD×" + updates, 0, conf, tick);
                }
            }
        }

        // Reset counters
        blockUpdates.clear();
    }

    // ==================== STORAGE SCANNER (BLOCK ENTITY) ====================

    /**
     * THE KEY TECHNIQUE — This is what Specter uses in s/a.kY().
     * Instead of scanning every block, we call getBlockEntities() on each loaded chunk.
     * Servers WITHOUT Anti-Pie send ALL block entities (chests, barrels, shulkers)
     * in chunk packets. This instantly reveals bases without any block iteration.
     * Scans render distance + 3 chunks (like Specter).
     */
    private void scanStorage(Minecraft mc, ChunkPos playerChunk, long tick) {
        if (mc.level == null) return;
        storageCount = 0;

        int renderDist = mc.options.renderDistance().get();
        int scanRange = renderDist + STORAGE_EXTRA_RANGE;

        for (int dx = -scanRange; dx <= scanRange; dx++) {
            for (int dz = -scanRange; dz <= scanRange; dz++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dz));
                if (dist < SELF_IGNORE) continue;

                int cx = playerChunk.x() + dx;
                int cz = playerChunk.z() + dz;

                // SpawnStash filter: skip chunks near spawn (fake chest traps)
                if (StealthMode.isNearSpawn(cx, cz)) continue;

                try {
                    if (!mc.level.getChunkSource().hasChunk(cx, cz)) continue;
                    LevelChunk chunk = mc.level.getChunk(cx, cz);
                    if (chunk == null) continue;

                    // THIS IS THE KEY — getBlockEntities() returns ALL block entities
                    // Server sends them in chunk packet if no Anti-Pie protection
                    Map<BlockPos, BlockEntity> entities = chunk.getBlockEntities();
                    if (entities == null || entities.isEmpty()) continue;

                    int containers = 0;
                    int undergroundContainers = 0;
                    List<String> types = new ArrayList<>();

                    for (Map.Entry<BlockPos, BlockEntity> entry : entities.entrySet()) {
                        BlockPos pos = entry.getKey();
                        BlockEntity be = entry.getValue();
                        if (be == null) continue;

                        String beType = identifyBlockEntity(be);
                        if (beType == null) continue;

                        containers++;
                        if (pos.getY() < STORAGE_Y_UNDERGROUND) {
                            undergroundContainers++;
                        }
                        if (!types.contains(beType)) types.add(beType);
                    }

                    if (containers > 0) {
                        storageCount += containers;
                        long key = chunkKey(cx, cz);
                        StorageHit hit = storageHits.get(key);
                        if (hit == null) {
                            hit = new StorageHit(new ChunkPos(cx, cz), tick);
                            storageHits.put(key, hit);
                        }
                        hit.totalContainers = containers;
                        hit.undergroundContainers = undergroundContainers;
                        hit.types = types;
                        hit.lastSeen = tick;

                        // Lock target if enough containers or underground containers
                        if (undergroundContainers >= STORAGE_MIN_CONTAINERS) {
                            // Underground storage = almost certainly a base
                            int conf = Math.min(100, 70 + undergroundContainers * 5);
                            String cats = "STASH:" + String.join("+", types) + " x" + undergroundContainers;
                            lockTarget(new ChunkPos(cx, cz), TargetType.BASE, cats,
                                       undergroundContainers, conf, tick);
                        } else if (containers >= STORAGE_MIN_CONTAINERS * 2) {
                            // Surface storage cluster = possible base
                            int conf = Math.min(80, 40 + containers * 5);
                            String cats = "SURF:" + String.join("+", types) + " x" + containers;
                            lockTarget(new ChunkPos(cx, cz), TargetType.SUSPECT, cats,
                                       containers, conf, tick);
                        }
                    }
                } catch (Exception ignored) {}
            }
        }
    }

    /**
     * Identify block entity type for storage detection.
     * Returns category string or null if not interesting.
     */
    private String identifyBlockEntity(BlockEntity be) {
        if (be == null) return null;

        // Try known block types first
        try {
            BlockState state = be.getBlockState();
            if (state != null) {
                if (state.getBlock() instanceof ChestBlock) return "CHEST";
                if (state.getBlock() instanceof BarrelBlock) return "BARREL";
                if (state.getBlock() instanceof ShulkerBoxBlock) return "SHULKER";
            }
        } catch (Exception ignored) {}

        // Fallback: check class name for other containers
        String className = be.getClass().getSimpleName().toLowerCase();
        if (className.contains("chest")) return "CHEST";
        if (className.contains("barrel")) return "BARREL";
        if (className.contains("shulker")) return "SHULKER";
        if (className.contains("hopper")) return "HOPPER";
        if (className.contains("dispenser")) return "DISPENSER";
        if (className.contains("dropper")) return "DROPPER";
        if (className.contains("furnace") || className.contains("smoker") || className.contains("blast")) return "FURNACE";
        if (className.contains("brewing")) return "BREWER";
        if (className.contains("beacon")) return "BEACON";
        if (className.contains("spawner")) return "SPAWNER";
        if (className.contains("enchant")) return "ENCHANT";

        // Check if it's a container (RandomizableContainerBlockEntity)
        if (be instanceof RandomizableContainerBlockEntity) return "CONTAINER";

        return null;
    }

    // ==================== NEWCHUNKS DETECTION ====================

    /**
     * Detect newly generated chunks vs old (pre-existing) chunks.
     * New chunks = no one has been there = NOT a base.
     * Old chunks (but with block entities) = someone built there = likely base.
     * This filters out noise by marking new terrain as explored.
     *
     * Detection methods:
     * - Check for specific newer block types (copper, ancient debris) that only
     *   exist in freshly generated chunks of newer world versions
     * - Check heightmap anomalies between client and server calculations
     * - Track which chunks were loaded far from spawn (exploration pattern)
     */
    private void detectNewChunks(Minecraft mc, ChunkPos playerChunk, long tick) {
        if (mc.level == null) return;

        int renderDist = mc.options.renderDistance().get();

        for (int dx = -renderDist; dx <= renderDist; dx++) {
            for (int dz = -renderDist; dz <= renderDist; dz++) {
                int cx = playerChunk.x() + dx;
                int cz = playerChunk.z() + dz;
                ChunkPos cp = new ChunkPos(cx, cz);

                if (newChunkScanned.contains(cp)) continue;

                try {
                    if (!mc.level.getChunkSource().hasChunk(cx, cz)) continue;
                    LevelChunk chunk = mc.level.getChunk(cx, cz);
                    if (chunk == null) continue;

                    newChunkScanned.add(cp);

                    // Check for signs of a "new" chunk (freshly generated terrain)
                    boolean isNew = isNewChunk(chunk);

                    if (isNew) {
                        newChunks.add(cp);
                    } else {
                        oldChunks.add(cp);
                    }
                } catch (Exception ignored) {}
            }
        }
    }

    /**
     * Determine if a chunk is newly generated based on block composition.
     * New chunks in modern MC versions have specific blocks that older terrain lacks.
     */
    private boolean isNewChunk(LevelChunk chunk) {
        ChunkPos cp = chunk.getPos();
        int newIndicators = 0;
        int totalSampled = 0;

        // Sample blocks looking for signs of new generation
        // Copper ore, deepslate copper, mud, mangrove — new generation indicators
        Random rng = new Random(cp.x() * 31L + cp.z() * 17L);
        for (int s = 0; s < 32; s++) {
            int sx = rng.nextInt(16);
            int sy = -60 + rng.nextInt(120); // Full height range
            int sz = rng.nextInt(16);
            BlockPos pos = new BlockPos(cp.getMinBlockX() + sx, sy, cp.getMinBlockZ() + sz);

            try {
                BlockState state = chunk.getBlockState(pos);
                if (state.isAir()) continue;
                totalSampled++;

                String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                // These blocks only appear in chunks generated with newer world gen
                if (id.contains("copper_ore") || id.contains("deepslate_copper") ||
                    id.contains("tuff") || id.contains("mud") ||
                    id.contains("mangrove") || id.contains("cherry") ||
                    id.contains("suspicious_sand") || id.contains("suspicious_gravel") ||
                    id.contains("sculk")) {
                    newIndicators++;
                }
            } catch (Exception ignored) {}
        }

        // Check block entities — if chunk has storage but no new blocks, it's an old chunk with a base
        Map<BlockPos, BlockEntity> entities = chunk.getBlockEntities();
        if (entities != null && !entities.isEmpty()) {
            // If chunk has block entities but few new-generation indicators, it's OLD with builds
            if (newIndicators < 2) return false;
        }

        // If more than 20% of sampled blocks are new-gen indicators, chunk is freshly generated
        return totalSampled > 0 && (double) newIndicators / totalSampled > 0.2;
    }

    // ==================== DEEP SCAN ====================

    private void queueDeepScan(Minecraft mc, ChunkPos playerChunk) {
        for (int dx = -MAX_RANGE; dx <= MAX_RANGE; dx++) {
            for (int dz = -MAX_RANGE; dz <= MAX_RANGE; dz++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dz));
                if (dist < SELF_IGNORE) continue;
                ChunkPos cp = new ChunkPos(playerChunk.x() + dx, playerChunk.z() + dz);
                if (!deepScanned.contains(cp) && !deepQueue.contains(cp)) {
                    try {
                        if (mc.level.getChunkSource().hasChunk(cp.x(), cp.z())) {
                            deepQueue.add(cp);
                        }
                    } catch (Exception ignored) {}
                }
            }
        }
    }

    private void processDeepQueue(Minecraft mc, long tick) {
        for (int i = 0; i < DEEP_CHUNKS_PER_TICK && !deepQueue.isEmpty(); i++) {
            ChunkPos cp = deepQueue.poll();
            if (cp != null && !deepScanned.contains(cp)) {
                scanDeep(mc.level, cp, tick);
                deepScanned.add(cp);
            }
        }
    }

    private void scanDeep(ClientLevel level, ChunkPos cp, long tick) {
        try {
            LevelChunk chunk = level.getChunk(cp.x(), cp.z());
            if (chunk == null) return;

            int nonNatural = 0;
            Set<String> categories = new HashSet<>();

            for (int y = DEEP_Y_START; y < DEEP_Y_END; y++) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        BlockState state = chunk.getBlockState(
                            new BlockPos(cp.getMinBlockX() + x, y, cp.getMinBlockZ() + z));
                        if (state.isAir()) continue;

                        String id;
                        try { id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(); }
                        catch (Exception e) { continue; }

                        if (!NATURAL_BLOCKS.contains(id)) {
                            nonNatural++;
                            String cat = categorize(id);
                            if (cat != null) categories.add(cat);
                        }
                    }
                }
            }

            if (nonNatural >= 1) {
                deepChunks.put(cp, new DeepResult(cp, nonNatural, categories, tick));
            }
        } catch (Exception ignored) {}
    }

    // ==================== CHUNK MONITOR ====================

    private void onChunkLoad(ClientLevel world, LevelChunk chunk) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        ChunkPos cp = chunk.getPos();
        long tick = world.getGameTime();
        allLoaded.put(cp, tick);

        if (learningUntilTick == -1) learningUntilTick = tick + 200;

        ChunkPos pc = mc.player.chunkPosition();
        int chebDist = Math.max(Math.abs(cp.x() - pc.x()), Math.abs(cp.z() - pc.z()));

        if (tick < learningUntilTick) {
            maxObservedDist = Math.max(maxObservedDist, chebDist);
            return;
        }
        if (learnedViewDist == -1) learnedViewDist = maxObservedDist + 1;

        int viewDist = Math.min(mc.options.renderDistance().get(), learnedViewDist > 0 ? learnedViewDist : 99);
        if (chebDist > MAX_RANGE || chebDist < SELF_IGNORE) return;

        if (Math.abs(cp.x() - pc.x()) > viewDist || Math.abs(cp.z() - pc.z()) > viewDist) {
            recentBurstTimes.add(tick);
            while (!recentBurstTimes.isEmpty() && tick - recentBurstTimes.peek() > BURST_WINDOW) recentBurstTimes.poll();

            if (recentBurstTimes.size() >= BURST_THRESHOLD) {
                lastBurstTick = tick;
                chunkRecords.put(cp, new MChunkRec(tick, true));
                return;
            }
            if (tick - lastBurstTick < BURST_COOLDOWN) {
                chunkRecords.put(cp, new MChunkRec(tick, true));
                return;
            }

            activityLog.add(new ActivityEvent(cp, tick));
            chunkRecords.put(cp, new MChunkRec(tick, false));
        }

        // Also take surface snapshot for tick detection
        if (level != null && world == level) {
            long sKey = chunkKey(cp.x(), cp.z());
            snapshots.put(sKey, new ChunkSnapshot(chunk, tick));
        }
    }

    private void onChunkUnload(ClientLevel world, LevelChunk chunk) {
        ChunkPos cp = chunk.getPos();
        long tick = world.getGameTime();
        allLoaded.remove(cp);

        MChunkRec rec = chunkRecords.get(cp);
        if (rec != null) {
            long lifetime = tick - rec.loadTick;
            if (lifetime < MIN_PERSIST) {
                suspiciousChunks.remove(cp);
                rec.fake = true;
            } else {
                activityLog.add(new ActivityEvent(cp, tick));
                breathLog.add(new BreathEvent(cp, tick));
            }
        }

        if (level != null && world == level) {
            snapshots.remove(chunkKey(cp.x(), cp.z()));
        }
    }

    private void tickChunkMonitor(long tick) {
        while (!activityLog.isEmpty() && tick - activityLog.peek().tick > ACTIVITY_WINDOW) activityLog.poll();
        while (!breathLog.isEmpty() && tick - breathLog.peek().tick > BREATH_WINDOW) breathLog.poll();

        for (Map.Entry<ChunkPos, MChunkRec> entry : chunkRecords.entrySet()) {
            MChunkRec rec = entry.getValue();
            if (rec.fake || rec.promoted) continue;
            if (tick - rec.loadTick >= CONFIRM_DELAY) {
                if (allLoaded.containsKey(entry.getKey())) {
                    suspiciousChunks.put(entry.getKey(), rec.loadTick);
                    rec.promoted = true;
                } else {
                    rec.fake = true;
                }
            }
        }
    }

    // ==================== TARGET LOCKING ====================

    private void feedTargets(ChunkPos playerChunk, long tick) {
        // Lock ALL deep results
        for (Map.Entry<ChunkPos, DeepResult> e : deepChunks.entrySet()) {
            DeepResult dr = e.getValue();
            if (dr.blockCount >= 2) {
                lockTarget(e.getKey(), TargetType.BASE, dr.getSummary(), dr.blockCount, 100, tick);
            }
        }

        // Lock ALL tick detections
        for (TickEvidence ev : tickingChunks.values()) {
            if (ev.events >= 1) {
                lockTarget(ev.pos, TargetType.PLAYER, ev.getSummary(), 0, 90, tick);
            }
        }

        // Lock persistent suspicious chunks
        for (ChunkPos cp : getSuspiciousChunks(playerChunk)) {
            long age = getChunkAge(cp, tick);
            if (age >= 400) {
                int conf = Math.min(80, (int)(age / 100) * 10 + 30);
                lockTarget(cp, TargetType.SUSPECT, "", 0, conf, tick);
            }
        }
    }

    private void lockTarget(ChunkPos cp, TargetType type, String categories, int blocks, int confidence, long tick) {
        long key = chunkKey(cp.x(), cp.z());
        LockedTarget existing = targets.get(key);
        if (existing != null) {
            existing.lastSeen = tick;
            existing.confidence = Math.max(existing.confidence, confidence);
            if (type.priority < existing.type.priority) {
                existing.type = type;
            }
            if (blocks > existing.blockCount) {
                existing.blockCount = blocks;
                existing.categories = categories;
            }
            return;
        }

        LockedTarget t = new LockedTarget();
        t.id = nextTargetId++;
        t.worldX = cp.x() * 16 + 8;
        t.worldZ = cp.z() * 16 + 8;
        t.chunkX = cp.x();
        t.chunkZ = cp.z();
        t.type = type;
        t.categories = categories;
        t.blockCount = blocks;
        t.firstSeen = tick;
        t.lastSeen = tick;
        t.confidence = confidence;
        targets.put(key, t);
    }

    // ==================== TRIANGULATION ====================

    private void addTriReading(double playerX, double playerZ, Set<ChunkPos> sus, long tick) {
        double cx = 0, cz = 0;
        for (ChunkPos cp : sus) { cx += cp.x() * 16 + 8; cz += cp.z() * 16 + 8; }
        cx /= sus.size(); cz /= sus.size();

        if (!readings.isEmpty()) {
            TriReading last = readings.get(readings.size() - 1);
            double dist = Math.sqrt((playerX - last.px) * (playerX - last.px) + (playerZ - last.pz) * (playerZ - last.pz));
            if (dist < MIN_READING_DIST) return;
        }

        readings.add(new TriReading(playerX, playerZ, cx, cz, tick));
        if (readings.size() > MAX_READINGS) readings.remove(0);

        // Vote on grid
        int ccx = (int) Math.floor(cx / 16);
        int ccz = (int) Math.floor(cz / 16);
        for (int ox = -2; ox <= 2; ox++) {
            for (int oz = -2; oz <= 2; oz++) {
                int w = 3 - Math.max(Math.abs(ox), Math.abs(oz));
                if (w > 0) voteGrid.merge(chunkKey(ccx + ox, ccz + oz), w, Integer::sum);
            }
        }

        // Check triangulation
        if (readings.size() >= TRI_THRESHOLD) {
            long bestKey = 0; int bestVotes = 0;
            for (Map.Entry<Long, Integer> e : voteGrid.entrySet()) {
                if (e.getValue() > bestVotes) { bestVotes = e.getValue(); bestKey = e.getKey(); }
            }
            if (bestVotes >= TRI_THRESHOLD * 2) {
                int tx = (int)(bestKey >> 32);
                int tz = (int)(long) bestKey;
                ChunkPos tcp = new ChunkPos(tx, tz);
                long tkey = chunkKey(tx, tz);
                if (!targets.containsKey(tkey)) {
                    lockTarget(tcp, TargetType.TRIANGULATED, "TRI\u00d7" + bestVotes, 0,
                              Math.min(95, 50 + bestVotes * 5), tick);
                }
            }
        }
    }

    // ==================== GETTERS ====================

    /** Get all locked targets sorted by priority then distance. */
    public List<LockedTarget> getTargets(double playerX, double playerZ, long tick) {
        List<LockedTarget> result = new ArrayList<>();
        for (LockedTarget t : targets.values()) {
            if (t.type != TargetType.BASE && tick - t.lastSeen > 12000) continue;
            double dx = t.worldX - playerX;
            double dz = t.worldZ - playerZ;
            t.distBlocks = Math.sqrt(dx * dx + dz * dz);
            t.distChunks = (int) Math.ceil(t.distBlocks / 16.0);
            result.add(t);
        }
        result.sort((a, b) -> {
            int tc = a.type.priority - b.type.priority;
            if (tc != 0) return tc;
            return Double.compare(a.distBlocks, b.distBlocks);
        });
        return result;
    }

    /** Get arrow targets (max 5, skip if too close). */
    public List<LockedTarget> getArrowTargets(double playerX, double playerZ, long tick) {
        List<LockedTarget> all = getTargets(playerX, playerZ, tick);
        List<LockedTarget> arrows = new ArrayList<>();
        for (LockedTarget t : all) {
            if (t.distBlocks < 8) continue;
            if (arrows.size() >= 5) break;
            arrows.add(t);
        }
        return arrows;
    }

    public Set<ChunkPos> getSuspiciousChunks(ChunkPos self) {
        Set<ChunkPos> result = new HashSet<>();
        for (ChunkPos cp : suspiciousChunks.keySet()) {
            int dist = Math.max(Math.abs(cp.x() - self.x()), Math.abs(cp.z() - self.z()));
            if (dist <= MAX_RANGE && dist >= SELF_IGNORE) result.add(cp);
        }
        return result;
    }

    private long getChunkAge(ChunkPos cp, long tick) {
        Long t = suspiciousChunks.get(cp);
        if (t != null) return tick - t;
        MChunkRec r = chunkRecords.get(cp);
        if (r != null) return tick - r.loadTick;
        return 0;
    }

    public int getTickCount() { return tickingChunks.size(); }
    public int getDeepCount() { return deepChunks.size(); }
    public int getSusCount() { return suspiciousChunks.size(); }
    public int getTargetCount() { return targets.size(); }
    public int getReadingCount() { return readings.size(); }
    public int getScanCount() { return scanCount; }
    public int getUpdateCount() { int t=0; for(int[] d:blockUpdates.values()) t+=d[0]; return t; }
    public int getEntityLeakCount() { return entityLeakCount; }
    public int getStorageCount() { return storageCount; }
    public int getStorageHitCount() { return storageHits.size(); }
    public int getNewChunkCount() { return newChunks.size(); }
    public int getOldChunkCount() { return oldChunks.size(); }

    /** Get all storage hits for rendering. */
    public Collection<StorageHit> getStorageHits() { return storageHits.values(); }

    // ==================== RESET ====================

    public void resetAll() {
        targets.clear(); nextTargetId = 1;
        snapshots.clear(); tickingChunks.clear(); eatingEntities.clear(); blockUpdates.clear();
        entityLeaks.clear(); entityLeakCount=0;
        storageHits.clear(); storageCount=0;
        newChunks.clear(); oldChunks.clear(); newChunkScanned.clear();
        deepChunks.clear(); deepScanned.clear(); deepQueue.clear();
        suspiciousChunks.clear(); allLoaded.clear(); chunkRecords.clear();
        recentBurstTimes.clear(); activityLog.clear(); breathLog.clear();
        readings.clear(); voteGrid.clear();
        learnedViewDist = -1; maxObservedDist = 0; learningUntilTick = -1;
        lastBurstTick = 0; lastTriTick = 0; cooldownUntil = 0;
        lastX = Double.NaN; lastZ = Double.NaN;
        ticks = 0; scanCount = 0;
    }

    private void cleanup(long tick, ChunkPos playerChunk) {
        tickingChunks.entrySet().removeIf(e -> tick - e.getValue().lastEvidence > 6000);
        deepChunks.entrySet().removeIf(e -> tick - e.getValue().scanTick > 12000);
        entityLeaks.entrySet().removeIf(e -> tick - e.getValue().lastSeen > 6000);
        storageHits.entrySet().removeIf(e -> tick - e.getValue().lastSeen > 12000);
        suspiciousChunks.entrySet().removeIf(e -> tick - e.getValue() > MAX_STALE);
        chunkRecords.entrySet().removeIf(e -> tick - e.getValue().loadTick > MAX_STALE);
        deepScanned.removeIf(cp -> Math.max(Math.abs(cp.x() - playerChunk.x()),
                                             Math.abs(cp.z() - playerChunk.z())) > MAX_RANGE + 2);
        // Don't expire BASE targets
        targets.entrySet().removeIf(e -> e.getValue().type != TargetType.BASE && tick - e.getValue().lastSeen > 12000);
    }

    // ==================== HELPERS ====================

    private static long chunkKey(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    private String categorize(String id) {
        if (id.contains("torch") || id.contains("lantern") || id.contains("glowstone") ||
            id.contains("sea_lantern") || id.contains("shroomlight")) return "LIGHT";
        if (id.contains("chest") || id.contains("barrel") || id.contains("shulker")) return "STORAGE";
        if (id.contains("crafting") || id.contains("anvil") || id.contains("smithing") ||
            id.contains("grindstone") || id.contains("stonecutter")) return "CRAFT";
        if (id.contains("bed")) return "BED";
        if (id.contains("furnace") || id.contains("smoker") || id.contains("blast")) return "SMELT";
        if (id.contains("brewing") || id.contains("enchanting")) return "BREW";
        if (id.contains("door") || id.contains("trapdoor") || id.contains("sign") ||
            id.contains("banner") || id.contains("ladder")) return "BUILD";
        if (id.contains("redstone") || id.contains("repeater") || id.contains("comparator") ||
            id.contains("piston") || id.contains("hopper") || id.contains("dispenser")) return "REDSTONE";
        if (id.contains("farmland") || id.contains("composter") || id.contains("hay") ||
            id.contains("wheat") || id.contains("carrot") || id.contains("potato") ||
            id.contains("melon") || id.contains("pumpkin") || id.contains("sugar_cane")) return "FARM";
        if (id.contains("cobblestone") || id.contains("planks") || id.contains("slab") ||
            id.contains("stairs") || id.contains("fence") || id.contains("wall") ||
            id.contains("glass") || id.contains("wool") || id.contains("concrete")) return "BLOCKS";
        if (id.contains("rail") || id.contains("minecart")) return "RAIL";
        return null;
    }

    // ==================== NATURAL BLOCKS ====================
    private static final Set<String> NATURAL_BLOCKS = new HashSet<>();
    static {
        String[] n = {"stone","deepslate","tuff","granite","diorite","andesite","dirt","gravel",
            "bedrock","air","cave_air","void_air","water","lava","coal_ore","iron_ore","copper_ore",
            "gold_ore","diamond_ore","emerald_ore","lapis_ore","redstone_ore",
            "deepslate_coal_ore","deepslate_iron_ore","deepslate_copper_ore","deepslate_gold_ore",
            "deepslate_diamond_ore","deepslate_emerald_ore","deepslate_lapis_ore","deepslate_redstone_ore",
            "calcite","smooth_basalt","amethyst_block","budding_amethyst",
            "small_amethyst_bud","medium_amethyst_bud","large_amethyst_bud","amethyst_cluster",
            "dripstone_block","pointed_dripstone","moss_block","moss_carpet","clay","sand",
            "glow_lichen","sculk","sculk_vein","sculk_catalyst","sculk_sensor","sculk_shrieker",
            "obsidian","magma_block","snow","ice","packed_ice","grass_block","cobbled_deepslate",
            "infested_stone","infested_deepslate"};
        for (String s : n) NATURAL_BLOCKS.add("minecraft:" + s);
    }

    // ==================== INNER CLASSES ====================

    public enum TargetType {
        PLAYER(1, "PLAYER", 0xFF00FFFF),
        BASE(2, "BASE", 0xFFFF55FF),
        TRIANGULATED(3, "TRI", 0xFF00FF88),
        SUSPECT(4, "SUS", 0xFFAAAAFF);
        public final int priority;
        public final String label;
        public final int color;
        TargetType(int p, String l, int c) { priority=p; label=l; color=c; }
    }

    public static class LockedTarget {
        public long id;
        public double worldX, worldZ;
        public int chunkX, chunkZ;
        public TargetType type;
        public String categories = "";
        public int blockCount;
        public long firstSeen, lastSeen;
        public int confidence;
        public double distBlocks;
        public int distChunks;
    }

    private static class TickEvidence {
        ChunkPos pos; int events; long lastEvidence; Set<String> types = new HashSet<>();
        TickEvidence(ChunkPos p, long t) { pos=p; lastEvidence=t; }
        String getSummary() { return String.join("+", types) + " x" + events; }
    }

    public static class DeepResult {
        public ChunkPos pos; public int blockCount; public Set<String> categories; public long scanTick;
        DeepResult(ChunkPos p, int b, Set<String> c, long t) { pos=p; blockCount=b; categories=c; scanTick=t; }
        public String getSummary() {
            if (categories.isEmpty()) return blockCount + " blocks";
            return String.join("+", categories);
        }
    }

    private static class ChunkSnapshot {
        final LevelChunk chunk; final long loadTick; boolean initialized;
        Map<BlockPos, BlockState> surfaceBlocks = new HashMap<>();
        ChunkSnapshot(LevelChunk c, long t) { chunk=c; loadTick=t; }
        void initialize() { takeSurfaceSnapshot(); }
        void takeSurfaceSnapshot() {
            surfaceBlocks.clear();
            ChunkPos cp = chunk.getPos();
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                int y; try { y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z); } catch (Exception e) { continue; }
                BlockPos p = new BlockPos(cp.x()*16+x, y, cp.z()*16+z);
                BlockState s = chunk.getBlockState(p);
                if (s.is(Blocks.DIRT) || s.is(Blocks.GRASS_BLOCK) || s.getBlock() instanceof CropBlock) surfaceBlocks.put(p, s);
                BlockPos below = p.below();
                BlockState bs = chunk.getBlockState(below);
                if (bs.is(Blocks.DIRT) || bs.is(Blocks.GRASS_BLOCK)) surfaceBlocks.put(below, bs);
            }
        }
    }

    private static class MChunkRec {
        long loadTick; boolean fake; boolean promoted;
        MChunkRec(long t, boolean f) { loadTick=t; fake=f; }
    }

    private static class ActivityEvent { ChunkPos pos; long tick; ActivityEvent(ChunkPos p, long t) { pos=p; tick=t; } }
    private static class BreathEvent { ChunkPos pos; long tick; BreathEvent(ChunkPos p, long t) { pos=p; tick=t; } }
    private static class EntityLeak {
        ChunkPos pos; long firstSeen, lastSeen; List<String> entities = new ArrayList<>(); int confidence;
        EntityLeak(ChunkPos p, long t) { pos=p; firstSeen=t; lastSeen=t; }
    }

    public static class StorageHit {
        public ChunkPos pos;
        public long firstSeen, lastSeen;
        public int totalContainers, undergroundContainers;
        public List<String> types = new ArrayList<>();
        StorageHit(ChunkPos p, long t) { pos=p; firstSeen=t; lastSeen=t; }
        public String getSummary() {
            return String.join("+", types) + " x" + totalContainers +
                   (undergroundContainers > 0 ? " (" + undergroundContainers + " UG)" : "");
        }
    }

    private record TriReading(double px, double pz, double cx, double cz, long tick) {}
}
