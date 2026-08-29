package ru.smole.addon.feature.superminer;

public final class AimStallPolicy {

    private AimStallPolicy() {}

    public static final int MIN_STALL_TICKS = 60;

    public static final int BREAK_SLACK = 2;

    public static int limit(int breakTicks) {
        return Math.max(MIN_STALL_TICKS, breakTicks * BREAK_SLACK);
    }

    public static boolean stalled(int ticksOnTarget, int breakTicks) {
        return ticksOnTarget >= limit(breakTicks);
    }
}
