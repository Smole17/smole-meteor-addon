package ru.smole.addon.pathfinder;

/** Reused scratch for one neighbor evaluation — avoids per-neighbor allocation. */
public final class MovementResult {
    public int x, y, z;
    public double cost;
    public void set(int x, int y, int z, double cost) { this.x = x; this.y = y; this.z = z; this.cost = cost; }
}
