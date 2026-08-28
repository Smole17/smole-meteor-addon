package ru.smole.addon.feature.superminer;

public final class PacingPolicy {

    private PacingPolicy() {}

    public static final double MIN_PATH = 4.0;

    public static final double MAX_NET = 1.5;

    public static final int STILL_TICKS = 100;

    public static boolean pacing(double pathTravelled, double netDisplacement) {
        if (pathTravelled < MIN_PATH) return false;
        return netDisplacement <= MAX_NET;
    }

    public static boolean holding(int stillTicksLeft) {
        return stillTicksLeft > 0;
    }
}
