package com.example.addon;

import com.example.addon.modules.SeedCracker;
import com.example.addon.modules.StructureLocator;
import kaptainwutax.seedcrackerX.api.SeedCrackerAPI;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.network.chat.Component;

public class SeedCrackerXBridge implements SeedCrackerAPI {
    @Override
    public void pushWorldSeed(long seed) {
        SeedCracker.CRACKED_SEED = seed;
        AddonTemplate.LOG.info("[SeedCrackerXBridge] Received cracked world seed from SeedCrackerX: {}", seed);

        Modules modules = Modules.get();
        if (modules != null) {
            SeedCracker crackerMod = modules.get(SeedCracker.class);
            StructureLocator locatorMod = modules.get(StructureLocator.class);

            if (locatorMod != null && (crackerMod == null || crackerMod.shouldAutoSendToLocator())) {
                locatorMod.setSeed(seed);
            }
        }

        ChatUtils.sendMsg(Component.literal("§a[SeedCrackerX -> Meteor] Cracked World Seed: §e" + seed + " §a(Synced to Structure Locator!)"));
    }
}
package kaptainwutax.seedcrackerX.api;

public interface SeedCrackerAPI {
    void pushWorldSeed(long seed);
}
