package ru.smole.addon.feature.superminer.failsafe;

public final class MiningFatigueProbe {

    public static final long UNTIL_CLEARED = Long.MAX_VALUE;

    public enum Verdict {
        QUIET,
        PRESENT,
        CLEARED
    }

    private boolean present;
    private boolean handled;
    private long rearmAtMs;

    public Verdict observe(boolean fatigued, long nowMs) {
        boolean was = present;
        present = fatigued;

        if (!fatigued) {
            handled = false;
            return was ? Verdict.CLEARED : Verdict.QUIET;
        }

        if (handled) {
            if (nowMs < rearmAtMs) return Verdict.QUIET;
            handled = false;
        }
        return Verdict.PRESENT;
    }

    public void handled(long rearmAtMs) {
        this.handled = true;
        this.rearmAtMs = rearmAtMs;
    }

    public void reset() {
        present = false;
        handled = false;
    }
}
