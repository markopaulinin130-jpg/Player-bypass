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
    private static final int SCAN_INTERVAL = 200;           // 10 sec scan interval
    private static final int TRIANGULATE_INTERVAL = 200;    // 10 sec
    private static final int CLUSTER_MERGE_DIST = 4;
    private static final int MIN_CLUSTER_SIZE = 3;         // Need 3+ chunks clustered (was 1)
    private static final int MIN_PERSIST_BEFORE_TRACK = 100; // 5 sec before creating TrackedPlayer
    private static final int MAX_TRACKED = 5;              // Max concurrent tracked players

    private final ConcurrentHashMap<Integer, TrackedPlayer> tracked = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, PendingDetection> pending = new ConcurrentHashMap<>();
    private final ChunkMonitor chunkMonitor = new ChunkMonitor();
    private int nextId = 1;
    private long lastScanTick = 0;
    private long lastTriangulateTick = 0;
    private int debugScanCount = 0;
    private int lastNotifiedSusCount = 0;

    public void init() {
        chunkMonitor.init();
    }

    public void tick(Minecraft client) {
        if (client.level == null || client.player == null) return;
        long tick = client.level.getGameTime();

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

        // Promote pending detections that have persisted
        promotePending(client, tick);

        // Suschunk notification in chat
        int currentSus = chunkMonitor.getSuspiciousChunks().size();
        if (currentSus > 0 && currentSus != lastNotifiedSusCount) {
            lastNotifiedSusCount = currentSus;
            for (ChunkPos cp : chunkMonitor.getSuspiciousChunks()) {
                int bx = cp.x() * 16 + 8;
                int bz = cp.z() * 16 + 8;
                notify(client, "\u00a76[PlayerBypass] \u00a7esuschunk at \u00a7f" + bx + ", " + bz
                        + " \u00a77- possible player underground");
                break; // only notify newest
            }
        }
        if (currentSus == 0) lastNotifiedSusCount = 0;

        // Player notifications
        for (TrackedPlayer tp : tracked.values()) {
            if (!tp.hasNotifiedNew()) {
                tp.setNotifiedNew(true);
                String posInfo = "";
                if (tp.getEstimatedChunk() != null) {
                    int bx = tp.getEstimatedChunk().x() * 16 + 8;
                    int bz = tp.getEstimatedChunk().z() * 16 + 8;
                    posInfo = " \u00a7fnear " + bx + ", " + bz;
                }
                notify(client, "\u00a74[PlayerBypass] \u00a7cPlayer detected underground!" + posInfo);
                playSound(client);
            }
            if (tp.isPinpointed() && !tp.hasNotifiedPinpoint()) {
                tp.setNotifiedPinpoint(true);
                String posStr = "";
                if (tp.getEstimatedPos() != null) {
                    posStr = " \u00a7fat " + (int)tp.getEstimatedPos().x + ", " + (int)tp.getEstimatedPos().z;
                }
                notify(client, "\u00a74[PlayerBypass] \u00a7aPINPOINTED!" + posStr + " \u00a77- player is here!");
                playSound(client);
            }
        }

        // Remove stale
        tracked.entrySet().removeIf(e -> e.getValue().staleness(tick) > STALE_THRESHOLD);
        // Remove stale pending
        pending.entrySet().removeIf(e -> tick - e.getValue().firstSeen > 6000);
    }

    private void scan(Minecraft client, long tick) {
        ClientLevel level = client.level;
        if (level == null) return;

        // Only use CONFIRMED suspicious chunks (passed persistence check)
        Set<ChunkPos> suspicious = chunkMonitor.getSuspiciousChunks();

        if (tick % 5 == 0) {
            Set<ChunkPos> polled = chunkMonitor.scanLoadedChunks(client);
            suspicious.addAll(polled);
        }

        // Packet/sound/timing only as SUPPLEMENTS, not standalone detections
        Set<ChunkPos> packetHints = PacketDetector.getInstance().drainAll();
        Set<ChunkPos> soundHints = SoundDetector.getInstance().drainSoundHints();
        Set<ChunkPos> timingHints = TimingAnalyzer.getInstance().drainTimingHints();

        // Cross-correlate: only add hints if they match existing suspicious chunks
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
        // Packet hints only count if near existing suspicious
        for (ChunkPos pkt : packetHints) {
            if (chunkMonitor.hasChunkNear(pkt.x() * 16.0, pkt.z() * 16.0, 3)) {
                suspicious.add(pkt);
            }
        }

        if (tick % 200 == 0) {
            chunkMonitor.analyzeMovement(tick);
        }

        if (suspicious.isEmpty()) return;

        // Cluster — strict minimum
        List<Set<ChunkPos>> clusters = cluster(suspicious);

        for (Set<ChunkPos> cl : clusters) {
            // Try to match to existing tracked player
            TrackedPlayer match = findMatch(cl);
            if (match != null) {
                match.updateChunks(cl, tick);
                routeSignals(match, cl, soundHints, packetHints, timingHints);
            } else if (tracked.size() < MAX_TRACKED) {
                // Don't create TrackedPlayer immediately — add to pending
                addPending(cl, tick, soundHints, packetHints, timingHints);
            }
        }
    }

    /**
     * Pending detection — must persist for MIN_PERSIST_BEFORE_TRACK ticks
     * before becoming a real TrackedPlayer.
     */
    private void addPending(Set<ChunkPos> cluster, long tick,
                            Set<ChunkPos> soundHints, Set<ChunkPos> packetHints,
                            Set<ChunkPos> timingHints) {
        // Find existing pending near this cluster
        for (PendingDetection pd : pending.values()) {
            if (clustersOverlap(pd.chunks, cluster)) {
                pd.chunks.addAll(cluster);
                pd.lastSeen = tick;
                pd.seenCount++;
                // Count correlated signals
                for (ChunkPos s : soundHints) {
                    if (isChunkNearCluster(s, cluster, 4)) pd.soundCorrelations++;
                }
                return;
            }
        }

        // New pending
        PendingDetection pd = new PendingDetection();
        pd.id = nextId++;
        pd.chunks = new HashSet<>(cluster);
        pd.firstSeen = tick;
        pd.lastSeen = tick;
        pd.seenCount = 1;
        pd.soundCorrelations = 0;
        for (ChunkPos s : soundHints) {
            if (isChunkNearCluster(s, cluster, 4)) pd.soundCorrelations++;
        }
        pending.put(pd.id, pd);
    }

    /**
     * Promote pending detections that have persisted long enough.
     */
    private void promotePending(Minecraft client, long tick) {
        Iterator<Map.Entry<Integer, PendingDetection>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            PendingDetection pd = it.next().getValue();
            long age = tick - pd.firstSeen;

            // Must be seen for MIN_PERSIST_BEFORE_TRACK ticks
            if (age < MIN_PERSIST_BEFORE_TRACK) continue;

            // Must have been seen multiple times (not a one-off)
            if (pd.seenCount < 3) {
                // If old and not seen enough — fake, remove
                if (age > MIN_PERSIST_BEFORE_TRACK * 3) {
                    it.remove();
                }
                continue;
            }

            // Verify chunks still exist
            Set<ChunkPos> stillLoaded = new HashSet<>();
            for (ChunkPos cp : pd.chunks) {
                if (chunkMonitor.getSuspiciousChunks().contains(cp)) {
                    stillLoaded.add(cp);
                }
            }

            if (stillLoaded.size() < 2) {
                // Chunks disappeared — was fake
                it.remove();
                continue;
            }

            // PROMOTED — create real TrackedPlayer
            TrackedPlayer tp = new TrackedPlayer(pd.id, stillLoaded, pd.firstSeen);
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
    }
}
