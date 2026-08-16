package ru.smole.addon.feature.superminer;

/**
 * What it costs the sweep to stand on a block instead of crossing it.
 *
 * <p>The other half of {@link AimCommitPolicy}. That class decides WHETHER the head must
 * latch onto a target — a block the tool cannot take down in the one tick a crossing gives
 * it has to be held until it breaks — and its javadoc says so of the pass endpoint in
 * particular: "the endpoint is the one block the pass does not merely cross: the head lands
 * there and the aim commit holds it until it breaks, however long that takes."
 *
 * <p>Only the first half of that sentence ever reached the arithmetic.
 * {@code SweepPassPolicy.harvest} stopped COUNTING a slow block in the corridor, and the
 * endpoint was rightly exempted from the count — but it was also, silently, exempt from any
 * COST. So a 2-tick gravel endpoint and a 1-tick sand endpoint were worth the same 1 for the
 * same {@code turn + REAIM_COST_DEG}, while one of them parks the head for an extra tick and
 * the other does not, and the nearer one won. That is the reported «выберет гравий, который
 * не ломается моментально».
 *
 * <p>This class is the missing price. The denominator of {@code pick} is degrees of
 * <em>equivalent travel</em> and the head travels at {@code sweep-speed}, so a tick of
 * standing still converts into that unit directly, with no tuning constant to pick:
 *
 * <pre>  degPerTick = sweep-speed / 20   // 25 degrees at the default 500 deg/s  </pre>
 *
 * <p>Derived from the live setting rather than frozen, so the charge stays honest when the
 * speed is tuned: at 250 deg/s a grinding tick really is worth only 12.5 degrees of travel.
 *
 * <p>Uncapped on purpose. Stone under a shovel is ~150 ticks and earns +3725 degrees, which
 * is worth nothing against anything else in reach — correct, that is the complaint at its
 * extreme — while two slow blocks still order properly against each other, so "grind the
 * gravel, not the stone" falls out of the same expression with no special case.
 *
 * <p>Pure, so it is unit-testable without Minecraft classes.
 */
public final class LatchCostPolicy {

    private LatchCostPolicy() {}

    /** Minecraft's fixed tick rate. */
    private static final float TICKS_PER_SECOND = 20f;

    /** Degrees of equivalent head travel one tick of latched time is worth. */
    public static float degPerTick(double sweepSpeedDegPerSec) {
        return (float) (sweepSpeedDegPerSec / TICKS_PER_SECOND);
    }

    /**
     * What an endpoint with this break time adds to the cost of the pass that ends on it.
     *
     * <p>The threshold is read from {@link AimCommitPolicy#ONE_SHOT_TICKS} and never
     * re-stated: "how many ticks a pass gives a block" is one fact, and a second copy of it
     * that drifted would price passes the corridor is not counting.
     *
     * <p>Zero is charged nothing, and that is safe rather than right. Zero does not mean
     * "no estimate" — {@code BlockScanner} writes it when {@code breakDelta <= 0}, i.e. the
     * held tool makes no progress at all — so charging it nothing makes the one block the
     * tool certainly cannot break the cheapest endpoint in the pool. It never gets the
     * chance because {@code TargetSelector} drops {@code breakDelta <= 0} from the aim pool
     * before any of this is asked. If that filter ever relaxes, zero must become the
     * <em>maximum</em> charge here, not the minimum.
     *
     * @param breakTicks   the tool's expected break time for the block, in ticks, as
     *                     {@link BreakTiming#classify} estimates it
     * @param degPerTick   from {@link #degPerTick}
     */
    public static float extraDeg(int breakTicks, float degPerTick) {
        if (AimCommitPolicy.crossable(breakTicks)) return 0f;
        return (breakTicks - AimCommitPolicy.ONE_SHOT_TICKS) * degPerTick;
    }
}
