package ru.smole.addon.feature.superminer.failsafe;

import java.util.EnumSet;
import java.util.Random;

/**
 * Two-phase arbitration between failsafe suspicions.
 *
 * <p>A detector never acts. It {@link #suspect}s, which enqueues the type and arms
 * <em>one</em> randomised commit window; only when that window elapses does
 * {@link #poll} hand back the highest-priority suspicion. Three things fall out of
 * that, and all three are the reason both reference macros are built this way:
 *
 * <ul>
 *   <li><b>Reacting instantly is itself a tell.</b> A staff member who rotates a
 *       player and sees the macro stop within one tick has learned more than if it
 *       had kept mining. The window puts a human-scale, never-repeating latency
 *       between the stimulus and the response.</li>
 *   <li><b>One event, one reaction.</b> A single check usually trips several
 *       detectors — a forced rotation arrives with a teleport. Collapsing them into
 *       one commit means the module reacts to the cause, not three times to the
 *       symptoms.</li>
 *   <li><b>Detectors get to change their minds.</b> Anything that explains itself
 *       inside the window can {@link #withdraw}. That is what separates a real
 *       intervention from a lag rubber-band or the bait of rotating a player and
 *       rotating them straight back — reacting to the bait is self-incriminating.</li>
 * </ul>
 *
 * <p>Pure; time is passed in as {@code nowMs} and the only nondeterminism is the
 * injected {@link Random}, so it is fully unit-testable.
 */
public final class FailsafeArbiter {

    private static final long NOT_ARMED = Long.MIN_VALUE;

    private final Random random;
    private final EnumSet<FailsafeType> suspected = EnumSet.noneOf(FailsafeType.class);
    private long commitAtMs = NOT_ARMED;

    public FailsafeArbiter(Random random) {
        this.random = random;
    }

    /**
     * Register a suspicion. The first one arms the commit window; later ones join
     * the window in flight rather than restarting it, so a burst of symptoms cannot
     * postpone the reaction indefinitely.
     *
     * @param baseDelayMs minimum wait before committing
     * @param randomMs    extra uniform wait on top, so the latency never repeats
     */
    public void suspect(FailsafeType type, long nowMs, long baseDelayMs, long randomMs) {
        if (!suspected.add(type)) return;
        if (commitAtMs != NOT_ARMED) return;
        long jitter = randomMs > 0 ? random.nextInt((int) Math.min(randomMs, Integer.MAX_VALUE - 1L) + 1) : 0L;
        commitAtMs = nowMs + Math.max(0L, baseDelayMs) + jitter;
    }

    /** Drop a suspicion that explained itself. Disarms the window once nothing is
     *  left queued, so an anomaly that reverted costs nothing at all. */
    public void withdraw(FailsafeType type) {
        if (!suspected.remove(type)) return;
        if (suspected.isEmpty()) commitAtMs = NOT_ARMED;
    }

    /** True while a suspicion is queued and the window has not yet elapsed. The
     *  caller freezes movement here — the reference macros stop walking the moment
     *  something is suspected, and only decide what to do when the window is up. */
    public boolean pending(long nowMs) {
        return commitAtMs != NOT_ARMED && nowMs < commitAtMs;
    }

    /**
     * The type {@link #poll} would commit, without committing it and without waiting
     * for the window — or null when nothing is queued.
     *
     * <p>This exists for the freeze. The caller stops moving the moment anything is
     * suspected, and once each detector carries its own {@link ReactionOverride} it
     * cannot decide whether that freeze applies without knowing WHICH detector is
     * waiting: a check pinned to {@code AlertOnly} must keep mining right through
     * its own pending window. {@link #poll} answers that question only after the
     * window has elapsed, which is one full commit too late to be any use here.
     */
    public FailsafeType peek() {
        FailsafeType best = null;
        for (FailsafeType t : suspected) {
            if (best == null || t.priority() < best.priority()) best = t;
        }
        return best;
    }

    /** The committed type, exactly once, or null. Committing clears the queue: a
     *  fresh suspicion after this starts a fresh window. */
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
