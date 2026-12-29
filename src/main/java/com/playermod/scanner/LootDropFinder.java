package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * LootDropFinder v2.0 — DonutSMP loot drop detection + prediction
 *
 * (A) CHAT WAYPOINT: When server announces a loot drop in chat,
 *     automatically creates a beam/waypoint with distance + direction.
 *     Shows gold beam at drop coords, auto-expires after 10 minutes.
 *
 * (B) SEED PREDICTION: Predicts next loot drop locations using
 *     world seed + multiple algorithms. Calibrates against known drops
 *     to find the best matching algorithm.
 *
 * Uses world seed: 6608149111735331168
 */
public class LootDropFinder {

    private static final LootDropFinder INSTANCE = new LootDropFinder();
    public static LootDropFinder getInstance() { return INSTANCE; }

    // DonutSMP world seed
    private static final long WORLD_SEED = 6608149111735331168L;

    // === ACTIVE DROP WAYPOINTS (from chat announcements) ===
    private final CopyOnWriteArrayList<DropWaypoint> activeWaypoints = new CopyOnWriteArrayList<>();
    private static final long WAYPOINT_EXPIRE_MS = 600_000; // 10 minutes

    // === PREDICTIONS ===
    private final List<LootDropLocation> predictions = new ArrayList<>();
    private long lastPredictionTime = 0;

    // === KNOWN DROPS for calibration ===
    private final CopyOnWriteArrayList<KnownDrop> knownDrops = new CopyOnWriteArrayList<>();

    // === BEST ALGORITHM tracking ===
    private String bestAlgorithm = null;
    private int bestAlgoMatches = 0;
    private int bestAlgoSequenceOffset = 0; // what sequence # the server is on

    // ==========================================
    // DATA CLASSES
    // ==========================================

    public static class DropWaypoint {
        public final int x;
        public final int z;
        public final long timestamp;
        public final String source; // "CHAT" or "PREDICT"

        public DropWaypoint(int x, int z, String source) {
            this.x = x;
            this.z = z;
            this.timestamp = System.currentTimeMillis();
            this.source = source;
        }

        public boolean isExpired() {
            return System.currentTimeMillis() - timestamp > WAYPOINT_EXPIRE_MS;
        }

        public String getTimeAgo() {
            long ago = (System.currentTimeMillis() - timestamp) / 1000;
            if (ago < 60) return ago + "s ago";
            return (ago / 60) + "m" + (ago % 60) + "s ago";
        }

        public int getDistanceTo(double px, double pz) {
            return (int) Math.sqrt((x - px) * (x - px) + (z - pz) * (z - pz));
        }
    }

    public static class KnownDrop {
        public final int x;
        public final int z;
        public final long timestamp;

        public KnownDrop(int x, int z) {
            this.x = x;
            this.z = z;
            this.timestamp = System.currentTimeMillis();
        }
    }

    public static class LootDropLocation {
        public final int x;
        public final int z;
        public final String algorithm;
        public final double confidence;
        public final int sequence;

        public LootDropLocation(int x, int z, String algorithm, double confidence, int seq) {
            this.x = x;
            this.z = z;
            this.algorithm = algorithm;
            this.confidence = confidence;
            this.sequence = seq;
        }
    }

    // ==========================================
    // (A) CHAT WAYPOINT — parse + create beam
    // ==========================================

