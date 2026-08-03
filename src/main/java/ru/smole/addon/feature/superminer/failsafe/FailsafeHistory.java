package ru.smole.addon.feature.superminer.failsafe;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * How often something has happened lately.
 *
 * <p>Two rules in the failsafe layer are rate rules rather than event rules, and
 * both are here for the same reason: a single occurrence is ordinary and a burst
 * is not. A staff member who probes the same client three times in a quarter of an
 * hour is working on it deliberately, and answering that with three identical
 * pauses is a stronger signal than the one the arbiter's jitter was added to hide.
 * A chat trigger that matches three times in five minutes is not catching staff, it
 * is matching a server broadcast, and leaving it armed wedges the module.
 *
 * <p>Deliberately holds no event type. Each instance tracks one kind of event; a
 * type field would be constant in every instance that exists.
 *
 * <p>Pure; time is passed in as {@code nowMs}.
 */
public final class FailsafeHistory {

    /** Bound, so a detector stuck in a loop cannot grow this for a whole session.
     *  Far above any threshold anyone would set — this is a leak guard, not a
     *  policy. */
    static final int MAX_ENTRIES = 64;

    private final Deque<Long> entries = new ArrayDeque<>();

    public void record(long nowMs) {
        entries.addLast(nowMs);
        while (entries.size() > MAX_ENTRIES) entries.removeFirst();
    }

    /**
     * @param windowMs how far back to look; an entry exactly {@code windowMs} old
     *                 counts, one a millisecond older does not
     * @return entries recorded in {@code [nowMs - windowMs, nowMs]}
     */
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
