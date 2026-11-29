package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.fabricmc.loader.api.FabricLoader;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Locale;

public class SeedCracker extends Module {
    public static volatile Long CRACKED_SEED = null;

    public enum RenderMode {
        XRAY("XRAY"),
        ON("ON"),
        OFF("OFF");

        private final String label;
        RenderMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgControls = settings.createGroup("SeedCrackerX Controls");
    private final SettingGroup sgPresets = settings.createGroup("Finder Presets");

    private final Setting<Boolean> autoSendToLocator = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-send-to-locator")
        .description("Automatically sends the cracked seed from SeedCrackerX to Structure Locator.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> scxActive = sgControls.add(new BoolSetting.Builder()
        .name("seedcrackerx-active")
        .description("Enables or pauses SeedCrackerX scanning.")
        .defaultValue(true)
        .onChanged(this::setSeedCrackerXActive)
        .build()
    );

    private final Setting<RenderMode> scxRender = sgControls.add(new EnumSetting.Builder<RenderMode>()
        .name("render-outlines")
        .description("Changes SeedCrackerX ESP render mode (XRAY, ON, OFF).")
        .defaultValue(RenderMode.XRAY)
        .onChanged(this::syncSeedCrackerXRender)
        .build()
    );

    private final Setting<Boolean> scxDebug = sgControls.add(new BoolSetting.Builder()
        .name("debug-mode")
        .description("Toggles SeedCrackerX debug output in chat.")
        .defaultValue(false)
        .onChanged(val -> runScxCommand("cracker debug"))
        .build()
    );

