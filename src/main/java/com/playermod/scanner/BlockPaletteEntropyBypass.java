package com.playermod.scanner;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * BlockPaletteEntropyBypass — W1 Exploit: Chunk Data Integrity
 *
 * Scans each chunk SECTION (16x16x16) and counts unique block types.
 * Natural underground: 5-10 unique blocks (stone, deepslate, ores, air, water, gravel).
 * Player-built area: 15-30+ unique blocks (diverse building materials).
 *
 * "Entropy" = diversity of block types. High entropy underground = player base.
 *
 * Server CANNOT patch — would have to replace all building blocks with stone,
 * which would destroy the base and the game.
 *
 * Debug label: "signal_variance" (obfuscated)
 */
public class BlockPaletteEntropyBypass {

    private static final BlockPaletteEntropyBypass INSTANCE = new BlockPaletteEntropyBypass();
    public static BlockPaletteEntropyBypass getInstance() { return INSTANCE; }

    private final List<EntropyDetection> detections = new CopyOnWriteArrayList<>();
    private int totalSectionsScanned = 0;
    private int totalHighEntropy = 0;

    // Thresholds
    private static final int HIGH_ENTROPY_THRESHOLD = 15; // 15+ unique blocks = suspicious
    private static final int VERY_HIGH_ENTROPY = 22; // 22+ = almost certainly player-built
    private static final int MAX_SECTION_Y = 3; // only scan below Y=48 (section 3 from bottom in overworld)
    private static final double MERGE_DISTANCE = 48.0;

    // Natural blocks that are expected underground
    private static final Set<String> NATURAL_BLOCKS = new HashSet<>(Arrays.asList(
        "air", "stone", "deepslate", "granite", "diorite", "andesite",
        "dirt", "gravel", "sand", "water", "lava", "bedrock",
        "coal_ore", "iron_ore", "copper_ore", "gold_ore", "diamond_ore",
        "emerald_ore", "lapis_ore", "redstone_ore",
        "deepslate_coal_ore", "deepslate_iron_ore", "deepslate_copper_ore",
        "deepslate_gold_ore", "deepslate_diamond_ore", "deepslate_emerald_ore",
        "deepslate_lapis_ore", "deepslate_redstone_ore",
        "tuff", "calcite", "smooth_basalt", "amethyst_block",
        "budding_amethyst", "dripstone_block", "pointed_dripstone",
        "cave_air", "moss_block", "moss_carpet", "clay",
        "glow_lichen", "sculk", "sculk_vein", "sculk_catalyst",
        "sculk_sensor", "sculk_shrieker", "mud", "packed_mud",
        "cobbled_deepslate", "obsidian", "crying_obsidian",
        "raw_iron_block", "raw_copper_block", "raw_gold_block"
    ));

    public void scan() {
        detections.clear();
        totalSectionsScanned = 0;
        totalHighEntropy = 0;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        ClientLevel level = mc.level;

        int playerCX = mc.player.chunkPosition().x();
        int playerCZ = mc.player.chunkPosition().z();
        int scanRadius = 8;

        List<SectionResult> anomalous = new ArrayList<>();

        for (int cx = playerCX - scanRadius; cx <= playerCX + scanRadius; cx++) {
            for (int cz = playerCZ - scanRadius; cz <= playerCZ + scanRadius; cz++) {
                try {
                    if (!level.hasChunk(cx, cz)) continue;
                    LevelChunk chunk = level.getChunk(cx, cz);
                    if (chunk == null) continue;

                    LevelChunkSection[] sections = chunk.getSections();
                    int minSectionY = level.getMinSectionY();

                    for (int si = 0; si < sections.length && si < MAX_SECTION_Y + Math.abs(minSectionY); si++) {
                        LevelChunkSection section = sections[si];
                        if (section == null || section.hasOnlyAir()) continue;

                        int sectionWorldY = (minSectionY + si) * 16;
                        if (sectionWorldY >= 48) continue; // only underground

                        totalSectionsScanned++;

                        // Count unique block types in this section
                        Set<String> uniqueBlocks = new HashSet<>();
                        Set<String> nonNaturalBlocks = new HashSet<>();
                        int nonNaturalCount = 0;

                        for (int x = 0; x < 16; x++) {
                            for (int y = 0; y < 16; y++) {
                                for (int z = 0; z < 16; z++) {
                                    try {
                                        BlockState state = section.getBlockState(x, y, z);
                                        String blockName = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                                        uniqueBlocks.add(blockName);

                                        if (!NATURAL_BLOCKS.contains(blockName) && !blockName.equals("air")) {
                                            nonNaturalBlocks.add(blockName);
                                            nonNaturalCount++;
                                        }
                                    } catch (Exception ignored) {}
                                }
                            }
                        }

                        int uniqueCount = uniqueBlocks.size();
                        int nonNaturalTypes = nonNaturalBlocks.size();

                        if (uniqueCount >= HIGH_ENTROPY_THRESHOLD || nonNaturalTypes >= 5) {
                            totalHighEntropy++;

                            SectionResult sr = new SectionResult();
                            sr.chunkX = cx;
                            sr.chunkZ = cz;
                            sr.sectionY = sectionWorldY;
                            sr.uniqueBlockCount = uniqueCount;
                            sr.nonNaturalTypes = nonNaturalTypes;
                            sr.nonNaturalBlockCount = nonNaturalCount;
                            sr.nonNaturalNames = new ArrayList<>(nonNaturalBlocks);
                            sr.score = calculateScore(uniqueCount, nonNaturalTypes, nonNaturalCount);
                            anomalous.add(sr);
                        }
                    }
                } catch (Exception ignored) {}
            }
        }

        if (anomalous.isEmpty()) return;

        // Cluster nearby sections
        List<EntropyDetection> clusters = clusterSections(anomalous);
        clusters.sort((a, b) -> Integer.compare(b.score, a.score));
        detections.addAll(clusters);
    }

