package ru.smole.addon.feature.farm;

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

/** Draws the purchase ranking {@link Farm} collects, shortest payback first. */
public class FarmHud extends HudElement {

    public static final HudElementInfo<FarmHud> INFO = new HudElementInfo<>(
            SmoleAddon.HUD_GROUP, "farm", "Ranks FARM purchases by payback time.", FarmHud::new);

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgColors = settings.createGroup("Colors");
    private final SettingGroup sgScale = settings.createGroup("Scale");
    private final SettingGroup sgBackground = settings.createGroup("Background");

    private final Setting<String> title = sgGeneral.add(new StringSetting.Builder()
            .name("title")
            .description("Header above the list. Empty hides it.")
            .defaultValue("FARM")
            .build()
    );

    private final Setting<Integer> maxRows = sgGeneral.add(new IntSetting.Builder()
            .name("max-rows")
            .description("How many buyable purchases to list.")
            .defaultValue(5)
            .min(1)
            .sliderRange(1, 20)
            .build()
    );

    private final Setting<Integer> maxLockedRows = sgGeneral.add(new IntSetting.Builder()
            .name("max-locked-rows")
            .description("How many locked upgrades to list below. They are a hint about what levelling would open up, so a long list of them crowds out what can actually be bought.")
            .defaultValue(3)
            .min(0)
            .sliderRange(0, 10)
            .build()
    );

    private final Setting<Boolean> showAccount = sgGeneral.add(new BoolSetting.Builder()
            .name("show-account")
            .description("Shows the balance and income line above the list.")
            .defaultValue(true)
            .build()
    );

