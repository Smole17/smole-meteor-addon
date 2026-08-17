package ru.smole.addon.feature.boss;

import java.util.ArrayList;
import java.util.List;

import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.hud.Hud;
import meteordevelopment.meteorclient.systems.hud.HudElement;
import meteordevelopment.meteorclient.systems.hud.HudElementInfo;
import meteordevelopment.meteorclient.systems.hud.HudRenderer;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.boss.BossText;

/** Draws the boss respawn list collected by {@link BossTimer}, soonest first. */
public class BossTimerHud extends HudElement {

    public static final HudElementInfo<BossTimerHud> INFO = new HudElementInfo<>(
            SmoleAddon.HUD_GROUP, "boss-timer", "Displays boss respawn timers read off holograms.", BossTimerHud::new);

    private static final String SPAWNED_TEXT = "Появился";

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgColors = settings.createGroup("Colors");
    private final SettingGroup sgScale = settings.createGroup("Scale");
    private final SettingGroup sgBackground = settings.createGroup("Background");

    // General

    private final Setting<String> title = sgGeneral.add(new StringSetting.Builder()
            .name("title")
            .description("Header above the list. Empty hides it.")
            .defaultValue("Боссы")
            .build()
    );

    private final Setting<Integer> maxRows = sgGeneral.add(new IntSetting.Builder()
            .name("max-rows")
            .description("How many bosses to list at most.")
            .defaultValue(10)
            .min(1)
            .sliderRange(1, 30)
            .build()
    );

    private final Setting<Integer> hideAbove = sgGeneral.add(new IntSetting.Builder()
            .name("hide-above-minutes")
            .description("Hides bosses further away than this many minutes. 0 shows all of them.")
            .defaultValue(0)
            .min(0)
            .sliderRange(0, 180)
            .build()
    );

    private final Setting<Integer> columnGap = sgGeneral.add(new IntSetting.Builder()
            .name("column-gap")
            .description("Space between the name and the timer, in pixels.")
            .defaultValue(8)
            .min(0)
            .sliderRange(0, 40)
            .build()
    );

    private final Setting<Boolean> shadow = sgGeneral.add(new BoolSetting.Builder()
            .name("shadow")
            .description("Renders shadow behind text.")
            .defaultValue(true)
            .build()
    );

    // Colors

    private final Setting<SettingColor> titleColor = sgColors.add(new ColorSetting.Builder()
            .name("title-color")
            .description("Color of the header.")
            .defaultValue(new SettingColor(255, 255, 255))
            .build()
    );

    private final Setting<SettingColor> nameColor = sgColors.add(new ColorSetting.Builder()
            .name("name-color")
            .description("Color of the boss name.")
            .defaultValue(new SettingColor(255, 255, 255))
            .build()
    );

    private final Setting<SettingColor> timeColor = sgColors.add(new ColorSetting.Builder()
            .name("time-color")
            .description("Color of a running countdown.")
            .defaultValue(new SettingColor(255, 190, 60))
            .build()
    );

    private final Setting<SettingColor> spawnedColor = sgColors.add(new ColorSetting.Builder()
            .name("spawned-color")
            .description("Color used while a spawned boss is still held in the list.")
            .defaultValue(new SettingColor(85, 255, 85))
            .build()
    );

    // Scale

    private final Setting<Boolean> customScale = sgScale.add(new BoolSetting.Builder()
            .name("custom-scale")
            .description("Applies a custom scale to this hud element.")
            .defaultValue(false)
            .build()
    );

    private final Setting<Double> scale = sgScale.add(new DoubleSetting.Builder()
            .name("scale")
            .description("Custom scale.")
            .visible(customScale::get)
            .defaultValue(1)
            .min(0.5)
            .sliderRange(0.5, 3)
            .build()
    );

    // Background

    private final Setting<Boolean> background = sgBackground.add(new BoolSetting.Builder()
            .name("background")
            .description("Displays background.")
            .defaultValue(false)
            .build()
    );

    private final Setting<SettingColor> backgroundColor = sgBackground.add(new ColorSetting.Builder()
            .name("background-color")
            .description("Color used for the background.")
            .visible(background::get)
            .defaultValue(new SettingColor(25, 25, 25, 50))
            .build()
    );

    private final List<Row> rows = new ArrayList<>();

    private double nameWidth;
    private double valueWidth;

    public BossTimerHud() {
        super(INFO);
    }

    @Override
    public void tick(HudRenderer renderer) {
        rows.clear();
        nameWidth = 0;
        valueWidth = 0;

        collectRows();

        if (rows.isEmpty() && isInEditor()) {
            rows.add(new Row("ЛЕШИЙ", BossText.formatClock(501), timeColor.get()));
            rows.add(new Row("КИКИМОРА", BossText.formatClock(2463), timeColor.get()));
        }

        double height = 0;

        if (hasTitle()) {
            nameWidth = renderer.textWidth(title.get(), shadow.get(), getScale());
            height += renderer.textHeight(shadow.get(), getScale());
        }

        for (Row row : rows) {
            nameWidth = Math.max(nameWidth, renderer.textWidth(row.name(), shadow.get(), getScale()));
            valueWidth = Math.max(valueWidth, renderer.textWidth(row.value(), shadow.get(), getScale()));
            height += renderer.textHeight(shadow.get(), getScale());
        }

        double width = nameWidth + (valueWidth > 0 ? columnGap.get() + valueWidth : 0);
        setSize(width, height);
    }

    @Override
    public void render(HudRenderer renderer) {
        if (background.get()) renderer.quad(x, y, getWidth(), getHeight(), backgroundColor.get());

        double rowY = y;
        double lineHeight = renderer.textHeight(shadow.get(), getScale());

        if (hasTitle()) {
            renderer.text(title.get(), x, rowY, titleColor.get(), shadow.get(), getScale());
            rowY += lineHeight;
        }

        for (Row row : rows) {
            renderer.text(row.name(), x, rowY, nameColor.get(), shadow.get(), getScale());

            double valueX = x + getWidth() - renderer.textWidth(row.value(), shadow.get(), getScale());
            renderer.text(row.value(), valueX, rowY, row.color(), shadow.get(), getScale());

            rowY += lineHeight;
        }
    }

    private void collectRows() {
        BossTimer module = BossTimer.get();
        if (module == null || !module.isActive()) return;

        long now = System.currentTimeMillis();
        long limit = hideAbove.get() * 60L;

        // The store hands the entries over sorted by time left, so the list stays in that order.
        for (BossTimerStore.Entry entry : module.store().snapshot(now)) {
            if (rows.size() >= maxRows.get()) break;

            if (entry.spawned(now)) {
                rows.add(new Row(entry.boss, SPAWNED_TEXT, spawnedColor.get()));
                continue;
            }

            long remaining = entry.remainingSeconds(now);
            if (limit > 0 && remaining > limit) continue;

            rows.add(new Row(entry.boss, BossText.formatClock(remaining), timeColor.get()));
        }
    }

    private boolean hasTitle() {
        return !title.get().isBlank();
    }

    private double getScale() {
        return customScale.get() ? scale.get() : Hud.get().getTextScale();
    }

    private record Row(String name, String value, Color color) {
    }
}