    private int calculateScore(int uniqueCount, int nonNaturalTypes, int nonNaturalCount) {
        int score = 0;

        // Entropy score
        if (uniqueCount >= VERY_HIGH_ENTROPY) {
            score += 50;
        } else if (uniqueCount >= HIGH_ENTROPY_THRESHOLD) {
            score += 25;
        }

        // Non-natural block diversity
        if (nonNaturalTypes >= 10) {
            score += 40; // 10+ different non-natural block types
        } else if (nonNaturalTypes >= 5) {
            score += 20;
        }

        // Non-natural block count (volume)
        if (nonNaturalCount >= 200) {
            score += 30; // lots of placed blocks
        } else if (nonNaturalCount >= 50) {
            score += 15;
        }

        return score;
    }

    private List<EntropyDetection> clusterSections(List<SectionResult> sections) {
        List<EntropyDetection> result = new ArrayList<>();
        boolean[] merged = new boolean[sections.size()];

        for (int i = 0; i < sections.size(); i++) {
            if (merged[i]) continue;

            EntropyDetection det = new EntropyDetection();
            SectionResult seed = sections.get(i);
            det.addSection(seed);
            merged[i] = true;

            boolean changed = true;
            while (changed) {
                changed = false;
                for (int j = i + 1; j < sections.size(); j++) {
                    if (merged[j]) continue;
                    SectionResult candidate = sections.get(j);
                    double dx = det.centerX - (candidate.chunkX * 16 + 8);
                    double dz = det.centerZ - (candidate.chunkZ * 16 + 8);
                    if (Math.sqrt(dx * dx + dz * dz) <= MERGE_DISTANCE) {
                        det.addSection(candidate);
                        merged[j] = true;
                        changed = true;
                    }
                }
            }

            det.computeFinal();
            result.add(det);
        }

        return result;
    }

    public void resetAll() {
        detections.clear();
        totalSectionsScanned = 0;
        totalHighEntropy = 0;
    }

    // ======= GETTERS =======
    public List<EntropyDetection> getDetections() { return detections; }
    public int getTotalDetections() { return detections.size(); }
    public int getTotalSectionsScanned() { return totalSectionsScanned; }
    public int getTotalHighEntropy() { return totalHighEntropy; }

    public EntropyDetection getBestDetection() {
        return detections.isEmpty() ? null : detections.get(0);
    }

    public double getDistanceTo(double playerX, double playerZ, EntropyDetection det) {
        double dx = det.centerX - playerX;
        double dz = det.centerZ - playerZ;
        return Math.sqrt(dx * dx + dz * dz);
    }

    // ======= DATA CLASSES =======

    private static class SectionResult {
        int chunkX, chunkZ, sectionY;
        int uniqueBlockCount;
        int nonNaturalTypes;
        int nonNaturalBlockCount;
        List<String> nonNaturalNames;
        int score;
    }

    public static class EntropyDetection {
        public double centerX, centerY, centerZ;
        public int score;
        public int sectionCount;
        public int maxUniqueBlocks;
        public int totalNonNaturalTypes;
        public int totalNonNaturalBlocks;
        public Set<String> allNonNaturalNames = new HashSet<>();
        public String label = "";

        private final List<SectionResult> sections = new ArrayList<>();

        void addSection(SectionResult s) {
            sections.add(s);
            score += s.score;
            sectionCount++;
            if (s.uniqueBlockCount > maxUniqueBlocks) maxUniqueBlocks = s.uniqueBlockCount;
            totalNonNaturalTypes += s.nonNaturalTypes;
            totalNonNaturalBlocks += s.nonNaturalBlockCount;
            if (s.nonNaturalNames != null) {
                allNonNaturalNames.addAll(s.nonNaturalNames);
            }
        }

        void computeFinal() {
            if (sections.isEmpty()) return;
            double sumX = 0, sumY = 0, sumZ = 0;
            for (SectionResult s : sections) {
                sumX += s.chunkX * 16 + 8;
                sumY += s.sectionY + 8;
                sumZ += s.chunkZ * 16 + 8;
            }
            centerX = sumX / sections.size();
            centerY = sumY / sections.size();
            centerZ = sumZ / sections.size();

            // Label based on what was found
            if (sectionCount >= 4 && totalNonNaturalBlocks >= 300) {
                label = "MEGA BUILD";
            } else if (totalNonNaturalBlocks >= 200) {
                label = "LARGE BUILD";
            } else if (maxUniqueBlocks >= VERY_HIGH_ENTROPY) {
                label = "DIVERSE BUILD";
            } else if (sectionCount >= 2) {
                label = "MULTI-SECTION";
            } else {
                label = "SUS SECTION";
            }
        }
    }
}
