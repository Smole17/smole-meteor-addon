package ru.smole.addon.pathfinder;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.util.math.BlockPos;

/**
 * Production {@link PathAccess} over a {@link BlockStateAccessor}. A single
 * {@code canWalkThrough} verdict cache is reused by {@code canFitAt} and
 * {@code isSafeToStandAt} (previously three separate caches recomputed the same
 * cells). Instances are per-search and single-threaded (owned by one worker).
 *
 * <p>The two verdict caches are the hottest structures in a search
 * ({@code isSafeToStandAt} alone triggers three {@code wt}/{@code so} lookups
 * per candidate, plus {@code getFallDistance} loops). They are byte-valued with
 * a -1 "absent" sentinel so a cache hit costs ONE probe (a
 * {@code containsKey}+{@code get} pair on a boolean map paid two).
 */
public final class WorldPathAccess implements PathAccess {
    private static final byte ABSENT = -1;
    private final BlockStateAccessor a;
    private final Long2ByteOpenHashMap walkThrough = newCache();
    private final Long2ByteOpenHashMap standOn = newCache();

    private static Long2ByteOpenHashMap newCache() {
        Long2ByteOpenHashMap m = new Long2ByteOpenHashMap();
        m.defaultReturnValue(ABSENT);
        return m;
    }

    public WorldPathAccess(BlockStateAccessor accessor) { this.a = accessor; }

    private boolean wt(int x, int y, int z) {
        long k = BlockPos.asLong(x, y, z);
        byte cached = walkThrough.get(k);
        if (cached != ABSENT) return cached != 0;
        boolean v = MovementHelper.canWalkThrough(a, x, y, z);
        walkThrough.put(k, (byte) (v ? 1 : 0));
        return v;
    }

    private boolean so(int x, int y, int z) {
        long k = BlockPos.asLong(x, y, z);
        byte cached = standOn.get(k);
        if (cached != ABSENT) return cached != 0;
        boolean v = MovementHelper.canStandOn(a, x, y, z);
        standOn.put(k, (byte) (v ? 1 : 0));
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
