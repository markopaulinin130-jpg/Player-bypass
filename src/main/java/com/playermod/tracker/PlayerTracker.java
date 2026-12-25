package com.playermod.tracker;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.WorldChunk;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class PlayerTracker {

    private static final long STALE_THRESHOLD = 12000;  // 10 minutes
    private static final int SCAN_INTERVAL = 40;         // every 2 sec
    private static final int TRIANGULATE_INTERVAL = 100; // every 5 sec
    private static final int CLUSTER_MERGE_DIST = 5;
    private static final int MIN_CLUSTER_SIZE = 2;

    private final ConcurrentHashMap<Integer, TrackedPlayer> tracked = new ConcurrentHashMap<>();
    private int nextId = 1;
    private long lastScanTick = 0;
    private long lastTriangulateTick = 0;

    public void tick(MinecraftClient client) {
        if (client.world == null || client.player == null) return;
        long tick = client.world.getTime();

        if (tick - lastScanTick >= SCAN_INTERVAL) {
            lastScanTick = tick;
            scan(client, tick);
        }

        if (tick - lastTriangulateTick >= TRIANGULATE_INTERVAL) {
            lastTriangulateTick = tick;
            triangulate(client, tick);
        }

        // notifications
        for (TrackedPlayer tp : tracked.values()) {
            if (!tp.hasNotifiedNew()) {
                tp.setNotifiedNew(true);
                notify(client, "§d§l[PlayerMod] §fHidden Player #" + tp.getId()
                        + " detected! §7Within " + tp.getChunkRadius() + " chunks, "
                        + String.format("%.0fm", tp.distanceTo(client.player.getPos())) + " away");
                playSound(client);
            }
            if (tp.isPinpointed() && !tp.hasNotifiedPinpoint()) {
                tp.setNotifiedPinpoint(true);
                notify(client, "§a§l[PlayerMod] §fHidden Player #" + tp.getId()
                        + " §a§lPINPOINTED! §fChunk ["
                        + tp.getEstimatedChunk().x + ", " + tp.getEstimatedChunk().z + "]");
                playSound(client);
                playSound(client); // double ding for pinpoint
            }
        }

        // prune stale
        tracked.entrySet().removeIf(e -> e.getValue().staleness(tick) > STALE_THRESHOLD);
    }

    private void scan(MinecraftClient client, long tick) {
        ClientWorld world = client.world;
        if (world == null) return;

        Vec3d playerPos = client.player.getPos();
        ChunkPos pChunk = new ChunkPos((int) playerPos.x >> 4, (int) playerPos.z >> 4);
        int renderDist = client.options.getViewDistance().getValue();

        Set<ChunkPos> suspicious = findSuspiciousChunks(world, pChunk, renderDist);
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

    private void triangulate(MinecraftClient client, long tick) {
        if (tracked.isEmpty()) return;
        ClientWorld world = client.world;
        if (world == null) return;

        Vec3d playerPos = client.player.getPos();
        ChunkPos pChunk = new ChunkPos((int) playerPos.x >> 4, (int) playerPos.z >> 4);
        int renderDist = client.options.getViewDistance().getValue();

        Set<ChunkPos> suspicious = findSuspiciousChunks(world, pChunk, renderDist);

        for (TrackedPlayer tp : tracked.values()) {
            Set<ChunkPos> relevant = new HashSet<>(tp.getSuspiciousChunks());
            relevant.retainAll(suspicious);
            if (!relevant.isEmpty()) {
                double oldConf = tp.getConfidence();
                tp.addSample(playerPos, relevant, tick);

                // notify on confidence jumps
                double newConf = tp.getConfidence();
                if (newConf - oldConf >= 10 && newConf < 100 && !tp.isPinpointed()) {
                    notify(client, "§e[PlayerMod] §fPlayer #" + tp.getId()
                            + " narrowed to " + tp.getChunkRadius() + " chunks §7("
                            + String.format("%.0f%%", newConf) + ") §f→ Walk "
                            + tp.getSuggestedDirName() + " ~" + tp.getSuggestedWalkDist() + " blocks");
                }
            }
        }
    }

    private Set<ChunkPos> findSuspiciousChunks(ClientWorld world, ChunkPos pChunk, int renderDist) {
        Set<ChunkPos> suspicious = new HashSet<>();
        int scanR = renderDist + 12;
        for (int cx = pChunk.x - scanR; cx <= pChunk.x + scanR; cx++) {
            for (int cz = pChunk.z - scanR; cz <= pChunk.z + scanR; cz++) {
                int dx = Math.abs(cx - pChunk.x);
                int dz = Math.abs(cz - pChunk.z);
                if (dx <= renderDist + 1 && dz <= renderDist + 1) continue; // inside our render dist

                WorldChunk chunk = world.getChunkManager().getWorldChunk(cx, cz);
                if (chunk != null && !chunk.isEmpty()) {
                    suspicious.add(new ChunkPos(cx, cz));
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

    private void notify(MinecraftClient client, String msg) {
        if (client.player != null) {
            client.player.sendMessage(Text.literal(msg), false);
        }
    }

    private void playSound(MinecraftClient client) {
        if (client.player != null && client.world != null) {
            client.player.playSound(SoundEvents.BLOCK_NOTE_BLOCK_PLING.value(),
                    SoundCategory.PLAYERS, 1.0f, 1.5f);
        }
    }

    public Collection<TrackedPlayer> getTrackedPlayers() {
        return tracked.values();
    }

    public void clear() { tracked.clear(); }
}
