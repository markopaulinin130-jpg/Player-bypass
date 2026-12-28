package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.item.DyeColor;

/**
 * SheepBypass v1.0 — Detects player activity via sheep anomalies
 *
 * Logic:
 *   - Dyed sheep (non-white, non-natural colors) = player dyed them
 *   - Named sheep (custom name tag) = player activity
 *   - Sheared sheep = player has been there
 *   - Sheep underground (below Y=50) = player farm/base
 *   - Baby sheep underground = breeding farm
 *   - Multiple sheep in small area = player pen/farm
 *
 * Natural sheep colors (spawn naturally):
 *   WHITE (81.836%), LIGHT_GRAY (5%), GRAY (5%), BLACK (5%), BROWN (3%)
 *   PINK (0.164%) — very rare but natural
 *
 * Unnatural colors (100% player-dyed):
 *   ORANGE, MAGENTA, LIGHT_BLUE, YELLOW, LIME, CYAN, PURPLE, BLUE, GREEN, RED
 */
public class SheepBypass {

    private static final SheepBypass INSTANCE = new SheepBypass();
    public static SheepBypass getInstance() { return INSTANCE; }

    private final List<SheepDetection> detections = new CopyOnWriteArrayList<>();
    private int totalSheepScanned = 0;
    private int totalSuspiciousSheep = 0;

    // Natural sheep colors that can spawn without player interaction
    private static final Set<DyeColor> NATURAL_COLORS = Set.of(
        DyeColor.WHITE,
        DyeColor.LIGHT_GRAY,
        DyeColor.GRAY,
        DyeColor.BLACK,
        DyeColor.BROWN
        // PINK excluded — too rare, often player-dyed
    );

    // Underground threshold
    private static final int UNDERGROUND_Y = 50;

    // Cluster distance for grouping sheep (blocks)
    private static final double CLUSTER_DISTANCE = 32;

    public void scan() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        ClientLevel level = mc.level;
        detections.clear();
        totalSheepScanned = 0;
        totalSuspiciousSheep = 0;

        // Collect all suspicious sheep info
        List<SheepInfo> suspiciousSheep = new ArrayList<>();

        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof Sheep sheep)) continue;
            totalSheepScanned++;

            double sx = sheep.getX();
            double sy = sheep.getY();
            double sz = sheep.getZ();

            DyeColor color = sheep.getColor();
            boolean hasCustomName = sheep.hasCustomName();
            boolean isSheared = sheep.isSheared();
            boolean isUnderground = sy < UNDERGROUND_Y;
            boolean isBaby = sheep.isBaby();
            boolean isDyed = !NATURAL_COLORS.contains(color);
            boolean isPink = color == DyeColor.PINK; // rare natural but suspicious

            // Calculate suspicion flags
            int flags = 0;
            List<String> reasons = new ArrayList<>();

            if (isDyed) {
                flags += 3;
                reasons.add("DYED:" + color.getName());
            }
            if (isPink) {
                flags += 1; // Could be natural but rare
                reasons.add("PINK");
            }
            if (hasCustomName) {
                flags += 3;
                String name = sheep.getCustomName() != null ? sheep.getCustomName().getString() : "?";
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
                info.color = color;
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

            // Find nearby sheep
            boolean changed = true;
            while (changed) {
                changed = false;
                for (int j = i + 1; j < suspiciousSheep.size(); j++) {
                    if (merged[j]) continue;
                    SheepInfo candidate = suspiciousSheep.get(j);
                    // Check distance to any sheep in cluster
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
                if (s.isDyed) { dyedCount++; colors.add(s.color.getName()); }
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

            // Score: based on flags + cluster size bonus
            int score = totalFlags * 5;
            if (cluster.size() >= 5) score += 30; // big pen
            else if (cluster.size() >= 3) score += 15;
            det.score = Math.min(score, 100);

            // Label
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

        // Sort by score descending
        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    public void resetAll() {
        detections.clear();
        totalSheepScanned = 0;
        totalSuspiciousSheep = 0;
    }

    // Getters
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

    // Data classes
    private static class SheepInfo {
        double x, y, z;
        DyeColor color;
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
