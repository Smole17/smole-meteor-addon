package ru.smole.addon.feature.superminer;

/**
 * Which filter in {@code TargetSelector#findBestReachableBlock} refused a block — the
 * {@code why nr[...]} vocabulary.
 *
 * <p><b>The bug this exists for, and it was a diagnostics bug that cost a real round.</b>
 * {@link MineGate#NO_REACHABLE} fires when {@code findBestReachableBlock} returns null, and
 * the census that names its cause was wired to {@code TargetSelector#candidateVeto} — a
 * mirror of a DIFFERENT method ({@code hasOrdinaryCandidate}), as that method's own javadoc
 * says. The two selectors do not carry the same filters:
 *
 * <pre>
 *   only in hasOrdinaryCandidate : stanceAllows (floor/path) · sparedStep · tool
 *   only in findBestReachableBlock: airborne &amp;&amp; breakDelta &lt; 1  &lt;- no mirror at all
 * </pre>
 *
 * <p>So the census reported {@code floor}/{@code path}/{@code tool} vetoes the real selector
 * never applied, and stayed silent on the one it did. Measured 2026-08-08 over 186 windows /
 * 1488 probes: <b>{@code -} 68 %</b> — "no filter I know of refused this" — and the share
 * tracks the body leaving the ground exactly. On fully grounded {@code nr} windows the old
 * mirror explained 96 % of refusals; from 25–59 % airborne, 73 % went unnamed.
 *
 * <p>The airborne gate is not a defect: mining speed is divided by five off the ground, so a
 * block that cannot be finished in one tick cannot be finished before landing, and committing
 * to it is the jump-and-swing loop. It just has to be VISIBLE, or the next reader spends a
 * session eliminating the pitch clamp — which is what happened.
 *
 * <p><b>The order here is the arbitration and must match {@code findBestReachableBlock}'s</b>
 * — a word naming a guard that did not fire is worse than no word. The same rule, and the
 * same reason, as {@link CeilingStancePolicy#stateWord}.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the world probes that produce
 * the flags stay in the selector.
 */
public final class ReachVetoPolicy {

    private ReachVetoPolicy() {}

    /** Excluded by the stuck-block memory after repeated failures to break it. */
    public static final String STUCK = "stuck";
    /** Outside {@code range} of the eye. */
    public static final String RANGE = "range";
    /** A layer is finished and this one is above the feet and past the near-mass gate. */
    public static final String DESCEND = "descend";
    /** The scan set is stale: the block is already gone. */
    public static final String AIR = "air";
    /** Negative hardness — bedrock, barriers, the mine's own frame. */
    public static final String UNBREAKABLE = "unbreakable";
    /** Off the ground, and this block does not break in a single tick. */
    public static final String AIRBORNE = "airb";
    /** Sealed behind solid matter on every face — see {@code BlockScanner#isBlockAccessible}. */
    public static final String ACCESS = "access";
    /** No aim point on it survives the eye ray; {@code BlockScanner#reachVeto} splits this
     *  further into {@code occ} / {@code pdn} / {@code pup}. */
    public static final String AIM = "aim";
    /** Nothing refused it. In a census of a gate that DID fire, this means the mirror has
     *  drifted from the selector again — the signal that brought this class into being. */
    public static final String NONE = "-";

    /**
     * @param stuck            the stuck-block exclusion holds this position
     * @param outOfRange       eye distance exceeds the configured mining range
     * @param farWhileDescending descending, at or above the feet, and past the near-mass gate
     * @param air              the block state is air
     * @param unbreakable      hardness below zero
     * @param airborneTooSlow  the body is airborne (and not swimming or on a ladder) and the
     *                         held tool's break delta is under a full tick
     * @param inaccessible     every face is buried
     * @param unaimable        no visible aim point from the eye
     */
    public static String veto(boolean stuck, boolean outOfRange, boolean farWhileDescending,
                              boolean air, boolean unbreakable, boolean airborneTooSlow,
                              boolean inaccessible, boolean unaimable) {
        if (stuck) return STUCK;
        if (outOfRange) return RANGE;
        if (farWhileDescending) return DESCEND;
        if (air) return AIR;
        if (unbreakable) return UNBREAKABLE;
        if (airborneTooSlow) return AIRBORNE;
        if (inaccessible) return ACCESS;
        if (unaimable) return AIM;
        return NONE;
    }
}
