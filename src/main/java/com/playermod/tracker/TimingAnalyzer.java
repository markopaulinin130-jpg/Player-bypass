package com.playermod.tracker;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ChunkPos;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Analyzes server tick timing to detect hidden players.
 * When a hidden player is nearby, the server has more work to do
 * (entity ticking, chunk loading), causing measurable lag spikes
 * in specific directions.
 *
 * Also tracks keep-alive packet round-trip times for anomalies.
 */
public class TimingAnalyzer {

    private static final TimingAnalyzer INSTANCE = new TimingAnalyzer();

    // Keep-alive round trip times (ms)
    private final LinkedList<Long> keepAliveTimes = new LinkedList<>();
    private static final int MAX_SAMPLES = 100;

    // Tick timing: measure time between client ticks
    private final LinkedList<Long> tickIntervals = new LinkedList<>();
    private long lastTickNano = 0;
    private static final int MAX_TICK_SAMPLES = 200;

    // Baseline average (learned during first 30 seconds)
    private double baselineMs = -1;
    private double baselineTickMs = -1;
    private int learningTicks = 0;
    private static final int LEARNING_PERIOD = 600; // 30 sec

    // Anomaly tracking
    private int anomalyCount = 0;
    private int tickAnomalyCount = 0;
    private long lastAnomalyTick = 0;

    // Suspicious positions based on timing (when we detect lag while moving in a direction)
    private final ConcurrentLinkedQueue<ChunkPos> timingHints = new ConcurrentLinkedQueue<>();

    // Position history for directional analysis
    private final LinkedList<PosSnapshot> posHistory = new LinkedList<>();

    public static TimingAnalyzer getInstance() { return INSTANCE; }

    /**
     * Called from Mixin when keep-alive response is received.
     */
    public void onKeepAliveResponse(long roundTripMs) {
        keepAliveTimes.addLast(roundTripMs);
        if (keepAliveTimes.size() > MAX_SAMPLES) keepAliveTimes.removeFirst();

        if (learningTicks < LEARNING_PERIOD) return;

        if (baselineMs < 0 && keepAliveTimes.size() >= 20) {
            baselineMs = keepAliveTimes.stream().mapToLong(Long::longValue).average().orElse(50);
        }

        if (baselineMs > 0 && roundTripMs > baselineMs * 1.5 && roundTripMs > baselineMs + 30) {
            anomalyCount++;
        }
    }

    /**
     * Called every client tick to measure tick timing.
     */
    public void onTick(Minecraft mc) {
        long now = System.nanoTime();
        learningTicks++;

        if (lastTickNano > 0) {
            long intervalMs = (now - lastTickNano) / 1_000_000;
            tickIntervals.addLast(intervalMs);
            if (tickIntervals.size() > MAX_TICK_SAMPLES) tickIntervals.removeFirst();

            // Learn baseline
            if (learningTicks == LEARNING_PERIOD && tickIntervals.size() >= 100) {
                baselineTickMs = tickIntervals.stream().mapToLong(Long::longValue).average().orElse(50);
            }

            // Detect anomalies after learning
            if (baselineTickMs > 0 && intervalMs > baselineTickMs * 1.8 && intervalMs > 80) {
                tickAnomalyCount++;

                // If we have position data, hint at the direction we were moving
                if (mc.player != null && posHistory.size() >= 2) {
                    PosSnapshot latest = posHistory.getLast();
                    PosSnapshot prev = posHistory.get(posHistory.size() - 2);

                    double dx = latest.x - prev.x;
                    double dz = latest.z - prev.z;
                    double dist = Math.sqrt(dx * dx + dz * dz);

                    if (dist > 1.0) {
                        // Project forward in the direction we're moving
                        double nx = dx / dist;
                        double nz = dz / dist;
                        // Guess player is ~100 blocks ahead in our direction of movement
                        double hintX = latest.x + nx * 100;
                        double hintZ = latest.z + nz * 100;
                        int hintChunkX = (int) Math.floor(hintX) >> 4;
                        int hintChunkZ = (int) Math.floor(hintZ) >> 4;

                        if (mc.level != null) {
                            long gameTick = mc.level.getGameTime();
                            if (gameTick - lastAnomalyTick > 100) { // Rate limit
                                timingHints.add(new ChunkPos(hintChunkX, hintChunkZ));
                                lastAnomalyTick = gameTick;
                            }
                        }
                    }
                }
            }
        }
        lastTickNano = now;

        // Track position
        if (mc.player != null) {
            posHistory.addLast(new PosSnapshot(mc.player.getX(), mc.player.getZ(), now));
            if (posHistory.size() > 20) posHistory.removeFirst();
        }
    }

    public Set<ChunkPos> drainTimingHints() {
        Set<ChunkPos> result = new HashSet<>();
        ChunkPos cp;
        while ((cp = timingHints.poll()) != null) result.add(cp);
        return result;
    }

    public double getCurrentAvgMs() {
        if (keepAliveTimes.size() < 5) return -1;
        return keepAliveTimes.stream()
                .skip(Math.max(0, keepAliveTimes.size() - 10))
                .mapToLong(Long::longValue).average().orElse(-1);
    }

    public double getBaselineMs() { return baselineMs; }
    public int getAnomalyCount() { return anomalyCount; }
    public int getTickAnomalyCount() { return tickAnomalyCount; }
    public boolean isLearning() { return learningTicks < LEARNING_PERIOD; }

    public void reset() {
        keepAliveTimes.clear();
        tickIntervals.clear();
        posHistory.clear();
        timingHints.clear();
        baselineMs = -1;
        baselineTickMs = -1;
        learningTicks = 0;
        anomalyCount = 0;
        tickAnomalyCount = 0;
        lastTickNano = 0;
        lastAnomalyTick = 0;
    }

    private static class PosSnapshot {
        final double x, z;
        final long nanoTime;
        PosSnapshot(double x, double z, long nano) {
            this.x = x; this.z = z; this.nanoTime = nano;
        }
    }
}
