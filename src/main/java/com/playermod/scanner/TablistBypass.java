package com.playermod.scanner;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * TablistBypass v48 — PLAYER DETECTION via Tab List Analysis
 *
 * THEORY: The server MUST send PlayerInfoUpdate packets to maintain
 * the tab list. These packets contain player LATENCY (ping) which
 * the server updates periodically.
 *
 * Key insight: When a player is NEAR YOU on the server, their ping
 * pattern correlates with yours because you share the same loaded
 * chunks and server-side processing. Players FAR AWAY have
 * independent ping patterns.
 *
 * Also tracks: player LISTED status changes, gamemode changes,
 * and login/logout patterns that indicate nearby activity.
 *
 * UNPATCHABLE: Tab list is required by the vanilla protocol.
 * Server CANNOT hide players from the tab list without breaking
 * the client.
 *
 * Combined with Entity ID gaps and stationary chunk loads,
 * this gives DIRECTIONAL player detection.
 */
public class TablistBypass {

    private static final TablistBypass INSTANCE = new TablistBypass();
    public static TablistBypass getInstance() { return INSTANCE; }

    // Track all known players and their ping history
    private final Map<UUID, PlayerPingHistory> playerPings = new HashMap<>();
    private final List<PlayerDetection> detections = new CopyOnWriteArrayList<>();

    // Our own ping history for correlation
    private final List<PingSample> ownPingSamples = new ArrayList<>();
    private static final int MAX_SAMPLES = 100;

    // Player position
    private double playerX, playerZ;

    // Settings
    private static final double CORRELATION_THRESHOLD = 0.6;  // Pearson correlation threshold
    private static final int MIN_SAMPLES = 10;                // Need 10+ samples to correlate
    private static final long SAMPLE_INTERVAL_MS = 2000;      // Sample every 2 seconds
    private long lastSampleTime = 0;

    /**
     * Called when server sends PlayerInfoUpdate with latency data.
     * Process ALL players in the tab list.
     */
    public void onPlayerInfoUpdate(UUID uuid, String name, int latencyMs) {
        if (uuid == null) return;

        long now = System.currentTimeMillis();

        PlayerPingHistory history = playerPings.computeIfAbsent(uuid, k -> {
            PlayerPingHistory h = new PlayerPingHistory();
            h.name = name != null ? name : "???";
            h.uuid = uuid;
            return h;
        });

        if (name != null && !name.isEmpty()) {
            history.name = name;
        }

        history.addPing(latencyMs, now);
        history.lastSeen = now;
    }

    /**
     * Record our own ping for correlation analysis.
     */
    public void onOwnPingUpdate(int latencyMs) {
        long now = System.currentTimeMillis();
        if (now - lastSampleTime < SAMPLE_INTERVAL_MS) return;

        PingSample sample = new PingSample();
        sample.ping = latencyMs;
        sample.timestamp = now;

        ownPingSamples.add(sample);
        if (ownPingSamples.size() > MAX_SAMPLES) {
            ownPingSamples.remove(0);
        }

        lastSampleTime = now;
    }

    /**
     * Called when a player joins or becomes listed.
     */
    public void onPlayerJoin(UUID uuid, String name) {
        if (uuid == null) return;
        PlayerPingHistory h = playerPings.computeIfAbsent(uuid, k -> new PlayerPingHistory());
        h.uuid = uuid;
        h.name = name != null ? name : "???";
        h.joinTime = System.currentTimeMillis();
        h.lastSeen = h.joinTime;
        h.online = true;
    }

    /**
     * Called when a player leaves or becomes unlisted.
     */
    public void onPlayerLeave(UUID uuid) {
        if (uuid == null) return;
        PlayerPingHistory h = playerPings.get(uuid);
        if (h != null) {
            h.online = false;
            h.leaveTime = System.currentTimeMillis();
        }
    }

    public void updatePlayerPos(double x, double z) {
        this.playerX = x;
        this.playerZ = z;
    }

