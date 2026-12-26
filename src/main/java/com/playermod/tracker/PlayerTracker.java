package com.playermod.tracker;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.ChunkPos;

import java.util.*;

/**
 * PlayerTracker v2 — Cleaned up. Only uses ChunkMonitor for chunk-loading detection.
 * TickDetector and DeepChunkScanner run independently in PlayerMod.
 *
 * Removed: PacketDetector, SoundDetector, TimingAnalyzer, TrackedPlayer, BlockScanner
 */
public class PlayerTracker {

    private static final int SCAN_INTERVAL = 20;
    private static final int SELF_IGNORE_RADIUS = 3;
    private static final int MAX_DETECT_RANGE = 12;

    private final ChunkMonitor chunkMonitor = new ChunkMonitor();
    private int debugScanCount = 0;
    private long lastScanTick = 0;

    // === TELEPORT/RTP DETECTION ===
    private double lastPlayerX = Double.NaN;
    private double lastPlayerZ = Double.NaN;
    private long cooldownUntilTick = 0;
    private static final double TELEPORT_THRESHOLD = 100.0;
    private static final int POST_TELEPORT_COOLDOWN = 200;

    public void init() {
        chunkMonitor.init();
    }

    public void tick(Minecraft client) {
        if (client.level == null || client.player == null) return;
        long tick = client.level.getGameTime();

        // === TELEPORT DETECTION ===
        double px = client.player.getX();
        double pz = client.player.getZ();
        if (!Double.isNaN(lastPlayerX)) {
            double moved = Math.sqrt((px - lastPlayerX) * (px - lastPlayerX) +
                                      (pz - lastPlayerZ) * (pz - lastPlayerZ));
            if (moved > TELEPORT_THRESHOLD) {
                clearAll();
                cooldownUntilTick = tick + POST_TELEPORT_COOLDOWN;
                lastPlayerX = px;
                lastPlayerZ = pz;
                return;
            }
        }
        lastPlayerX = px;
        lastPlayerZ = pz;

        if (tick < cooldownUntilTick) return;

        chunkMonitor.cleanup(tick);
        chunkMonitor.tickConfirmation(tick);

        if (tick - lastScanTick >= SCAN_INTERVAL) {
            lastScanTick = tick;
            scan(client, tick);
            debugScanCount++;
        }
    }

    private void scan(Minecraft client, long tick) {
        if (client.level == null) return;

        // Scan loaded chunks outside view distance
        if (tick % 5 == 0) {
            chunkMonitor.scanLoadedChunks(client);
        }

        // Analyze movement patterns periodically
        if (tick % 200 == 0) {
            chunkMonitor.analyzeMovement(tick);
        }
    }

    public ChunkMonitor getChunkMonitor() { return chunkMonitor; }
    public int getDebugScanCount() { return debugScanCount; }

    public void clearAll() {
        chunkMonitor.reset();
        nextId = 1;
    }

    private int nextId = 1;
}
