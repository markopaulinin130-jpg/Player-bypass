package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;
import java.util.concurrent.*;

/**
 * SeedSusChunkBypass v53 — ASYNC + OPTIMIZED + Y-LEVEL FILTER
 *
 * FIXES:
 * - All chunk scanning on BACKGROUND THREAD (no main thread lag)
 * - Scan queue: 4 chunks per batch, 50ms sleep between batches
 * - Deduplication: won't re-scan same chunk
 * - Y-LEVEL FILTER: ignores blocks above Y=50 (surface shulkers = not a base)
 * - Added ender_chest to detection
 * - Single shulker/ender chest on surface no longer triggers 100%
 */
public class SeedSusChunkBypass {

    private static final SeedSusChunkBypass INSTANCE = new SeedSusChunkBypass();
    public static SeedSusChunkBypass getInstance() { return INSTANCE; }

    private long worldSeed = 6608149111735331168L;

    // ===== DEFINITE player-placed (NEVER spawn naturally) =====
    private static final Set<String> DEFINITE_PLAYER_BLOCKS = Set.of(
        "chest", "trapped_chest", "barrel", "hopper",
        "piston", "sticky_piston", "observer", "repeater", "comparator",
        "dropper", "dispenser", "redstone_wire", "target",
        "daylight_detector", "tripwire_hook",
        "crafting_table", "furnace", "blast_furnace", "smoker",
        "brewing_stand", "enchanting_table",
        "anvil", "chipped_anvil", "damaged_anvil",
        "loom", "cartography_table", "smithing_table",
        "stonecutter", "grindstone", "composter", "lectern",
        "beacon", "conduit", "lodestone", "respawn_anchor",
        "end_rod", "bell", "ender_chest",
        "tnt", "note_block", "jukebox",
        "iron_door", "iron_trapdoor"
    );

    private static final Set<String> SHULKER_BLOCKS = Set.of(
        "shulker_box", "white_shulker_box", "orange_shulker_box",
        "magenta_shulker_box", "light_blue_shulker_box", "yellow_shulker_box",
        "lime_shulker_box", "pink_shulker_box", "gray_shulker_box",
        "light_gray_shulker_box", "cyan_shulker_box", "purple_shulker_box",
        "blue_shulker_box", "brown_shulker_box", "green_shulker_box",
        "red_shulker_box", "black_shulker_box"
    );

    private static final Set<String> SUPPORTING_BLOCKS = Set.of(
        "iron_block", "gold_block", "diamond_block", "emerald_block",
        "netherite_block", "copper_block", "lapis_block", "redstone_block",
        "glass", "glass_pane", "tinted_glass",
        "ladder", "powered_rail", "detector_rail", "activator_rail",
        "lantern", "soul_lantern", "chain",
        "campfire", "soul_campfire",
        "beehive"
    );

    private static final Set<String> VILLAGE_INDICATORS = Set.of(
        "hay_block", "composter", "bell", "fletching_table",
        "smoker", "blast_furnace", "cartography_table", "loom",
        "barrel"
    );

    // Track sus chunks — thread-safe
    private final ConcurrentHashMap<Long, SusChunkData> susChunks = new ConcurrentHashMap<>();
    // Already scanned chunks — prevents re-scanning
    private final Set<Long> scannedChunks = ConcurrentHashMap.newKeySet();

    private volatile int totalChunksScanned = 0;
    private volatile int susChunksFound = 0;
    private volatile SusChunkData bestSusChunk = null;
    private volatile long lastChatAlert = 0;
    private volatile double searchPercentage = 0;
    private volatile int searchDistance = 0;

    // Queue of chunk coords to scan — processed gradually on background thread
    private final ConcurrentLinkedQueue<int[]> pendingChunks = new ConcurrentLinkedQueue<>();
    private volatile boolean workerRunning = false;

    // Background thread — single, daemon, low priority
    private final ExecutorService scanExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SusChunk-Scanner");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    public static class SusChunkData {
        public final int chunkX, chunkZ;
        public int definiteCount = 0;
        public int shulkerCount = 0;
        public int supportCount = 0;
        public double score = 0;
        public long detectedAt;
        public String topBlock = "unknown";
        public int topBlockCount = 0;
        public final Map<String, Integer> blockCounts = new HashMap<>();
        public boolean isNether = false;
        public boolean isVillage = false;
        public int uniqueDefiniteTypes = 0;
        public boolean isSurface = false;  // All sus blocks above Y=50
        public int deepBlockCount = 0;     // Blocks below Y=50

