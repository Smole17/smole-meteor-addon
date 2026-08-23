package ru.smole.addon.proxy;

import java.util.ArrayList;
import java.util.List;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.hud.Hud;
import meteordevelopment.meteorclient.systems.hud.HudElement;
import meteordevelopment.meteorclient.systems.hud.HudElementInfo;
import meteordevelopment.meteorclient.systems.hud.HudRenderer;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import ru.smole.addon.SmoleAddon;

/** Who is connected, who is driving, and how long the session has been up. */
public class DualClientHud extends HudElement {

    public static final HudElementInfo<DualClientHud> INFO = new HudElementInfo<>(
        SmoleAddon.HUD_GROUP, "dual-client", "State of the DualClient proxy.", DualClientHud::new);

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> shadow = sgGeneral.add(new BoolSetting.Builder()
        .name("shadow")
        .description("Text shadow.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> textColor = sgGeneral.add(new ColorSetting.Builder()
        .name("text-color")
        .description("Row color.")
        .defaultValue(new SettingColor(255, 255, 255))
        .build()
    );

    private final Setting<SettingColor> activeColor = sgGeneral.add(new ColorSetting.Builder()
        .name("active-color")
        .description("Color of the row with the active client.")
        .defaultValue(new SettingColor(120, 255, 120))
        .build()
    );

    private final List<String> rows = new ArrayList<>();

    public DualClientHud() {
        super(INFO);
    }

    @Override
    public void tick(HudRenderer renderer) {
        rows.clear();

        ProxyState state = state();
        if (isInEditor() && !state.listening()) {
            rows.add("DualClient: 127.0.0.1:25566 → mc.example.su");
            rows.add("primary: online, secondary: online");
            rows.add("control: primary, 12:34");
        } else if (state.listening()) {
            rows.add("DualClient → " + state.serverAddress());
            rows.add("primary: " + online(state.primaryOnline()) + ", secondary: " + online(state.secondaryOnline()));
            if (state.sessionRunning()) {
                rows.add("control: " + (state.active() == ClientId.PRIMARY ? "primary" : "secondary")
                    + ", " + uptime(state.startedAtMillis()));
            }
        }

        double width = 0;
        double lineHeight = renderer.textHeight(shadow.get(), getScale());
        for (String row : rows) width = Math.max(width, renderer.textWidth(row, shadow.get(), getScale()));
        setSize(width, lineHeight * Math.max(rows.size(), 1));
    }

    @Override
    public void render(HudRenderer renderer) {
        double rowY = y;
        double lineHeight = renderer.textHeight(shadow.get(), getScale());

        for (int i = 0; i < rows.size(); i++) {
            renderer.text(rows.get(i), x, rowY, i == 2 ? activeColor.get() : textColor.get(), shadow.get(), getScale());
            rowY += lineHeight;
        }
    }

    private static ProxyState state() {
        DualClient module = Modules.get().get(DualClient.class);
        return module == null ? ProxyState.OFF : module.state();
    }

    private static String online(boolean online) {
        return online ? "online" : "offline";
    }

    private static String uptime(long startedAtMillis) {
        if (startedAtMillis <= 0) return "0:00";
        long seconds = Math.max(0, (System.currentTimeMillis() - startedAtMillis) / 1000L);
        return "%d:%02d".formatted(seconds / 60, seconds % 60);
    }

    /**
     * {@code HudElement} has no {@code getScale()} of its own; every element in this Meteor
     * build defines one, either backed by a custom-scale toggle or (as here, since this
     * element has no such setting) the global HUD text scale.
     */
    private double getScale() {
        return Hud.get().getTextScale();
    }
}
