package ru.smole.addon.feature;

import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import ru.smole.addon.SmoleAddon;

public class BetterMine extends Module {

    public BetterMine() {
        super(SmoleAddon.CATEGORY, "better-mine", "Feel yourself like superhero");
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public final Setting<Integer> blocks = sgGeneral.add(new IntSetting.Builder()
            .name("blocks")
            .min(1)
            .max(5)
            .sliderRange(1, 5)
            .defaultValue(1)
            .build()
    );

    public final Setting<Double> chance = sgGeneral.add(new DoubleSetting.Builder()
            .name("chance")
            .min(0)
            .max(1)
            .sliderRange(0, 1)
            .defaultValue(0.5)
            .build()
    );

    public final Setting<Boolean> starting = sgGeneral.add(new BoolSetting.Builder()
            .name("starting")
            .defaultValue(true)
            .build());
}
