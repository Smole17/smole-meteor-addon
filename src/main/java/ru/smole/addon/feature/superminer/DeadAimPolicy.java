package ru.smole.addon.feature.superminer;

/**
 * Whether the crosshair is resting somewhere that can never produce a break — and
 * therefore whether the next head-turn is free.
 *
 * <p>The turn-worth veto ({@link SweepPassPolicy#turnWorth}) refuses a pass that does not
 * pay for the head-turn it costs, and the pass latch holds an endpoint until the glide
 * reaches it. Both are economies, and both price the turn against <em>what the head would
 * otherwise be doing</em>. Neither ever asked what that was.
 *
 * <p>Measured 2026-08-04, the first side-by-side of {@code [SM diag]} against
 * {@code [SM observe]}: the bot averaged 16.8 BPS over 23 windows against the human's
 * 18.3, both peaking at 20.1, and the entire 1.5 BPS gap was 34 ticks censused {@code wl}
 * — the crosshair on WorldGuard-protected mass with the attack key released. Those did not
 * arrive as scattered grazes. They came in runs of 9 and 14 consecutive ticks, three
 * quarters of a second each, in windows that scored 8.0 and 4.0 BPS. A transit across one
 * block at sweep speed takes under two ticks, so a 14-tick run is not a head crossing dead
 * mass; it is a head <em>parked</em> on it.
 *
 * <p>Two mechanisms park it there, and this answers both:
 * <ul>
 *   <li>{@code parkHeadKeepMining} withholds the turn on the stated premise that "the
 *       crosshair is still resting on the face it was mining, vanilla keeps breaking
 *       whatever is under it". True on live mass, false on protected mass — and nothing
 *       checked which. The gate that would have answered runs on the very same tick.</li>
 *   <li>The pass latch keeps gliding to a far endpoint. {@code SweepPassPolicy#harvest}
 *       drops a pass whose corridor has emptied of <em>candidates</em>, but protected
 *       blocks were never candidates, so a corridor made of them reads as a corridor made
 *       of air — and a glide across it is held to the end.</li>
 * </ul>
 *
 * <p>The rule this encodes: <b>an economy that prices a turn must know what the head is
 * doing instead.</b> When the answer is "nothing, and it will go on being nothing", the
 * turn costs nothing and no floor may refuse it. That is the same shape as
 * {@link TurnVetoFuse} — which suspends the veto once a refusal is proven to buy nothing —
 * applied one layer earlier, to the aim rather than to the body.
 *
 * <p>Deliberately a RUN and not a single tick. One dead tick is an ordinary graze mid-pass,
 * and re-picking on it would stutter the head on every crossing; that is precisely the
 * mistake the creep made when it stopped the BODY for a graze
 * (see the 2026-08-04 crosshair-graze fix). {@link #DEAD_RUN_TICKS} is the shortest run
 * that cannot be a transit.
 *
 * <p><b>Two runs, because "cannot be a transit" has two answers.</b> The threshold above
 * asks how LONG the crosshair has sat on dead mass, and three ticks is the shortest length
 * that outruns a crossing. But a crossing also has a second property the rule never
 * looked at: a head that is crossing something is <em>moving</em>. Measured 2026-08-07,
 * that omission was most of what was left. Sorting 484 windows by {@code hd still} gives a
 * monotone throughput gradient — 15.66 BPS at a head that never stops, 8.48 at one still
 * six ticks a second — and {@code off}, the gap between the commanded aim and the live
 * head, FALLS along it. The head is not failing to fly somewhere; it has arrived and
 * parked. {@link #DEAD_RUN_TICKS} saw none of it: 330 of those 484 windows never reached a
 * run of three, and bled 3.45 gated ticks a second anyway.
 *
 * <p>So {@link #STILL_RUN_TICKS} applies the same question to the other property. Nothing
 * about it can shorten a glide: head movement clears the still run on the very tick it
 * happens, so a pass crossing a long stretch of protected rim remains the exclusive
 * business of {@link #DEAD_RUN_TICKS}, however long it takes. The only ticks the new run
 * can reach are ones where the head was motionless and breaking nothing — which is the
 * definition of the park, and the opposite of a transit.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class DeadAimPolicy {

    /**
     * Consecutive gated ticks before the aim is written off as dead.
     *
     * <p>Three: at 20 ticks a second the crosshair crosses about one block per tick at
     * sweep speed, so one or two gated ticks is a block or two of protected rim passing
     * under a healthy glide. Three is already 0.15s of a head that has broken nothing,
     * and the runs this exists to end were 9 and 14.
     */
    public static final int DEAD_RUN_TICKS = 3;

    /**
     * Consecutive gated ticks with a MOTIONLESS head before the aim is written off.
     *
     * <p>Two, and the asymmetry with {@link #DEAD_RUN_TICKS} is the whole point. That
     * threshold is sized for a <em>transit</em> — the crosshair crossing a block or two of
     * protected rim on its way somewhere useful — and a transit has a moving head by
     * definition. So the moment the head stops, the premise the threshold was sized on is
     * gone, and holding to three is protecting a case that cannot occur.
     *
     * <p>Measured 2026-08-07 over 484 windows. Sorting them by {@code hd still} — ticks
     * the head moved less than {@link
     * ru.smole.addon.feature.superminer.runtime.MinerDiagnostics#HEAD_STILL_DEG} — gives a
     * monotone gradient in throughput:
     *
     * <pre>
     *   still 0-1 ticks/s   n=140   15.66 BPS   wl 0.48   flr 0.01   off 24.7 deg
     *   still 1-3           n=133   13.36 BPS   wl 0.72   flr 0.32   off 17.5
     *   still 3-6           n=175   10.75 BPS   wl 1.58   flr 1.05   off 12.4
     *   still 6+            n= 36    8.48 BPS   wl 2.42   flr 1.06   off 15.5
     * </pre>
     *
     * <p>{@code off} — the gap between the angle the aim commanded and where the live head
     * is — <b>falls</b> as the stillness rises. That is what makes this a park and not a
     * lag: a head that had been failing to fly a far aim would show the opposite. It has
     * arrived, stopped, and settled on mass the gate refuses, which the climbing {@code wl}
     * and {@code flr} columns say outright.
     *
     * <p>{@link #DEAD_RUN_TICKS} never saw any of it. 330 of those 484 windows peaked at a
     * gated run of two or less, so the transit threshold did not fire once in 68% of the
     * session — while those same windows bled 3.45 gated ticks a second, worth about
     * 1.08 BPS each.
     *
     * <p>Why not one: the ease decelerates through zero at a pass endpoint, so a single
     * motionless tick is an artifact of the glide's own shape. Two consecutive is a tenth
     * of a second in which the head neither moved nor broke anything, and no ease produces
     * that.
     */
    public static final int STILL_RUN_TICKS = 2;

    private int run;
    private int stillRun;
    private int windowTicks;
    private int windowStillTicks;
    private int windowLongestRun;

    /**
     * One tick of the break gate's verdict, and of what the head was doing while it stood.
     *
     * @param gated    the crosshair rests where nothing can break — outside the wanted set,
     *                 on a floor block the vertical brakes refuse, or on no block at all.
     *                 Timing refusals (the attack-cooldown latch,
     *                 {@code pause-mining-while-moving}) are NOT this: they resolve on their
     *                 own within a tick or two and turning the head does not help them.
     * @param headStill the head moved less than {@code HEAD_STILL_DEG} this tick — the same
     *                 measure and the same constant the {@code hd} census prints, so the
     *                 log and the decision can never disagree about what "still" meant.
     */
    public void tick(boolean gated, boolean headStill) {
        if (!gated) {
            run = 0;
            stillRun = 0;
            return;
        }
        run++;
        windowTicks++;
        if (run > windowLongestRun) windowLongestRun = run;
        // Head movement re-arms the transit protection even mid-run: a glide across a long
        // stretch of dead mass must stay the business of DEAD_RUN_TICKS alone, however
        // long it is, or this rule becomes the stutter the class comment refuses.
        if (headStill) {
            stillRun++;
            windowStillTicks++;
        } else {
            stillRun = 0;
        }
    }

    /** Whether the aim has been dead long enough that the turn away from it is free. */
    public boolean dead() {
        return run >= DEAD_RUN_TICKS || stillRun >= STILL_RUN_TICKS;
    }

    /** Live consecutive gated ticks. */
    public int run() {
        return run;
    }

    /** Gated ticks this diagnostics window. */
    public int windowTicks() {
        return windowTicks;
    }

    /**
     * ...of those, the ones the head spent motionless — the park this rule exists to end.
     *
     * <p>Printed beside the gated total because the pair is the whole diagnosis: gated
     * ticks with the head MOVING are transit and are supposed to be there, gated ticks with
     * it STILL are the loss. A session where the two are equal is a head that never glides;
     * one where {@code still} is near zero is a head that never parks, and this rule is
     * costing nothing and buying nothing.
     */
    public int windowStillTicks() {
        return windowStillTicks;
    }

    /** The longest single run this diagnostics window — the one that names the stall. */
    public int windowLongestRun() {
        return windowLongestRun;
    }

    /**
     * End the diagnostics window without touching the live run.
     *
     * <p>The window boundary falls on an arbitrary tick, mid-stall as often as not.
     * Zeroing {@link #run} here would hand the veto back to a head still parked on dead
     * mass, once a second, for as long as the stall lasted.
     */
    public void clearWindow() {
        windowTicks = 0;
        windowStillTicks = 0;
        windowLongestRun = 0;
    }

    /** Forget everything: the sweep is starting over (state change, relocation, toggle). */
    public void clear() {
        run = 0;
        stillRun = 0;
        clearWindow();
    }
}
