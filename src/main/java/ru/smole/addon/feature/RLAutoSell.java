package ru.smole.addon.feature;

import com.google.common.collect.Lists;
import com.google.common.primitives.Shorts;
import com.google.common.primitives.SignedBytes;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import lombok.val;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.ClickSlotC2SPacket;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.screen.sync.ItemStackHash;
import net.minecraft.util.collection.DefaultedList;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;
import ru.smole.addon.util.TextUtil;

import java.util.List;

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

            clickSlot(event.getSyncId(), backwardItem.get(), 0, SlotActionType.PICKUP);
            return;
        }

        if (!title.contains(mainTitle.get())) return;

        event.setHidden(true);

        if (clicked) {
            clicked = false;
            return;
        }

        clickSlot(event.getSyncId(), sellItem.get(), 0, SlotActionType.PICKUP);
        clicked = true;

        mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(event.getSyncId()));
        requestedMenu = false;
    }

    private void clickSlot(int syncId, int slotId, int button, SlotActionType actionType) {
        ScreenHandler screenHandler = mc.player.currentScreenHandler;
        DefaultedList<Slot> defaultedList = screenHandler.slots;
        int i = defaultedList.size();
        List<ItemStack> list = Lists.newArrayListWithCapacity(i);

        for (Slot slot : defaultedList) {
            list.add(slot.getStack().copy());
        }

        screenHandler.onSlotClick(slotId, button, actionType, mc.player);
        Int2ObjectMap<ItemStackHash> int2ObjectMap = new Int2ObjectOpenHashMap();

        ClientPlayNetworkHandler networkHandler = mc.getNetworkHandler();
        for (int j = 0; j < i; ++j) {
            ItemStack itemStack = list.get(j);
            ItemStack itemStack2 = defaultedList.get(j).getStack();
            if (!ItemStack.areEqual(itemStack, itemStack2)) {
                int2ObjectMap.put(j, ItemStackHash.fromItemStack(itemStack2, networkHandler.getComponentHasher()));
            }
        }

        ItemStackHash itemStackHash = ItemStackHash.fromItemStack(screenHandler.getCursorStack(), networkHandler.getComponentHasher());
        networkHandler.sendPacket(new ClickSlotC2SPacket(syncId, screenHandler.getRevision(), Shorts.checkedCast(slotId), SignedBytes.checkedCast(button), actionType, int2ObjectMap, itemStackHash));
    }
}
