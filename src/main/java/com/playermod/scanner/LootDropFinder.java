package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * LootDropFinder v1.0 — Predicts DonutSMP loot drop coordinates using world seed
 * 
 * Uses Java Random seeded with worldSeed + various offsets to predict
 * where server-side loot drops will spawn. Tests multiple common
 * loot drop plugin algorithms.
 */
public class LootDropFinder {
    
    private static final LootDropFinder INSTANCE = new LootDropFinder();
    public static LootDropFinder getInstance() { return INSTANCE; }
    
    // DonutSMP world seed
    private static final long WORLD_SEED = 6608149111735331168L;
    
    // Common loot drop radius ranges used by plugins
    private static final int[] RADII = {5000, 10000, 15000, 20000, 25000, 30000};
    
    // Store predicted locations
    private final List<LootDropLocation> predictions = new ArrayList<>();
    private long lastPredictionTime = 0;
    private int currentAlgorithm = 0;
    
    // Known past drop locations for calibration
    private final List<BlockPos> knownDrops = new ArrayList<>();
    
    public static class LootDropLocation {
        public final int x;
        public final int z;
        public final int y;
        public final String algorithm;
        public final double confidence;
        public final int sequence;
        
        public LootDropLocation(int x, int z, int y, String algorithm, double confidence, int seq) {
            this.x = x;
            this.z = z;
            this.y = y;
            this.algorithm = algorithm;
            this.confidence = confidence;
            this.sequence = seq;
        }
    }
    
    /**
     * Generate predictions using multiple common algorithms
     */
    public void generatePredictions(int count) {
        predictions.clear();
        
        // Algorithm 1: seed + sequential counter (most common)
        for (int i = 0; i < count; i++) {
            generateAlgo1(i);
        }
        
        // Algorithm 2: seed * prime + counter
        for (int i = 0; i < count; i++) {
            generateAlgo2(i);
        }
        
        // Algorithm 3: seed XOR tick-based (time-based drops)
        for (int i = 0; i < count; i++) {
            generateAlgo3(i);
        }
        
        // Algorithm 4: seed + day counter (daily drops)
        for (int i = 0; i < count; i++) {
            generateAlgo4(i);
        }
        
        // Algorithm 5: Hashed seed with salt (like structure generation)
        for (int i = 0; i < count; i++) {
            generateAlgo5(i);
        }
        
        lastPredictionTime = System.currentTimeMillis();
    }
    
    // Algorithm 1: Simple seed + counter
    private void generateAlgo1(int seq) {
        Random rng = new Random(WORLD_SEED + seq);
        int radius = 20000; // common default
        int x = rng.nextInt(radius * 2) - radius;
        int z = rng.nextInt(radius * 2) - radius;
        predictions.add(new LootDropLocation(x, z, 64, "Seed+Counter", 0.3, seq));
    }
    
    // Algorithm 2: Seed * prime + counter (Spigot-style)
    private void generateAlgo2(int seq) {
        Random rng = new Random(WORLD_SEED * 341873128712L + seq * 132897987541L);
        int radius = 20000;
        int x = rng.nextInt(radius * 2) - radius;
        int z = rng.nextInt(radius * 2) - radius;
        predictions.add(new LootDropLocation(x, z, 64, "Prime*Seed", 0.3, seq));
    }
    
    // Algorithm 3: Seed XOR with time-based offset (hourly drops)
    private void generateAlgo3(int seq) {
        // Predict for next N hours
        long currentHour = System.currentTimeMillis() / 3600000L;
        Random rng = new Random(WORLD_SEED ^ (currentHour + seq));
        int radius = 15000;
        int x = rng.nextInt(radius * 2) - radius;
        int z = rng.nextInt(radius * 2) - radius;
        predictions.add(new LootDropLocation(x, z, 64, "Seed^Hour", 0.25, seq));
    }
    
    // Algorithm 4: Day-based drops
    private void generateAlgo4(int seq) {
        long currentDay = System.currentTimeMillis() / 86400000L;
        Random rng = new Random(WORLD_SEED + (currentDay + seq) * 1337L);
        int radius = 20000;
        int x = rng.nextInt(radius * 2) - radius;
        int z = rng.nextInt(radius * 2) - radius;
        predictions.add(new LootDropLocation(x, z, 64, "Seed+Day", 0.25, seq));
    }
    
    // Algorithm 5: Structure-style (salt-based)
    private void generateAlgo5(int seq) {
        // Uses same algorithm as MC structure placement
        long salt = 10387320L; // custom salt guess
        long a = seq * 341873128712L + seq * 132897987541L + WORLD_SEED + salt;
        Random rng = new Random(a);
        int spacing = 100; // chunks
        int separation = 20;
        int cx = rng.nextInt(spacing - separation);
        int cz = rng.nextInt(spacing - separation);
        predictions.add(new LootDropLocation(cx * 16, cz * 16, 64, "Structure-Salt", 0.2, seq));
    }
    
    /**
     * Add a known drop location for calibration
     * When we know where drops actually landed, we can match algorithms
     */
    public void addKnownDrop(int x, int z) {
        knownDrops.add(new BlockPos(x, 64, z));
        calibrate();
    }
    