    private final Setting<Integer> columnGap = sgGeneral.add(new IntSetting.Builder()
            .name("column-gap")
            .description("Space between the two columns, in pixels.")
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

    private final Setting<SettingColor> titleColor = sgColors.add(new ColorSetting.Builder()
            .name("title-color")
            .description("Color of the header and the account line.")
            .defaultValue(new SettingColor(255, 255, 255))
            .build()
    );

    private final Setting<SettingColor> nameColor = sgColors.add(new ColorSetting.Builder()
            .name("name-color")
            .description("Color of a row whose affordability is unknown because the money panel has not been read.")
            .defaultValue(new SettingColor(255, 255, 255))
            .build()
    );

    private final Setting<SettingColor> affordableColor = sgColors.add(new ColorSetting.Builder()
            .name("affordable-color")
            .description("Color of a purchase the balance already covers.")
            .defaultValue(new SettingColor(85, 255, 85))
            .build()
    );

    private final Setting<SettingColor> waitingColor = sgColors.add(new ColorSetting.Builder()
            .name("waiting-color")
            .description("Color of a purchase that still has to be saved up for.")
            .defaultValue(new SettingColor(255, 255, 85))
            .build()
    );

    private final Setting<SettingColor> lockedColor = sgColors.add(new ColorSetting.Builder()
            .name("locked-color")
            .description("Color of an upgrade the crop level does not reach.")
            .defaultValue(new SettingColor(160, 160, 160))
            .build()
    );

    private final Setting<SettingColor> staleColor = sgColors.add(new ColorSetting.Builder()
            .name("stale-color")
            .description("Color of a row read longer ago than the module's stale-after. The crops are scattered, so a row can be much older than the one above it and still be the newest thing known about that crop.")
            .defaultValue(new SettingColor(120, 120, 120))
            .build()
    );

    private final Setting<SettingColor> warningColor = sgColors.add(new ColorSetting.Builder()
            .name("warning-color")
            .description("Color of the row warning that a crop's display and menu disagree about its income. Every ranking that mixes the two is wrong while that holds, not just the crop named.")
            .defaultValue(new SettingColor(255, 85, 85))
            .build()
    );

    private final Setting<Boolean> customScale = sgScale.add(new BoolSetting.Builder()
            .name("custom-scale")
            .description("Uses a scale of its own.")
            .defaultValue(false)
            .build()
    );

    private final Setting<Double> scale = sgScale.add(new DoubleSetting.Builder()
            .name("scale")
            .description("Scale of the text.")
            .defaultValue(1)
            .min(0.5)
            .sliderRange(0.5, 3)
            .visible(customScale::get)
            .build()
    );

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

    public FarmHud() {
        super(INFO);
    }

    @Override
    public void tick(HudRenderer renderer) {
        rows.clear();
        nameWidth = 0;
        valueWidth = 0;

        collectRows();

        if (rows.isEmpty() && isInEditor()) {
            rows.add(new Row("1. Тыква ур.1→2", "$150.82M · 35ч · ✓", affordableColor.get()));
            rows.add(new Row("✗ Тыква прок.0→1/5", "нужен ур. 10", lockedColor.get()));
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

        setSize(nameWidth + (valueWidth > 0 ? columnGap.get() + valueWidth : 0), height);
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
            renderer.text(row.name(), x, rowY, row.color(), shadow.get(), getScale());

            double valueX = x + getWidth() - renderer.textWidth(row.value(), shadow.get(), getScale());
            renderer.text(row.value(), valueX, rowY, row.color(), shadow.get(), getScale());

            rowY += lineHeight;
        }
    }

    private void collectRows() {
        Farm module = Farm.get();
        if (module == null || !module.isActive()) return;

        FarmStore store = module.store();
        AccountReading account = store.account();
        long now = System.currentTimeMillis();
        long staleAfter = module.staleAfterMs();

        if (showAccount.get() && account != null) {
            String balance = account.balance() == null ? "—" : FarmNumbers.formatMoney(account.balance());
            String income = account.incomePerSecond() == null
                    ? "—" : "Доход " + FarmNumbers.formatMoney(account.incomePerSecond()) + "/с";

            rows.add(new Row("Баланс " + balance, income, titleColor.get()));
        }

        // A level's gain is read off the display and a tier's off the menu; the two are only
        // comparable while both count income the same way. When they diverge every ranking below
        // that mixes a LEVEL row and a TIER row is wrong, not just for the crop named here — so
        // this goes above the list rather than staying a debug-only log line, or a default-settings
        // player sees a confidently ordered ranking built out of numbers that do not agree with
        // each other, with nothing on screen to say so.
        List<String> diverging = store.incomeDivergence();
        if (!diverging.isEmpty()) {
            rows.add(new Row("⚠ доход расходится", divergingNames(diverging), warningColor.get()));
        }

        int shown = 0;
        int locked = 0;
        List<Purchase> ranked = Payback.rank(store.snapshot());

        for (Purchase purchase : ranked) {
            if (purchase.locked()) continue;
            if (shown >= maxRows.get()) break;

            shown++;
            boolean stale = now - purchase.seenAt() > staleAfter;
            Double wait = Payback.secondsUntilAffordable(purchase.cost(), account);

            rows.add(new Row(
                    shown + ". " + purchase.crop() + " " + purchase.label(),
                    value(purchase, wait, now, staleAfter),
                    stale ? staleColor.get() : color(wait)));
        }

        // A locked Purchase's seenAt is the menu reading it came from, which can be days old off
        // disk — the same staleness a buyable row would carry must not silently vanish just
        // because the row is locked, or a stale gate figure reads as freshly scanned.
        for (Purchase purchase : ranked) {
            if (!purchase.locked()) continue;
            if (locked >= maxLockedRows.get()) break;

            locked++;
            boolean stale = now - purchase.seenAt() > staleAfter;
            String value = purchase.requiredLevel() == null ? "заблокировано" : "нужен ур. " + purchase.requiredLevel();
            if (stale) value += " · " + FarmNumbers.formatDuration((now - purchase.seenAt()) / 1000.0) + " назад";

            rows.add(new Row(
                    "✗ " + purchase.crop() + " " + purchase.label(),
                    value,
                    stale ? staleColor.get() : lockedColor.get()));
        }
    }

    /** Price, payback, when it can be afforded, and the reading's age once it has gone stale. */
    private String value(Purchase purchase, Double wait, long now, long staleAfter) {
        StringBuilder text = new StringBuilder()
                .append(FarmNumbers.formatMoney(purchase.cost()))
                .append(" · ")
                .append(FarmNumbers.formatDuration(purchase.paybackSeconds()));

        // A dash rather than nothing: an unknown balance and an affordable price must not look
        // the same, or the absence of the money panel reads as "you can buy this".
        text.append(" · ").append(wait == null ? "—" : wait <= 0 ? "✓" : "~" + FarmNumbers.formatDuration(wait));

        long age = now - purchase.seenAt();
        if (age > staleAfter) text.append(" · ").append(FarmNumbers.formatDuration(age / 1000.0)).append(" назад");

        return text.toString();
    }

    /**
     * The crop names for the divergence warning, capped the same as the ranked list below it — a
     * server rebalance can knock every crop's income out of step at once, and an uncapped list
     * would blow the row far wider than anything else on the HUD.
     */
    private String divergingNames(List<String> crops) {
        int cap = maxRows.get();
        StringBuilder text = new StringBuilder();

        int shown = Math.min(cap, crops.size());
        for (int i = 0; i < shown; i++) {
            if (i > 0) text.append(", ");
            text.append(crops.get(i));
        }

        if (crops.size() > shown) text.append("…");

        return text.toString();
    }

    private Color color(Double wait) {
        if (wait == null) return nameColor.get();
        return wait <= 0 ? affordableColor.get() : waitingColor.get();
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
