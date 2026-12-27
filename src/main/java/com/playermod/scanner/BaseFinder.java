package com.playermod.scanner;

import com.playermod.anticheat.StealthMode;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.animal.Animal;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * BaseFinder v20.0 — SPECTER-STYLE ENTITY ID COUNTER DETECTION.
 *
 * HOW IT WORKS:
 * Minecraft assigns entity IDs sequentially from a global server counter.
 * When a player is underground keeping chunks loaded, surface mobs in those
 * chunks get OLD entity IDs (assigned when the chunk was first loaded).
 * 
 * By tracking the entity ID counter and comparing entity IDs to when we
 * visited each chunk, we can detect chunks that have been loaded for a long
 * time = player activity.
 *
 * This works on DonutSMP because anti-ESP blocks data BELOW y=0, but
 * surface entities (mobs, animals above y=0) are sent normally.
 *
 * Algorithm (from Specter Client reverse-engineering):
 * 1. Track highest entity ID seen as the global counter
 * 2. When player moves to new chunk, store counter for 27x27 area
 * 3. Measure entity IDs per second rate
 * 4. When entity spawns, compare its ID to stored counter
 * 5. If entity is OLD (ID age >= 10 seconds), it's a "sign" of player activity
 * 6. Accumulate signs into "finds" (detected bases/players)
 */
public class BaseFinder {

    private static final BaseFinder INSTANCE = new BaseFinder();

    // === BYPASS STATE MACHINE ===
    public enum BypassState {
        SCANNING,       // After RTP, scanning for old entities
        NOTHING,        // No signal found — RTP again
        BYPASS_DETECTED,// Found old entities — base/player nearby!
        NARROWING,      // Flying around, area shrinking
        PINPOINTED      // Cluster tight enough — player/base below
    }

    private BypassState bypassState = BypassState.SCANNING;
    private int scanTicksElapsed = 0;
    private int nothingDisplayTicks = 0;

    // === TIMING CONSTANTS ===
    private static final int SCAN_TIMEOUT_TICKS = 160; // 8 seconds scan (like Specter scan-time)
    private static final int NOTHING_DISPLAY_TICKS = 20; // 1 sec display
    private static final double PINPOINT_RADIUS = 48.0;  // 3 chunks = pinpointed
    private static final double NARROW_RADIUS = 128.0;   // 8 chunks = narrowing

    // === ENTITY ID COUNTER (THE CORE) ===
    // Highest entity ID seen = current server counter
    private long entityIdCounter = 0;
    private long entityIdCounterSetAt = 0; // timestamp when counter was last updated

    // === ENTITY ID RATE MEASUREMENT ===
    // Measures how many entity IDs the server assigns per second
    private double entityIdsPerSecond = 0;
    private boolean rateMeasured = false;
    private final List<long[]> rateHistory = new CopyOnWriteArrayList<>(); // [timestamp, entityId]
    private static final long RATE_MIN_WINDOW_MS = 45000; // Need 45s of data (like Specter)
    private static final double RATE_MIN = 150.0;  // Min valid rate
    private static final double RATE_MAX = 12000.0; // Max valid rate

    // === CHUNK VISIT TIMESTAMPS ===
    // chunk_key → entity_id_counter_at_time_of_visit
    // This is THE core data structure — tells us when we visited each chunk
    private final Map<Long, Long> chunkVisitCounter = new ConcurrentHashMap<>();

    // === CLUE QUEUE (600ms delay before processing) ===
    private final ArrayDeque<EntityClue> clueQueue = new ArrayDeque<>();
    private static final long CLUE_DELAY_MS = 600;

    // === LANDING MODE (post-RTP batch processing) ===
    private boolean landingMode = false;
    private long landingStartTime = 0;
    private final List<EntityClue> landingClues = new CopyOnWriteArrayList<>();
    private static final long LANDING_COLLECT_MS = 4000; // 4 seconds to collect entities after RTP

    // === SEEN ENTITY IDS (dedup) ===
    private final Set<Integer> seenEntityIds = ConcurrentHashMap.newKeySet();
    private static final int MAX_SEEN_ENTITIES = 200000;

    // === SIGN/SCAN RECORDS ===
    // A "sign" is an old entity that indicates player activity
    private final List<ScanRecord> scanRecords = new CopyOnWriteArrayList<>();

