package ru.smole.addon.feature.superminer;

/**
 * Decides whether a block-to-block mining re-aim is small enough to "snap
 * through" with a 1-tick micro-hop instead of the full humanized eased turn.
 *
 * <p>The humanized {@code scheduleTransition} ease (EASE_IN_OUT_SINE +
 * distance-scaled duration + Bezier bow + optional settle-drift) exists to hide
 * large repositioning turns from angle-snap anti-cheat heuristics. But it fires
 * on <em>every</em> target switch, including the ~2-4&deg; step to the block
 * directly below when boring down and the ~14-22&deg; step to an adjacent block
 * in a vein. On those tiny turns the break gate ({@code getCrosshairBlock()} must
 * report the new block before a swing lands) is held shut for the whole travel —
 * measured in-game at ~14 of 20 mining ticks stalled — throttling flat mining to
 * ~5-7 BPS while a straight-down bore (near-zero angular delta, crosshair never
 * leaves the target) runs at ~20 BPS.
 *
 * <p>A real player's crosshair also barely moves between neighbouring blocks, so
 * snapping a sub-threshold continuation is indistinguishable from a human
 * micro-adjust and carries no detectable signature; the full ease is preserved
 * for the large, rare turns where it actually matters.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class RotationSnapPolicy {

    private RotationSnapPolicy() {}

    /**
     * @param turnDeg      angular distance (degrees) from the current head to the
     *                     next block's aim point
     * @param thresholdDeg the "small turn" cutoff; {@code <= 0} disables snapping
     *                     entirely (every turn keeps the full humanized ease,
     *                     restoring the pre-fix behaviour exactly)
     * @return true to snap through with a short micro-hop, false to run the full
     *         humanized eased transition
     */
    public static boolean shouldSnap(float turnDeg, float thresholdDeg) {
        if (thresholdDeg <= 0f) return false;
        // NaN turnDeg (degenerate/unreachable aim) must not snap.
        return turnDeg >= 0f && turnDeg <= thresholdDeg;
    }
}
