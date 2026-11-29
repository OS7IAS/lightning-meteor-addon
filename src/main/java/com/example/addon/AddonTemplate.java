package com.example.addon;

import com.example.addon.modules.AutoClutch;
import com.example.addon.modules.CreativeFlight;
import com.example.addon.modules.OreSim;
import com.example.addon.modules.SeedCracker;
import com.example.addon.modules.StructureLocator;
import com.mojang.logging.LogUtils;
import meteordevelopment.meteorclient.addons.GithubRepo;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;

public class AddonTemplate extends MeteorAddon {
    public static final Logger LOG = LogUtils.getLogger();
    public static final Category CATEGORY = new Category("Custom Utility", Items.COMMAND_BLOCK::getDefaultInstance);

    @Override
    public void onInitialize() {
        LOG.info("Initializing Custom Utility Meteor Addon");

        Modules.get().add(new CreativeFlight());
        Modules.get().add(new OreSim());
        Modules.get().add(new SeedCracker());
        Modules.get().add(new StructureLocator());
        Modules.get().add(new AutoClutch());
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(CATEGORY);
    }

    @Override
    public String getPackage() {
        return "com.example.addon";
    }

    @Override
    public GithubRepo getRepo() {
        return new GithubRepo("OS7IAS", "lightning-meteor-addon");
    }
}
