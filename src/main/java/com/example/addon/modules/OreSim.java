package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class OreSim extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender = settings.createGroup("Render");

    private final Setting<List<Block>> blocks = sgGeneral.add(new BlockListSetting.Builder()
        .name("blocks")
        .description("Select which blocks to highlight.")
        .defaultValue(
            Blocks.DIAMOND_ORE,
            Blocks.DEEPSLATE_DIAMOND_ORE,
            Blocks.ANCIENT_DEBRIS,
            Blocks.EMERALD_ORE,
            Blocks.DEEPSLATE_EMERALD_ORE,
            Blocks.GOLD_ORE,
            Blocks.DEEPSLATE_GOLD_ORE
        )
        .build()
    );

    private final Setting<Integer> chunkRadius = sgGeneral.add(new IntSetting.Builder()
        .name("chunk-radius")
        .description("Radius in chunks around the player to scan.")
        .defaultValue(5)
        .min(1)
        .max(12)
        .sliderRange(1, 10)
        .build()
    );

    private final Setting<Integer> scanInterval = sgGeneral.add(new IntSetting.Builder()
        .name("scan-interval")
        .description("Ticks between background chunk scans.")
        .defaultValue(20)
        .min(5)
        .max(100)
        .sliderRange(5, 60)
        .build()
    );

    private final Setting<Double> maxRenderDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("max-render-distance")
        .description("Maximum distance in blocks to render highlights.")
        .defaultValue(128.0)
        .min(16.0)
        .max(512.0)
        .sliderRange(32.0, 256.0)
        .build()
    );

    private final Setting<Boolean> autoOreColors = sgRender.add(new BoolSetting.Builder()
        .name("auto-ore-colors")
        .description("Automatically color-codes common ores (Diamond = Cyan, Debris = Orange, Emerald = Green, etc.).")
        .defaultValue(true)
        .build()
    );

    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How the block highlight boxes are rendered.")
        .defaultValue(ShapeMode.Both)
        .build()
    );

    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color")
        .description("Default fill color for highlighted blocks.")
        .defaultValue(new SettingColor(0, 255, 255, 45))
        .build()
    );

    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color")
        .description("Default outline color for highlighted blocks.")
        .defaultValue(new SettingColor(0, 255, 255, 255))
        .build()
    );

    private final Setting<Boolean> tracers = sgRender.add(new BoolSetting.Builder()
        .name("tracers")
        .description("Draws tracer lines from your crosshair to each highlighted block.")
        .defaultValue(false)
        .build()
    );

    private final Map<BlockPos, Block> foundBlocks = new ConcurrentHashMap<>();
    private final AtomicBoolean isScanning = new AtomicBoolean(false);
    private int tickTimer = 0;

    public OreSim() {
        super(AddonTemplate.CATEGORY, "ore-sim", "Highlights selected blocks through walls with per-ore colors and async scanning.");
    }

    @Override
    public void onActivate() {
        foundBlocks.clear();
        tickTimer = scanInterval.get();
    }

    @Override
    public void onDeactivate() {
        foundBlocks.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null) return;

        tickTimer++;
        if (tickTimer >= scanInterval.get() && !isScanning.get()) {
            tickTimer = 0;
            startAsyncScan();
        }
    }

    private void startAsyncScan() {
        if (mc.player == null || mc.level == null) return;

        List<Block> targetBlocks = List.copyOf(blocks.get());
        if (targetBlocks.isEmpty()) {
            foundBlocks.clear();
            return;
        }

        ChunkPos playerChunk = mc.player.chunkPosition();
        int radius = chunkRadius.get();
        int minY = mc.level.getMinY();
        int maxY = mc.level.getMaxY();

        Set<LevelChunk> loadedChunks = new HashSet<>();
        for (int cx = playerChunk.x() - radius; cx <= playerChunk.x() + radius; cx++) {
            for (int cz = playerChunk.z() - radius; cz <= playerChunk.z() + radius; cz++) {
                if (mc.level.hasChunk(cx, cz)) {
                    loadedChunks.add(mc.level.getChunk(cx, cz));
                }
            }
        }

        isScanning.set(true);
        CompletableFuture.runAsync(() -> {
            try {
                Map<BlockPos, Block> scanned = new ConcurrentHashMap<>();
                BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();

                for (LevelChunk chunk : loadedChunks) {
                    int startX = chunk.getPos().getMinBlockX();
                    int startZ = chunk.getPos().getMinBlockZ();

                    for (int x = 0; x < 16; x++) {
                        for (int z = 0; z < 16; z++) {
                            for (int y = minY; y < maxY; y++) {
                                mutablePos.set(startX + x, y, startZ + z);
                                BlockState state = chunk.getBlockState(mutablePos);
                                if (!state.isAir() && targetBlocks.contains(state.getBlock())) {
                                    scanned.put(mutablePos.immutable(), state.getBlock());
                                }
                            }
                        }
                    }
                }

                foundBlocks.clear();
                foundBlocks.putAll(scanned);
            } finally {
                isScanning.set(false);
            }
        });
    }

    private SettingColor getBlockLineColor(Block block) {
        if (!autoOreColors.get()) return lineColor.get();

        if (block == Blocks.DIAMOND_ORE || block == Blocks.DEEPSLATE_DIAMOND_ORE) return new SettingColor(0, 235, 255, 255);
        if (block == Blocks.ANCIENT_DEBRIS) return new SettingColor(210, 105, 30, 255);
        if (block == Blocks.EMERALD_ORE || block == Blocks.DEEPSLATE_EMERALD_ORE) return new SettingColor(0, 255, 80, 255);
        if (block == Blocks.GOLD_ORE || block == Blocks.DEEPSLATE_GOLD_ORE || block == Blocks.NETHER_GOLD_ORE) return new SettingColor(255, 215, 0, 255);
        if (block == Blocks.REDSTONE_ORE || block == Blocks.DEEPSLATE_REDSTONE_ORE) return new SettingColor(255, 40, 40, 255);
        if (block == Blocks.LAPIS_ORE || block == Blocks.DEEPSLATE_LAPIS_ORE) return new SettingColor(45, 100, 255, 255);
        if (block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE) return new SettingColor(225, 190, 160, 255);
        if (block == Blocks.COPPER_ORE || block == Blocks.DEEPSLATE_COPPER_ORE) return new SettingColor(235, 125, 65, 255);
        if (block == Blocks.COAL_ORE || block == Blocks.DEEPSLATE_COAL_ORE) return new SettingColor(70, 70, 70, 255);
        if (block == Blocks.NETHER_QUARTZ_ORE) return new SettingColor(240, 240, 240, 255);

        return lineColor.get();
    }

    private SettingColor getBlockSideColor(Block block) {
        SettingColor base = getBlockLineColor(block);
        if (!autoOreColors.get()) return sideColor.get();
        return new SettingColor(base.r, base.g, base.b, sideColor.get().a);
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (mc.player == null || mc.level == null || foundBlocks.isEmpty()) return;

        double maxDistSq = maxRenderDistance.get() * maxRenderDistance.get();
        List<Block> activeTargets = blocks.get();

        for (Map.Entry<BlockPos, Block> entry : foundBlocks.entrySet()) {
            BlockPos pos = entry.getKey();
            if (mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > maxDistSq) continue;

            Block currentBlock = mc.level.getBlockState(pos).getBlock();
            if (!activeTargets.contains(currentBlock)) {
                foundBlocks.remove(pos);
                continue;
            }

            SettingColor sColor = getBlockSideColor(currentBlock);
            SettingColor lColor = getBlockLineColor(currentBlock);

            event.renderer.box(pos, sColor, lColor, shapeMode.get(), 0);

            if (tracers.get()) {
                event.renderer.line(
                    RenderUtils.center.x,
                    RenderUtils.center.y,
                    RenderUtils.center.z,
                    pos.getX() + 0.5,
                    pos.getY() + 0.5,
                    pos.getZ() + 0.5,
                    lColor
                );
            }
        }
    }
}
