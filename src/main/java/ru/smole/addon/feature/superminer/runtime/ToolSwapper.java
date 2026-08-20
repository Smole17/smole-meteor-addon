package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.utils.player.InvUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.block.state.BlockState;
import ru.smole.addon.feature.superminer.ToolSwapPolicy;
import ru.smole.addon.mixin.IMultiPlayerGameModeAccessor;

/**
 * Holds the hotbar slot that breaks the target fastest.
 *
 * <p>The decision is {@link ToolSwapPolicy}'s and the reasoning lives there; this is the
 * part that needs Minecraft — measuring each slot against the target's
 * {@code BlockState} with {@code ItemStack.getDestroySpeed}, reading vanilla's break
 * progress through {@link IMultiPlayerGameModeAccessor}, and putting the swap on the wire
 * through Meteor's {@code InvUtils}, which is how every other module here swaps.
 *
 * <p>Asked of the block under the CROSSHAIR rather than the sweep's endpoint: the endpoint
 * is where the head is going, and the tool has to suit the block vanilla is breaking right
 * now. The caller falls back to the endpoint only when the crosshair is on nothing.
 */
public final class ToolSwapper {

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final MinerDiagnostics diag;

    public ToolSwapper(MinerSettings cfg, MinerDiagnostics diag) {
        this.cfg = cfg;
        this.diag = diag;
    }

    public void tick(BlockPos target) {
        if (!cfg.autoTool.get() || target == null) return;
        if (mc.player == null || mc.level == null) return;

        BlockState state = mc.level.getBlockState(target);
        if (state.isAir()) return;

        Inventory inventory = mc.player.getInventory();
        int hotbar = Inventory.getSelectionSize();
        float[] speeds = new float[hotbar];
        for (int slot = 0; slot < hotbar; slot++) {
            speeds[slot] = inventory.getItem(slot).getDestroySpeed(state);
        }

        boolean holding = breakInProgress();
        int pick = ToolSwapPolicy.bestSlot(speeds, inventory.getSelectedSlot(), holding);
        if (pick != ToolSwapPolicy.STAY) {
            InvUtils.swap(pick, false);
            if (cfg.diagnostics.get()) diag.toolSwaps++;
        } else if (holding && cfg.diagnostics.get()
                && ToolSwapPolicy.bestSlot(speeds, inventory.getSelectedSlot(), false)
                   != ToolSwapPolicy.STAY) {
            // A swap the policy WOULD have made and withheld only because vanilla is
            // holding progress. Asking the policy twice costs one array walk and is the
            // only way to tell "already holding the best tool" from "held back".
            diag.toolHeld++;
        }
    }

    /** Whether vanilla is holding accumulated progress on anything right now. Asked of the
     *  progress rather than of the position: a swap zeroes it wherever it is. */
    private boolean breakInProgress() {
        if (mc.gameMode == null) return false;
        return ((IMultiPlayerGameModeAccessor) mc.gameMode).getDestroyProgress() > 0f;
    }
}
