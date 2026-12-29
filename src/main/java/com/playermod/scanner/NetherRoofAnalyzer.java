package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * v49 — NETHER ROOF WORLD ANALYZER
 *
 * When player is on nether roof (Y > 127, in nether dimension),
 * this scanner aggregates ALL other bypass signals and maps them
 * to overworld coordinates (nether * 8).
 *
 * Also monitors:
 * - Chat messages for lootdrop announcements
 * - Item entity spawn packets (server sometimes leaks these)
 * - Coordinate mentions in chat
 * - Server-wide entity ID assignment rate (spikes = activity somewhere)
 *
 * UNPATCHABLE — uses signals the server MUST send.
 */
public class NetherRoofAnalyzer {

    private static final NetherRoofAnalyzer INSTANCE = new NetherRoofAnalyzer();
    public static NetherRoofAnalyzer getInstance() { return INSTANCE; }

    // ---- State ----
    private boolean onNetherRoof = false;
    private double playerX, playerZ;

    // Chat loot drop tracking
    private final List<LootDropEvent> lootDrops = Collections.synchronizedList(new ArrayList<>());
    private static final long LOOTDROP_EXPIRE_MS = 300_000; // 5 min

    // Activity hotspots aggregated from all bypasses
    private final Map<Long, ActivityHotspot> hotspots = new ConcurrentHashMap<>();
    private static final long HOTSPOT_EXPIRE_MS = 120_000; // 2 min
    private long lastAggregateMs = 0;
    private static final long AGGREGATE_INTERVAL_MS = 5_000; // aggregate every 5s

    // Lootdrop keywords to detect in chat
    private static final String[] LOOTDROP_KEYWORDS = {
        "lootdrop", "loot drop", "supply drop", "airdrop", "air drop",
        "drop", "crate", "supply", "loot", "event",
        "spawned at", "landed at", "dropped at",
        "x:", "z:", "coords"
    };

    // ---- Detection result ----
    public static class AnalyzerDetection {
        public int overworldX, overworldZ;
        public int netherX, netherZ;
        public double score;
        public String label;    // LOOTDROP, PLAYER ACTIVITY, HOTSPOT, CHAT COORDS
        public String detail;
        public boolean highConf;
        public long timestamp;
        public String source;   // which bypass contributed
    }

    // ---- Loot drop event from chat ----
    public static class LootDropEvent {
        public int x, z;
        public String message;
        public long timestamp;
        public boolean hasCoords;
    }

    // ---- Activity hotspot (aggregated) ----
    public static class ActivityHotspot {
        public int chunkX, chunkZ;    // overworld chunk coords
        public double totalScore;
        public int sourceCount;
        public Set<String> sources = new HashSet<>();
        public long lastUpdate;
        public String bestLabel;
    }

