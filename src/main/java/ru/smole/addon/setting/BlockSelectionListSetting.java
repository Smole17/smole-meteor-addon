package ru.smole.addon.setting;

import ru.smole.addon.compat.ListMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.renderer.GuiRenderer;
import meteordevelopment.meteorclient.gui.screens.settings.BlockListSettingScreen;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.input.WBlockPosEdit;
import meteordevelopment.meteorclient.gui.widgets.input.WDropdown;
import meteordevelopment.meteorclient.gui.widgets.input.WIntEdit;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.gui.widgets.pressable.WCheckbox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WMinus;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.IVisible;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import net.minecraft.world.level.block.Block;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import ru.smole.addon.feature.supernuker.BlockSelection;
import ru.smole.addon.feature.supernuker.SubMode;

public class BlockSelectionListSetting extends Setting<List<BlockSelection>> {

    private static final Set<UUID> EXPANDED = new HashSet<>();

    public BlockSelectionListSetting(String name, String description,
                                     List<BlockSelection> defaultValue,
                                     Consumer<List<BlockSelection>> onChanged,
                                     Consumer<Setting<List<BlockSelection>>> onModuleActivated,
                                     IVisible visible) {
        super(name, description, defaultValue, onChanged, onModuleActivated, visible);
    }

    @Override
    protected List<BlockSelection> parseImpl(String str) {
        return new ArrayList<>();
    }

    @Override
    protected boolean isValueValid(List<BlockSelection> value) {
        return true;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        return BlockSelectionListCodec.save(tag, get());
    }

    @Override
    public List<BlockSelection> load(CompoundTag tag) {
        List<BlockSelection> loaded = BlockSelectionListCodec.load(tag);
        get().clear();
        get().addAll(loaded);
        return get();
    }

    @Override
    public void resetImpl() {
        value = new ArrayList<>(defaultValue);
    }

    public static void fillTable(GuiTheme theme, WTable table, BlockSelectionListSetting setting) {
        table.clear();

        List<BlockSelection> data = new ArrayList<>(setting.get());

        for (int i = 0; i < data.size(); i++) {
            final int idx = i;
            BlockSelection sel = data.get(idx);
            boolean expanded = EXPANDED.contains(sel.getId());

            WButton toggle = table.add(theme.button(expanded ? "v" : ">")).widget();
            toggle.action = () -> {
                if (!EXPANDED.add(sel.getId())) EXPANDED.remove(sel.getId());
                fillTable(theme, table, setting);
            };

            table.add(theme.label(summarize(sel))).expandX();

            WMinus delete = table.add(theme.minus()).widget();
            delete.action = () -> {
                EXPANDED.remove(sel.getId());
                data.remove(idx);
                setting.set(data);
                fillTable(theme, table, setting);
            };

            table.row();

            if (expanded) {
                renderExpandedEditor(theme, table, setting, data, idx);
                table.add(theme.horizontalSeparator()).expandX();
                table.row();
            }
        }

        if (!data.isEmpty()) {
            table.add(theme.horizontalSeparator()).expandX();
            table.row();
        }

        WButton add = table.add(theme.button("Add")).expandX().widget();
        add.action = () -> {
            BlockSelection fresh = BlockSelection.createDefault();
            data.add(fresh);
            EXPANDED.add(fresh.getId());
            setting.set(data);
            fillTable(theme, table, setting);
        };

        WButton reset = table.add(theme.button(GuiRenderer.RESET)).widget();
        reset.action = () -> {
            EXPANDED.clear();
            setting.reset();
            fillTable(theme, table, setting);
        };
    }

    private static String summarize(BlockSelection sel) {
        BlockPos a = sel.getFirstPoint();
        BlockPos b = sel.getSecondPoint();
        return "[%d,%d,%d] -> [%d,%d,%d]  %s  p=%d  bpd=%d".formatted(
                a.getX(), a.getY(), a.getZ(),
                b.getX(), b.getY(), b.getZ(),
                sel.getSubMode().name(),
                sel.getPeriod(),
                sel.getBpd());
    }

