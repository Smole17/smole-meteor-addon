package ru.smole.addon.feature.superminer;

/**
 * How much a configured mining priority is worth when choosing which reachable
 * block to break next.
 *
 * <p>Priority is an <em>ordering</em>, never a filter: level 0 means "ordinary",
 * not "do not mine". It is also reach-local — it reorders blocks the miner can
 * already reach and never sends it walking toward a distant one.
 *
 * <p>The two call sites work in different units (the sweep selector's cost is in
 * degrees of head turn, the reachable-block selector's is in squared blocks), so
 * this class exposes one conversion per site and both are driven by the same
 * user-facing strength percentage.
 *
 * <p><b>{@link #MAX_DEG} is load-bearing, not a tuning knob.</b> 90 degrees covers
 * the entire forward working cone at mining reach, so priority can reorder
 * everything a player would be looking at — but a block <em>behind</em> the player
 * can never win selection on priority alone. Without that ceiling this feature
 * would reintroduce the already-root-caused behind-oscillation bug (the crosshair
 * dragged to a block behind the mining face and back), and it would violate the
 * module's no-spins design principle.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class BlockPriorityPolicy {

    private BlockPriorityPolicy() {}

    /** Highest priority level the GUI offers. Higher values clamp to it. */
    public static final int MAX_LEVEL = 5;

    /** Head-turn (degrees) that one priority level is worth at full strength. */
    public static final float DEG_PER_LEVEL = 18f;

    /** Hard ceiling on the head-turn priority can ever justify. Equal to
     *  MAX_LEVEL * DEG_PER_LEVEL by construction, so every level the GUI permits
     *  is distinct and nothing saturates inside the allowed range. */
    public static final float MAX_DEG = MAX_LEVEL * DEG_PER_LEVEL;

    /**
     * Sweep selection-cost reduction, in degrees, for a candidate of this
     * priority. Always {@code <= 0} and never below {@code -MAX_DEG}; the caller
     * adds it to the candidate's {@code costBias}, which
     * {@code SweepAimController.selectBest} minimises together with the angular
     * distance.
     */
    public static float sweepBias(int priority, int strengthPct) {
        int level = clampLevel(priority);
        int strength = clampStrength(strengthPct);
        // Early return keeps this exactly +0.0f rather than -0.0f, which compares
        // unequal to 0f under JUnit's bitwise float assertions.
        if (level == 0 || strength == 0) return 0f;
        return -level * DEG_PER_LEVEL * strength / 100f;
    }

    /**
     * Reachable-target score bonus, in <em>squared</em> blocks, for a candidate of
     * this priority. The caller subtracts it from the candidate's squared eye
     * distance. Never negative and never greater than {@code rangeSq}: at full
     * strength a top-level block outranks any lower-priority block anywhere in
     * reach, yet priority can still never pull the selection outside reach.
     *
     * @param rangeSq squared mining range; non-positive yields no bonus
     */
    public static double reachBonusSq(int priority, int strengthPct, double rangeSq) {
        int level = clampLevel(priority);
        int strength = clampStrength(strengthPct);
        if (level == 0 || strength == 0 || rangeSq <= 0.0) return 0.0;
        return (double) level / MAX_LEVEL * rangeSq * strength / 100.0;
    }

    private static int clampLevel(int priority) {
        return Math.max(0, Math.min(MAX_LEVEL, priority));
    }

    private static int clampStrength(int strengthPct) {
        return Math.max(0, Math.min(100, strengthPct));
    }
}
