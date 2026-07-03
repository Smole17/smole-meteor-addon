package ru.smole.addon.pathfinder;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import net.minecraft.util.math.BlockPos;

/**
 * Production {@link PathAccess} over a {@link BlockStateAccessor}. A single
 * {@code canWalkThrough} verdict cache is reused by {@code canFitAt} and
 * {@code isSafeToStandAt} (previously three separate caches recomputed the same
 * cells). Instances are per-search and single-threaded (owned by one worker).
 */
public final class WorldPathAccess implements PathAccess {
    private final BlockStateAccessor a;
    private final Long2BooleanOpenHashMap walkThrough = new Long2BooleanOpenHashMap();
    private final Long2BooleanOpenHashMap standOn = new Long2BooleanOpenHashMap();

    public WorldPathAccess(BlockStateAccessor accessor) { this.a = accessor; }

    private boolean wt(int x, int y, int z) {
        long k = BlockPos.asLong(x, y, z);
        if (walkThrough.containsKey(k)) return walkThrough.get(k);
        boolean v = MovementHelper.canWalkThrough(a, x, y, z);
        walkThrough.put(k, v);
        return v;
    }

    private boolean so(int x, int y, int z) {
        long k = BlockPos.asLong(x, y, z);
        if (standOn.containsKey(k)) return standOn.get(k);
        boolean v = MovementHelper.canStandOn(a, x, y, z);
        standOn.put(k, v);
        return v;
    }

    @Override public boolean isChunkLoaded(int cx, int cz) { return a.isChunkLoaded(cx, cz); }
    @Override public boolean canWalkThrough(int x, int y, int z) { return wt(x, y, z); }
    @Override public boolean canStandOn(int x, int y, int z) { return so(x, y, z); }
    @Override public boolean canFitAt(int x, int y, int z) { return wt(x, y, z) && wt(x, y + 1, z); }
    @Override public boolean isSafeToStandAt(int x, int y, int z) { return canFitAt(x, y, z) && so(x, y - 1, z); }

    @Override public int getFallDistance(int x, int y, int z) {
        int fall = 0, cy = y - 1;
        while (!so(x, cy, z) && fall < 256) {
            if (!wt(x, cy, z)) return Integer.MAX_VALUE;
            fall++; cy--;
        }
        return fall;
    }
}
