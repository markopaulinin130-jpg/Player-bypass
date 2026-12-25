package com.playermod.tracker;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class TrackedPlayer {

    private final int id;
    private final long firstDetectedTick;

    private Set<ChunkPos> suspiciousChunks = new HashSet<>();
    private Vec3 estimatedPos;
    private ChunkPos estimatedChunk;

    private final List<TriangulationSample> samples = new ArrayList<>();
    private double confidencePercent = 0.0;
    private boolean pinpointed = false;
    private long lastUpdateTick;
    private boolean notifiedNew = false;
    private boolean notifiedPinpoint = false;

    private Vec3 suggestedWalkDir = null;
    private String suggestedDirName = "";
    private int suggestedWalkDist = 48;

    public TrackedPlayer(int id, Set<ChunkPos> initialChunks, long tick) {
        this.id = id;
        this.firstDetectedTick = tick;
        this.lastUpdateTick = tick;
        this.suspiciousChunks = new HashSet<>(initialChunks);
        recalcEstimate();
        computeGuidance(null);
    }

    public void updateChunks(Set<ChunkPos> newSuspicious, long tick) {
        lastUpdateTick = tick;
        Set<ChunkPos> inter = new HashSet<>(suspiciousChunks);
        inter.retainAll(newSuspicious);
        if (!inter.isEmpty()) {
            suspiciousChunks = inter;
        } else {
            for (ChunkPos cp : newSuspicious) {
                if (isNear(cp)) suspiciousChunks.add(cp);
            }
        }
        recalcEstimate();
    }

    public void addSample(Vec3 playerPos, Set<ChunkPos> visible, long tick) {
        samples.add(new TriangulationSample(playerPos, visible, tick));
        lastUpdateTick = tick;

        if (samples.size() >= 2) {
            Set<ChunkPos> refined = new HashSet<>(samples.get(0).chunks);
            for (int i = 1; i < samples.size(); i++) {
                Set<ChunkPos> r = new HashSet<>();
                for (ChunkPos cp : refined) {
                    if (samples.get(i).chunks.contains(cp)) r.add(cp);
                }
                if (!r.isEmpty()) refined = r;
            }
            if (!refined.isEmpty()) suspiciousChunks = refined;
        }

        recalcEstimate();
        updateConfidence();
        computeGuidance(playerPos);
    }

    private void computeGuidance(Vec3 playerPos) {
        if (suspiciousChunks.size() <= 1 || estimatedPos == null) {
            suggestedWalkDir = null;
            suggestedDirName = "";
            return;
        }

        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (ChunkPos cp : suspiciousChunks) {
            minX = Math.min(minX, cp.getX()); maxX = Math.max(maxX, cp.getX());
            minZ = Math.min(minZ, cp.getZ()); maxZ = Math.max(maxZ, cp.getZ());
        }

        double dx, dz;
        if ((maxX - minX) >= (maxZ - minZ)) {
            dx = 0; dz = 1;
        } else {
            dx = 1; dz = 0;
        }

        if (samples.size() >= 2 && playerPos != null) {
            Vec3 first = samples.get(0).playerPos;
            Vec3 last = samples.get(samples.size() - 1).playerPos;
            double wdx = last.x - first.x, wdz = last.z - first.z;
            double wlen = Math.sqrt(wdx * wdx + wdz * wdz);
            if (wlen > 16) {
                wdx /= wlen; wdz /= wlen;
                if (Math.abs(dx * wdx + dz * wdz) > 0.7) {
                    double tmp = dx; dx = -dz; dz = tmp;
                }
            }
        }

        if (!samples.isEmpty() && estimatedPos != null) {
            Vec3 lastP = samples.get(samples.size() - 1).playerPos;
            double cross = (lastP.x - estimatedPos.x) * dz - (lastP.z - estimatedPos.z) * dx;
            if (cross > 0) { dx = -dx; dz = -dz; }
        }

        double len = Math.sqrt(dx * dx + dz * dz);
        if (len > 0) { dx /= len; dz /= len; }

        suggestedWalkDir = new Vec3(dx, 0, dz);
        suggestedDirName = dirName(dx, dz);
        suggestedWalkDist = Math.max(32, getChunkRadius() * 16);
    }

    private String dirName(double x, double z) {
        if (Math.abs(x) < 0.3 && z > 0) return "South";
        if (Math.abs(x) < 0.3 && z < 0) return "North";
        if (x > 0 && Math.abs(z) < 0.3) return "East";
        if (x < 0 && Math.abs(z) < 0.3) return "West";
        if (x > 0 && z > 0) return "SE";
        if (x > 0 && z < 0) return "NE";
        if (x < 0 && z > 0) return "SW";
        return "NW";
    }

    private void recalcEstimate() {
        if (suspiciousChunks.isEmpty()) return;
        double ax = 0, az = 0;
        for (ChunkPos cp : suspiciousChunks) {
            ax += (cp.getX() << 4) + 8; az += (cp.getZ() << 4) + 8;
        }
        ax /= suspiciousChunks.size(); az /= suspiciousChunks.size();
        estimatedPos = new Vec3(ax, -30, az);
        estimatedChunk = new ChunkPos((int) ax >> 4, (int) az >> 4);
    }

    private void updateConfidence() {
        int cc = suspiciousChunks.size();
        int sc = samples.size();
        if (cc <= 1) { confidencePercent = 100; pinpointed = true; }
        else if (cc == 2) { confidencePercent = Math.min(98, 70 + sc * 4); pinpointed = confidencePercent >= 98; }
        else if (cc <= 4) { confidencePercent = Math.min(95, 50 + sc * 5); pinpointed = confidencePercent >= 95; }
        else if (cc <= 9) { confidencePercent = Math.min(80, 25 + sc * 5); }
        else if (cc <= 16) { confidencePercent = Math.min(60, 10 + sc * 4); }
        else { confidencePercent = Math.min(40, 5 + sc * 2); }
    }

    private boolean isNear(ChunkPos cp) {
        for (ChunkPos e : suspiciousChunks)
            if (Math.abs(e.getX() - cp.getX()) <= 2 && Math.abs(e.getZ() - cp.getZ()) <= 2) return true;
        return false;
    }

    public String formatTime(long currentTick) {
        long s = (currentTick - firstDetectedTick) / 20;
        if (s < 60) return s + " sec";
        long m = s / 60;
        if (m < 60) return m + " min+";
        long h = m / 60; m %= 60;
        if (h < 24) return h + "h " + m + "m";
        long d = h / 24; h %= 24;
        return d + "d " + h + "h";
    }

    public int getChunkRadius() {
        if (suspiciousChunks.isEmpty()) return 0;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (ChunkPos cp : suspiciousChunks) {
            minX = Math.min(minX, cp.getX()); maxX = Math.max(maxX, cp.getX());
            minZ = Math.min(minZ, cp.getZ()); maxZ = Math.max(maxZ, cp.getZ());
        }
        return Math.max(maxX - minX, maxZ - minZ) + 1;
    }

    public double distanceTo(Vec3 pos) {
        return estimatedPos == null ? -1 : pos.distanceTo(estimatedPos);
    }

    public double getAngleTo(Vec3 playerPos, float playerYaw) {
        if (estimatedPos == null) return 0;
        double dx = estimatedPos.x - playerPos.x;
        double dz = estimatedPos.z - playerPos.z;
        double angle = Math.toDegrees(Math.atan2(-dx, dz));
        double relative = angle - playerYaw;
        while (relative > 180) relative -= 360;
        while (relative < -180) relative += 360;
        return relative;
    }

    public int getChunkDistance(Vec3 playerPos) {
        if (estimatedPos == null) return 0;
        double dx = estimatedPos.x - playerPos.x;
        double dz = estimatedPos.z - playerPos.z;
        return (int)(Math.sqrt(dx * dx + dz * dz) / 16);
    }

    public long staleness(long tick) { return tick - lastUpdateTick; }

    public int getId() { return id; }
    public Vec3 getEstimatedPos() { return estimatedPos; }
    public ChunkPos getEstimatedChunk() { return estimatedChunk; }
    public Set<ChunkPos> getSuspiciousChunks() { return suspiciousChunks; }
    public double getConfidence() { return confidencePercent; }
    public boolean isPinpointed() { return pinpointed; }
    public long getFirstDetectedTick() { return firstDetectedTick; }
    public Vec3 getSuggestedWalkDir() { return suggestedWalkDir; }
    public String getSuggestedDirName() { return suggestedDirName; }
    public int getSuggestedWalkDist() { return suggestedWalkDist; }
    public boolean hasNotifiedNew() { return notifiedNew; }
    public void setNotifiedNew(boolean v) { notifiedNew = v; }
    public boolean hasNotifiedPinpoint() { return notifiedPinpoint; }
    public void setNotifiedPinpoint(boolean v) { notifiedPinpoint = v; }
    public int getSampleCount() { return samples.size(); }

    private static class TriangulationSample {
        final Vec3 playerPos;
        final Set<ChunkPos> chunks;
        final long tick;
        TriangulationSample(Vec3 p, Set<ChunkPos> c, long t) {
            playerPos = p; chunks = new HashSet<>(c); tick = t;
        }
    }
}
