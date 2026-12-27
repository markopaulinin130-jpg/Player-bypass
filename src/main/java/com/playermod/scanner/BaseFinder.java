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
 * BaseFinder v28.0 — FREECAM-AWARE PLAYER FINDER (15 METHODS)
 *
 * DETECTION:
 * 1. Entity Density — snapshot count per chunk at landing
 * 2. Spawn Rate — track NEW spawns over 30s with rate-based analysis
 * 3. Combo — density + spawn rate same area = near-certain
 * 4. Entity ID Counter — Specter-style, auto-disables if patched
 * 5. Chunk Load Timing — chunks already loaded arrive FASTER after RTP
 * 6. Entity Age Analysis — entities in long-loaded chunks have been alive longer
 * 7. Movement Detection — hot zone shifts between rescans = moving player
 * 8. Entity Change Tracking — entities appearing/disappearing = active area
 * 9. Multi-RTP Memory — same area flagged across RTPs = player (10min memory)
 * 10. Mob Cap Pressure — underground player uses mob cap → fewer surface mobs
 * 11. Animal Accumulation — animals don't despawn, accumulate in loaded chunks
 * 12. Multi-Method Fusion — 2+ independent methods on same area = instant flag
 * 13. Chunk Packet Analysis — intercepts raw chunk data packets
 * 14. BLOCK DESTRUCTION DETECTION (NEW — FROM SOBER CLIENT)
 *     Mining cracks below y50 = player ACTIVELY mining underground.
 *     Different packet type than sound/entity — may bypass anti-ESP.
 *     INSTANT player detection — no waiting needed.
 */
public class BaseFinder {

    private static final BaseFinder INSTANCE = new BaseFinder();

    public enum BypassState {
        SCANNING, NOTHING, BYPASS_DETECTED, NARROWING, PINPOINTED
    }

    private BypassState bypassState = BypassState.SCANNING;
    private int scanTicksElapsed = 0;
    private int nothingDisplayTicks = 0;

    private static final int SCAN_TIMEOUT_TICKS = 700; // 35s = longer scan for more data
    private static final int NOTHING_DISPLAY_TICKS = 20;
    private static final double PINPOINT_RADIUS = 48.0;  // slightly wider pinpoint for reliability
    private static final double NARROW_RADIUS = 128.0;

    // ======= DENSITY DETECTION (PRIMARY) =======
    private final Map<Long, Integer> chunkEntityCount = new ConcurrentHashMap<>();
    private final Map<Long, Integer> chunkAnimalCount = new ConcurrentHashMap<>();
    private double densityMean = 0;
    private double densityStdDev = 0;
    private boolean densityAnalyzed = false;
    private long lastRescanTime = 0;
    private static final long RESCAN_INTERVAL_MS = 8000;

    // ======= SPAWN RATE TRACKING (BETTER THAN SPECTER) =======
    // After landing snapshot, track NEW entities per chunk over time.
    // Chunks being ticked (player nearby) spawn new mobs = rate > 0
    // Fresh chunks get no new spawns = rate = 0. UNPATCHABLE.
    private final Map<Long, Integer> chunkSpawnAfterLanding = new ConcurrentHashMap<>();
    private final Map<Long, List<long[]>> chunkSpawnTimestamps = new ConcurrentHashMap<>(); // per-chunk spawn times
    private boolean landingSnapshotTaken = false;
    private long spawnTrackStartTime = 0;
    private boolean spawnRateAnalyzed = false;
    private int spawnRatePassCount = 0;
    private long lastSpawnRateAnalysis = 0;
    private static final long SPAWN_TRACK_MS = 30000; // 30s spawn rate window — more data
    private static final long SPAWN_RATE_RECHECK_MS = 8000; // reanalyze every 8s — faster
    private static final int MIN_NEW_SPAWNS = 3; // need 3+ new spawns to flag
    private static final double MIN_SPAWN_RATE = 0.15; // need clear spawn rate difference

    // ======= COMBO DETECTION =======
    // When density AND spawn rate both flag same area → instant high confidence
    private final Set<Long> densityHotChunks = ConcurrentHashMap.newKeySet();
    private final Set<Long> spawnRateHotChunks = ConcurrentHashMap.newKeySet();

    // Thresholds — STRICT: only flag real players, not random variation
    private static final int MIN_ENTITY_EXCESS = 5;        // need 5+ above average
    private static final double MIN_STDDEV_ABOVE = 2.5;    // need 2.5 stddev above mean
    private static final int MIN_ENTITIES_HOT_CHUNK = 6;   // need 6+ entities in chunk
    private static final int MIN_HOT_CHUNKS = 2;           // need 2+ hot chunks clustered
    private static final int MIN_ENTITIES_SINGLE_CHUNK = 8; // need 8+ for single-chunk flag
    private static final double MIN_RATIO_ABOVE_MEAN = 3.0; // need 3x above mean
    private static final double ANIMAL_WEIGHT = 1.5;

    // ======= ENTITY ID COUNTER (SECONDARY) =======
    private long entityIdCounter = 0;
    private int idDecreaseCount = 0;
    private boolean entityIdUsable = true;

    private double entityIdsPerSecond = 0;
    private boolean rateMeasured = false;
    private final List<long[]> rateHistory = new CopyOnWriteArrayList<>();
    private static final long RATE_MIN_WINDOW_MS = 45000;

    private final Map<Long, Long> chunkVisitCounter = new ConcurrentHashMap<>();

    // ======= CHUNK LOAD TIMING (NEW — UNPATCHABLE) =======
    // After RTP, server sends chunks. Already-loaded chunks (underground player)
    // arrive FASTER than chunks loaded from disk. Track timing to find anomalies.
    private final Map<Long, Long> chunkLoadTime = new ConcurrentHashMap<>(); // key → ms since RTP
    private long rtpTimestamp = 0;
    private boolean chunkTimingAnalyzed = false;
    private final Set<Long> chunkTimingHotChunks = ConcurrentHashMap.newKeySet();

    // ======= ENTITY AGE ANALYSIS (NEW — UNPATCHABLE) =======
    // Entities in long-loaded chunks have higher entity.tickCount on client
    // After landing, record tickCount per entity per chunk
    // Chunks with higher average tickCount = loaded longer = player below
    private final Map<Long, List<Integer>> chunkEntityAges = new ConcurrentHashMap<>();
    private boolean entityAgeAnalyzed = false;
    private final Set<Long> entityAgeHotChunks = ConcurrentHashMap.newKeySet();

    // ======= MOB CAP PRESSURE (NEW — UNPATCHABLE) =======
    // Underground player uses mob cap → FEWER surface mobs nearby
    // Look for "mob deserts" — areas with significantly fewer mobs than average
    // Near a "mob desert" + other signals = very strong player indicator
    private final Set<Long> mobDesertChunks = ConcurrentHashMap.newKeySet();

    // ======= ANIMAL ACCUMULATION (NEW — UNPATCHABLE) =======
    // Animals don't despawn. Chunk loaded for long time = animals accumulate
    // High animal count per chunk = loaded for extended period = player below
    private final Set<Long> animalHotChunks = ConcurrentHashMap.newKeySet();

    // ======= CHUNK PACKET ANALYSIS (METHOD #13 — UNPATCHABLE) =======
    // Intercept ClientboundLevelChunkWithLightPacket and measure byte sizes.
    // Chunks already loaded by underground player have DIFFERENT packet characteristics:
    // - Different data size (server already has it in memory vs loading from disk)
    // - Different block entity counts (player-modified chunks have more)
    // - Different arrival timing (memory vs disk I/O)
    // This is UNPATCHABLE because the server MUST send chunk data.
    private final Map<Long, int[]> chunkPacketData = new ConcurrentHashMap<>(); // key → [dataSize, blockEntities]
    private final Map<Long, Long> chunkPacketArrival = new ConcurrentHashMap<>(); // key → nanoTime of arrival
    private final Set<Long> chunkPacketHotChunks = ConcurrentHashMap.newKeySet();
    private boolean chunkPacketAnalyzed = false;

    // ======= BLOCK DESTRUCTION DETECTION (METHOD #14 — FROM SOBER CLIENT) =======
    // Mining crack animations sent by server when player mines a block.
    // If the block position is below y=0, there's a player mining underground.
    // INSTANT detection — no need to wait for statistical analysis.
    // Also catches sounds below y=0 (footsteps, mining, etc.)
    private final Map<Long, List<long[]>> blockDestructionEvents = new ConcurrentHashMap<>(); // chunk → [x, y, z, time, entityId]
    private final Map<Long, Integer> soundBelowZeroCount = new ConcurrentHashMap<>(); // chunk → count of sounds below y=0
    private final Set<Long> miningHotChunks = ConcurrentHashMap.newKeySet();
    private final Set<Long> soundHotChunks = ConcurrentHashMap.newKeySet();
    private int totalMiningCracks = 0;
    private int totalSoundsBelow = 0;

    // ======= MULTI-METHOD FUSION =======
    // ANY 2 different methods flagging same area = instant high confidence
    // Track which methods flagged which chunks
    private final Map<Long, Set<String>> chunkMethodHits = new ConcurrentHashMap<>();

    // ======= LANDING MODE =======
    private boolean landingMode = false;
    private long landingStartTime = 0;
    private static final long LANDING_COLLECT_MS = 5000; // 5 seconds (was 7) — faster start

    // ======= CLUE QUEUE + RECORDS =======
    private final ArrayDeque<EntityClue> clueQueue = new ArrayDeque<>();
    private static final long CLUE_DELAY_MS = 600;

    private final Set<Integer> seenEntityIds = ConcurrentHashMap.newKeySet();
    private static final int MAX_SEEN_ENTITIES = 200000;

    private final List<ScanRecord> scanRecords = new CopyOnWriteArrayList<>();
    private final List<FindRecord> finds = new CopyOnWriteArrayList<>();
    private static final int MIN_SIGNS_FOR_FIND = 3; // Need 3+ hot chunks to flag player
    private static final long FIND_MEMORY_MS = 300000;
    private static final int FORGET_DISTANCE_CHUNKS = 50;

    // ======= AUTO-RTP =======
    private boolean autoRtpEnabled = false;
    private int autoRtpCount = 0;
    private long lastAutoRtpTime = 0;
    private static final long AUTO_RTP_COOLDOWN_MS = 2000;

    // ======= RTP TIMER =======
    private long rtpStartTime = 0;

