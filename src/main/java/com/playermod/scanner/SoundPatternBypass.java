package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SoundPatternBypass v1.0 — UNIQUE PATTERN RECOGNITION
 *
 * Goes beyond simple sound detection (PacketPlayerFinder).
 * Analyzes PATTERNS of sounds over time to detect:
 *
 * 1. AUTOMATED FARMS — periodic piston/dropper/hopper sounds
 *    (piston every X ticks = redstone clock farm)
 * 2. STORAGE SYSTEMS — repeated chest open/close in same area
 *    (sorting system = chest sounds every few seconds)
 * 3. MOB FARMS — repeated mob hurt/death sounds from same location
 *    (mob grinder = constant death sounds)
 * 4. PLAYER ACTIVITY — varied sounds from same area over time
 *    (walking + breaking + placing = active player)
 * 5. VILLAGER TRADING — villager trade sounds + happy/angry
 *    (trading hall = repeated villager sounds)
 * 6. XP FARMS — bottle/orb sounds with mob death
 *
 * Key insight: Individual sounds can be ambient noise.
 * But REPEATED PATTERNS of specific sounds from the SAME LOCATION
 * over time = definite player-built contraption.
 *
 * Server CANNOT filter game sounds without breaking the game.
 */
public class SoundPatternBypass {

    private static final SoundPatternBypass INSTANCE = new SoundPatternBypass();
    public static SoundPatternBypass getInstance() { return INSTANCE; }

    // Sound events per area (32x32 block grid cells)
    private final Map<Long, AreaSoundData> areaData = new HashMap<>();
    private final List<SoundPatternDetection> detections = new CopyOnWriteArrayList<>();

    // Detection windows
    private static final long WINDOW_MS = 60_000;         // 1 minute analysis window
    private static final long EXPIRE_MS = 180_000;        // 3 minute expiry
    private static final double SELF_IGNORE_DIST = 8.0;
    private static final int GRID_SIZE = 32;              // 32 block grid cells

    // Pattern definitions
    private static final int FARM_MIN_REPEATS = 4;        // 4+ same sound = farm
    private static final double FARM_REGULARITY = 0.3;    // 30% variance = regular timing
    private static final int STORAGE_MIN_CHEST = 3;       // 3+ chest sounds = storage
    private static final int MOB_FARM_MIN_DEATHS = 3;     // 3+ mob deaths = grinder
    private static final int ACTIVITY_MIN_TYPES = 3;      // 3+ different sound types = active player

    /**
     * Called from mixin when a sound packet arrives.
     */
    public void onSoundPacket(double x, double y, double z, String soundId) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        // Ignore sounds near self
        double dist = Math.sqrt(
            (mc.player.getX() - x) * (mc.player.getX() - x) +
            (mc.player.getY() - y) * (mc.player.getY() - y) +
            (mc.player.getZ() - z) * (mc.player.getZ() - z)
        );
        if (dist < SELF_IGNORE_DIST) return;

        // Categorize sound
        String category = categorizeSound(soundId);
        if (category == null) return;

        // Map to grid cell
        int gx = (int) Math.floor(x) / GRID_SIZE;
        int gz = (int) Math.floor(z) / GRID_SIZE;
        long key = ((long) gx << 32) | (gz & 0xFFFFFFFFL);

