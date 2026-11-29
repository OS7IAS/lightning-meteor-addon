package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;

public class AutoClutch extends Module {
    public enum ClutchMode {
        Hotbar("Hotbar"),
        Auto("Auto");

        private final String title;
        ClutchMode(String title) { this.title = title; }
        @Override public String toString() { return title; }
    }

    public enum AutoScanMode {
        Hotbar("Hotbar"),
        Inventory("Inventory");

        private final String title;
        AutoScanMode(String title) { this.title = title; }
        @Override public String toString() { return title; }
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<ClutchMode> mode = sgGeneral.add(new EnumSetting.Builder<ClutchMode>()
        .name("mode")
        .description("Hotbar: clutches using held/fixed slot item. Auto: automatically finds and places a water bucket.")
        .defaultValue(ClutchMode.Auto)
        .build()
    );

    private final Setting<AutoScanMode> autoScanMode = sgGeneral.add(new EnumSetting.Builder<AutoScanMode>()
        .name("auto-scan-mode")
        .description("Hotbar: only scans hotbar. Inventory: scans entire inventory and moves water bucket to hotbar.")
        .defaultValue(AutoScanMode.Inventory)
        .visible(() -> mode.get() == ClutchMode.Auto)
        .build()
    );

    private final Setting<Integer> targetHotbarSlot = sgGeneral.add(new IntSetting.Builder()
        .name("target-hotbar-slot")
        .description("Which hotbar slot (1-9) to move the water bucket into when pulled from your inventory.")
        .defaultValue(9)
        .min(1)
        .max(9)
        .sliderRange(1, 9)
        .visible(() -> mode.get() == ClutchMode.Auto && autoScanMode.get() == AutoScanMode.Inventory)
        .build()
    );

    private final Setting<Boolean> useFixedHotbarSlot = sgGeneral.add(new BoolSetting.Builder()
        .name("use-fixed-slot")
        .description("In Hotbar mode, switch to a specific hotbar slot (1-9) instead of only using your currently held item.")
        .defaultValue(false)
        .visible(() -> mode.get() == ClutchMode.Hotbar)
        .build()
    );

    private final Setting<Integer> hotbarSlot = sgGeneral.add(new IntSetting.Builder()
        .name("hotbar-slot")
        .description("Hotbar slot number (1-9) to use in Hotbar mode.")
        .defaultValue(1)
        .min(1)
        .max(9)
        .sliderRange(1, 9)
        .visible(() -> mode.get() == ClutchMode.Hotbar && useFixedHotbarSlot.get())
        .build()
    );

    private final Setting<Double> minFallDistance = sgGeneral.add(new DoubleSetting.Builder()
        .name("min-fall-distance")
        .description("Minimum fall distance (in blocks) before triggering a clutch.")
        .defaultValue(4.0)
        .min(3.0)
        .max(20.0)
        .sliderRange(3.0, 12.0)
        .build()
    );

    private final Setting<Integer> lookaheadBlocks = sgGeneral.add(new IntSetting.Builder()
        .name("ground-distance")
        .description("How many blocks above the ground to trigger placement.")
        .defaultValue(4)
        .min(2)
        .max(6)
        .sliderRange(2, 6)
        .build()
    );

    private final Setting<Boolean> autoPickup = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-pickup")
        .description("Automatically scoops the placed water back up once you land safely.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> silentRotate = sgGeneral.add(new BoolSetting.Builder()
        .name("server-side-rotate")
        .description("Rotates server-side via packets instead of snapping your camera.")
        .defaultValue(true)
        .build()
    );

    private boolean placedWater = false;
    private int pickupDelayTicks = 0;

    public AutoClutch() {
        super(AddonTemplate.CATEGORY, "auto-clutch", "Automatically MLG clutches using Hotbar or Auto (Hotbar/Inventory) water bucket scan.");
    }

    @Override
    public void onActivate() {
        placedWater = false;
        pickupDelayTicks = 0;
    }

    @Override
    public String getInfoString() {
        if (mode.get() == ClutchMode.Auto) {
            return "Auto:" + autoScanMode.get().toString();
        }
        return mode.get().toString();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;

        if (mc.player.getAbilities().flying || mc.player.isFallFlying() || mc.player.isInWater()) {
            handleAutoPickup();
            return;
        }

        if (placedWater && (mc.player.onGround() || mc.player.isInWater())) {
            handleAutoPickup();
            return;
        }

        if (mc.player.fallDistance < minFallDistance.get() || mc.player.getDeltaMovement().y >= -0.15) {
            return;
        }

        if (mc.level.dimensionType().ultraWarm() && mode.get() == ClutchMode.Auto) {
            return;
        }

        if (mode.get() == ClutchMode.Auto && autoScanMode.get() == AutoScanMode.Inventory) {
            ensureWaterBucketInHotbar();
        }

        BlockPos groundPos = findSolidGroundBelow(lookaheadBlocks.get());
        if (groundPos == null) return;

        if (mode.get() == ClutchMode.Auto) {
            executeAutoWaterClutch(groundPos);
        } else {
            executeHotbarClutch(groundPos);
        }
    }

