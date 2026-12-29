package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * PacketPlayerFinder v1.0 — Real Player Detection via Packet Analysis
 *
 * Intercepts packets that LEAK player positions:
 *   - Sound packets (footsteps, block breaking, chest opening)
 *   - Particle packets (sprinting, block break particles)
 *   - Block update packets (player interacting with blocks)
 *   - Entity equipment/metadata packets that slip through render distance
 *
 * Each detection = 1 FLAG
 * Multiple flags in same area = PLAYER FOUND
 * Shows beams pointing to flagged locations
 *
 * Server CANNOT fully hide these packets without breaking game mechanics.
 */
public class PacketPlayerFinder {

    private static final PacketPlayerFinder INSTANCE = new PacketPlayerFinder();
    public static PacketPlayerFinder getInstance() { return INSTANCE; }

    private final List<PlayerFlag> flags = new CopyOnWriteArrayList<>();
    private final List<PlayerCluster> clusters = new CopyOnWriteArrayList<>();
    private PlayerCluster bestCluster = null;
    private int totalFlags = 0;
    private boolean active = false;

    // Merge flags within 32 blocks of each other
    private static final double MERGE_DISTANCE = 32.0;
    // Flags expire after 60 seconds
    private static final long FLAG_EXPIRE_MS = 60_000;
    // Minimum flags to consider a cluster as "player found"
    private static final int MIN_FLAGS_PLAYER = 2;

    /**
     * Called from mixin when a sound packet arrives.
     * Filters for player-caused sounds vs ambient/natural.
     * v54: Also feeds PresenceFinder for aggregated detection.
     */
    public void onSoundPacket(double x, double y, double z, String soundId) {
        if (!active) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        // Ignore sounds from ourselves (within 5 blocks)
        double dist = mc.player.position().distanceTo(new Vec3(x, y, z));
        if (dist < 5) return;

        // Categorize sound
        String category = categorizeSoundFlag(soundId);
        if (category == null) return; // Not a player sound

        addFlag(x, y, z, "SOUND", category + " (" + getShortSoundName(soundId) + ")");

        // v54: Feed PresenceFinder
        PresenceFinder.SignalType sigType = switch (category) {
            case "FOOTSTEP", "SWIM" -> PresenceFinder.SignalType.SOUND_FOOTSTEP;
            case "CHEST_OPEN", "CHEST_CLOSE" -> PresenceFinder.SignalType.SOUND_CHEST;
            case "DOOR" -> PresenceFinder.SignalType.SOUND_DOOR;
            case "EAT" -> PresenceFinder.SignalType.SOUND_EAT;
            case "COMBAT" -> PresenceFinder.SignalType.SOUND_COMBAT;
            case "BREAK", "PLACE" -> PresenceFinder.SignalType.BLOCK_BREAK;
            default -> PresenceFinder.SignalType.SOUND_FOOTSTEP;
        };
        PresenceFinder.getInstance().onPlayerSignal(x, y, z, sigType,
            category + " (" + getShortSoundName(soundId) + ")");
    }

    /**
     * Called from mixin when a particle packet arrives.
     * Player-caused particles: sprinting, block breaking, etc.
     * v54: Also feeds PresenceFinder.
     */
    public void onParticlePacket(double x, double y, double z, String particleType) {
        if (!active) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        double dist = mc.player.position().distanceTo(new Vec3(x, y, z));
        if (dist < 5) return;

        String category = categorizeParticleFlag(particleType);
        if (category == null) return;

        addFlag(x, y, z, "PARTICLE", category);

        // v54: Feed PresenceFinder
        PresenceFinder.SignalType sigType = switch (category) {
            case "SPRINT" -> PresenceFinder.SignalType.PARTICLE_SPRINT;
            case "BLOCK_BREAK" -> PresenceFinder.SignalType.PARTICLE_BREAK;
            case "CAMPFIRE" -> PresenceFinder.SignalType.PARTICLE_CAMPFIRE;
            case "PORTAL" -> PresenceFinder.SignalType.PARTICLE_PORTAL;
            default -> PresenceFinder.SignalType.PARTICLE_SPRINT;
        };
        PresenceFinder.getInstance().onPlayerSignal(x, y, z, sigType, "Particle: " + category);
    }