        AreaSoundData area = areaData.computeIfAbsent(key,
            k -> new AreaSoundData(gx * GRID_SIZE + GRID_SIZE / 2, gz * GRID_SIZE + GRID_SIZE / 2));
        area.addSound(category, y, System.currentTimeMillis());
    }

    /**
     * Analyze accumulated sounds for patterns.
     */
    public void scan() {
        detections.clear();
        long now = System.currentTimeMillis();

        // Clean expired data
        areaData.values().removeIf(d -> now - d.lastSeen > EXPIRE_MS);

        for (AreaSoundData area : areaData.values()) {
            area.cleanOld(now - WINDOW_MS);
            if (area.totalSounds < 3) continue;

            // Check for each pattern type
            SoundPatternDetection det = analyzeArea(area, now);
            if (det != null && det.score >= 10) {
                detections.add(det);
            }
        }

        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    private SoundPatternDetection analyzeArea(AreaSoundData area, long now) {
        SoundPatternDetection det = new SoundPatternDetection();
        det.centerX = area.centerX;
        det.centerZ = area.centerZ;
        det.centerY = area.avgY;
        det.chunkX = (int) Math.floor(area.centerX) >> 4;
        det.chunkZ = (int) Math.floor(area.centerZ) >> 4;
        det.score = 0;
        det.soundCount = area.totalSounds;

        List<String> patterns = new ArrayList<>();
        boolean highConf = false;

        // === PATTERN 1: AUTOMATED FARM (periodic same-sound) ===
        for (var entry : area.soundTimestamps.entrySet()) {
            String cat = entry.getKey();
            List<Long> times = entry.getValue();
            if (times.size() >= FARM_MIN_REPEATS) {
                // Check regularity — calculate intervals between consecutive sounds
                List<Long> intervals = new ArrayList<>();
                for (int i = 1; i < times.size(); i++) {
                    intervals.add(times.get(i) - times.get(i - 1));
                }
                if (!intervals.isEmpty()) {
                    double meanInterval = intervals.stream().mapToLong(l -> l).average().orElse(0);
                    if (meanInterval > 0) {
                        double variance = 0;
                        for (long interval : intervals) {
                            variance += (interval - meanInterval) * (interval - meanInterval);
                        }
                        variance /= intervals.size();
                        double coeffVar = Math.sqrt(variance) / meanInterval;

                        if (coeffVar <= FARM_REGULARITY && meanInterval < 10000) {
                            // Regular timing = automated!
                            patterns.add("AUTO_" + cat);
                            det.score += 25 + times.size() * 3;
                            highConf = true;
                        } else if (times.size() >= FARM_MIN_REPEATS * 2) {
                            // Many repeats even if not perfectly regular
                            patterns.add("REPEAT_" + cat);
                            det.score += 15;
                        }
                    }
                }
            }
        }

        // === PATTERN 2: STORAGE SYSTEM (chest sounds) ===
        int chestCount = area.getCategoryCount("CHEST");
        if (chestCount >= STORAGE_MIN_CHEST) {
            patterns.add("STORAGE");
            det.score += 10 + chestCount * 3;
            highConf = true;
        }

        // === PATTERN 3: MOB FARM (death sounds) ===
        int deathCount = area.getCategoryCount("MOB_DEATH");
        int hurtCount = area.getCategoryCount("MOB_HURT");
        if (deathCount >= MOB_FARM_MIN_DEATHS) {
            patterns.add("MOB_GRINDER");
            det.score += 20 + deathCount * 4;
            highConf = true;
        } else if (hurtCount >= 5) {
            patterns.add("MOB_FARM");
            det.score += 15;
        }

        // === PATTERN 4: ACTIVE PLAYER (varied sounds) ===
        if (area.soundTimestamps.size() >= ACTIVITY_MIN_TYPES) {
            patterns.add("ACTIVE_PLAYER");
            det.score += 15 + area.soundTimestamps.size() * 2;
            highConf = true;
        }

        // === PATTERN 5: VILLAGER TRADING ===
        int villagerCount = area.getCategoryCount("VILLAGER");
        int tradeCount = area.getCategoryCount("TRADE");
        if (villagerCount >= 3 || tradeCount >= 2) {
            patterns.add("TRADING_HALL");
            det.score += 20;
            highConf = true;
        }

        // === PATTERN 6: XP FARM ===
        int xpCount = area.getCategoryCount("XP");
        if (xpCount >= 2 && deathCount >= 2) {
            patterns.add("XP_FARM");
            det.score += 25;
            highConf = true;
        }

        // === PATTERN 7: REDSTONE (piston sounds) ===
        int pistonCount = area.getCategoryCount("PISTON");
        int redstoneCount = area.getCategoryCount("REDSTONE");
        if (pistonCount >= 3 || redstoneCount >= 3) {
            patterns.add("REDSTONE");
            det.score += 15 + pistonCount * 3;
            highConf = true;
        }

        // === PATTERN 8: UNDERGROUND (sounds below Y=0) ===
        if (area.avgY < 0) {
            det.score *= 2; // Double score for underground sounds
            patterns.add("UNDERGROUND");
        } else if (area.avgY < 40) {
            det.score = (int)(det.score * 1.5);
        }

        if (patterns.isEmpty()) return null;

        det.highConf = highConf;
        det.patterns = patterns;

        // Build label from most significant pattern
        if (patterns.contains("AUTO_PISTON") || patterns.contains("AUTO_REDSTONE")) {
            det.label = "AUTO FARM";
        } else if (patterns.contains("MOB_GRINDER")) {
            det.label = "MOB GRINDER";
        } else if (patterns.contains("XP_FARM")) {
            det.label = "XP FARM";
        } else if (patterns.contains("TRADING_HALL")) {
            det.label = "TRADING HALL";
        } else if (patterns.contains("STORAGE")) {
            det.label = "STORAGE SYS";
        } else if (patterns.contains("ACTIVE_PLAYER")) {
            det.label = "ACTIVE PLAYER";
        } else if (patterns.contains("REDSTONE")) {
            det.label = "REDSTONE";
        } else {
            det.label = "SOUND PATTERN";
        }

        if (patterns.contains("UNDERGROUND")) {
            det.label = "DEEP " + det.label;
        }

        det.detail = String.join("+", patterns);
        return det;
    }

    private String categorizeSound(String soundId) {
        if (soundId == null) return null;
        String s = soundId.toLowerCase();

        // Piston / Redstone
        if (s.contains("piston")) return "PISTON";
        if (s.contains("redstone") || s.contains("comparator") || s.contains("repeater")) return "REDSTONE";
        if (s.contains("dispenser") || s.contains("dropper")) return "REDSTONE";

        // Chest / Storage
        if (s.contains("chest") || s.contains("barrel") || s.contains("shulker")) return "CHEST";
        if (s.contains("hopper")) return "REDSTONE";

        // Mob death/hurt
        if (s.contains("death") || s.contains("die")) return "MOB_DEATH";
        if (s.contains("hurt") || s.contains("damage")) return "MOB_HURT";

        // Villager
        if (s.contains("villager")) {
            if (s.contains("trade") || s.contains("yes") || s.contains("celebrate")) return "TRADE";
            return "VILLAGER";
        }

        // XP / Leveling
        if (s.contains("experience") || s.contains("orb") || s.contains("level")) return "XP";

        // Player sounds
        if (s.contains("step") && !s.contains("ambient")) return "FOOTSTEP";
        if (s.contains("eat") || s.contains("drink") || s.contains("burp")) return "EAT";
        if (s.contains("anvil")) return "ANVIL";
        if (s.contains("enchant")) return "ENCHANT";
        if (s.contains("brew")) return "BREW";
        if (s.contains("furnace") || s.contains("blast") || s.contains("smoker")) return "FURNACE";
        if (s.contains("grindstone")) return "GRINDSTONE";
        if (s.contains("loom")) return "LOOM";
        if (s.contains("stonecutter")) return "STONECUTTER";
        if (s.contains("smithing")) return "SMITHING";

        // Block interaction
        if (s.contains("door") || s.contains("gate") || s.contains("trapdoor")) return "DOOR";
        if (s.contains("lever") || s.contains("button") || s.contains("pressure")) return "SWITCH";
        if (s.contains("note_block")) return "NOTE_BLOCK";
        if (s.contains("bell")) return "BELL";
        if (s.contains("beacon")) return "BEACON";
        if (s.contains("respawn_anchor")) return "RESPAWN";

        // Campfire
        if (s.contains("campfire")) return "CAMPFIRE";

        // Minecart
        if (s.contains("minecart")) return "MINECART";

        // TNT
        if (s.contains("tnt") || s.contains("explode")) return "EXPLOSION";

        // Fishing
        if (s.contains("fishing") || s.contains("bobber")) return "FISHING";

        // Ignore pure ambient/weather/music
        if (s.contains("ambient") || s.contains("music") || s.contains("weather")
            || s.contains("thunder") || s.contains("rain") || s.contains("wind")) return null;

        return null;
    }

    public void resetAll() {
        areaData.clear();
        detections.clear();
    }

    public List<SoundPatternDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }

    // ======= DATA CLASSES =======

    static class AreaSoundData {
        final double centerX, centerZ;
        final Map<String, List<Long>> soundTimestamps = new HashMap<>();
        int totalSounds = 0;
        double avgY = 64;
        double sumY = 0;
        int yCount = 0;
        long lastSeen = System.currentTimeMillis();

        AreaSoundData(double cx, double cz) {
            this.centerX = cx;
            this.centerZ = cz;
        }

        void addSound(String category, double y, long timestamp) {
            soundTimestamps.computeIfAbsent(category, k -> new ArrayList<>()).add(timestamp);
            totalSounds++;
            sumY += y;
            yCount++;
            avgY = sumY / yCount;
            lastSeen = timestamp;
        }

        void cleanOld(long cutoff) {
            int removed = 0;
            for (var list : soundTimestamps.values()) {
                int before = list.size();
                list.removeIf(t -> t < cutoff);
                removed += before - list.size();
            }
            soundTimestamps.entrySet().removeIf(e -> e.getValue().isEmpty());
            totalSounds -= removed;
            if (totalSounds < 0) totalSounds = 0;
        }

        int getCategoryCount(String category) {
            List<Long> times = soundTimestamps.get(category);
            return times != null ? times.size() : 0;
        }
    }

    public static class SoundPatternDetection {
        public int chunkX, chunkZ;
        public double centerX, centerY, centerZ;
        public int score;
        public int soundCount;
        public String label;
        public String detail;
        public List<String> patterns;
        public boolean highConf;
    }
}
