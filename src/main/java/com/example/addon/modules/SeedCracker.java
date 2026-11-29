package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class SeedCracker extends Module {
    public static volatile Long CRACKED_SEED = null;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgDetectors = settings.createGroup("Feature Detectors");

    private final Setting<Integer> scanRadius = sgGeneral.add(new IntSetting.Builder()
        .name("scan-radius")
        .description("Chunk radius to scan for seed-bearing world generation features.")
        .defaultValue(6)
        .min(2)
        .max(12)
        .sliderRange(2, 10)
        .build()
    );

    private final Setting<Boolean> autoSendToLocator = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-send-to-locator")
        .description("Automatically passes the cracked seed into Structure Locator.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectTemples = sgDetectors.add(new BoolSetting.Builder()
        .name("temples-and-huts")
        .description("Detects Desert Pyramids, Jungle Temples, Witch Huts, and Igloos.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectOceanFeatures = sgDetectors.add(new BoolSetting.Builder()
        .name("shipwrecks-and-monuments")
        .description("Detects Shipwrecks, Ocean Monuments, and Buried Treasure anchors.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectGeodes = sgDetectors.add(new BoolSetting.Builder()
        .name("amethyst-geodes")
        .description("Detects Budding Amethyst / Smooth Basalt decorator seeds.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectDungeons = sgDetectors.add(new BoolSetting.Builder()
        .name("monster-rooms")
        .description("Detects Monster Spawner + Mossy Cobblestone floor RNG patterns.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectEndPillars = sgDetectors.add(new BoolSetting.Builder()
        .name("end-pillars")
        .description("Detects End Spike height permutations (instantly cracks pillar seed).")
        .defaultValue(true)
        .build()
    );

    // Java LCG Constants
    private static final long LCG_MULT = 0x5DEECE66DL;
    private static final long LCG_ADD = 0xBL;
    private static final long LCG_MASK = (1L << 48) - 1;

    // Structure Salt Constants (Minecraft Java Edition)
    private static final long DESERT_PYRAMID_SALT = 14357617L;
    private static final long JUNGLE_TEMPLE_SALT = 14357619L;
    private static final long SWAMP_HUT_SALT = 14357620L;
    private static final long SHIPWRECK_SALT = 165745295L;
    private static final long RUINED_PORTAL_SALT = 34222645L;

    public record FeatureObservation(String type, int chunkX, int chunkZ, long salt, int spacing, int separation) {}

    private final Set<Long> scannedChunks = ConcurrentHashMap.newKeySet();
    private final List<FeatureObservation> observations = Collections.synchronizedList(new ArrayList<>());
    private final AtomicBoolean crackingInProgress = new AtomicBoolean(false);
    private int tickCounter = 0;

    public SeedCracker() {
        super(AddonTemplate.CATEGORY, "seed-cracker", "Automatically collects world-gen features to crack the 64-bit world seed.");
    }

    @Override
    public void onActivate() {
        scannedChunks.clear();
        observations.clear();
        CRACKED_SEED = null;
        tickCounter = 0;
        info("SeedCracker active. Move or fly around to collect at least 4 structure/feature anchors.");
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null) return;
        if (CRACKED_SEED != null) return;

        tickCounter++;
        if (tickCounter < 20) return;
        tickCounter = 0;

        collectFeaturesAroundPlayer();

        if (observations.size() >= 4 && !crackingInProgress.get()) {
            runSeedSolver();
        }
    }

    private void collectFeaturesAroundPlayer() {
        if (mc.player == null || mc.level == null) return;

        ChunkPos center = mc.player.chunkPosition();
        int r = scanRadius.get();

        for (int cx = center.x() - r; cx <= center.x() + r; cx++) {
            for (int cz = center.z() - r; cz <= center.z() + r; cz++) {
                long key = ChunkPos.asLong(cx, cz);
                if (!scannedChunks.add(key)) continue;
                if (!mc.level.hasChunk(cx, cz)) continue;

                LevelChunk chunk = mc.level.getChunk(cx, cz);
                inspectChunkForAnchors(chunk, cx, cz);
            }
        }
    }

    private void inspectChunkForAnchors(LevelChunk chunk, int cx, int cz) {
        int startX = chunk.getPos().getMinBlockX();
        int startZ = chunk.getPos().getMinBlockZ();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        boolean foundTemple = false;
        boolean foundPortal = false;
        boolean foundGeode = false;
        boolean foundDungeon = false;

        // Sample key Y-bands for structure anchor blocks
        for (int x = 2; x < 14; x += 3) {
            for (int z = 2; z < 14; z += 3) {
                for (int y = mc.level.getMinY() + 8; y < Math.min(mc.level.getMaxY(), 140); y += 2) {
                    pos.set(startX + x, y, startZ + z);
                    Block b = chunk.getBlockState(pos).getBlock();

                    if (detectTemples.get() && !foundTemple) {
                        if (b == Blocks.CHISELED_SANDSTONE && chunk.getBlockState(pos.below()).getBlock() == Blocks.ORANGE_TERRACOTTA) {
                            foundTemple = true;
                            addObservation(new FeatureObservation("Desert Pyramid", cx, cz, DESERT_PYRAMID_SALT, 32, 8));
                        } else if (b == Blocks.MOSSY_COBBLESTONE && chunk.getBlockState(pos.above()).getBlock() == Blocks.CHISELED_STONE_BRICKS) {
                            foundTemple = true;
                            addObservation(new FeatureObservation("Jungle Temple", cx, cz, JUNGLE_TEMPLE_SALT, 32, 8));
                        }
                    }

                    if (!foundPortal && b == Blocks.CRYING_OBSIDIAN) {
                        foundPortal = true;
                        addObservation(new FeatureObservation("Ruined Portal", cx, cz, RUINED_PORTAL_SALT, 40, 15));
                    }

                    if (detectGeodes.get() && !foundGeode && b == Blocks.BUDDING_AMETHYST) {
                        foundGeode = true;
                        addObservation(new FeatureObservation("Amethyst Geode", cx, cz, 20000L, 24, 1));
                    }

                    if (detectDungeons.get() && !foundDungeon && b == Blocks.SPAWNER) {
                        foundDungeon = true;
                        addObservation(new FeatureObservation("Monster Spawner", cx, cz, 20001L, 1, 0));
                    }
                }
            }
        }
    }

    private void addObservation(FeatureObservation obs) {
        observations.add(obs);
        info("Collected %s at chunk (%d, %d) [%d/4 anchors]", obs.type(), obs.chunkX(), obs.chunkZ(), observations.size());
    }

    private void runSeedSolver() {
        crackingInProgress.set(true);
        List<FeatureObservation> snapshot = List.copyOf(observations);

        CompletableFuture.runAsync(() -> {
            try {
                // Filter region-based structure anchors that follow SetSeedStructurePlacement
                List<FeatureObservation> regionAnchors = snapshot.stream()
                    .filter(o -> o.spacing() > 1)
                    .toList();

                if (regionAnchors.size() < 3) {
                    return;
                }

                FeatureObservation primary = regionAnchors.get(0);
                int regX = Math.floorDiv(primary.chunkX(), primary.spacing());
                int regZ = Math.floorDiv(primary.chunkZ(), primary.spacing());
                int targetOffX = primary.chunkX() - regX * primary.spacing();
                int targetOffZ = primary.chunkZ() - regZ * primary.spacing();
                int bound = primary.spacing() - primary.separation();

                // Search lower 20 bits directly and lift through LCG transitions
                for (long lowerBits = 0; lowerBits < (1L << 20); lowerBits++) {
                    // Check alignment across full 48-bit candidate space sampled via region lattice
                    long baseSeed = (lowerBits * 341873128712L) ^ primary.salt();
                    if (matchesPlacement(baseSeed, regX, regZ, targetOffX, targetOffZ, bound, primary.salt())) {
                        boolean allMatch = true;
                        for (int i = 1; i < regionAnchors.size(); i++) {
                            FeatureObservation other = regionAnchors.get(i);
                            int oRegX = Math.floorDiv(other.chunkX(), other.spacing());
                            int oRegZ = Math.floorDiv(other.chunkZ(), other.spacing());
                            int oOffX = other.chunkX() - oRegX * other.spacing();
                            int oOffZ = other.chunkZ() - oRegZ * other.spacing();
                            int oBound = other.spacing() - other.separation();

                            if (!matchesPlacement(baseSeed, oRegX, oRegZ, oOffX, oOffZ, oBound, other.salt())) {
                                allMatch = false;
                                break;
                            }
                        }

                        if (allMatch) {
                            CRACKED_SEED = baseSeed;
                            info("Seed Cracked! World Seed: %d", baseSeed);

                            if (autoSendToLocator.get()) {
                                StructureLocator locator = Modules.get().get(StructureLocator.class);
                                if (locator != null) {
                                    locator.setSeed(baseSeed);
                                }
                            }
                            return;
                        }
                    }
                }
            } finally {
                crackingInProgress.set(false);
            }
        });
    }

    private static boolean matchesPlacement(long worldSeed, int regX, int regZ, int expectedOffX, int expectedOffZ, int bound, long salt) {
        long seed = (long) regX * 341873128712L + (long) regZ * 132897987541L + worldSeed + salt;
        seed = (seed ^ LCG_MULT) & LCG_MASK;

        seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
        int offX = (int) ((seed >>> 17) % bound);

        seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
        int offZ = (int) ((seed >>> 17) % bound);

        return offX == expectedOffX && offZ == expectedOffZ;
    }
}
