package ru.smole.addon.pathfinder;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Memoizes a boolean world query keyed by packed {@link net.minecraft.util.math.BlockPos}
 * long, for the lifetime of a single pathfinding call.
 *
 * <p>A* reaches the same cell as a neighbour from many parent nodes, so the
 * same {@code isSafeToStandAt} / {@code canWalkThrough} verdicts were recomputed
 * several times per search — each one a {@code getBlockState} plus a
 * {@code getCollisionShape}. World state is constant during one {@code findPath}
 * call, so caching those verdicts is exact: identical results, far fewer world
 * lookups. Clear (or discard) the cache between calls, since mining changes the
 * world.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class BlockVerdictCache {

    private final Map<Long, Boolean> memo = new HashMap<>();

    /** Return the memoized verdict for {@code key}, computing and storing it on
     *  first miss. {@code false} verdicts are cached too. */
    public boolean compute(long key, BooleanSupplier fn) {
        Boolean cached = memo.get(key);
        if (cached != null) return cached;
        boolean result = fn.getAsBoolean();
        memo.put(key, result);
        return result;
    }

    public void clear() {
        memo.clear();
    }

    public int size() {
        return memo.size();
    }
}