    // === FIND RECORDS ===
    // Accumulated signs grouped into finds (detected bases/players)
    private final List<FindRecord> finds = new CopyOnWriteArrayList<>();
    private static final int MIN_SIGNS_FOR_FIND = 2; // Min signs to create a find
    private static final long FIND_MEMORY_MS = 300000; // 5 minutes memory
    private static final int FORGET_DISTANCE_CHUNKS = 50; // Forget finds this far away

    // === PLAYER CHUNK TRACKING ===
    private int lastPlayerChunkX = Integer.MIN_VALUE;
    private int lastPlayerChunkZ = Integer.MIN_VALUE;

    // === CENTROID FOR HUD ===
    private double bypassCentroidX = 0;
    private double bypassCentroidZ = 0;
    private double bypassSpreadRadius = 999;
    private int bypassConfidence = 0;
    private int smoothedConfidence = 0;
    private boolean centroidLocked = false;
    private double lockedCentroidX = 0;
    private double lockedCentroidZ = 0;

    // === TELEPORT DETECTION ===
    private BlockPos lastPos = null;
    private long tickCount = 0;

    // === TOTAL SIGNS IN CURRENT SCAN ===
    private int totalSigns = 0;

    // === Chunk key helpers ===
    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
    private static int keyX(long key) { return (int) (key >> 32); }
    private static int keyZ(long key) { return (int) key; }

    public static BaseFinder getInstance() {
        return INSTANCE;
    }

    public void init() {
        // No chunk load events needed — we track entities now
    }

    // ==========================================
    // ENTITY EVENT — called from ClientLevel.addEntity() mixin
    // This is THE core entry point for detection
    // ==========================================

    /**
     * Called when ANY entity is added to the client level.
     * This is the main detection method — tracks entity IDs to find
     * chunks that have been loaded for a long time.
     */
    public void onEntityAdded(Entity entity) {
        if (entity == null) return;

        // Filter entity types (like Specter)
        if (!isValidEntityType(entity)) return;

        int entityId = entity.getId();
        if (entityId <= 0 || entityId >= 1_500_000_000) return;

        // Dedup
        if (seenEntityIds.size() >= MAX_SEEN_ENTITIES) {
            seenEntityIds.clear();
        }
        if (!seenEntityIds.add(entityId)) return; // Already seen

        // Update entity ID counter (track highest ID)
        long now = System.currentTimeMillis();
        if (entityId > entityIdCounter) {
            entityIdCounter = entityId;
            entityIdCounterSetAt = now;

            // Add to rate history
            rateHistory.add(new long[]{now, entityId});
            // Clean old entries (older than 2 minutes)
            rateHistory.removeIf(r -> now - r[0] > 120000);
        }

        // Create clue
        double x = entity.getX();
        double y = entity.getY();
        double z = entity.getZ();
        int chunkX = ((int) x) >> 4;
        int chunkZ = ((int) z) >> 4;
        boolean isHostile = entity instanceof Monster;
        boolean isAnimal = entity instanceof Animal;

        // Compute distance from player
        Minecraft mc = Minecraft.getInstance();
        double distance = 0;
        if (mc.player != null) {
            double dx = x - mc.player.getX();
            double dz = z - mc.player.getZ();
            distance = Math.sqrt(dx * dx + dz * dz);
        }

        String typeName = entity.getType().toString();

        EntityClue clue = new EntityClue(
            entity, entityId, typeName, x, y, z,
            chunkX, chunkZ, distance, now, isHostile, isAnimal
        );

        if (landingMode) {
            // In landing mode — collect for batch processing
            landingClues.add(clue);
        } else {
            // Normal mode — add to delay queue
            synchronized (clueQueue) {
                clueQueue.addLast(clue);
            }
        }
    }

    /**
     * Entity type filter — like Specter.
     * Returns true for entities that indicate player activity.
     */
    private boolean isValidEntityType(Entity entity) {
        // Reject players and armor stands
        if (entity instanceof Player) return false;
        if (entity instanceof ArmorStand) return false;

        // Accept living entities (mobs, animals, villagers)
        if (entity instanceof LivingEntity) return true;

        // Accept hanging entities (item frames, paintings)
        if (entity instanceof HangingEntity) return true;

        // Accept vehicles (boats, minecarts) — check by class name since
        // AbstractMinecart doesn't exist in MC 26.3
        String className = entity.getClass().getSimpleName();
        if (className.contains("Boat") || className.contains("Minecart") ||
            className.contains("Raft")) return true;

        // Accept end crystals
        if (entity instanceof EndCrystal) return true;

        return false;
    }

