package ru.smole.addon.feature.superminer;

/**
 * Whether the miner should climb ONE layer up onto an adjacent ledge rather than
 * keep working the layer it is on.
 *
 * <p>SuperMiner's vertical movement was one-way: {@link LayerDescentPolicy}
 * decided "this layer is spent" and the only outcome was to dig the floor.
 *
 * <p>This originally forked that same decision, which looked free — a spent
 * layer is left either way, so only the direction was in question. In-game
 * measurement killed that: {@code descendNow()} needs the reachable at-or-above
 * -feet blocks to have thinned to at most three, and a miner working a real
 * face has thirty to fifty in range at all times. The fork was never reached in
 * a 45-second session, so the ascent never rolled once. The trigger is now the
 * one originally asked for — a standable ledge beside you with mass above it —
 * and BPS is protected by {@code ledgeUpperMass > hereUpperMass} instead: a hop
 * must buy reach that standing put does not already have. Both counts come from
 * the caller over the SAME population (blocks at or above the ledge's feet Y),
 * differing only in the vantage point, so the comparison cannot degenerate.
 *
 * <p>The roll ({@code rollPct} vs {@code chancePct}) is what makes the behaviour
 * read as human: sometimes up, sometimes on, with no fixed alternation for an
 * observer to lock onto. The caller draws the roll so this class stays
 * deterministic.
 *
 * <p>{@code ledgeY <= cycleTopY} is a hard ceiling: an ascent may only recover
 * height lost to descending, never climb above where the mine cycle started. An
 * unanchored {@code cycleTopY} ({@link Integer#MIN_VALUE}) fails closed.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes (mirrors
 * {@link DescentDepthPolicy} / {@link DigDownPolicy}). The ledge search and the
 * hop itself need the world and stay in {@code SuperMiner}.
 */
public final class AscentPolicy {

    private AscentPolicy() {}

    /**
     * @param ledgeFound     whether a standable ledge one block up was located
     * @param ledgeUpperMass wanted blocks at or above the ledge in reach from standing ON it
     * @param hereUpperMass  the same population, counted from where the player stands now
     * @param minUpperMass   how much of that mass makes the hop worth it at all
     * @param ledgeY         feet Y of the candidate ledge
     * @param cycleTopY      tracked top of the current mine; {@link Integer#MIN_VALUE} = unanchored
     * @param cooldownReady  whether the post-attempt cooldown has elapsed
     * @param rollPct        caller's dice roll, 0..99
     * @param chancePct      configured ascent chance in percent; {@code <= 0} disables
     * @return {@code true} to climb
     */
    public static boolean shouldAscend(boolean ledgeFound,
                                       int ledgeUpperMass, int hereUpperMass, int minUpperMass,
                                       int ledgeY, int cycleTopY,
                                       boolean cooldownReady,
                                       int rollPct, int chancePct) {
        if (chancePct <= 0) return false;                  // feature off
        if (!ledgeFound || !cooldownReady) return false;
        if (cycleTopY == Integer.MIN_VALUE) return false;  // no anchor: fail closed
        if (ledgeY > cycleTopY) return false;              // ceiling
        if (!massQualifies(ledgeUpperMass, hereUpperMass, minUpperMass)) return false;
        return rollPct < chancePct;
    }

    /**
     * Whether a candidate ledge carries enough mass to be worth a hop: enough to
     * work at all, and strictly more than the spot already being stood on offers.
     *
     * <p>Public so the arming diagnostic can report this stage of the funnel by
     * asking the policy instead of restating the rule. A counter that drifts from
     * the decision it claims to describe is worse than no counter, and this
     * feature already shipped once with no way to see which gate was starving it.
     *
     * @param ledgeUpperMass wanted blocks at or above the ledge in reach from ON it
     * @param hereUpperMass  the same population, counted from where the player stands
     * @param minUpperMass   absolute floor below which no hop is worth taking
     */
    public static boolean massQualifies(int ledgeUpperMass, int hereUpperMass, int minUpperMass) {
        return ledgeUpperMass >= minUpperMass && ledgeUpperMass > hereUpperMass;
    }

    /**
     * Whether one scanned block counts toward a candidate ledge's "is the layer
     * above worth climbing to" mass: it must sit at or above the ledge's own feet
     * level, and be within reach of an eye standing on that ledge.
     *
     * @param posY     block Y
     * @param ledgeY   feet Y of the candidate ledge
     * @param distSq   squared distance from the ledge eye to the block centre
     * @param rangeSq  squared mining range
     */
    public static boolean countsAsUpperMass(int posY, int ledgeY, double distSq, double rangeSq) {
        return posY >= ledgeY && distSq <= rangeSq;
    }
}
