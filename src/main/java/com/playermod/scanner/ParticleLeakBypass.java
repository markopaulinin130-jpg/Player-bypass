package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ParticleLeakBypass v1.0 — UNIQUE METHOD
 *
 * Anti-entity plugins hide ENTITIES but NOT PARTICLES.
 * The server sends ClientboundLevelParticlesPacket independently.
 *
 * Key exploits:
 *   - CAMPFIRE SMOKE rises 24 blocks! Even underground campfires can leak
 *     smoke particles above Y=0, revealing hidden bases.
 *   - ENCHANTING TABLE particles (enchant glyphs floating up)
 *   - BREWING STAND particles (bubble/drip)
 *   - SOUL FIRE particles (blue flames from soul campfires)
 *   - REDSTONE DUST particles (active redstone contraptions)
 *   - PORTAL particles (nether portal ambient particles)
 *   - NOTE BLOCK particles (music notes floating)
 *   - LAVA/DRIP particles (underground lava streams from player builds)
 *   - END ROD particles (decorative lighting)
 *   - SCULK particles (sculk sensors/shriekers = player interaction)
 *
 * Server CANNOT filter these without breaking game visuals for nearby players.
 * This is completely unpatchable without disabling particle packets entirely.
 */
public class ParticleLeakBypass {

    private static final ParticleLeakBypass INSTANCE = new ParticleLeakBypass();
    public static ParticleLeakBypass getInstance() { return INSTANCE; }

    // Particle detections per chunk
    private final Map<Long, ChunkParticleData> chunkData = new HashMap<>();
    private final List<ParticleDetection> detections = new CopyOnWriteArrayList<>();

    // Thresholds
    private static final int MIN_PARTICLES_FLAG = 3;
    private static final long PARTICLE_EXPIRE_MS = 120_000; // 2 minutes
    private static final double SELF_IGNORE_DIST = 8.0;

    // Particle categories with suspicion weights
    private static final Map<String, ParticleCategory> CATEGORIES = new HashMap<>();
    static {
        // HIGH suspicion — these almost always indicate player activity
        CATEGORIES.put("campfire_cosy_smoke", new ParticleCategory("CAMPFIRE", 10, true));
        CATEGORIES.put("campfire_signal_smoke", new ParticleCategory("SIGNAL_FIRE", 12, true));
        CATEGORIES.put("soul_fire_flame", new ParticleCategory("SOUL_FIRE", 10, true));
        CATEGORIES.put("enchant", new ParticleCategory("ENCHANTING", 8, true));
        CATEGORIES.put("enchanted_hit", new ParticleCategory("ENCHANT_HIT", 6, false));
        CATEGORIES.put("note", new ParticleCategory("NOTE_BLOCK", 7, true));
        CATEGORIES.put("portal", new ParticleCategory("NETHER_PORTAL", 9, true));
        CATEGORIES.put("reverse_portal", new ParticleCategory("PORTAL", 9, true));
        CATEGORIES.put("end_rod", new ParticleCategory("END_ROD", 6, true));
        CATEGORIES.put("dripping_honey", new ParticleCategory("BEE_FARM", 7, true));
        CATEGORIES.put("falling_honey", new ParticleCategory("BEE_FARM", 7, true));
        CATEGORIES.put("landing_honey", new ParticleCategory("BEE_FARM", 7, true));

        // MEDIUM suspicion — indicates possible player builds
        CATEGORIES.put("smoke", new ParticleCategory("FURNACE", 5, true));
        CATEGORIES.put("large_smoke", new ParticleCategory("FIRE", 4, false));
        CATEGORIES.put("flame", new ParticleCategory("FLAME", 4, false));
        CATEGORIES.put("small_flame", new ParticleCategory("TORCH", 3, false));
        CATEGORIES.put("dust", new ParticleCategory("REDSTONE", 6, true));
        CATEGORIES.put("dust_color_transition", new ParticleCategory("REDSTONE", 6, true));
        CATEGORIES.put("dripping_lava", new ParticleCategory("LAVA_DRIP", 5, true));
        CATEGORIES.put("falling_lava", new ParticleCategory("LAVA", 4, false));
        CATEGORIES.put("dripping_water", new ParticleCategory("WATER_DRIP", 3, false));
        CATEGORIES.put("splash", new ParticleCategory("WATER", 3, false));
        CATEGORIES.put("bubble", new ParticleCategory("BUBBLE_COL", 5, true));
        CATEGORIES.put("bubble_column_up", new ParticleCategory("BUBBLE_COL", 5, true));
        CATEGORIES.put("bubble_pop", new ParticleCategory("BUBBLE_COL", 5, true));

        // SCULK — indicates player interaction with deep dark
        CATEGORIES.put("sculk_soul", new ParticleCategory("SCULK", 8, true));
        CATEGORIES.put("sculk_charge", new ParticleCategory("SCULK", 7, true));
        CATEGORIES.put("sculk_charge_pop", new ParticleCategory("SCULK", 7, true));
        CATEGORIES.put("shriek", new ParticleCategory("SCULK_SHRIEK", 9, true));
        CATEGORIES.put("vibration", new ParticleCategory("VIBRATION", 6, true));
        CATEGORIES.put("sonic_boom", new ParticleCategory("WARDEN", 10, true));

        // COMPOSTER/FARM indicators
        CATEGORIES.put("composter", new ParticleCategory("COMPOSTER", 6, true));
        CATEGORIES.put("happy_villager", new ParticleCategory("VILLAGER", 7, true));
        CATEGORIES.put("angry_villager", new ParticleCategory("VILLAGER", 5, true));
    }

