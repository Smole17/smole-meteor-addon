package ru.smole.addon.feature.superminer;

/**
 * Up, down, or neither — the single ordered vertical verdict.
 *
 * <p><b>Why this exists.</b> Ascent and descent used to be two independent triggers with a veto
 * between them: {@code AscentGovernor} returned null outright whenever {@code descendNow} held, so
 * the two were never actually compared and descent simply won. Worse, each trigger asked its own
 * differently-shaped question — descent counted everything at or above the feet, ascent counted a
 * cylinder at body level — so there was no sense in which they could agree or disagree. Here they
 * are one answer, and <b>the order of the rules is the arbitration</b>.
 *
 * <p><b>Comparisons, not thresholds.</b> Three features in this module have now been killed by a
 * saturating count used as a trigger: {@code descend-nearby-radius} (2026-07-09, reverted), the
 * first ascent trigger (at-or-below the feet — the floor is always there) and the shipped one (a
 * 120-cell cylinder at body level — the walls are always there). A saturating count is safe as a
 * VETO, where saturation means "do nothing", and fatal as a TRIGGER, where it means "never". The
 * escape is arithmetic: two counts taken the same way over the same geometry saturate together,
 * and the ubiquitous mass cancels out of their difference. So nothing here compares a count
 * against a constant.
 *
 * <p><b>Feasibility is deliberately not an input.</b> This decides the direction; whether there is
 * anywhere to climb from where the body stands is a world probe and belongs to
 * {@code AscentGovernor}. Keeping them apart is what preserves the {@code arm} word — "the trigger
 * fired and there was nowhere to go" — which is the one readout that tells a dead trigger from a
 * starved one, and which a carvability input would make unreachable by construction.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class VerticalChoicePolicy {

    private VerticalChoicePolicy() {}

    /** Which way the body should move next, if either. */
    public enum Choice {
        /**
         * No vertical preference. <b>Not</b> a refusal to descend: the floor permission falls
         * through to {@code DescentDepthPolicy#floorAllowed}'s existing behaviour, which is how
         * the miner descends most of the time (see {@code DigDownPolicy}).
         */
        STAY,
        /** Climb a layer, if {@code AscentGovernor} can find a route. */
        UP,
        /** Prefer the floor — {@code DescentGovernor#descendNow}, unchanged. */
        DOWN
    }

    /**
     * The verdict for this tick.
     *
     * <p>{@link Choice#DOWN} is currently computed and not consumed as such: {@code
     * AscentGovernor} only compares this method's result against {@link Choice#UP}, and
     * descent reads {@code DescentGovernor#descendNow} for itself rather than this return
     * value. So "UP outranks DOWN" is realised purely by rule 4 being checked before rule 5
     * inside this method — a future edit must not reorder them on the assumption that DOWN
     * being unread elsewhere makes it inert.
     *
     * @param dwelling   {@code DescentGovernor#dwelling} — the layer pace is holding
     * @param capped     {@code DescentGovernor#capped} — the depth cap is refusing the floor
     * @param descendNow {@code DescentGovernor#descendNow} — the descent decision
     * @param depth      {@code cycleTopY - feetY}: layers below the tracked top of the mine
     * @param massUp     mineable in-list blocks two and three layers above the feet
     * @param massHere   the same at the feet and one above them
     * @param massDown   the same one and two layers below the feet
     */
    public static Choice choose(boolean dwelling, boolean capped, boolean descendNow,
                                int depth, int massUp, int massHere, int massDown) {
        // 1. The pace outranks everything, in both directions. It is also the anti-elevator
        //    hysteresis, for free: LayerDwellPolicy#track restarts the layer clock on ANY change
        //    of feet Y, so a completed climb shuts the floor and the next climb alike.
        if (dwelling) return Choice.STAY;
        // 2. The cap has spent its whole life refusing the floor with nothing to escalate to,
        //    which is how the miner ended up grinding a spent band until the starvation valve let
        //    it sink anyway. Give it somewhere to go.
        if (capped) return Choice.UP;
        // 3. At or above the tracked mine top there is nothing overhead to climb into. Guarding
        //    here rather than inside rule 4 is deliberate: it must skip the mass comparison
        //    entirely, not merely lose it.
        if (depth <= 0) return descendNow ? Choice.DOWN : Choice.STAY;
        // 4. Strictly greater than BOTH neighbours. Beating the floor while tying the face means
        //    the face is still worth mining where the body already stands.
        if (massUp > massHere && massUp > massDown) return Choice.UP;
        // 5-6. Nothing wanted up: today's descent decision stands, and otherwise no preference.
        return descendNow ? Choice.DOWN : Choice.STAY;
    }

    /**
     * The {@code asc} word for a verdict that was not {@link Choice#UP}.
     *
     * <p>Named in its own method rather than returned from {@link #choose} so the verdict type
     * stays the three things a caller can act on. <b>The guard order here must match
     * {@link #choose}'s</b> — a word naming a guard that did not actually fire is worse than no
     * word at all, and {@code VerticalChoicePolicy#the_refusal_word_shares_the_choice_order}
     * sweeps the input space to hold the two together.
     */
    public static String refusalWord(boolean dwelling, int depth) {
        if (dwelling) return AscentStepPolicy.OFF_DWELL;
        if (depth <= 0) return AscentStepPolicy.OFF_TOP;
        return AscentStepPolicy.OFF_MASS;
    }
}
