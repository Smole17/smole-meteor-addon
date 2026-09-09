package ru.smole.addon.feature.foraging.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import meteordevelopment.meteorclient.utils.player.InvUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import ru.smole.addon.feature.foraging.ForagingToolPolicy;
import ru.smole.addon.feature.foraging.TreeKind;
import ru.smole.addon.mixin.IMultiPlayerGameModeAccessor;

/**
 * Holds the axe the committed tree's kind wants. Like the miner's ToolSwapper it never swaps
 * while a grind is in flight: vanilla compares the held stack when deciding whether a break
 * is the same break, so a mid-grind swap throws the progress away and puts an item-change
 * packet inside a dig sequence.
 */
public final class ForagingToolSwapper {

    private final Minecraft mc = Minecraft.getInstance();
    private final ForagingSettings fcfg;
    private final List<String> names = new ArrayList<>(9);
    private final float[] speeds = new float[9];

    public int swaps;

    public ForagingToolSwapper(ForagingSettings fcfg) {
        this.fcfg = fcfg;
    }

    /** The hotbar slot for this kind, or {@link ForagingToolPolicy#NONE}. */
    public int slotFor(TreeKind kind) {
        if (kind == null || mc.player == null) return ForagingToolPolicy.NONE;

        Inventory inventory = mc.player.getInventory();
        int hotbar = Math.min(Inventory.getSelectionSize(), speeds.length);
        BlockState state = ForagingBlocks.stateOf(kind);

        names.clear();
        for (int slot = 0; slot < hotbar; slot++) {
            ItemStack stack = inventory.getItem(slot);
            names.add(stack.getHoverName().getString());
            speeds[slot] = stack.getDestroySpeed(state);
        }
        return ForagingToolPolicy.slotFor(kind, names, Arrays.copyOf(speeds, hotbar),
            inventory.getSelectedSlot(), fcfg.mushroomAxeName.get(), fcfg.axeName.get());
    }

    public boolean hasToolFor(TreeKind kind) {
        return slotFor(kind) != ForagingToolPolicy.NONE;
    }

    public void tick(TreeKind kind) {
        int pick = slotFor(kind);
        if (pick == ForagingToolPolicy.NONE || mc.player == null) return;
        if (pick == mc.player.getInventory().getSelectedSlot()) return;
        if (breakInProgress()) return;
        InvUtils.swap(pick, false);
        swaps++;
    }

    public String heldName() {
        if (mc.player == null) return "-";
        return mc.player.getMainHandItem().getHoverName().getString();
    }

    private boolean breakInProgress() {
        if (mc.gameMode == null) return false;
        return ((IMultiPlayerGameModeAccessor) mc.gameMode).getDestroyProgress() > 0f;
    }
}
