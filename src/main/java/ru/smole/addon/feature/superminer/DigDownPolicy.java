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
}