    /**
     * Parse chat messages for loot drop coordinate announcements.
     * When found, creates a waypoint beam visible on HUD.
     */
    public void onChatMessage(String message) {
        // Match common DonutSMP loot drop patterns
        String lower = message.toLowerCase();
        if (!lower.contains("loot") && !lower.contains("drop") &&
            !lower.contains("supply") && !lower.contains("crate") &&
            !lower.contains("airdrop") && !lower.contains("event")) {
            return;
        }

        try {
            int x = 0, z = 0;
            boolean found = false;

            // Pattern 1: X: 1234 Z: -5678
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "[xX][:=]\\s*(-?\\d+).*?[zZ][:=]\\s*(-?\\d+)").matcher(message);
            if (m.find()) {
                x = Integer.parseInt(m.group(1));
                z = Integer.parseInt(m.group(2));
                found = true;
            }

            // Pattern 2: (1234, -5678) or (1234, 64, -5678)
            if (!found) {
                m = java.util.regex.Pattern.compile(
                    "\\((-?\\d+),\\s*(?:-?\\d+,\\s*)?(-?\\d+)\\)").matcher(message);
                if (m.find()) {
                    x = Integer.parseInt(m.group(1));
                    z = Integer.parseInt(m.group(2));
                    found = true;
                }
            }

            // Pattern 3: at -1234, -5678 or at -1234 -5678
            if (!found) {
                m = java.util.regex.Pattern.compile(
                    "at\\s+(-?\\d+)[,\\s]+(-?\\d+)").matcher(lower);
                if (m.find()) {
                    x = Integer.parseInt(m.group(1));
                    z = Integer.parseInt(m.group(2));
                    found = true;
                }
            }

            // Pattern 4: coords -1234 -5678 or coordinates 1234 -5678
            if (!found) {
                m = java.util.regex.Pattern.compile(
                    "(?:coords?|coordinates?)\\s+(-?\\d+)[,\\s]+(-?\\d+)").matcher(lower);
                if (m.find()) {
                    x = Integer.parseInt(m.group(1));
                    z = Integer.parseInt(m.group(2));
                    found = true;
                }
            }

            // Pattern 5: bare numbers after drop keywords: "1234, -5678" or "1234 -5678"
            if (!found) {
                m = java.util.regex.Pattern.compile(
                    "(-?\\d{2,6})[,\\s]+(-?\\d{2,6})").matcher(message);
                if (m.find()) {
                    x = Integer.parseInt(m.group(1));
                    z = Integer.parseInt(m.group(2));
                    // Only accept if numbers look like coords (not too small)
                    if (Math.abs(x) >= 10 || Math.abs(z) >= 10) {
                        found = true;
                    }
                }
            }

            if (found) {
                // Create waypoint beam
                DropWaypoint wp = new DropWaypoint(x, z, "CHAT");
                activeWaypoints.add(wp);

                // Also record for calibration
                knownDrops.add(new KnownDrop(x, z));
                calibrate();

                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    int dist = wp.getDistanceTo(mc.player.getX(), mc.player.getZ());

                    // Direction
                    double dx = x - mc.player.getX();
                    double dz = z - mc.player.getZ();
                    String dir = getDirection(dx, dz);

                    mc.player.sendSystemMessage(Component.literal(
                        "\u00a76\u00a7l[LOOT DROP] \u00a7eX=" + x + " Z=" + z +
                        " \u00a7f| " + dist + "b " + dir +
                        " \u00a77| Beam active 10min"));

                    // Play ding
                    try {
                        mc.player.playSound(
                            net.minecraft.sounds.SoundEvents.NOTE_BLOCK_CHIME.value(), 1.0f, 1.5f);
                    } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) {
            // ignore parse errors
        }
    }

    private String getDirection(double dx, double dz) {
        double angle = Math.toDegrees(Math.atan2(dz, dx));
        if (angle < 0) angle += 360;
        // Compass: 0=E, 90=S, 180=W, 270=N (MC coords)
        if (angle < 22.5 || angle >= 337.5) return "E";
        if (angle < 67.5) return "SE";
        if (angle < 112.5) return "S";
        if (angle < 157.5) return "SW";
        if (angle < 202.5) return "W";
        if (angle < 247.5) return "NW";
        if (angle < 292.5) return "N";
        return "NE";
    }

    // ==========================================
    // (B) SEED PREDICTION — multiple algorithms
    // ==========================================

