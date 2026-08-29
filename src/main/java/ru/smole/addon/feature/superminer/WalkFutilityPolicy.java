package ru.smole.addon.feature.superminer;

public final class WalkFutilityPolicy {

    private WalkFutilityPolicy() {}

    public static final int DRY_TICKS = 200;

    public static boolean escaping(int ticksSinceBreak, int escapeTicksSpent) {
        if (ticksSinceBreak < DRY_TICKS) return false;
        return escapeTicksSpent < StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
    }

    public static boolean exhausted(int ticksSinceBreak, int escapeTicksSpent) {
        if (ticksSinceBreak < DRY_TICKS) return false;
        return escapeTicksSpent >= StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
    }
}
