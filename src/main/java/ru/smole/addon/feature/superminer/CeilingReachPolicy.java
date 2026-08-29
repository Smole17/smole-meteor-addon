package ru.smole.addon.feature.superminer;

public final class CeilingReachPolicy {

    private CeilingReachPolicy() {}

    public static final double OVERHEAD_HORIZ_MAX = 2.0;

    public static boolean overhead(double horizDist, double vertDist) {
        return vertDist > 0 && horizDist <= OVERHEAD_HORIZ_MAX;
    }
}
