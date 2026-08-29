package ru.smole.addon.feature.superminer;

public final class DeadAimPolicy {

    public static final int DEAD_RUN_TICKS = 9;

    public static final int STILL_RUN_TICKS = 2;

    private int run;
    private int stillRun;
    private int windowTicks;
    private int windowStillTicks;
    private int windowLongestRun;

    public void tick(boolean gated, boolean headStill) {
        if (!gated) {
            run = 0;
            stillRun = 0;
            return;
        }
        run++;
        windowTicks++;
        if (run > windowLongestRun) windowLongestRun = run;
        if (headStill) {
            stillRun++;
            windowStillTicks++;
        } else {
            stillRun = 0;
        }
    }

    public boolean dead() {
        return run >= DEAD_RUN_TICKS || stillRun >= STILL_RUN_TICKS;
    }

    public int run() {
        return run;
    }

    public int windowTicks() {
        return windowTicks;
    }

    public int windowStillTicks() {
        return windowStillTicks;
    }

    public int windowLongestRun() {
        return windowLongestRun;
    }

    public void clearWindow() {
        windowTicks = 0;
        windowStillTicks = 0;
        windowLongestRun = 0;
    }

    public void clear() {
        run = 0;
        stillRun = 0;
        clearWindow();
    }
}
