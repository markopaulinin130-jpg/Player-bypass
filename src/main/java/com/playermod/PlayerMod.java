package com.playermod;

import com.playermod.scanner.ActivityScore;
import com.playermod.scanner.AmethystBypass;
import com.playermod.scanner.HeightmapBypass;
import com.playermod.scanner.LightBypass;
import com.playermod.scanner.NetherPortalFinder;
import com.playermod.scanner.PacketPlayerFinder;
import com.playermod.scanner.ActivityFinder;
import com.playermod.scanner.SunflowerBypass;
import com.playermod.scanner.SheepBypass;
import com.playermod.scanner.LeavesBypass;
import com.playermod.scanner.TallGrassBypass;
import com.playermod.scanner.ChunkPacketSizeBypass;
import com.playermod.scanner.BlockPaletteEntropyBypass;
import com.playermod.scanner.BlockEntityDensityBypass;
import com.playermod.scanner.MobIdBypass;
import com.playermod.scanner.ParticleLeakBypass;
import com.playermod.scanner.ChunkLoadTimingBypass;
import com.playermod.scanner.SoundPatternBypass;
import com.playermod.scanner.KeepAliveLatencyBypass;
import com.playermod.scanner.BlockUpdateLeakBypass;
import com.playermod.scanner.GameTickBypass;
import com.playermod.scanner.EntityIdGapBypass;
import com.playermod.scanner.StationaryChunkBypass;
import com.playermod.scanner.TablistBypass;
import com.playermod.scanner.PacketRateBypass;
import com.playermod.scanner.ChunkRemaskBypass;
import com.playermod.scanner.ServerResponseBypass;
import com.playermod.scanner.NetherRoofAnalyzer;
import com.playermod.scanner.SeedSusChunkBypass;
import com.playermod.render.BaseFinderHUD;

import com.playermod.anticheat.TranslationGuard;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.sounds.SoundEvents;

/**
 * PlayerMod v41.0 — Full Bypass Suite + W1/W4 Exploits
 *
 * Controls:
 *   Right Shift = toggle ON/OFF
 *   J = auto-RTP
 *   K = clear all data
 *
 * Bypasses: Sky Light, TallGrass, Amethyst, Heightmap, Packet Player Finder,
 *           Sunflower, Sheep, Leaves (persistent), ActivityFinder, Portal,
 *           ChunkPacketSize (W4), BlockPaletteEntropy (W1), BlockEntityDensity (W1)
 * ActivityScore combines all into BEST SPOT / WORST SPOT
 */
public class PlayerMod implements ClientModInitializer {

    public static boolean enabled = false;
    private static PlayerMod instance;

