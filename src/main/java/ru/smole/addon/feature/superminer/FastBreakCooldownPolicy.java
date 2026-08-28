package ru.smole.addon.feature.superminer;

public final class FastBreakCooldownPolicy {

    private FastBreakCooldownPolicy() {}

    public static final long NEVER = Long.MIN_VALUE;

    public static final long MIN_GAP_MS = 300L;

    public static boolean grindFinished(int previousDestroyDelay, int destroyDelay) {
        return destroyDelay > previousDestroyDelay;
    }

    public static boolean cooling(long nowMs, long lastGrindFinishMs) {
        return cooling(nowMs, lastGrindFinishMs, MIN_GAP_MS);
    }

    public static boolean cooling(long nowMs, long lastGrindFinishMs, long gapMs) {
        if (gapMs <= 0) return false;
        if (lastGrindFinishMs == NEVER) return false;
        return nowMs - lastGrindFinishMs < gapMs;
    }
}
