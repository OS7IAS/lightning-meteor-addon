package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.BaritoneUtils;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class StructureLocator extends Module {
    public enum TargetStructure {
        STRONGHOLD("Stronghold", 0L, 0, 0),
        ANCIENT_CITY("Ancient City", 20083232L, 24, 8),
        VILLAGE("Village", 10387312L, 34, 8),
        DESERT_PYRAMID("Desert Pyramid", 14357617L, 32, 8),
        JUNGLE_TEMPLE("Jungle Temple", 14357619L, 32, 8),
        MANSION("Woodland Mansion", 10387319L, 80, 20),
        MONUMENT("Ocean Monument", 10387313L, 32, 5),
        TRIAL_CHAMBERS("Trial Chambers", 94251327L, 34, 12),
        NETHER_FORTRESS("Nether Fortress", 30084232L, 27, 4),
        BASTION_REMNANT("Bastion Remnant", 30084232L, 27, 4),
        END_CITY("End City", 10387313L, 20, 11);

        public final String label;
        public final long salt;
        public final int spacing;
        public final int separation;

        TargetStructure(String label, long salt, int spacing, int separation) {
            this.label = label;
            this.salt = salt;
            this.spacing = spacing;
            this.separation = separation;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgBaritone = settings.createGroup("Baritone Navigation");
    private final SettingGroup sgRender = settings.createGroup("Render");

    private final Setting<String> seedInput = sgGeneral.add(new StringSetting.Builder()
        .name("world-seed")
        .description("World seed (automatically filled by SeedCracker, or paste manually).")
        .defaultValue("0")
        .onChanged(val -> recalculateNearest())
        .build()
    );

    private final Setting<TargetStructure> targetStructure = sgGeneral.add(new EnumSetting.Builder<TargetStructure>()
        .name("structure")
        .description("Which structure type to locate from the seed.")
        .defaultValue(TargetStructure.STRONGHOLD)
        .onChanged(val -> recalculateNearest())
        .build()
    );

    private final Setting<Integer> searchRegions = sgGeneral.add(new IntSetting.Builder()
        .name("search-regions")
        .description("How many structure regions around the player to search.")
        .defaultValue(8)
        .min(2)
        .max(24)
        .sliderRange(2, 16)
        .onChanged(val -> recalculateNearest())
        .build()
    );

    private final Setting<Boolean> baritoneWalk = sgBaritone.add(new BoolSetting.Builder()
        .name("baritone-walk")
        .description("Automatically commands Baritone to walk to the located structure.")
        .defaultValue(false)
        .onChanged(enabled -> {
            if (enabled) navigateToNearest();
            else stopBaritone();
        })
        .build()
    );

    private final Setting<Boolean> useChatCommandFallback = sgBaritone.add(new BoolSetting.Builder()
        .name("chat-command-fallback")
        .description("Sends #goto X Z in chat if Meteor's internal Baritone API is unavailable.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> beaconColor = sgRender.add(new ColorSetting.Builder()
        .name("beacon-color")
        .description("Color of the 3D beacon column and tracer line to the structure.")
        .defaultValue(new SettingColor(255, 50, 200, 220))
        .build()
    );

    private final Setting<Boolean> tracers = sgRender.add(new BoolSetting.Builder()
        .name("tracers")
        .description("Draws a tracer line to the nearest located structure.")
        .defaultValue(true)
        .build()
    );

    private static final long LCG_MULT = 0x5DEECE66DL;
    private static final long LCG_ADD = 0xBL;
    private static final long LCG_MASK = (1L << 48) - 1;

    private BlockPos nearestStructurePos = null;
    private int lastPlayerChunkX = Integer.MAX_VALUE;
    private int lastPlayerChunkZ = Integer.MAX_VALUE;

    public StructureLocator() {
        super(AddonTemplate.CATEGORY, "structure-locator", "Locates structures from the world seed and walks to them using Baritone.");
    }

    public void setSeed(long seed) {
        seedInput.set(Long.toString(seed));
        recalculateNearest();
    }

    @Override
    public void onActivate() {
        if (SeedCracker.CRACKED_SEED != null && seedInput.get().equals("0")) {
            seedInput.set(Long.toString(SeedCracker.CRACKED_SEED));
        }

        recalculateNearest();

        if (nearestStructurePos != null) {
            info("Located nearest %s at X: %d, Z: %d", targetStructure.get().label, nearestStructurePos.getX(), nearestStructurePos.getZ());
            if (baritoneWalk.get()) {
                navigateToNearest();
            }
        }
    }

    @Override
    public void onDeactivate() {
        if (baritoneWalk.get()) {
            stopBaritone();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null) return;

        int pcx = mc.player.chunkPosition().x();
        int pcz = mc.player.chunkPosition().z();

        if (Math.abs(pcx - lastPlayerChunkX) > 16 || Math.abs(pcz - lastPlayerChunkZ) > 16) {
            lastPlayerChunkX = pcx;
            lastPlayerChunkZ = pcz;
            recalculateNearest();
        }
    }

    public void recalculateNearest() {
        if (mc.player == null) return;

        long seed;
        try {
            seed = Long.parseLong(seedInput.get().trim());
        } catch (NumberFormatException e) {
            seed = seedInput.get().trim().hashCode();
        }

        TargetStructure struct = targetStructure.get();
        List<BlockPos> candidates = new ArrayList<>();

        if (struct == TargetStructure.STRONGHOLD) {
            candidates.addAll(predictStrongholdRing(seed, 3, 1408, 2688));
            candidates.addAll(predictStrongholdRing(seed, 6, 4480, 5760));
            candidates.addAll(predictStrongholdRing(seed, 10, 7552, 8832));
        } else {
            int pRegX = Math.floorDiv(mc.player.chunkPosition().x(), struct.spacing);
            int pRegZ = Math.floorDiv(mc.player.chunkPosition().z(), struct.spacing);
            int r = searchRegions.get();

            for (int rx = pRegX - r; rx <= pRegX + r; rx++) {
                for (int rz = pRegZ - r; rz <= pRegZ + r; rz++) {
                    BlockPos pos = getRegionStructurePos(seed, rx, rz, struct);
                    if (pos != null) {
                        candidates.add(pos);
                    }
                }
            }
        }

        nearestStructurePos = candidates.stream()
            .min(Comparator.comparingDouble(p -> mc.player.distanceToSqr(p.getX(), mc.player.getY(), p.getZ())))
            .orElse(null);
    }

    private BlockPos getRegionStructurePos(long worldSeed, int regX, int regZ, TargetStructure struct) {
        int bound = struct.spacing - struct.separation;
        long seed = (long) regX * 341873128712L + (long) regZ * 132897987541L + worldSeed + struct.salt;
        seed = (seed ^ LCG_MULT) & LCG_MASK;

        seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
        int offX = (int) ((seed >>> 17) % bound);

        seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
        int offZ = (int) ((seed >>> 17) % bound);

        int chunkX = regX * struct.spacing + offX;
        int chunkZ = regZ * struct.spacing + offZ;
        return new BlockPos((chunkX << 4) + 8, 64, (chunkZ << 4) + 8);
    }

    private List<BlockPos> predictStrongholdRing(long worldSeed, int count, int minDist, int maxDist) {
        List<BlockPos> ring = new ArrayList<>();
        long seed = (worldSeed ^ LCG_MULT) & LCG_MASK;

        seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
        double angle = ((seed >>> 16) / (double) (1L << 32)) * Math.PI * 2.0;

        for (int i = 0; i < count; i++) {
            seed = (seed * LCG_MULT + LCG_ADD) & LCG_MASK;
            double distFactor = (seed >>> 16) / (double) (1L << 32);
            double dist = minDist + distFactor * (maxDist - minDist);

            int chunkX = (int) Math.round(Math.cos(angle) * dist / 16.0);
            int chunkZ = (int) Math.round(Math.sin(angle) * dist / 16.0);
            ring.add(new BlockPos((chunkX << 4) + 4, 32, (chunkZ << 4) + 4));

            angle += (Math.PI * 2.0) / count;
        }
        return ring;
    }

    public void navigateToNearest() {
        if (mc.player == null) return;

        if (nearestStructurePos == null) {
            recalculateNearest();
        }
        if (nearestStructurePos == null) {
            warning("No structure coordinates available yet. Enter or crack a world seed first.");
            return;
        }

        int x = nearestStructurePos.getX();
        int z = nearestStructurePos.getZ();
        info("Starting Baritone navigation to %s at X: %d, Z: %d", targetStructure.get().label, x, z);

        if (BaritoneUtils.IS_AVAILABLE) {
            try {
                BaritoneUtils.setGoalXZ(x, z);
                return;
            } catch (Throwable ignored) {
                // Fall back to chat command if Baritone API signature differs
            }
        }

        if (useChatCommandFallback.get() && mc.player.connection != null) {
            mc.player.connection.sendChat("#goto " + x + " " + z);
        }
    }

    private void stopBaritone() {
        if (BaritoneUtils.IS_AVAILABLE) {
            try {
                BaritoneUtils.cancelEverything();
                return;
            } catch (Throwable ignored) {
            }
        }

        if (useChatCommandFallback.get() && mc.player != null && mc.player.connection != null) {
            mc.player.connection.sendChat("#stop");
        }
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (mc.player == null || mc.level == null || nearestStructurePos == null) return;

        double x = nearestStructurePos.getX();
        double z = nearestStructurePos.getZ();
        SettingColor color = beaconColor.get();
        SettingColor fill = new SettingColor(color.r, color.g, color.b, 55);

        // Render vertical beacon pillar from bottom to top of world
        event.renderer.box(
            x - 0.5, mc.level.getMinY(), z - 0.5,
            x + 0.5, mc.level.getMaxY(), z + 0.5,
            fill, color, ShapeMode.Both, 0
        );

        if (tracers.get()) {
            event.renderer.line(
                RenderUtils.center.x,
                RenderUtils.center.y,
                RenderUtils.center.z,
                x,
                mc.player.getY() + 1.0,
                z,
                color
            );
        }
    }
}