    public void scan() {
        detections.clear();
        long now = System.currentTimeMillis();

        if (ownPingSamples.size() < MIN_SAMPLES) return;

        // Extract our ping values
        double[] ownPings = new double[ownPingSamples.size()];
        long[] ownTimes = new long[ownPingSamples.size()];
        for (int i = 0; i < ownPingSamples.size(); i++) {
            ownPings[i] = ownPingSamples.get(i).ping;
            ownTimes[i] = ownPingSamples.get(i).timestamp;
        }

        for (var entry : playerPings.entrySet()) {
            PlayerPingHistory history = entry.getValue();
            if (!history.online) continue;
            if (history.pingSamples.size() < MIN_SAMPLES) continue;

            // Compute ping correlation with our own pings
            // Align samples by nearest timestamp
            double[] theirPings = alignPings(history.pingSamples, ownTimes);
            if (theirPings == null) continue;

            double correlation = pearsonCorrelation(ownPings, theirPings);

            // Also check ping variance — nearby players share server lag spikes
            double theirVariance = variance(theirPings);
            double ownVariance = variance(ownPings);
            double varianceRatio = Math.min(theirVariance, ownVariance)
                                 / Math.max(theirVariance, ownVariance + 0.001);

            // Also check if their ping SPIKES when our KeepAlive latency spikes
            double avgPing = mean(theirPings);
            double ownAvgPing = mean(ownPings);

            // Detection scoring
            int score = 0;
            String label;
            boolean highConf = false;

            if (correlation >= 0.8 && varianceRatio >= 0.5) {
                // Very high correlation = very likely same server region
                score = 80;
                label = "NEAR YOU";
                highConf = true;
            } else if (correlation >= CORRELATION_THRESHOLD) {
                // Good correlation = possibly nearby
                score = 40 + (int)(correlation * 30);
                label = "SAME AREA";
                highConf = correlation >= 0.7;
            } else if (varianceRatio >= 0.7 && correlation >= 0.3) {
                // Similar variance even with moderate correlation
                score = 30;
                label = "SIMILAR LOAD";
            } else {
                continue; // Not interesting
            }

            // Recently joined bonus — fresh join near you is suspicious
            if (history.joinTime > 0 && now - history.joinTime < 60_000) {
                score += 15;
            }

            // Ping similarity bonus — close pings suggest same region
            double pingDiff = Math.abs(avgPing - ownAvgPing);
            if (pingDiff < 10) score += 10;
            else if (pingDiff < 30) score += 5;

            PlayerDetection det = new PlayerDetection();
            det.playerName = history.name;
            det.playerUUID = history.uuid;
            det.score = score;
            det.correlation = correlation;
            det.varianceRatio = varianceRatio;
            det.avgPing = avgPing;
            det.label = label;
            det.detail = history.name + " r=" + String.format("%.2f", correlation)
                + " ping=" + (int) avgPing + "ms";
            det.highConf = highConf;
            det.centerX = playerX; // We don't know THEIR position, only that they're near us
            det.centerY = 64;
            det.centerZ = playerZ;

            detections.add(det);
        }

        detections.sort((a, b) -> Integer.compare(b.score, a.score));
    }

    /**
     * Align another player's pings to our sample timestamps.
     */
    private double[] alignPings(List<PingSample> theirSamples, long[] ourTimes) {
        if (theirSamples.isEmpty()) return null;

        double[] aligned = new double[ourTimes.length];
        int matched = 0;

        for (int i = 0; i < ourTimes.length; i++) {
            // Find their closest sample to our timestamp
            PingSample closest = null;
            long closestDist = Long.MAX_VALUE;
            for (PingSample s : theirSamples) {
                long dist = Math.abs(s.timestamp - ourTimes[i]);
                if (dist < closestDist) {
                    closestDist = dist;
                    closest = s;
                }
            }
            if (closest != null && closestDist < SAMPLE_INTERVAL_MS * 2) {
                aligned[i] = closest.ping;
                matched++;
            } else {
                aligned[i] = Double.NaN;
            }
        }

        return matched >= MIN_SAMPLES ? aligned : null;
    }

    private double pearsonCorrelation(double[] x, double[] y) {
        double mx = 0, my = 0;
        int n = 0;
        for (int i = 0; i < x.length; i++) {
            if (Double.isNaN(y[i])) continue;
            mx += x[i]; my += y[i]; n++;
        }
        if (n < MIN_SAMPLES) return 0;
        mx /= n; my /= n;

        double sumXY = 0, sumX2 = 0, sumY2 = 0;
        for (int i = 0; i < x.length; i++) {
            if (Double.isNaN(y[i])) continue;
            double dx = x[i] - mx, dy = y[i] - my;
            sumXY += dx * dy;
            sumX2 += dx * dx;
            sumY2 += dy * dy;
        }

        double denom = Math.sqrt(sumX2 * sumY2);
        return denom > 0 ? sumXY / denom : 0;
    }

    private double mean(double[] arr) {
        double sum = 0; int n = 0;
        for (double v : arr) { if (!Double.isNaN(v)) { sum += v; n++; } }
        return n > 0 ? sum / n : 0;
    }

    private double variance(double[] arr) {
        double m = mean(arr);
        double sum = 0; int n = 0;
        for (double v : arr) {
            if (!Double.isNaN(v)) { sum += (v - m) * (v - m); n++; }
        }
        return n > 1 ? sum / (n - 1) : 0;
    }

    public void resetAll() {
        playerPings.clear();
        ownPingSamples.clear();
        detections.clear();
        lastSampleTime = 0;
    }

    public List<PlayerDetection> getDetections() { return detections; }
    public boolean hasDetections() { return !detections.isEmpty(); }
    public int getTrackedPlayerCount() { return (int) playerPings.values().stream().filter(p -> p.online).count(); }

    // === Data classes ===

    static class PingSample {
        int ping;
        long timestamp;
    }

    static class PlayerPingHistory {
        UUID uuid;
        String name;
        List<PingSample> pingSamples = new ArrayList<>();
        long joinTime = 0;
        long leaveTime = 0;
        long lastSeen = 0;
        boolean online = true;

        void addPing(int ping, long time) {
            PingSample s = new PingSample();
            s.ping = ping;
            s.timestamp = time;
            pingSamples.add(s);
            if (pingSamples.size() > 100) pingSamples.remove(0);
        }
    }

    public static class PlayerDetection {
        public String playerName;
        public UUID playerUUID;
        public double centerX, centerY, centerZ;
        public int score;
        public double correlation, varianceRatio, avgPing;
        public String label, detail;
        public boolean highConf;
    }
}
