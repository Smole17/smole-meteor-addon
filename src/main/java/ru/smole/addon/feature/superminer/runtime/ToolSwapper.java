package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.utils.player.InvUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.block.state.BlockState;
import ru.smole.addon.feature.superminer.ToolSwapPolicy;
import ru.smole.addon.mixin.IMultiPlayerGameModeAccessor;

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
            diag.toolHeld++;
        }
    }

    private boolean breakInProgress() {
        if (mc.gameMode == null) return false;
        return ((IMultiPlayerGameModeAccessor) mc.gameMode).getDestroyProgress() > 0f;
    }
}
