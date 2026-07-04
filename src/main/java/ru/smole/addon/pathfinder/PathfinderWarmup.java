package ru.smole.addon.pathfinder;

import java.util.List;

import net.minecraft.util.math.BlockPos;

/**
 * One throwaway off-thread A* search at addon init so the FIRST real SuperMiner
 * activation does not pay the class-load + JIT cost of the A* / fastutil hot
 * loop. That cost is exactly the "very slow on first activation, fast after a
 * module toggle" difference: a module toggle reuses already-loaded, JIT-warmed
 * code, whereas the first-ever search runs interpreted while classes load.
 *
 * <p>Runs against an in-memory grid — reads no {@code mc.world}/{@code mc.player}
 * state — on a daemon thread, and discards its result. Best-effort: any failure
 * is swallowed so it can never affect startup. Complements (does not replace)
 * the real fix for the perpetual-cancel bug in {@link PathReuse#targetChanged}.
 */
public final class PathfinderWarmup {
    private PathfinderWarmup() {}

    private static volatile boolean started = false;

    public static synchronized void warmUpAsync() {
        if (started) return;
        started = true;
        Thread t = new Thread(PathfinderWarmup::run, "SmoleAddon-PathfinderWarmup");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static void run() {
        try {
            PathAccess grid = new FlatGrid();
            AStarPathfinder pf = new AStarPathfinder();
            // A few runs to nudge the hot loop past the interpreter/C1 tiers.
            for (int i = 0; i < 4; i++) {
                List<BlockPos> path = pf.findPath(grid, new BlockPos(0, 64, 0), new BlockPos(14, 64, 14));
                if (path != null) pf.smoothPath(grid, path);
            }
        } catch (Throwable ignored) {
            // Warm-up is purely an optimization; never let it disturb startup.
        }
    }

    /**
     * Infinite flat world: solid below y=64, air at/above it. Enough to exercise
     * walk / diagonal / ascend / descend move evaluation, the binary heap and the
     * fastutil node maps without touching any Minecraft world state.
     */
    private static final class FlatGrid implements PathAccess {
        @Override public boolean isChunkLoaded(int chunkX, int chunkZ) { return true; }
        @Override public boolean canWalkThrough(int x, int y, int z) { return y >= 64; }
        @Override public boolean canStandOn(int x, int y, int z) { return y < 64; }
        @Override public boolean canFitAt(int x, int y, int z) {
            return canWalkThrough(x, y, z) && canWalkThrough(x, y + 1, z);
        }
        @Override public boolean isSafeToStandAt(int x, int y, int z) {
            return canFitAt(x, y, z) && canStandOn(x, y - 1, z);
        }
        @Override public int getFallDistance(int x, int y, int z) {
            int fall = 0, cy = y - 1;
            while (!canStandOn(x, cy, z) && fall < 256) {
                if (!canWalkThrough(x, cy, z)) return Integer.MAX_VALUE;
                fall++; cy--;
            }
            return fall;
        }
    }
}
