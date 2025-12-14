package ru.smole.addon.feature;

import com.google.common.collect.Lists;
import com.google.common.primitives.Shorts;
import com.google.common.primitives.SignedBytes;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.List;
import lombok.val;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.MinecraftClient;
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

public class AutoInventoryClick extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public final Setting<String> mainTitle = sgGeneral.add(new StringSetting.Builder()
            .name("main-title")
            .defaultValue("Путеводитель")
            .build()
    );

    public final Setting<Integer> slot = sgGeneral.add(new IntSetting.Builder()
            .name("slot")
            .min(0)
            .max(53)
            .sliderMax(53)
            .defaultValue(13)
            .build()
    );

    public final Setting<Boolean> isHidden = sgGeneral.add(new BoolSetting.Builder()
            .name("hidden")
            .description("Should hide an inventory.")
            .defaultValue(true)
            .build()
    );

    public AutoInventoryClick() {
        super(SmoleAddon.CATEGORY, "auto-inventory-click", "Click on the slot in inventory with specific title.");
    }

    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        val title = TextUtil.uncolored(event.getTitle().getString());

        if (!title.contains(mainTitle.get())) return;

        event.setHidden(isHidden.get());

        clickSlot(event.getSyncId(), slot.get(), 0, SlotActionType.PICKUP);

        mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(event.getSyncId() - 1));
    }

    public static void clickSlot(int syncId, int slotId, int button, SlotActionType actionType) {
        ScreenHandler screenHandler = MinecraftClient.getInstance().player.currentScreenHandler;
        DefaultedList<Slot> defaultedList = screenHandler.slots;
        int i = defaultedList.size();
        List<ItemStack> list = Lists.newArrayListWithCapacity(i);

        for (Slot slot : defaultedList) {
            list.add(slot.getStack().copy());
        }

        screenHandler.onSlotClick(slotId, button, actionType, MinecraftClient.getInstance().player);
        Int2ObjectMap<ItemStackHash> int2ObjectMap = new Int2ObjectOpenHashMap<>();

        ClientPlayNetworkHandler networkHandler = MinecraftClient.getInstance().getNetworkHandler();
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
