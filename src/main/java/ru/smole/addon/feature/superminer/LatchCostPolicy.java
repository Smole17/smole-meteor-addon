package ru.smole.addon.feature.superminer;

public final class LatchCostPolicy {

    private LatchCostPolicy() {}

    private static final float TICKS_PER_SECOND = 20f;

    public static float degPerTick(double sweepSpeedDegPerSec) {
        return (float) (sweepSpeedDegPerSec / TICKS_PER_SECOND);
    }

    public static float extraDeg(int breakTicks, float degPerTick) {
        if (AimCommitPolicy.crossable(breakTicks)) return 0f;
        return (breakTicks - AimCommitPolicy.ONE_SHOT_TICKS) * degPerTick;
    }
}
