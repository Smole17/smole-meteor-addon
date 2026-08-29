package ru.smole.addon.feature.superminer;

public final class BreakDelayPolicy {

    private BreakDelayPolicy() {}

    public static final int POST_BREAK_TICKS = 5;

    public static boolean cooling(int destroyDelay) {
        return destroyDelay > 0;
    }

    public static boolean gateMayHold(int destroyDelay) {
        return cooling(destroyDelay);
    }

    public static float lostWork(float destroyProgress) {
        return destroyProgress > 0f ? destroyProgress : 0f;
    }

    public static boolean abandoned(float hadProgress, boolean stillThere, boolean stillOnIt) {
        return hadProgress > 0f && stillThere && !stillOnIt;
    }
}
