package ru.smole.addon.feature.superminer;

public final class StepDownPolicy {

    private StepDownPolicy() {}

    public static final double PROBE_AHEAD = 0.8;

    public static final double PATH_CONE_DEG = 60.0;

    private static final double COS_PATH_CONE = Math.cos(Math.toRadians(PATH_CONE_DEG));

    public static boolean inPath(double forwardComponent, double horizontalDist) {
        if (horizontalDist < 1e-3) return false;
        return forwardComponent / horizontalDist >= COS_PATH_CONE;
    }

    public static boolean mayMineFooting(boolean inThePath, boolean dwellHolding) {
        return !inThePath || !dwellHolding;
    }

    public static boolean mayAdvance(boolean groundAhead, boolean dwellHolding) {
        return groundAhead || !dwellHolding;
    }
}
