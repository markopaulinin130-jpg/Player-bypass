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
    private static final int SCAN_INTERVAL = 40;
    private static final int TRIANGULATE_INTERVAL = 100;
    private static final int CLUSTER_MERGE_DIST = 5;
    private static final int MIN_CLUSTER_SIZE = 2;

    private final ConcurrentHashMap<Integer, TrackedPlayer> tracked = new ConcurrentHashMap<>();
    private int nextId = 1;
    private long lastScanTick = 0;
    private long lastTriangulateTick = 0;

    public void tick(Minecraft client) {
        if (client.level == null || client.player == null) return;
        long tick = client.level.getGameTime();

        if (tick - lastScanTick >= SCAN_INTERVAL) {
            lastScanTick = tick;
            scan(client, tick);
        }

        if (tick - lastTriangulateTick >= TRIANGULATE_INTERVAL) {
            lastTriangulateTick = tick;
            triangulate(client, tick);
        }

        for (TrackedPlayer tp : tracked.values()) {
            if (!tp.hasNotifiedNew()) {
                tp.setNotifiedNew(true);
                notify(client, "\u00a7d\u00a7l[PlayerMod] \u00a7fHidden Player #" + tp.getId()
                        + " detected! \u00a77Within " + tp.getChunkRadius() + " chunks, "
                        + String.format("%.0fm", tp.distanceTo(client.player.position())) + " away");
                playSound(client);
            }
            if (tp.isPinpointed() && !tp.hasNotifiedPinpoint()) {
                tp.setNotifiedPinpoint(true);
                notify(client, "\u00a7a\u00a7l[PlayerMod] \u00a7fHidden Player #" + tp.getId()
                        + " \u00a7a\u00a7lPINPOINTED! \u00a7fChunk ["
                        + tp.getEstimatedChunk().x + ", " + tp.getEstimatedChunk().z + "]");
                playSound(client);
                playSound(client);
            }
        }

        tracked.entrySet().removeIf(e -> e.getValue().staleness(tick) > STALE_THRESHOLD);
    }

    private void scan(Minecraft client, long tick) {
        ClientLevel level = client.level;
        if (level == null) return;

        Vec3 playerPos = client.player.position();
        ChunkPos pChunk = client.player.chunkPosition();
        int renderDist = client.options.renderDistance().get();

        Set<ChunkPos> suspicious = findSuspiciousChunks(level, pChunk, renderDist);
        if (suspicious.isEmpty()) return;

        List<Set<ChunkPos>> clusters = cluster(suspicious);

        for (Set<ChunkPos> cl : clusters) {
            TrackedPlayer match = findMatch(cl);
            if (match != null) {
                match.updateChunks(cl, tick);
            } else {
                tracked.put(nextId, new TrackedPlayer(nextId, cl, tick));
                nextId++;
            }
        }
    }

    private void triangulate(Minecraft client, long tick) {
        if (tracked.isEmpty()) return;
        ClientLevel level = client.level;
        if (level == null) return;

        Vec3 playerPos = client.player.position();
        ChunkPos pChunk = client.player.chunkPosition();
        int renderDist = client.options.renderDistance().get();

        Set<ChunkPos> suspicious = findSuspiciousChunks(level, pChunk, renderDist);

        for (TrackedPlayer tp : tracked.values()) {
            Set<ChunkPos> relevant = new HashSet<>(tp.getSuspiciousChunks());
            relevant.retainAll(suspicious);
            if (!relevant.isEmpty()) {
                double oldConf = tp.getConfidence();
                tp.addSample(playerPos, relevant, tick);

                double newConf = tp.getConfidence();
                if (newConf - oldConf >= 10 && newConf < 100 && !tp.isPinpointed()) {
                    notify(client, "\u00a7e[PlayerMod] \u00a7fPlayer #" + tp.getId()
                            + " narrowed to " + tp.getChunkRadius() + " chunks \u00a77("
                            + String.format("%.0f%%", newConf) + ") \u00a7f\u2192 Walk "
                            + tp.getSuggestedDirName() + " ~" + tp.getSuggestedWalkDist() + " blocks");
                }
            }
        }
    }

    private Set<ChunkPos> findSuspiciousChunks(ClientLevel level, ChunkPos pChunk, int renderDist) {
        Set<ChunkPos> suspicious = new HashSet<>();
        int scanR = renderDist + 12;
        for (int cx = pChunk.x - scanR; cx <= pChunk.x + scanR; cx++) {
            for (int cz = pChunk.z - scanR; cz <= pChunk.z + scanR; cz++) {
                int dx = Math.abs(cx - pChunk.x);
                int dz = Math.abs(cz - pChunk.z);
                if (dx <= renderDist + 1 && dz <= renderDist + 1) continue;

                try {
                    if (level.getChunkSource().hasChunk(cx, cz)) {
                        suspicious.add(new ChunkPos(cx, cz));
                    }
                } catch (Exception e) {
                    // Skip chunk check errors
                }
            }
        }
        return suspicious;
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
                    if (Math.abs(c.x - cur.x) <= CLUSTER_MERGE_DIST
                            && Math.abs(c.z - cur.z) <= CLUSTER_MERGE_DIST) {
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
        for (ChunkPos cp : cluster) { cx += cp.x; cz += cp.z; }
        cx /= cluster.size(); cz /= cluster.size();

        TrackedPlayer best = null;
        double bestD = Double.MAX_VALUE;
        for (TrackedPlayer tp : tracked.values()) {
            if (tp.getEstimatedChunk() == null) continue;
            double d = Math.sqrt(Math.pow(tp.getEstimatedChunk().x - cx, 2)
                    + Math.pow(tp.getEstimatedChunk().z - cz, 2));
            if (d < bestD && d < CLUSTER_MERGE_DIST * 2) { bestD = d; best = tp; }
        }
        return best;
    }

    private void notify(Minecraft client, String msg) {
        if (client.player != null) {
            client.player.displayClientMessage(Component.literal(msg), false);
        }
    }

    private void playSound(Minecraft client) {
        if (client.player != null && client.level != null) {
            try {
                client.player.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1.0f, 1.5f);
            } catch (Exception e) {
                // Sound API might differ
            }
        }
    }

    public Collection<TrackedPlayer> getTrackedPlayers() {
        return tracked.values();
    }

    public void clearAll() { tracked.clear(); }
}
