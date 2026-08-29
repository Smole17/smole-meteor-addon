package ru.smole.addon.feature.superminer;

public final class SessionLimitPolicy {

    private static final long NOT_ACTIVE = Long.MIN_VALUE;

    private long spentMs;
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

    public boolean expired(long nowMs, long limitMs) {
        if (limitMs <= 0L) return false;
        return elapsedMs(nowMs) >= limitMs;
    }

    public void reset(long nowMs) {
        spentMs = 0L;
        if (activeSinceMs != NOT_ACTIVE) activeSinceMs = nowMs;
    }
}