    private final Setting<Boolean> openGuiBtn = sgControls.add(new BoolSetting.Builder()
        .name("open-seedcrackerx-gui")
        .description("Toggle to open SeedCrackerX's full GUI menu (/seedcracker gui).")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                runScxCommand("gui");
                resetToggle(this.openGuiBtnRef());
            }
        })
        .build()
    );

    private final Setting<Boolean> checkBitsBtn = sgControls.add(new BoolSetting.Builder()
        .name("check-collected-bits")
        .description("Toggle to print collected Regular & Liftable bits (/seedcracker data bits).")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                printScxBitsStatus();
                resetToggle(this.checkBitsBtnRef());
            }
        })
        .build()
    );

    private final Setting<Boolean> reloadFindersBtn = sgControls.add(new BoolSetting.Builder()
        .name("reload-loaded-chunks")
        .description("Toggle to rescan nearby loaded chunks for structures (/seedcracker finder reload).")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                runScxCommand("finder reload");
                resetToggle(this.reloadFindersBtnRef());
            }
        })
        .build()
    );

    private final Setting<Boolean> restoreDataBtn = sgControls.add(new BoolSetting.Builder()
        .name("restore-saved-bits")
        .description("Toggle to restore previously saved structure bits (/seedcracker data restore).")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                runScxCommand("data restore");
                resetToggle(this.restoreDataBtnRef());
            }
        })
        .build()
    );

    private final Setting<Boolean> clearDataBtn = sgControls.add(new BoolSetting.Builder()
        .name("clear-collected-data")
        .description("Toggle to wipe all SeedCrackerX structure bits (/seedcracker data clear).")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                CRACKED_SEED = null;
                runScxCommand("data clear");
                resetToggle(this.clearDataBtnRef());
            }
        })
        .build()
    );

    private final Setting<Boolean> applyModernPresetBtn = sgPresets.add(new BoolSetting.Builder()
        .name("apply-checklist-preset")
        .description("Enables Igloo, Desert Pyramid, Jungle Temple, Swamp Hut, Shipwreck, Outpost, Monument & Dungeon, and disables outdated pre-1.18 decorators.")
        .defaultValue(false)
        .onChanged(val -> {
            if (val) {
                applyChecklistPreset();
                resetToggle(this.applyModernPresetBtnRef());
            }
        })
        .build()
    );

    private int pollTimer = 0;

    public SeedCracker() {
        super(AddonTemplate.CATEGORY, "seed-cracker", "Manages SeedCrackerX inside the Meteor menu and syncs cracked seeds to Structure Locator.");
    }

    private Setting<Boolean> openGuiBtnRef() { return openGuiBtn; }
    private Setting<Boolean> checkBitsBtnRef() { return checkBitsBtn; }
    private Setting<Boolean> reloadFindersBtnRef() { return reloadFindersBtn; }
    private Setting<Boolean> restoreDataBtnRef() { return restoreDataBtn; }
    private Setting<Boolean> clearDataBtnRef() { return clearDataBtn; }
    private Setting<Boolean> applyModernPresetBtnRef() { return applyModernPresetBtn; }

    private void resetToggle(Setting<Boolean> setting) {
        if (setting != null && setting.get()) setting.set(false);
    }

    public boolean shouldAutoSendToLocator() {
        return autoSendToLocator.get();
    }

    public static boolean isSeedCrackerXLoaded() {
        return FabricLoader.getInstance().isModLoaded("seedcrackerx");
    }

    @Override
    public void onActivate() {
        if (!isSeedCrackerXLoaded()) {
            warning("SeedCrackerX is not loaded! Make sure seedcrackerX.jar is in .minecraft/mods/.");
            return;
        }
        setSeedCrackerXActive(true);
        info("SeedCrackerX active and linked to Meteor! Use module settings to manage GUI, bits, chunk reloads, and presets.");
    }

    @Override
    public void onDeactivate() {
        if (isSeedCrackerXLoaded()) {
            setSeedCrackerXActive(false);
        }
    }

    @Override
    public String getInfoString() {
        if (CRACKED_SEED != null) return "Seed: " + CRACKED_SEED;
        if (!isSeedCrackerXLoaded()) return "Missing Mod";
        String bits = readScxBits();
        return bits != null ? bits : "Active";
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null || !isSeedCrackerXLoaded()) return;

        pollTimer++;
        if (pollTimer >= 40) {
            pollTimer = 0;
            pollSeedCrackerXTimeMachine();
        }
    }

    private void runScxCommand(String args) {
        if (mc.player == null || !isSeedCrackerXLoaded()) return;
        ChatUtils.sendPlayerMsg("/seedcracker " + args);
    }

    private void printScxBitsStatus() {
        String bits = readScxBits();
        if (bits != null) {
            info("SeedCrackerX Bits: %s", bits);
        }
        runScxCommand("data bits");
    }

    private void setSeedCrackerXActive(boolean active) {
        if (!isSeedCrackerXLoaded()) return;
        try {
            Class<?> cfgClass = Class.forName("kaptainwutax.seedcrackerX.config.Config");
            Object cfg = cfgClass.getMethod("get").invoke(null);
            cfgClass.getField("active").setBoolean(cfg, active);
            cfgClass.getMethod("save").invoke(null);
        } catch (Throwable ignored) {
        }
    }

    private void syncSeedCrackerXRender(RenderMode mode) {
        if (!isSeedCrackerXLoaded()) return;
        try {
            Class<?> cfgClass = Class.forName("kaptainwutax.seedcrackerX.config.Config");
            Object cfg = cfgClass.getMethod("get").invoke(null);
            Field renderField = cfgClass.getField("render");
            for (Object constant : renderField.getType().getEnumConstants()) {
                if (constant.toString().equalsIgnoreCase(mode.name())) {
                    renderField.set(cfg, constant);
                    cfgClass.getMethod("save").invoke(null);
                    return;
                }
            }
        } catch (Throwable ignored) {
            runScxCommand("render outlines " + mode.name());
        }
    }

    private void applyChecklistPreset() {
        if (!isSeedCrackerXLoaded()) return;
        try {
            Class<?> cfgClass = Class.forName("kaptainwutax.seedcrackerX.config.Config");
            Object cfg = cfgClass.getMethod("get").invoke(null);

            setFeatureToggle(cfg, "emeraldOre", false);
            setFeatureToggle(cfg, "endGateway", false);
            setFeatureToggle(cfg, "biomes", false);
            setFeatureToggle(cfg, "desertWell", false);
            setFeatureToggle(cfg, "warpedFungus", false);

            setFeatureToggle(cfg, "igloo", true);
            setFeatureToggle(cfg, "desertTemple", true);
            setFeatureToggle(cfg, "jungleTemple", true);
            setFeatureToggle(cfg, "swampHut", true);
            setFeatureToggle(cfg, "shipwreck", true);
            setFeatureToggle(cfg, "pillagerOutpost", true);
            setFeatureToggle(cfg, "oceanMonument", true);
            setFeatureToggle(cfg, "dungeon", true);

            cfgClass.getMethod("save").invoke(null);
            info("Applied 8-Structure Checklist Preset to SeedCrackerX!");
            runScxCommand("finder reload");
        } catch (Throwable t) {
            runScxCommand("gui");
        }
    }

    private void setFeatureToggle(Object cfg, String fieldName, boolean enabled) {
        try {
            Field f = cfg.getClass().getField(fieldName);
            Object target = f.get(cfg);
            if (target instanceof Boolean) {
                f.setBoolean(cfg, enabled);
            } else if (target != null) {
                Method m = target.getClass().getMethod("set", boolean.class);
                m.invoke(target, enabled);
            }
        } catch (Throwable ignored) {
        }
    }

    private String readScxBits() {
        try {
            Class<?> scClass = Class.forName("kaptainwutax.seedcrackerX.SeedCracker");
            Object instance = scClass.getMethod("get").invoke(null);
            Object storage = scClass.getMethod("getDataStorage").invoke(instance);
            double base = ((Number) storage.getClass().getMethod("getBaseBits").invoke(storage)).doubleValue();
            double wanted = ((Number) storage.getClass().getMethod("getWantedBits").invoke(storage)).doubleValue();
            return String.format(Locale.ROOT, "%.0f/%.0fb", base, wanted);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void pollSeedCrackerXTimeMachine() {
        if (CRACKED_SEED != null) return;
        try {
            Class<?> scClass = Class.forName("kaptainwutax.seedcrackerX.SeedCracker");
            Object instance = scClass.getMethod("get").invoke(null);
            Object storage = scClass.getMethod("getDataStorage").invoke(instance);
            Field tmField = storage.getClass().getDeclaredField("timeMachine");
            tmField.setAccessible(true);
            Object tm = tmField.get(storage);
            if (tm == null) return;

            Field wsField = tm.getClass().getDeclaredField("worldSeeds");
            wsField.setAccessible(true);
            Collection<?> seeds = (Collection<?>) wsField.get(tm);
            if (seeds != null && seeds.size() == 1) {
                Object first = seeds.iterator().next();
                if (first instanceof Number n) {
                    long seed = n.longValue();
                    CRACKED_SEED = seed;
                    info("Cracked World Seed synced from SeedCrackerX: %d", seed);
                    if (autoSendToLocator.get()) {
                        StructureLocator locator = Modules.get().get(StructureLocator.class);
                        if (locator != null) locator.setSeed(seed);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
