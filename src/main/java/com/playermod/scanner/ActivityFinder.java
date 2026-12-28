package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ActivityFinder — Finds ALL signs of player activity underground.
 * Like Vasty's "Activity Finder" — every RTP flags a base.
 *
 * Scans loaded chunks for non-natural blocks below Y=40:
 *   - Storage: chests, barrels, shulkers, hoppers, etc.
 *   - Crafting: furnaces, crafting tables, anvils, brewing stands, enchanting tables
 *   - Lighting: torches, lanterns, glowstone, sea lanterns
 *   - Building: placed stone, bricks, concrete, wool, glass, stairs, slabs
 *   - Redstone: repeaters, comparators, pistons, observers, dispensers, droppers
 *   - Farming: farmland, composters, beehives, campfires
 *   - Rails: rails, powered rails, detector rails, activator rails
 *   - Other: ladders, signs, beds, doors, trapdoors, item frames, armor stands
 *
 * Each chunk gets a score based on what was found.
 */
public class ActivityFinder {

    private static final ActivityFinder INSTANCE = new ActivityFinder();
    public static ActivityFinder getInstance() { return INSTANCE; }

    private final List<ActivityDetection> detections = new CopyOnWriteArrayList<>();
    private final Set<Long> scannedChunks = Collections.synchronizedSet(new HashSet<>());
    private int totalChunksScanned = 0;
    private int totalDetections = 0;

    private static final int SCAN_RADIUS = 8;
    private static final int SCAN_MAX_Y = 40; // only underground

    // HIGH VALUE = strong player indicator
    private static final Set<String> HIGH_VALUE = Set.of(
        "chest", "trapped_chest", "barrel", "ender_chest",
        "shulker_box", "white_shulker_box", "orange_shulker_box", "magenta_shulker_box",
        "light_blue_shulker_box", "yellow_shulker_box", "lime_shulker_box", "pink_shulker_box",
        "gray_shulker_box", "light_gray_shulker_box", "cyan_shulker_box", "purple_shulker_box",
        "blue_shulker_box", "brown_shulker_box", "green_shulker_box", "red_shulker_box",
        "black_shulker_box", "hopper", "brewing_stand", "enchanting_table",
        "beacon", "conduit", "respawn_anchor", "lodestone"
    );

    // MEDIUM = player-placed utility blocks
    private static final Set<String> MEDIUM_VALUE = Set.of(
        "furnace", "blast_furnace", "smoker", "crafting_table",
        "anvil", "chipped_anvil", "damaged_anvil", "smithing_table",
        "cartography_table", "fletching_table", "loom", "stonecutter",
        "grindstone", "lectern", "composter", "bee_nest", "beehive",
        "campfire", "soul_campfire", "jukebox", "note_block",
        "dropper", "dispenser", "observer", "piston", "sticky_piston",
        "repeater", "comparator", "daylight_detector", "target",
        "tnt", "tripwire_hook"
    );

    // LOW = placed blocks (lighting, building, rails)
    private static final Set<String> LOW_VALUE = Set.of(
        "torch", "wall_torch", "soul_torch", "soul_wall_torch",
        "lantern", "soul_lantern", "glowstone", "sea_lantern",
        "shroomlight", "end_rod", "redstone_lamp",
        "ladder", "scaffolding", "chain",
        "rail", "powered_rail", "detector_rail", "activator_rail",
        "farmland", "iron_bars"
    );

    private static boolean isPlayerBlock(String name) {
        if (HIGH_VALUE.contains(name)) return true;
        if (MEDIUM_VALUE.contains(name)) return true;
        if (LOW_VALUE.contains(name)) return true;
        if (name.contains("shulker_box")) return true;
        if (name.contains("sign") && !name.equals("design")) return true;
        if (name.contains("bed") && !name.equals("bedrock")) return true;
        if (name.contains("door") && !name.equals("trapdoor")) return true;
        if (name.contains("trapdoor")) return true;
        if (name.contains("fence_gate")) return true;
        if (name.contains("glass") && !name.equals("tinted_glass")) return true;
        if (name.contains("concrete") && !name.contains("powder")) return true;
        if (name.contains("wool")) return true;
        if (name.contains("carpet")) return true;
        if (name.contains("banner")) return true;
        if (name.contains("candle")) return true;
        if (name.contains("button")) return true;
        if (name.contains("pressure_plate")) return true;
        if (name.contains("lever")) return true;
        return false;
    }