    private static final LightBypass lightBypass = LightBypass.getInstance();
    private static final TallGrassBypass tallGrassBypass = TallGrassBypass.getInstance();
    private static final AmethystBypass amethystBypass = AmethystBypass.getInstance();
    private static final HeightmapBypass heightmapBypass = HeightmapBypass.getInstance();
    private static final PacketPlayerFinder playerFinder = PacketPlayerFinder.getInstance();
    private static final ActivityFinder activityFinder = ActivityFinder.getInstance();
    private static final SunflowerBypass sunflowerBypass = SunflowerBypass.getInstance();
    private static final SheepBypass sheepBypass = SheepBypass.getInstance();
    private static final LeavesBypass leavesBypass = LeavesBypass.getInstance();
    private static final NetherPortalFinder portalFinder = NetherPortalFinder.getInstance();
    private static final ChunkPacketSizeBypass chunkSizeBypass = ChunkPacketSizeBypass.getInstance();
    private static final BlockPaletteEntropyBypass entropyBypass = BlockPaletteEntropyBypass.getInstance();
    private static final BlockEntityDensityBypass entityDensityBypass = BlockEntityDensityBypass.getInstance();
    private static final MobIdBypass mobIdBypass = MobIdBypass.getInstance();
    private static final ParticleLeakBypass particleBypass = ParticleLeakBypass.getInstance();
    private static final ChunkLoadTimingBypass timingBypass = ChunkLoadTimingBypass.getInstance();
    private static final SoundPatternBypass soundBypass = SoundPatternBypass.getInstance();
    private static final KeepAliveLatencyBypass keepAliveBypass = KeepAliveLatencyBypass.getInstance();
    private static final BlockUpdateLeakBypass blockUpdateBypass = BlockUpdateLeakBypass.getInstance();
    private static final GameTickBypass gameTickBypass = GameTickBypass.getInstance();
    private static final EntityIdGapBypass entityIdGapBypass = EntityIdGapBypass.getInstance();
    private static final StationaryChunkBypass stationaryChunkBypass = StationaryChunkBypass.getInstance();
    private static final TablistBypass tablistBypass = TablistBypass.getInstance();
    private static final PacketRateBypass packetRateBypass = PacketRateBypass.getInstance();
    private static final ChunkRemaskBypass chunkRemaskBypass = ChunkRemaskBypass.getInstance();
    private static final ServerResponseBypass serverResponseBypass = ServerResponseBypass.getInstance();
    private static final NetherRoofAnalyzer netherRoofAnalyzer = NetherRoofAnalyzer.getInstance();
    private static final SeedSusChunkBypass seedSusChunk = SeedSusChunkBypass.getInstance();
    private static final ActivityScore activityScore = ActivityScore.getInstance();
    private static final BaseFinderHUD hud = new BaseFinderHUD();

    private static final KeyMapping.Category PLAYERMOD_CATEGORY =
        KeyMapping.Category.register(Identifier.fromNamespaceAndPath("playermod", "playermod"));

    private KeyMapping toggleKey;
    private KeyMapping clearKey;
    private KeyMapping autoRtpKey;
    private KeyMapping analyzerKey;
    private boolean analyzerEnabled = false;

    // RTP detection
    private double lastX, lastZ;
    private boolean rtpPending = false;
    private int scanDelay = 0;

    // Auto-RTP loop
    private boolean autoLoop = false;
    private int autoLoopDelay = 0;
    private int autoLoopRtpCount = 0;
    private long autoLoopStartTime = 0;
    private boolean autoLoopFoundBase = false;
    private static final int LOOP_WAIT_SCAN = 40;
    private static final int LOOP_WAIT_RTP = 80;

