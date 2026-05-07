package ru.smole.addon.feature;

import lombok.val;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;
import ru.smole.addon.util.TextUtil;

public class RLAutoSell extends Module {
    private double ticksLeft;

    private boolean requestedMenu;
    private boolean clicked;
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    public final Setting<Double> period = sgGeneral.add(new DoubleSetting.Builder()
            .name("Period")
            .min(1)
            .defaultValue(160)
            .sliderMax(200)
            .build()
    );

    public final Setting<String> command = sgGeneral.add(new StringSetting.Builder()
            .name("command")
            .defaultValue("/settings")
            .build()
    );
    public final Setting<Boolean> isRedLinePrisonEvo = sgGeneral.add(new BoolSetting.Builder()
            .name("RedLine PrisonEvo")
            .defaultValue(false)
            .build()
    );
    public final Setting<String> settingsTitle = sgGeneral.add(new StringSetting.Builder()
            .name("settings-title")
            .defaultValue("Настройки")
            .visible(isRedLinePrisonEvo::get)
            .build()
    );
    public final Setting<Integer> backwardItem = sgGeneral.add(new IntSetting.Builder()
            .name("backward-item-slot")
            .min(0)
            .max(53)
            .sliderMax(53)
            .defaultValue(53)
            .visible(isRedLinePrisonEvo::get)
            .build()
    );

    public final Setting<String> mainTitle = sgGeneral.add(new StringSetting.Builder()
            .name("main-title")
            .defaultValue("Путеводитель")
            .visible(isRedLinePrisonEvo::get)
            .build()
    );
    public final Setting<Integer> sellItem = sgGeneral.add(new IntSetting.Builder()
            .name("sell-item-slot")
            .min(0)
            .max(53)
            .sliderMax(53)
            .defaultValue(22)
            .visible(isRedLinePrisonEvo::get)
            .build()
    );

    public RLAutoSell() {
        super(SmoleAddon.CATEGORY, "RedLine-autosell", "AutoSell for RL PrisonEvo type servers");
    }

    @Override
    public void onActivate() {
        ticksLeft = period.get();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (ticksLeft-- > 0) return;

        ticksLeft = period.get();
        if (isRedLinePrisonEvo.get()) requestedMenu = true;

        ChatUtils.sendPlayerMsg(command.get());
    }

    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        if (!isRedLinePrisonEvo.get()) return;

        val title = TextUtil.uncolored(event.getTitle().getString());

        if (!requestedMenu && !clicked) return;

        if (title.contains(settingsTitle.get())) {
            event.setHidden(true);

            AutoInventoryClick.clickSlot(event.getSyncId(), backwardItem.get(), 0, SlotActionType.PICKUP);
            return;
        }

        if (!title.contains(mainTitle.get())) return;

        event.setHidden(true);

        if (clicked) {
            clicked = false;
            return;
        }

        AutoInventoryClick.clickSlot(event.getSyncId(), sellItem.get(), 0, SlotActionType.PICKUP);
        clicked = true;

        mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(event.getSyncId()));
        requestedMenu = false;
    }
}
