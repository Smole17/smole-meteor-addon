package ru.smole.addon.feature.superminer;

/**
 * Decides when the reference heading used to SELECT the next MINING target is
 * stale and should be re-synced to the live head.
 *
 * <p>Target selection scores candidates by angular distance from a reference look.
 * Using the live head as that reference lets a brief WALKING excursion — which
 * turns the body toward a walk target that may sit behind the mining face — yank
 * the next selection to a block <em>behind</em> the player, producing the "turn to
 * a block behind, then turn back" oscillation. Instead the miner commits to the
 * heading it was mining and keeps selecting against it across short excursions,
 * adopting the live look only once the player has genuinely repositioned
 * (translated past a threshold), where the committed heading is stale.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class AimReferencePolicy {

    private AimReferencePolicy() {}

    /**
     * True once the player has moved far enough (horizontally) from where the
     * committed heading was recorded that the walk was a real reposition — adopt
     * the live look — rather than an in-place turn — keep the committed heading.
     *
     * @param thresholdSq squared horizontal distance beyond which it is a reposition
     */
    public static boolean repositioned(double fromX, double fromZ, double toX, double toZ, double thresholdSq) {
        double dx = toX - fromX;
        double dz = toZ - fromZ;
        return dx * dx + dz * dz > thresholdSq;
    }
}
