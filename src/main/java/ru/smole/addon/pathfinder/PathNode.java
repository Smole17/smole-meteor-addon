package ru.smole.addon.pathfinder;

import net.minecraft.util.math.BlockPos;

/**
 * Represents a node in the pathfinding graph
 */
public class PathNode {
    public final int x, y, z;
    public double gCost = Double.MAX_VALUE;  // Cost from start
    public double hCost;                      // Heuristic cost to goal
    public double fCost = Double.MAX_VALUE;  // Total cost (g + h)
    public PathNode parent = null;
    public int heapIndex = -1;

    public PathNode(int x, int y, int z, BlockPos goal) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.hCost = calculateHeuristic(goal);
    }

    private double calculateHeuristic(BlockPos goal) {
        // Manhattan distance with vertical weight
        double dx = Math.abs(goal.getX() - x);
        double dy = Math.abs(goal.getY() - y);
        double dz = Math.abs(goal.getZ() - z);

        // Vertical movement is more expensive
        double verticalWeight = (goal.getY() > y) ? 2.0 : 0.5;

        return dx + dz + dy * verticalWeight;
    }

    public BlockPos getBlockPos() {
        return new BlockPos(x, y, z);
    }

    public static long hash(int x, int y, int z) {
        long hash = 3241L;
        hash = 3457689L * hash + x;
        hash = 8734625L * hash + y;
        hash = 2873465L * hash + z;
        return hash;
    }

    @Override
    public boolean equals(Object obj) {
        if (!(obj instanceof PathNode other)) return false;
        return x == other.x && y == other.y && z == other.z;
    }

    @Override
    public int hashCode() {
        return (int) hash(x, y, z);
    }

    @Override
    public String toString() {
        return String.format("PathNode(%d, %d, %d) f=%.2f", x, y, z, fCost);
    }
}
