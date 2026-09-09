package ru.smole.addon.feature.superminer;

public final class WalkFutilityPolicy {

    private WalkFutilityPolicy() {}

    public static final int DRY_TICKS = 200;

    public static boolean escaping(int ticksSinceBreak, int escapeTicksSpent) {
        return escaping(ticksSinceBreak, escapeTicksSpent, DRY_TICKS);
    }

    public static boolean escaping(int ticksSinceBreak, int escapeTicksSpent, int dryTicks) {
        if (ticksSinceBreak < dryTicks) return false;
        return escapeTicksSpent < StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
    }

    public static boolean exhausted(int ticksSinceBreak, int escapeTicksSpent) {
        return exhausted(ticksSinceBreak, escapeTicksSpent, DRY_TICKS);
    }

    public static boolean exhausted(int ticksSinceBreak, int escapeTicksSpent, int dryTicks) {
        if (ticksSinceBreak < dryTicks) return false;
        return escapeTicksSpent >= StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
    }
}
