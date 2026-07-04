package ru.smole.addon.pathfinder;

import net.minecraft.util.math.BlockPos;

public final class PathReuse {
    private PathReuse() {}
    public static boolean shouldRecompute(boolean targetChanged, boolean brokeNearPath,
                                          boolean stuck, boolean noActivePath) {
        return targetChanged || brokeNearPath || stuck || noActivePath;
    }

    /**
     * Whether the walk target differs from the one the in-flight (or most
     * recent) search was ISSUED for.
     *
     * <p>The baseline MUST be the last <em>requested</em> target, never the last
     * <em>successful</em> one. Keying on success means that while the first
     * search is still running (no success yet, baseline {@code null}) this
     * returns {@code true} every tick, so the caller cancels and re-issues the
     * search on every tick — a search that takes longer than a single tick (the
     * cold-JVM first activation, or any long route) can then never survive to
     * feed the executor. Keying on the requested target lets an in-flight search
     * for an unchanged target run to completion however many ticks it needs.
     */
    public static boolean targetChanged(BlockPos lastRequestedTarget, BlockPos currentTarget) {
        return lastRequestedTarget == null || !lastRequestedTarget.equals(currentTarget);
    }
}
