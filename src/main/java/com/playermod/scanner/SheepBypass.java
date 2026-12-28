package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;

/**
 * SheepBypass v1.0 — Detects player activity via sheep anomalies
 *
 * Uses entity type registry + reflection to avoid direct Sheep class import
 * (class path varies across MC versions).
 *
 * Detection:
 *   - Dyed sheep (non-natural colors) = player dyed them
 *   - Named sheep = player activity
 *   - Sheared sheep = player has been there
 *   - Sheep underground (below Y=50) = player farm/base
 *   - Multiple sheep in small area = player pen/farm
 *
 * Natural sheep colors: white, light_gray, gray, black, brown
 * Unnatural: orange, magenta, light_blue, yellow, lime, cyan, purple, blue, green, red
 */
public class SheepBypass {

    private static final SheepBypass INSTANCE = new SheepBypass();
    public static SheepBypass getInstance() { return INSTANCE; }

    private final List<SheepDetection> detections = new CopyOnWriteArrayList<>();
    private int totalSheepScanned = 0;
    private int totalSuspiciousSheep = 0;

    private static final Set<String> NATURAL_COLORS = Set.of(
        "white", "light_gray", "gray", "black", "brown"
    );

    private static final int UNDERGROUND_Y = 50;
    private static final double CLUSTER_DISTANCE = 32;

    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        ClientLevel level = mc.level;
        detections.clear();
        totalSheepScanned = 0;
        totalSuspiciousSheep = 0;

        List<SheepInfo> suspiciousSheep = new ArrayList<>();

        for (Entity entity : level.entitiesForRendering()) {
            // Check if entity is a sheep via registry
            String entityType = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath();
            if (!entityType.equals("sheep")) continue;
            totalSheepScanned++;

            double sx = entity.getX();
            double sy = entity.getY();
            double sz = entity.getZ();

            // Use reflection to get sheep-specific data
            String colorName = "white";
            boolean isSheared = false;
            boolean isBaby = false;

            try {
                // Try getColor() which returns DyeColor
                var getColorMethod = entity.getClass().getMethod("getColor");
                Object dyeColor = getColorMethod.invoke(entity);
                if (dyeColor != null) {
                    // DyeColor has getName() or name()
                    try {
                        var getNameMethod = dyeColor.getClass().getMethod("getName");
                        colorName = (String) getNameMethod.invoke(dyeColor);
                    } catch (Exception e) {
                        try {
                            var nameMethod = dyeColor.getClass().getMethod("name");
                            colorName = ((String) nameMethod.invoke(dyeColor)).toLowerCase();
                        } catch (Exception ignored) {}
                    }
                }
            } catch (Exception ignored) {}

            try {
                var isShearedMethod = entity.getClass().getMethod("isSheared");
                isSheared = (boolean) isShearedMethod.invoke(entity);
            } catch (Exception ignored) {}

            try {
                var isBabyMethod = entity.getClass().getMethod("isBaby");
                isBaby = (boolean) isBabyMethod.invoke(entity);
            } catch (Exception ignored) {}

            boolean hasCustomName = entity.hasCustomName();
            boolean isUnderground = sy < UNDERGROUND_Y;
            boolean isDyed = !NATURAL_COLORS.contains(colorName);
            boolean isPink = colorName.equals("pink");

            int flags = 0;
            List<String> reasons = new ArrayList<>();

            if (isDyed) {
                flags += 3;
                reasons.add("DYED:" + colorName);
            }
            if (isPink) {
                flags += 1;
                reasons.add("PINK");
            }
            if (hasCustomName) {
                flags += 3;
                String name = entity.getCustomName() != null ? entity.getCustomName().getString() : "?";
                reasons.add("NAMED:" + name);
            }
            if (isSheared) {
                flags += 2;
                reasons.add("SHEARED");
            }
            if (isUnderground) {
                flags += 3;
                reasons.add("UNDERGROUND");
            }
            if (isBaby && isUnderground) {
                flags += 2;
                reasons.add("BREEDING");
            }

            if (flags >= 1) {
                SheepInfo info = new SheepInfo();
                info.x = sx;
                info.y = sy;
                info.z = sz;
                info.colorName = colorName;
                info.flags = flags;
                info.reasons = reasons;
                info.isDyed = isDyed;
                info.isNamed = hasCustomName;
                info.isSheared = isSheared;
                info.isUnderground = isUnderground;
                info.isBaby = isBaby;
                suspiciousSheep.add(info);
                totalSuspiciousSheep++;
            }
        }

