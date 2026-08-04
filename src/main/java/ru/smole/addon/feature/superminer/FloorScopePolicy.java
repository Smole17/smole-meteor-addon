package ru.smole.addon.feature.superminer;

/**
 * Which below-feet blocks a refused descent actually refuses.
 *
 * <p>Floor permission used to be one boolean applied to every block below the feet:
 * {@code if (below && !digDownAllowed) continue}. That conflates two questions which only
 * look alike:
 *
 * <ul>
 *   <li><b>"May I sink?"</b> — about the block in the player's OWN COLUMN. Breaking it
 *       drops the body a layer, so it is genuinely a descent, and every vertical brake in
 *       the tree ({@link DescentDepthPolicy}, {@link LayerDwellPolicy}, {@link DigDownPolicy})
 *       exists to bound exactly this.
 *   <li><b>"May I mine low mass beside me?"</b> — about the ring around the body. Breaking
 *       one of those blocks moves nobody; the miner stands exactly where it stood. It is not
 *       a descent at all, and no brake was ever designed to refuse it.
 * </ul>
 *
 * <p><b>The conflation is what bored the 1x2 corridor.</b> Reported 2026-08-04 for use-area
 * ON with layer-mining OFF: whenever a brake closed descent — and after
 * {@link VerticalBoundsPolicy} armed the cap and the dwell for that configuration, that was
 * most of the time (`dw66%`, `dw100%`, `c100%` in consecutive diag windows) — the single
 * flag deleted the entire low ring from the candidate set along with the sinking column. The
 * workspace collapsed to the scan band's {@code feet..feet+3}; of that,
 * {@link SweepPassPolicy#PREFERRED_WEIGHT} and {@code FrontDrillPolicy} both target
 * {@code {feetY, feetY+1}}; and the forward creep advances the body one block the instant
 * that slot breaks, regenerating it. The result converged on the player's own bounding box:
 * one block wide, two tall, extended forward forever.
 *
 * <p>The comparison that settled it was the {@code old2} build (2026-08-03), which the field
 * report called "active": its floor permission was {@code descendNow || DigDownPolicy.allowed}
 * with <em>nothing above it</em> and no feet-anchored scan band at all, so its workspace was a
 * sphere rather than a slab and it chewed in every direction. What it could not do was stop —
 * depth was bounded by nothing, and it bored to the bottom of the mine (reported the same
 * morning). This class keeps that build's breadth without its runaway: the brakes still own
 * the column, so DEPTH stays bounded, and they no longer own the ring, so BREADTH comes back.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 *
 * @see DescentDepthPolicy#floorAllowed the permission this scopes, unchanged
 */
public final class FloorScopePolicy {

    private FloorScopePolicy() {}

    /**
     * How far below the feet the ring may be worked while descent is refused.
     *
     * <p>One layer, and the bound is not arbitrary: a single step down is a drop the miner
     * can always walk back out of, while a two-deep pit beside the body is a climb
     * {@link ClimbPolicy} refuses ({@link ClimbPolicy#MAX_CLIMB}) — digging one would be
     * manufacturing the wedge the whole failsafe layer exists to escape. Tied to that
     * constant rather than written as a literal so the two can never drift apart.
     */
    public static final int STEP_DOWN_MAX = ClimbPolicy.MAX_CLIMB;

    /**
     * Whether a below-feet block may enter the aim candidate set.
     *
     * @param descentAllowed the existing floor permission, {@link DescentDepthPolicy#floorAllowed}
     * @param ownColumn      the block shares the player's X and Z — breaking it lowers the body
     * @param depthBelowFeet layers below the feet, {@code 1} for the block directly underfoot
     * @return {@code true} when the block is workable this tick
     */
    public static boolean mineable(boolean descentAllowed, boolean ownColumn, int depthBelowFeet) {
        // Never narrower than the flag it replaces: a granted descent must produce exactly
        // the candidate set it always did, or this is a throughput regression in disguise.
        if (descentAllowed) return true;
        if (ownColumn) return false;                 // the sinking column stays braked
        return depthBelowFeet <= STEP_DOWN_MAX;      // the ring, as deep as a step back up
    }
}