    // ======= PLAYER MOVEMENT DETECTION =======
    // Track entity changes between rescans — if hot zone SHIFTS = moving player
    // If hot zone stays same = AFK player or base
    private final Map<Long, Integer> prevScanCounts = new ConcurrentHashMap<>();
    private double lastHotZoneX = 0, lastHotZoneZ = 0;
    private int hotZoneShiftCount = 0; // how many times the hot zone moved
    private int entityChangeCount = 0; // entities appearing/disappearing between scans
    private boolean playerMoving = false;

    // ======= MULTI-RTP MEMORY =======
    // Remember flagged locations across RTPs — same area twice = almost certain player
    private static final List<long[]> rtpMemory = new CopyOnWriteArrayList<>(); // [x, z, time, confidence]
    private static final int MAX_RTP_MEMORY = 50;
    private static final long RTP_MEMORY_EXPIRE_MS = 600000; // 10 min memory
    private static final double RTP_MEMORY_MATCH_DIST = 256.0; // blocks
    private boolean rtpMemoryMatch = false;
    private int rtpMemoryMatchCount = 0;

    // ======= POSITION TRACKING =======
    private int lastPlayerChunkX = Integer.MIN_VALUE;
    private int lastPlayerChunkZ = Integer.MIN_VALUE;
    private BlockPos lastPos = null;
    private BlockPos lastPlayerRealPos = null; // actual player pos (not freecam)
    private long tickCount = 0;
    private int totalSigns = 0;

    // ======= CENTROID FOR HUD =======
    private double bypassCentroidX = 0;
    private double bypassCentroidZ = 0;
    private double bypassSpreadRadius = 999;
    private int bypassConfidence = 0;
    private int smoothedConfidence = 0;
    private boolean centroidLocked = false;
    private double lockedCentroidX = 0;
    private double lockedCentroidZ = 0;

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
    private static int keyX(long key) { return (int) (key >> 32); }
    private static int keyZ(long key) { return (int) key; }

    public static BaseFinder getInstance() { return INSTANCE; }
    public void init() {}

    // ==========================================
    // FREECAM/CAMERA POSITION — scans around camera, not player
    // Works with ghost freecam mods (Specter, etc.)
    // When freecam is active, camera entity != player
    // ==========================================

    /**
     * Get the position to scan around.
     * If a freecam/spectator camera is active, uses camera position.
     * Otherwise uses player position.
     * This makes the mod work WITH ghost freecam — scanning underground chunks.
     */
    private BlockPos getScanPosition(Minecraft mc) {
        if (mc.player == null) return BlockPos.ZERO;
        try {
            // Check camera entity via reflection (field name varies by MC version)
            try {
                var field = mc.getClass().getDeclaredField("cameraEntity");
                field.setAccessible(true);
                Entity camEntity = (Entity) field.get(mc);
                if (camEntity != null && camEntity != mc.player) {
                    return camEntity.blockPosition();
                }
            } catch (Exception ignored) {}

            // Check gameRenderer camera — works with most freecam mods
            if (mc.gameRenderer != null) {
                var camera = mc.gameRenderer.mainCamera();
                if (camera != null) {
                    var camPos = camera.position();
                    BlockPos camBlock = new BlockPos((int) camPos.x, (int) camPos.y, (int) camPos.z);
                    // If camera is far from player (>16 blocks), it's freecam
                    double dist = Math.sqrt(mc.player.blockPosition().distSqr(camBlock));
                    if (dist > 16.0) {
                        return camBlock;
                    }
                }
            }
        } catch (Exception ignored) {}
        return mc.player.blockPosition();
    }

    private double getScanX(Minecraft mc) {
        BlockPos p = getScanPosition(mc);
        return p.getX();
    }

    private double getScanZ(Minecraft mc) {
        BlockPos p = getScanPosition(mc);
        return p.getZ();
    }

