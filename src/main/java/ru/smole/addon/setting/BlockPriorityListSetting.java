package ru.smole.addon.setting;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.renderer.GuiRenderer;
import meteordevelopment.meteorclient.gui.screens.settings.BlockListSettingScreen;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.input.WIntEdit;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.gui.widgets.pressable.WMinus;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.IVisible;
import meteordevelopment.meteorclient.settings.Setting;
import net.minecraft.block.Block;
import net.minecraft.nbt.NbtCompound;
import ru.smole.addon.feature.superminer.BlockPriority;
import ru.smole.addon.feature.superminer.BlockPriorityPolicy;

/**
 * A list of "these blocks have this mining priority" rows. Blocks are picked with
 * Meteor's native {@link BlockListSettingScreen} (via a transient
 * {@link BlockListSetting} that writes back into the row), so the user never types
 * a block id — the same technique {@link BlockSelectionListSetting} uses.
 *
 * <p>Every mutating action re-reads {@code setting.get()} instead of editing a
 * snapshot captured when the table was built: the block picker's callback fires
 * long after that, on a list the user may have added to or deleted from in the
 * meantime.
 */
public class BlockPriorityListSetting extends Setting<List<BlockPriority>> {

    public BlockPriorityListSetting(String name, String description,
                                    List<BlockPriority> defaultValue,
                                    Consumer<List<BlockPriority>> onChanged,
                                    Consumer<Setting<List<BlockPriority>>> onModuleActivated,
                                    IVisible visible) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
    }

    @Override
    protected List<BlockPriority> parseImpl(String str) {
        return new ArrayList<>();
    }

    @Override
    protected boolean isValueValid(List<BlockPriority> value) {
        return true;
    }

    @Override
    public NbtCompound save(NbtCompound tag) {
        return BlockPriorityListCodec.save(tag, get());
    }

    @Override
    public List<BlockPriority> load(NbtCompound tag) {
        List<BlockPriority> loaded = BlockPriorityListCodec.load(tag);
        get().clear();
        get().addAll(loaded);
        return get();
    }

    @Override
    public void resetImpl() {
        value = new ArrayList<>(defaultValue);
    }

    public static void fillTable(GuiTheme theme, WTable table, BlockPriorityListSetting setting) {
        table.clear();

        List<BlockPriority> rows = setting.get();

        for (int i = 0; i < rows.size(); i++) {
            final int idx = i;
            BlockPriority row = rows.get(idx);

            WButton edit = table.add(theme.button("Select (" + row.getBlocks().size() + ")"))
                    .expandX().widget();
            edit.action = () -> openBlockPicker(theme, table, setting, idx);

            WIntEdit priorityBox = table.add(theme.intEdit(row.getPriority(),
                    0, BlockPriorityPolicy.MAX_LEVEL,
                    0, BlockPriorityPolicy.MAX_LEVEL, false)).widget();
            priorityBox.actionOnRelease = () -> {
                List<BlockPriority> live = new ArrayList<>(setting.get());
                if (idx >= live.size()) return;
                live.set(idx, live.get(idx).toBuilder().priority(priorityBox.get()).build());
                setting.set(live);
            };

            WMinus delete = table.add(theme.minus()).widget();
            delete.action = () -> {
                List<BlockPriority> live = new ArrayList<>(setting.get());
                if (idx < live.size()) live.remove(idx);
                setting.set(live);
                fillTable(theme, table, setting);
            };

            table.row();
        }

        if (!rows.isEmpty()) {
            table.add(theme.horizontalSeparator()).expandX();
            table.row();
        }

        WButton add = table.add(theme.button("Add")).expandX().widget();
        add.action = () -> {
            List<BlockPriority> live = new ArrayList<>(setting.get());
            live.add(BlockPriority.createDefault());
            setting.set(live);
            fillTable(theme, table, setting);
        };

        WButton reset = table.add(theme.button(GuiRenderer.RESET)).widget();
        reset.action = () -> {
            setting.reset();
            fillTable(theme, table, setting);
        };
    }

    private static void openBlockPicker(GuiTheme theme, WTable table,
                                        BlockPriorityListSetting setting, int idx) {
        List<BlockPriority> current = setting.get();
        if (idx >= current.size()) return;
        List<Block> selected = current.get(idx).getBlocks();

        BlockListSetting transientSetting = new BlockListSetting.Builder()
                .name("blocks")
                .defaultValue(new ArrayList<>())
                .onChanged(updated -> {
                    List<BlockPriority> live = new ArrayList<>(setting.get());
                    if (idx >= live.size()) return;
                    live.set(idx, live.get(idx).toBuilder()
                            .blocks(new ArrayList<>(updated)).build());
                    setting.set(live);
                    fillTable(theme, table, setting);
                })
                .build();
        transientSetting.get().clear();
        transientSetting.get().addAll(selected);
        MeteorClient.mc.setScreen(new BlockListSettingScreen(theme, transientSetting));
    }

    public static class Builder extends SettingBuilder<Builder, List<BlockPriority>, BlockPriorityListSetting> {
        public Builder() { super(new ArrayList<>()); }

        @Override
        public BlockPriorityListSetting build() {
            return new BlockPriorityListSetting(name, description, defaultValue,
                    onChanged, onModuleActivated, visible);
        }
    }
}
