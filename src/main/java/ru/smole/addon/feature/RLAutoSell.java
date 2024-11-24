package ru.smole.addon.feature;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import lombok.val;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.ClickSlotC2SPacket;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;
import ru.smole.addon.util.TextUtil;

public class RLAutoSell extends Module {
    public RLAutoSell() {
        super(SmoleAddon.CATEGORY, "rl-autosell", "AutoSell for RL PrisonEvo type servers");
    }

    private double ticksLeft;
    private boolean requestedMenu;
    private boolean clicked;
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public final Setting<Double> period = sgGeneral.add(new DoubleSetting.Builder()
            .name("Period")
            .min(1)
            .defaultValue(8)
            .sliderMax(20)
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


    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (--ticksLeft > 0) return;

        ticksLeft = period.get() * 20;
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

            click(event.getSyncId(), backwardItem.get());
            return;
        }

        if (!title.contains(mainTitle.get())) return;

        event.setHidden(true);

        if (clicked) {
            clicked = false;
            return;
        }

        click(event.getSyncId(), sellItem.get());
        clicked = true;

        mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(event.getSyncId()));
        requestedMenu = false;
    }

    private void click(int syncId, int slot) {
        mc.getNetworkHandler().sendPacket(new ClickSlotC2SPacket(
                syncId, 0, slot, 0,
                SlotActionType.PICKUP, ItemStack.EMPTY,
                new Int2ObjectOpenHashMap<>()
        ));
    }
}
