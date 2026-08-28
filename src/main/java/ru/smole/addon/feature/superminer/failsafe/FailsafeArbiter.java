package ru.smole.addon.feature.superminer.failsafe;

import java.util.EnumSet;
import java.util.Random;

public final class FailsafeArbiter {

    private static final long NOT_ARMED = Long.MIN_VALUE;

    private final Random random;
    private final EnumSet<FailsafeType> suspected = EnumSet.noneOf(FailsafeType.class);
    private long commitAtMs = NOT_ARMED;

    public FailsafeArbiter(Random random) {
        this.random = random;
    }

    public void suspect(FailsafeType type, long nowMs, long baseDelayMs, long randomMs) {
        if (!suspected.add(type)) return;
        if (commitAtMs != NOT_ARMED) return;
        long jitter = randomMs > 0 ? random.nextInt((int) Math.min(randomMs, Integer.MAX_VALUE - 1L) + 1) : 0L;
        commitAtMs = nowMs + Math.max(0L, baseDelayMs) + jitter;
    }

    public void withdraw(FailsafeType type) {
        if (!suspected.remove(type)) return;
        if (suspected.isEmpty()) commitAtMs = NOT_ARMED;
    }

    public boolean pending(long nowMs) {
        return commitAtMs != NOT_ARMED && nowMs < commitAtMs;
    }

    public FailsafeType peek() {
        FailsafeType best = null;
        for (FailsafeType t : suspected) {
            if (best == null || t.priority() < best.priority()) best = t;
        }
        return best;
    }

    public FailsafeType poll(long nowMs) {
        if (commitAtMs == NOT_ARMED || nowMs < commitAtMs) return null;
        FailsafeType best = peek();
        suspected.clear();
        commitAtMs = NOT_ARMED;
        return best;
    }

    public void reset() {
        suspected.clear();
        commitAtMs = NOT_ARMED;
    }
}
