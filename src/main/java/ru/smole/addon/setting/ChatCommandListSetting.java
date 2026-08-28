package ru.smole.addon.setting;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.renderer.GuiRenderer;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.input.WIntEdit;
import meteordevelopment.meteorclient.gui.widgets.input.WTextBox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.gui.widgets.pressable.WCheckbox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WMinus;
import meteordevelopment.meteorclient.settings.IVisible;
import meteordevelopment.meteorclient.settings.Setting;
import net.minecraft.nbt.CompoundTag;
import ru.smole.addon.feature.ChatCommandRow;

public class ChatCommandListSetting extends Setting<List<ChatCommandRow>> {

    public ChatCommandListSetting(String name, String description,
                                  List<ChatCommandRow> defaultValue,
                                  Consumer<List<ChatCommandRow>> onChanged,
                                  Consumer<Setting<List<ChatCommandRow>>> onModuleActivated,
                                  IVisible visible) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
    }

    @Override
    protected List<ChatCommandRow> parseImpl(String str) {
        return new ArrayList<>();
    }

    @Override
    protected boolean isValueValid(List<ChatCommandRow> value) {
        return true;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        return ChatCommandListCodec.save(tag, get());
    }

    @Override
    public List<ChatCommandRow> load(CompoundTag tag) {
        List<ChatCommandRow> loaded = ChatCommandListCodec.load(tag);
        get().clear();
        get().addAll(loaded);
        return get();
    }

    @Override
    public void resetImpl() {
        value = new ArrayList<>(defaultValue);
    }

    public static void fillTable(GuiTheme theme, WTable table, ChatCommandListSetting setting) {
        table.clear();

        List<ChatCommandRow> data = new ArrayList<>(setting.get());

        int i = 0;
        for (ChatCommandRow row : setting.get()) {
            final int idx = i;

            WTextBox regexBox = table.add(theme.textBox(row.regex())).expandX().widget();
            regexBox.action = () -> replace(data, idx, r -> new ChatCommandRow(regexBox.get(), r.command(), r.delay(), r.cooldown(), r.hide()));
            regexBox.actionOnUnfocused = () -> setting.set(data);

            WTextBox commandBox = table.add(theme.textBox(row.command())).expandX().widget();
            commandBox.action = () -> replace(data, idx, r -> new ChatCommandRow(r.regex(), commandBox.get(), r.delay(), r.cooldown(), r.hide()));
            commandBox.actionOnUnfocused = () -> setting.set(data);

            WIntEdit delayBox = table.add(theme.intEdit(row.delay(), 0, ChatCommandListCodec.MAX_TICKS, 0, 200, true)).widget();
            delayBox.action = () -> replace(data, idx, r -> new ChatCommandRow(r.regex(), r.command(), delayBox.get(), r.cooldown(), r.hide()));
            delayBox.actionOnRelease = () -> setting.set(data);

            WIntEdit cooldownBox = table.add(theme.intEdit(row.cooldown(), 0, ChatCommandListCodec.MAX_TICKS, 0, 600, true)).widget();
            cooldownBox.action = () -> replace(data, idx, r -> new ChatCommandRow(r.regex(), r.command(), r.delay(), cooldownBox.get(), r.hide()));
            cooldownBox.actionOnRelease = () -> setting.set(data);

            WCheckbox hideBox = table.add(theme.checkbox(row.hide())).widget();
            hideBox.action = () -> {
                replace(data, idx, r -> new ChatCommandRow(r.regex(), r.command(), r.delay(), r.cooldown(), hideBox.checked));
                setting.set(data);
            };

            WMinus delete = table.add(theme.minus()).widget();
            delete.action = () -> {
                data.remove(idx);
                setting.set(data);
                fillTable(theme, table, setting);
            };

            table.row();
            i++;
        }

        if (!setting.get().isEmpty()) {
            table.add(theme.horizontalSeparator()).expandX();
            table.row();
        }

        WButton add = table.add(theme.button("Add")).expandX().widget();
        add.action = () -> {
            data.add(new ChatCommandRow("", "", 20, 100, false));
            setting.set(data);
            fillTable(theme, table, setting);
        };

        WButton reset = table.add(theme.button(GuiRenderer.RESET)).widget();
        reset.action = () -> {
            setting.reset();
            fillTable(theme, table, setting);
        };
    }

    private static void replace(List<ChatCommandRow> data, int idx, UnaryOperator<ChatCommandRow> mutator) {
        data.set(idx, mutator.apply(data.get(idx)));
    }

    public static class Builder extends SettingBuilder<Builder, List<ChatCommandRow>, ChatCommandListSetting> {

        public Builder() {
            super(new ArrayList<>());
        }

        @Override
        public ChatCommandListSetting build() {
            return new ChatCommandListSetting(name, description, defaultValue, onChanged, onModuleActivated, visible);
        }
    }
}
