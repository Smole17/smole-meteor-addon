package ru.smole.addon.feature.superminer;

public final class StrandedEscapePolicy {

    private StrandedEscapePolicy() {}

    public static final int ESCAPE_BUDGET_TICKS = 200;

    public static boolean escaping(int depth, int maxDepth, int ticksSpent) {
        if (maxDepth <= 0) return false;
        if (depth < maxDepth) return false;
        return ticksSpent < ESCAPE_BUDGET_TICKS;
    }
}
