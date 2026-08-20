package ru.smole.addon.feature.superminer;

/**
 * Which way out of a strand: climb the wall, walk to geometry, or give up.
 *
 * <h2>Why a second policy</h2>
 *
 * <p>{@link StrandedEscapePolicy} decides WHETHER the module is stranded. It shipped on
 * 2026-08-19 and fired that same evening on exactly the condition it was written for — 30
 * windows reading {@code depth 10/5 c100%}, the body ten blocks below a five-block band, the
 * pattern behind every one of the four dead runs measured earlier that day.
 *
 * <p>The gate unlock it came with is visible and worked: the ascent's word moved from the
 * uninformative {@code off:state} to {@code arm} for all 200 ticks of the escape budget.
 * {@code arm} is {@code AscentGovernor}'s own name for "the trigger fired and there was
 * nowhere to go", and it is the readout that separates a dead trigger from a starved one.
 *
 * <p>So the climb was right and starved. The windows read {@code asc arm m1/0/0} — one block
 * of mass above the feet, none at them, none below — over a scan set of 12. <b>Stairs cannot
 * be carved out of air.</b> The escape spent its whole budget and fell back to parking.
 *
 * <p><b>{@code cand~} is not evidence here</b>, and an earlier version of this javadoc cited it
 * as such. {@code MinerDiagnostics} computes it as {@code candSum / miningTicks} and feeds
 * {@code candSum} only from {@code tickSweepMining}, so in a parked window — where the mining
 * path never runs — {@code cand~0.0} is the no-data value, not a count. {@code asc arm} and the
 * {@code wtgt} census run in a parked window and are what actually carry the argument.
 *
 * <h2>Why the destination has to come from geometry</h2>
 *
 * <p>The ordinary walk had nothing either: {@code wtgt 12 bur0 wx0 sx0 via0}. In full that is
 * twelve blocks in the scan set, none excluded, none buried, and not one carrying the
 * {@value WalkTargetPolicy#MIN_VIABLE_CLUSTER} neighbours in a 5x5x5 box that
 * {@link WalkTargetPolicy} requires — twelve scattered singles. The pocket is genuinely barren
 * <em>within scan range</em>, and the mass is outside it.
 *
 * <p>Nor does the area return fire: {@code MinerStateMachine#shouldReturn} bails on
 * {@code area.contains(playerPos)}, and the body is inside the box — standing on its floor.
 *
 * <p>Every exit derived from what the scanner can see is therefore empty by construction, and
 * the anchor has to come from somewhere that does not depend on it. {@code MiningArea#center}
 * is exactly that: a box the operator drew, known whether or not anything is in range, and
 * already null when no area is configured — which is the no-anchor case here.
 *
 * <h2>The two rules that are not obvious</h2>
 *
 * <p><b>A carve in flight outranks the walk.</b> Not a preference. Abandoning a carve mid-arc
 * is a measured defect: leaving the drive releases the attack key, vanilla's
 * {@code stopDestroyBlock} throws the part-done break away, and {@code HopArc} never reports
 * LANDED — which then lets {@code MAX_HOP_ATTEMPTS} write off a column the body had just
 * climbed. Once there is a carve, it finishes.
 *
 * <p><b>An anchor already underfoot is not an exit.</b> Walking to where the body already
 * stands would jitter it on the spot for the whole budget and read like the park it replaced,
 * only louder.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class StrandedExitPolicy {

    private StrandedExitPolicy() {}

    /** What the strand drive should do this tick. */
    public enum Exit {
        /** Finish the committed carve. */
        CLIMB,
        /** Travel toward the geometric anchor. */
        WALK,
        /** Break a way out with the blocks that are actually in reach. */
        DIG,
        /** Nothing left to try; hold still and let the budget run out. */
        PARK
    }

    /**
     * Squared distance below which the anchor counts as already reached.
     *
     * <p>Nine — three blocks. Under that the body is inside the anchor's own cell cluster and
     * a walk is jitter rather than travel; much above it and a genuine strand three or four
     * blocks off the anchor would be mistaken for arrival.
     */
    public static final double MIN_WALK_DISTSQ = 9.0;

    /**
     * @param carving       a carve is committed and its cells are being cleared
     * @param anchorKnown   geometry offers a destination at all
     * @param anchorDistSq  squared distance from the body to that destination
     * @param walkStalled   the walk out of THIS strand has already failed to close distance
     * @param candidateInReach a block the module could actually BREAK from where it stands --
     *                      {@code selector.hasMineableCandidate()}, range-filtered. NOT "the
     *                      scan set is non-empty", which is what it was fed at first and is a
     *                      different question by a factor of four in radius: measured
     *                      2026-08-20, a strand with {@code scan 1489} took the DIG exit for 19
     *                      straight ticks while {@code aimx20/1489 ... r1485 ac4} said every
     *                      one of those blocks was out of range. The census read 286 dig ticks
     *                      and the body broke nothing and moved at 0.0 b/s
     */
    public static Exit exit(boolean carving, boolean anchorKnown, double anchorDistSq,
                            boolean walkStalled, boolean candidateInReach) {
        // 1. A committed carve finishes. See the class doc: abandoning one mid-arc is a
        //    measured defect, not a missed opportunity.
        if (carving) return Exit.CLIMB;
        // 2. A walk that is actually closing distance is the cheapest exit there is — it
        //    resolved a strand in 3.4 seconds on 2026-08-19 — so nothing interrupts it.
        if (anchorKnown && !walkStalled && anchorDistSq > MIN_WALK_DISTSQ) return Exit.WALK;
        // 3. Otherwise open a way. The crumb-stop parked on "no viable CLUSTER", which is a
        //    condition for walking somewhere worth mining rather than for breaking a block;
        //    the wtgt census on the dead run showed those blocks passing the exclusion and
        //    exposed-face tests. A stuck body does not need a cluster.
        if (candidateInReach) return Exit.DIG;
        // 4. No carve, no route, nothing in reach. Parking is honest, and the budget ends it.
        return Exit.PARK;
    }
}
