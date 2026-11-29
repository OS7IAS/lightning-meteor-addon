package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixin.PlayerMoveC2SPacketAccessor;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.math.Vec3d;

public class CreativeFlight extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAntiKick = settings.createGroup("Anti-Kick");

    // General Settings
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

    // Anti-Kick Settings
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

        previousFlySpeed = mc.player.getAbilities().getFlySpeed();
        mc.player.getAbilities().allowFlying = true;
        mc.player.getAbilities().flying = true;
        mc.player.getAbilities().setFlySpeed(speed.get().floatValue());
        antiKickTimer = 0;
    }

    @Override
    public void onDeactivate() {
        if (mc.player == null) return;

        mc.player.getAbilities().setFlySpeed(previousFlySpeed);

        // Only revoke flight if the player isn't actually in Creative or Spectator mode
        if (!mc.player.isCreative() && !mc.player.isSpectator()) {
            mc.player.getAbilities().allowFlying = false;
            mc.player.getAbilities().flying = false;
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        // Enforce flight state and speed continuously
        mc.player.getAbilities().allowFlying = true;
        mc.player.getAbilities().setFlySpeed(speed.get().floatValue());

        // Optional vertical speed scaling
        if (verticalSpeedMatch.get() && mc.player.getAbilities().flying) {
            Vec3d vel = mc.player.getVelocity();
            double multiplier = speed.get() / 0.05;
            if (mc.options.jumpKey.isPressed()) {
                mc.player.setVelocity(vel.x, 0.42 * multiplier, vel.z);
            } else if (mc.options.sneakKey.isPressed()) {
                mc.player.setVelocity(vel.x, -0.42 * multiplier, vel.z);
            }
        }

        // Anti-Kick Logic: Vanilla servers kick after 80 ticks of floating without downward movement
        if (antiKick.get() && mc.player.getAbilities().flying) {
            antiKickTimer++;
            if (antiKickTimer >= antiKickDelay.get()) {
                antiKickTimer = 0;
                // Slightly nudge position downward if air is beneath the player
                if (mc.world.isAir(mc.player.getBlockPos().down())) {
                    mc.player.setPosition(mc.player.getX(), mc.player.getY() - 0.04, mc.player.getZ());
                }
            }
        }
    }

    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        if (!antiKick.get() || mc.player == null) return;

        // Spoof onGround flag occasionally if falling slowly to reset server-side floatingTickCount
        if (event.packet instanceof PlayerMoveC2SPacket packet && antiKickTimer == 0) {
            ((PlayerMoveC2SPacketAccessor) packet).setOnGround(false);
        }
    }
}
