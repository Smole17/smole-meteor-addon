/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package ru.smole.addon.setting;

import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.renderer.GuiRenderer;
import meteordevelopment.meteorclient.gui.utils.CharFilter;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.input.WIntEdit;
import meteordevelopment.meteorclient.gui.widgets.input.WTextBox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.gui.widgets.pressable.WMinus;
import meteordevelopment.meteorclient.settings.IVisible;
import meteordevelopment.meteorclient.settings.Setting;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class StringIntListSetting extends Setting<List<Map.Entry<String, Integer>>> {
    public final Class<? extends WTextBox.Renderer> renderer;
    public final CharFilter filter;
    public final int min, max;
    public final int sliderMin, sliderMax;
    public final boolean noSlider;

    public StringIntListSetting(String name, String description,
                                List<Map.Entry<String, Integer>> defaultValue,
                                Consumer<List<Map.Entry<String, Integer>>> onChanged,
                                Consumer<Setting<List<Map.Entry<String, Integer>>>>
                                    onModuleActivated,
                                IVisible visible,
                                Class<? extends WTextBox.Renderer> renderer,
                                CharFilter filter,
                                int min, int max,
                                int sliderMin, int sliderMax,
                                boolean noSlider
    ) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);

        this.renderer = renderer;
        this.filter = filter;
        
        this.min = min;
        this.max = max;
        this.sliderMin = sliderMin;
        this.sliderMax = sliderMax;
        this.noSlider = noSlider;
    }

    @Override
    protected List<Map.Entry<String, Integer>> parseImpl(String str) {
        return Arrays.stream(str.split(","))
            .map(s -> Map.entry(s.split("§")[0], Integer.getInteger(s.split("§")[1])))
            .toList();
    }

    @Override
    protected boolean isValueValid(List<Map.Entry<String, Integer>> value) {
        return true;
    }

    @Override
    public NbtCompound save(NbtCompound tag) {
        NbtList valueTag = new NbtList();
        int i = 0;
        for (Map.Entry<String, Integer> entry : this.value) {
            String key = entry.getKey();
            int value = entry.getValue();
            
            valueTag.add(i++, NbtString.of("%s§%d".formatted(key, value)));
        }
        
        tag.put("value", valueTag);

        return tag;
    }

    @Override
    public List<Map.Entry<String, Integer>> load(NbtCompound tag) {
        get().clear();

        NbtList valueTag = tag.getListOrEmpty("value");
        for (NbtElement tagI : valueTag) {
            String[] data = tagI.asString().get().split("§");
            String key = data[0];
            int value = Integer.parseInt(data[1]);
            
            get().add(Map.entry(key, value));
        }

        return get();
    }

    @Override
    public void resetImpl() {
        value = new ArrayList<>(defaultValue);
    }

    public static void fillTable(GuiTheme theme, WTable table, StringIntListSetting setting) {
        table.clear();
        
        List<Map.Entry<String, Integer>> data = new ArrayList<>(setting.get());
        CharFilter filter = setting.filter == null ? (text, c) -> true : setting.filter;
        
        int i = 0;
        for (Map.Entry<String, Integer> entry : setting.get()) {
            int finalI = i;
            
            String key = entry.getKey();
            int value = entry.getValue();
            
            WTextBox textBox = table.add(theme.textBox(key, filter, setting.renderer)).expandX().widget();
            textBox.action = () -> data.set(finalI, Map.entry(textBox.get(), data.get(finalI).getValue()));
            textBox.actionOnUnfocused = () -> setting.set(data);

            WIntEdit intBox = table.add(theme.intEdit(value, setting.min, setting.max, setting.sliderMin, setting.sliderMax, setting.noSlider)).expandX().widget();
            intBox.action = () -> data.set(finalI, Map.entry(textBox.get(), intBox.get()));
            intBox.actionOnRelease = () -> setting.set(data);

            WMinus delete = table.add(theme.minus()).widget();
            delete.action = () -> {
                data.remove(finalI);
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
            data.add(Map.entry("", 20));
            setting.set(data);

            fillTable(theme, table, setting);
        };

        WButton reset = table.add(theme.button(GuiRenderer.RESET)).widget();
        reset.action = () -> {
            setting.reset();

            fillTable(theme, table, setting);
        };
    }

    public static class Builder extends SettingBuilder<Builder, List<Map.Entry<String, Integer>>, StringIntListSetting> {
        private Class<? extends WTextBox.Renderer> renderer;
        private CharFilter filter;
        private int min = Integer.MIN_VALUE, max = Integer.MAX_VALUE;
        private int sliderMin = 0, sliderMax = 10;
        private boolean noSlider = false;

        public Builder() {
            super(new ArrayList<>(0));
        }

        @SafeVarargs
        public final Builder defaultValue(Map.Entry<String, Integer>... defaults) {
            return defaultValue(defaults != null ? new ArrayList<>(List.of(defaults)) : new ArrayList<>());
        }

        public Builder renderer(Class<? extends WTextBox.Renderer> renderer) {
            this.renderer = renderer;
            return this;
        }

        public Builder filter(CharFilter filter) {
            this.filter = filter;
            return this;
        }
        
        public Builder min(int min) {
            this.min = min;
            return this;
        }
        
        public Builder max(int max) {
            this.max = max;
            return this;
        }
        
        public Builder range(int min, int max) {
            this.min = Math.min(min, max);
            this.max = Math.max(min, max);
            return this;
        }
        
        public Builder sliderMin(int min) {
            this.sliderMin = min;
            return this;
        }
        
        public Builder sliderMax(int max) {
            this.sliderMax = max;
            return this;
        }
        
        public Builder sliderRange(int min, int max) {
            this.sliderMin = min;
            this.sliderMax = max;
            return this;
        }
        
        public Builder noSlider() {
            noSlider = true;
            return this;
        }

        @Override
        public StringIntListSetting build() {
            return new StringIntListSetting(name, description, defaultValue, onChanged, onModuleActivated, visible, renderer, filter, min, max, sliderMin, sliderMax, noSlider);
        }
    }
}