    // ==========================================
    // CHUNK VISIT HANDLER — called when player moves to new chunk
    // Stores entity ID counter for 27x27 area
    // ==========================================

    private void onPlayerChunkChanged(int newChunkX, int newChunkZ) {
        long currentCounter = entityIdCounter;
        if (currentCounter <= 0) return; // No counter yet

        // Store counter for 27x27 chunk area (-13 to +13)
        for (int dx = -13; dx <= 13; dx++) {
            for (int dz = -13; dz <= 13; dz++) {
                long key = chunkKey(newChunkX + dx, newChunkZ + dz);
                // Only set if not already set (don't overwrite older timestamps)
                chunkVisitCounter.putIfAbsent(key, currentCounter);
            }
        }

        // Clean up distant chunks (beyond 15 chunks, after 300s grace)
        // This prevents memory leak on long sessions
        long now = System.currentTimeMillis();
        chunkVisitCounter.entrySet().removeIf(entry -> {
            int cx = keyX(entry.getKey());
            int cz = keyZ(entry.getKey());
            int dist = Math.max(Math.abs(cx - newChunkX), Math.abs(cz - newChunkZ));
            return dist > 15;
        });
    }

    // ==========================================
    // ENTITY ID RATE CALCULATION
    // ==========================================

    private void updateRate() {
        if (rateHistory.size() < 2) return;

        long now = System.currentTimeMillis();

        // Need at least 45 seconds of data
        long oldest = rateHistory.getFirst()[0];
        long newest = rateHistory.getLast()[0];
        long windowMs = newest - oldest;

        if (windowMs < RATE_MIN_WINDOW_MS) return;

        long oldestId = rateHistory.getFirst()[1];
        long newestId = rateHistory.getLast()[1];
        long idDiff = newestId - oldestId;

        if (idDiff <= 0) return;

        double rate = (double) idDiff / (windowMs / 1000.0);

        // Validate rate (like Specter: 150-12000)
        if (rate >= RATE_MIN && rate <= RATE_MAX) {
            entityIdsPerSecond = rate;
            rateMeasured = true;
        }
    }

    // ==========================================
    // CLUE PROCESSOR — THE CORE ALGORITHM
    // Determines if an entity is OLD = sign of player activity
    // ==========================================

    private void processClue(EntityClue clue) {
        // Look up the chunk's stored counter value
        long chunkKey = chunkKey(clue.chunkX, clue.chunkZ);
        Long storedCounter = chunkVisitCounter.get(chunkKey);

        if (storedCounter == null) return; // Chunk not visited yet

        // Scan neighbor chunks for LOWEST stored counter
        // -2 to +2 for normal entities, -5 to +5 for hostile mobs
        int scanRange = clue.isHostile ? 5 : 2;
        long lowestCounter = storedCounter;

        for (int dx = -scanRange; dx <= scanRange; dx++) {
            for (int dz = -scanRange; dz <= scanRange; dz++) {
                long neighborKey = chunkKey(clue.chunkX + dx, clue.chunkZ + dz);
                Long neighborCounter = chunkVisitCounter.get(neighborKey);
                if (neighborCounter != null && neighborCounter < lowestCounter) {
                    lowestCounter = neighborCounter;
                }
            }
        }

        // Compute age = how many IDs older this entity is than when we visited
        long age = lowestCounter - clue.entityId;

        if (age <= 0) return; // Entity is newer than our visit — not old

        // Compute age in seconds
        double ageSeconds;
        if (rateMeasured && entityIdsPerSecond > 0) {
            ageSeconds = age / entityIdsPerSecond;
        } else if (age > 100000) {
            // Even without rate, if the ID gap is huge, it's definitely old
            ageSeconds = 10; // Assume old enough
        } else {
            return; // Can't determine age yet
        }

        // MIN AGE CHECK (default 10 seconds, like Specter)
        if (ageSeconds < 10.0) return;

        // === OLD ENTITY DETECTED = SIGN OF PLAYER ACTIVITY ===
        totalSigns++;

        ScanRecord record = new ScanRecord(
            clue.entityId, clue.typeName, clue.x, clue.y, clue.z,
            clue.chunkX, clue.chunkZ, age, ageSeconds,
            rateMeasured, System.currentTimeMillis()
        );
        scanRecords.add(record);

        // Add to or update finds
        updateFinds(record);
    }