    /**
     * Called from mixin when a block update packet arrives.
     * Player interactions cause block updates.
     * v54: Also feeds PresenceFinder.
     */
    public void onBlockUpdate(int x, int y, int z, String blockName, String previousBlock) {
        if (!active) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        double dist = mc.player.position().distanceTo(new Vec3(x, y, z));
        if (dist < 5) return;

        PresenceFinder pf = PresenceFinder.getInstance();

        // Block destruction (mining cracks)
        if ("block_destruction".equals(blockName)) {
            addFlag(x, y, z, "BLOCK_BREAK", "Mining detected");
            pf.onPlayerSignal(x, y, z, PresenceFinder.SignalType.BLOCK_DESTRUCTION, "Mining cracks");
            return;
        }

        // Block changed from solid to air = broken
        if (previousBlock != null && !previousBlock.equals("air") && blockName.equals("air")) {
            addFlag(x, y, z, "BLOCK_BREAK", "Block broken");
            pf.onPlayerSignal(x, y, z, PresenceFinder.SignalType.BLOCK_BREAK, "Block broken");
            return;
        }

        // Block placed
        if (previousBlock != null && previousBlock.equals("air") && !blockName.equals("air")) {
            addFlag(x, y, z, "BLOCK_PLACE", "Block placed: " + blockName);
            pf.onPlayerSignal(x, y, z, PresenceFinder.SignalType.BLOCK_PLACE, "Placed: " + blockName);
            return;
        }

        // Door/trapdoor toggled
        if (blockName.contains("door") || blockName.contains("gate") || blockName.contains("trapdoor")) {
            addFlag(x, y, z, "INTERACT", "Door/gate opened");
            pf.onPlayerSignal(x, y, z, PresenceFinder.SignalType.BLOCK_INTERACT, "Door/gate toggled");
            return;
        }

        // Chest/barrel opened (block state change)
        if (blockName.equals("chest") || blockName.equals("trapped_chest")
            || blockName.equals("ender_chest") || blockName.equals("barrel")
            || blockName.equals("shulker_box")) {
            addFlag(x, y, z, "INTERACT", "Container opened");
            pf.onPlayerSignal(x, y, z, PresenceFinder.SignalType.SOUND_CHEST, "Container interaction");
        }
    }

    /**
     * Called from mixin when entity packet arrives from beyond normal render.
     * Only flag PLAYER-RELATED entities — ignore common natural mob spawns.
     */
    public void onEntityPacket(double x, double y, double z, String entityType, int entityId) {
        if (!active) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        // Ignore common natural mobs — these spawn everywhere and are NOT player indicators
        if (isNaturalMob(entityType)) return;

        double dist = mc.player.position().distanceTo(new Vec3(x, y, z));
        if (dist < 5) return;

        // Only flag if entity appears far away (beyond our normal render)
        if (dist > 48) {
            addFlag(x, y, z, "ENTITY", "Far entity: " + entityType + " id:" + entityId);
        }
    }

