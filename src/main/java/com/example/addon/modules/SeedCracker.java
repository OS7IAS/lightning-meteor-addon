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
    private final SettingGroup sgRender = settings.createGroup("Render");

    private final Setting<Integer> scanRadius = sgGeneral.add(new IntSetting.Builder()
        .name("scan-radius")
        .description("Chunk radius around the player to scan for structure origins.")
        .defaultValue(7)
        .min(3)
        .max(14)
        .sliderRange(4, 12)
        .build()
    );

    private final Setting<Integer> minBitsToCrack = sgGeneral.add(new IntSetting.Builder()
        .name("min-bits-to-crack")
        .description("Minimum collected information bits before launching the 48-bit seed lifter (32+ recommended).")
        .defaultValue(32)
        .min(20)
        .max(60)
        .sliderRange(24, 48)
        .build()
    );

    private final Setting<Boolean> autoSendToLocator = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-send-to-locator")
        .description("Automatically sends cracked seed to Structure Locator.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> resetData = sgGeneral.add(new BoolSetting.Builder()
        .name("reset-collected-bits")
        .description("Toggle on to clear all collected structure bits and start fresh.")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                clearAllState();
                info("Cleared all collected seed bits and observations.");
            }
        })
        .build()
    );

    private final Setting<Boolean> renderAnchors = sgRender.add(new BoolSetting.Builder()
        .name("highlight-anchors")
        .description("Draws 3D boxes on detected structure chunks.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> anchorColor = sgRender.add(new ColorSetting.Builder()
        .name("anchor-color")
        .description("Color of detected structure chunk markers.")
        .defaultValue(new SettingColor(50, 255, 120, 200))
        .build()
    );

    private static final long LCG_MULT = 0x5DEECE66DL;
    private static final long LCG_ADD = 0xBL;
    private static final long LCG_MASK = (1L << 48) - 1;
    private static final long REGION_X_MULT = 341873128712L;
    private static final long REGION_Z_MULT = 132897987541L;

    /**
     * Exact Vanilla + SeedCrackerX Structure Placement Definitions:
     * chunkRadiusTolerance = 0 for single-chunk exact finders (Desert Pyramid, Temple, Hut, Igloo, Shipwreck),
     * and >= 1 for Jigsaw multi-chunk structures (Trial Chambers, Villages, Ancient Cities) where start chunk can be +/- N chunks.
     */
    public enum StructureType {
        DESERT_PYRAMID("Desert Pyramid", 14357617L, 32, 8, true, 0, 9.17),
        JUNGLE_TEMPLE("Jungle Temple", 14357619L, 32, 8, true, 0, 9.17),
        SWAMP_HUT("Swamp Hut", 14357620L, 32, 8, true, 0, 9.17),
        IGLOO("Igloo", 14357618L, 32, 8, true, 0, 9.17),
        SHIPWRECK("Shipwreck", 165745295L, 24, 4, true, 0, 8.64),
        PILLAGER_OUTPOST("Pillager Outpost", 165745296L, 32, 8, true, 1, 6.00),
        VILLAGE("Village", 10387312L, 34, 8, true, 1, 6.23),
        RUINED_PORTAL("Ruined Portal", 34222645L, 40, 15, true, 1, 6.12),
        TRIAL_CHAMBERS("Trial Chambers", 94251327L, 34, 12, true, 2, 5.50),
        ANCIENT_CITY("Ancient City", 20083232L, 24, 8, false, 2, 4.80),
        OCEAN_MONUMENT("Ocean Monument", 10387313L, 32, 5, false, 1, 6.33);

        public final String label;
        public final long salt;
        public final int spacing;
        public final int separation;
        public final boolean linear;
        public final int jigsawTolerance;
        public final double entropyBits;

        StructureType(String label, long salt, int spacing, int separation, boolean linear, int jigsawTolerance, double entropyBits) {
            this.label = label;
            this.salt = salt;
            this.spacing = spacing;
            this.separation = separation;
            this.linear = linear;
            this.jigsawTolerance = jigsawTolerance;
            this.entropyBits = entropyBits;
        }
    }

    public record StructurePiece(
        StructureType type,
        int chunkX,
        int chunkZ,
        int regX,
        int regZ,
        int offX,
        int offZ,
        int bound,
        int tolerance,
        BlockPos markerPos
    ) {}

    public record BuriedTreasurePiece(int chunkX, int chunkZ, BlockPos chestPos) {}
    public record DungeonSample(BlockPos spawnerPos, long floorBits, long solidMask) {}

    private final Set<Long> scannedChunks = ConcurrentHashMap.newKeySet();
    private final Map<String, StructurePiece> recordedRegions = new ConcurrentHashMap<>();
    private final List<StructurePiece> structures = new CopyOnWriteArrayList<>();
    private final List<BuriedTreasurePiece> buriedTreasures = new CopyOnWriteArrayList<>();
    private final List<DungeonSample> dungeons = new CopyOnWriteArrayList<>();
    private final AtomicBoolean solverRunning = new AtomicBoolean(false);

    private double collectedBits = 0.0;
    private int lastSolverBitTrigger = 0;
    private int tickTimer = 0;

    public SeedCracker() {
        super(AddonTemplate.CATEGORY, "seed-cracker", "SeedCrackerX bit-lifting cracker (detects Trial Chambers, Buried Treasure, Temples, Villages, Outposts, etc.).");
    }

    private void clearAllState() {
        scannedChunks.clear();
        recordedRegions.clear();
        structures.clear();
        buriedTreasures.clear();
        dungeons.clear();
        CRACKED_SEED = null;
        collectedBits = 0.0;
        lastSolverBitTrigger = 0;
        if (resetData.get()) resetData.set(false);
    }

    @Override
    public void onActivate() {
        if (CRACKED_SEED == null && structures.isEmpty()) {
            info("SeedCrackerX bit-lifter ready. Explore chunks (Trial Chambers, Temples, Buried Treasures, Portals, Villages) to gather %d+ bits.", minBitsToCrack.get());
        }
    }

    @Override
    public String getInfoString() {
        if (CRACKED_SEED != null) return "Cracked: " + CRACKED_SEED;
        if (solverRunning.get()) return "Lifting 48b...";
        return String.format(Locale.ROOT, "%.1f/%db", collectedBits, minBitsToCrack.get());
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null) return;
        if (CRACKED_SEED != null) return;

        tickTimer++;
        if (tickTimer < 15) return;
        tickTimer = 0;

        scanNearbyChunks();

        int currentWholeBits = (int) Math.floor(collectedBits);
        if (currentWholeBits >= minBitsToCrack.get()
            && currentWholeBits >= lastSolverBitTrigger + 6
            && !solverRunning.get()) {
            lastSolverBitTrigger = currentWholeBits;
            launchBitLiftingPipeline();
        }
    }

    private void scanNearbyChunks() {
        if (mc.player == null || mc.level == null) return;

        ChunkPos playerChunk = mc.player.chunkPosition();
        int r = scanRadius.get();

        for (int cx = playerChunk.x() - r; cx <= playerChunk.x() + r; cx++) {
            for (int cz = playerChunk.z() - r; cz <= playerChunk.z() + r; cz++) {
                long packed = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
                if (!scannedChunks.add(packed)) continue;
                if (!mc.level.hasChunk(cx, cz)) continue;

                LevelChunk chunk = mc.level.getChunk(cx, cz);
                fingerprintChunk(chunk, cx, cz);
            }
        }
    }

    private void fingerprintChunk(LevelChunk chunk, int cx, int cz) {
        int startX = chunk.getPos().getMinBlockX();
        int startZ = chunk.getPos().getMinBlockZ();
        int minY = mc.level.getMinY();
        int maxY = Math.min(mc.level.getMaxY(), 160);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        // SeedCrackerX BuriedTreasureFinder: Chest always spawns at chunk local (9, y, 9) covered by sand/gravel/sandstone/water
        checkBuriedTreasureAt9_9(chunk, cx, cz, startX, startZ);

        int bellCount = 0;
        int hayOrPathCount = 0;
        int prismarineCount = 0;
        int darkOakFenceCount = 0;
        int sculkCount = 0;
        int trialBlocksCount = 0;
        int trialSpawnerOrVaultCount = 0;
        boolean hasTrialEntranceOak = false;
        BlockPos trialMarker = null;

        for (int x = 0; x < 16; x += 2) {
            for (int z = 0; z < 16; z += 2) {
                for (int y = minY + 4; y < maxY; y += 2) {
                    pos.set(startX + x, y, startZ + z);
                    Block b = chunk.getBlockState(pos).getBlock();
                    String name = b.toString().toLowerCase(Locale.ROOT);

                    if (name.contains("air")) continue;

                    // --- TRIAL CHAMBERS DETECTION (Y = -55 .. 5) ---
                    if (y <= 10) {
                        if (name.contains("trial_spawner") || name.contains("vault")) {
                            trialSpawnerOrVaultCount++;
                            if (trialMarker == null) trialMarker = pos.immutable();
                        } else if (name.contains("tuff_bricks") || name.contains("chiseled_tuff") || name.contains("copper_bulb") || name.contains("copper_grate") || name.contains("waxed_copper") || name.contains("waxed_oxidized_copper")) {
                            trialBlocksCount++;
                            if (trialMarker == null) trialMarker = pos.immutable();
                        } else if (name.contains("oak_log") && y < 0) {
                            // Trial Chamber jigsaw start piece (corridor/entrance) generates an iconic underground oak/cactus tree!
                            hasTrialEntranceOak = true;
                        }
                    }

                    // 1. Desert Pyramid (SeedCrackerX DesertWell/DesertPyramidFinder: exact Blue Terracotta center)
                    if (name.contains("blue_terracotta")) {
                        String adj = chunk.getBlockState(pos.east()).getBlock().toString().toLowerCase(Locale.ROOT);
                        if (adj.contains("orange_terracotta") || adj.contains("sandstone")) {
                            registerStructure(StructureType.DESERT_PYRAMID, cx, cz, 0, pos.immutable());
                            return;
                        }
                    }

                    // 2. Jungle Temple
                    if (name.contains("chiseled_stone_bricks") && y > 55) {
                        String below = chunk.getBlockState(pos.below()).getBlock().toString().toLowerCase(Locale.ROOT);
                        if (below.contains("mossy_cobblestone")) {
                            registerStructure(StructureType.JUNGLE_TEMPLE, cx, cz, 0, pos.immutable());
                            return;
                        }
                    }

                    // 3. Swamp Hut
                    if (name.contains("potted_red_mushroom")) {
                        String below = chunk.getBlockState(pos.below()).getBlock().toString().toLowerCase(Locale.ROOT);
                        if (below.contains("spruce")) {
                            registerStructure(StructureType.SWAMP_HUT, cx, cz, 0, pos.immutable());
                            return;
                        }
                    }

                    // 4. Igloo
                    if (name.contains("snow_block") && y > 55) {
                        String up = chunk.getBlockState(pos.above()).getBlock().toString().toLowerCase(Locale.ROOT);
                        if (up.contains("white_carpet") || up.contains("red_carpet")) {
                            registerStructure(StructureType.IGLOO, cx, cz, 0, pos.immutable());
                            return;
                        }
                    }

                    // 5. Ruined Portal
                    if (name.contains("crying_obsidian")) {
                        registerStructure(StructureType.RUINED_PORTAL, cx, cz, StructureType.RUINED_PORTAL.jigsawTolerance, pos.immutable());
                        return;
                    }

                    // 6. Village Bell
                    if (name.contains("bell")) bellCount++;
                    if (name.contains("dirt_path") || name.contains("hay_block")) hayOrPathCount++;

                    // 7. Pillager Outpost
                    if (name.contains("dark_oak_fence")) darkOakFenceCount++;

                    // 8. Ocean Monument
                    if (name.contains("prismarine_bricks") || name.contains("dark_prismarine")) prismarineCount++;

                    // 9. Ancient City
                    if (name.contains("reinforced_deepslate")) sculkCount += 5;

                    // 10. Monster Room (Dungeon) Floor Pattern (exclude trial_spawner)
                    if (name.contains("spawner") && !name.contains("trial")) {
                        captureDungeonFloor(chunk, pos.immutable());
                    }
                }
            }
        }

        // Register Trial Chamber if detected in this chunk!
        if (trialSpawnerOrVaultCount > 0 || trialBlocksCount >= 6) {
            BlockPos marker = trialMarker != null ? trialMarker : new BlockPos(startX + 8, -25, startZ + 8);
            // If we found the exact Entrance room (underground oak tree surrounded by tuff bricks), tighten tolerance to +/- 1 chunk!
            int tol = (hasTrialEntranceOak && trialBlocksCount >= 4) ? 1 : StructureType.TRIAL_CHAMBERS.jigsawTolerance;
            registerStructure(StructureType.TRIAL_CHAMBERS, cx, cz, tol, marker);
        }

        BlockPos centerMarker = new BlockPos(startX + 8, 70, startZ + 8);
        if (bellCount > 0 && hayOrPathCount >= 2) {
            registerStructure(StructureType.VILLAGE, cx, cz, StructureType.VILLAGE.jigsawTolerance, centerMarker);
        } else if (sculkCount >= 5) {
            registerStructure(StructureType.ANCIENT_CITY, cx, cz, StructureType.ANCIENT_CITY.jigsawTolerance, new BlockPos(startX + 8, -45, startZ + 8));
        } else if (prismarineCount >= 8) {
            registerStructure(StructureType.OCEAN_MONUMENT, cx, cz, StructureType.OCEAN_MONUMENT.jigsawTolerance, new BlockPos(startX + 8, 50, startZ + 8));
        } else if (darkOakFenceCount >= 10 && hayOrPathCount == 0) {
            registerStructure(StructureType.PILLAGER_OUTPOST, cx, cz, StructureType.PILLAGER_OUTPOST.jigsawTolerance, centerMarker);
        }
    }

    /**
     * Ported from SeedCrackerX BuriedTreasureFinder:
     * Buried treasure chests ALWAYS generate at local chunk X=9, Z=9 under natural beach/ocean blocks!
     */
    private void checkBuriedTreasureAt9_9(LevelChunk chunk, int cx, int cz, int startX, int startZ) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = 35; y <= 75; y++) {
            pos.set(startX + 9, y, startZ + 9);
            String blockName = chunk.getBlockState(pos).getBlock().toString().toLowerCase(Locale.ROOT);
            if (blockName.contains("chest") && !blockName.contains("ender") && !blockName.contains("trapped")) {
                String above = chunk.getBlockState(pos.above()).getBlock().toString().toLowerCase(Locale.ROOT);
                if (above.contains("sand") || above.contains("gravel") || above.contains("stone") || above.contains("water")) {
                    for (BuriedTreasurePiece bt : buriedTreasures) {
                        if (bt.chunkX() == cx && bt.chunkZ() == cz) return;
                    }
                    BuriedTreasurePiece found = new BuriedTreasurePiece(cx, cz, pos.immutable());
                    buriedTreasures.add(found);
                    collectedBits += 6.64;
                    info("Added Buried Treasure at chunk (%d, %d) -> +6.6 bits [Total: %.1f/%d bits]",
                        cx, cz, collectedBits, minBitsToCrack.get());
                    return;
                }
            }
        }
    }

    private void registerStructure(StructureType type, int cx, int cz, int tolerance, BlockPos markerPos) {
        int regX = Math.floorDiv(cx, type.spacing);
        int regZ = Math.floorDiv(cz, type.spacing);
        int offX = cx - regX * type.spacing;
        int offZ = cz - regZ * type.spacing;
        int bound = type.spacing - type.separation;

        // Allow slight overhang if tolerance > 0 (Jigsaw multi-chunk structures can cross region/separation borders by 1-2 chunks)
        if (offX < -tolerance || offX >= bound + tolerance || offZ < -tolerance || offZ >= bound + tolerance) {
            return;
        }

        String regionKey = type.name() + ":" + regX + ":" + regZ;
        StructurePiece existing = recordedRegions.get(regionKey);
        if (existing != null) {
            // Upgrade existing observation if we found the tighter Trial Chamber entrance chunk!
            if (tolerance < existing.tolerance()) {
                StructurePiece upgraded = new StructurePiece(type, cx, cz, regX, regZ, offX, offZ, bound, tolerance, markerPos);
                recordedRegions.put(regionKey, upgraded);
                structures.remove(existing);
                structures.add(upgraded);
                info("Refined %s origin chunk to (%d, %d) (+/-%d chunk tolerance)", type.label, cx, cz, tolerance);
            }
            return;
        }

        StructurePiece piece = new StructurePiece(type, cx, cz, regX, regZ, offX, offZ, bound, tolerance, markerPos);
        recordedRegions.put(regionKey, piece);
        structures.add(piece);
        collectedBits += type.entropyBits;

        info("Added %s at chunk (%d, %d) -> +%.1f bits [Total: %.1f/%d bits]",
            type.label, cx, cz, type.entropyBits, collectedBits, minBitsToCrack.get());
    }

    private void captureDungeonFloor(LevelChunk chunk, BlockPos spawnerPos) {
        long floorBits = 0L;
        long solidMask = 0L;
        int idx = 0;

        for (int dx = -3; dx <= 3 && idx < 64; dx++) {
            for (int dz = -3; dz <= 3 && idx < 64; dz++) {
                BlockPos floorPos = spawnerPos.offset(dx, -1, dz);
                String name = chunk.getBlockState(floorPos).getBlock().toString().toLowerCase(Locale.ROOT);
                if (name.contains("mossy_cobblestone")) {
                    floorBits |= (1L << idx);
                    solidMask |= (1L << idx);
                } else if (name.contains("cobblestone")) {
                    solidMask |= (1L << idx);
                }
                idx++;
            }
        }

        if (Long.bitCount(solidMask) >= 20) {
            dungeons.add(new DungeonSample(spawnerPos, floorBits, solidMask));
            info("Captured Dungeon floor RNG pattern at (%d, %d, %d) for 48->64 bit lifting!",
                spawnerPos.getX(), spawnerPos.getY(), spawnerPos.getZ());
        }
    }

    private void launchBitLiftingPipeline() {
        List<StructurePiece> snapshot = new ArrayList<>(structures);
        List<BuriedTreasurePiece> btSnapshot = new ArrayList<>(buriedTreasures);
        if (snapshot.size() + btSnapshot.size() < 4) return;

        // Sort exact structures (tolerance == 0) first for ultra-fast early rejection during 48-bit lifting
        snapshot.sort(Comparator.comparingInt(StructurePiece::tolerance));

        solverRunning.set(true);
        info("Starting SeedCrackerX bit-lifter with %d structures + %d treasures (%.1f bits)...",
            snapshot.size(), btSnapshot.size(), collectedBits);

        CompletableFuture.runAsync(() -> {
            long startTime = System.currentTimeMillis();
            try {
                // Only exact 0-tolerance even-bound structures can strictly sieve lower 19 bits without false negatives!
                List<StructurePiece> exactBitLeakers = snapshot.stream()
                    .filter(s -> s.tolerance() == 0 && (s.bound() & 1) == 0 && s.type().linear)
                    .toList();

                List<Integer> validLower19 = new ArrayList<>();
                for (int low19 = 0; low19 < (1 << 19); low19++) {
                    if (checkLower19Bits(low19, exactBitLeakers)) {
                        validLower19.add(low19);
                    }
                }

                info("Stage 1 [19-Bit Leak]: %d exact leakers reduced 524,288 states -> %d valid 19-bit bases.",
                    exactBitLeakers.size(), validLower19.size());

                if (validLower19.isEmpty()) {
                    warning("0 valid 19-bit states found. Toggle Reset if you visited modified structures.");
                    return;
                }

                if (validLower19.size() > 65536) {
                    warning("Need at least 1-2 exact structures (Desert Pyramid, Jungle Temple, Igloo, Swamp Hut, or Shipwreck) so 19-bit sieve narrows search space fast!");
                    return;
                }

                List<Long> foundStructureSeeds = Collections.synchronizedList(new ArrayList<>());
                AtomicInteger progress = new AtomicInteger(0);

                IntStream.range(0, 1 << 13).parallel().forEach(highChunk -> {
                    if (foundStructureSeeds.size() >= 4) return;

                    long chunkBase = (long) highChunk << 35;
                    for (long mid = 0; mid < (1L << 16); mid++) {
                        long upperMask = chunkBase | (mid << 19);

                        for (int i = 0; i < validLower19.size(); i++) {
                            long candidate48 = upperMask | validLower19.get(i);

                            boolean allValid = true;
                            for (int k = 0; k < snapshot.size(); k++) {
                                if (!matchesStructureWithTolerance(candidate48, snapshot.get(k))) {
                                    allValid = false;
                                    break;
                                }
                            }
                            if (!allValid) continue;

                            for (int b = 0; b < btSnapshot.size(); b++) {
                                if (!matchesBuriedTreasure(candidate48, btSnapshot.get(b))) {
                                    allValid = false;
                                    break;
                                }
                            }

                            if (allValid) {
                                foundStructureSeeds.add(candidate48);
                            }
                        }
                    }

                    int done = progress.incrementAndGet();
                    if (done % 2048 == 0) {
                        info("Stage 2 [19->48 Bit Lifting]: %d%% complete...", (done * 100) / (1 << 13));
                    }
                });

                long elapsedMs = System.currentTimeMillis() - startTime;
                if (foundStructureSeeds.isEmpty()) {
                    warning("No 48-bit seed matched yet (%d ms). Find 1-2 more structures and it will re-run automatically.", elapsedMs);
                    return;
                }

                long structureSeed48 = foundStructureSeeds.get(0);
                info("Stage 2 Complete! Cracked 48-bit Structure Seed: %d (in %.2fs)", structureSeed48, elapsedMs / 1000.0);

                long finalSeed = lift48To64WorldSeed(structureSeed48);
                CRACKED_SEED = finalSeed;

                info("SeedCrackerX Complete! World Seed: %d", finalSeed);

                if (autoSendToLocator.get()) {
                    StructureLocator locator = Modules.get().get(StructureLocator.class);
                    if (locator != null) {
                        locator.setSeed(finalSeed);
                        info("Sent cracked seed %d to Structure Locator!", finalSeed);
                    }
                }
            } finally {
                solverRunning.set(false);
            }
        });
    }

    private static boolean checkLower19Bits(int low19, List<StructurePiece> exactLeakers) {
        for (int i = 0; i < exactLeakers.size(); i++) {
            StructurePiece s = exactLeakers.get(i);
            int gcdPow2 = Integer.lowestOneBit(s.bound());
            int mask = Math.min(gcdPow2, 4) - 1;
            if (mask <= 0) continue;

            long seed = s.regX() * REGION_X_MULT + s.regZ() * REGION_Z_MULT + low19 + s.type().salt;
            seed = (seed ^ LCG_MULT) & ((1L << 19) - 1);

            seed = (seed * LCG_MULT + LCG_ADD) & ((1L << 19) - 1);
            int lowOffX = (int) (seed >>> 17) & mask;
            if (lowOffX != (s.offX() & mask)) return false;

            seed = (seed * LCG_MULT + LCG_ADD) & ((1L << 19) - 1);
            int lowOffZ = (int) (seed >>> 17) & mask;
            if (lowOffZ != (s.offZ() & mask)) return false;
        }
        return true;
    }

    private static boolean matchesStructureWithTolerance(long structureSeed48, StructurePiece s) {
        long seed = s.regX() * REGION_X_MULT + s.regZ() * REGION_Z_MULT + structureSeed48 + s.type().salt;
        seed = (seed ^ LCG_MULT) & LCG_MASK;

        int predOffX;