    @Override
    public void onInitializeClient() {
        instance = this;

        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.playermod.toggle",
            InputConstants.Type.KEYBOARD,
            InputConstants.KEY_RSHIFT,
            PLAYERMOD_CATEGORY
        ));
        clearKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.playermod.clear",
            InputConstants.Type.KEYBOARD,
            InputConstants.KEY_K,
            PLAYERMOD_CATEGORY
        ));
        autoRtpKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.playermod.autortp",
            InputConstants.Type.KEYBOARD,
            InputConstants.KEY_J,
            PLAYERMOD_CATEGORY
        ));
        analyzerKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.playermod.analyzer",
            InputConstants.Type.KEYBOARD,
            InputConstants.KEY_M,
            PLAYERMOD_CATEGORY
        ));

        // Tick handler
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            TranslationGuard.tick();

            if (toggleKey.consumeClick()) {
                enabled = !enabled;
                playerFinder.setActive(enabled);
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7d[PlayerBypass] " + (enabled ? "\u00a7aON" : "\u00a7cOFF"))
                    );
                }
            }

            if (autoRtpKey.consumeClick()) {
                autoLoop = !autoLoop;
                if (autoLoop) {
                    autoLoopRtpCount = 0;
                    autoLoopStartTime = System.currentTimeMillis();
                    autoLoopFoundBase = false;
                    autoLoopDelay = 10;
                    if (!enabled) { enabled = true; playerFinder.setActive(true); }
                }
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7d[PlayerBypass] \u00a7fAuto-RTP: " +
                            (autoLoop ? "\u00a7aON" : "\u00a7cOFF"))
                    );
                }
            }

            if (analyzerKey.consumeClick()) {
                analyzerEnabled = !analyzerEnabled;
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7a[WorldAnalyzer] " +
                            (analyzerEnabled ? "\u00a7aON" : "\u00a7cOFF") +
                            (netherRoofAnalyzer.isOnNetherRoof() ? " \u00a7e(NETHER ROOF)" : ""))
                    );
                }
            }

            if (clearKey.consumeClick()) {
                lightBypass.resetAll();
                tallGrassBypass.resetAll();
                amethystBypass.resetAll();
                heightmapBypass.resetAll();
                playerFinder.resetAll();
                sunflowerBypass.resetAll();
                sheepBypass.resetAll();
                leavesBypass.resetAll();
                chunkSizeBypass.resetAll();
                entropyBypass.resetAll();
                entityDensityBypass.resetAll();
                mobIdBypass.reset();
                particleBypass.resetAll();
                timingBypass.resetAll();
                soundBypass.resetAll();
                keepAliveBypass.resetAll();
                blockUpdateBypass.resetAll();
                gameTickBypass.resetAll();
                entityIdGapBypass.resetAll();
                stationaryChunkBypass.resetAll();
                tablistBypass.resetAll();
                packetRateBypass.resetAll();
                chunkRemaskBypass.resetAll();
                serverResponseBypass.resetAll();
                netherRoofAnalyzer.resetAll();
                seedSusChunk.resetAll();
                activityFinder.resetAll();
                portalFinder.resetAll();
                activityScore.resetAll();
                if (client.player != null) {
                    client.player.sendSystemMessage(
                        Component.literal("\u00a7d[PlayerBypass] \u00a7fCleared all data")
                    );
                }
            }

            if (enabled && client.level != null && client.player != null) {
                double px = client.player.getX();
                double pz = client.player.getZ();

                // Feed position to bypasses every tick
                stationaryChunkBypass.updatePlayerPos(px, pz);
                packetRateBypass.updatePlayerPos(px, pz);
                chunkRemaskBypass.updatePlayerPos(px, pz);
                serverResponseBypass.updatePlayerPos(px, pz);
                netherRoofAnalyzer.updatePlayerPos(px, pz);

                double moved = Math.sqrt((px - lastX) * (px - lastX) + (pz - lastZ) * (pz - lastZ));

                if (moved > 128) {
                    rtpPending = true;
                    scanDelay = 60;
                    amethystBypass.scan();
                    heightmapBypass.scan();
                    sunflowerBypass.scan();
                    sheepBypass.scan();
                    leavesBypass.scan();
                    activityFinder.scan();
                    portalFinder.scan();
                    entropyBypass.scan();
                    entityDensityBypass.scan();
                    mobIdBypass.scan();
                    particleBypass.scan();
                    timingBypass.scan();
                    soundBypass.scan();
                    keepAliveBypass.scan();
                    blockUpdateBypass.scan();
                    gameTickBypass.scan();
                    entityIdGapBypass.scan();
                    stationaryChunkBypass.scan();
                    tablistBypass.scan();
                    packetRateBypass.scan();
                    chunkRemaskBypass.scan();
                    serverResponseBypass.scan();
                    if (analyzerEnabled) netherRoofAnalyzer.scan();
                    seedSusChunk.scan();
                }
                lastX = px;
                lastZ = pz;

                if (rtpPending) {
                    scanDelay--;
                    if (scanDelay <= 0) {
                        rtpPending = false;
                        tallGrassBypass.scan();
                        amethystBypass.scan();
                        heightmapBypass.scan();
                        sunflowerBypass.scan();
                        sheepBypass.scan();
                        leavesBypass.scan();
                        activityFinder.scan();
                        portalFinder.scan();
                        chunkSizeBypass.scan();
                        entropyBypass.scan();
                        entityDensityBypass.scan();
                        mobIdBypass.scan();
                        particleBypass.scan();
                        timingBypass.scan();
                        soundBypass.scan();
                        keepAliveBypass.scan();
                        blockUpdateBypass.scan();
                        gameTickBypass.scan();
                        entityIdGapBypass.scan();
                        stationaryChunkBypass.scan();
                        tablistBypass.scan();
                        packetRateBypass.scan();
                        chunkRemaskBypass.scan();
                        serverResponseBypass.scan();
                        if (analyzerEnabled) netherRoofAnalyzer.scan();
                        seedSusChunk.scan();
                        activityScore.recalculate();

                        // Chat-only summary when something found
                        var best = activityScore.getBestCluster();
                        if (best != null && best.totalScore >= 50 && client.player != null) {
                            double dist = best.getPinDistance(px, pz);
                            client.player.sendSystemMessage(
                                Component.literal("\u00a7d[Scan] \u00a7f" + best.getLabel()
                                    + " \u00a7eX:" + (int)best.pinX + " Z:" + (int)best.pinZ
                                    + " \u00a77(" + (int)dist + "m, " + best.totalScore + "pts, "
                                    + best.sourceCount + "src)")
                            );
                        }
                    }
                }

                // Auto-RTP loop
                if (autoLoop && !autoLoopFoundBase && !rtpPending) {
                    activityScore.recalculate();
                    var bestActivity = activityScore.getBestCluster();
                    var bestPlayer = playerFinder.getBestCluster();
                    var bestActivityFind = activityFinder.getBestDetection();
                    boolean found = (bestActivity != null && bestActivity.totalScore >= 50)
                        || (bestPlayer != null && bestPlayer.flagCount >= 3)
                        || (bestActivityFind != null && bestActivityFind.score >= 40);

                    if (found) {
                        autoLoopFoundBase = true;
                        autoLoop = false;
                        if (client.player != null) {
                            String info = bestActivity != null ?
                                bestActivity.getLabel() + " Score:" + (int)bestActivity.totalScore :
                                "PLAYER FLAGS:" + (bestPlayer != null ? bestPlayer.flagCount : 0);
                            client.player.sendSystemMessage(
                                Component.literal("\u00a7a\u00a7l[PlayerBypass] FOUND! " + info +
                                    " | RTP #" + autoLoopRtpCount)
                            );
                            try {
                                client.player.playSound(
                                    SoundEvents.NOTE_BLOCK_BELL.value(), 1.0f, 1.0f);
                            } catch (Exception ignored) {}
                        }
                    } else {
                        autoLoopDelay--;
                        if (autoLoopDelay <= 0) {
                            autoLoopDelay = LOOP_WAIT_SCAN;
                            autoLoopRtpCount++;
                            if (client.player != null) {
                                client.player.connection.sendCommand("rtp");
                            }
                        }
                    }
                }
            }
        });

        // Chunk load event — feed SeedSusChunkBypass
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            if (enabled) {
                try {
                    seedSusChunk.onChunkLoaded(chunk.getPos().x(), chunk.getPos().z());
                } catch (Exception ignored) {}
            }
        });

        HudElementRegistry.attachElementAfter(
            VanillaHudElements.CHAT,
            Identifier.fromNamespaceAndPath("playermod", "overlay"),
            PlayerMod::renderHud
        );
    }

    private static void renderHud(GuiGraphicsExtractor guiGraphics, DeltaTracker deltaTracker) {
        if (enabled) {
            try { hud.render(guiGraphics); } catch (Exception ignored) {}
        }
    }

    public static PlayerMod getInstance() { return instance; }
    public boolean isAnalyzerEnabled() { return analyzerEnabled; }
    public boolean isAutoLoop() { return autoLoop; }
    public int getAutoLoopRtpCount() { return autoLoopRtpCount; }
    public long getAutoLoopElapsedSecs() {
        if (!autoLoop && autoLoopStartTime == 0) return 0;
        return (System.currentTimeMillis() - autoLoopStartTime) / 1000;
    }
}
