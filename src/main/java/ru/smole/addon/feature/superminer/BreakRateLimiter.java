package ru.smole.addon.feature.superminer;

public final class BreakRateLimiter {

    public static final int WINDOW_TICKS = 40;

    public static final int SERVER_LIMIT = 55;

    public static final int BUDGET = 50;

    private final int[] counts = new int[WINDOW_TICKS];

    private final long[] slotTick = new long[WINDOW_TICKS];

    public static long tickOf(long nowMs) {
        return nowMs / 50L;
    }

    public boolean allowed(long tick) {
        return live(tick) < BUDGET;
    }

    public void record(long tick) {
        int i = slot(tick);
        if (slotTick[i] != tick) {
            slotTick[i] = tick;
            counts[i] = 0;
        }
        counts[i]++;
    }

    public void reset() {
        java.util.Arrays.fill(counts, 0);
        java.util.Arrays.fill(slotTick, 0L);
    }

    private int live(long tick) {
        long oldest = tick - WINDOW_TICKS;
        int sum = 0;
        for (int i = 0; i < WINDOW_TICKS; i++) {
            if (slotTick[i] > oldest && slotTick[i] <= tick) sum += counts[i];
        }
        return sum;
    }

    private static int slot(long tick) {
        return (int) Math.floorMod(tick, WINDOW_TICKS);
    }
}
