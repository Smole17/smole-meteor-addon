package ru.smole.addon.feature.superminer.failsafe;

import java.util.ArrayDeque;
import java.util.Deque;

public final class FailsafeHistory {

    static final int MAX_ENTRIES = 64;

    private final Deque<Long> entries = new ArrayDeque<>();

    public void record(long nowMs) {
        entries.addLast(nowMs);
        while (entries.size() > MAX_ENTRIES) entries.removeFirst();
    }

    public int countWithin(long windowMs, long nowMs) {
        long cutoff = nowMs - Math.max(0L, windowMs);
        int n = 0;
        for (long at : entries) {
            if (at >= cutoff && at <= nowMs) n++;
        }
        return n;
    }

    int size() {
        return entries.size();
    }

    public void reset() {
        entries.clear();
    }
}