    private static void renderExpandedEditor(GuiTheme theme, WTable table,
                                             BlockSelectionListSetting setting,
                                             List<BlockSelection> data, int idx) {
        BlockSelection sel = data.get(idx);

        // first point
        table.add(theme.label("first")).right();
        WBlockPosEdit first = table.add(theme.blockPosEdit(sel.getFirstPoint())).expandX().widget();
        first.action = () -> {
            data.set(idx, data.get(idx).toBuilder().firstPoint(first.get()).build());
            setting.set(data);
            fillTable(theme, table, setting);
        };
        table.row();

        // second point
        table.add(theme.label("second")).right();
        WBlockPosEdit second = table.add(theme.blockPosEdit(sel.getSecondPoint())).expandX().widget();
        second.action = () -> {
            data.set(idx, data.get(idx).toBuilder().secondPoint(second.get()).build());
            setting.set(data);
            fillTable(theme, table, setting);
        };
        table.row();

        // sub-mode
        table.add(theme.label("sub-mode")).right();
        WDropdown<SubMode> subModeDd = table.add(theme.dropdown(SubMode.values(), sel.getSubMode())).widget();
        subModeDd.action = () -> {
            data.set(idx, data.get(idx).toBuilder().subMode(subModeDd.get()).build());
            setting.set(data);
            fillTable(theme, table, setting);
        };
        table.row();

        // period
        table.add(theme.label("period")).right();
        WIntEdit periodBox = table.add(theme.intEdit(sel.getPeriod(), 1, 300, 1, 300, true)).widget();
        periodBox.actionOnRelease = () -> {
            data.set(idx, data.get(idx).toBuilder().period(Math.max(1, periodBox.get())).build());
            setting.set(data);
            fillTable(theme, table, setting);
        };
        table.row();

        if (sel.getSubMode() == SubMode.RANDOMISED) {
            table.add(theme.label("blocks-per-period")).right();
            WIntEdit bpdBox = table.add(theme.intEdit(sel.getBpd(), 1, 300, 1, 300, true)).widget();
            bpdBox.actionOnRelease = () -> {
                data.set(idx, data.get(idx).toBuilder().bpd(Math.max(1, bpdBox.get())).build());
                setting.set(data);
                fillTable(theme, table, setting);
            };
            table.row();
        }

        if (sel.getSubMode() == SubMode.LAYER) {
            table.add(theme.label("reversed")).right();
            WCheckbox reversedCb = table.add(theme.checkbox(sel.isReversed())).widget();
            reversedCb.action = () -> {
                data.set(idx, data.get(idx).toBuilder().reversed(reversedCb.checked).build());
                setting.set(data);
            };
            table.row();
        }

        // action
        table.add(theme.label("action")).right();
        WDropdown<ServerboundPlayerActionPacket.Action> actionDd =
                table.add(theme.dropdown(ServerboundPlayerActionPacket.Action.values(), sel.getAction())).widget();
        actionDd.action = () -> {
            data.set(idx, data.get(idx).toBuilder().action(actionDd.get()).build());
            setting.set(data);
        };
        table.row();

        // direction
        table.add(theme.label("direction")).right();
        WDropdown<Direction> dirDd =
                table.add(theme.dropdown(Direction.values(), sel.getDirection())).widget();
        dirDd.action = () -> {
            data.set(idx, data.get(idx).toBuilder().direction(dirDd.get()).build());
            setting.set(data);
        };
        table.row();

        // list-mode
        table.add(theme.label("list-mode")).right();
        WDropdown<ListMode> listModeDd =
                table.add(theme.dropdown(ListMode.values(), sel.getListMode())).widget();
        listModeDd.action = () -> {
            data.set(idx, data.get(idx).toBuilder().listMode(listModeDd.get()).build());
            setting.set(data);
            fillTable(theme, table, setting);
        };
        table.row();

        // whitelist / blacklist editor
        if (sel.getListMode() == ListMode.Whitelist) {
            addBlocksRow(theme, table, "whitelist", sel.getWhitelist(), setting, idx,
                    (s, blocks) -> s.toBuilder().whitelist(blocks).build());
        } else {
            addBlocksRow(theme, table, "blacklist", sel.getBlacklist(), setting, idx,
                    (s, blocks) -> s.toBuilder().blacklist(blocks).build());
        }

        // include-air
        table.add(theme.label("include-air")).right();
        WCheckbox includeAirCb = table.add(theme.checkbox(sel.isIncludeAir())).widget();
        includeAirCb.action = () -> {
            data.set(idx, data.get(idx).toBuilder().includeAir(includeAirCb.checked).build());
            setting.set(data);
        };
        table.row();
    }

    private static void addBlocksRow(GuiTheme theme, WTable table, String label,
                                     List<Block> currentBlocks,
                                     BlockSelectionListSetting setting,
                                     int idx,
                                     BiFunction<BlockSelection, List<Block>, BlockSelection> applyBlocks) {
        table.add(theme.label(label)).right();
        WButton edit = table.add(theme.button("Select (" + currentBlocks.size() + ")")).widget();
        edit.action = () -> {
            BlockListSetting transientSetting = new BlockListSetting.Builder()
                    .name("blocks")
                    .defaultValue(new ArrayList<>())
                    .onChanged(updated -> {
                        List<BlockSelection> live = new ArrayList<>(setting.get());
                        if (idx >= live.size()) return;
                        live.set(idx, applyBlocks.apply(live.get(idx), new ArrayList<>(updated)));
                        setting.set(live);
                        fillTable(theme, table, setting);
                    })
                    .build();
            transientSetting.get().clear();
            transientSetting.get().addAll(currentBlocks);
            MeteorClient.mc.gui.setScreen(new BlockListSettingScreen(theme, transientSetting));
        };
        table.row();
    }

    public static class Builder extends SettingBuilder<Builder, List<BlockSelection>, BlockSelectionListSetting> {
        public Builder() { super(new ArrayList<>()); }

        @Override
        public BlockSelectionListSetting build() {
            return new BlockSelectionListSetting(name, description, defaultValue, onChanged, onModuleActivated, visible);
        }
    }
}
