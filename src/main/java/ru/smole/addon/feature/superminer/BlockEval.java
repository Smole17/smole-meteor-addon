package ru.smole.addon.feature.superminer;

import net.minecraft.world.level.block.state.BlockState;

public final class BlockEval {
    public final BlockState state;
    public final float hardness;
    public final float breakDelta;
    public final int breakTicks;
    public final boolean accessible;

    public BlockEval(BlockState state, float hardness, float breakDelta, int breakTicks, boolean accessible) {
        this.state = state; this.hardness = hardness; this.breakDelta = breakDelta;
        this.breakTicks = breakTicks; this.accessible = accessible;
    }
}
