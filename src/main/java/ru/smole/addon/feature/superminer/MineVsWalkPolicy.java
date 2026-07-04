package ru.smole.addon.feature.superminer;

/**
 * Decides "mine the reachable block right here" versus "walk to a denser mass".
 *
 * <p>The miner used to gate MINING on the <em>walk target</em> being minable in
 * place ({@code isNearMass || hasLocalMass}). In a mostly-cleared room that
 * strands the player: a few blocks are reachable underfoot, but the densest
 * cluster ({@code findWalkTarget}) is far away, so neither near-mass nor
 * local-mass holds and the miner walks off toward a cluster it can never reach —
 * fixating on a far point and never mining the blocks in front of it.
 *
 * <p>The rule is now <b>nearest-first</b>: any block reachable <em>at or above
 * the feet</em> is mined immediately, and the miner only walks off to a denser
 * mass once nothing is reachable here. This never abandons blocks in front of
 * the player to trek somewhere else (an earlier "trek gate" only did so beyond a
 * distance threshold; that threshold is gone — reachable-upper always wins).
 *
 * <p>One guard is preserved:
 * <ul>
 *   <li><b>Top-down / no bore-down</b>: nearest-first fires only when the
 *       reachable block is at or above the feet. When only the floor underfoot
 *       is reachable, this returns false so the dedicated dig-down machinery
 *       ({@code hasLocalMass} / {@link DigDownPolicy}) decides — mining a lone
 *       floor block here would bore a 1-wide shaft straight down. A near/local
 *       mass still mines in place even when only the floor is reachable.</li>
 * </ul>
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class MineVsWalkPolicy {

    private MineVsWalkPolicy() {}

    /**
     * @param hasReachable      a block is reachable/minable from the current spot
     * @param reachableIsUpper  that reachable block is at or above the feet
     *                          (below-feet-only means "floor only": defer to the
     *                          dig-down machinery, never mine it just because a
     *                          denser mass exists)
     * @param hasWalkTarget     a densest-cluster walk target currently exists
     * @param walkTargetNearMass  {@code isNearMass(walkTarget)}
     * @param walkTargetLocalMass {@code hasLocalMass(walkTarget)}
     * @return true to MINE in place, false to leave the walk/idle decision to the caller
     */
    public static boolean mineInPlace(boolean hasReachable,
                                      boolean reachableIsUpper,
                                      boolean hasWalkTarget,
                                      boolean walkTargetNearMass,
                                      boolean walkTargetLocalMass) {
        if (!hasReachable) return false;
        if (!hasWalkTarget) return true;
        if (walkTargetNearMass || walkTargetLocalMass) return true;
        // Always mine the nearest first: any block reachable at or above the
        // feet is worked now, never abandoned to trek toward a denser mass —
        // the miner walks only once nothing is reachable here. Floor-only
        // (below the feet) still defers to the dig-down machinery so a lone
        // floor block does not bore a 1-wide shaft straight down.
        return reachableIsUpper;
    }
}