    /**
     * Generate predictions using multiple common lootdrop plugin algorithms.
     * Tests 8 different seeding strategies.
     */
    public void generatePredictions(int count) {
        predictions.clear();

        // If we have a calibrated best algorithm, prioritize it
        if (bestAlgorithm != null) {
            for (int i = 0; i < count * 3; i++) {
                LootDropLocation loc = predictWithAlgo(bestAlgorithm, bestAlgoSequenceOffset + i);
                if (loc != null) {
                    predictions.add(new LootDropLocation(loc.x, loc.z, loc.algorithm,
                        0.7 + 0.3 * Math.max(0, 1.0 - i * 0.1), loc.sequence));
                }
            }
        }

        // Also generate from all algorithms (lower confidence if uncalibrated)
        double baseConf = bestAlgorithm != null ? 0.15 : 0.25;
        for (int i = 0; i < count; i++) {
            generateAlgo("Seed+Counter", WORLD_SEED + i, 20000, baseConf, i);
            generateAlgo("Prime*Seed", WORLD_SEED * 341873128712L + i * 132897987541L, 20000, baseConf, i);
            generateAlgoHourly("Seed^Hour", i, 15000, baseConf);
            generateAlgoDaily("Seed+Day", i, 20000, baseConf);
            generateAlgoStructure("Structure-Salt", 10387320L, i, baseConf);
            generateAlgo("Seed*Golden", (long)(WORLD_SEED * 1.6180339887 + i * 7919L), 25000, baseConf, i);
            generateAlgoMixed("SeedXorTime", i, 20000, baseConf);
            generateAlgoChunk("ChunkGrid", i, baseConf);
        }

        lastPredictionTime = System.currentTimeMillis();
    }

    private void generateAlgo(String name, long seed, int radius, double conf, int seq) {
        Random rng = new Random(seed);
        int x = rng.nextInt(radius * 2) - radius;
        int z = rng.nextInt(radius * 2) - radius;
        predictions.add(new LootDropLocation(x, z, name, conf, seq));
    }

    private void generateAlgoHourly(String name, int seq, int radius, double conf) {
        long currentHour = System.currentTimeMillis() / 3600000L;
        Random rng = new Random(WORLD_SEED ^ (currentHour + seq));
        int x = rng.nextInt(radius * 2) - radius;
        int z = rng.nextInt(radius * 2) - radius;
        predictions.add(new LootDropLocation(x, z, name, conf, seq));
    }

    private void generateAlgoDaily(String name, int seq, int radius, double conf) {
        long currentDay = System.currentTimeMillis() / 86400000L;
        Random rng = new Random(WORLD_SEED + (currentDay + seq) * 1337L);
        int x = rng.nextInt(radius * 2) - radius;
        int z = rng.nextInt(radius * 2) - radius;
        predictions.add(new LootDropLocation(x, z, name, conf, seq));
    }

    private void generateAlgoStructure(String name, long salt, int seq, double conf) {
        long a = seq * 341873128712L + seq * 132897987541L + WORLD_SEED + salt;
        Random rng = new Random(a);
        int spacing = 100;
        int separation = 20;
        int cx = rng.nextInt(spacing - separation);
        int cz = rng.nextInt(spacing - separation);
        predictions.add(new LootDropLocation(cx * 16, cz * 16, name, conf, seq));
    }

    private void generateAlgoMixed(String name, int seq, int radius, double conf) {
        // XOR seed with both time-of-day and day counter
        long hours = System.currentTimeMillis() / 3600000L;
        long days = System.currentTimeMillis() / 86400000L;
        Random rng = new Random((WORLD_SEED ^ hours) + days * 31337L + seq * 65537L);
        int x = rng.nextInt(radius * 2) - radius;
        int z = rng.nextInt(radius * 2) - radius;
        predictions.add(new LootDropLocation(x, z, name, conf, seq));
    }

    private void generateAlgoChunk(String name, int seq, double conf) {
        // Grid-based: some plugins spawn in chunk-aligned grids
        Random rng = new Random(WORLD_SEED + seq * 48271L);
        int gridSize = 500; // blocks between grid points
        int gridX = rng.nextInt(80) - 40; // grid cell -40 to +40
        int gridZ = rng.nextInt(80) - 40;
        int x = gridX * gridSize + rng.nextInt(gridSize / 2);
        int z = gridZ * gridSize + rng.nextInt(gridSize / 2);
        predictions.add(new LootDropLocation(x, z, name, conf, seq));
    }