    public boolean isFreecamActive() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return false;
        BlockPos scan = getScanPosition(mc);
        BlockPos player = mc.player.blockPosition();
        return Math.sqrt(scan.distSqr(player)) > 16.0;
    }

    // ==========================================
    // CHUNK LOAD EVENT — from ClientChunkEvents
    // ==========================================

    public void onChunkLoaded(int cx, int cz) {
        if (rtpTimestamp == 0) return;
        long elapsed = System.currentTimeMillis() - rtpTimestamp;
        long key = chunkKey(cx, cz);
        chunkLoadTime.putIfAbsent(key, elapsed);
    }

    // ==========================================
    // CHUNK PACKET EVENT — from ClientPacketListenerMixin
    // Receives raw packet data BEFORE processing
    // ==========================================

    public void onChunkPacketReceived(int cx, int cz, int dataSize, int blockEntityCount, long arrivalNano) {
        long key = chunkKey(cx, cz);
        chunkPacketData.put(key, new int[]{dataSize, blockEntityCount});
        chunkPacketArrival.put(key, arrivalNano);
    }

    // ==========================================
    // BLOCK DESTRUCTION EVENT — from ClientPacketListenerMixin
    // Mining cracks below y=0 = player mining underground
    // ==========================================

    public void onBlockDestruction(int blockX, int blockY, int blockZ, int entityId, int progress) {
        if (blockY >= 50) return; // Only care about below y=50 (underground/deep)
        if (progress < 0) return; // -1 = cancel, ignore

        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        long key = chunkKey(cx, cz);
        long now = System.currentTimeMillis();

        totalMiningCracks++;
        blockDestructionEvents.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>())
            .add(new long[]{blockX, blockY, blockZ, now, entityId});
        miningHotChunks.add(key);
        trackMethodHit(key, "mining");

        // INSTANT detection — mining below y=0 is a guaranteed player signal
        ScanRecord record = new ScanRecord(
            entityId, "mining@y" + blockY, blockX, blockY, blockZ,
            cx, cz, 1000, 1000.0, true, now
        );
        scanRecords.add(record);
        totalSigns += 5; // Mining cracks = very strong signal, count as 5 signs
        updateFinds(record);

        // Force state to detected immediately
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && bypassState == BypassState.SCANNING) {
            bypassState = BypassState.BYPASS_DETECTED;
            bypassCentroidX = blockX;
            bypassCentroidZ = blockZ;
            bypassConfidence = 95;
            smoothedConfidence = 95;
            mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                "\u00a7a[Bypass] \u00a7c\u26cf MINING DETECTED below y50! Player at " + blockX + " " + blockY + " " + blockZ));
            try { mc.player.playSound(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(), 1.0F, 2.5F); } catch (Exception ignored) {}
        }
    }

    // ==========================================
    // SOUND EVENT — from ClientPacketListenerMixin
    // Sounds below y=0 can leak player activity
    // ==========================================

    public void onSoundBelowY50(double soundX, double soundY, double soundZ) {
        int cx = ((int) soundX) >> 4;
        int cz = ((int) soundZ) >> 4;
        long key = chunkKey(cx, cz);

        totalSoundsBelow++;
        soundBelowZeroCount.merge(key, 1, Integer::sum);

        // After 3+ sounds in same chunk below y50 = strong player signal
        int count = soundBelowZeroCount.getOrDefault(key, 0);
        if (count >= 3 && !soundHotChunks.contains(key)) {
            soundHotChunks.add(key);
            trackMethodHit(key, "sound");

            ScanRecord record = new ScanRecord(
                0, "sound@y" + (int)soundY, soundX, soundY, soundZ,
                cx, cz, count, count, true, System.currentTimeMillis()
            );
            scanRecords.add(record);
            totalSigns += 3;
            updateFinds(record);

            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "\u00a7a[Bypass] \u00a7e\u266b Sounds below y50! " + count + " at chunk " + cx + "," + cz));
            }
        }
    }

    // ==========================================
    // ENTITY EVENT — from ClientLevel.addEntity()
    // ==========================================

    public void onEntityAdded(Entity entity) {
        if (entity == null) return;
        if (!isValidEntityType(entity)) return;

        int entityId = entity.getId();
        if (entityId <= 0 || entityId >= 1_500_000_000) return;

        if (seenEntityIds.size() >= MAX_SEEN_ENTITIES) seenEntityIds.clear();
        if (!seenEntityIds.add(entityId)) return;

        long now = System.currentTimeMillis();
        double x = entity.getX();
        double z = entity.getZ();
        int chunkX = ((int) x) >> 4;
        int chunkZ = ((int) z) >> 4;
        boolean isHostile = entity instanceof Monster;
        boolean isAnimal = entity instanceof Animal;

        // === PRIMARY: count per chunk ===
        long cKey = chunkKey(chunkX, chunkZ);
        chunkEntityCount.merge(cKey, 1, Integer::sum);
        if (isAnimal) chunkAnimalCount.merge(cKey, 1, Integer::sum);

        // === ENTITY AGE: record tickCount for age analysis ===
        chunkEntityAges.computeIfAbsent(cKey, k -> new CopyOnWriteArrayList<>())
            .add(entity.tickCount);

        // === SPAWN RATE: track NEW entities after landing snapshot ===
        if (landingSnapshotTaken) {
            chunkSpawnAfterLanding.merge(cKey, 1, Integer::sum);
            // Record spawn timestamp for rate calculation
            chunkSpawnTimestamps.computeIfAbsent(cKey, k -> new CopyOnWriteArrayList<>())
                .add(new long[]{now, entityId});
        }

        // === SECONDARY: entity ID counter ===
        if (entityIdUsable) {
            if (entityId > entityIdCounter) {
                entityIdCounter = entityId;
                rateHistory.add(new long[]{now, entityId});
                rateHistory.removeIf(r -> now - r[0] > 120000);
            } else if (entityId < entityIdCounter - 100000 && entityIdCounter > 1000) {
                idDecreaseCount++;
                if (idDecreaseCount > 20) entityIdUsable = false;
            }
        }

        Minecraft mc = Minecraft.getInstance();
        double distance = 0;
        if (mc.player != null) {
            // Use camera/freecam position for distance calc
            BlockPos scanPos = getScanPosition(mc);
            double dx = x - scanPos.getX();
            double dz = z - scanPos.getZ();
            distance = Math.sqrt(dx * dx + dz * dz);
        }

        EntityClue clue = new EntityClue(
            entity, entityId, entity.getType().toString(), x, entity.getY(), z,
            chunkX, chunkZ, distance, now, isHostile, isAnimal
        );

        if (!landingMode && entityIdUsable) {
            synchronized (clueQueue) { clueQueue.addLast(clue); }
        }
    }

    private boolean isValidEntityType(Entity entity) {
        if (entity instanceof Player) return false;
        if (entity instanceof ArmorStand) return false;
        if (entity instanceof LivingEntity) return true;
        if (entity instanceof HangingEntity) return true;
        String cn = entity.getClass().getSimpleName();
        if (cn.contains("Boat") || cn.contains("Minecart") || cn.contains("Raft")) return true;
        if (entity instanceof EndCrystal) return true;
        return false;
    }

    // ==========================================
    // DENSITY ANALYSIS (UNPATCHABLE CORE)
    // ==========================================

    private void analyzeDensity() {
        if (chunkEntityCount.isEmpty()) {
            densityAnalyzed = true;
            return;
        }

        // Weighted count: animals count 1.5x (they don't despawn = stronger signal)
        Map<Long, Double> weighted = new HashMap<>();
        for (Map.Entry<Long, Integer> e : chunkEntityCount.entrySet()) {
            int total = e.getValue();
            int animals = chunkAnimalCount.getOrDefault(e.getKey(), 0);
            weighted.put(e.getKey(), (total - animals) + animals * ANIMAL_WEIGHT);
        }

        // Mean
        double sum = 0;
        for (double v : weighted.values()) sum += v;
        densityMean = sum / weighted.size();

        // Std dev
        double varSum = 0;
        for (double v : weighted.values()) varSum += (v - densityMean) * (v - densityMean);
        densityStdDev = Math.sqrt(varSum / weighted.size());

        // Find HOT chunks (statistical outliers)
        List<long[]> hotChunks = new ArrayList<>();
        for (Map.Entry<Long, Double> e : weighted.entrySet()) {
            double w = e.getValue();
            int raw = chunkEntityCount.getOrDefault(e.getKey(), 0);

            boolean excessOk = w >= densityMean + MIN_ENTITY_EXCESS;
            boolean stddevOk = densityStdDev > 0.5 && w >= densityMean + MIN_STDDEV_ABOVE * densityStdDev;
            boolean ratioOk = densityMean > 0.5 && w >= densityMean * MIN_RATIO_ABOVE_MEAN; // 2x average
            boolean minOk = raw >= MIN_ENTITIES_HOT_CHUNK;

            if ((excessOk && stddevOk && minOk) || (ratioOk && minOk)) {
                hotChunks.add(new long[]{keyX(e.getKey()), keyZ(e.getKey()), raw});
                densityHotChunks.add(e.getKey());
                trackMethodHit(e.getKey(), "density");
            }
        }

        // Cluster hot chunks (within 3 chunks of each other)
        List<List<long[]>> clusters = findClusters(hotChunks, 3);

        for (List<long[]> cluster : clusters) {
            if (cluster.size() < MIN_HOT_CHUNKS) continue;
            // Single hot chunk needs higher entity count to avoid false flags
            if (cluster.size() == 1 && cluster.getFirst()[2] < MIN_ENTITIES_SINGLE_CHUNK) continue;

            // REAL detection!
            for (long[] hc : cluster) {
                int cx = (int) hc[0];
                int cz = (int) hc[1];
                int count = (int) hc[2];
                double excess = count - densityMean;

                ScanRecord record = new ScanRecord(
                    0, "density", cx * 16 + 8, 64, cz * 16 + 8,
                    cx, cz, (long) excess, excess, true, System.currentTimeMillis()
                );
                scanRecords.add(record);
                totalSigns++;
                updateFinds(record);
            }
        }
        densityAnalyzed = true;
    }

    // ==========================================
    // SPAWN RATE ANALYSIS (BETTER THAN SPECTER)
    // Chunks being ticked by underground player spawn
    // new mobs over time — unpatchable signal
    // ==========================================

    private void analyzeSpawnRate() {
        if (chunkSpawnAfterLanding.isEmpty()) return;

        long elapsed = System.currentTimeMillis() - spawnTrackStartTime;
        double elapsedSec = elapsed / 1000.0;
        if (elapsedSec < 1.0) return;

        // Calculate spawn RATE per chunk (spawns/second)
        Map<Long, Double> chunkRates = new HashMap<>();
        for (Map.Entry<Long, Integer> e : chunkSpawnAfterLanding.entrySet()) {
            chunkRates.put(e.getKey(), e.getValue() / elapsedSec);
        }

        // Also check timestamp-based rate for chunks with enough data
        for (Map.Entry<Long, List<long[]>> e : chunkSpawnTimestamps.entrySet()) {
            List<long[]> stamps = e.getValue();
            if (stamps.size() >= 2) {
                long window = stamps.getLast()[0] - stamps.getFirst()[0];
                if (window > 2000) { // at least 2 seconds of data
                    double rate = (stamps.size() - 1) / (window / 1000.0);
                    // Use higher of count-based and timestamp-based rate
                    Double existing = chunkRates.get(e.getKey());
                    if (existing != null) chunkRates.put(e.getKey(), Math.max(existing, rate));
                }
            }
        }

        // Find chunks with significantly more spawns
        double sum = 0;
        int count = 0;
        for (double v : chunkRates.values()) { sum += v; count++; }
        double meanRate = count > 0 ? sum / count : 0;

        spawnRateHotChunks.clear();
        List<long[]> hotSpawnChunks = new ArrayList<>();
        for (Map.Entry<Long, Double> e : chunkRates.entrySet()) {
            double rate = e.getValue();
            int rawCount = chunkSpawnAfterLanding.getOrDefault(e.getKey(), 0);

            // THREE ways to flag:
            // 1. Minimum rate threshold (active chunk spawns ~1 mob/12s)
            boolean rateOk = rate >= MIN_SPAWN_RATE;
            // 2. Minimum raw count
            boolean countOk = rawCount >= MIN_NEW_SPAWNS;
            // 3. Significantly above average rate
            boolean ratioOk = meanRate > 0.01 && rate >= meanRate * 2.0;

            if (countOk && (rateOk || ratioOk)) {
                hotSpawnChunks.add(new long[]{keyX(e.getKey()), keyZ(e.getKey()), rawCount});
                spawnRateHotChunks.add(e.getKey());
                trackMethodHit(e.getKey(), "spawnrate");
            }
        }

        // Cluster hot spawn chunks
        List<List<long[]>> clusters = findClusters(hotSpawnChunks, 3);
        for (List<long[]> cluster : clusters) {
            if (cluster.isEmpty()) continue;

            for (long[] hc : cluster) {
                int cx2 = (int) hc[0];
                int cz2 = (int) hc[1];
                int spawns = (int) hc[2];

                ScanRecord record = new ScanRecord(
                    0, "spawnrate", cx2 * 16 + 8, 64, cz2 * 16 + 8,
                    cx2, cz2, (long) spawns, spawns, true, System.currentTimeMillis()
                );
                scanRecords.add(record);
                totalSigns++;
                updateFinds(record);
            }
        }
    }

    // COMBO: density + spawn rate flag same area → very high confidence
    private void checkComboDetection() {
        if (densityHotChunks.isEmpty() || spawnRateHotChunks.isEmpty()) return;

        for (Long dKey : densityHotChunks) {
            int dcx = keyX(dKey);
            int dcz = keyZ(dKey);
            // Check if spawn rate also flagged within 3 chunks
            for (Long sKey : spawnRateHotChunks) {
                int scx = keyX(sKey);
                int scz = keyZ(sKey);
                if (Math.abs(dcx - scx) <= 3 && Math.abs(dcz - scz) <= 3) {
                    // COMBO HIT — both methods agree = very strong signal
                    int midX = (dcx + scx) / 2;
                    int midZ = (dcz + scz) / 2;
                    ScanRecord combo = new ScanRecord(
                        0, "combo", midX * 16 + 8, 64, midZ * 16 + 8,
                        midX, midZ, 100, 100.0, true, System.currentTimeMillis()
                    );
                    scanRecords.add(combo);
                    totalSigns += 3; // combo counts as 3 signs for fast pinpoint
                    updateFinds(combo);
                    return; // one combo is enough
                }
            }
        }
    }

    // ==========================================
    // CHUNK LOAD TIMING ANALYSIS (UNPATCHABLE)
    // Chunks already loaded by underground player arrive
    // FASTER after RTP than chunks loaded from disk.
    // ==========================================

    private void analyzeChunkTiming() {
        if (chunkLoadTime.size() < 20) { chunkTimingAnalyzed = true; return; }

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) { chunkTimingAnalyzed = true; return; }
        BlockPos scanPos = getScanPosition(mc);
        int pcx = scanPos.getX() >> 4;
        int pcz = scanPos.getZ() >> 4;

        // Group chunks by distance ring (Chebyshev distance from landing)
        Map<Integer, List<Long>> ringChunks = new HashMap<>();
        for (Map.Entry<Long, Long> e : chunkLoadTime.entrySet()) {
            int cx = keyX(e.getKey());
            int cz = keyZ(e.getKey());
            int dist = Math.max(Math.abs(cx - pcx), Math.abs(cz - pcz));
            ringChunks.computeIfAbsent(dist, k -> new ArrayList<>()).add(e.getKey());
        }

        // For each distance ring, find chunks that loaded MUCH faster
        // Same-distance chunks should load at similar times.
        // If some load 50%+ faster → they were already in server memory = player below
        chunkTimingHotChunks.clear();
        for (Map.Entry<Integer, List<Long>> ring : ringChunks.entrySet()) {
            List<Long> chunks = ring.getValue();
            if (chunks.size() < 3) continue; // need at least 3 to compare

            // Calculate median load time for this ring
            List<Long> times = new ArrayList<>();
            for (Long key : chunks) times.add(chunkLoadTime.get(key));
            times.sort(Long::compare);
            long median = times.get(times.size() / 2);

            if (median < 50) continue; // too fast to distinguish

            // Find chunks loading in <50% of median time (way faster) — was 40%
            for (Long key : chunks) {
                long loadTime = chunkLoadTime.get(key);
                if (loadTime < median * 0.5 && (median - loadTime) > 20) {
                    chunkTimingHotChunks.add(key);
                    trackMethodHit(key, "chunktiming");
                }
            }
        }

        // Cluster fast-loading chunks
        if (chunkTimingHotChunks.size() >= 2) {
            List<long[]> fastList = new ArrayList<>();
            for (Long key : chunkTimingHotChunks) {
                fastList.add(new long[]{keyX(key), keyZ(key), chunkLoadTime.get(key)});
            }
            List<List<long[]>> clusters = findClusters(fastList, 4);
            for (List<long[]> cluster : clusters) {
                if (cluster.size() >= 2) { // was 3 — lowered for faster detection
                    for (long[] hc : cluster) {
                        ScanRecord record = new ScanRecord(
                            0, "chunktiming", (int) hc[0] * 16 + 8, 64, (int) hc[1] * 16 + 8,
                            (int) hc[0], (int) hc[1], hc[2], hc[2] / 1000.0, true,
                            System.currentTimeMillis()
                        );
                        scanRecords.add(record);
                        totalSigns++;
                        updateFinds(record);
                    }
                }
            }
        }
        chunkTimingAnalyzed = true;
    }

    // ==========================================
    // ENTITY AGE ANALYSIS (UNPATCHABLE)
    // Entities in chunks loaded for a long time have
    // different distribution than fresh chunks.
    // High average entity age = chunk loaded long = player below.
    // ==========================================

    private void analyzeEntityAge() {
        if (chunkEntityAges.size() < 5) { entityAgeAnalyzed = true; return; }

        // Calculate average entity tickCount per chunk
        Map<Long, Double> chunkAvgAge = new HashMap<>();
        for (Map.Entry<Long, List<Integer>> e : chunkEntityAges.entrySet()) {
            List<Integer> ages = e.getValue();
            if (ages.isEmpty()) continue;
            double sum = 0;
            for (int a : ages) sum += a;
            chunkAvgAge.put(e.getKey(), sum / ages.size());
        }

        if (chunkAvgAge.size() < 5) { entityAgeAnalyzed = true; return; }

        // Overall mean and stddev of average ages
        double totalSum = 0;
        for (double v : chunkAvgAge.values()) totalSum += v;
        double mean = totalSum / chunkAvgAge.size();

        double varSum = 0;
        for (double v : chunkAvgAge.values()) varSum += (v - mean) * (v - mean);
        double stddev = Math.sqrt(varSum / chunkAvgAge.size());

        // Find chunks with significantly higher average entity age
        // These chunks have been loaded longer = underground player
        entityAgeHotChunks.clear();
        List<long[]> hotAgeChunks = new ArrayList<>();
        for (Map.Entry<Long, Double> e : chunkAvgAge.entrySet()) {
            double avg = e.getValue();
            boolean stddevOk = stddev > 10 && avg >= mean + 1.5 * stddev;
            boolean ratioOk = mean > 10 && avg >= mean * 2.0;
            boolean minAge = avg > 200; // at least 10 seconds old on client

            if ((stddevOk || ratioOk) && minAge) {
                int cx = keyX(e.getKey());
                int cz = keyZ(e.getKey());
                hotAgeChunks.add(new long[]{cx, cz, (long) avg});
                entityAgeHotChunks.add(e.getKey());
                trackMethodHit(e.getKey(), "entityage");
            }
        }

        // Cluster
        List<List<long[]>> clusters = findClusters(hotAgeChunks, 3);
        for (List<long[]> cluster : clusters) {
            if (cluster.isEmpty()) continue;
            for (long[] hc : cluster) {
                ScanRecord record = new ScanRecord(
                    0, "entityage", (int) hc[0] * 16 + 8, 64, (int) hc[1] * 16 + 8,
                    (int) hc[0], (int) hc[1], hc[2], hc[2] / 20.0, true,
                    System.currentTimeMillis()
                );
                scanRecords.add(record);
                totalSigns++;
                updateFinds(record);
            }
        }
        entityAgeAnalyzed = true;
    }

    // ==========================================
    // MOB CAP PRESSURE ANALYSIS (UNPATCHABLE)
    // Underground player spawns mobs → server mob cap fills
    // → surface has FEWER mobs near that area
    // "Mob desert" adjacent to mob-rich area = player between them
    // ==========================================

    private void analyzeMobCapPressure() {
        if (chunkEntityCount.size() < 10) return;

        // Calculate mean mob count
        double sum = 0;
        int count = 0;
        for (int v : chunkEntityCount.values()) { sum += v; count++; }
        double mean = sum / count;
        if (mean < 1.0) return; // not enough data

        // Find "mob desert" chunks — significantly FEWER than average
        mobDesertChunks.clear();
        List<Long> deserts = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : chunkEntityCount.entrySet()) {
            if (e.getValue() <= Math.max(0, mean * 0.3)) { // less than 30% of avg
                deserts.add(e.getKey());
                mobDesertChunks.add(e.getKey());
            }
        }

        // Find mob deserts that are ADJACENT to high-density chunks
        // This pattern = mob cap pressure from underground player
        for (Long desert : deserts) {
            int dcx = keyX(desert);
            int dcz = keyZ(desert);

            boolean adjacentToHot = false;
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    long neighbor = chunkKey(dcx + dx, dcz + dz);
                    if (densityHotChunks.contains(neighbor) || spawnRateHotChunks.contains(neighbor)) {
                        adjacentToHot = true;
                        break;
                    }
                }
                if (adjacentToHot) break;
            }

            if (adjacentToHot) {
                // Mob desert next to hot zone = mob cap pressure = player
                ScanRecord record = new ScanRecord(
                    0, "mobcap", dcx * 16 + 8, 64, dcz * 16 + 8,
                    dcx, dcz, 0, 0, true, System.currentTimeMillis()
                );
                scanRecords.add(record);
                totalSigns++;
                updateFinds(record);
                trackMethodHit(desert, "mobcap");
            }
        }
    }

    // ==========================================
    // ANIMAL ACCUMULATION ANALYSIS (UNPATCHABLE)
    // Animals don't despawn. Long-loaded chunks accumulate them.
    // High animal count = chunk loaded for extended time = player below.
    // ==========================================

    private void analyzeAnimalAccumulation() {
        if (chunkAnimalCount.size() < 5) return;

        // Calculate mean animal count
        double sum = 0;
        int count = 0;
        for (int v : chunkAnimalCount.values()) { sum += v; count++; }
        double mean = sum / count;
        if (mean < 0.5) return;

        // Stddev
        double varSum = 0;
        for (int v : chunkAnimalCount.values()) varSum += (v - mean) * (v - mean);
        double stddev = Math.sqrt(varSum / count);

        // Find chunks with anomalously high animal count
        animalHotChunks.clear();
        List<long[]> hotAnimals = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : chunkAnimalCount.entrySet()) {
            int animals = e.getValue();
            boolean stddevOk = stddev > 0.3 && animals >= mean + 1.5 * stddev;
            boolean ratioOk = mean > 0.3 && animals >= mean * 2.5;
            boolean minOk = animals >= 3; // at least 3 animals

            if ((stddevOk || ratioOk) && minOk) {
                int cx = keyX(e.getKey());
                int cz = keyZ(e.getKey());
                hotAnimals.add(new long[]{cx, cz, animals});
                animalHotChunks.add(e.getKey());
                trackMethodHit(e.getKey(), "animals");
            }
        }

        // Cluster
        List<List<long[]>> clusters = findClusters(hotAnimals, 3);
        for (List<long[]> cluster : clusters) {
            if (cluster.isEmpty()) continue;
            for (long[] hc : cluster) {
                ScanRecord record = new ScanRecord(
                    0, "animals", (int) hc[0] * 16 + 8, 64, (int) hc[1] * 16 + 8,
                    (int) hc[0], (int) hc[1], hc[2], hc[2], true, System.currentTimeMillis()
                );
                scanRecords.add(record);
                totalSigns++;
                updateFinds(record);
            }
        }
    }

    // ==========================================
    // CHUNK PACKET ANALYSIS (METHOD #13 — UNPATCHABLE)
    // Compare chunk packet sizes at same distance from player.
    // Chunks already loaded by underground player have different
    // data characteristics than fresh disk-loaded chunks.
    //
    // THREE sub-signals:
    // A) Packet Size Anomaly — significantly smaller/larger than peers at same distance
    // B) Block Entity Anomaly — more block entities = player-modified underground
    // C) Arrival Timing — chunks in server memory arrive faster (nanosecond precision)
    // ==========================================

    private void analyzeChunkPackets() {
        if (chunkPacketData.size() < 15) { chunkPacketAnalyzed = true; return; }

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) { chunkPacketAnalyzed = true; return; }
        BlockPos scanPos = getScanPosition(mc);
        int pcx = scanPos.getX() >> 4;
        int pcz = scanPos.getZ() >> 4;

        // === SUB-SIGNAL A: Packet Size Anomaly ===
        // Group by distance ring (Chebyshev) from player
        Map<Integer, List<Long>> ringChunks = new HashMap<>();
        for (Long key : chunkPacketData.keySet()) {
            int cx = keyX(key);
            int cz = keyZ(key);
            int dist = Math.max(Math.abs(cx - pcx), Math.abs(cz - pcz));
            ringChunks.computeIfAbsent(dist, k -> new ArrayList<>()).add(key);
        }

        chunkPacketHotChunks.clear();

        // Only run size analysis if we successfully extracted packet sizes
        boolean hasSizeData = false;
        for (int[] data : chunkPacketData.values()) {
            if (data[0] > 0) { hasSizeData = true; break; }
        }

        if (hasSizeData) {
            for (Map.Entry<Integer, List<Long>> ring : ringChunks.entrySet()) {
                List<Long> chunks = ring.getValue();
                if (chunks.size() < 4) continue;

                // Calculate median packet size for this distance ring
                List<Integer> sizes = new ArrayList<>();
                for (Long key : chunks) {
                    int[] data = chunkPacketData.get(key);
                    if (data != null && data[0] > 0) sizes.add(data[0]);
                }
                if (sizes.size() < 4) continue;
                sizes.sort(Integer::compare);
                int median = sizes.get(sizes.size() / 2);
                if (median < 100) continue;

                // MAD (median absolute deviation) for robust outlier detection
                List<Integer> deviations = new ArrayList<>();
                for (int s : sizes) deviations.add(Math.abs(s - median));
                deviations.sort(Integer::compare);
                int mad = Math.max(1, deviations.get(deviations.size() / 2));

                // Find outliers — modified Z-score > 3.5
                for (Long key : chunks) {
                    int[] data = chunkPacketData.get(key);
                    if (data == null || data[0] <= 0) continue;
                    int packetSize = data[0];
                    double modifiedZ = Math.abs(packetSize - median) / (double) mad;

                    if (modifiedZ > 3.5 && Math.abs(packetSize - median) > median * 0.15) {
                        chunkPacketHotChunks.add(key);
                        trackMethodHit(key, "packetsize");
                    }
                }
            }
        }

        // === SUB-SIGNAL B: Block Entity Anomaly ===
        // Calculate mean block entity count across all chunks
        double beMean = 0;
        int beCount = 0;
        for (int[] data : chunkPacketData.values()) {
            beMean += data[1]; // block entity count
            beCount++;
        }
        if (beCount > 0) beMean /= beCount;

        // Stddev of block entities
        double beVar = 0;
        for (int[] data : chunkPacketData.values()) {
            beVar += (data[1] - beMean) * (data[1] - beMean);
        }
        double beStddev = beCount > 0 ? Math.sqrt(beVar / beCount) : 0;

        // Find chunks with anomalously high block entity counts
        for (Map.Entry<Long, int[]> e : chunkPacketData.entrySet()) {
            int be = e.getValue()[1];
            if (be >= 3 && beStddev > 0.3 && be >= beMean + 2.0 * beStddev) {
                chunkPacketHotChunks.add(e.getKey());
                trackMethodHit(e.getKey(), "blockentity");
            }
        }

        // === SUB-SIGNAL C: Arrival Timing Anomaly ===
        // Chunks in server memory (loaded by underground player) arrive FASTER
        // than chunks loaded from disk (I/O delay). Nanosecond precision.
        if (chunkPacketArrival.size() >= 15) {
            // Group by distance ring and find timing outliers
            for (Map.Entry<Integer, List<Long>> ring : ringChunks.entrySet()) {
                List<Long> chunks = ring.getValue();
                if (chunks.size() < 4) continue;

                // Get arrival times
                List<Long> arrivals = new ArrayList<>();
                Map<Long, Long> chunkArrivalMap = new HashMap<>();
                for (Long key : chunks) {
                    Long arr = chunkPacketArrival.get(key);
                    if (arr != null) {
                        arrivals.add(arr);
                        chunkArrivalMap.put(key, arr);
                    }
                }
                if (arrivals.size() < 4) continue;

                // Sort to find timing baseline
                arrivals.sort(Long::compare);
                // Use the earliest arrival as reference — later arrivals are "slow" (disk I/O)
                long fastest = arrivals.getFirst();
                long slowest = arrivals.getLast();
                long range = slowest - fastest;

                if (range < 1_000_000) continue; // less than 1ms difference = not meaningful

                // Find clusters of fast-arriving chunks (they arrived early = in server memory)
                // Chunks that arrive within the fastest 25% of the range
                long fastThreshold = fastest + range / 4;
                List<Long> fastChunks = new ArrayList<>();
                for (Map.Entry<Long, Long> ca : chunkArrivalMap.entrySet()) {
                    if (ca.getValue() <= fastThreshold) {
                        fastChunks.add(ca.getKey());
                    }
                }

                // If a cluster of 2+ fast chunks forms away from player center = player below
                if (fastChunks.size() >= 2 && fastChunks.size() <= chunks.size() / 2) {
                    // Check if fast chunks form a spatial cluster
                    List<long[]> fastPoints = new ArrayList<>();
                    for (Long key : fastChunks) {
                        fastPoints.add(new long[]{keyX(key), keyZ(key), 0});
                    }
                    List<List<long[]>> clusters = findClusters(fastPoints, 3);
                    for (List<long[]> cluster : clusters) {
                        if (cluster.size() >= 2) {
                            for (long[] pt : cluster) {
                                long key = chunkKey((int) pt[0], (int) pt[1]);
                                chunkPacketHotChunks.add(key);
                                trackMethodHit(key, "packettiming");
                            }
                        }
                    }
                }
            }
        }

        // Create scan records for detected chunks
        if (!chunkPacketHotChunks.isEmpty()) {
            List<long[]> hotList = new ArrayList<>();
            for (Long key : chunkPacketHotChunks) {
                int[] data = chunkPacketData.getOrDefault(key, new int[]{0, 0});
                hotList.add(new long[]{keyX(key), keyZ(key), data[0]});
            }
            List<List<long[]>> clusters = findClusters(hotList, 4);
            for (List<long[]> cluster : clusters) {
                if (cluster.size() >= 2) { // need at least 2 anomalous chunks to flag
                    for (long[] hc : cluster) {
                        ScanRecord record = new ScanRecord(
                            0, "chunkpacket", (int) hc[0] * 16 + 8, 64, (int) hc[1] * 16 + 8,
                            (int) hc[0], (int) hc[1], hc[2], hc[2] / 1000.0, true,
                            System.currentTimeMillis()
                        );
                        scanRecords.add(record);
                        totalSigns++;
                        updateFinds(record);
                    }
                }
            }
        }
        chunkPacketAnalyzed = true;
    }

    // ==========================================
    // MULTI-METHOD FUSION
    // Any 2+ different methods flagging same area = instant detection
    // ==========================================

    private void trackMethodHit(long chunkKey, String method) {
        chunkMethodHits.computeIfAbsent(chunkKey, k -> ConcurrentHashMap.newKeySet()).add(method);
    }

    private void checkMultiMethodFusion() {
        // Check if any chunk area has 2+ different methods
        Map<Long, Set<String>> areaHits = new HashMap<>();

        // Collect all method hits per 3x3 chunk area
        for (Map.Entry<Long, Set<String>> e : chunkMethodHits.entrySet()) {
            int cx = keyX(e.getKey());
            int cz = keyZ(e.getKey());
            // Normalize to 3-chunk grid
            long areaKey = chunkKey(cx / 3 * 3, cz / 3 * 3);
            areaHits.computeIfAbsent(areaKey, k -> new HashSet<>()).addAll(e.getValue());
        }

        // Any area with 2+ methods = strong signal
        for (Map.Entry<Long, Set<String>> e : areaHits.entrySet()) {
            if (e.getValue().size() >= 2) {
                int cx = keyX(e.getKey());
                int cz = keyZ(e.getKey());

                // Check if we already have a find here
                boolean exists = false;
                for (FindRecord f : finds) {
                    if (Math.abs(f.centerChunkX - cx) <= 5 && Math.abs(f.centerChunkZ - cz) <= 5) {
                        // Boost existing find
                        f.signCount += e.getValue().size();
                        exists = true;
                        break;
                    }
                }

                if (!exists) {
                    ScanRecord record = new ScanRecord(
                        0, "fusion:" + String.join("+", e.getValue()),
                        cx * 16 + 8, 64, cz * 16 + 8,
                        cx, cz, e.getValue().size(), e.getValue().size() * 10.0,
                        true, System.currentTimeMillis()
                    );
                    scanRecords.add(record);
                    totalSigns += e.getValue().size();
                    updateFinds(record);
                }
            }
        }
    }

    // ==========================================
    // PLAYER MOVEMENT DETECTION
    // ==========================================

    private void detectEntityChanges() {
        if (prevScanCounts.isEmpty()) return;
        int changes = 0;
        // Check chunks that had entities before — did count change?
        for (Map.Entry<Long, Integer> e : prevScanCounts.entrySet()) {
            int prev = e.getValue();
            int now = chunkEntityCount.getOrDefault(e.getKey(), 0);
            changes += Math.abs(now - prev);
        }
        // Check new chunks
        for (Map.Entry<Long, Integer> e : chunkEntityCount.entrySet()) {
            if (!prevScanCounts.containsKey(e.getKey())) {
                changes += e.getValue();
            }
        }
        entityChangeCount = changes;
    }

    private void detectHotZoneShift() {
        if (densityHotChunks.isEmpty()) return;
        // Calculate current hot zone center
        double sumX = 0, sumZ = 0;
        int count = 0;
        for (Long key : densityHotChunks) {
            sumX += keyX(key) * 16 + 8;
            sumZ += keyZ(key) * 16 + 8;
            count++;
        }
        if (count == 0) return;
        double newX = sumX / count;
        double newZ = sumZ / count;

        if (lastHotZoneX != 0 || lastHotZoneZ != 0) {
            double shift = Math.sqrt(Math.pow(newX - lastHotZoneX, 2) + Math.pow(newZ - lastHotZoneZ, 2));
            if (shift > 16) { // hot zone moved more than 1 chunk = player moving
                hotZoneShiftCount++;
                playerMoving = true;
            }
        }
        lastHotZoneX = newX;
        lastHotZoneZ = newZ;
    }

    // ==========================================
    // MULTI-RTP MEMORY
    // ==========================================

    private void checkRtpMemory(double x, double z, int confidence) {
        long now = System.currentTimeMillis();
        // Clean expired entries
        rtpMemory.removeIf(m -> now - m[2] > RTP_MEMORY_EXPIRE_MS);

        rtpMemoryMatch = false;
        rtpMemoryMatchCount = 0;

        // Check if this location was flagged in a previous RTP
        for (long[] mem : rtpMemory) {
            double dist = Math.sqrt(Math.pow(x - mem[0], 2) + Math.pow(z - mem[1], 2));
            if (dist < RTP_MEMORY_MATCH_DIST) {
                rtpMemoryMatch = true;
                rtpMemoryMatchCount++;
            }
        }

        // Store this detection
        if (rtpMemory.size() >= MAX_RTP_MEMORY) rtpMemory.removeFirst();
        rtpMemory.add(new long[]{(long) x, (long) z, now, confidence});
    }

    private List<List<long[]>> findClusters(List<long[]> chunks, int maxDist) {
        List<List<long[]>> clusters = new ArrayList<>();
        boolean[] visited = new boolean[chunks.size()];

        for (int i = 0; i < chunks.size(); i++) {
            if (visited[i]) continue;
            List<long[]> cluster = new ArrayList<>();
            Queue<Integer> queue = new LinkedList<>();
            queue.add(i);
            visited[i] = true;

            while (!queue.isEmpty()) {
                int idx = queue.poll();
                cluster.add(chunks.get(idx));
                for (int j = 0; j < chunks.size(); j++) {
                    if (visited[j]) continue;
                    if (Math.max(Math.abs(chunks.get(idx)[0] - chunks.get(j)[0]),
                                 Math.abs(chunks.get(idx)[1] - chunks.get(j)[1])) <= maxDist) {
                        visited[j] = true;
                        queue.add(j);
                    }
                }
            }
            clusters.add(cluster);
        }
        return clusters;
    }

    // ==========================================
    // ENTITY ID METHODS (SECONDARY)
    // ==========================================

    private void onPlayerChunkChanged(int cx, int cz) {
        if (!entityIdUsable || entityIdCounter <= 0) return;
        for (int dx = -13; dx <= 13; dx++)
            for (int dz = -13; dz <= 13; dz++)
                chunkVisitCounter.putIfAbsent(chunkKey(cx + dx, cz + dz), entityIdCounter);

        chunkVisitCounter.entrySet().removeIf(e ->
            Math.max(Math.abs(keyX(e.getKey()) - cx), Math.abs(keyZ(e.getKey()) - cz)) > 15);
    }

    private void updateRate() {
        if (!entityIdUsable || rateHistory.size() < 2) return;
        long windowMs = rateHistory.getLast()[0] - rateHistory.getFirst()[0];
        if (windowMs < RATE_MIN_WINDOW_MS) return;
        long idDiff = rateHistory.getLast()[1] - rateHistory.getFirst()[1];
        if (idDiff <= 0) return;
        double rate = (double) idDiff / (windowMs / 1000.0);
        if (rate >= 150.0 && rate <= 12000.0) {
            entityIdsPerSecond = rate;
            rateMeasured = true;
        }
    }

    private void processEntityIdClue(EntityClue clue) {
        if (!entityIdUsable) return;
        long ck = chunkKey(clue.chunkX, clue.chunkZ);
        Long stored = chunkVisitCounter.get(ck);
        if (stored == null) return;

        int sr = clue.isHostile ? 5 : 2;
        long lowest = stored;
        for (int dx = -sr; dx <= sr; dx++)
            for (int dz = -sr; dz <= sr; dz++) {
                Long nc = chunkVisitCounter.get(chunkKey(clue.chunkX + dx, clue.chunkZ + dz));
                if (nc != null && nc < lowest) lowest = nc;
            }

        long age = lowest - clue.entityId;
        if (age <= 0) return;

        double ageSec;
        if (rateMeasured && entityIdsPerSecond > 0) ageSec = age / entityIdsPerSecond;
        else if (age > 100000) ageSec = 10;
        else return;

        if (ageSec < 10.0) return;

        totalSigns++;
        ScanRecord rec = new ScanRecord(clue.entityId, clue.typeName, clue.x, clue.y, clue.z,
            clue.chunkX, clue.chunkZ, age, ageSec, rateMeasured, System.currentTimeMillis());
        scanRecords.add(rec);
        updateFinds(rec);
    }

    // ==========================================
    // FIND MANAGEMENT
    // ==========================================

    private void updateFinds(ScanRecord record) {
        for (FindRecord find : finds) {
            if (Math.abs(record.chunkX - find.centerChunkX) <= 5 &&
                Math.abs(record.chunkZ - find.centerChunkZ) <= 5) {
                find.addSign(record);
                return;
            }
        }
        FindRecord find = new FindRecord(record.chunkX, record.chunkZ);
        find.addSign(record);
        finds.add(find);
    }

    // ==========================================
    // TICK
    // ==========================================

    public void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) return;
        tickCount++;

        // Use camera/freecam position for scanning (works with ghost freecam)
        BlockPos pos = getScanPosition(mc);
        int cx = pos.getX() >> 4;
        int cz = pos.getZ() >> 4;

        // Teleport detection — only triggers on actual RTP (player teleport), not freecam movement
        boolean isPlayerTeleport = lastPos != null && Math.sqrt(lastPos.distSqr(pos)) > 128
            && (!isFreecamActive() || Math.sqrt(mc.player.blockPosition().distSqr(lastPlayerRealPos != null ? lastPlayerRealPos : mc.player.blockPosition())) > 128);
        if (lastPlayerRealPos == null || mc.player.blockPosition().distSqr(lastPlayerRealPos) > 4) {
            lastPlayerRealPos = mc.player.blockPosition();
        }
        if (isPlayerTeleport) {
            resetForRtp();
            landingMode = true;
            landingStartTime = System.currentTimeMillis();
            rtpStartTime = System.currentTimeMillis();
            rtpTimestamp = System.currentTimeMillis(); // Start chunk timing
            densityAnalyzed = false;
            chunkTimingAnalyzed = false;
            entityAgeAnalyzed = false;
            chunkPacketAnalyzed = false;
            bypassState = BypassState.SCANNING;
            scanTicksElapsed = 0;
            nothingDisplayTicks = 0;
            lastPlayerChunkX = cx;
            lastPlayerChunkZ = cz;
            onPlayerChunkChanged(cx, cz);
        }
        lastPos = pos;

        if (cx != lastPlayerChunkX || cz != lastPlayerChunkZ) {
            lastPlayerChunkX = cx;
            lastPlayerChunkZ = cz;
            onPlayerChunkChanged(cx, cz);
        }

        if (tickCount % 20 == 0) updateRate();

        long now = System.currentTimeMillis();
        if (landingMode && now - landingStartTime >= LANDING_COLLECT_MS) {
            analyzeDensity();
            analyzeChunkTiming();
            analyzeEntityAge();
            analyzeAnimalAccumulation();
            analyzeMobCapPressure();
            analyzeChunkPackets();        // METHOD #13: chunk packet analysis
            landingMode = false;
            // Take spawn rate snapshot — track NEW entities from this point
            landingSnapshotTaken = true;
            spawnTrackStartTime = now;
            spawnRateAnalyzed = false;
            spawnRatePassCount = 0;
            lastSpawnRateAnalysis = 0;
            chunkSpawnAfterLanding.clear();
            chunkSpawnTimestamps.clear();
            if (entityIdUsable && lastPlayerChunkX != Integer.MIN_VALUE) {
                for (int dx = -13; dx <= 13; dx++)
                    for (int dz = -13; dz <= 13; dz++)
                        chunkVisitCounter.put(chunkKey(lastPlayerChunkX + dx, lastPlayerChunkZ + dz), entityIdCounter);
            }
        }

        // Multi-pass spawn rate analysis: check every 10s, final at 25s
        if (landingSnapshotTaken) {
            long elapsed = now - spawnTrackStartTime;
            if (elapsed >= SPAWN_TRACK_MS) {
                // Final analysis
                analyzeSpawnRate();
                landingSnapshotTaken = false;
                spawnRateAnalyzed = true;
                // Check for COMBO detection (density + spawn rate = same area)
                checkComboDetection();
                // Check multi-method fusion (ANY 2 methods = strong signal)
                checkMultiMethodFusion();
            } else if (elapsed >= SPAWN_RATE_RECHECK_MS && now - lastSpawnRateAnalysis >= SPAWN_RATE_RECHECK_MS) {
                // Intermediate pass — early detection if signal is strong
                lastSpawnRateAnalysis = now;
                spawnRatePassCount++;
                analyzeSpawnRate();
            }
        }

        if (!landingMode && entityIdUsable) {
            synchronized (clueQueue) {
                while (!clueQueue.isEmpty()) {
                    EntityClue f = clueQueue.peekFirst();
                    if (now - f.timestamp >= CLUE_DELAY_MS) {
                        clueQueue.pollFirst();
                        processEntityIdClue(f);
                    } else break;
                }
            }
        }

        // FREECAM MODE: continuous scanning as camera moves through underground
        // Rescan every 5s regardless of state — camera is constantly moving
        if (isFreecamActive() && !landingMode && now - lastRescanTime >= 5000) {
            lastRescanTime = now;
            densityAnalyzed = false;
            analyzeDensity();
            analyzeAnimalAccumulation();
            analyzeMobCapPressure();
            analyzeChunkPackets();
            checkMultiMethodFusion();
        }

        // Continuous density rescan while tracking (refines pinpoint + movement detection)
        if (!landingMode && densityAnalyzed &&
            (bypassState == BypassState.BYPASS_DETECTED || bypassState == BypassState.NARROWING ||
             bypassState == BypassState.PINPOINTED)) {
            if (now - lastRescanTime >= RESCAN_INTERVAL_MS) {
                lastRescanTime = now;
                // Track entity changes between scans (movement detection)
                detectEntityChanges();
                // Save current counts, rescan
                prevScanCounts.clear();
                prevScanCounts.putAll(chunkEntityCount);
                densityAnalyzed = false;
                analyzeDensity();
                analyzeAnimalAccumulation();
                analyzeMobCapPressure();
                analyzeChunkPackets(); // re-analyze packets on rescan
                checkMultiMethodFusion();
                // Check if hot zone shifted (= player moving)
                detectHotZoneShift();
            }
        }

        if (tickCount % 100 == 0) expireFinds(cx, cz);
        // Use scan position (camera/freecam) for bypass state
        if (tickCount % 10 == 0) updateBypassState(mc, pos);
    }

    private void expireFinds(int pcx, int pcz) {
        long now = System.currentTimeMillis();
        finds.removeIf(f -> now - f.lastSignTime > FIND_MEMORY_MS ||
            Math.max(Math.abs(f.centerChunkX - pcx), Math.abs(f.centerChunkZ - pcz)) > FORGET_DISTANCE_CHUNKS);
    }

    // ==========================================
    // BYPASS STATE MACHINE
    // ==========================================

    private void updateBypassState(Minecraft mc, BlockPos playerPos) {
        double px = playerPos.getX(), pz = playerPos.getZ();

        FindRecord best = null;
        double bestScore = 0;
        for (FindRecord f : finds) {
            if (f.signCount < MIN_SIGNS_FOR_FIND) continue;
            double dist = Math.sqrt(Math.pow((f.centerChunkX * 16 + 8) - px, 2) +
                                    Math.pow((f.centerChunkZ * 16 + 8) - pz, 2));
            double score = f.signCount * 10.0;
            if (f.maxAgeSeconds > 60) score *= 1.5;
            if (f.maxAgeSeconds > 300) score *= 2.0;
            score /= Math.max(1.0, dist / 100.0);
            if (score > bestScore) { bestScore = score; best = f; }
        }

        if (best != null) {
            double tX = best.getCentroidX(), tZ = best.getCentroidZ();
            double dist = Math.sqrt(Math.pow(tX - px, 2) + Math.pow(tZ - pz, 2));
            int rawConf = computeConfidence(best, dist);
            double spread = best.getSpread();

            // Check RTP memory — same area flagged before?
            checkRtpMemory(tX, tZ, rawConf);

            // ANTI-FALSE-FLAG: need minimum confidence AND multiple signs to flag
            // Mining/sound detections bypass this (they're guaranteed player)
            boolean hasMiningOrSound = !miningHotChunks.isEmpty() || !soundHotChunks.isEmpty();
            if (rawConf < 50 && !hasMiningOrSound && best.signCount < 4) {
                // Not confident enough — treat as nothing found
                if (bypassState == BypassState.SCANNING) {
                    scanTicksElapsed++;
                }
                return;
            }

            switch (bypassState) {
                case SCANNING:
                case NOTHING:
                    bypassState = BypassState.BYPASS_DETECTED;
                    bypassCentroidX = tX;
                    bypassCentroidZ = tZ;
                    bypassSpreadRadius = spread;
                    smoothedConfidence = rawConf;
                    bypassConfidence = smoothedConfidence;
                    centroidLocked = false;
                    if (mc.player != null) {
                        String label = rtpMemoryMatch ? "PLAYER" : "player nearby";
                        mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "\u00a7a[Bypass] \u00a7f" + best.signCount + " hot chunks — " + label + "!"));
                        try { mc.player.playSound(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(), 1.0F, 2.0F); } catch (Exception ignored) {}
                    }
                    break;

                case BYPASS_DETECTED:
                case NARROWING:
                    bypassCentroidX = bypassCentroidX * 0.7 + tX * 0.3;
                    bypassCentroidZ = bypassCentroidZ * 0.7 + tZ * 0.3;
                    bypassSpreadRadius = spread;
                    smoothedConfidence = (int)(smoothedConfidence * 0.85 + rawConf * 0.15);
                    bypassConfidence = smoothedConfidence;

                    if (spread <= PINPOINT_RADIUS && bypassConfidence >= 30) {
                        bypassState = BypassState.PINPOINTED;
                        centroidLocked = true;
                        lockedCentroidX = bypassCentroidX;
                        lockedCentroidZ = bypassCentroidZ;
                        if (mc.player != null) {
                            mc.player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                                "\u00a7a[Bypass] \u00a7fPINPOINTED! Player/base below."));
                            try { mc.player.playSound(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(), 1.0F, 2.5F); } catch (Exception ignored) {}
                        }
                    } else if (spread <= NARROW_RADIUS) {
                        bypassState = BypassState.NARROWING;
                    } else {
                        bypassState = BypassState.BYPASS_DETECTED;
                    }
                    break;

                case PINPOINTED:
                    if (centroidLocked) {
                        double drift = Math.sqrt(Math.pow(tX - lockedCentroidX, 2) + Math.pow(tZ - lockedCentroidZ, 2));
                        if (drift <= 24.0) {
                            bypassCentroidX = bypassCentroidX * 0.95 + tX * 0.05;
                            bypassCentroidZ = bypassCentroidZ * 0.95 + tZ * 0.05;
                        }
                    }
                    bypassSpreadRadius = spread;
                    smoothedConfidence = (int)(smoothedConfidence * 0.92 + rawConf * 0.08);
                    bypassConfidence = smoothedConfidence;
                    break;
            }
        } else {
            switch (bypassState) {
                case SCANNING:
                    scanTicksElapsed++;
                    if (scanTicksElapsed >= SCAN_TIMEOUT_TICKS) {
                        bypassState = BypassState.NOTHING;
                        nothingDisplayTicks = NOTHING_DISPLAY_TICKS;
                        // AUTO-RTP: send /rtp if enabled (skip during freecam)
                        if (autoRtpEnabled && mc.player != null && !isFreecamActive()) {
                            long now2 = System.currentTimeMillis();
                            if (now2 - lastAutoRtpTime >= AUTO_RTP_COOLDOWN_MS) {
                                lastAutoRtpTime = now2;
                                autoRtpCount++;
                                mc.player.connection.sendCommand("rtp");
                            }
                        }
                    }
                    break;
                case BYPASS_DETECTED: case NARROWING: case PINPOINTED:
                    if (scanRecords.isEmpty() || finds.isEmpty()) {
                        bypassState = BypassState.SCANNING;
                        scanTicksElapsed = 0;
                        centroidLocked = false;
                    }
                    break;
                case NOTHING: break;
            }
        }
    }

    private int computeConfidence(FindRecord find, double dist) {
        // Base: signCount is number of hot chunks. Need cluster, not random noise.
        double conf = Math.min(find.signCount * 5, 30); // was *8 max 40
        if (find.maxAgeSeconds > 60) conf += 20;  // entities alive 60s+ = strong
        else if (find.maxAgeSeconds > 20) conf += 10;
        else if (find.maxAgeSeconds > 5) conf += 5;
        // Entity ID counter is PATCHED on DonutSMP — no bonus
        // if (entityIdUsable && rateMeasured) conf += 10;
        if (find.getSpread() <= PINPOINT_RADIUS) conf += 15;
        else if (find.getSpread() <= NARROW_RADIUS) conf += 8;
        if (dist > 500) conf *= 0.7;
        // Spawn rate boost: check if spawn rate flagged near this find
        if (!chunkSpawnAfterLanding.isEmpty()) {
            int nearbySpawns = 0;
            boolean hasSpawnRateHot = false;
            for (int dx = -3; dx <= 3; dx++)
                for (int dz = -3; dz <= 3; dz++) {
                    long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                    nearbySpawns += chunkSpawnAfterLanding.getOrDefault(nk, 0);
                    if (spawnRateHotChunks.contains(nk)) hasSpawnRateHot = true;
                }
            if (hasSpawnRateHot) conf += 12; // spawn rate hot chunk nearby
            else if (nearbySpawns >= MIN_NEW_SPAWNS) conf += 5;
        }
        // COMBO bonus: density + spawn rate both flagged same chunk
        if (!densityHotChunks.isEmpty() && !spawnRateHotChunks.isEmpty()) {
            for (int dx = -3; dx <= 3; dx++)
                for (int dz = -3; dz <= 3; dz++) {
                    long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                    if (densityHotChunks.contains(nk) && spawnRateHotChunks.contains(nk)) {
                        conf += 10;
                        break;
                    }
                }
        }
        // CHUNK TIMING bonus: fast-loading chunks near this find
        if (!chunkTimingHotChunks.isEmpty()) {
            for (int dx = -4; dx <= 4; dx++)
                for (int dz = -4; dz <= 4; dz++) {
                    long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                    if (chunkTimingHotChunks.contains(nk)) {
                        conf += 15; // chunk loaded fast = was in server memory = player below
                        dx = 99; break; // only count once
                    }
                }
        }
        // ENTITY AGE bonus: old entities near this find
        if (!entityAgeHotChunks.isEmpty()) {
            for (int dx = -3; dx <= 3; dx++)
                for (int dz = -3; dz <= 3; dz++) {
                    long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                    if (entityAgeHotChunks.contains(nk)) {
                        conf += 10; // entities been alive long = chunk loaded long
                        dx = 99; break;
                    }
                }
        }
        // TRIPLE COMBO: density + spawn rate + chunk timing all agree
        if (!densityHotChunks.isEmpty() && !spawnRateHotChunks.isEmpty() && !chunkTimingHotChunks.isEmpty()) {
            conf += 10;
        }
        // PLAYER MOVEMENT bonus: hot zone shifted = moving player
        if (playerMoving) conf += 8;
        if (hotZoneShiftCount >= 3) conf += 8; // need 3+ shifts (was 2)
        if (entityChangeCount >= 8) conf += 5; // need 8+ changes (was 5)

        // MULTI-RTP MEMORY: same area flagged in previous RTP
        if (rtpMemoryMatch) {
            conf += 15;
            if (rtpMemoryMatchCount >= 3) conf += 10; // 4+ RTPs same area = strong
        }
        // MOB CAP PRESSURE: mob desert near find = underground player eating mob cap
        if (!mobDesertChunks.isEmpty()) {
            for (int dx = -4; dx <= 4; dx++)
                for (int dz = -4; dz <= 4; dz++) {
                    long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                    if (mobDesertChunks.contains(nk)) {
                        conf += 15; // mob desert = player consuming mob cap below
                        dx = 99; break;
                    }
                }
        }
        // ANIMAL ACCUMULATION: high animal count = chunk loaded for extended time
        if (!animalHotChunks.isEmpty()) {
            for (int dx = -3; dx <= 3; dx++)
                for (int dz = -3; dz <= 3; dz++) {
                    long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                    if (animalHotChunks.contains(nk)) {
                        conf += 12; // animals accumulated = long-loaded chunk
                        dx = 99; break;
                    }
                }
        }
        // CHUNK PACKET ANALYSIS: anomalous packets near find = underground player modifying chunks
        if (!chunkPacketHotChunks.isEmpty()) {
            for (int dx = -4; dx <= 4; dx++)
                for (int dz = -4; dz <= 4; dz++) {
                    long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                    if (chunkPacketHotChunks.contains(nk)) {
                        conf += 18; // chunk packet anomaly = strong signal
                        dx = 99; break;
                    }
                }
        }
        // MINING CRACK DETECTION: mining below y50 near find = GUARANTEED player
        if (!miningHotChunks.isEmpty()) {
            for (int dx = -4; dx <= 4; dx++)
                for (int dz = -4; dz <= 4; dz++) {
                    long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                    if (miningHotChunks.contains(nk)) {
                        conf += 40; // Mining cracks = absolute proof of player
                        dx = 99; break;
                    }
                }
        }
        // SOUND DETECTION: sounds below y50 near find
        if (!soundHotChunks.isEmpty()) {
            for (int dx = -4; dx <= 4; dx++)
                for (int dz = -4; dz <= 4; dz++) {
                    long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                    if (soundHotChunks.contains(nk)) {
                        conf += 25;
                        dx = 99; break;
                    }
                }
        }
        // MULTI-METHOD FUSION: 2+ independent methods flagged same area = very high confidence
        int fusionHits = 0;
        for (int dx = -2; dx <= 2; dx++)
            for (int dz = -2; dz <= 2; dz++) {
                long nk = chunkKey(find.centerChunkX + dx, find.centerChunkZ + dz);
                java.util.Set<String> methods = chunkMethodHits.get(nk);
                if (methods != null) fusionHits = Math.max(fusionHits, methods.size());
            }
        if (fusionHits >= 3) conf += 25; // 3+ methods = almost guaranteed player
        else if (fusionHits >= 2) conf += 15; // 2 methods = strong signal
        return Math.max(10, Math.min(99, (int) conf));
    }

    // ==========================================
    // RESET
    // ==========================================

    public void resetAll() {
        chunkVisitCounter.clear(); chunkEntityCount.clear(); chunkAnimalCount.clear();
        chunkSpawnAfterLanding.clear(); chunkSpawnTimestamps.clear();
        densityHotChunks.clear(); spawnRateHotChunks.clear();
        chunkLoadTime.clear(); chunkTimingHotChunks.clear(); chunkEntityAges.clear(); entityAgeHotChunks.clear();
        chunkPacketData.clear(); chunkPacketArrival.clear(); chunkPacketHotChunks.clear();
        blockDestructionEvents.clear(); soundBelowZeroCount.clear();
        miningHotChunks.clear(); soundHotChunks.clear();
        totalMiningCracks = 0; totalSoundsBelow = 0;
        prevScanCounts.clear();
        seenEntityIds.clear(); scanRecords.clear(); finds.clear();
        synchronized (clueQueue) { clueQueue.clear(); }
        rateHistory.clear(); rtpMemory.clear();
        landingMode = false; densityAnalyzed = false; densityMean = 0; densityStdDev = 0;
        chunkTimingAnalyzed = false; entityAgeAnalyzed = false; chunkPacketAnalyzed = false; rtpTimestamp = 0;
        landingSnapshotTaken = false; spawnRateAnalyzed = false; spawnRatePassCount = 0;
        entityIdCounter = 0; entityIdsPerSecond = 0; rateMeasured = false; idDecreaseCount = 0;
        lastPlayerChunkX = Integer.MIN_VALUE; lastPlayerChunkZ = Integer.MIN_VALUE;
        totalSigns = 0; bypassState = BypassState.SCANNING;
        bypassCentroidX = 0; bypassCentroidZ = 0; bypassSpreadRadius = 999;
        bypassConfidence = 0; smoothedConfidence = 0; centroidLocked = false;
        scanTicksElapsed = 0; nothingDisplayTicks = 0; lastPos = null;
        rtpStartTime = 0;
        playerMoving = false; hotZoneShiftCount = 0; entityChangeCount = 0;
        lastHotZoneX = 0; lastHotZoneZ = 0;
        rtpMemoryMatch = false; rtpMemoryMatchCount = 0;
    }

    private void resetForRtp() {
        scanRecords.clear(); finds.clear();
        synchronized (clueQueue) { clueQueue.clear(); }
        seenEntityIds.clear(); chunkEntityCount.clear(); chunkAnimalCount.clear();
        chunkSpawnAfterLanding.clear(); chunkSpawnTimestamps.clear();
        densityHotChunks.clear(); spawnRateHotChunks.clear();
        chunkLoadTime.clear(); chunkTimingHotChunks.clear(); chunkEntityAges.clear(); entityAgeHotChunks.clear();
        chunkPacketData.clear(); chunkPacketArrival.clear(); chunkPacketHotChunks.clear();
        blockDestructionEvents.clear(); soundBelowZeroCount.clear();
        miningHotChunks.clear(); soundHotChunks.clear();
        totalMiningCracks = 0; totalSoundsBelow = 0;
        mobDesertChunks.clear(); animalHotChunks.clear(); chunkMethodHits.clear();
        prevScanCounts.clear();
        densityAnalyzed = false; densityMean = 0; densityStdDev = 0;
        chunkTimingAnalyzed = false; entityAgeAnalyzed = false; chunkPacketAnalyzed = false;
        landingSnapshotTaken = false; spawnRateAnalyzed = false; spawnRatePassCount = 0;
        totalSigns = 0;
        bypassCentroidX = 0; bypassCentroidZ = 0; bypassSpreadRadius = 999;
        bypassConfidence = 0; smoothedConfidence = 0; centroidLocked = false;
        // Movement resets per RTP
        playerMoving = false; hotZoneShiftCount = 0; entityChangeCount = 0;
        lastHotZoneX = 0; lastHotZoneZ = 0;
        rtpMemoryMatch = false; rtpMemoryMatchCount = 0;
        // NOTE: rtpMemory does NOT clear — persists across RTPs!
    }

    // ==========================================
    // GETTERS FOR HUD
    // ==========================================

    public BypassState getBypassState() { return bypassState; }
    public int getLandingSecsLeft() {
        if (!landingMode) return 0;
        long elapsed = System.currentTimeMillis() - landingStartTime;
        return Math.max(0, (int)((LANDING_COLLECT_MS - elapsed) / 1000));
    }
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
    public boolean isEntityIdUsable() { return entityIdUsable; }
    public double getDensityMean() { return densityMean; }
    public int getChunkCount() { return chunkEntityCount.size(); }
    public int getMaxChunkEntities() {
        int max = 0;
        for (int v : chunkEntityCount.values()) if (v > max) max = v;
        return max;
    }
    public int getTotalEntitiesSeen() {
        int sum = 0;
        for (int v : chunkEntityCount.values()) sum += v;
        return sum;
    }
    public List<FindRecord> getFinds() { return finds; }
    public int getMobDesertCount() { return mobDesertChunks.size(); }
    public int getAnimalHotCount() { return animalHotChunks.size(); }
    public int getMethodFusionCount() {
        int count = 0;
        for (Set<String> methods : chunkMethodHits.values()) {
            if (methods.size() >= 2) count++;
        }
        return count;
    }
    public boolean isSpawnRateTracking() { return landingSnapshotTaken; }
    public int getSpawnTrackSecsLeft() {
        if (!landingSnapshotTaken) return 0;
        long elapsed = System.currentTimeMillis() - spawnTrackStartTime;
        return Math.max(0, (int)((SPAWN_TRACK_MS - elapsed) / 1000));
    }
    public int getNewSpawnsTotal() {
        int sum = 0;
        for (int v : chunkSpawnAfterLanding.values()) sum += v;
        return sum;
    }
    public int getSpawnRatePassCount() { return spawnRatePassCount; }
    public boolean hasComboDetection() { return !densityHotChunks.isEmpty() && !spawnRateHotChunks.isEmpty(); }
    public boolean hasChunkTimingHit() { return !chunkTimingHotChunks.isEmpty(); }
    public boolean hasEntityAgeHit() { return !entityAgeHotChunks.isEmpty(); }
    public boolean hasChunkPacketHit() { return !chunkPacketHotChunks.isEmpty(); }
    public int getChunkPacketHotCount() { return chunkPacketHotChunks.size(); }
    public int getMethodsTriggered() {
        int count = 0;
        if (!densityHotChunks.isEmpty()) count++;
        if (!spawnRateHotChunks.isEmpty()) count++;
        if (!chunkTimingHotChunks.isEmpty()) count++;
        if (!entityAgeHotChunks.isEmpty()) count++;
        if (!chunkPacketHotChunks.isEmpty()) count++;
        if (!miningHotChunks.isEmpty()) count++;
        if (!soundHotChunks.isEmpty()) count++;
        if (rtpMemoryMatch) count++;
        return count;
    }
    public int getTotalMiningCracks() { return totalMiningCracks; }
    public int getTotalSoundsBelow() { return totalSoundsBelow; }
    public boolean hasMiningHit() { return !miningHotChunks.isEmpty(); }
    public int getMiningHotCount() { return miningHotChunks.size(); }
    public boolean hasSoundHit() { return !soundHotChunks.isEmpty(); }
    public boolean isPlayerMoving() { return playerMoving; }
    public int getHotZoneShiftCount() { return hotZoneShiftCount; }
    public boolean isRtpMemoryMatch() { return rtpMemoryMatch; }
    public int getRtpMemoryMatchCount() { return rtpMemoryMatchCount; }
    public int getRtpElapsedSecs() {
        if (rtpStartTime == 0) return 0;
        return (int)((System.currentTimeMillis() - rtpStartTime) / 1000);
    }
    public boolean isAutoRtpEnabled() { return autoRtpEnabled; }
    public void toggleAutoRtp() { autoRtpEnabled = !autoRtpEnabled; autoRtpCount = 0; }
    public int getAutoRtpCount() { return autoRtpCount; }

    public double getDirectionAngle(double pX, double pZ) {
        return Math.toDegrees(Math.atan2(-(bypassCentroidX - pX), bypassCentroidZ - pZ));
    }
    public double getDistanceTo(double pX, double pZ) {
        double dx = bypassCentroidX - pX, dz = bypassCentroidZ - pZ;
        return Math.sqrt(dx * dx + dz * dz);
    }

    // ==========================================
    // DATA RECORDS
    // ==========================================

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
                          double distance, long timestamp, boolean isHostile, boolean isAnimal) {
            this.entity = entity; this.entityId = entityId; this.typeName = typeName;
            this.x = x; this.y = y; this.z = z;
            this.chunkX = chunkX; this.chunkZ = chunkZ;
            this.distance = distance; this.timestamp = timestamp;
            this.isHostile = isHostile; this.isAnimal = isAnimal;
        }
    }

    public static class ScanRecord {
        public final int entityId; public final String typeName;
        public final double x, y, z;
        public final int chunkX, chunkZ;
        public final long idAge; public final double ageSeconds;
        public final boolean rateMeasured; public final long timestamp;
        public ScanRecord(int entityId, String typeName, double x, double y, double z,
                          int chunkX, int chunkZ, long idAge, double ageSeconds,
                          boolean rateMeasured, long timestamp) {
            this.entityId = entityId; this.typeName = typeName;
            this.x = x; this.y = y; this.z = z;
            this.chunkX = chunkX; this.chunkZ = chunkZ;
            this.idAge = idAge; this.ageSeconds = ageSeconds;
            this.rateMeasured = rateMeasured; this.timestamp = timestamp;
        }
    }

    public static class FindRecord {
        public int centerChunkX, centerChunkZ;
        public int signCount = 0;
        public double maxAgeSeconds = 0;
        public long lastSignTime = 0;
        private final List<int[]> signPositions = new ArrayList<>();

        public FindRecord(int cx, int cz) { centerChunkX = cx; centerChunkZ = cz; }

        public void addSign(ScanRecord r) {
            signCount++;
            if (r.ageSeconds > maxAgeSeconds) maxAgeSeconds = r.ageSeconds;
            lastSignTime = System.currentTimeMillis();
            signPositions.add(new int[]{r.chunkX, r.chunkZ});
            double sx = 0, sz = 0;
            for (int[] p : signPositions) { sx += p[0]; sz += p[1]; }
            centerChunkX = (int)(sx / signPositions.size());
            centerChunkZ = (int)(sz / signPositions.size());
        }

        public double getCentroidX() { return centerChunkX * 16 + 8; }
        public double getCentroidZ() { return centerChunkZ * 16 + 8; }

        public double getSpread() {
            if (signPositions.size() <= 1) return 16;
            double cx = 0, cz = 0;
            for (int[] p : signPositions) { cx += p[0] * 16 + 8; cz += p[1] * 16 + 8; }
            cx /= signPositions.size(); cz /= signPositions.size();
            double max = 0;
            for (int[] p : signPositions) {
                double d = Math.sqrt(Math.pow((p[0] * 16 + 8) - cx, 2) + Math.pow((p[1] * 16 + 8) - cz, 2));
                if (d > max) max = d;
            }
            return max;
        }
    }
}
