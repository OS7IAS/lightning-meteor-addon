package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixin.PlayerMoveC2SPacketAccessor;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.phys.Vec3;

public class CreativeFlight extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAntiKick = settings.createGroup("Anti-Kick");

    private final Setting<Double> speed = sgGeneral.add(new DoubleSetting.Builder()
        .name("speed")
        .description("Creative flight movement speed.")
        .defaultValue(0.05)
        .min(0.01)
        .max(5.0)
        .sliderRange(0.01, 1.0)
        .build()
    );

    private final Setting<Boolean> verticalSpeedMatch = sgGeneral.add(new BooleanSetting.Builder()
        .name("vertical-speed-match")
        .description("Scales vertical ascent/descent speed proportionally with horizontal flight speed.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> antiKick = sgAntiKick.add(new BooleanSetting.Builder()
        .name("anti-kick")
        .description("Periodically simulates downward motion to bypass vanilla flight kick timers.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> antiKickDelay = sgAntiKick.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks between anti-kick downward micro-drops (20 ticks = 1 second).")
        .defaultValue(40)
        .min(10)
        .max(80)
        .sliderRange(10, 80)
        .visible(antiKick::get)
        .build()
    );

    private float previousFlySpeed = 0.05f;
    private int antiKickTimer = 0;

    public CreativeFlight() {
        super(AddonTemplate.CATEGORY, "creative-flight", "Enables vanilla creative flight with customizable speed and anti-kick.");
    }

    @Override
    public void onActivate() {
        if (mc.player == null) return;

        previousFlySpeed = mc.player.getAbilities().getFlyingSpeed();
        mc.player.getAbilities().mayfly = true;
        mc.player.getAbilities().flying = true;
        mc.player.getAbilities().setFlyingSpeed(speed.get().floatValue());
        antiKickTimer = 0;
    }

    @Override
    public void onDeactivate() {
        if (mc.player == null) return;

        mc.player.getAbilities().setFlyingSpeed(previousFlySpeed);

        if (!mc.player.isCreative() && !mc.player.isSpectator()) {
            mc.player.getAbilities().mayfly = false;
            mc.player.getAbilities().flying = false;
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null) return;

        mc.player.getAbilities().mayfly = true;
        mc.player.getAbilities().setFlyingSpeed(speed.get().floatValue());

        if (verticalSpeedMatch.get() && mc.player.getAbilities().flying) {
            Vec3 vel = mc.player.getDeltaMovement();
            double multiplier = speed.get() / 0.05;
            if (mc.options.keyJump.isDown()) {
                mc.player.setDeltaMovement(vel.x, 0.42 * multiplier, vel.z);
            } else if (mc.options.keyShift.isDown()) {
                mc.player.setDeltaMovement(vel.x, -0.42 * multiplier, vel.z);
            }
        }

        if (antiKick.get() && mc.player.getAbilities().flying) {
            antiKickTimer++;
            if (antiKickTimer >= antiKickDelay.get()) {
                antiKickTimer = 0;
                if (mc.level.isEmptyBlock(mc.player.blockPosition().below())) {
                    mc.player.setPos(mc.player.getX(), mc.player.getY() - 0.04, mc.player.getZ());
                }
            }
        }
    }

    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        if (!antiKick.get() || mc.player == null) return;

        if (event.packet instanceof ServerboundMovePlayerPacket packet && antiKickTimer == 0) {
            ((PlayerMoveC2SPacketAccessor) packet).meteor$setOnGround(false);
        }
    }
}
