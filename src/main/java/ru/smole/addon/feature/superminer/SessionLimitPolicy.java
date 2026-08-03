package ru.smole.addon.feature.superminer;

/**
 * How long the module has been working, as a budget that is spent rather than a
 * stopwatch that is read.
 *
 * <p>The obvious implementation — start the clock on activation, fire N hours later —
 * does not survive the way this module is actually stopped and started. {@code /pause 30}
 * from Discord toggles it off and back on, a failsafe Pause stands it down, a kick
 * deactivates it outright (SuperMiner does not set {@code runInMainMenu}, so Meteor's
 * {@code Modules.onGameLeft} kills it). Under a per-activation stopwatch a session
 * interrupted every twenty minutes never reaches the limit at all, which is the opposite
 * of what the setting is for. So time accumulates across activations, and only the limit
 * firing gives it back.
 *
 * <p>Pure; time arrives as {@code nowMs} on the miner's monotonic clock, and only
 * differences are ever taken.
 */
public final class SessionLimitPolicy {

    private static final long NOT_ACTIVE = Long.MIN_VALUE;

    /** Completed spans. */
    private long spentMs;
    /** Start of the open span, or {@link #NOT_ACTIVE}. */
    private long activeSinceMs = NOT_ACTIVE;

    public void onActivate(long nowMs) {
        activeSinceMs = nowMs;
    }

    public void onDeactivate(long nowMs) {
        if (activeSinceMs == NOT_ACTIVE) return;
        spentMs += Math.max(0L, nowMs - activeSinceMs);
        activeSinceMs = NOT_ACTIVE;
    }

    public long elapsedMs(long nowMs) {
        long open = activeSinceMs == NOT_ACTIVE ? 0L : Math.max(0L, nowMs - activeSinceMs);
        return spentMs + open;
    }

    /**
     * A question, not a trigger: no side effects, so the caller decides when the budget
     * is actually forfeit. {@code limitMs <= 0} means no limit.
     */
    public boolean expired(long nowMs, long limitMs) {
        if (limitMs <= 0L) return false;
        return elapsedMs(nowMs) >= limitMs;
    }

    /**
     * Takes {@code nowMs} because it may be called with a span open, and that span's
     * elapsed part must not be carried into the fresh budget.
     */
    public void reset(long nowMs) {
        spentMs = 0L;
        if (activeSinceMs != NOT_ACTIVE) activeSinceMs = nowMs;
    }
}