    /**
     * Returns true for mobs that spawn naturally and do NOT indicate player activity.
     */
    private boolean isNaturalMob(String type) {
        if (type == null) return false;
        String t = type.toLowerCase();
        // Hostile mobs — spawn in dark caves naturally
        if (t.equals("skeleton") || t.equals("zombie") || t.equals("spider")
            || t.equals("creeper") || t.equals("enderman") || t.equals("witch")
            || t.equals("slime") || t.equals("phantom") || t.equals("drowned")
            || t.equals("stray") || t.equals("husk") || t.equals("cave_spider")
            || t.equals("silverfish") || t.equals("zombified_piglin")
            || t.equals("magma_cube") || t.equals("ghast") || t.equals("blaze")
            || t.equals("wither_skeleton") || t.equals("piglin")
            || t.equals("hoglin") || t.equals("zoglin") || t.equals("guardian")
            || t.equals("elder_guardian") || t.equals("warden") || t.equals("breeze")
            || t.equals("bogged")) return true;

        // Passive mobs — spawn naturally on surface/caves
        if (t.equals("bat") || t.equals("chicken") || t.equals("cow")
            || t.equals("pig") || t.equals("sheep") || t.equals("rabbit")
            || t.equals("squid") || t.equals("glow_squid") || t.equals("cod")
            || t.equals("salmon") || t.equals("tropical_fish") || t.equals("pufferfish")
            || t.equals("dolphin") || t.equals("turtle") || t.equals("frog")
            || t.equals("tadpole") || t.equals("goat") || t.equals("fox")
            || t.equals("wolf") || t.equals("ocelot") || t.equals("parrot")
            || t.equals("armadillo")) return true;

        // Things that indicate player activity: item, item_frame, armor_stand,
        // boat, minecart, tnt, falling_block, etc. — these return false
        return false;
    }

    private void addFlag(double x, double y, double z, String type, String detail) {
        PlayerFlag flag = new PlayerFlag();
        flag.x = x;
        flag.y = y;
        flag.z = z;
        flag.type = type;
        flag.detail = detail;
        flag.timestamp = System.currentTimeMillis();
        flags.add(flag);
        totalFlags++;

        // Recalculate clusters
        recalculate();
    }

    private String categorizeSoundFlag(String soundId) {
        if (soundId == null) return null;
        String s = soundId.toLowerCase();

        // Player movement sounds
        if (s.contains("step") && !s.contains("ambient")) return "FOOTSTEP";
        if (s.contains("swim") || s.contains("splash")) return "SWIM";

        // Block interaction sounds
        if (s.contains("chest") && s.contains("open")) return "CHEST_OPEN";
        if (s.contains("chest") && s.contains("close")) return "CHEST_CLOSE";
        if (s.contains("door") || s.contains("gate")) return "DOOR";
        if (s.contains("anvil")) return "ANVIL";
        if (s.contains("enchant")) return "ENCHANT";
        if (s.contains("brew")) return "BREWING";
        if (s.contains("furnace") || s.contains("blast") || s.contains("smoker")) return "FURNACE";

        // Block breaking/placing
        if (s.contains("break") || s.contains("destroy")) return "BREAK";
        if (s.contains("place") || s.contains("hit")) return "PLACE";

        // Player combat
        if (s.contains("hurt") || s.contains("death") || s.contains("attack")) return "COMBAT";

        // Player eating/drinking
        if (s.contains("eat") || s.contains("drink") || s.contains("burp")) return "EAT";

        // Fishing
        if (s.contains("fishing") || s.contains("bobber")) return "FISHING";

        // Ignore ambient, music, weather, animal sounds
        if (s.contains("ambient") || s.contains("music") || s.contains("weather")
            || s.contains("thunder") || s.contains("rain")) return null;

        // Ignore mob idle sounds (not player-caused)
        if (s.contains("zombie.ambient") || s.contains("skeleton.ambient")
            || s.contains("creeper") || s.contains("spider")) return null;

        return null;
    }

    private String categorizeParticleFlag(String particleType) {
        if (particleType == null) return null;
        String p = particleType.toLowerCase();

        if (p.contains("block") || p.contains("crack")) return "BLOCK_BREAK";
        if (p.contains("sprint") || p.contains("poof")) return "SPRINT";
        if (p.contains("smoke") || p.contains("campfire")) return "CAMPFIRE";
        if (p.contains("enchant")) return "ENCHANTING";
        if (p.contains("portal")) return "PORTAL";
        if (p.contains("explosion")) return "EXPLOSION";
        if (p.contains("splash") || p.contains("effect")) return "POTION";
        if (p.contains("fishing")) return "FISHING";
        if (p.contains("flame") || p.contains("lava")) return "FLAME";
        if (p.contains("dust") || p.contains("redstone")) return "REDSTONE";

        return null;
    }