        // RAID DETECTION v2.0
        public boolean isRaided = false;
        public RaidDetector.RaidStatus raidStatus = RaidDetector.RaidStatus.CLEAN;
        public int raidConfidence = 0;
        public String raidReason = "";

        // PINPOINT
        public int pinMinX = Integer.MAX_VALUE;
        public int pinMaxX = Integer.MIN_VALUE;
        public int pinMinZ = Integer.MAX_VALUE;
        public int pinMaxZ = Integer.MIN_VALUE;
        public int pinMinY = Integer.MAX_VALUE;
        public int pinMaxY = Integer.MIN_VALUE;
        public int pinCenterX, pinCenterZ;
        public boolean hasPinpoint = false;

        public SusChunkData(int cx, int cz) {
            this.chunkX = cx;
            this.chunkZ = cz;
            this.detectedAt = System.currentTimeMillis();
        }

        public void addSusBlock(int worldX, int worldY, int worldZ) {
            pinMinX = Math.min(pinMinX, worldX);
            pinMaxX = Math.max(pinMaxX, worldX);
            pinMinZ = Math.min(pinMinZ, worldZ);
            pinMaxZ = Math.max(pinMaxZ, worldZ);
            pinMinY = Math.min(pinMinY, worldY);
            pinMaxY = Math.max(pinMaxY, worldY);
            hasPinpoint = true;
        }

        public void finalizePinpoint() {
            if (hasPinpoint) {
                pinCenterX = (pinMinX + pinMaxX) / 2;
                pinCenterZ = (pinMinZ + pinMaxZ) / 2;
                pinMinX = Math.max(chunkX * 16, pinMinX - 1);
                pinMaxX = Math.min(chunkX * 16 + 15, pinMaxX + 1);
                pinMinZ = Math.max(chunkZ * 16, pinMinZ - 1);
                pinMaxZ = Math.min(chunkZ * 16 + 15, pinMaxZ + 1);
            } else {
                pinMinX = chunkX * 16;
                pinMaxX = chunkX * 16 + 15;
                pinMinZ = chunkZ * 16;
                pinMaxZ = chunkZ * 16 + 15;
                pinCenterX = chunkX * 16 + 8;
                pinCenterZ = chunkZ * 16 + 8;
            }
        }

        public int getBlockX() { return hasPinpoint ? pinCenterX : chunkX * 16 + 8; }
        public int getBlockZ() { return hasPinpoint ? pinCenterZ : chunkZ * 16 + 8; }
        public int getPinWidth() { return pinMaxX - pinMinX + 1; }
        public int getPinDepth() { return pinMaxZ - pinMinZ + 1; }

        public String getLabel() {
            if (isRaided) {
                String tag = switch (raidStatus) {
                    case BLOWN_UP -> "RAIDED-TNT";
                    case FLOODED -> "RAIDED-FLOOD";
                    case EXPOSED -> "RAIDED-DUG";
                    case MINED_OUT -> "RAIDED-MINED";
                    case SCATTERED -> "RAIDED-LOOTED";
                    default -> "RAIDED";
                };
                return tag + " " + raidConfidence + "%";
            }
            if (score >= 300) return "CONFIRMED BASE";
            if (score >= 150) return "PLAYER BASE";
            if (score >= 80) return "LIKELY BASE";
            return "SUS";
        }