    // ==========================================
    // CALIBRATION — match algorithms to known drops
    // ==========================================

    private void calibrate() {
        if (knownDrops.size() < 2) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        String[] algoNames = {"Seed+Counter", "Prime*Seed", "Seed^Hour", "Seed+Day",
            "Structure-Salt", "Seed*Golden", "SeedXorTime", "ChunkGrid"};

        int overallBestMatches = 0;
        String overallBestAlgo = null;
        int overallBestOffset = 0;

        for (String algo : algoNames) {
            int algoMatches = 0;
            int bestSeqForAlgo = 0;

            // Test sequences 0-2000
            for (int seq = 0; seq < 2000; seq++) {
                LootDropLocation pred = predictWithAlgo(algo, seq);
                if (pred == null) continue;

                for (KnownDrop known : knownDrops) {
                    double dist = Math.sqrt(
                        Math.pow(pred.x - known.x, 2) +
                        Math.pow(pred.z - known.z, 2));
                    if (dist < 200) { // within 200 blocks = match
                        algoMatches++;
                        if (algoMatches == 1) bestSeqForAlgo = seq;
                    }
                }
            }

            if (algoMatches > overallBestMatches) {
                overallBestMatches = algoMatches;
                overallBestAlgo = algo;
                overallBestOffset = bestSeqForAlgo;
            }

            if (algoMatches > 0) {
                mc.player.sendSystemMessage(Component.literal(
                    "\u00a76[LootDrop] \u00a7a" + algo + " \u00a7fmatched " +
                    algoMatches + "/" + knownDrops.size() + " drops"));
            }
        }

        if (overallBestMatches >= 2) {
            bestAlgorithm = overallBestAlgo;
            bestAlgoMatches = overallBestMatches;
            bestAlgoSequenceOffset = overallBestOffset + knownDrops.size();
            mc.player.sendSystemMessage(Component.literal(
                "\u00a76\u00a7l[LootDrop] \u00a7aBEST ALGORITHM: " + bestAlgorithm +
                " \u00a7f(" + bestAlgoMatches + " matches) — predictions upgraded!"));
        }
    }

