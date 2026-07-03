package ru.smole.addon.feature.superminer;

import net.minecraft.block.BlockState;

/**
 * Per-tick memo of the eye-independent per-block facts that the MINING target
 * selection passes ({@code collectAimCandidates}, {@code findBestReachableBlock},
 * {@code hasLocalMass}, {@code findNextTarget}) each recompute for the same block
 * within a tick. The world is constant within a tick, so these values are
 * identical no matter which pass asks first.
 */
public final class BlockEval {
    public final BlockState state;
    public final float hardness;   // < 0 means unbreakable
    public final float breakDelta; // <= 0 means current tool makes no progress
    public final int breakTicks;
    public final boolean accessible;

    public BlockEval(BlockState state, float hardness, float breakDelta, int breakTicks, boolean accessible) {
        this.state = state; this.hardness = hardness; this.breakDelta = breakDelta;
        this.breakTicks = breakTicks; this.accessible = accessible;
    }
}
