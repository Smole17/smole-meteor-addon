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
 * <p>The fix is a <b>trek gate</b>: mine the reachable clutter by default, and
 * only abandon it to approach a denser mass when that mass is close enough to be
 * worth approaching (within the gate). A mass beyond the gate is too far to
 * strand ourselves for — clear what is reachable first; once it is gone the
 * caller resumes normal traversal to the far mass.
 *
 * <p>Two guards keep the recently-fixed behaviours intact:
 * <ul>
 *   <li><b>Anti-nibble</b> (near/local mass, and the {@code >} gate): a mass
 *       being <em>approached</em> whose centre is still within the gate is
 *       walked to and swept snug, never mined one edge-block per shuffle.</li>
 *   <li><b>Top-down / no bore-down</b>: the trek gate fires only when the
 *       reachable block is at or above the feet. When only the floor underfoot
 *       is reachable, this returns false so the dedicated dig-down machinery
 *       ({@code hasLocalMass} / {@link DigDownPolicy}) decides — mining a lone
 *       floor block here would bore a 1-wide shaft straight down.</li>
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
     *                          dig-down machinery, never trek-gate it)
     * @param hasWalkTarget     a densest-cluster walk target currently exists
     * @param walkTargetNearMass  {@code isNearMass(walkTarget)}
     * @param walkTargetLocalMass {@code hasLocalMass(walkTarget)}
     * @param walkTargetDistSq  squared eye distance to the walk target's centre
     *                          (same metric as {@code isNearMass})
     * @param trekGateSq        squared trek-gate distance:
     *                          {@code max(8.0, range*1.8)} squared
     * @return true to MINE in place, false to leave the walk/idle decision to the caller
     */
    public static boolean mineInPlace(boolean hasReachable,
                                      boolean reachableIsUpper,
                                      boolean hasWalkTarget,
                                      boolean walkTargetNearMass,
                                      boolean walkTargetLocalMass,
                                      double walkTargetDistSq,
                                      double trekGateSq) {
        if (!hasReachable) return false;
        if (!hasWalkTarget) return true;
        if (walkTargetNearMass || walkTargetLocalMass) return true;
        // Denser mass exists but is not snug: mine the reachable clutter instead
        // of trekking to it — but only clutter at or above the feet, and only
        // when the mass is beyond the gate (a closer one is worth approaching).
        return reachableIsUpper && walkTargetDistSq > trekGateSq;
    }
}
