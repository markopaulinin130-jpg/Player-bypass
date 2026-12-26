package com.playermod.tracker;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DeepChunkScanner — detects chunks with POPULATED underground sections.
 *
 * Theory: when a hidden player is underground (below y=0), the server
 * sends chunk sections containing their position. Normal chunks loaded
 * for the surface player do NOT have detailed block data deep underground
 * — they have air or stone.
 *
 * A chunk with NON-STONE, NON-AIR blocks below y=-20 (like deepslate
 * with torches, or just the fact that the section exists and has real
 * block data) = server loaded it for a hidden player.
 *
 * This is the MOST reliable detection method because:
 * - Server MUST send block data for the player's area
 * - Can't fake this without changing the entire chunk system
 * - Works even without chunk loading pattern detection
 */
public class DeepChunkScanner {

    private static final DeepChunkScanner INSTANCE = new DeepChunkScanner();
    public static DeepChunkScanner getInstance() { return INSTANCE; }

    // Results
    private final ConcurrentHashMap<ChunkPos, DeepActivity> deepChunks = new ConcurrentHashMap<>();
    private final Set<ChunkPos> scannedDeep = ConcurrentHashMap.newKeySet();
    private final LinkedList<ChunkPos> deepQueue = new LinkedList<>();

    private static final int SCAN_RANGE = 12;
    private static final int SELF_IGNORE = 2;
    // Below this Y, check for non-natural blocks
    private static final int DEEP_Y_START = -60;
    private static final int DEEP_Y_END = -5;

    // Natural blocks that spawn underground — these are NOT player activity
    private static final Set<String> NATURAL_BLOCKS = new HashSet<>();
    static {
        // These are blocks that generate naturally underground
        NATURAL_BLOCKS.add("minecraft:stone");
        NATURAL_BLOCKS.add("minecraft:deepslate");
        NATURAL_BLOCKS.add("minecraft:tuff");
        NATURAL_BLOCKS.add("minecraft:granite");
        NATURAL_BLOCKS.add("minecraft:diorite");
        NATURAL_BLOCKS.add("minecraft:andesite");
        NATURAL_BLOCKS.add("minecraft:dirt");
        NATURAL_BLOCKS.add("minecraft:gravel");
        NATURAL_BLOCKS.add("minecraft:bedrock");
        NATURAL_BLOCKS.add("minecraft:air");
        NATURAL_BLOCKS.add("minecraft:cave_air");
        NATURAL_BLOCKS.add("minecraft:void_air");
        NATURAL_BLOCKS.add("minecraft:water");
        NATURAL_BLOCKS.add("minecraft:lava");
        NATURAL_BLOCKS.add("minecraft:coal_ore");
        NATURAL_BLOCKS.add("minecraft:iron_ore");
        NATURAL_BLOCKS.add("minecraft:copper_ore");
        NATURAL_BLOCKS.add("minecraft:gold_ore");
        NATURAL_BLOCKS.add("minecraft:diamond_ore");
        NATURAL_BLOCKS.add("minecraft:emerald_ore");
        NATURAL_BLOCKS.add("minecraft:lapis_ore");
        NATURAL_BLOCKS.add("minecraft:redstone_ore");
        NATURAL_BLOCKS.add("minecraft:deepslate_coal_ore");
        NATURAL_BLOCKS.add("minecraft:deepslate_iron_ore");
        NATURAL_BLOCKS.add("minecraft:deepslate_copper_ore");
        NATURAL_BLOCKS.add("minecraft:deepslate_gold_ore");
        NATURAL_BLOCKS.add("minecraft:deepslate_diamond_ore");
        NATURAL_BLOCKS.add("minecraft:deepslate_emerald_ore");
        NATURAL_BLOCKS.add("minecraft:deepslate_lapis_ore");
        NATURAL_BLOCKS.add("minecraft:deepslate_redstone_ore");
        NATURAL_BLOCKS.add("minecraft:calcite");
        NATURAL_BLOCKS.add("minecraft:smooth_basalt");
        NATURAL_BLOCKS.add("minecraft:amethyst_block");
        NATURAL_BLOCKS.add("minecraft:budding_amethyst");
        NATURAL_BLOCKS.add("minecraft:small_amethyst_bud");
        NATURAL_BLOCKS.add("minecraft:medium_amethyst_bud");
        NATURAL_BLOCKS.add("minecraft:large_amethyst_bud");
        NATURAL_BLOCKS.add("minecraft:amethyst_cluster");
        NATURAL_BLOCKS.add("minecraft:dripstone_block");
        NATURAL_BLOCKS.add("minecraft:pointed_dripstone");
        NATURAL_BLOCKS.add("minecraft:moss_block");
        NATURAL_BLOCKS.add("minecraft:moss_carpet");
        NATURAL_BLOCKS.add("minecraft:clay");
        NATURAL_BLOCKS.add("minecraft:sand");
        NATURAL_BLOCKS.add("minecraft:glow_lichen");
        NATURAL_BLOCKS.add("minecraft:sculk");
        NATURAL_BLOCKS.add("minecraft:sculk_vein");
        NATURAL_BLOCKS.add("minecraft:sculk_catalyst");
        NATURAL_BLOCKS.add("minecraft:sculk_sensor");
        NATURAL_BLOCKS.add("minecraft:sculk_shrieker");
        NATURAL_BLOCKS.add("minecraft:obsidian"); // Naturally near lava
        NATURAL_BLOCKS.add("minecraft:magma_block");
        NATURAL_BLOCKS.add("minecraft:snow");
        NATURAL_BLOCKS.add("minecraft:ice");
        NATURAL_BLOCKS.add("minecraft:packed_ice");
    }

