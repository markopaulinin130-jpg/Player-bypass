package com.playermod.tracker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class PlayerTracker {

    private static final long STALE_THRESHOLD = 12000;
    private static final int SCAN_INTERVAL = 20;
    private static final int TRIANGULATE_INTERVAL = 40;
    private static final int CLUSTER_MERGE_DIST = 3;
    private static final int MIN_CLUSTER_SIZE = 3;          // Need 3+ chunks clustered
    private static final int MIN_PERSIST_BEFORE_TRACK = 400; // 20 sec before TrackedPlayer (was 10)
    private static final int MAX_TRACKED = 1;
    private static final int SELF_IGNORE_RADIUS = 3;
    private static final int MAX_DETECT_RANGE = 12;

    private final ConcurrentHashMap<Integer, TrackedPlayer> tracked = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, PendingDetection> pending = new ConcurrentHashMap<>();
    private final ChunkMonitor chunkMonitor = new ChunkMonitor();
    private int nextId = 1;
    private long lastScanTick = 0;
    private long lastTriangulateTick = 0;
    private int debugScanCount = 0;

    // === TELEPORT/RTP DETECTION ===
    private double lastPlayerX = Double.NaN;
    private double lastPlayerZ = Double.NaN;
    private long cooldownUntilTick = 0;
    private static final double TELEPORT_THRESHOLD = 100.0;
    private static final int POST_TELEPORT_COOLDOWN = 200;

    // === CONTINUOUS VERIFICATION ===
    // If tracked player loses LIVE status for too long, demote them
    private static final int LIVE_VERIFY_INTERVAL = 100;    // Check every 5 sec
    private static final int MAX_NO_LIVE_TICKS = 600;       // 30 sec without LIVE = demote
    private long lastLiveVerify = 0;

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

        TimingAnalyzer.getInstance().onTick(client);
        chunkMonitor.cleanup(tick);
        chunkMonitor.tickConfirmation(tick);

        if (tick - lastScanTick >= SCAN_INTERVAL) {
            lastScanTick = tick;
            scan(client, tick);
            debugScanCount++;
        }

        if (tick - lastTriangulateTick >= TRIANGULATE_INTERVAL) {
            lastTriangulateTick = tick;
            triangulate(client, tick);
        }

        promotePending(client, tick);

        // === CONTINUOUS VERIFICATION ===
        // Demote tracked players that lose LIVE activity
        if (tick - lastLiveVerify >= LIVE_VERIFY_INTERVAL) {
            lastLiveVerify = tick;
            verifyTracked(tick);
        }

        // ONLY notify when LIVE activity is CONFIRMED
        for (TrackedPlayer tp : tracked.values()) {
            if (!tp.hasNotifiedNew()) {
                boolean live = tp.getEstimatedChunk() != null &&
                               chunkMonitor.isLiveNear(tp.getEstimatedChunk(), tick);
                if (live) {
                    tp.setNotifiedNew(true);
                    String posInfo = "";
                    if (tp.getEstimatedChunk() != null) {
                        int bx = tp.getEstimatedChunk().x() * 16 + 8;
                        int bz = tp.getEstimatedChunk().z() * 16 + 8;
                        posInfo = " near " + bx + ", " + bz;
                    }
                    notify(client, "\u00a74\u00a7l[PlayerBypass] \u00a7b\u00a7lLIVE player underground!" + posInfo);
                    playSound(client);
                }
            }
            if (tp.isPinpointed() && !tp.hasNotifiedPinpoint()) {
                tp.setNotifiedPinpoint(true);
                String posStr = "";
                if (tp.getEstimatedPos() != null) {
                    posStr = " at " + (int)tp.getEstimatedPos().x + ", " + (int)tp.getEstimatedPos().z;
                }
                notify(client, "\u00a74\u00a7l[PlayerBypass] \u00a7a\u00a7lPINPOINTED!" + posStr);
                playSound(client);
            }
        }

        // Remove stale
        tracked.entrySet().removeIf(e -> e.getValue().staleness(tick) > STALE_THRESHOLD);
        pending.entrySet().removeIf(e -> tick - e.getValue().firstSeen > 6000);
    }

    /**
     * Verify that tracked players still have LIVE activity.
     * If not, track how long they've been without it and demote if too long.
     */
    private void verifyTracked(long tick) {
        Iterator<Map.Entry<Integer, TrackedPlayer>> it = tracked.entrySet().iterator();
        while (it.hasNext()) {
            TrackedPlayer tp = it.next().getValue();
            ChunkPos est = tp.getEstimatedChunk();
            if (est == null) continue;

            boolean live = chunkMonitor.isLiveNear(est, tick);
            if (live) {
                tp.setLastLiveTick(tick);
            } else {
                long lastLive = tp.getLastLiveTick();
                if (lastLive > 0 && tick - lastLive > MAX_NO_LIVE_TICKS) {
                    // Player left or server stopped loading — DEMOTE
                    it.remove();
                }
            }
        }
    }

    private void scan(Minecraft client, long tick) {
        ClientLevel level = client.level;
        if (level == null) return;

        // ONLY use LIVE chunks — no fallback to regular suspicious
        // This is the strictest mode: if no chunks have live activity, we show nothing
        Set<ChunkPos> liveChunks = chunkMonitor.getLiveChunks(tick);
        Set<ChunkPos> suspicious;
        if (!liveChunks.isEmpty()) {
            suspicious = liveChunks;
        } else {
            // Still scan for suspicious chunks but DON'T create TrackedPlayers from them alone
            suspicious = chunkMonitor.getSuspiciousChunks();
            if (tick % 5 == 0) {
                Set<ChunkPos> polled = chunkMonitor.scanLoadedChunks(client);
                suspicious.addAll(polled);
            }
        }

        // FILTER: remove self chunks AND enforce hard distance cap
        ChunkPos selfChunk = client.player.chunkPosition();
        suspicious.removeIf(cp -> {
            int dx2 = Math.abs(cp.x() - selfChunk.x());
            int dz2 = Math.abs(cp.z() - selfChunk.z());
            int dist = Math.max(dx2, dz2);
            return dist < SELF_IGNORE_RADIUS || dist > MAX_DETECT_RANGE;
        });

        Set<ChunkPos> packetHints = PacketDetector.getInstance().drainAll();
        Set<ChunkPos> soundHints = SoundDetector.getInstance().drainSoundHints();
        Set<ChunkPos> timingHints = TimingAnalyzer.getInstance().drainTimingHints();

        // Cross-correlate
        for (ChunkPos soundChunk : soundHints) {
            if (chunkMonitor.hasChunkNear(soundChunk.x() * 16.0, soundChunk.z() * 16.0, 3)) {
                chunkMonitor.confirmChunkReal(soundChunk);
                suspicious.add(soundChunk);
            }
        }
        for (ChunkPos timingChunk : timingHints) {
            if (chunkMonitor.hasChunkNear(timingChunk.x() * 16.0, timingChunk.z() * 16.0, 5)) {
                chunkMonitor.confirmChunkReal(timingChunk);
            }
        }
        for (ChunkPos pkt : packetHints) {
            if (chunkMonitor.hasChunkNear(pkt.x() * 16.0, pkt.z() * 16.0, 3)) {
                suspicious.add(pkt);
            }
        }

        if (tick % 200 == 0) {
            chunkMonitor.analyzeMovement(tick);
        }

        if (suspicious.isEmpty()) return;

        List<Set<ChunkPos>> clusters = cluster(suspicious);

        for (Set<ChunkPos> cl : clusters) {
            TrackedPlayer match = findMatch(cl);
            if (match != null) {
                match.updateChunks(cl, tick);
                routeSignals(match, cl, soundHints, packetHints, timingHints);
            } else if (tracked.size() < MAX_TRACKED) {
                addPending(cl, tick, soundHints, packetHints, timingHints, liveChunks);
            }
        }
    }

    private void addPending(Set<ChunkPos> cluster, long tick,
                            Set<ChunkPos> soundHints, Set<ChunkPos> packetHints,
                            Set<ChunkPos> timingHints, Set<ChunkPos> liveChunks) {
        // Find existing pending near this cluster
        for (PendingDetection pd : pending.values()) {
            if (clustersOverlap(pd.chunks, cluster)) {
                pd.chunks.addAll(cluster);
                pd.lastSeen = tick;
                pd.seenCount++;
                for (ChunkPos s : soundHints) {
                    if (isChunkNearCluster(s, cluster, 4)) pd.soundCorrelations++;
                }
                // Track if this scan had live chunks
                for (ChunkPos cp : cluster) {
                    if (liveChunks.contains(cp)) pd.liveSeenCount++;
                }
                return;
            }
        }

        PendingDetection pd = new PendingDetection();
        pd.id = nextId++;
        pd.chunks = new HashSet<>(cluster);
        pd.firstSeen = tick;
        pd.lastSeen = tick;
        pd.seenCount = 1;
        pd.soundCorrelations = 0;
        pd.liveSeenCount = 0;
        for (ChunkPos s : soundHints) {
            if (isChunkNearCluster(s, cluster, 4)) pd.soundCorrelations++;
        }
        for (ChunkPos cp : cluster) {
            if (liveChunks.contains(cp)) pd.liveSeenCount++;
        }
        pending.put(pd.id, pd);
    }

    private void promotePending(Minecraft client, long tick) {
        Iterator<Map.Entry<Integer, PendingDetection>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            PendingDetection pd = it.next().getValue();
            long age = tick - pd.firstSeen;

            // Must persist for 20 sec
            if (age < MIN_PERSIST_BEFORE_TRACK) continue;

            // Must have been seen 25+ times (was 15 — stricter now)
            if (pd.seenCount < 25) {
                if (age > MIN_PERSIST_BEFORE_TRACK * 5) {
                    it.remove();
                }
                continue;
            }

            // Must have had LIVE activity at least 5 times
            if (pd.liveSeenCount < 5) {
                if (age > MIN_PERSIST_BEFORE_TRACK * 10) it.remove();
                continue;
            }

            if (tracked.size() >= MAX_TRACKED) continue;

            // Verify chunks still exist AND have LIVE activity RIGHT NOW
            Set<ChunkPos> stillLoaded = new HashSet<>();
            boolean hasLiveActivity = false;
            ChunkPos selfChunk = client.player != null ? client.player.chunkPosition() : null;
            for (ChunkPos cp : pd.chunks) {
                if (selfChunk != null &&
                    Math.abs(cp.x() - selfChunk.x()) < SELF_IGNORE_RADIUS &&
                    Math.abs(cp.z() - selfChunk.z()) < SELF_IGNORE_RADIUS) continue;
                if (chunkMonitor.getSuspiciousChunks().contains(cp)) {
                    stillLoaded.add(cp);
                    if (chunkMonitor.isLiveNear(cp, tick)) {
                        hasLiveActivity = true;
                    }
                }
            }

            if (stillLoaded.size() < MIN_CLUSTER_SIZE) {
                if (age > MIN_PERSIST_BEFORE_TRACK * 5) it.remove();
                continue;
            }

            // REQUIRE live activity for promotion — NO EXCEPTIONS
            if (!hasLiveActivity) {
                if (age > MIN_PERSIST_BEFORE_TRACK * 10) it.remove();
                continue;
            }

            TrackedPlayer tp = new TrackedPlayer(pd.id, stillLoaded, pd.firstSeen);
            tp.setLastLiveTick(tick);
            tracked.put(pd.id, tp);
            it.remove();
        }
    }

    private boolean clustersOverlap(Set<ChunkPos> a, Set<ChunkPos> b) {
        for (ChunkPos ca : a) {
            for (ChunkPos cb : b) {
                if (Math.abs(ca.x() - cb.x()) <= CLUSTER_MERGE_DIST
                        && Math.abs(ca.z() - cb.z()) <= CLUSTER_MERGE_DIST) {
                    return true;
                }
            }
        }
        return false;
    }

    private void routeSignals(TrackedPlayer tp, Set<ChunkPos> cluster,
                               Set<ChunkPos> soundHints, Set<ChunkPos> packetHints,
                               Set<ChunkPos> timingHints) {
        for (ChunkPos cp : soundHints) {
            if (isChunkNearCluster(cp, cluster, 4)) {
                SoundDetector sd = SoundDetector.getInstance();
                double[] pos = sd.getLastSoundPosition();
                if (pos != null) {
                    tp.addSoundPosition(pos[0], pos[1], pos[2]);
                }
            }
        }
        for (ChunkPos cp : packetHints) {
            if (isChunkNearCluster(cp, cluster, 3)) {
                tp.addPacketHint(cp);
            }
        }
        for (ChunkPos cp : timingHints) {
            if (isChunkNearCluster(cp, cluster, 5)) {
                tp.addTimingHint(cp);
            }
        }
    }

    private boolean isChunkNearCluster(ChunkPos cp, Set<ChunkPos> cluster, int radius) {
        for (ChunkPos cl : cluster) {
            if (Math.abs(cp.x() - cl.x()) <= radius && Math.abs(cp.z() - cl.z()) <= radius) {
                return true;
            }
        }
        return false;
    }

    private void triangulate(Minecraft client, long tick) {
        if (tracked.isEmpty()) return;
        ClientLevel level = client.level;
        if (level == null) return;

        Vec3 playerPos = client.player.position();
        Set<ChunkPos> suspicious = chunkMonitor.getSuspiciousChunks();

        for (TrackedPlayer tp : tracked.values()) {
            Set<ChunkPos> relevant = new HashSet<>(tp.getSuspiciousChunks());
            relevant.retainAll(suspicious);
            if (!relevant.isEmpty()) {
                tp.addSample(playerPos, relevant, tick);
            }
        }
    }

    private List<Set<ChunkPos>> cluster(Set<ChunkPos> chunks) {
        List<Set<ChunkPos>> clusters = new ArrayList<>();
        Set<ChunkPos> remaining = new HashSet<>(chunks);

        while (!remaining.isEmpty()) {
            Set<ChunkPos> cl = new HashSet<>();
            Queue<ChunkPos> q = new LinkedList<>();
            ChunkPos seed = remaining.iterator().next();
            q.add(seed); remaining.remove(seed);

            while (!q.isEmpty()) {
                ChunkPos cur = q.poll();
                cl.add(cur);
                Iterator<ChunkPos> it = remaining.iterator();
                while (it.hasNext()) {
                    ChunkPos c = it.next();
                    if (Math.abs(c.x() - cur.x()) <= CLUSTER_MERGE_DIST
                            && Math.abs(c.z() - cur.z()) <= CLUSTER_MERGE_DIST) {
                        q.add(c); it.remove();
                    }
                }
            }
            if (cl.size() >= MIN_CLUSTER_SIZE) clusters.add(cl);
        }
        return clusters;
    }

    private TrackedPlayer findMatch(Set<ChunkPos> cluster) {
        double cx = 0, cz = 0;
        for (ChunkPos cp : cluster) { cx += cp.x(); cz += cp.z(); }
        cx /= cluster.size(); cz /= cluster.size();

        TrackedPlayer best = null;
        double bestD = Double.MAX_VALUE;
        for (TrackedPlayer tp : tracked.values()) {
            if (tp.getEstimatedChunk() == null) continue;
            double d = Math.sqrt(Math.pow(tp.getEstimatedChunk().x() - cx, 2)
                    + Math.pow(tp.getEstimatedChunk().z() - cz, 2));
            if (d < bestD && d < CLUSTER_MERGE_DIST * 2) { bestD = d; best = tp; }
        }
        return best;
    }

    private void notify(Minecraft client, String msg) {
        if (client.player != null) {
            client.player.sendSystemMessage(Component.literal(msg));
        }
    }

    private void playSound(Minecraft client) {
        if (client.player != null && client.level != null) {
            try {
                client.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1.0f, 1.5f);
            } catch (Exception e) {}
        }
    }

    public Collection<TrackedPlayer> getTrackedPlayers() {
        return tracked.values();
    }

    public ChunkMonitor getChunkMonitor() { return chunkMonitor; }
    public int getDebugScanCount() { return debugScanCount; }

    public void clearAll() {
        tracked.clear();
        pending.clear();
        chunkMonitor.reset();
        PacketDetector.getInstance().reset();
        SoundDetector.getInstance().reset();
        TimingAnalyzer.getInstance().reset();
        nextId = 1;
    }

    private static class PendingDetection {
        int id;
        Set<ChunkPos> chunks;
        long firstSeen;
        long lastSeen;
        int seenCount;
        int soundCorrelations;
        int liveSeenCount;    // How many times we saw LIVE activity
    }
}
