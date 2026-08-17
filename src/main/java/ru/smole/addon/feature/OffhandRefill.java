package ru.smole.addon.feature;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.ItemSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import ru.smole.addon.SmoleAddon;

public class OffhandRefill extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Item> item = sgGeneral.add(new ItemSetting.Builder()
        .name("item")
        .description("Item to keep in the off-hand. While set to Air, the module does nothing.")
        .defaultValue(Items.AIR)
        .build()
    );

    private final Setting<Integer> minCount = sgGeneral.add(new IntSetting.Builder()
        .name("min-count")
        .description("Refill while the off-hand holds fewer than this many of the item.")
        .defaultValue(1)
        .min(1)
        .sliderRange(1, 64)
        .build()
    );

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks to wait between refill attempts.")
        .defaultValue(4)
        .min(0)
        .sliderMax(20)
        .build()
    );

    private int timer;

    public OffhandRefill() {
        super(SmoleAddon.CATEGORY, "offhand-refill", "Automatically refills a chosen item into the off-hand from the inventory.");
    }

    @Override
    public void onActivate() {
        timer = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null) return;

        if (timer > 0) {
            timer--;
            return;
        }

        Item target = item.get();
        if (target == Items.AIR) return;

        if (mc.player.containerMenu != mc.player.inventoryMenu) return;

        ItemStack off = mc.player.getOffhandItem();
        boolean offhandHasTarget = !off.isEmpty() && off.getItem() == target;
        if (!shouldRefill(offhandHasTarget, off.getCount(), minCount.get())) return;

        FindItemResult source = InvUtils.find(stack -> stack.getItem() == target);
        if (!source.found() || source.isOffhand()) return;

        InvUtils.move().from(source.slot()).toOffhand();
        timer = delay.get();
    }

    @Override
    public String getInfoString() {
        Item target = item.get();
        return target == Items.AIR ? null : target.getDefaultInstance().getHoverName().getString();
    }

    static boolean shouldRefill(boolean offhandHasTarget, int offhandCount, int minCount) {
        if (!offhandHasTarget) return true;
        return offhandCount < minCount;
    }
}
