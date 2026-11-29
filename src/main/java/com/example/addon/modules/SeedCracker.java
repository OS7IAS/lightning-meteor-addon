package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

public class SeedCracker extends Module {
    public static volatile Long CRACKED_SEED = null;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgChecklist = settings.createGroup("Detect Checklist");
    private final SettingGroup sgRender = settings.createGroup("Render");

    private final Setting<Integer> scanRadius = sgGeneral.add(new IntSetting.Builder()
        .name("scan-radius")
        .description("Chunk radius around the player to scan for structure origins.")
        .defaultValue(7).min(3).max(14).sliderRange(4, 12).build()
    );

    private final Setting<Integer> minLiftableBits = sgGeneral.add(new IntSetting.Builder()
        .name("min-liftable-bits")
        .description("Minimum liftable bits required before Stage 1 (19-bit lower sieve) runs.")
        .defaultValue(32).min(18).max(54).sliderRange(26, 45).build()
    );

    private final Setting<Integer> minTotalBits = sgGeneral.add(new IntSetting.Builder()
        .name("min-regular-bits")
        .description("Minimum regular structure bits required to uniquely verify the 48-bit structure seed.")
        .defaultValue(32).min(18).max(54).sliderRange(26, 45).build()
    );

    private final Setting<Boolean> autoSendToLocator = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-send-to-locator")
        .description("Automatically sends the cracked seed to Structure Locator.")
        .defaultValue(true).build()
    );

    private final Setting<Boolean> showChecklistStatus = sgGeneral.add(new BoolSetting.Builder()
        .name("print-checklist-progress")
        .description("Toggle on to print Regular Bits, Liftable Bits, and Dungeon count in chat.")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                printChecklistSummary();
                resetToggleSilently();
            }
        }).build()
    );

    private final Setting<Boolean> resetData = sgGeneral.add(new BoolSetting.Builder()
        .name("reset-collected-bits")
        .description("Toggle on to clear all collected structure bits and dungeons.")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                clearAllState();
                info("Cleared all collected Regular bits, Liftable bits, and Dungeon samples.");
            }
        }).build()
    );

    private final Setting<Boolean> detectIgloo = sgChecklist.add(new BoolSetting.Builder()
        .name("igloo").description("Igloo - 9 regular & 9 liftable bits.").defaultValue(true).build()
    );
    private final Setting<Boolean> detectDesertPyramid = sgChecklist.add(new BoolSetting.Builder()
        .name("desert-pyramid").description("Desert Pyramid - 9 regular & 9 liftable bits.").defaultValue(true).build()
    );
    private final Setting<Boolean> detectJungleTemple = sgChecklist.add(new BoolSetting.Builder()
        .name("jungle-temple").description("Jungle Temple - 9 regular & 9 liftable bits.").defaultValue(true).build()
    );
    private final Setting<Boolean> detectSwampHut = sgChecklist.add(new BoolSetting.Builder()
        .name("swamp-hut").description("Swamp Hut (Witch Hut) - 9 regular & 9 liftable bits.").defaultValue(true).build()
    );
    private final Setting<Boolean> detectShipwreck = sgChecklist.add(new BoolSetting.Builder()
        .name("shipwreck").description("Shipwreck - 8 regular & 8 liftable bits.").defaultValue(true).build()
    );
    private final Setting<Boolean> detectPillagerOutpost = sgChecklist.add(new BoolSetting.Builder()
        .name("pillager-outpost").description("Pillager Outpost - 9 liftable bits only.").defaultValue(true).build()
    );
    private final Setting<Boolean> detectOceanMonument = sgChecklist.add(new BoolSetting.Builder()
        .name("ocean-monument").description("Ocean Monument - 9 regular bits only.").defaultValue(true).build()
    );
    private final Setting<Boolean> detectDungeon = sgChecklist.add(new BoolSetting.Builder()
        .name("dungeon-monster-room").description("Dungeon (Monster Room) - Narrows 48-bit seed to exact 64-bit world seed.").defaultValue(true).build()
    );

    private final Setting<Boolean> renderAnchors = sgRender.add(new BoolSetting.Builder()
        .name("highlight-anchors").description("Draws 3D ESP boxes on detected checklist structures and dungeons.").defaultValue(true).build()
    );
    private final Setting<SettingColor> anchorColor = sgRender.add(new ColorSetting.Builder()
        .name("structure-color").description("Color of detected structure origin boxes.").defaultValue(new SettingColor(50, 255, 120, 200)).build()
    );
    private final Setting<SettingColor> dungeonColor = sgRender.add(new ColorSetting.Builder()
        .name("dungeon-color").description("Color of detected Monster Room spawners.").defaultValue(new SettingColor(255, 170, 0, 220)).build()
    );

    private static final long LCG_MULT = 0x5DEECE66DL;
    private static final long LCG_ADD = 0xBL;
    private static final long LCG_MASK = (1L << 48) - 1;
    private static final long REGION_X_MULT = 341873128712L;
    private static final long REGION_Z_MULT = 132897987541L;

    public enum ChecklistStructure {
        IGLOO("Igloo", 14357618L, 32, 8, true, 9, 9, 0),
        DESERT_PYRAMID("Desert Pyramid", 14357617L, 32, 8, true, 9, 9, 0),
        JUNGLE_TEMPLE("Jungle Temple", 14357619L, 32, 8, true, 9, 9, 0),
        SWAMP_HUT("Swamp Hut", 14357620L, 32, 8, true, 9, 9, 0),
        SHIPWRECK("Shipwreck", 165745295L, 24, 4, true, 8, 8, 1),
        PILLAGER_OUTPOST("Pillager Outpost", 165745296L, 32, 8, true, 0, 9, 0),
        OCEAN_MONUMENT("Ocean Monument", 10387313L, 32, 5, false, 9, 0, 0);

        public final String label;
        public final long salt;
        public final int spacing;
        public final int separation;
        public final boolean linear;
        public final int regularBits;
        public final int liftableBits;
        public final int chunkTolerance;

        ChecklistStructure(String label, long salt, int spacing, int separation, boolean linear, int regularBits, int liftableBits, int chunkTolerance) {
            this.label = label;
            this.salt = salt;
            this.spacing = spacing;
            this.separation = separation;
            this.linear = linear;
            this.regularBits = regularBits;
            this.liftableBits = liftableBits;
            this.chunkTolerance = chunkTolerance;
        }
    }

    public record StructureObservation(ChecklistStructure type, int chunkX, int chunkZ, int regX, int regZ, int offX, int offZ, int bound, BlockPos markerPos) {}
    public record DungeonObservation(BlockPos spawnerPos, long mossyBits, long cobbleMask, int floorTileCount) {}

    private final Set<Long> scannedChunks = ConcurrentHashMap.newKeySet();
    private final Set<String> recordedRegions = ConcurrentHashMap.newKeySet();
    private final Set<BlockPos> recordedDungeons = ConcurrentHashMap.newKeySet();
    private final List<StructureObservation> structures = new CopyOnWriteArrayList<>();
    private final List<DungeonObservation> dungeons = new CopyOnWriteArrayList<>();
    private final AtomicBoolean solverRunning = new AtomicBoolean(false);

    private volatile Long cracked48StructureSeed = null;
    private int regularBitsTotal = 0;
    private int liftableBitsTotal = 0;
    private int lastCrackAttemptBits = 0;
    private int tickTimer = 0;

    public SeedCracker() {
        super(AddonTemplate.CATEGORY, "seed-cracker", "SeedCrackerX checklist bit-lifter (Regular + Liftable bits + Dungeon 64-bit solver).");
    }

    private void resetToggleSilently() {
        if (showChecklistStatus.get()) showChecklistStatus.set(false);
    }

    private void clearAllState() {
        scannedChunks.clear();
        recordedRegions.clear();
        recordedDungeons.clear();
        structures.clear();
        dungeons.clear();
        CRACKED_SEED = null;
        cracked48StructureSeed = null;
        regularBitsTotal = 0;
        liftableBitsTotal = 0;
        lastCrackAttemptBits = 0;
        if (resetData.get()) resetData.set(false);
    }

    @Override
    public void onActivate() {
        if (CRACKED_SEED == null && structures.isEmpty()) {
            info("SeedCrackerX Checklist active: Need %d Liftable bits & %d Regular bits (+ Dungeon for exact 64-bit seed).",
                minLiftableBits.get(), minTotalBits.get());
        }
    }

    @Override
    public String getInfoString() {
        if (CRACKED_SEED != null) return "Seed: " + CRACKED_SEED;
        if (solverRunning.get()) return "Lifting...";
        return String.format(Locale.ROOT, "R:%db L:%db D:%d", regularBitsTotal, liftableBitsTotal, dungeons.size());
    }

    private void printChecklistSummary() {
        info("--- SeedCrackerX Checklist Progress ---");
        info("Regular Bits: %d / %d | Liftable Bits: %d / %d | Dungeons: %d",
            regularBitsTotal, minTotalBits.get(), liftableBitsTotal, minLiftableBits.get(), dungeons.size());
        for (StructureObservation obs : structures) {
            info(" - %s at chunk (%d, %d) [+%d reg, +%d lift]",
                obs.type().label, obs.chunkX(), obs.chunkZ(), obs.type().regularBits, obs.type().liftableBits);
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null) return;

        tickTimer++;
        if (tickTimer < 15) return;
        tickTimer = 0;

        scanNearbyChunks();

        if (cracked48StructureSeed != null && CRACKED_SEED != null && !dungeons.isEmpty() && CRACKED_SEED.equals(cracked48StructureSeed)) {
            if (!solverRunning.get()) {
                upgrade48To64WithNewDungeon(cracked48StructureSeed);
            }
            return;
        }

        if (CRACKED_SEED != null) return;

        int combinedProgress = regularBitsTotal + liftableBitsTotal;
        if (liftableBitsTotal >= minLiftableBits.get()
            && regularBitsTotal >= minTotalBits.get()
            && combinedProgress > lastCrackAttemptBits
            && !solverRunning.get()) {
            lastCrackAttemptBits = combinedProgress;
            runSeedCrackerXPipeline();
        }
    }

    private void scanNearbyChunks() {
        if (mc.player == null || mc.level == null) return;

        ChunkPos center = mc.player.chunkPosition();
        int r = scanRadius.get();

        for (int cx = center.x() - r; cx <= center.x() + r; cx++) {
            for (int cz = center.z() - r; cz <= center.z() + r; cz++) {
                long key = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                if (!scannedChunks.add(key)) continue;
                if (!mc.level.hasChunk(cx, cz)) continue;

                LevelChunk chunk = mc.level.getChunk(cx, cz);
                inspectChunkChecklist(chunk, cx, cz);
            }
        }
    }

    private void inspectChunkChecklist(LevelChunk chunk, int cx, int cz) {
        int startX = chunk.getPos().getMinBlockX();
        int startZ = chunk.getPos().getMinBlockZ();
        int minY = mc.level.getMinY();
        int maxY = Math.min(mc.level.getMaxY(), 160);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        int monumentGoldCoreCount = 0;
        int darkPrismarineCount = 0;
        BlockPos monumentMarker = null;

        int darkOakLogOrPlankCount = 0;
        int birchPlankCount = 0;
        int chestHighYCount = 0;
        BlockPos outpostMarker = null;

        int shipwreckWoodCount = 0;
        BlockPos shipwreckChestPos = null;

        boolean hasIglooSnowCarpet = false;
        boolean hasIglooInteriorUtility = false;
        BlockPos iglooMarker = null;

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = minY + 2; y < maxY; y++) {
                    if ((y < 32 || y > 125) && ((x & 1) != 0 || (z & 1) != 0)) continue;

                    pos.set(startX + x, y, startZ + z);
                    Block b = chunk.getBlockState(pos).getBlock();
                    String name = b.toString().toLowerCase(Locale.ROOT);
                    if (name.contains("air")) continue;

                    if (detectDesertPyramid.get() && name.contains("blue_terracotta") && y >= 50 && y <= 80) {
                        if (hasAdjacentBlock(chunk, pos, "orange_terracotta") >= 3) {
                            registerStructure(ChecklistStructure.DESERT_PYRAMID, cx, cz, pos.immutable());
                            return;
                        }
                    }

                    if (detectJungleTemple.get() && name.contains("chiseled_stone_bricks") && y >= 55) {
                        String below = blockNameAt(chunk, pos.below());
                        if (below.contains("mossy_cobblestone") || below.contains("cobblestone")) {
                            registerStructure(ChecklistStructure.JUNGLE_TEMPLE, cx, cz, pos.immutable());
                            return;
                        }
                    }

                    if (detectSwampHut.get() && name.contains("potted_red_mushroom") && y >= 58 && y <= 76) {
                        String below = blockNameAt(chunk, pos.below());
                        if (below.contains("spruce")) {
                            registerStructure(ChecklistStructure.SWAMP_HUT, cx, cz, pos.immutable());
                            return;
                        }
                    }

                    if (detectIgloo.get() && y >= 55) {
                        if (name.contains("snow_block")) {
                            String above = blockNameAt(chunk, pos.above());
                            if (above.contains("white_carpet") || above.contains("red_carpet")) {
                                hasIglooSnowCarpet = true;
                                if (iglooMarker == null) iglooMarker = pos.immutable();
                            }
                        } else if (name.contains("redstone_torch") || name.contains("furnace")) {
                            hasIglooInteriorUtility = true;
                        }
                    }

                    if (detectOceanMonument.get() && y >= 35 && y <= 62) {
                        if (name.contains("gold_block")) {
                            monumentGoldCoreCount++;
                            if (monumentMarker == null) monumentMarker = pos.immutable();
                        } else if (name.contains("dark_prismarine")) {
                            darkPrismarineCount++;
                        }
                    }

                    if (detectPillagerOutpost.get() && y >= 60) {
                        if (name.contains("dark_oak_planks") || name.contains("dark_oak_log")) {
                            darkOakLogOrPlankCount++;
                        } else if (name.contains("birch_planks")) {
                            birchPlankCount++;
                        } else if (name.contains("chest") && !name.contains("ender") && !name.contains("trapped")) {
                            String below = blockNameAt(chunk, pos.below());
                            if (below.contains("birch_planks") || below.contains("dark_oak")) {
                                chestHighYCount++;
                                outpostMarker = pos.immutable();
                            }
                        }
                    }

                    if (detectShipwreck.get() && y >= 32 && y <= 72) {
                        if (name.contains("stripped_") || name.contains("_trapdoor") || name.contains("_stairs")) {
                            shipwreckWoodCount++;
                        } else if (name.contains("chest") && !name.contains("ender") && !name.contains("trapped")) {
                            String up = blockNameAt(chunk, pos.above());
                            String down = blockNameAt(chunk, pos.below());
                            if ((up.contains("water") || down.contains("planks") || down.contains("slab") || down.contains("log")) && !down.contains("birch_planks")) {
                                shipwreckChestPos = pos.immutable();
                            }
                        }
                    }

                    if (detectDungeon.get() && name.contains("spawner") && !name.contains("trial")) {
                        captureDungeonFloor(pos.immutable());
                    }
                }
            }
        }

        if (detectIgloo.get() && hasIglooSnowCarpet && hasIglooInteriorUtility && iglooMarker != null) {
            registerStructure(ChecklistStructure.IGLOO, cx, cz, iglooMarker);
            return;
        }
        if (detectOceanMonument.get() && monumentGoldCoreCount >= 8 && darkPrismarineCount >= 12 && monumentMarker != null) {
            registerStructure(ChecklistStructure.OCEAN_MONUMENT, cx, cz, monumentMarker);
            return;
        }
        if (detectPillagerOutpost.get() && chestHighYCount >= 1 && darkOakLogOrPlankCount >= 25 && birchPlankCount >= 8 && outpostMarker != null) {
            registerStructure(ChecklistStructure.PILLAGER_OUTPOST, cx, cz, outpostMarker);
            return;
        }
        if (detectShipwreck.get() && shipwreckChestPos != null && shipwreckWoodCount >= 16) {
            registerStructure(ChecklistStructure.SHIPWRECK, cx, cz, shipwreckChestPos);
        }
    }

    private int hasAdjacentBlock(LevelChunk chunk, BlockPos center, String targetSubstring) {
        int count = 0;
        if (blockNameAt(chunk, center.north()).contains(targetSubstring)) count++;
        if (blockNameAt(chunk, center.south()).contains(targetSubstring)) count++;
        if (blockNameAt(chunk, center.east()).contains(targetSubstring)) count++;
        if (blockNameAt(chunk, center.west()).contains(targetSubstring)) count++;
        return count;
    }

    private String blockNameAt(LevelChunk chunk, BlockPos p) {
        if (mc.level != null && (p.getX() >> 4 != chunk.getPos().x() || p.getZ() >> 4 != chunk.getPos().z())) {
            return mc.level.getBlockState(p).getBlock().toString().toLowerCase(Locale.ROOT);
        }
        return chunk.getBlockState(p).getBlock().toString().toLowerCase(Locale.ROOT);
    }

    private void registerStructure(ChecklistStructure type, int cx, int cz, BlockPos markerPos) {
        int regX = Math.floorDiv(cx, type.spacing);
        int regZ = Math.floorDiv(cz, type.spacing);
        int offX = cx - regX * type.spacing;
        int offZ = cz - regZ * type.spacing;
        int bound = type.spacing - type.separation;

        if (offX < -type.chunkTolerance || offX >= bound + type.chunkTolerance
            || offZ < -type.chunkTolerance || offZ >= bound + type.chunkTolerance) {
            return;
        }

        String regionKey = type.name() + ":" + regX + ":" + regZ;
        if (!recordedRegions.add(regionKey)) return;

        StructureObservation obs = new StructureObservation(type, cx, cz, regX, regZ, offX, offZ, bound, markerPos);
        structures.add(obs);
        regularBitsTotal += type.regularBits;
        liftableBitsTotal += type.liftableBits;

        info("Found %s at chunk (%d, %d) -> +%d reg, +%d lift [Regular: %d/%db | Liftable: %d/%db]",
            type.label, cx, cz, type.regularBits, type.liftableBits,
            regularBitsTotal, minTotalBits.get(), liftableBitsTotal, minLiftableBits.get());
    }

    private void captureDungeonFloor(BlockPos spawnerPos) {
        if (mc.level == null || !recordedDungeons.add(spawnerPos)) return;

        long mossyBits = 0L;
        long cobbleMask = 0L;
        int idx = 0;

        for (int dx = -3; dx <= 3 && idx < 64; dx++) {
            for (int dz = -3; dz <= 3 && idx < 64; dz++) {
                BlockPos floorPos = spawnerPos.offset(dx, -1, dz);
                String name = mc.level.getBlockState(floorPos).getBlock().toString().toLowerCase(Locale.ROOT);
                if (name.contains("mossy_cobblestone")) {
                    mossyBits |= (1L << idx);
                    cobbleMask |= (1L << idx);
                } else if (name.contains("cobblestone")) {
                    cobbleMask |= (1L << idx);
                }
                idx++;
            }
        }

        int tiles = Long.bitCount(cobbleMask);
        if (tiles >= 18) {
            dungeons.add(new DungeonObservation(spawnerPos, mossyBits, cobbleMask, tiles));
            info("Found Dungeon (Monster Room) at (%d, %d, %d) [%d floor tiles captured]",
                spawnerPos.getX(), spawnerPos.getY(), spawnerPos.getZ(), tiles);
        }
    }

    private void runSeedCrackerXPipeline() {
        List<StructureObservation> allSnapshot = new ArrayList<>(structures);
        List<DungeonObservation> dungeonSnapshot = new ArrayList<>(dungeons);

        List<StructureObservation> exactLiftables = allSnapshot.stream()
            .filter(s -> s.type().liftableBits > 0 && s.type().chunkTolerance == 0)
            .toList();

        solverRunning.set(true);
        info("Launching SeedCrackerX Solver [Regular: %db | Liftable: %db | Dungeons: %d]...",
            regularBitsTotal, liftableBitsTotal, dungeonSnapshot.size());

        CompletableFuture.runAsync(() -> {
            long t0 = System.currentTimeMillis();
            try {
                List<Integer> validLower19 = new ArrayList<>();
                for (int low19 = 0; low19 < (1 << 19); low19++) {
                    if (matchesLower19Liftable(low19, exactLiftables)) {
                        validLower19.add(low19);
                    }
                }

                info("Stage 1 [Liftable Bit Sieve]: 524,288 lower states -> %d candidates.", validLower19.size());

                if (validLower19.isEmpty() || validLower19.size() > 32768) {
                    warning("Stage 1 yielded %d candidates. Find at least 2 exact liftable structures (Pyramid, Temple, Igloo, Hut, or Outpost)!", validLower19.size());
                    return;
                }

                List<StructureObservation> orderedChecks = new ArrayList<>(allSnapshot);
                orderedChecks.sort(Comparator.comparingInt(a -> a.type().chunkTolerance));

                List<Long> structureSeeds48 = Collections.synchronizedList(new ArrayList<>());
                AtomicInteger progress = new AtomicInteger(0);

                IntStream.range(0, 1 << 13).parallel().forEach(highChunk -> {
                    if (structureSeeds48.size() >= 8) return;

                    long highBits = (long) highChunk << 35;
                    for (long mid = 0; mid < (1L << 16); mid++) {
                        long upper29 = highBits | (mid << 19);

                        for (int i = 0; i < validLower19.size(); i++) {
                            long cand48 = upper29 | validLower19.get(i);

                            boolean match = true;
                            for (int k = 0; k < orderedChecks.size(); k++) {
                                if (!matchesFull48Structure(cand48, orderedChecks.get(k))) {
                                    match = false;
                                    break;
                                }
                            }

                            if (match) {
                                structureSeeds48.add(cand48);
                            }
                        }
                    }

                    int done = progress.incrementAndGet();
                    if (done % 2048 == 0) {
                        info("Stage 2 [19->48 Bit Lifting]: %d%%...", (done * 100) / (1 << 13));
                    }
                });

                long dt = System.currentTimeMillis() - t0;
                if (structureSeeds48.isEmpty()) {
                    warning("No 48-bit structure seed matched all observations (%d ms). Find 1 more structure!", dt);
                    return;
                }

                long solved48 = structureSeeds48.get(0);
                cracked48StructureSeed = solved48;
                info("Stage 2 Solved! 48-Bit Structure Seed: %d (in %.2fs)", solved48, dt / 1000.0);

                long finalWorldSeed = solve64BitWorldSeed(solved48, dungeonSnapshot);
                CRACKED_SEED = finalWorldSeed;

                if (autoSendToLocator.get()) {
                    StructureLocator locator = Modules.get().get(StructureLocator.class);
                    if (locator != null) {
                        locator.setSeed(finalWorldSeed);
                        info("Sent seed %d to Structure Locator!", finalWorldSeed);
                    }
                }
            } finally {
                solverRunning.set(false);
            }
        });
    }

    private void upgrade48To64WithNewDungeon(long structureSeed48) {
        solverRunning.set(true);
        List<DungeonObservation> dungeonSnapshot = new ArrayList<>(dungeons);
        CompletableFuture.runAsync(() -> {
            try {
                long upgraded = solve64BitWorldSeed(structureSeed48, dungeonSnapshot);
                CRACKED_SEED = upgraded;
                if (autoSendToLocator.get()) {
                    StructureLocator locator = Modules.get().get(StructureLocator.class);
                    if (locator != null) locator.setSeed(upgraded);
                }
            } finally {
                solverRunning.set(false);
            }
        });
    }

    private static boolean matchesLower19Liftable(int low19, List<StructureObservation> liftables) {
        for (int i = 0; i < liftables.size(); i++) {
            StructureObservation s = liftables.get(i);
            int pow2 = Integer.lowestOneBit(s.bound());
            int mask = Math.min(pow2, 4) - 1;
            if (mask <= 0) continue;

            long seed = s.regX() * REGION_X_MULT + s.regZ() * REGION_Z_MULT + low19 + s.type().salt;
            seed = (seed ^ LCG_MULT) & ((1L << 19) - 1);

            seed = (seed * LCG_MULT + LCG_ADD) & ((1L << 19) - 1);
            int lowX = (int) (seed >>> 17) & mask;
            if (lowX != (s.offX() & mask)) return false;

            seed = (seed * LCG_MULT + LCG_ADD) & ((1L << 19) - 1);
            int lowZ = (int) (seed >>> 17) & mask;
            if (lowZ != (s.offZ() & mask)) return false;
        }
        return true;
    }

    private static boolean matchesFull48Structure(long structureSeed48, StructureObservation s) {
        long seed = s.regX() * REGION_X_MULT + s.regZ() * REGION_Z_MULT + structureSeed48 + s.type().salt;
        seed = (seed ^ LCG_MULT) & LCG_MASK;
        int tol = s.type().chunkTolerance;

        if (s.type().linear) {
            seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
            int predX = nextIntBounded(seed, s.bound());
            if (Math.abs(predX - s.offX()) > tol) return false;

            seed = advanceAfterNextInt(seed, s.bound());
            int predZ = nextIntBounded(seed, s.bound());
            return Math.abs(predZ - s.offZ()) <= tol;
        } else {
            seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
            int x1 = nextIntBounded(seed, s.bound());
            seed = advanceAfterNextInt(seed, s.bound());
            int x2 = nextIntBounded(seed, s.bound());
            int predX = (x1 + x2) >>> 1;
            if (Math.abs(predX - s.offX()) > tol) return false;

            seed = advanceAfterNextInt(seed, s.bound());
            int z1 = nextIntBounded(seed, s.bound());
            seed = advanceAfterNextInt(seed, s.bound());
            int z2 = nextIntBounded(seed, s.bound());
            int predZ = (z1 + z2) >>> 1;
            return Math.abs(predZ - s.offZ()) <= tol;
        }
    }

    private static int nextIntBounded(long advancedSeed, int bound) {
        if ((bound & -bound) == bound) {
            return (int) ((bound * (advancedSeed >>> 17)) >> 31);
        }
        int bits = (int) (advancedSeed >>> 17);
        int val = bits % bound;
        while (bits - val + (bound - 1) < 0) {
            advancedSeed = (advancedSeed * LCG_MULT + LCG_ADD) & LCG_MASK;
            bits = (int) (advancedSeed >>> 17);
            val = bits % bound;
        }
        return val;
    }

    private static long advanceAfterNextInt(long currentAdvancedSeed, int prevBound) {
        if ((prevBound & -prevBound) != prevBound) {
            int bits = (int) (currentAdvancedSeed >>> 17);
            int val = bits % prevBound;
            while (bits - val + (prevBound - 1) < 0) {
                currentAdvancedSeed = (currentAdvancedSeed * LCG_MULT + LCG_ADD) & LCG_MASK;
                bits = (int) (currentAdvancedSeed >>> 17);
                val = bits % prevBound;
            }
        }
        return (currentAdvancedSeed * LCG_MULT + LCG_ADD) & LCG_MASK;
    }

    private long solve64BitWorldSeed(long structureSeed48, List<DungeonObservation> dungeonSnapshot) {
        if (!dungeonSnapshot.isEmpty()) {
            DungeonObservation d = dungeonSnapshot.get(0);
            info("Stage 3 [Dungeon Brute-Force]: Testing all 65,536 upper-16-bit world seeds...");

            for (long upper16 = 0; upper16 < 65536L; upper16++) {
                long worldSeed64 = (upper16 << 48) | (structureSeed48 & LCG_MASK);
                if (matchesMonsterRoomDecoratorSeed(worldSeed64, d)) {
                    info("Stage 3 Complete! Exact 64-Bit World Seed narrowed via Dungeon: %d", worldSeed64);
                    return worldSeed64;
                }
            }
        }

        int low32 = (int) structureSeed48;
        long signExtended = (long) low32;
        if ((signExtended & LCG_MASK) == (structureSeed48 & LCG_MASK)) {
            info("Stage 3 Complete! Exact 64-Bit World Seed (32-bit text hash): %d", signExtended);
            return signExtended;
        }

        info("48-Bit Structure Seed ready (%d)! Find a Dungeon anytime to narrow the upper 16 bits.", structureSeed48);
        return structureSeed48;
    }

    private static boolean matchesMonsterRoomDecoratorSeed(long worldSeed64, DungeonObservation d) {
        long s = (worldSeed64 ^ LCG_MULT) & LCG_MASK;

        s = (s * LCG_MULT + LCG_ADD) & LCG_MASK;
        int hi1 = (int) (s >>> 16);
        s = (s * LCG_MULT + LCG_ADD) & LCG_MASK;
        int lo1 = (int) (s >>> 16);
        long mulX = (((long) hi1 << 32) + lo1) | 1L;

        s = (s * LCG_MULT + LCG_ADD) & LCG_MASK;
        int hi2 = (int) (s >>> 16);
        s = (s * LCG_MULT + LCG_ADD) & LCG_MASK;
        int lo2 = (int) (s >>> 16);
        long mulZ = (((long) hi2 << 32) + lo2) | 1L;

        int chunkBlockX = (d.spawnerPos().getX() >> 4) << 4;
        int chunkBlockZ = (d.spawnerPos().getZ() >> 4) << 4;
        long popSeed = ((long) chunkBlockX * mulX + (long) chunkBlockZ * mulZ) ^ worldSeed64;

        for (int saltOffset = 30000; saltOffset <= 30006; saltOffset++) {
            long decSeed = ((popSeed + saltOffset) ^ LCG_MULT) & LCG_MASK;
            long state = decSeed;
            for (int skip = 0; skip < 5; skip++) {
                state = (state * LCG_MULT + LCG_ADD) & LCG_MASK;
            }

            for (int shift = 0; shift < 8; shift++) {
                long probe = state;
                for (int sIdx = 0; sIdx < shift; sIdx++) {
                    probe = (probe * LCG_MULT + LCG_ADD) & LCG_MASK;
                }

                boolean allTilesMatch = true;
                int checked = 0;
                for (int bit = 0; bit < 49; bit++) {
                    if (((d.cobbleMask() >>> bit) & 1L) == 0L) continue;
                    probe = (probe * LCG_MULT + LCG_ADD) & LCG_MASK;
                    boolean expectedMossy = ((probe >>> 17) & 3) != 0;
                    boolean actualMossy = ((d.mossyBits() >>> bit) & 1L) != 0L;
                    if (expectedMossy != actualMossy) {
                        allTilesMatch = false;
                        break;
                    }
                    checked++;
                }

                if (allTilesMatch && checked >= 18) {
                    return true;
                }
            }
        }
        return false;
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!renderAnchors.get() || mc.level == null) return;

        SettingColor sLine = anchorColor.get();
        SettingColor sSide = new SettingColor(sLine.r, sLine.g, sLine.b, 45);

        for (StructureObservation obs : structures) {
            BlockPos p = obs.markerPos();
            event.renderer.box(
                p.getX() - 1.5, p.getY() - 1.5, p.getZ() - 1.5,
                p.getX() + 1.5, p.getY() + 1.5, p.getZ() + 1.5,
                sSide, sLine, ShapeMode.Both, 0
            );
        }

        SettingColor dLine = dungeonColor.get();
        SettingColor dSide = new SettingColor(dLine.r, dLine.g, dLine.b, 55);

        for (DungeonObservation d : dungeons) {
            BlockPos p = d.spawnerPos();
            event.renderer.box(p, dSide, dLine, ShapeMode.Both, 0);
        }
    }
}