    /**
     * Calibrate — test which algorithm matches known drops
     */
    private void calibrate() {
        if (knownDrops.size() < 2) return;
        
        // Test each algorithm against known drops
        String[] algoNames = {"Seed+Counter", "Prime*Seed", "Seed^Hour", "Seed+Day", "Structure-Salt"};
        
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        
        mc.player.sendSystemMessage(Component.literal(
            "\u00a7d[LootDrop] \u00a7eTesting " + knownDrops.size() + " known drops against algorithms..."));
        
        // For each algorithm, check if any sequence number produces a match
        for (String algo : algoNames) {
            int matches = 0;
            for (int seq = 0; seq < 1000; seq++) {
                LootDropLocation pred = predictWithAlgo(algo, seq);
                if (pred == null) continue;
                
                for (BlockPos known : knownDrops) {
                    // Check if prediction is within 100 blocks of known
                    double dist = Math.sqrt(
                        Math.pow(pred.x - known.getX(), 2) + 
                        Math.pow(pred.z - known.getZ(), 2));
                    if (dist < 100) {
                        matches++;
                    }
                }
            }
            if (matches > 0) {
                mc.player.sendSystemMessage(Component.literal(
                    "\u00a7d[LootDrop] \u00a7a" + algo + " matched " + matches + " drops!"));
            }
        }
    }
    
    private LootDropLocation predictWithAlgo(String algo, int seq) {
        switch (algo) {
            case "Seed+Counter": {
                Random rng = new Random(WORLD_SEED + seq);
                int r = 20000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, 64, algo, 1.0, seq);
            }
            case "Prime*Seed": {
                Random rng = new Random(WORLD_SEED * 341873128712L + seq * 132897987541L);
                int r = 20000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, 64, algo, 1.0, seq);
            }
            case "Seed^Hour": {
                long h = System.currentTimeMillis() / 3600000L;
                Random rng = new Random(WORLD_SEED ^ (h + seq));
                int r = 15000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, 64, algo, 1.0, seq);
            }
            case "Seed+Day": {
                long d = System.currentTimeMillis() / 86400000L;
                Random rng = new Random(WORLD_SEED + (d + seq) * 1337L);
                int r = 20000;
                return new LootDropLocation(rng.nextInt(r*2)-r, rng.nextInt(r*2)-r, 64, algo, 1.0, seq);
            }
            case "Structure-Salt": {
                long salt = 10387320L;
                long a = seq * 341873128712L + seq * 132897987541L + WORLD_SEED + salt;
                Random rng = new Random(a);
                int spacing = 100, sep = 20;
                int cx = rng.nextInt(spacing - sep);
                int cz = rng.nextInt(spacing - sep);
                return new LootDropLocation(cx*16, cz*16, 64, algo, 1.0, seq);
            }
        }
        return null;
    }
    
    /**
     * Parse chat messages for loot drop coordinate announcements
     * DonutSMP announces drops in chat with coordinates
     */
    public void onChatMessage(String message) {
        // Common patterns: "Loot drop at X: 1234 Z: -5678"
        // "Loot drop spawned at (1234, -5678)"
        // "[LootDrop] X: 1234 Z: -5678"
        String lower = message.toLowerCase();
        if (!lower.contains("loot") && !lower.contains("drop") && !lower.contains("supply") && !lower.contains("crate")) {
            return;
        }
        
        // Try to extract coordinates
        try {
            int x = 0, z = 0;
            boolean found = false;
            
            // Pattern: X: 1234 Z: -5678
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "[xX][:=]\\s*(-?\\d+).*?[zZ][:=]\\s*(-?\\d+)").matcher(message);
            if (m.find()) {
                x = Integer.parseInt(m.group(1));
                z = Integer.parseInt(m.group(2));
                found = true;
            }
            
            // Pattern: (1234, -5678) or (1234, 64, -5678)
            if (!found) {
                m = java.util.regex.Pattern.compile(
                    "\\((-?\\d+),\\s*(?:-?\\d+,\\s*)?(-?\\d+)\\)").matcher(message);
                if (m.find()) {
                    x = Integer.parseInt(m.group(1));
                    z = Integer.parseInt(m.group(2));
                    found = true;
                }
            }
            
            // Pattern: at -1234, -5678 or at -1234 -5678
            if (!found) {
                m = java.util.regex.Pattern.compile(
                    "at\\s+(-?\\d+)[,\\s]+(-?\\d+)").matcher(lower);
                if (m.find()) {
                    x = Integer.parseInt(m.group(1));
                    z = Integer.parseInt(m.group(2));
                    found = true;
                }
            }
            
            if (found) {
                addKnownDrop(x, z);
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.sendSystemMessage(Component.literal(
                        "\u00a7d[LootDrop] \u00a7aRecorded drop at X=" + x + " Z=" + z + 
                        " (" + knownDrops.size() + " total)"));
                }
            }
        } catch (Exception e) {
            // ignore parse errors
        }
    }
    
    /**
     * Display current predictions
     */
    public void showPredictions() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        
        if (predictions.isEmpty()) {
            generatePredictions(10);
        }
        
        mc.player.sendSystemMessage(Component.literal(
            "\u00a7d[LootDrop] \u00a76=== Predicted Locations ==="));
        
        // Show top predictions sorted by confidence
        predictions.stream()
            .sorted((a, b) -> Double.compare(b.confidence, a.confidence))
            .limit(10)
            .forEach(loc -> {
                mc.player.sendSystemMessage(Component.literal(
                    "\u00a7d[LootDrop] \u00a7f" + loc.algorithm + 
                    " #" + loc.sequence +
                    " \u00a7eX=" + loc.x + " Z=" + loc.z +
                    " \u00a77(" + (int)(loc.confidence * 100) + "%)"));
            });
            
        mc.player.sendSystemMessage(Component.literal(
            "\u00a7d[LootDrop] \u00a77Record drops with /lootdrop add <x> <z> to calibrate"));
    }
    
    public List<LootDropLocation> getPredictions() {
        if (predictions.isEmpty()) generatePredictions(10);
        return predictions;
    }
    
    public List<BlockPos> getKnownDrops() {
        return knownDrops;
    }
    
    public void resetAll() {
        predictions.clear();
        knownDrops.clear();
    }
}