    public void tick(Minecraft mc) {
        if (mc.level == null || mc.player == null) return;

        long tick = mc.level.getGameTime();
        ChunkPos playerChunk = mc.player.chunkPosition();

        // Queue chunks every 2 seconds
        if (tick % 40 == 0) {
            for (int dx = -SCAN_RANGE; dx <= SCAN_RANGE; dx++) {
                for (int dz = -SCAN_RANGE; dz <= SCAN_RANGE; dz++) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dz));
                    if (dist < SELF_IGNORE) continue;
                    ChunkPos cp = new ChunkPos(playerChunk.x() + dx, playerChunk.z() + dz);
                    if (!scannedDeep.contains(cp) && !deepQueue.contains(cp)) {
                        try {
                            if (mc.level.getChunkSource().hasChunk(cp.x(), cp.z())) {
                                deepQueue.add(cp);
                            }
                        } catch (Exception ignored) {}
                    }
                }
            }
        }

        // Process 10 chunks per tick (faster scanning)
        for (int i = 0; i < 10 && !deepQueue.isEmpty(); i++) {
            ChunkPos cp = deepQueue.poll();
            if (cp != null && !scannedDeep.contains(cp)) {
                scanDeep(mc.level, cp, tick);
                scannedDeep.add(cp);
            }
        }

        // Clean old data
        if (tick % 1200 == 0) {
            deepChunks.entrySet().removeIf(e -> tick - e.getValue().scanTick > 12000);
            scannedDeep.removeIf(cp -> {
                int dist = Math.max(
                    Math.abs(cp.x() - playerChunk.x()),
                    Math.abs(cp.z() - playerChunk.z())
                );
                return dist > SCAN_RANGE + 2;
            });
        }
    }

    private void scanDeep(ClientLevel level, ChunkPos cp, long tick) {
        try {
            LevelChunk chunk = level.getChunk(cp.x(), cp.z());
            if (chunk == null) return;

            int nonNaturalCount = 0;
            List<String> foundTypes = new ArrayList<>();
            Set<String> foundCategories = new HashSet<>();

            // Scan underground sections for non-natural blocks
            for (int y = DEEP_Y_START; y < DEEP_Y_END; y++) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        BlockState state = chunk.getBlockState(
                            new BlockPos(cp.getMinBlockX() + x, y, cp.getMinBlockZ() + z));

                        if (state.isAir()) continue;

                        String blockId;
                        try {
                            blockId = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                                .getKey(state.getBlock()).toString();
                        } catch (Exception e) {
                            continue;
                        }

                        if (!NATURAL_BLOCKS.contains(blockId)) {
                            nonNaturalCount++;
                            if (foundTypes.size() < 10) {
                                foundTypes.add(blockId);
                            }
                            // Categorize
                            String cat = quickCategorize(blockId);
                            if (cat != null) foundCategories.add(cat);
                        }
                    }
                }
            }

            // Even 1 non-natural block underground = player was here
            if (nonNaturalCount >= 1) {
                DeepActivity da = new DeepActivity();
                da.pos = cp;
                da.nonNaturalCount = nonNaturalCount;
                da.foundTypes = foundTypes;
                da.categories = foundCategories;
                da.scanTick = tick;
                deepChunks.put(cp, da);
            }
        } catch (Exception ignored) {}
    }

    private String quickCategorize(String id) {
        if (id.contains("torch") || id.contains("lantern") || id.contains("glowstone") ||
            id.contains("sea_lantern") || id.contains("end_rod") || id.contains("shroomlight"))
            return "LIGHT";
        if (id.contains("chest") || id.contains("barrel") || id.contains("shulker"))
            return "STORAGE";
        if (id.contains("crafting") || id.contains("anvil") || id.contains("smithing") ||
            id.contains("grindstone") || id.contains("stonecutter"))
            return "CRAFT";
        if (id.contains("bed"))
            return "BED";
        if (id.contains("furnace") || id.contains("smoker") || id.contains("blast"))
            return "SMELT";
        if (id.contains("brewing") || id.contains("enchanting") || id.contains("cauldron"))
            return "BREW";
        if (id.contains("door") || id.contains("trapdoor") || id.contains("sign") ||
            id.contains("banner") || id.contains("ladder"))
            return "BUILD";
        if (id.contains("redstone") || id.contains("repeater") || id.contains("comparator") ||
            id.contains("piston") || id.contains("hopper") || id.contains("dispenser"))
            return "REDSTONE";
        if (id.contains("rail") || id.contains("minecart"))
            return "RAIL";
        if (id.contains("cobblestone") || id.contains("planks") || id.contains("slab") ||
            id.contains("stairs") || id.contains("fence") || id.contains("wall") ||
            id.contains("glass") || id.contains("wool") || id.contains("concrete") ||
            id.contains("terracotta") || id.contains("brick"))
            return "BLOCKS";
        if (id.contains("farmland") || id.contains("composter") || id.contains("hay") ||
            id.contains("wheat") || id.contains("carrot") || id.contains("potato") ||
            id.contains("melon") || id.contains("pumpkin") || id.contains("sugar_cane") ||
            id.contains("cactus") || id.contains("bamboo") || id.contains("cocoa"))
            return "FARM";
        return null;
    }

    /**
     * Get the best deep chunk — most non-natural blocks, closest.
     */
    public ChunkPos getBestDeepChunk(ChunkPos playerChunk) {
        ChunkPos best = null;
        int bestScore = 0;
        for (Map.Entry<ChunkPos, DeepActivity> e : deepChunks.entrySet()) {
            ChunkPos cp = e.getKey();
            int dist = Math.max(
                Math.abs(cp.x() - playerChunk.x()),
                Math.abs(cp.z() - playerChunk.z())
            );
            if (dist < SELF_IGNORE || dist > SCAN_RANGE) continue;
            int score = e.getValue().nonNaturalCount * 5 + e.getValue().categories.size() * 20 - dist;
            if (score > bestScore) {
                bestScore = score;
                best = cp;
            }
        }
        return best;
    }

    public DeepActivity getDeepActivity(ChunkPos cp) {
        return deepChunks.get(cp);
    }

    public int getDeepCount() { return deepChunks.size(); }
    public int getDeepScanned() { return scannedDeep.size(); }

    public void reset() {
        deepChunks.clear();
        deepQueue.clear();
        scannedDeep.clear();
    }

    public Map<ChunkPos, DeepActivity> getAllDeep() {
        return Collections.unmodifiableMap(deepChunks);
    }

    public static class DeepActivity {
        public ChunkPos pos;
        public int nonNaturalCount;
        public List<String> foundTypes;
        public Set<String> categories;
        public long scanTick;

        public String getSummary() {
            if (categories.isEmpty()) return nonNaturalCount + " blocks";
            StringBuilder sb = new StringBuilder();
            for (String c : categories) {
                if (sb.length() > 0) sb.append("+");
                sb.append(c);
            }
            return sb.toString();
        }
    }
}