    private boolean ensureWaterBucketInHotbar() {
        FindItemResult hotbarWater = InvUtils.findInHotbar(Items.WATER_BUCKET);
        if (hotbarWater.found()) return true;

        FindItemResult invWater = InvUtils.find(Items.WATER_BUCKET);
        if (!invWater.found()) return false;

        int destHotbarIndex = targetHotbarSlot.get() - 1;
        InvUtils.move().from(invWater.slot()).toHotbar(destHotbarIndex);
        return true;
    }

    private void executeAutoWaterClutch(BlockPos groundPos) {
        FindItemResult waterBucket = InvUtils.findInHotbar(Items.WATER_BUCKET);

        if (!waterBucket.found() && autoScanMode.get() == AutoScanMode.Inventory) {
            if (ensureWaterBucketInHotbar()) {
                waterBucket = InvUtils.findInHotbar(Items.WATER_BUCKET);
            }
        }

        if (!waterBucket.found()) return;

        InvUtils.swap(waterBucket.slot(), false);
        aimAndUseBucketOrBlock(groundPos, true);
    }

    private void executeHotbarClutch(BlockPos groundPos) {
        if (mc.player == null) return;

        if (useFixedHotbarSlot.get()) {
            InvUtils.swap(hotbarSlot.get() - 1, false);
        }

        ItemStack held = mc.player.getMainHandItem();
        if (held.isEmpty() || !isClutchableItem(held.getItem())) return;

        if (held.getItem() == Items.WATER_BUCKET && mc.level != null && mc.level.dimensionType().ultraWarm()) {
            return;
        }

        boolean isFluidBucket = (held.getItem() == Items.WATER_BUCKET);
        aimAndUseBucketOrBlock(groundPos, isFluidBucket);
    }

    private void aimAndUseBucketOrBlock(BlockPos groundPos, boolean isWaterBucket) {
        if (mc.player == null || mc.gameMode == null) return;

        Runnable action = () -> {
            if (mc.player == null || mc.gameMode == null) return;

            if (!silentRotate.get()) {
                mc.player.setXRot(90.0f);
            }

            Item heldItem = mc.player.getMainHandItem().getItem();
            if (heldItem instanceof BlockItem || heldItem == Items.POWDER_SNOW_BUCKET) {
                Vec3 hitVec = new Vec3(groundPos.getX() + 0.5, groundPos.getY() + 1.0, groundPos.getZ() + 0.5);
                BlockHitResult hitResult = new BlockHitResult(hitVec, Direction.UP, groundPos, false);
                mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hitResult);
                mc.player.swing(InteractionHand.MAIN_HAND);
            } else {
                mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND);
                mc.player.swing(InteractionHand.MAIN_HAND);
            }

            if (isWaterBucket) {
                placedWater = true;
                pickupDelayTicks = 3;
            }
        };

        if (silentRotate.get()) {
            Rotations.rotate(mc.player.getYRot(), 90.0, 100, action);
        } else {
            action.run();
        }
    }

    private void handleAutoPickup() {
        if (!placedWater || mc.player == null || mc.gameMode == null) return;

        if (!autoPickup.get()) {
            placedWater = false;
            return;
        }

        if (pickupDelayTicks > 0) {
            pickupDelayTicks--;
            return;
        }

        FindItemResult emptyBucket = InvUtils.findInHotbar(Items.BUCKET);
        if (emptyBucket.found()) {
            InvUtils.swap(emptyBucket.slot(), false);
            Runnable scoop = () -> {
                if (mc.player == null || mc.gameMode == null) return;
                if (!silentRotate.get()) {
                    mc.player.setXRot(90.0f);
                }
                mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND);
                mc.player.swing(InteractionHand.MAIN_HAND);
            };

            if (silentRotate.get()) {
                Rotations.rotate(mc.player.getYRot(), 90.0, 100, scoop);
            } else {
                scoop.run();
            }
        }

        placedWater = false;
    }

    private BlockPos findSolidGroundBelow(int maxDepth) {
        if (mc.player == null || mc.level == null) return null;

        BlockPos playerPos = mc.player.blockPosition();
        for (int i = 1; i <= maxDepth; i++) {
            BlockPos check = playerPos.below(i);
            BlockState state = mc.level.getBlockState(check);

            String blockName = state.getBlock().toString().toLowerCase(Locale.ROOT);
            if (blockName.contains("water") || blockName.contains("cobweb")) {
                return null;
            }

            if (!state.isAir() && state.blocksMotion()) {
                return check;
            }
        }
        return null;
    }

    private boolean isClutchableItem(Item item) {
        if (item == Items.WATER_BUCKET || item == Items.POWDER_SNOW_BUCKET) return true;
        String name = item.toString().toLowerCase(Locale.ROOT);
        return name.contains("slime_block")
            || name.contains("hay_block")
            || name.contains("cobweb")
            || name.contains("twisting_vines")
            || name.contains("scaffolding");
    }
}
