package ru.smole.addon.feature;

import lombok.val;
import meteordevelopment.meteorclient.settings.BlockPosSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import net.minecraft.util.math.BlockPos;
import ru.smole.addon.SmoleAddon;

public class VulcanTeleport extends Module {

    public VulcanTeleport() {
        super(SmoleAddon.CATEGORY, "VulcanTeleport", "Bypass Vulcan");
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final Setting<BlockPos> place = sgGeneral.add(new BlockPosSetting.Builder()
            .name("point")
            .defaultValue(BlockPos.ORIGIN)
            .build());

    @Override
    public void onActivate() {
        val pos = place.get();
        mc.player.setPosition(pos.getX(), pos.getY(), pos.getZ());
        toggle();
    }
}
