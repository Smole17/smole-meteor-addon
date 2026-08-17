package ru.smole.addon.feature.superminer;

/**
 * Whether floor blocks (strictly below the feet) may be mined right now.
 *
 * <p>Mining the floor is a one-way descent, so it is normally suppressed while
 * an at-or-above mass still needs work — the top-down rule that stops the miner
 * pitting itself below reachable upper blocks. But the walk target that stands
 * in for "upper mass still to do" is chosen by cluster density, so it is often
 * a distant, denser terrace. Being far away it cannot strand the player, yet
 * refusing the abundant floor underfoot on its account left the miner walking
 * off across a flat field and stalling.
 *
 * <p>So the floor is unlocked whenever the walk target is absent, below the
 * feet, or simply too far to be reached in a step (not "near"). Only a
 * <em>near</em> at-or-above walk target — one about to be worked — still vetoes
 * the floor, preserving the top-down guarantee where it actually matters.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class DigDownPolicy {

    private DigDownPolicy() {}

    /**
     * @param playerY          feet Y of the player
     * @param hasWalkTarget    whether a walk target currently exists
     * @param walkTargetY      feet Y of the walk target (ignored when none)
     * @param walkTargetDistSq squared eye distance to the walk target's center
     * @param nearGateSq       squared "near mass" gate distance (same gate as
     *                         {@code isNearMass}: {@code max(2.5, range*0.6)})
     */
    public static boolean allowed(int playerY, boolean hasWalkTarget, int walkTargetY,
                                  double walkTargetDistSq, double nearGateSq) {
        if (!hasWalkTarget) return true;
        if (walkTargetY < playerY) return true;
        return walkTargetDistSq > nearGateSq;
    }

    /**
     * Whether a mass the miner could <em>walk to</em> should refuse the floor — the
     * operator-sized half of the same question {@link #allowed} answers at arm's length.
     *
     * <p><b>Why this exists.</b> {@link #allowed}'s gate is {@code nearMassGate()},
     * {@code max(2.5, range*0.6)} — about 2.7 blocks. So a genuine face five blocks to the
     * side has never vetoed anything, and by the time the miner is standing next to one the
     * reach has usually thinned enough that {@code DescentGovernor#descendNow} holds and
     * {@code DescentDepthPolicy#floorAllowed} grants the floor through <em>that</em> instead.
     * Reported 2026-08-16 as «копает вниз вместо того, чтобы дойти до массы сбоку». This is
     * the knob that says how far "beside me" reaches.
     *
     * <p><b>Why it cannot become the 2026-07-09 lock.</b> {@code descend-nearby-radius}
     * counted surface-exposed blocks over {@code range * 2} with no reach or LOS gate, which
     * in a solid box is always over any threshold, so descent could never fire. This asks
     * about the ONE block the walker would actually go to ({@code TargetSelector
     * #findWalkTarget}), which is already filtered by the walk exclusions, by
     * {@code hasAirNeighbor}, and by a starvation clear. A mass the body cannot reach gets
     * written off by {@code excludeWalkColumn}/{@code excludeWalkCluster} on the normal path,
     * the target changes, and this lifts on its own. The input is self-clearing, which is
     * exactly what the reverted radius's was not.
     *
     * @param hasWalkTarget    whether a walk target currently exists
     * @param viable           {@code TargetSelector#walkTargetViable} — a genuine cluster
     *                         rather than the lone-straggler fallback
     * @param playerY          feet Y of the player
     * @param walkTargetY      feet Y of the walk target (ignored when none)
     * @param walkTargetDistSq squared eye distance to the walk target's center
     * @param holdRadiusSq     squared {@code walk-before-descend} radius; {@code <= 0} is off
     * @return {@code true} to refuse the floor and go work the mass instead
     */
    public static boolean walkMassHolds(boolean hasWalkTarget, boolean viable,
                                        int playerY, int walkTargetY,
                                        double walkTargetDistSq, double holdRadiusSq) {
        if (holdRadiusSq <= 0.0) return false;   // knob off: today's behaviour, bit for bit
        if (!hasWalkTarget) return false;
        // A lone straggler is not worth the ground under our feet. Viability is
        // WalkTargetPolicy's cluster floor, the same one SweepAbandonPolicy was written
        // for: trekking after one crumb is the slow, robotic behaviour, not the cure.
        if (!viable) return false;
        // Mass BELOW the feet is not a reason to refuse to descend — it is the reason to.
        if (walkTargetY < playerY) return false;
        return walkTargetDistSq <= holdRadiusSq;
    }
}