        if (suspiciousSheep.isEmpty()) return;

        // Cluster nearby sheep
        boolean[] merged = new boolean[suspiciousSheep.size()];
        for (int i = 0; i < suspiciousSheep.size(); i++) {
            if (merged[i]) continue;

            SheepDetection det = new SheepDetection();
            List<SheepInfo> cluster = new ArrayList<>();
            SheepInfo seed = suspiciousSheep.get(i);
            cluster.add(seed);
            merged[i] = true;

            boolean changed = true;
            while (changed) {
                changed = false;
                for (int j = i + 1; j < suspiciousSheep.size(); j++) {
                    if (merged[j]) continue;
                    SheepInfo candidate = suspiciousSheep.get(j);
                    for (SheepInfo member : cluster) {
                        double dx = candidate.x - member.x;
                        double dz = candidate.z - member.z;
                        if (Math.sqrt(dx * dx + dz * dz) <= CLUSTER_DISTANCE) {
                            cluster.add(candidate);
                            merged[j] = true;
                            changed = true;
                            break;
                        }
                    }
                }
            }

            // Build detection from cluster
            double sumX = 0, sumY = 0, sumZ = 0;
            int totalFlags = 0;
            int dyedCount = 0, namedCount = 0, shearedCount = 0, undergroundCount = 0;
            Set<String> allReasons = new LinkedHashSet<>();
            Set<String> colors = new LinkedHashSet<>();

            for (SheepInfo s : cluster) {
                sumX += s.x;
                sumY += s.y;
                sumZ += s.z;
                totalFlags += s.flags;
                if (s.isDyed) { dyedCount++; colors.add(s.colorName); }
                if (s.isNamed) namedCount++;
                if (s.isSheared) shearedCount++;
                if (s.isUnderground) undergroundCount++;
                allReasons.addAll(s.reasons);
            }

            det.centerX = sumX / cluster.size();
            det.centerY = sumY / cluster.size();
            det.centerZ = sumZ / cluster.size();
            det.sheepCount = cluster.size();
            det.dyedCount = dyedCount;
            det.namedCount = namedCount;
            det.shearedCount = shearedCount;
            det.undergroundCount = undergroundCount;
            det.reasons = allReasons;
            det.colors = colors;

            int score = totalFlags * 5;
            if (cluster.size() >= 5) score += 30;
            else if (cluster.size() >= 3) score += 15;
            det.score = Math.min(score, 100);

            if (undergroundCount > 0 && cluster.size() >= 3) {
                det.label = "SHEEP FARM";
            } else if (dyedCount >= 2) {
                det.label = "DYED SHEEP";
            } else if (namedCount > 0) {
                det.label = "NAMED SHEEP";
            } else if (undergroundCount > 0) {
                det.label = "UNDERGROUND";
            } else if (shearedCount >= 2) {
                det.label = "SHEARED";
            } else if (cluster.size() >= 5) {
                det.label = "SHEEP PEN";
            } else {
                det.label = "SHEEP SUS";
            }

            detections.add(det);
        }

        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    public void resetAll() {
        detections.clear();
        totalSheepScanned = 0;
        totalSuspiciousSheep = 0;
    }

    public List<SheepDetection> getDetections() { return detections; }
    public SheepDetection getBestDetection() { return detections.isEmpty() ? null : detections.get(0); }
    public int getTotalSheepScanned() { return totalSheepScanned; }
    public int getTotalSuspiciousSheep() { return totalSuspiciousSheep; }
    public int getTotalDetections() { return detections.size(); }

    public double getDistanceTo(double px, double pz, SheepDetection det) {
        double dx = det.centerX - px;
        double dz = det.centerZ - pz;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static class SheepInfo {
        double x, y, z;
        String colorName;
        int flags;
        List<String> reasons;
        boolean isDyed, isNamed, isSheared, isUnderground, isBaby;
    }

    public static class SheepDetection {
        public double centerX, centerY, centerZ;
        public int sheepCount;
        public int dyedCount;
        public int namedCount;
        public int shearedCount;
        public int undergroundCount;
        public int score;
        public String label;
        public Set<String> reasons = new LinkedHashSet<>();
        public Set<String> colors = new LinkedHashSet<>();
    }
}