    // ==========================================
    // FIND MANAGEMENT
    // ==========================================

    private void updateFinds(ScanRecord record) {
        // Try to add to existing find within 5 chunks
        for (FindRecord find : finds) {
            int dx = record.chunkX - find.centerChunkX;
            int dz = record.chunkZ - find.centerChunkZ;
            if (Math.abs(dx) <= 5 && Math.abs(dz) <= 5) {
                find.addSign(record);
                return;
            }
        }

        // Create new find
        FindRecord find = new FindRecord(record.chunkX, record.chunkZ);
        find.addSign(record);
        finds.add(find);
    }

    // ==========================================
    // TICK — main loop
    // ==========================================

    public void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) return;
        tickCount++;

        BlockPos currentPos = mc.player.blockPosition();
        int currentChunkX = currentPos.getX() >> 4;
        int currentChunkZ = currentPos.getZ() >> 4;

        // === TELEPORT DETECTION → enter landing mode ===
        if (lastPos != null) {
            double dist = Math.sqrt(lastPos.distSqr(currentPos));
            if (dist > 128) {
                // Teleported! Enter landing mode
                resetForRtp();
                landingMode = true;
                landingStartTime = System.currentTimeMillis();
                landingClues.clear();

                bypassState = BypassState.SCANNING;
                scanTicksElapsed = 0;
                nothingDisplayTicks = 0;

                // Store counter for new location
                lastPlayerChunkX = currentChunkX;
                lastPlayerChunkZ = currentChunkZ;
                onPlayerChunkChanged(currentChunkX, currentChunkZ);
            }
        }
        lastPos = currentPos;

        // === CHUNK CHANGE TRACKING ===
        if (currentChunkX != lastPlayerChunkX || currentChunkZ != lastPlayerChunkZ) {
            lastPlayerChunkX = currentChunkX;
            lastPlayerChunkZ = currentChunkZ;
            onPlayerChunkChanged(currentChunkX, currentChunkZ);
        }

        // === UPDATE RATE ===
        if (tickCount % 20 == 0) {
            updateRate();
        }

        // === PROCESS LANDING MODE ===
        long now = System.currentTimeMillis();
        if (landingMode) {
            if (now - landingStartTime >= LANDING_COLLECT_MS) {
                // 4 seconds passed — process batch
                processLandingBatch();
                landingMode = false;
            }
        }

        // === PROCESS CLUE QUEUE (600ms delay) ===
        if (!landingMode) {
            synchronized (clueQueue) {
                while (!clueQueue.isEmpty()) {
                    EntityClue front = clueQueue.peekFirst();
                    if (now - front.timestamp >= CLUE_DELAY_MS) {
                        clueQueue.pollFirst();
                        processClue(front);
                    } else {
                        break; // Not ready yet
                    }
                }
            }
        }

        // === EXPIRE OLD FINDS ===
        if (tickCount % 100 == 0) {
            expireFinds(currentChunkX, currentChunkZ);
        }

        // === UPDATE BYPASS STATE ===
        if (tickCount % 10 == 0) {
            updateBypassState(mc, currentPos);
        }
    }

    // ==========================================
    // LANDING BATCH PROCESSOR
    // ==========================================

    private void processLandingBatch() {
        if (landingClues.isEmpty()) return;

        // Find the NEWEST entity ID in the batch
        long newestId = 0;
        for (EntityClue clue : landingClues) {
            if (clue.entityId > newestId) {
                newestId = clue.entityId;
            }
        }

        // Update counter if needed
        if (newestId > entityIdCounter) {
            entityIdCounter = newestId;
            entityIdCounterSetAt = System.currentTimeMillis();
        }

        // Store counter values for chunks around landing position
        if (lastPlayerChunkX != Integer.MIN_VALUE) {
            // Update chunk visit counters with current counter
            for (int dx = -13; dx <= 13; dx++) {
                for (int dz = -13; dz <= 13; dz++) {
                    long key = chunkKey(lastPlayerChunkX + dx, lastPlayerChunkZ + dz);
                    chunkVisitCounter.put(key, entityIdCounter);
                }
            }
        }

        // Process each clue
        for (EntityClue clue : landingClues) {
            processClue(clue);
        }
        landingClues.clear();
    }

    // ==========================================
    // FIND EXPIRATION
    // ==========================================

    private void expireFinds(int playerChunkX, int playerChunkZ) {
        long now = System.currentTimeMillis();
        finds.removeIf(find -> {
            // Remove old finds
            if (now - find.lastSignTime > FIND_MEMORY_MS) return true;
            // Remove distant finds
            int dx = Math.abs(find.centerChunkX - playerChunkX);
            int dz = Math.abs(find.centerChunkZ - playerChunkZ);
            return Math.max(dx, dz) > FORGET_DISTANCE_CHUNKS;
        });
    }

    // ==========================================
    // BYPASS STATE MACHINE
    // ==========================================

    private void updateBypassState(Minecraft mc, BlockPos playerPos) {
        double px = playerPos.getX();
        double pz = playerPos.getZ();

        // Find the BEST find (most signs, closest)
        FindRecord bestFind = null;
        double bestScore = 0;

        for (FindRecord find : finds) {
            if (find.signCount < MIN_SIGNS_FOR_FIND) continue;

            double dist = Math.sqrt(
                Math.pow((find.centerChunkX * 16 + 8) - px, 2) +
                Math.pow((find.centerChunkZ * 16 + 8) - pz, 2)
            );

            // Score = signs * age_weight, penalized by distance
            double score = find.signCount * 10.0;
            if (find.maxAgeSeconds > 60) score *= 1.5;
            if (find.maxAgeSeconds > 300) score *= 2.0;
            score = score / Math.max(1.0, dist / 100.0);

            if (score > bestScore) {
                bestScore = score;
                bestFind = find;
            }
        }

        if (bestFind != null) {
            // We have a valid find!
            double targetX = bestFind.getCentroidX();
            double targetZ = bestFind.getCentroidZ();
            double dist = Math.sqrt(
                Math.pow(targetX - px, 2) + Math.pow(targetZ - pz, 2)
            );

            // Compute confidence from signs and age
            int rawConf = computeConfidence(bestFind, dist);

            // Compute spread from sign positions
            double spread = bestFind.getSpread();

            switch (bypassState) {
                case SCANNING:
                    scanTicksElapsed++;
                    bypassState = BypassState.BYPASS_DETECTED;
                    bypassCentroidX = targetX;
                    bypassCentroidZ = targetZ;
                    bypassSpreadRadius = spread;
                    smoothedConfidence = rawConf;
                    bypassConfidence = smoothedConfidence;
                    centroidLocked = false;

                    if (mc.player != null) {
                        mc.player.sendSystemMessage(
                            net.minecraft.network.chat.Component.literal(
                                "\u00a7a[Bypass] \u00a7f" + bestFind.signCount +
                                " old entities detected! Player/base nearby.")
                        );
                        try {
                            mc.player.playSound(
                                net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(),
                                1.0F, 2.0F);
                        } catch (Exception ignored) {}
                    }
                    break;

                case NOTHING:
                    bypassState = BypassState.BYPASS_DETECTED;
                    bypassCentroidX = targetX;
                    bypassCentroidZ = targetZ;
                    bypassSpreadRadius = spread;
                    smoothedConfidence = rawConf;
                    bypassConfidence = smoothedConfidence;
                    centroidLocked = false;
                    break;

                case BYPASS_DETECTED:
                case NARROWING:
                    // Update centroid smoothly
                    bypassCentroidX = bypassCentroidX * 0.7 + targetX * 0.3;
                    bypassCentroidZ = bypassCentroidZ * 0.7 + targetZ * 0.3;
                    bypassSpreadRadius = spread;

                    // EMA confidence
                    smoothedConfidence = (int)(smoothedConfidence * 0.85 + rawConf * 0.15);
                    bypassConfidence = smoothedConfidence;

                    if (spread <= PINPOINT_RADIUS && bypassConfidence >= 30) {
                        if (bypassState != BypassState.PINPOINTED) {
                            bypassState = BypassState.PINPOINTED;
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
                    } else if (spread <= NARROW_RADIUS) {
                        bypassState = BypassState.NARROWING;
                    } else {
                        bypassState = BypassState.BYPASS_DETECTED;
                    }
                    break;

                case PINPOINTED:
                    // Locked centroid — micro-adjust only
                    if (centroidLocked) {
                        double drift = Math.sqrt(
                            Math.pow(targetX - lockedCentroidX, 2) +
                            Math.pow(targetZ - lockedCentroidZ, 2)
                        );
                        if (drift <= 24.0) {
                            bypassCentroidX = bypassCentroidX * 0.95 + targetX * 0.05;
                            bypassCentroidZ = bypassCentroidZ * 0.95 + targetZ * 0.05;
                        }
                    }
                    bypassSpreadRadius = spread;
                    smoothedConfidence = (int)(smoothedConfidence * 0.92 + rawConf * 0.08);
                    bypassConfidence = smoothedConfidence;
                    break;
            }
        } else {
            // No valid find
            switch (bypassState) {
                case SCANNING:
                    scanTicksElapsed++;
                    if (scanTicksElapsed >= SCAN_TIMEOUT_TICKS) {
                        bypassState = BypassState.NOTHING;
                        nothingDisplayTicks = NOTHING_DISPLAY_TICKS;
                    }
                    break;

                case BYPASS_DETECTED:
                case NARROWING:
                case PINPOINTED:
                    // Lost signal — go back to scanning
                    if (scanRecords.isEmpty() || finds.isEmpty()) {
                        bypassState = BypassState.SCANNING;
                        scanTicksElapsed = 0;
                        centroidLocked = false;
                    }
                    break;

                case NOTHING:
                    // Stay in nothing
                    break;
            }
        }
    }

    private int computeConfidence(FindRecord find, double dist) {
        double conf = 0;

        // Signs count (more signs = more confident)
        conf += Math.min(find.signCount * 8, 40);

        // Max age (older entities = more confident)
        if (find.maxAgeSeconds > 300) conf += 25;
        else if (find.maxAgeSeconds > 60) conf += 15;
        else if (find.maxAgeSeconds > 30) conf += 10;
        else conf += 5;

        // Rate measured bonus
        if (rateMeasured) conf += 10;

        // Spread bonus (tighter = more confident)
        double spread = find.getSpread();
        if (spread <= PINPOINT_RADIUS) conf += 20;
        else if (spread <= NARROW_RADIUS) conf += 10;

        // Distance penalty
        if (dist > 500) conf *= 0.7;

        return Math.max(10, Math.min(99, (int) conf));
    }

    // ==========================================
    // RESET
    // ==========================================

    public void resetAll() {
        chunkVisitCounter.clear();
        seenEntityIds.clear();
        scanRecords.clear();
        finds.clear();
        synchronized (clueQueue) {
            clueQueue.clear();
        }
        landingClues.clear();
        rateHistory.clear();
        landingMode = false;
        entityIdCounter = 0;
        entityIdCounterSetAt = 0;
        entityIdsPerSecond = 0;
        rateMeasured = false;
        lastPlayerChunkX = Integer.MIN_VALUE;
        lastPlayerChunkZ = Integer.MIN_VALUE;
        totalSigns = 0;
        bypassState = BypassState.SCANNING;
        bypassCentroidX = 0;
        bypassCentroidZ = 0;
        bypassSpreadRadius = 999;
        bypassConfidence = 0;
        smoothedConfidence = 0;
        centroidLocked = false;
        scanTicksElapsed = 0;
        nothingDisplayTicks = 0;
        lastPos = null;
    }

    private void resetForRtp() {
        // Keep: entityIdCounter, rate data, chunkVisitCounter (for nearby areas)
        // Clear: scan data, finds, clues
        scanRecords.clear();
        finds.clear();
        synchronized (clueQueue) {
            clueQueue.clear();
        }
        landingClues.clear();
        seenEntityIds.clear();
        totalSigns = 0;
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

    public BypassState getBypassState() { return bypassState; }
    public double getBypassCentroidX() { return bypassCentroidX; }
    public double getBypassCentroidZ() { return bypassCentroidZ; }
    public double getBypassSpreadRadius() { return bypassSpreadRadius; }
    public int getBypassConfidence() { return bypassConfidence; }
    public int getNothingDisplayTicks() { return nothingDisplayTicks; }
    public int getScanTicksElapsed() { return scanTicksElapsed; }
    public boolean isCentroidLocked() { return centroidLocked; }
    public int getTotalSigns() { return totalSigns; }
    public int getFindsCount() { return finds.size(); }
    public boolean isRateMeasured() { return rateMeasured; }
    public double getEntityIdsPerSecond() { return entityIdsPerSecond; }
    public long getEntityIdCounter() { return entityIdCounter; }
    public boolean isLandingMode() { return landingMode; }

    public List<FindRecord> getFinds() { return finds; }

    public double getDirectionAngle(double playerX, double playerZ) {
        double dx = bypassCentroidX - playerX;
        double dz = bypassCentroidZ - playerZ;
        return Math.toDegrees(Math.atan2(-dx, dz));
    }

    public double getDistanceTo(double playerX, double playerZ) {
        double dx = bypassCentroidX - playerX;
        double dz = bypassCentroidZ - playerZ;
        return Math.sqrt(dx * dx + dz * dz);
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
    // DATA RECORDS
    // ==========================================

    /** A clue: entity info + metadata before processing */
    public static class EntityClue {
        public final Entity entity;
        public final int entityId;
        public final String typeName;
        public final double x, y, z;
        public final int chunkX, chunkZ;
        public final double distance;
        public final long timestamp;
        public final boolean isHostile, isAnimal;

        public EntityClue(Entity entity, int entityId, String typeName,
                          double x, double y, double z, int chunkX, int chunkZ,
                          double distance, long timestamp,
                          boolean isHostile, boolean isAnimal) {
            this.entity = entity;
            this.entityId = entityId;
            this.typeName = typeName;
            this.x = x;
            this.y = y;
            this.z = z;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.distance = distance;
            this.timestamp = timestamp;
            this.isHostile = isHostile;
            this.isAnimal = isAnimal;
        }
    }

    /** A scan record: an old entity that is a "sign" of player activity */
    public static class ScanRecord {
        public final int entityId;
        public final String typeName;
        public final double x, y, z;
        public final int chunkX, chunkZ;
        public final long idAge;
        public final double ageSeconds;
        public final boolean rateMeasured;
        public final long timestamp;

        public ScanRecord(int entityId, String typeName, double x, double y, double z,
                          int chunkX, int chunkZ, long idAge, double ageSeconds,
                          boolean rateMeasured, long timestamp) {
            this.entityId = entityId;
            this.typeName = typeName;
            this.x = x;
            this.y = y;
            this.z = z;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.idAge = idAge;
            this.ageSeconds = ageSeconds;
            this.rateMeasured = rateMeasured;
            this.timestamp = timestamp;
        }
    }

    /** A find: accumulated signs grouped by area */
    public static class FindRecord {
        public int centerChunkX, centerChunkZ;
        public int signCount = 0;
        public double maxAgeSeconds = 0;
        public long lastSignTime = 0;
        private final List<int[]> signPositions = new ArrayList<>(); // [chunkX, chunkZ]

        public FindRecord(int chunkX, int chunkZ) {
            this.centerChunkX = chunkX;
            this.centerChunkZ = chunkZ;
        }

        public void addSign(ScanRecord record) {
            signCount++;
            if (record.ageSeconds > maxAgeSeconds) {
                maxAgeSeconds = record.ageSeconds;
            }
            lastSignTime = System.currentTimeMillis();
            signPositions.add(new int[]{record.chunkX, record.chunkZ});

            // Recompute center
            double sumX = 0, sumZ = 0;
            for (int[] pos : signPositions) {
                sumX += pos[0];
                sumZ += pos[1];
            }
            centerChunkX = (int)(sumX / signPositions.size());
            centerChunkZ = (int)(sumZ / signPositions.size());
        }

        public double getCentroidX() {
            return centerChunkX * 16 + 8;
        }

        public double getCentroidZ() {
            return centerChunkZ * 16 + 8;
        }

        public double getSpread() {
            if (signPositions.size() <= 1) return 16; // Single chunk

            double cx = 0, cz = 0;
            for (int[] pos : signPositions) {
                cx += pos[0] * 16 + 8;
                cz += pos[1] * 16 + 8;
            }
            cx /= signPositions.size();
            cz /= signPositions.size();

            double maxDist = 0;
            for (int[] pos : signPositions) {
                double dx = (pos[0] * 16 + 8) - cx;
                double dz = (pos[1] * 16 + 8) - cz;
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist > maxDist) maxDist = dist;
            }
            return maxDist;
        }
    }
}