    private static int getBlockValue(String name) {
        if (HIGH_VALUE.contains(name) || name.contains("shulker_box")) return 15;
        if (MEDIUM_VALUE.contains(name)) return 8;
        if (LOW_VALUE.contains(name)) return 3;
        return 2; // other player blocks
    }

    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        ClientLevel level = mc.level;
        int playerCX = mc.player.chunkPosition().x();
        int playerCZ = mc.player.chunkPosition().z();

        for (int cx = playerCX - SCAN_RADIUS; cx <= playerCX + SCAN_RADIUS; cx++) {
            for (int cz = playerCZ - SCAN_RADIUS; cz <= playerCZ + SCAN_RADIUS; cz++) {
                long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                if (scannedChunks.contains(key)) continue;

                try {
                    LevelChunk chunk = level.getChunk(cx, cz);
                    if (chunk == null) continue;
                    scannedChunks.add(key);
                    totalChunksScanned++;

                    scanChunk(chunk, cx, cz, level);
                } catch (Exception ignored) {}
            }
        }
    }

    private void scanChunk(LevelChunk chunk, int cx, int cz, ClientLevel level) {
        int totalValue = 0;
        int highCount = 0;
        int medCount = 0;
        int lowCount = 0;
        int totalBlocks = 0;
        double avgX = 0, avgY = 0, avgZ = 0;
        List<String> foundTypes = new ArrayList<>();

        // Raid detection counters
        int airInBaseSections = 0;
        int solidInBaseSections = 0;
        int waterLavaInBase = 0;

        int minSection = level.getMinSectionY();

        for (int sectionIdx = 0; sectionIdx < level.getSectionsCount(); sectionIdx++) {
            int sectionY = minSection + sectionIdx;
            int baseY = sectionY * 16;

            // Only scan underground
            if (baseY >= SCAN_MAX_Y) continue;

            try {
                LevelChunkSection section = chunk.getSection(sectionIdx);
                if (section == null || section.hasOnlyAir()) continue;

                boolean sectionHasPlayerBlocks = false;
                int secAir = 0, secSolid = 0, secWater = 0;

                for (int x = 0; x < 16; x++) {
                    for (int y = 0; y < 16; y++) {
                        int worldY = baseY + y;
                        if (worldY >= SCAN_MAX_Y) continue;

                        for (int z = 0; z < 16; z++) {
                            try {
                                var state = section.getBlockState(x, y, z);
                                if (state == null) continue;

                                if (state.isAir()) {
                                    secAir++;
                                    continue;
                                }

                                var block = state.getBlock();
                                var regKey = BuiltInRegistries.BLOCK.getKey(block);
                                if (regKey == null) { secSolid++; continue; }
                                String name = regKey.getPath();

                                // Count fluids (raid indicator: flooding)
                                if (name.equals("water") || name.equals("lava")
                                    || name.equals("flowing_water") || name.equals("flowing_lava")) {
                                    secWater++;
                                    secSolid++;
                                    continue;
                                }

                                secSolid++;

                                if (isPlayerBlock(name)) {
                                    sectionHasPlayerBlocks = true;
                                    int val = getBlockValue(name);
                                    totalValue += val;
                                    totalBlocks++;

                                    if (HIGH_VALUE.contains(name) || name.contains("shulker_box")) highCount++;
                                    else if (MEDIUM_VALUE.contains(name)) medCount++;
                                    else lowCount++;

                                    avgX += cx * 16 + x;
                                    avgY += worldY;
                                    avgZ += cz * 16 + z;

                                    if (foundTypes.size() < 8 && !foundTypes.contains(name)) {
                                        foundTypes.add(name);
                                    }
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                }

                // Track air/solid only for sections with player blocks
                if (sectionHasPlayerBlocks) {
                    airInBaseSections += secAir;
                    solidInBaseSections += secSolid;
                    waterLavaInBase += secWater;
                }
            } catch (Exception ignored) {}
        }

        // Need at least 2 player blocks to flag
        if (totalBlocks < 2) return;

        // === RAID DETECTION ===
        int totalInSections = airInBaseSections + solidInBaseSections;
        double airRatio = totalInSections > 0 ? (double) airInBaseSections / totalInSections : 0;

        boolean raided = false;
        String raidReason = "";

        // High air ratio = blown up / mined out (normal underground: 5-15%, room: 20-35%, raided: 50%+)
        if (airRatio > 0.50) {
            raided = true;
            raidReason = "BLOWN_UP";
        }
        // Massive water/lava flooding at base level = griefed
        if (waterLavaInBase > 25) {
            raided = true;
            raidReason = "FLOODED";
        }

        // Check for vertical exposure: sample columns above base,
        // if many are open to sky = exposed from above = raided
        if (!raided && totalBlocks > 0) {
            int exposedColumns = 0;
            int sampledColumns = 0;
            int baseAvgY = (int)(avgY / totalBlocks);
            for (int sx = 2; sx < 16; sx += 4) {
                for (int sz = 2; sz < 16; sz += 4) {
                    sampledColumns++;
                    int consecutiveAir = 0;
                    for (int checkY = baseAvgY; checkY < baseAvgY + 40 && checkY < 120; checkY++) {
                        try {
                            var pos = new net.minecraft.core.BlockPos(cx * 16 + sx, checkY, cz * 16 + sz);
                            var bs = level.getBlockState(pos);
                            if (bs != null && bs.isAir()) consecutiveAir++;
                            else consecutiveAir = 0;
                        } catch (Exception e) { break; }
                    }
                    if (consecutiveAir >= 15) exposedColumns++;
                }
            }
            // If 3+ of 16 sampled columns are exposed = raided (dug/blown open)
            if (exposedColumns >= 3) {
                raided = true;
                raidReason = "EXPOSED";
            }
        }

        // Skip raided bases entirely
        if (raided) return;

        avgX /= totalBlocks;
        avgY /= totalBlocks;
        avgZ /= totalBlocks;

        ActivityDetection det = new ActivityDetection();
        det.chunkX = cx;
        det.chunkZ = cz;
        det.centerX = avgX;
        det.centerY = avgY;
        det.centerZ = avgZ;
        det.totalBlocks = totalBlocks;
        det.highCount = highCount;
        det.medCount = medCount;
        det.lowCount = lowCount;
        det.foundTypes = foundTypes;

        // Score: weighted sum, capped at 100
        det.score = Math.min(100, totalValue);

        // Label
        if (highCount >= 10) det.label = "MEGA BASE";
        else if (highCount >= 5) det.label = "BASE FOUND";
        else if (highCount >= 2) det.label = "PLAYER BASE";
        else if (totalBlocks >= 10) det.label = "ACTIVITY";
        else if (medCount >= 2) det.label = "UTILITY";
        else if (totalBlocks >= 3) det.label = "TRACES";
        else det.label = "MINOR";

        detections.add(det);
        totalDetections++;
        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    public void resetAll() {
        detections.clear();
        scannedChunks.clear();
        totalChunksScanned = 0;
        totalDetections = 0;
    }

    public List<ActivityDetection> getDetections() { return detections; }
    public int getTotalChunksScanned() { return totalChunksScanned; }
    public int getTotalDetections() { return totalDetections; }

    public ActivityDetection getBestDetection() {
        return detections.isEmpty() ? null : detections.get(0);
    }

    public double getDistanceTo(double playerX, double playerZ, ActivityDetection det) {
        double dx = det.centerX - playerX;
        double dz = det.centerZ - playerZ;
        return Math.sqrt(dx * dx + dz * dz);
    }

    public static class ActivityDetection {
        public int chunkX, chunkZ;
        public double centerX, centerY, centerZ;
        public int totalBlocks;
        public int highCount, medCount, lowCount;
        public int score;
        public String label;
        public List<String> foundTypes = new ArrayList<>();
    }
}
