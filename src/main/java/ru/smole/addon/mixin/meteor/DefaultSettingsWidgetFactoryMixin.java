package ru.smole.addon.mixin.meteor;

import meteordevelopment.meteorclient.gui.DefaultSettingsWidgetFactory;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.utils.SettingsWidgetFactory;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.smole.addon.setting.BlockPriorityListSetting;
import ru.smole.addon.setting.BlockSelectionListSetting;
import ru.smole.addon.setting.InventoryClickListSetting;
import ru.smole.addon.setting.StringIntListSetting;

@Mixin(DefaultSettingsWidgetFactory.class)
public abstract class DefaultSettingsWidgetFactoryMixin extends SettingsWidgetFactory {
    public DefaultSettingsWidgetFactoryMixin(GuiTheme theme) {
        super(theme);
    }
    
    @Inject(method = "<init>", at = @At("TAIL"), remap = false)
    private void onInit(GuiTheme theme, CallbackInfo ci) {
        factories.put(StringIntListSetting.class, (table, setting) -> {
            WTable wtable = table.add(theme.table()).expandX().widget();
            StringIntListSetting.fillTable(theme, wtable, (StringIntListSetting) setting);
        });

        factories.put(InventoryClickListSetting.class, (table, setting) -> {
            WTable wtable = table.add(theme.table()).expandX().widget();
            InventoryClickListSetting.fillTable(theme, wtable, (InventoryClickListSetting) setting);
        });

        factories.put(BlockSelectionListSetting.class, (table, setting) -> {
            WTable wtable = table.add(theme.table()).expandX().widget();
            BlockSelectionListSetting.fillTable(theme, wtable, (BlockSelectionListSetting) setting);
        });

        factories.put(BlockPriorityListSetting.class, (table, setting) -> {
            WTable wtable = table.add(theme.table()).expandX().widget();
            BlockPriorityListSetting.fillTable(theme, wtable, (BlockPriorityListSetting) setting);
        });
    }
}
