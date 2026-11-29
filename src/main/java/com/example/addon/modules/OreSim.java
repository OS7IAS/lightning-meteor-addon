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
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.WorldChunk;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class OreSim extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender = settings.createGroup("Render");

    // Target Blocks Configuration
    private final Setting<List<Block>> blocks = sgGeneral.add(new BlockListSetting.Builder()
        .name("blocks")
        .description("Select which blocks to highlight.")
        .defaultValue(
            Blocks.DIAMOND_ORE,
            Blocks.DEEPSLATE_DIAMOND_ORE,
            Blocks.ANCIENT_DEBRIS,
            Blocks.EMERALD_ORE,
            Blocks.DEEPSLATE_EMERALD_ORE
        )
        .build()
    );

    private final Setting<Integer> chunkRadius = sgGeneral.add(new IntSetting.Builder()
        .name("chunk-radius")
        .description("Radius in chunks around the player to scan for target blocks.")
        .defaultValue(4)
        .min(1)
        .max(12)
        .sliderRange(1, 8)
        .build()
    );

    private final Setting<Integer> scanInterval = sgGeneral.add(new IntSetting.Builder()
        .name("scan-interval")
        .description("How often (in ticks) to rescan surrounding chunks.")
        .defaultValue(20)
        .min(5)
        .max(100)
        .sliderRange(5, 60)
        .build()
    );

    // Visual & Color Configuration
    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How the block highlight boxes are rendered.")
        .defaultValue(ShapeMode.Both)
        .build()
    );

    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color")
        .description("The fill color of the highlighted blocks.")
        .defaultValue(new SettingColor(0, 255, 255, 45))
        .build()
    );

    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color")
        .description("The outline color of the highlighted blocks.")
        .defaultValue(new SettingColor(0, 255, 255, 255))
        .build()
    );

    private final Setting<Boolean> tracers = sgRender.add(new BoolSetting.Builder()
        .name("tracers")
        .description("Draws tracer lines from your crosshair to each highlighted block.")
        .defaultValue(false)
        .build()
    );

    private final Set<BlockPos> foundBlocks = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private int tickTimer = 0;

    public OreSim() {
        super(AddonTemplate.CATEGORY, "ore-sim", "Highlights selected blocks/ores through walls with customizable colors.");
    }

    @Override
    public void onActivate() {
        foundBlocks.clear();
        tickTimer = scanInterval.get(); // Trigger immediate scan on activation
    }

    @Override
    public void onDeactivate() {
        foundBlocks.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        tickTimer++;
        if (tickTimer >= scanInterval.get()) {
            tickTimer = 0;
            scanSurroundingChunks();
        }
    }

    private void scanSurroundingChunks() {
        if (mc.player == null || mc.world == null) return;

        List<Block> targetBlocks = blocks.get();
        if (targetBlocks.isEmpty()) {
            foundBlocks.clear();
            return;
        }

        Set<BlockPos> updatedPositions = new HashSet<>();
        ChunkPos playerChunk = mc.player.getChunkPos();
        int radius = chunkRadius.get();
        int minY = mc.world.getBottomY();
        int maxY = mc.world.getTopY();

        BlockPos.Mutable mutablePos = new BlockPos.Mutable();

        for (int cx = playerChunk.x - radius; cx <= playerChunk.x + radius; cx++) {
            for (int cz = playerChunk.z - radius; cz <= playerChunk.z + radius; cz++) {
                if (!mc.world.isChunkLoaded(cx, cz)) continue;

                WorldChunk chunk = mc.world.getChunk(cx, cz);
                int startX = chunk.getPos().getStartX();
                int startZ = chunk.getPos().getStartZ();

                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        for (int y = minY; y < maxY; y++) {
                            mutablePos.set(startX + x, y, startZ + z);
                            BlockState state = chunk.getBlockState(mutablePos);

                            if (!state.isAir() && targetBlocks.contains(state.getBlock())) {
                                updatedPositions.add(mutablePos.toImmutable());
                            }
                        }
                    }
                }
            }
        }

        foundBlocks.clear();
        foundBlocks.addAll(updatedPositions);
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (mc.player == null || mc.world == null || foundBlocks.isEmpty()) return;

        for (BlockPos pos : foundBlocks) {
            // Verify block wasn't mined since last scan
            if (!blocks.get().contains(mc.world.getBlockState(pos).getBlock())) {
                continue;
            }

            // Render 3D ESP Box
            event.renderer.box(
                pos,
                sideColor.get(),
                lineColor.get(),
                shapeMode.get(),
                0
            );

            // Render optional Tracer line
            if (tracers.get()) {
                event.renderer.line(
                    RenderUtils.center.x,
                    RenderUtils.center.y,
                    RenderUtils.center.z,
                    pos.getX() + 0.5,
                    pos.getY() + 0.5,
                    pos.getZ() + 0.5,
                    lineColor.get()
                );
            }
        }
    }
}
