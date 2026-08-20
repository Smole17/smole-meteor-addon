package ru.smole.addon.feature.superminer;

/**
 * Whether the module has stopped producing for long enough that walking is no longer the answer.
 *
 * <h2>The defect this exists for</h2>
 *
 * <p>{@link StrandedEscapePolicy} already knows that "below the band with nothing to mine" means
 * climb rather than park. It never got the chance. It hangs off the crumb-stop in
 * {@code MinerStateMachine#tick}, and the crumb-stop asks {@code selector.sweepOnlyCrumbsLeft()}
 * — a test of the POOL. A body stranded at the bottom of the shaft it just dug has a full pool:
 * measured 2026-08-20 at 17:48, {@code scan 534}, walk-target census {@code wtgt 534 bur52 wx414
 * sx0 via44}. Forty-four viable places to walk to, so the pool test says "not crumbs", so the
 * crumb-stop stands down, so the escape is never reached.
 *
 * <p>The result was <b>265 seconds at 0.02 BPS</b> — five blocks broken, 5125 walk ticks, 96
 * mining ticks — immediately after 45 seconds at <b>14.98 BPS</b>. The cliff lands on the tick
 * {@code depth} reaches its cap: the body mined its way from depth 1 to 16 in 49 seconds,
 * exhausted the column, and could not get back out. {@code asc off:state} held 266 of 310
 * windows, because {@code AscentGovernor} refuses outside MINING and the state a strand produces
 * is WALK.
 *
 * <h2>Why this asks a different question</h2>
 *
 * <p>No inspection of the candidate pool can see that run: the pool was never empty. The
 * question that separates it from healthy mining is not "is there anything out there?" but
 * <b>"am I producing?"</b>, and the only honest evidence of producing is a block coming off.
 * Hence the single input. State is deliberately NOT one: the 63-second dead run carried 32
 * mining ticks and the 134-second one carried 34, so "the state says MINING" excuses nothing.
 *
 * <h2>Where the numbers come from</h2>
 *
 * <p>{@link #DRY_TICKS} is read off the measured distribution of zero-break runs rather than
 * chosen. Across 1446 windows of two sessions the runs were, in order: 134, 132, 63, 50, 23,
 * 21, 13, 12, 10, 8, 7, 6, 6, 5, 4 seconds. The tail below 10 seconds is ordinary — a walk to
 * a mass 20 blocks away at 4.3 blocks/second is 4.6 seconds and legitimately breaks nothing —
 * and everything at or above it was a genuine dead run. Ten seconds is the first threshold that
 * separates the two, and it answers the 265-second run 26 times sooner.
 *
 * <p>The budget is {@link StrandedEscapePolicy#ESCAPE_BUDGET_TICKS} and not a second number,
 * because it bounds the same drive for the same reason: a strand with no way up must cost a
 * bounded amount and then hand back. What differs is what happens AFTER the budget: the depth
 * trigger falls back to parking, which is safe because it fires only on an empty pool. Here the
 * pool is full and parking would be the 265 seconds over again, so a spent budget re-arms
 * instead — {@link #exhausted} tells the caller to zero both counters, giving a bounded 50%
 * duty cycle for as long as nothing breaks.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class WalkFutilityPolicy {

    private WalkFutilityPolicy() {}

    /**
     * Consecutive ticks without a single block coming off before the walk is called futile.
     *
     * <p>200 — ten seconds. See the class note for the distribution it is read off.
     */
    public static final int DRY_TICKS = 200;

    /**
     * Whether this tick belongs to a futility escape.
     *
     * @param ticksSinceBreak  consecutive ticks since the last block broke, by either aperture
     * @param escapeTicksSpent ticks already spent on THIS escape
     */
    public static boolean escaping(int ticksSinceBreak, int escapeTicksSpent) {
        if (ticksSinceBreak < DRY_TICKS) return false;
        return escapeTicksSpent < StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
    }

    /**
     * Whether the escape has spent its budget without producing and both counters must be
     * re-armed, so a strand that outlasts one attempt keeps being answered.
     */
    public static boolean exhausted(int ticksSinceBreak, int escapeTicksSpent) {
        if (ticksSinceBreak < DRY_TICKS) return false;
        return escapeTicksSpent >= StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
    }
}