    /**
     * Called from mixin when a particle packet arrives.
     */
    public void onParticlePacket(double x, double y, double z, String particleId, int count) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        // Ignore particles near player
        double dist = Math.sqrt(
            (mc.player.getX() - x) * (mc.player.getX() - x) +
            (mc.player.getY() - y) * (mc.player.getY() - y) +
            (mc.player.getZ() - z) * (mc.player.getZ() - z)
        );
        if (dist < SELF_IGNORE_DIST) return;

        // Look up particle category
        String shortId = particleId;
        if (shortId.contains(":")) {
            shortId = shortId.substring(shortId.indexOf(':') + 1);
        }

        ParticleCategory cat = CATEGORIES.get(shortId);
        if (cat == null) {
            // Try partial match
            for (var entry : CATEGORIES.entrySet()) {
                if (shortId.contains(entry.getKey())) {
                    cat = entry.getValue();
                    break;
                }
            }
        }
        if (cat == null) return; // Not a suspicious particle

        // Add to chunk data
        int cx = (int) Math.floor(x) >> 4;
        int cz = (int) Math.floor(z) >> 4;
        long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);

        ChunkParticleData data = chunkData.computeIfAbsent(key, k -> new ChunkParticleData(cx, cz));
        data.addParticle(cat, x, y, z, count);
    }

    /**
     * Scan and generate detections from accumulated particle data.
     */
    public void scan() {
        detections.clear();
        long now = System.currentTimeMillis();

        // Clean expired data
        chunkData.values().removeIf(d -> now - d.lastSeen > PARTICLE_EXPIRE_MS);

        for (ChunkParticleData data : chunkData.values()) {
            if (data.totalWeight < MIN_PARTICLES_FLAG) continue;

            ParticleDetection det = new ParticleDetection();
            det.chunkX = data.chunkX;
            det.chunkZ = data.chunkZ;
            det.centerX = data.chunkX * 16 + 8;
            det.centerZ = data.chunkZ * 16 + 8;
            det.centerY = data.avgY;
            det.particleCount = data.totalCount;

            // Score based on categories detected
            det.score = 0;
            StringBuilder labelParts = new StringBuilder();
            boolean hasHighConf = false;

            for (var entry : data.categoryCounts.entrySet()) {
                String catName = entry.getKey();
                int catCount = entry.getValue();
                int catWeight = data.categoryWeights.getOrDefault(catName, 1);

                det.score += catWeight * Math.min(catCount, 5); // cap per category

                if (catCount >= 2) {
                    if (labelParts.length() > 0) labelParts.append("+");
                    labelParts.append(catName);
                }

                // Check if this category is high-confidence
                for (var c : CATEGORIES.values()) {
                    if (c.name.equals(catName) && c.highConf) {
                        hasHighConf = true;
                        break;
                    }
                }
            }

            det.categories = data.categoryCounts.keySet();
            det.highConf = hasHighConf;
            det.detail = labelParts.toString();

            // Label
            if (data.categoryCounts.containsKey("CAMPFIRE") || data.categoryCounts.containsKey("SIGNAL_FIRE")) {
                det.label = "SMOKE LEAK";
            } else if (data.categoryCounts.containsKey("ENCHANTING")) {
                det.label = "ENCHANT LEAK";
            } else if (data.categoryCounts.containsKey("NETHER_PORTAL") || data.categoryCounts.containsKey("PORTAL")) {
                det.label = "PORTAL LEAK";
            } else if (data.categoryCounts.containsKey("REDSTONE")) {
                det.label = "REDSTONE LEAK";
            } else if (data.categoryCounts.containsKey("BUBBLE_COL")) {
                det.label = "BUBBLE COLUMN";
            } else if (data.categoryCounts.containsKey("VILLAGER")) {
                det.label = "VILLAGER LEAK";
            } else if (data.categoryCounts.containsKey("SCULK") || data.categoryCounts.containsKey("SCULK_SHRIEK")) {
                det.label = "SCULK LEAK";
            } else if (data.categoryCounts.containsKey("BEE_FARM")) {
                det.label = "BEE FARM LEAK";
            } else if (data.categoryCounts.containsKey("NOTE_BLOCK")) {
                det.label = "NOTE BLOCK LEAK";
            } else if (data.categoryCounts.size() >= 3) {
                det.label = "MULTI PARTICLE";
            } else {
                det.label = "PARTICLE LEAK";
            }

            // Underground particles are MORE suspicious
            if (det.centerY < 0) {
                det.score *= 2;
                det.label = "DEEP " + det.label;
            } else if (det.centerY < 50) {
                det.score = (int)(det.score * 1.5);
            }

            if (det.score >= 10) {
                detections.add(det);
            }
        }

        // Sort by score descending
        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    public void resetAll() {
        chunkData.clear();
        detections.clear();
    }

    public List<ParticleDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }

    // ======= DATA CLASSES =======

    static class ParticleCategory {
        final String name;
        final int weight;
        final boolean highConf;

        ParticleCategory(String name, int weight, boolean highConf) {
            this.name = name;
            this.weight = weight;
            this.highConf = highConf;
        }
    }

    static class ChunkParticleData {
        final int chunkX, chunkZ;
        final Map<String, Integer> categoryCounts = new HashMap<>();
        final Map<String, Integer> categoryWeights = new HashMap<>();
        int totalCount = 0;
        int totalWeight = 0;
        double avgY = 64;
        double sumY = 0;
        long lastSeen = System.currentTimeMillis();

        ChunkParticleData(int cx, int cz) {
            this.chunkX = cx;
            this.chunkZ = cz;
        }

        void addParticle(ParticleCategory cat, double x, double y, double z, int count) {
            categoryCounts.merge(cat.name, count, Integer::sum);
            categoryWeights.put(cat.name, cat.weight);
            totalCount += count;
            totalWeight += cat.weight * count;
            sumY += y * count;
            avgY = sumY / totalCount;
            lastSeen = System.currentTimeMillis();
        }
    }

    public static class ParticleDetection {
        public int chunkX, chunkZ;
        public double centerX, centerY, centerZ;
        public int score;
        public int particleCount;
        public String label;
        public String detail;
        public Set<String> categories;
        public boolean highConf;
    }
}
