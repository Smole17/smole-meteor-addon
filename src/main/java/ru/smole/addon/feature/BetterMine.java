package ru.smole.addon.feature;

import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import ru.smole.addon.SmoleAddon;

/**
 * Breaks the blocks that come free alongside an instant-mine hit — the ones the
 * reach ray passes through that the held tool also one-shots.
 *
 * <p>The packets are written by {@code mixin.network.ClientPlayerInteractionManagerMixin},
 * which sends one {@code START_DESTROY_BLOCK} per extra block and nothing else.
 * There used to be a {@code starting} setting here, gating a start packet in front of
 * a finish packet; the pair is precisely what GrimAC's {@code AirLiquidBreak} reports
 * as {@code block=air, type=FINISHED_DIGGING}, and there is no configuration of it
 * that does not flag, so the knob and the finish packet are both gone. See
 * {@code sendExtraBreaks} in that mixin for the full reasoning.
 */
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
}