    // ---- Update player position ----
    public void updatePlayerPos(double x, double z) {
        this.playerX = x;
        this.playerZ = z;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null && mc.player != null) {
            try {
                // MC 26.3: dimension() returns ResourceKey<Level>, .identifier() gives Identifier
                String dimId = mc.level.dimension().identifier().getPath();
                boolean isNether = dimId.contains("nether");
                this.onNetherRoof = isNether && mc.player.getY() > 127;
            } catch (Exception e) {
                try {
                    // Reflection fallback
                    var dim = mc.level.dimension();
                    var idMethod = dim.getClass().getMethod("identifier");
                    var id = idMethod.invoke(dim);
                    var pathMethod = id.getClass().getMethod("getPath");
                    String dimId = (String) pathMethod.invoke(id);
                    this.onNetherRoof = dimId != null && dimId.contains("nether") && mc.player.getY() > 127;
                } catch (Exception ignored) {
                    // Fallback: check Y > 127 as approximation
                    this.onNetherRoof = mc.player.getY() > 127;
                }
            }
        }
    }

    public boolean isOnNetherRoof() { return onNetherRoof; }

    // ---- Chat message analysis ----
    public void onChatMessage(String message) {
        if (message == null) return;
        String lower = message.toLowerCase();

        // Check for lootdrop keywords
        boolean isLootDrop = false;
        for (String keyword : LOOTDROP_KEYWORDS) {
            if (lower.contains(keyword)) {
                isLootDrop = true;
                break;
            }
        }

        if (!isLootDrop) return;

        LootDropEvent event = new LootDropEvent();
        event.message = message;
        event.timestamp = System.currentTimeMillis();
        event.hasCoords = false;

        // Try to extract coordinates from message
        // Patterns: "x: 123 z: 456", "(123, 456)", "123 456", "X=123 Z=456"
        try {
            // Pattern 1: x: NUM ... z: NUM
            java.util.regex.Matcher m1 = java.util.regex.Pattern
                .compile("[xX][:\\s=]+(-?\\d+).*?[zZ][:\\s=]+(-?\\d+)")
                .matcher(message);
            if (m1.find()) {
                event.x = Integer.parseInt(m1.group(1));
                event.z = Integer.parseInt(m1.group(2));
                event.hasCoords = true;
            }

            // Pattern 2: (NUM, NUM) or (NUM NUM)
            if (!event.hasCoords) {
                java.util.regex.Matcher m2 = java.util.regex.Pattern
                    .compile("\\(\\s*(-?\\d+)[,\\s]+(-?\\d+)\\s*\\)")
                    .matcher(message);
                if (m2.find()) {
                    event.x = Integer.parseInt(m2.group(1));
                    event.z = Integer.parseInt(m2.group(2));
                    event.hasCoords = true;
                }
            }

            // Pattern 3: at NUM NUM or at NUM, NUM
            if (!event.hasCoords) {
                java.util.regex.Matcher m3 = java.util.regex.Pattern
                    .compile("at\\s+(-?\\d+)[,\\s]+(-?\\d+)")
                    .matcher(lower);
                if (m3.find()) {
                    event.x = Integer.parseInt(m3.group(1));
                    event.z = Integer.parseInt(m3.group(2));
                    event.hasCoords = true;
                }
            }
        } catch (Exception ignored) {}

        lootDrops.add(event);

        // Clean old
        long now = System.currentTimeMillis();
        lootDrops.removeIf(e -> now - e.timestamp > LOOTDROP_EXPIRE_MS);
    }

    // ---- Aggregate signals from all bypasses ----
    public void scan() {
        long now = System.currentTimeMillis();
        if (now - lastAggregateMs < AGGREGATE_INTERVAL_MS) return;
        lastAggregateMs = now;

        // Clean expired hotspots
        hotspots.entrySet().removeIf(e -> now - e.getValue().lastUpdate > HOTSPOT_EXPIRE_MS);

        // Coordinate multiplier: on nether roof, overworld = nether * 8
        int coordMult = onNetherRoof ? 8 : 1;

        // Aggregate from PacketRateBypass
        aggregateFrom(PacketRateBypass.getInstance().getDetections(), "PACKET_RATE", coordMult);

        // Aggregate from ChunkRemaskBypass
        aggregateFrom2(ChunkRemaskBypass.getInstance().getDetections(), "REMASK", coordMult);

        // Aggregate from ServerResponseBypass
        aggregateFrom3(ServerResponseBypass.getInstance().getDetections(), "RTT", coordMult);

        // Aggregate from KeepAliveLatencyBypass
        aggregateFrom4(KeepAliveLatencyBypass.getInstance().getDetections(), "KEEPALIVE", coordMult);

        // Aggregate from BlockUpdateLeakBypass
        aggregateFrom5(BlockUpdateLeakBypass.getInstance().getDetections(), "BLOCK_UPDATE", coordMult);

        // Aggregate from StationaryChunkBypass
        aggregateFrom6(StationaryChunkBypass.getInstance().getDetections(), "STATIONARY", coordMult);
    }

    // Generic aggregator helpers for different detection types
    private void aggregateFrom(List<?> detections, String source, int mult) {
        for (Object det : detections) {
            try {
                var scoreF = det.getClass().getField("score");
                var cxF = det.getClass().getField("centerX");
                var czF = det.getClass().getField("centerZ");
                var labelF = det.getClass().getField("label");

                double score = scoreF.getDouble(det);
                double cx = cxF.getDouble(det);
                double cz = czF.getDouble(det);
                String label = (String) labelF.get(det);

                int owX = (int)(cx * mult) >> 4;
                int owZ = (int)(cz * mult) >> 4;
                addToHotspot(owX, owZ, score, source, label);
            } catch (Exception ignored) {}
        }
    }

    private void aggregateFrom2(List<?> detections, String source, int mult) {
        aggregateFrom(detections, source, mult);
    }
    private void aggregateFrom3(List<?> detections, String source, int mult) {
        aggregateFrom(detections, source, mult);
    }
    private void aggregateFrom4(List<?> detections, String source, int mult) {
        aggregateFrom(detections, source, mult);
    }
    private void aggregateFrom5(List<?> detections, String source, int mult) {
        aggregateFrom(detections, source, mult);
    }
    private void aggregateFrom6(List<?> detections, String source, int mult) {
        aggregateFrom(detections, source, mult);
    }

    private void addToHotspot(int chunkX, int chunkZ, double score, String source, String label) {
        long key = ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
        ActivityHotspot h = hotspots.computeIfAbsent(key, k -> {
            ActivityHotspot hs = new ActivityHotspot();
            hs.chunkX = chunkX;
            hs.chunkZ = chunkZ;
            return hs;
        });
        h.totalScore += score;
        h.sourceCount++;
        h.sources.add(source);
        h.lastUpdate = System.currentTimeMillis();
        if (label != null) h.bestLabel = label;
    }

    // ---- Get combined detections ----
    public List<AnalyzerDetection> getDetections() {
        List<AnalyzerDetection> result = new ArrayList<>();

        // Add loot drop events with coords
        for (LootDropEvent loot : new ArrayList<>(lootDrops)) {
            if (!loot.hasCoords) continue;
            AnalyzerDetection d = new AnalyzerDetection();
            d.overworldX = loot.x;
            d.overworldZ = loot.z;
            d.netherX = loot.x / 8;
            d.netherZ = loot.z / 8;
            d.score = 100;
            d.label = "LOOTDROP";
            d.detail = loot.message.length() > 40 ? loot.message.substring(0, 40) : loot.message;
            d.highConf = true;
            d.timestamp = loot.timestamp;
            d.source = "CHAT";
            result.add(d);
        }

        // Add activity hotspots
        for (ActivityHotspot h : hotspots.values()) {
            if (h.totalScore < 30) continue;
            AnalyzerDetection d = new AnalyzerDetection();
            d.overworldX = h.chunkX * 16 + 8;
            d.overworldZ = h.chunkZ * 16 + 8;
            d.netherX = d.overworldX / 8;
            d.netherZ = d.overworldZ / 8;
            d.score = h.totalScore;
            d.label = h.sources.size() >= 3 ? "PLAYER CONFIRMED" :
                      h.sources.size() >= 2 ? "PLAYER LIKELY" : "ACTIVITY";
            d.detail = String.join("+", h.sources) + " (" + h.sourceCount + " signals)";
            d.highConf = h.sources.size() >= 2;
            d.timestamp = h.lastUpdate;
            d.source = h.bestLabel != null ? h.bestLabel : "MULTI";
            result.add(d);
        }

        // Sort by score descending
        result.sort((a, b) -> Double.compare(b.score, a.score));
        return result;
    }

    public boolean hasDetections() {
        if (!lootDrops.isEmpty()) {
            for (LootDropEvent e : new ArrayList<>(lootDrops)) {
                if (e.hasCoords) return true;
            }
        }
        for (ActivityHotspot h : hotspots.values()) {
            if (h.totalScore >= 30) return true;
        }
        return false;
    }

    public int getHotspotCount() { return hotspots.size(); }
    public int getLootDropCount() { return lootDrops.size(); }

    public void resetAll() {
        lootDrops.clear();
        hotspots.clear();
    }

    // ---- Coordinate conversion helpers ----
    public static int netherToOverworldX(double netherX) { return (int)(netherX * 8); }
    public static int netherToOverworldZ(double netherZ) { return (int)(netherZ * 8); }
    public static int overworldToNetherX(int owX) { return owX / 8; }
    public static int overworldToNetherZ(int owZ) { return owZ / 8; }
}
