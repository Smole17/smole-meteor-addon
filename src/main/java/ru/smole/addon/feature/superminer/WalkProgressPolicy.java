package ru.smole.addon.feature.superminer;

public final class WalkProgressPolicy {

    private WalkProgressPolicy() {}

    public static final double SAME_APPROACH = 3.0;

    private static final double SAME_APPROACH_SQ = SAME_APPROACH * SAME_APPROACH;

    public static boolean sameApproach(int ax, int ay, int az, int bx, int by, int bz) {
        double dx = ax - bx, dy = ay - by, dz = az - bz;
        return dx * dx + dy * dy + dz * dz <= SAME_APPROACH_SQ;
    }
}
