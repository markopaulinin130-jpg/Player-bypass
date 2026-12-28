package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ChunkPos;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * LightBypass v1.0 — Specter-style Sky Light Analysis
 *
 * HOW IT WORKS:
 * When a player digs underground, the server sends sky light data for those chunks.
 * Underground sections have sky light = ALL ZEROS (no sky access).
 * Normal untouched underground has NO light data sent at all (empty mask).
 *
 * If a section below Y=62 has sky light data present but ALL ZEROS,
 * it means someone modified blocks there → BASE DETECTED.
 *
 * This CANNOT be patched because Minecraft MUST send light data
 * for the client to render correctly.
 */
public class LightBypass {

    private static final LightBypass INSTANCE = new LightBypass();
    public static LightBypass getInstance() { return INSTANCE; }

    // Ceiling Y for base detection — sections with top below this are checked
    private static final int BASE_DETECT_CEILING_Y = 62;
    // Nibbles per section light data
    private static final int NIBBLES_PER_SECTION = 2048;

    // ======= LIGHT SNAPSHOTS =======
    // Key: ChunkPos.pack(cx, cz)
    private final Map<Long, ChunkLightSnapshot> snapshots = new ConcurrentHashMap<>();
    private final Set<Long> alerted = Collections.synchronizedSet(new HashSet<>());
    private final List<LightDetection> detections = new CopyOnWriteArrayList<>();
    private LightDetection bestDetection = null;

    // Stats
    private int totalChunksAnalyzed = 0;
    private int totalFlagged = 0;

    /**
     * Called from mixin when a chunk+light packet or light update packet arrives.
     *
     * @param chunkX chunk X coordinate
     * @param chunkZ chunk Z coordinate
     * @param skyMask BitSet — which sections have sky light data
     * @param emptySkyMask BitSet — which sections are explicitly empty
     * @param skyUpdates List of byte[] — the actual sky light nibble arrays
     * @param sectionCount total sections in the world
     * @param bottomSectionY the Y of the lowest section (divided by 16)
     */
    public void onLightData(int chunkX, int chunkZ,
                            BitSet skyMask, BitSet emptySkyMask,
                            List<byte[]> skyUpdates,
                            int sectionCount, int bottomSectionY) {
        if (skyMask == null || skyUpdates == null) return;

        long key = ChunkPos.pack(chunkX, chunkZ);

        // Create or update snapshot
        ChunkLightSnapshot snapshot = snapshots.get(key);
        if (snapshot == null || snapshot.sectionCount != sectionCount) {
            snapshot = new ChunkLightSnapshot(sectionCount, bottomSectionY);
            snapshots.put(key, snapshot);
        }

        // Apply light data classification
        applyLightData(skyMask, emptySkyMask, skyUpdates, snapshot.sectionStatus);

        totalChunksAnalyzed++;

        // Check for base signal
        if (hasBaseSignal(snapshot)) {
            totalFlagged++;
            if (alerted.add(key)) {
                // New detection!
                LightDetection det = new LightDetection();
                det.chunkX = chunkX;
                det.chunkZ = chunkZ;
                det.centerX = (chunkX << 4) + 8;
                det.centerZ = (chunkZ << 4) + 8;
                det.timestamp = System.currentTimeMillis();
                det.flaggedSections = countFlaggedSections(snapshot);
                detections.add(det);

                // Update best
                if (bestDetection == null || det.flaggedSections > bestDetection.flaggedSections) {
                    bestDetection = det;
                }
            }
        }
    }

    /**
     * Classify each section's sky light data
     */
    private void applyLightData(BitSet mask, BitSet emptyMask, List<byte[]> updates, SectionStatus[] out) {
        int updateIndex = 0;
        for (int i = 0; i < out.length; i++) {
            if (mask.get(i)) {
                byte[] payload = updateIndex < updates.size() ? updates.get(updateIndex) : null;
                updateIndex++;
                out[i] = classifyPayload(payload);
            } else if (emptyMask.get(i)) {
                out[i] = SectionStatus.EMPTY_MASK;
            }
            // Otherwise keep existing status (UNKNOWN on first time)
        }
    }

