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
        .defaultValue(7)
        .min(3)
        .max(14)
        .sliderRange(4, 12)
        .build()
    );

    private final Setting<Integer> minLiftableBits = sgGeneral.add(new IntSetting.Builder()
        .name("min-liftable-bits")
        .description("Minimum liftable bits required before Stage 1 (19-bit lower sieve) runs. SeedCrackerX default is 32-40.")
        .defaultValue(32)
        .min(18)
        .max(54)
        .sliderRange(26, 45)
        .build()
    );

    private final Setting<Integer> minTotalBits = sgGeneral.add(new IntSetting.Builder()
        .name("min-regular-bits")
        .description("Minimum regular structure bits required to uniquely verify the 48-bit structure seed.")
        .defaultValue(32)
        .min(18)
        .max(54)
        .sliderRange(26, 45)
        .build()
    );

    private final Setting<Boolean> autoSendToLocator = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-send-to-locator")
        .description("Automatically sends the cracked seed to Structure Locator.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> showChecklistStatus = sgGeneral.add(new BoolSetting.Builder()
        .name("print-checklist-progress")
        .description("Toggle on to print your current Regular Bits, Liftable Bits, and Dungeon count in chat.")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                printChecklistSummary();
                resetToggleSilently();
            }
        })
        .build()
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
        })
        .build()
    );

    // Individual Checklist Toggles
    private final Setting<Boolean> detectIgloo = sgChecklist.add(new BoolSetting.Builder()
        .name("igloo")
        .description("Igloo — 9 regular & 9 liftable bits.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectDesertPyramid = sgChecklist.add(new BoolSetting.Builder()
        .name("desert-pyramid")
        .description("Desert Pyramid — 9 regular & 9 liftable bits.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectJungleTemple = sgChecklist.add(new BoolSetting.Builder()
        .name("jungle-temple")
        .description("Jungle Temple — 9 regular & 9 liftable bits.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectSwampHut = sgChecklist.add(new BoolSetting.Builder()
        .name("swamp-hut")
        .description("Swamp Hut (Witch Hut) — 9 regular & 9 liftable bits.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectShipwreck = sgChecklist.add(new BoolSetting.Builder()
        .name("shipwreck")
        .description("Shipwreck — 8 regular & 8 liftable bits.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectPillagerOutpost = sgChecklist.add(new BoolSetting.Builder()
        .name("pillager-outpost")
        .description("Pillager Outpost — 9 liftable bits only.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectOceanMonument = sgChecklist.add(new BoolSetting.Builder()
        .name("ocean-monument")
        .description("Ocean Monument — 9 regular bits only.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detectDungeon = sgChecklist.add(new BoolSetting.Builder()
        .name("dungeon-monster-room")
        .description("Dungeon (Monster Room) — Narrows 48-bit structure seed to exact 64-bit world seed.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderAnchors = sgRender.add(new BoolSetting.Builder()
        .name("highlight-anchors")
        .description("Draws 3D ESP boxes on detected checklist structures and dungeons.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> anchorColor = sgRender.add(new ColorSetting.Builder()
        .name("structure-color")
        .description("Color of detected structure origin boxes.")
        .defaultValue(new SettingColor(50, 255, 120, 200))
        .build()
    );

    private final Setting<SettingColor> dungeonColor = sgRender.add(new ColorSetting.Builder()
        .name("dungeon-color")
        .description("Color of detected Monster Room spawners.")
        .defaultValue(new SettingColor(255, 170, 0, 220))
        .build()
    );

    private static final long LCG_MULT = 0x5DEECE66DL;
    private static final long LCG_ADD = 0xBL;
    private static final long LCG_MASK = (1L << 48) - 1;
    private static final long REGION_X_MULT = 341873128712L;
    private static final long REGION_Z_MULT = 132897987541L;

    /**
     * Exact SeedCrackerX Checklist Definitions:
     * - Igloo:            9 regular & 9 liftable bits (bound = 24 = 8 * 3 -> mod 8 lower bit leak)
     * - Desert Pyramid:   9 regular & 9 liftable bits (bound = 24 = 8 * 3 -> mod 8 lower bit leak)
     * - Jungle Temple:    9 regular & 9 liftable bits (bound = 24 = 8 * 3 -> mod 8 lower bit leak)
     * - Swamp Hut:        9 regular & 9 liftable bits (bound = 24 = 8 * 3 -> mod 8 lower bit leak)
     * - Shipwreck:        8 regular & 8 liftable bits (bound = 20 = 4 * 5 -> mod 4 lower bit leak)
     * - Pillager Outpost: 0 regular & 9 liftable bits (liftable bits only)
     * - Ocean Monument:   9 regular & 0 liftable bits (bound = 27 odd + triangular -> regular bits only)
     */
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

        ChecklistStructure(
            String label,
            long salt,
            int spacing,
            int separation,
            boolean linear,
            int regularBits,
            int liftableBits,
            int chunkTolerance
        ) {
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

    public record StructureObservation(
        ChecklistStructure type,
        int chunkX,
        int chunkZ,
        int regX,
        int regZ,
        int offX,
        int offZ,
        int bound,
        BlockPos markerPos
    ) {}

    public record DungeonObservation(
        BlockPos spawnerPos,
        long mossyBits,
        long cobbleMask,
        int floorTileCount
    ) {}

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
