package ru.smole.addon.pathfinder;

/**
 * Everything {@link AStarPathfinder} needs to know about the world, as plain
 * predicates over integer coordinates. Decoupling the search from Minecraft
 * classes lets the whole A* run (and be unit-tested) on an in-memory grid, and
 * lets the production implementation read from an immutable off-thread snapshot.
 */
public interface PathAccess {
    boolean isChunkLoaded(int chunkX, int chunkZ);
    boolean canWalkThrough(int x, int y, int z);
    boolean canStandOn(int x, int y, int z);
    boolean canFitAt(int x, int y, int z);
    boolean isSafeToStandAt(int x, int y, int z);
    int getFallDistance(int x, int y, int z);
}