    /**
     * Classify a single section's sky light payload
     */
    private SectionStatus classifyPayload(byte[] payload) {
        if (payload == null || payload.length != NIBBLES_PER_SECTION) {
            return SectionStatus.UNKNOWN;
        }

        boolean allZero = true;
        boolean allMax = true;

        for (byte b : payload) {
            if (b != 0) allZero = false;
            if (b != (byte) 0xFF) allMax = false;
            if (!allZero && !allMax) return SectionStatus.NORMAL;
        }

        if (allZero) return SectionStatus.ZEROED_PRESENT;
        if (allMax) return SectionStatus.UNIFORM_MAX;
        return SectionStatus.NORMAL;
    }

    /**
     * Check if a snapshot indicates a player base
     * Key logic from Specter: any section below Y=62 with ZEROED sky light = base
     */
    private boolean hasBaseSignal(ChunkLightSnapshot snapshot) {
        // Light data array has sectionCount + 2 entries (one below and one above world)
        // Index 0 = below world, index 1 = bottomSectionY, etc.
        for (int i = 1; i < snapshot.sectionCount + 1; i++) {
            int sectionTop = (snapshot.bottomSectionY + i - 1) * 16 + 15;
            if (sectionTop < BASE_DETECT_CEILING_Y
                && snapshot.sectionStatus[i] == SectionStatus.ZEROED_PRESENT) {
                return true;
            }
        }
        return false;
    }

    private int countFlaggedSections(ChunkLightSnapshot snapshot) {
        int count = 0;
        for (int i = 1; i < snapshot.sectionCount + 1; i++) {
            int sectionTop = (snapshot.bottomSectionY + i - 1) * 16 + 15;
            if (sectionTop < BASE_DETECT_CEILING_Y
                && snapshot.sectionStatus[i] == SectionStatus.ZEROED_PRESENT) {
                count++;
            }
        }
        return count;
    }

    /**
     * Check if a specific chunk is flagged
     */
    public boolean isFlagged(int chunkX, int chunkZ) {
        long key = ChunkPos.pack(chunkX, chunkZ);
        return alerted.contains(key);
    }

    /**
     * Get all flagged chunk keys for rendering
     */
    public Set<Long> getFlaggedChunks() {
        return Collections.unmodifiableSet(alerted);
    }

    public void resetAll() {
        snapshots.clear();
        alerted.clear();
        detections.clear();
        bestDetection = null;
        totalChunksAnalyzed = 0;
        totalFlagged = 0;
    }

    // ======= GETTERS =======
    public List<LightDetection> getDetections() { return detections; }
    public LightDetection getBestDetection() { return bestDetection; }
    public int getTotalAnalyzed() { return totalChunksAnalyzed; }
    public int getTotalFlagged() { return totalFlagged; }
    public boolean hasDetections() { return !detections.isEmpty(); }

    public double getDistanceTo(double px, double pz, LightDetection det) {
        double dx = det.centerX - px, dz = det.centerZ - pz;
        return Math.sqrt(dx * dx + dz * dz);
    }

    // ======= INNER CLASSES =======

    public enum SectionStatus {
        UNKNOWN,       // No data received yet
        EMPTY_MASK,    // Server said this section is empty (normal for untouched underground)
        ZEROED_PRESENT,// Sky light data present but ALL ZEROS — BASE SIGNAL!
        UNIFORM_MAX,   // All 15 — normal sky
        NORMAL         // Mixed values — normal
    }

    public static class ChunkLightSnapshot {
        public final int sectionCount;
        public final int bottomSectionY;
        public final SectionStatus[] sectionStatus;

        public ChunkLightSnapshot(int sectionCount, int bottomSectionY) {
            this.sectionCount = sectionCount;
            this.bottomSectionY = bottomSectionY;
            // +2 for below and above world sections
            this.sectionStatus = new SectionStatus[sectionCount + 2];
            Arrays.fill(this.sectionStatus, SectionStatus.UNKNOWN);
        }
    }

    public static class LightDetection {
        public int chunkX, chunkZ;
        public int centerX, centerZ;
        public long timestamp;
        public int flaggedSections; // how many underground sections have zero light
    }
}
