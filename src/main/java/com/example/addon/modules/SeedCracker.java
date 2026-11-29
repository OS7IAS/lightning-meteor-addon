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
        .defaultValue(34)
        .min(24)
        .max(60)
        .sliderRange(28, 48)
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

    public enum StructureType {
        DESERT_PYRAMID("Desert Pyramid", 14357617L, 32, 8, true, 9.17),
        JUNGLE_TEMPLE("Jungle Temple", 14357619L, 32, 8, true, 9.17),
        SWAMP_HUT("Swamp Hut", 14357620L, 32, 8, true, 9.17),
        IGLOO("Igloo", 14357618L, 32, 8, true, 9.17),
        PILLAGER_OUTPOST("Pillager Outpost", 165745296L, 32, 8, true, 9.17),
        VILLAGE("Village", 10387312L, 34, 8, true, 9.40),
        RUINED_PORTAL("Ruined Portal", 34222645L, 40, 15, true, 9.29),
        SHIPWRECK("Shipwreck", 165745295L, 24, 4, true, 8.64),
        ANCIENT_CITY("Ancient City", 20083232L, 24, 8, false, 8.00),
        OCEAN_MONUMENT("Ocean Monument", 10387313L, 32, 5, false, 9.50);

        public final String label;
        public final long salt;
        public final int spacing;
        public final int separation;
        public final boolean linear;
        public final double entropyBits;

        StructureType(String label, long salt, int spacing, int separation, boolean linear, double entropyBits) {
            this.label = label;
            this.salt = salt;
            this.spacing = spacing;
            this.separation = separation;
            this.linear = linear;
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
        BlockPos markerPos
    ) {}

    public record DungeonSample(BlockPos spawnerPos, long floorBits, long solidMask) {}

    private final Set<Long> scannedChunks = ConcurrentHashMap.newKeySet();
    private final Set<String> recordedRegions = ConcurrentHashMap.newKeySet();
    private final List<StructurePiece> structures = new CopyOnWriteArrayList<>();
    private final List<DungeonSample> dungeons = new CopyOnWriteArrayList<>();
    private final AtomicBoolean solverRunning = new AtomicBoolean(false);

    private double collectedBits = 0.0;
    private int lastSolverBitTrigger = 0;
    private int tickTimer = 0;

    public SeedCracker() {
        super(AddonTemplate.CATEGORY, "seed-cracker", "SeedCrackerX-style bit-lifting cracker (19-bit leak - 48-bit structure seed - 64-bit world seed).");
    }

    private void clearAllState() {
        scannedChunks.clear();
        recordedRegions.clear();
        structures.clear();
        dungeons.clear();
        CRACKED_SEED = null;
        collectedBits = 0.0;
        lastSolverBitTrigger = 0;
        if (resetData.get()) resetData.set(false);
    }

    @Override
    public void onActivate() {
        if (CRACKED_SEED == null && structures.isEmpty()) {
            info("SeedCrackerX bit-lifter ready. Explore chunks to gather %.0f+ bits of structure data.", (double) minBitsToCrack.get());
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
            && currentWholeBits >= lastSolverBitTrigger + 8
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

        int bellCount = 0;
        int hayOrPathCount = 0;
        int prismarineCount = 0;
        int darkOakFenceCount = 0;
        int sculkShriekerCount = 0;

        for (int x = 0; x < 16; x += 2) {
            for (int z = 0; z < 16; z += 2) {
                for (int y = minY + 4; y < maxY; y += 2) {
                    pos.set(startX + x, y, startZ + z);
                    Block b = chunk.getBlockState(pos).getBlock();
                    String name = b.toString().toLowerCase(Locale.ROOT);
                    if (name.contains("air") || (name.contains("stone") && !name.contains("sandstone") && !name.contains("bricks") && !name.contains("cobble"))) {
                        continue;
                    }

                    if (name.contains("blue_terracotta")) {
                        String adj = chunk.getBlockState(pos.east()).getBlock().toString().toLowerCase(Locale.ROOT);
                        if (adj.contains("orange_terracotta") || adj.contains("sandstone")) {
                            registerStructure(StructureType.DESERT_PYRAMID, cx, cz, pos.immutable());
                            return;
                        }
                    }

                    if (name.contains("chiseled_stone_bricks")) {
                        String below = chunk.getBlockState(pos.below()).getBlock().toString().toLowerCase(Locale.ROOT);
                        if (below.contains("mossy_cobblestone") && y > 55) {
                            registerStructure(StructureType.JUNGLE_TEMPLE, cx, cz, pos.immutable());
                            return;
                        }
                    }

                    if (name.contains("potted_red_mushroom")) {
                        String below = chunk.getBlockState(pos.below()).getBlock().toString().toLowerCase(Locale.ROOT);
                        if (below.contains("spruce")) {
                            registerStructure(StructureType.SWAMP_HUT, cx, cz, pos.immutable());
                            return;
                        }
                    }

                    if (name.contains("snow_block") && y > 55) {
                        String up = chunk.getBlockState(pos.above()).getBlock().toString().toLowerCase(Locale.ROOT);
                        if (up.contains("white_carpet") || up.contains("red_carpet")) {
                            registerStructure(StructureType.IGLOO, cx, cz, pos.immutable());
                            return;
                        }
                    }

                    if (name.contains("crying_obsidian")) {
                        registerStructure(StructureType.RUINED_PORTAL, cx, cz, pos.immutable());
                        return;
                    }

                    if (name.contains("bell")) {
                        bellCount++;
                    }
                    if (name.contains("dirt_path") || name.contains("hay_block")) {
                        hayOrPathCount++;
                    }

                    if (name.contains("dark_oak_fence")) {
                        darkOakFenceCount++;
                    }

                    if (name.contains("prismarine_bricks") || name.contains("dark_prismarine")) {
                        prismarineCount++;
                    }

                    if (name.contains("reinforced_deepslate")) {
                        sculkShriekerCount += 5;
                    }

                    if (name.contains("spawner") && !name.contains("trial")) {
                        captureDungeonFloor(chunk, pos.immutable());
                    }
                }
            }
        }

        BlockPos centerMarker = new BlockPos(startX + 8, 70, startZ + 8);
        if (bellCount > 0 && hayOrPathCount >= 2) {
            registerStructure(StructureType.VILLAGE, cx, cz, centerMarker);
        } else if (sculkShriekerCount >= 5) {
            registerStructure(StructureType.ANCIENT_CITY, cx, cz, new BlockPos(startX + 8, -45, startZ + 8));
        } else if (prismarineCount >= 8) {
            registerStructure(StructureType.OCEAN_MONUMENT, cx, cz, new BlockPos(startX + 8, 50, startZ + 8));
        } else if (darkOakFenceCount >= 10 && hayOrPathCount == 0) {
            registerStructure(StructureType.PILLAGER_OUTPOST, cx, cz, centerMarker);
        }
    }

    private void registerStructure(StructureType type, int cx, int cz, BlockPos markerPos) {
        int regX = Math.floorDiv(cx, type.spacing);
        int regZ = Math.floorDiv(cz, type.spacing);
        int offX = cx - regX * type.spacing;
        int offZ = cz - regZ * type.spacing;
        int bound = type.spacing - type.separation;

        if (offX < 0 || offX >= bound || offZ < 0 || offZ >= bound) {
            return;
        }

        String regionKey = type.name() + ":" + regX + ":" + regZ;
        if (!recordedRegions.add(regionKey)) {
            return;
        }

        StructurePiece piece = new StructurePiece(type, cx, cz, regX, regZ, offX, offZ, bound, markerPos);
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
        if (snapshot.size() < 4) return;

        solverRunning.set(true);
        info("Starting SeedCrackerX bit-lifter with %d structures (%.1f bits)...", snapshot.size(), collectedBits);

        CompletableFuture.runAsync(() -> {
            long startTime = System.currentTimeMillis();
            try {
                List<StructurePiece> bitLeakers = snapshot.stream()
                    .filter(s -> (s.bound() & 1) == 0)
                    .toList();

                List<Integer> validLower19 = new ArrayList<>();
                for (int low19 = 0; low19 < (1 << 19); low19++) {
                    if (checkLower19Bits(low19, bitLeakers)) {
                        validLower19.add(low19);
                    }
                }

                info("Stage 1 [19-Bit Leak]: Reduced 524,288 lower states -> %d valid 19-bit bases.", validLower19.size());

                if (validLower19.isEmpty()) {
                    warning("0 valid 19-bit states found. Keep exploring or toggle Reset.");
                    return;
                }

                StructurePiece first = snapshot.get(0);
                StructurePiece second = snapshot.get(1);
                List<Long> foundStructureSeeds = Collections.synchronizedList(new ArrayList<>());
                AtomicInteger progress = new AtomicInteger(0);

                IntStream.range(0, 1 << 13).parallel().forEach(highChunk -> {
                    if (foundStructureSeeds.size() >= 4) return;

                    long chunkBase = (long) highChunk << 35;
                    for (long mid = 0; mid < (1L << 16); mid++) {
                        long upperMask = chunkBase | (mid << 19);

                        for (int i = 0; i < validLower19.size(); i++) {
                            long candidate48 = upperMask | validLower19.get(i);

                            if (!matchesStructureExact(candidate48, first)) continue;
                            if (!matchesStructureExact(candidate48, second)) continue;

                            boolean allValid = true;
                            for (int k = 2; k < snapshot.size(); k++) {
                                if (!matchesStructureExact(candidate48, snapshot.get(k))) {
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
                    warning("No 48-bit seed matched all structures (%d ms). Collect 1-2 more structures.", elapsedMs);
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

    private static boolean checkLower19Bits(int low19, List<StructurePiece> leakers) {
        for (int i = 0; i < leakers.size(); i++) {
            StructurePiece s = leakers.get(i);
            int gcdPow2 = Integer.lowestOneBit(s.bound());
            int mask = Math.min(gcdPow2, 4) - 1;
            if (mask <= 0) continue;

            if (s.type().linear) {
                long seed = s.regX() * REGION_X_MULT + s.regZ() * REGION_Z_MULT + low19 + s.type().salt;
                seed = (seed ^ LCG_MULT) & ((1L << 19) - 1);

                seed = (seed * LCG_MULT + LCG_ADD) & ((1L << 19) - 1);
                int lowOffX = (int) (seed >>> 17) & mask;
                if (lowOffX != (s.offX() & mask)) return false;

                seed = (seed * LCG_MULT + LCG_ADD) & ((1L << 19) - 1);
                int lowOffZ = (int) (seed >>> 17) & mask;
                if (lowOffZ != (s.offZ() & mask)) return false;
            }
        }
        return true;
    }

    private static boolean matchesStructureExact(long structureSeed48, StructurePiece s) {
        long seed = s.regX() * REGION_X_MULT + s.regZ() * REGION_Z_MULT + structureSeed48 + s.type().salt;
        seed = (seed ^ LCG_MULT) & LCG_MASK;

        if (s.type().linear) {
            seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
            int offX = nextIntBounded(seed, s.bound());
            if (offX != s.offX()) return false;

            seed = nextSeed(seed, s.bound());
            int offZ = nextIntBounded(seed, s.bound());
            return offZ == s.offZ();
        } else {
            seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
            int x1 = nextIntBounded(seed, s.bound());
            seed = nextSeed(seed, s.bound());
            int x2 = nextIntBounded(seed, s.bound());
            if (((x1 + x2) >>> 1) != s.offX()) return false;

            seed = nextSeed(seed, s.bound());
            int z1 = nextIntBounded(seed, s.bound());
            seed = nextSeed(seed, s.bound());
            int z2 = nextIntBounded(seed, s.bound());
            return ((z1 + z2) >>> 1) == s.offZ();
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

    private static long nextSeed(long currentAdvancedSeed, int prevBound) {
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

    private long lift48To64WorldSeed(long structureSeed48) {
        int low32 = (int) structureSeed48;
        long signExtended = (long) low32;
        if ((signExtended & LCG_MASK) == (structureSeed48 & LCG_MASK)) {
            info("Stage 3 [48->64 Lift]: Detected 32-bit / String-hashed world seed!");
            return signExtended;
        }

        if (!dungeons.isEmpty()) {
            DungeonSample sample = dungeons.get(0);
            for (long upper16 = 0; upper16 < 65536L; upper16++) {
                long candidate64 = (upper16 << 48) | (structureSeed48 & LCG_MASK);
                if (matchesDungeonHeuristic(candidate64, sample)) {
                    info("Stage 3 [48->64 Lift]: Lifted upper 16 bits via Dungeon pattern!");
                    return candidate64;
                }
            }
        }

        info("Stage 3 [48->64 Lift]: Using 48-bit structure seed directly.");
        return structureSeed48;
    }

    private static boolean matchesDungeonHeuristic(long worldSeed64, DungeonSample d) {
        long mixed = worldSeed64 ^ (worldSeed64 >>> 32);
        mixed = (mixed * 0xff51afd7ed558ccdL);
        mixed ^= mixed >>> 33;
        long popSeed = mixed + ((long) (d.spawnerPos().getX() >> 4) * REGION_X_MULT) + ((long) (d.spawnerPos().getZ() >> 4) * REGION_Z_MULT);
        long lcg = (popSeed ^ LCG_MULT) & LCG_MASK;

        int matches = 0;
        int total = 0;
        for (int i = 0; i < 49; i++) {
            if (((d.solidMask() >>> i) & 1L) == 0) continue;
            lcg = (lcg * LCG_MULT + LCG_ADD) & LCG_MASK;
            boolean isMossy = ((lcg >>> 17) % 4) != 0;
            boolean actualMossy = ((d.floorBits() >>> i) & 1L) != 0;
            if (isMossy == actualMossy) matches++;
            total++;
        }
        return total >= 20 && matches == total;
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!renderAnchors.get() || mc.level == null || structures.isEmpty()) return;

        SettingColor line = anchorColor.get();
        SettingColor side = new SettingColor(line.r, line.g, line.b, 45);

        for (StructurePiece piece : structures) {
            BlockPos p = piece.markerPos();
            event.renderer.box(
                p.getX() - 1.5, p.getY() - 1.5, p.getZ() - 1.5,
                p.getX() + 1.5, p.getY() + 1.5, p.getZ() + 1.5,
                side, line, ShapeMode.Both, 0
            );
        }
    }
}
