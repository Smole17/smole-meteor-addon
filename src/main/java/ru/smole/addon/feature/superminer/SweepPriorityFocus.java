package ru.smole.addon.feature.superminer;

import java.util.List;
import java.util.function.Predicate;

/**
 * Sweep-mode block priority: which priority tier the endpoint pick may choose
 * from, and holding the aim on a chosen priority block until it actually breaks.
 *
 * <p><b>Tier, not per-block aiming.</b> In Sweep the head glides with the attack
 * key held and breaks everything the crosshair crosses, so restricting the
 * <em>endpoint</em> to the highest priority level present changes the direction of
 * the pass and nothing else — the ordinary blocks along the way are still broken
 * and throughput is unaffected. Aiming at each priority block individually would
 * destroy the constant-speed pass this mode exists for.
 *
 * <p><b>Why the hold is separate from the tier.</b> Choosing a prioritised endpoint
 * is not enough when that block is slow to break: the glide reaches it, the block
 * has not finished, and the pass moves on — leaving the wanted block standing. The
 * latch rests the aim on it until it is gone from the candidate set.
 *
 * <p><b>Why there is no exclusion set.</b> A block the tool cannot break is already
 * absent from the caller's candidate list (it filters zero break progress, and the
 * miner's own stuck-block machinery drops blocks it has given up on), so the latch
 * releases by itself when the id disappears. {@link #HOLD_SLACK_TICKS} plus
 * {@link #COOLDOWN_TICKS} exist only so that an upstream bug cannot freeze the
 * sweep at 0 BPS indefinitely.
 *
 * <p>Deliberately free of Minecraft classes so it is unit-testable; the caller
 * supplies its cone/body-level filters as predicates.
 */
public final class SweepPriorityFocus {

    public static final long NO_TARGET = Long.MIN_VALUE;

    /** Ticks of slack beyond the tool's expected break time before a held block is
     *  abandoned. Generous on purpose: overshooting costs a little throughput,
     *  giving up early costs the feature its whole point. */
    public static final int HOLD_SLACK_TICKS = 20;

    /** After giving up on a block, refuse new latches this long. Without it the
     *  next pick re-latches the same block, the budget restarts, and the sweep is
     *  frozen permanently rather than briefly. */
    public static final int COOLDOWN_TICKS = 10;

    private long latchedId = NO_TARGET;
    private int heldTicks = 0;
    private int cooldownTicks = 0;

    /**
     * Highest {@link SweepAimController.Candidate#priority()} among the candidates
     * {@code accept} admits, or 0 when it admits none. The caller restricts its
     * endpoint pick to this level; a tier of 0 admits every candidate, because an
     * unconfigured module gives every candidate priority 0.
     */
    public static int tier(List<SweepAimController.Candidate> candidates,
                           Predicate<SweepAimController.Candidate> accept) {
        int max = 0;
        for (SweepAimController.Candidate c : candidates) {
            if (accept.test(c) && c.priority() > max) max = c.priority();
        }
        return max;
    }

    /**
     * One tick of the focus hold, for a caller that never lets another mechanism
     * take the aim ahead of it. Equivalent to {@link #hold(List, boolean)} with
     * {@code aimTaken} false.
     */
    public SweepAimController.Candidate hold(List<SweepAimController.Candidate> candidates) {
        return hold(candidates, false);
    }

    /**
     * One tick of the focus hold. Returns the candidate the aim must stay on, or
     * null when nothing is held and the caller should run its normal endpoint pick.
     * Call this every tick — the cooldown advances on every call regardless of
     * {@code aimTaken}, but the hold budget ({@link #HOLD_SLACK_TICKS}) only
     * advances on ticks where the caller can actually use the held aim; spending
     * it on a tick where another mechanism (e.g. front-drill) already owns the
     * aim would expire the latch for time it was never actually resting on the
     * block.
     *
     * @param aimTaken true when something else has already claimed the aim this
     *                 tick, so the returned value (always null) must not be used
     *                 and the hold budget must not be spent
     */
    public SweepAimController.Candidate hold(List<SweepAimController.Candidate> candidates, boolean aimTaken) {
        if (cooldownTicks > 0) cooldownTicks--;
        if (latchedId == NO_TARGET) return null;

        SweepAimController.Candidate held = find(candidates, latchedId);
        if (held == null) {           // broke, or dropped upstream as unworkable
            clearLatch();
            return null;
        }
        // Another mechanism (front-drill) owns the aim this tick, so the budget must
        // not be spent: it bounds how long we HOLD a block, and we are not holding it.
        if (aimTaken) return null;
        if (++heldTicks > HOLD_SLACK_TICKS + held.breakTicks()) {
            clearLatch();
            cooldownTicks = COOLDOWN_TICKS;
            return null;
        }
        return held;
    }

    /** Latch a freshly picked endpoint so the aim stays on it until it breaks. A
     *  no-op for an ordinary (level 0) block, for null, and while cooling down. */
    public void latch(SweepAimController.Candidate picked) {
        if (picked == null || picked.priority() <= 0 || cooldownTicks > 0) return;
        latchedId = picked.id();
        heldTicks = 0;
    }

    public long latchedId() {
        return latchedId;
    }

    public void reset() {
        clearLatch();
        cooldownTicks = 0;
    }

    private void clearLatch() {
        latchedId = NO_TARGET;
        heldTicks = 0;
    }

    private static SweepAimController.Candidate find(List<SweepAimController.Candidate> candidates,
                                                     long id) {
        for (SweepAimController.Candidate c : candidates) {
            if (c.id() == id) return c;
        }
        return null;
    }
}
