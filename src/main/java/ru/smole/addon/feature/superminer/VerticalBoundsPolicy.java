package ru.smole.addon.feature.superminer;

/**
 * Which vertical regime bounds the miner right now.
 *
 * <p>Sweep has exactly two ways of being told how deep it may work, and they are
 * mutually exclusive by construction:
 *
 * <ul>
 *   <li><b>The area layer bounds.</b> {@code MiningArea#currentLayerBounds} clamps the
 *       scan set to one band of the box, so mass outside the band does not merely
 *       score badly — it does not exist. Structural, and it needs no brakes behind it.
 *   <li><b>The feet band.</b> The same idea anchored on the player instead of on a box:
 *       {@code BlockScanner}'s {@code feet-3..feet+3} scan band, plus
 *       {@link DescentDepthPolicy} bounding how DEEP and {@link LayerDwellPolicy}
 *       bounding how FAST.
 * </ul>
 *
 * <p><b>The invariant: in Sweep, one of the two is always in force.</b> This class
 * exists because it silently was not.
 *
 * <p>The feet band used to gate itself on {@code Sweep && !useArea} — spelled out
 * separately at four call sites, each carrying a comment saying "area mode has
 * vertical bounds of its own". It has them only when {@code layerMining} is on;
 * {@code MiningArea#currentLayerBounds} returns null otherwise and the scan spans the
 * whole box. So <b>use-area ON with layer-mining OFF fell through every vertical
 * control in the tree</b>: {@code DescentGovernor#floorAllowed} reduced to
 * {@code descendNow || topDownAllows} with both brakes hard-false, and the miner bored
 * to the bottom of the box. Reported 2026-08-04 ("спустился в самый низ шахты"), with
 * the diag showing {@code depth off | dwell off | layer off} — all three vertical
 * controls announcing their own absence on the same line, for hours, in two builds.
 *
 * <p>Asking "is area mode off?" was the bug. The question the brakes actually mean is
 * "is anything else bounding me?", and that is this predicate. Do not re-scatter it —
 * the duplication is what let one configuration slip between the copies.
 */
public final class VerticalBoundsPolicy {

    private VerticalBoundsPolicy() {}

    /**
     * Whether the feet-anchored regime (scan band + depth cap + layer dwell) governs.
     *
     * @param sweepMode   the mine mode is Sweep — the other modes aim one block at a
     *                    time and never had the runaway the band solves
     * @param useArea     a fixed mining area is in use
     * @param layerMining the area is worked one layer at a time (area-only flag)
     * @return {@code true} when nothing else bounds descent, so the feet band must
     */
    public static boolean feetBandGoverns(boolean sweepMode, boolean useArea, boolean layerMining) {
        if (!sweepMode) return false;
        return !(useArea && layerMining);
    }
}