        public int getConfidence() {
            // Raided bases get low confidence
            if (isRaided) {
                if (raidConfidence >= 80) return 5;
                if (raidConfidence >= 60) return 15;
                return 25;
            }
            // Surface blocks get LOW confidence regardless of block type
            if (isSurface) {
                if (score >= 150) return 40;
                return 15;
            }
            // Underground = real base
            if (shulkerCount > 0 && deepBlockCount >= 2) return 100;
            if (shulkerCount > 0) return 80;
            if (score >= 300) return 95;
            if (score >= 150) return 85;
            if (score >= 80) return 60;
            return 30;
        }
    }

    /**
     * Queue a chunk for async scanning. Called from chunk load event.
     * ULTRA LIGHTWEIGHT — just adds to queue, returns instantly.
     */
    public void onChunkLoaded(int chunkX, int chunkZ) {
        if (!com.playermod.PlayerMod.enabled) return;

        long key = chunkKey(chunkX, chunkZ);
        if (!scannedChunks.add(key)) return;

        // Just add to queue — no executor submit per chunk
        pendingChunks.add(new int[]{chunkX, chunkZ});

        // Start worker if not running
        if (!workerRunning) {
            workerRunning = true;
            scanExecutor.submit(this::processQueue);
        }
    }

    /**
     * Background worker — processes queued chunks with small delays
     * to avoid hogging CPU. Processes max 4 chunks, then sleeps 50ms.
     */
    private void processQueue() {
        try {
            while (!pendingChunks.isEmpty()) {
                // Process batch of 4
                for (int i = 0; i < 4; i++) {
                    int[] coords = pendingChunks.poll();
                    if (coords == null) break;
                    try {
                        scanChunkAsync(coords[0], coords[1]);
                    } catch (Exception ignored) {}
                }
                // Sleep between batches to not hog CPU
                if (!pendingChunks.isEmpty()) {
                    Thread.sleep(50);
                }
            }
        } catch (Exception ignored) {
        } finally {
            workerRunning = false;
            // Check if more work arrived while we were finishing
            if (!pendingChunks.isEmpty() && !workerRunning) {
                workerRunning = true;
                scanExecutor.submit(this::processQueue);
            }
        }
    }

    /**
     * ACTUAL chunk scanning — runs on BACKGROUND THREAD only.
     * Accesses chunk data through mc.level which is thread-safe for reads.
     */
    private void scanChunkAsync(int chunkX, int chunkZ) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) return;

            LevelChunk chunk;
            try {
                chunk = mc.level.getChunk(chunkX, chunkZ);
            } catch (Exception e) {
                return; // Chunk not loaded anymore
            }
            if (chunk == null) return;

            boolean isNether = false;
            try {
                String dimPath = mc.level.dimension().identifier().getPath();
                isNether = dimPath.contains("nether");
            } catch (Exception e) {
                try {
                    isNether = mc.level.dimension().toString().contains("nether");
                } catch (Exception ignored) {}
            }

            Map<String, Integer> blockCounts = new HashMap<>();
            int definiteTotal = 0;
            int shulkerTotal = 0;
            int supportTotal = 0;
            int villageIndicators = 0;
            int deepBlocks = 0;      // blocks below Y=50
            int surfaceBlocks = 0;   // blocks at or above Y=50
            Set<String> definiteTypes = new HashSet<>();

            SusChunkData pinData = new SusChunkData(chunkX, chunkZ);

            LevelChunkSection[] sections = chunk.getSections();
            int sectionIndex = 0;
            for (LevelChunkSection section : sections) {
                if (section == null || section.hasOnlyAir()) {
                    sectionIndex++;
                    continue;
                }

                int sectionWorldY = chunk.getMinY() + sectionIndex * 16;

                // OPTIMIZATION: skip sections entirely above Y=100
                // Surface stuff = not interesting for base finding
                // (Still scan Y=50-100 but penalize later)

                for (int x = 0; x < 16; x++) {
                    for (int y = 0; y < 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            try {
                                BlockState state = section.getBlockState(x, y, z);
                                if (state.isAir()) continue;

                                String blockName = getBlockName(state);
                                if (blockName == null || blockName.equals("unknown")) continue;

                                int worldX = chunkX * 16 + x;
                                int worldY = sectionWorldY + y;
                                int worldZ = chunkZ * 16 + z;

                                boolean isDeep = worldY < 50;

                                if (SHULKER_BLOCKS.contains(blockName)) {
                                    shulkerTotal++;
                                    blockCounts.merge(blockName, 1, Integer::sum);
                                    pinData.addSusBlock(worldX, worldY, worldZ);
                                    if (isDeep) deepBlocks++; else surfaceBlocks++;
                                } else if (DEFINITE_PLAYER_BLOCKS.contains(blockName)) {
                                    definiteTotal++;
                                    definiteTypes.add(blockName);
                                    blockCounts.merge(blockName, 1, Integer::sum);
                                    pinData.addSusBlock(worldX, worldY, worldZ);
                                    if (isDeep) deepBlocks++; else surfaceBlocks++;

                                    if (VILLAGE_INDICATORS.contains(blockName)) {
                                        villageIndicators++;
                                    }
                                } else if (SUPPORTING_BLOCKS.contains(blockName)) {
                                    supportTotal++;
                                    blockCounts.merge(blockName, 1, Integer::sum);
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                }
                sectionIndex++;
            }

            totalChunksScanned++;

            // STRICT SCORING
            if (shulkerTotal == 0 && definiteTotal < 3) return;
            if (shulkerTotal == 0 && definiteTypes.size() < 2) return;

            double score = 0;
            score += shulkerTotal * 100.0;
            score += definiteTotal * 15.0;

            if (definiteTypes.size() >= 5) score *= 1.5;
            else if (definiteTypes.size() >= 3) score *= 1.2;

            score += Math.min(supportTotal * 0.5, 30);
            if (isNether) score *= 1.3;

            boolean isVillage = false;
            if (villageIndicators >= 3 && shulkerTotal == 0) {
                score *= 0.3;
                isVillage = true;
            }

            // === Y-LEVEL FILTER ===
            // DonutSMP hides players below Y=0, bases are underground.
            // Surface blocks (Y >= 50) are NOT hidden bases — penalize heavily.
            boolean isSurface = (deepBlocks == 0); // ALL sus blocks on surface
            if (isSurface) {
                // Surface-only: probably just someone's surface shulker/chest
                // Reduce score by 90% — only flag if MASSIVE surface base
                score *= 0.1;
            } else if (surfaceBlocks > deepBlocks) {
                // Mostly surface, some underground — mild penalty
                score *= 0.5;
            }
            // Deep blocks = no penalty (this is what we want to find)

            if (score < 50) return;

            // === RAID DETECTION — check if base has been raided ===
            RaidDetector.RaidResult raidResult;
            try {
                raidResult = RaidDetector.analyze(chunkX, chunkZ);
            } catch (Exception e) {
                raidResult = new RaidDetector.RaidResult(RaidDetector.RaidStatus.CLEAN, 0, "error");
            }

            // If raided with high confidence, heavily penalize score
            if (raidResult.isRaided()) {
                if (raidResult.confidence >= 80) {
                    score *= 0.05;  // 95% penalty — almost invisible
                } else if (raidResult.confidence >= 60) {
                    score *= 0.15;  // 85% penalty
                } else {
                    score *= 0.30;  // 70% penalty
                }
            }

            // Re-check after raid penalty
            if (score < 50) return;

            long key = chunkKey(chunkX, chunkZ);
            SusChunkData data = new SusChunkData(chunkX, chunkZ);
            data.definiteCount = definiteTotal;
            data.shulkerCount = shulkerTotal;
            data.supportCount = supportTotal;
            data.score = score;
            data.isNether = isNether;
            data.isVillage = isVillage;
            data.isSurface = isSurface;
            data.deepBlockCount = deepBlocks;
            data.uniqueDefiniteTypes = definiteTypes.size();
            data.blockCounts.putAll(blockCounts);

            // Store raid info
            data.isRaided = raidResult.isRaided();
            data.raidStatus = raidResult.status;
            data.raidConfidence = raidResult.confidence;
            data.raidReason = raidResult.reason;

            data.pinMinX = pinData.pinMinX;
            data.pinMaxX = pinData.pinMaxX;
            data.pinMinZ = pinData.pinMinZ;
            data.pinMaxZ = pinData.pinMaxZ;
            data.pinMinY = pinData.pinMinY;
            data.pinMaxY = pinData.pinMaxY;
            data.hasPinpoint = pinData.hasPinpoint;
            data.finalizePinpoint();

            String topBlock = "unknown";
            int topCount = 0;
            for (var entry : blockCounts.entrySet()) {
                if (entry.getValue() > topCount) {
                    topCount = entry.getValue();
                    topBlock = entry.getKey();
                }
            }
            data.topBlock = topBlock;
            data.topBlockCount = topCount;

            susChunks.put(key, data);
            susChunksFound++;

            if (bestSusChunk == null || score > bestSusChunk.score) {
                bestSusChunk = data;
            }

            // Chat alert — schedule on main thread
            long now = System.currentTimeMillis();
            if (score >= 150 && (now - lastChatAlert) > 10000) {
                lastChatAlert = now;
                final String conf = data.getConfidence() + "%";
                final int bx = data.getBlockX();
                final int bz = data.getBlockZ();
                final String tb = topBlock;
                final int tc = topCount;
                final int dt = definiteTypes.size();
                final boolean raided = data.isRaided;
                final String raidTag = raided ? " \u00a7c[RAIDED:" + data.raidReason + "]" : "";

                // Post chat message to main thread
                Minecraft.getInstance().execute(() -> {
                    try {
                        Minecraft mc2 = Minecraft.getInstance();
                        if (mc2.player != null) {
                            String prefix = raided ? "\u00a78[RAIDED] " : "\u00a7c[BASE] ";
                            mc2.player.sendSystemMessage(
                                net.minecraft.network.chat.Component.literal(
                                    prefix + "\u00a7f" + conf + " \u00a7b" +
                                    bx + ", " + bz +
                                    " \u00a77(" + tb + "x" + tc +
                                    ", " + dt + " types)" + raidTag)
                            );
                        }
                    } catch (Exception ignored) {}
                });
            }

            updateSearchStats();
        } catch (Exception ignored) {}
    }

    private String getBlockName(BlockState state) {
        try {
            var block = state.getBlock();
            var regKey = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
            if (regKey != null) return regKey.getPath();
        } catch (Exception e1) {
            try {
                var holder = state.getBlock().builtInRegistryHolder();
                if (holder != null) {
                    var key = holder.key();
                    if (key != null) return key.identifier().getPath();
                }
            } catch (Exception ignored) {}
        }
        return "unknown";
    }

    private void updateSearchStats() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;
            int renderDist = mc.options.renderDistance().get();
            int totalPossible = (renderDist * 2 + 1) * (renderDist * 2 + 1);
            searchPercentage = Math.min(100, (totalChunksScanned * 100.0) / Math.max(1, totalPossible));
            if (bestSusChunk != null) {
                double dx = bestSusChunk.getBlockX() - mc.player.getX();
                double dz = bestSusChunk.getBlockZ() - mc.player.getZ();
                searchDistance = (int) Math.sqrt(dx * dx + dz * dz);
            }
        } catch (Exception ignored) {}
    }

    public String getDirectionArrow() {
        if (bestSusChunk == null) return "";
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return "";
        double dx = bestSusChunk.getBlockX() - mc.player.getX();
        double dz = bestSusChunk.getBlockZ() - mc.player.getZ();
        double angle = Math.toDegrees(Math.atan2(dz, dx));
        if (angle < 0) angle += 360;
        if (angle < 22.5 || angle >= 337.5) return "E \u2192";
        if (angle < 67.5) return "SE \u2198";
        if (angle < 112.5) return "S \u2193";
        if (angle < 157.5) return "SW \u2199";
        if (angle < 202.5) return "W \u2190";
        if (angle < 247.5) return "NW \u2196";
        if (angle < 292.5) return "N \u2191";
        return "NE \u2197";
    }

    public String getFlyInstruction() {
        if (bestSusChunk == null) return "Fly around to scan";
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return "";
        double dx = bestSusChunk.getBlockX() - mc.player.getX();
        double dz = bestSusChunk.getBlockZ() - mc.player.getZ();
        double angle = Math.toDegrees(Math.atan2(dz, dx));
        if (angle < 0) angle += 360;
        String dir;
        if (angle < 22.5 || angle >= 337.5) dir = "East";
        else if (angle < 67.5) dir = "Southeast";
        else if (angle < 112.5) dir = "South";
        else if (angle < 157.5) dir = "Southwest";
        else if (angle < 202.5) dir = "West";
        else if (angle < 247.5) dir = "Northwest";
        else if (angle < 292.5) dir = "North";
        else dir = "Northeast";
        return (int) searchPercentage + "% searched, fly " + dir;
    }

    /**
     * Scan nearby chunks — ASYNC. No main thread lag.
     */
    public void scan() {
        scanExecutor.submit(() -> {
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc.level == null || mc.player == null) return;
                int pcx = (int)(mc.player.getX()) >> 4;
                int pcz = (int)(mc.player.getZ()) >> 4;
                int radius = Math.min(mc.options.renderDistance().get(), 8);
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        int cx = pcx + dx;
                        int cz = pcz + dz;
                        long key = chunkKey(cx, cz);
                        if (!scannedChunks.contains(key)) {
                            scanChunkAsync(cx, cz);
                        }
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    public void resetAll() {
        susChunks.clear();
        scannedChunks.clear();
        totalChunksScanned = 0;
        susChunksFound = 0;
        bestSusChunk = null;
        searchPercentage = 0;
        searchDistance = 0;
    }

    public Map<Long, SusChunkData> getSusChunks() { return susChunks; }
    public int getTotalScanned() { return totalChunksScanned; }
    public int getSusCount() { return susChunksFound; }
    public SusChunkData getBestSusChunk() { return bestSusChunk; }
    public double getSearchPercentage() { return searchPercentage; }
    public int getSearchDistance() { return searchDistance; }
    public long getWorldSeed() { return worldSeed; }
    public void setWorldSeed(long seed) { this.worldSeed = seed; }

    public List<SusChunkData> getTopSusChunks(int n) {
        return susChunks.values().stream()
            .sorted((a, b) -> Double.compare(b.score, a.score))
            .limit(n)
            .toList();
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
}