    private String getShortSoundName(String soundId) {
        if (soundId == null) return "?";
        // minecraft:block.chest.open -> chest.open
        int idx = soundId.lastIndexOf(':');
        String s = idx >= 0 ? soundId.substring(idx + 1) : soundId;
        // Keep last 2 parts
        String[] parts = s.split("\\.");
        if (parts.length >= 2) {
            return parts[parts.length - 2] + "." + parts[parts.length - 1];
        }
        return s;
    }

    public void recalculate() {
        // Remove expired flags
        long now = System.currentTimeMillis();
        flags.removeIf(f -> now - f.timestamp > FLAG_EXPIRE_MS);

        // Cluster flags
        clusters.clear();
        bestCluster = null;
        boolean[] merged = new boolean[flags.size()];

        for (int i = 0; i < flags.size(); i++) {
            if (merged[i]) continue;

            PlayerCluster cluster = new PlayerCluster();
            PlayerFlag seed = flags.get(i);
            cluster.addFlag(seed);
            merged[i] = true;

            for (int j = i + 1; j < flags.size(); j++) {
                if (merged[j]) continue;
                PlayerFlag candidate = flags.get(j);
                double dx = seed.x - candidate.x;
                double dz = seed.z - candidate.z;
                if (Math.sqrt(dx * dx + dz * dz) <= MERGE_DISTANCE) {
                    cluster.addFlag(candidate);
                    merged[j] = true;
                }
            }

            cluster.computeFinal();
            if (cluster.flagCount >= MIN_FLAGS_PLAYER) {
                clusters.add(cluster);
            }
        }

        clusters.sort((a, b) -> Integer.compare(b.flagCount, a.flagCount));
        if (!clusters.isEmpty()) {
            bestCluster = clusters.get(0);
        }
    }

    public void setActive(boolean active) { this.active = active; }
    public boolean isActive() { return active; }

    public void resetAll() {
        flags.clear();
        clusters.clear();
        bestCluster = null;
        totalFlags = 0;
    }

    // ======= GETTERS =======
    public List<PlayerFlag> getFlags() { return flags; }
    public List<PlayerCluster> getClusters() { return clusters; }
    public PlayerCluster getBestCluster() { return bestCluster; }
    public int getTotalFlags() { return totalFlags; }
    public int getActiveFlags() { return flags.size(); }

    // ======= DATA =======
    public static class PlayerFlag {
        public double x, y, z;
        public String type;    // SOUND, PARTICLE, BLOCK_BREAK, BLOCK_PLACE, INTERACT, ENTITY
        public String detail;
        public long timestamp;
    }

    public static class PlayerCluster {
        public double centerX, centerY, centerZ;
        public int flagCount;
        public Set<String> flagTypes = new HashSet<>();
        public List<String> details = new ArrayList<>();
        public long lastActivity;

        void addFlag(PlayerFlag f) {
            // Running average for center
            centerX = (centerX * flagCount + f.x) / (flagCount + 1);
            centerY = (centerY * flagCount + f.y) / (flagCount + 1);
            centerZ = (centerZ * flagCount + f.z) / (flagCount + 1);
            flagCount++;
            flagTypes.add(f.type);
            if (details.size() < 10) {
                details.add(f.type + ": " + f.detail);
            }
            if (f.timestamp > lastActivity) {
                lastActivity = f.timestamp;
            }
        }

        void computeFinal() {
            // Nothing extra needed
        }

        public String getLabel() {
            if (flagTypes.size() >= 3) return "PLAYER FOUND";
            if (flagTypes.contains("ENTITY")) return "ENTITY LEAK";
            if (flagTypes.contains("SOUND")) return "SOUND DETECT";
            if (flagTypes.contains("PARTICLE")) return "PARTICLE DETECT";
            if (flagTypes.contains("BLOCK_BREAK") || flagTypes.contains("BLOCK_PLACE")) return "BLOCK ACTIVITY";
            if (flagTypes.contains("INTERACT")) return "INTERACTION";
            return "ACTIVITY";
        }

        public int getSecondsAgo() {
            return (int)((System.currentTimeMillis() - lastActivity) / 1000);
        }
    }
}
