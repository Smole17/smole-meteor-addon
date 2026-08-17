package ru.smole.addon.setting;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.renderer.GuiRenderer;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.input.WDropdown;
import meteordevelopment.meteorclient.gui.widgets.input.WIntEdit;
import meteordevelopment.meteorclient.gui.widgets.input.WTextBox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.gui.widgets.pressable.WCheckbox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WMinus;
import meteordevelopment.meteorclient.settings.IVisible;
import meteordevelopment.meteorclient.settings.Setting;
import net.minecraft.nbt.CompoundTag;
import ru.smole.addon.feature.ClickRow;
import ru.smole.addon.feature.ClickType;

public class InventoryClickListSetting extends Setting<List<ClickRow>> {

    public InventoryClickListSetting(String name, String description,
                                     List<ClickRow> defaultValue,
                                     Consumer<List<ClickRow>> onChanged,
                                     Consumer<Setting<List<ClickRow>>> onModuleActivated,
                                     IVisible visible) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
    }

    @Override
    protected List<ClickRow> parseImpl(String str) {
        return new ArrayList<>();
    }

    @Override
    protected boolean isValueValid(List<ClickRow> value) {
        return true;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        return InventoryClickListCodec.save(tag, get());
    }

    @Override
    public List<ClickRow> load(CompoundTag tag) {
        List<ClickRow> loaded = InventoryClickListCodec.load(tag);
        get().clear();
        get().addAll(loaded);
        return get();
    }

    @Override
    public void resetImpl() {
        value = new ArrayList<>(defaultValue);
    }

    public static void fillTable(GuiTheme theme, WTable table, InventoryClickListSetting setting) {
        table.clear();

        List<ClickRow> data = new ArrayList<>(setting.get());

        int i = 0;
        for (ClickRow row : setting.get()) {
            final int idx = i;

            WTextBox titleBox = table.add(theme.textBox(row.title())).expandX().widget();
            titleBox.action = () -> replace(data, idx, r -> new ClickRow(titleBox.get(), r.slot(), r.clickType(), r.hidden()));
            titleBox.actionOnUnfocused = () -> setting.set(data);

            WIntEdit slotBox = table.add(theme.intEdit(row.slot(), 0, 53, 0, 53, true)).widget();
            slotBox.action = () -> replace(data, idx, r -> new ClickRow(r.title(), slotBox.get(), r.clickType(), r.hidden()));
            slotBox.actionOnRelease = () -> setting.set(data);

            WDropdown<ClickType> typeDropdown = table.add(theme.dropdown(ClickType.values(), row.clickType())).widget();
            typeDropdown.action = () -> {
                replace(data, idx, r -> new ClickRow(r.title(), r.slot(), typeDropdown.get(), r.hidden()));
                setting.set(data);
            };

            WCheckbox hiddenBox = table.add(theme.checkbox(row.hidden())).widget();
            hiddenBox.action = () -> {
                replace(data, idx, r -> new ClickRow(r.title(), r.slot(), r.clickType(), hiddenBox.checked));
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
            data.add(new ClickRow("", 0, ClickType.LEFT, true));
            setting.set(data);
            fillTable(theme, table, setting);
        };

        WButton reset = table.add(theme.button(GuiRenderer.RESET)).widget();
        reset.action = () -> {
            setting.reset();
            fillTable(theme, table, setting);
        };
    }

    private static void replace(List<ClickRow> data, int idx, UnaryOperator<ClickRow> mutator) {
        data.set(idx, mutator.apply(data.get(idx)));
    }

    public static class Builder extends SettingBuilder<Builder, List<ClickRow>, InventoryClickListSetting> {

        public Builder() {
            super(new ArrayList<>());
        }

        @Override
        public InventoryClickListSetting build() {
            return new InventoryClickListSetting(name, description, defaultValue, onChanged, onModuleActivated, visible);
        }
    }
}