    private LootDropLocation predictWithAlgo(String algo, int seq) {
        switch (algo) {
            case "Seed+Counter": {
                Random rng = new Random(WORLD_SEED + seq);
                int r = 20000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, algo, 1.0, seq);
            }
            case "Prime*Seed": {
                Random rng = new Random(WORLD_SEED * 341873128712L + seq * 132897987541L);
                int r = 20000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, algo, 1.0, seq);
            }
            case "Seed^Hour": {
                long h = System.currentTimeMillis() / 3600000L;
                Random rng = new Random(WORLD_SEED ^ (h + seq));
                int r = 15000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, algo, 1.0, seq);
            }
            case "Seed+Day": {
                long d = System.currentTimeMillis() / 86400000L;
                Random rng = new Random(WORLD_SEED + (d + seq) * 1337L);
                int r = 20000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, algo, 1.0, seq);
            }
            case "Structure-Salt": {
                long salt = 10387320L;
                long a = seq * 341873128712L + seq * 132897987541L + WORLD_SEED + salt;
                Random rng = new Random(a);
                int spacing = 100, sep = 20;
                int cx = rng.nextInt(spacing - sep);
                int cz = rng.nextInt(spacing - sep);
                return new LootDropLocation(cx*16, cz*16, algo, 1.0, seq);
            }
            case "Seed*Golden": {
                Random rng = new Random((long)(WORLD_SEED * 1.6180339887 + seq * 7919L));
                int r = 25000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, algo, 1.0, seq);
            }
            case "SeedXorTime": {
                long hours = System.currentTimeMillis() / 3600000L;
                long days = System.currentTimeMillis() / 86400000L;
                Random rng = new Random((WORLD_SEED ^ hours) + days * 31337L + seq * 65537L);
                int r = 20000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, algo, 1.0, seq);
            }
            case "ChunkGrid": {
                Random rng = new Random(WORLD_SEED + seq * 48271L);
                int gridSize = 500;
                int gridX = rng.nextInt(80) - 40;
                int gridZ = rng.nextInt(80) - 40;
                int x = gridX * gridSize + rng.nextInt(gridSize / 2);
                int z = gridZ * gridSize + rng.nextInt(gridSize / 2);
                return new LootDropLocation(x, z, algo, 1.0, seq);
            }
        }
        return null;
    }

    // ==========================================
    // PUBLIC API
    // ==========================================

    /**
     * Add a known drop for calibration (manual command)
     */
    public void addKnownDrop(int x, int z) {
        knownDrops.add(new KnownDrop(x, z));
        calibrate();
    }

    /**
     * Display predictions in chat
     */
    public void showPredictions() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        generatePredictions(10);

        mc.player.sendSystemMessage(Component.literal(
            "\u00a76\u00a7l[LootDrop] === Predictions ==="));

        if (bestAlgorithm != null) {
            mc.player.sendSystemMessage(Component.literal(
                "\u00a76[LootDrop] \u00a7aBest algo: " + bestAlgorithm +
                " (" + bestAlgoMatches + " matches)"));
        }

        // Show top predictions sorted by confidence
        predictions.stream()
            .sorted((a, b) -> Double.compare(b.confidence, a.confidence))
            .limit(10)
            .forEach(loc -> {
                int dist = 0;
                if (mc.player != null) {
                    dist = (int) Math.sqrt(Math.pow(loc.x - mc.player.getX(), 2) +
                        Math.pow(loc.z - mc.player.getZ(), 2));
                }
                mc.player.sendSystemMessage(Component.literal(
                    "\u00a76[LootDrop] \u00a7f" + loc.algorithm +
                    " #" + loc.sequence +
                    " \u00a7eX=" + loc.x + " Z=" + loc.z +
                    " \u00a77" + (int)(loc.confidence * 100) + "% | " + dist + "b"));
            });

        // Show active waypoints
        if (!activeWaypoints.isEmpty()) {
            mc.player.sendSystemMessage(Component.literal(
                "\u00a76[LootDrop] \u00a7fActive waypoints: " + activeWaypoints.size()));
        }

        mc.player.sendSystemMessage(Component.literal(
            "\u00a76[LootDrop] \u00a77Known drops: " + knownDrops.size() +
            " | Record: type coords in chat or wait for announce"));
    }

    /**
     * Get active waypoints (for HUD rendering)
     */
    public List<DropWaypoint> getActiveWaypoints() {
        // Clean expired
        activeWaypoints.removeIf(DropWaypoint::isExpired);
        return new ArrayList<>(activeWaypoints);
    }

    /**
     * Add a prediction waypoint (from L keybind - show best prediction as beam)
     */
    public void showPredictionBeams() {
        generatePredictions(5);

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        // Add top 3 predictions as waypoints
        predictions.stream()
            .sorted((a, b) -> Double.compare(b.confidence, a.confidence))
            .limit(3)
            .forEach(loc -> {
                activeWaypoints.add(new DropWaypoint(loc.x, loc.z, "PREDICT"));
            });

        mc.player.sendSystemMessage(Component.literal(
            "\u00a76[LootDrop] \u00a7eShowing top 3 prediction beams (5min)"));
    }

    public List<LootDropLocation> getPredictions() {
        if (predictions.isEmpty()) generatePredictions(10);
        return predictions;
    }

    public List<KnownDrop> getKnownDrops() {
        return new ArrayList<>(knownDrops);
    }

    public String getBestAlgorithm() { return bestAlgorithm; }

    public void resetAll() {
        predictions.clear();
        knownDrops.clear();
        activeWaypoints.clear();
        bestAlgorithm = null;
        bestAlgoMatches = 0;
    }
}
