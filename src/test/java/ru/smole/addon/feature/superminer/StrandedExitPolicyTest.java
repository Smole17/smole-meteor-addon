package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Which way out of a strand: climb, walk, or give up.
 *
 * <p><b>The measurement that forced this.</b> {@link StrandedEscapePolicy} shipped on
 * 2026-08-19 and fired that same evening on exactly the condition it was written for — 30
 * windows reading {@code depth 10/5 c100%}, the body ten blocks below a five-block band. The
 * gate unlock worked and is visible in the log: the ascent's word moved from the
 * uninformative {@code off:state} to {@code arm} for all 200 budget ticks. {@code arm} is the
 * governor's own name for "the trigger fired and there was nowhere to go".
 *
 * <p>So the climb was correct and starved. The window reads {@code asc arm m1/0/0} —
 * one block of mass above the feet, none at them, none below — over a scan set of 12.
 * <b>Stairs cannot be carved out of air.</b>
 *
 * <p>({@code cand~} is NOT evidence here and was wrongly cited as such when this class was
 * written. {@code MinerDiagnostics} computes it as {@code candSum / miningTicks}, and
 * {@code candSum} is fed only from {@code tickSweepMining} — so in a parked window, where the
 * mining path never runs, {@code cand~0.0} is the no-data value rather than a measurement.
 * {@code asc arm} and the {@code wtgt} census below are the real evidence; they run in a
 * parked window and mean what they say.)
 *
 * <p>Nor was there anywhere to walk by the ordinary route: {@code wtgt 12 bur0 wx0 sx0 via0}.
 * Read in full that is twelve blocks in the scan set, none excluded, none buried, and not one
 * with the {@value WalkTargetPolicy#MIN_VIABLE_CLUSTER} neighbours in a 5x5x5 box that
 * {@code WalkTargetPolicy} requires — twelve scattered singles.
 *
 * <p>Note what that census does NOT say: those twelve passed the exclusion and exposed-face
 * tests. They are real, reachable, unexcluded blocks. What they lack is a CLUSTER, which is a
 * requirement of walking somewhere worth mining — not of breaking a block. A body that is
 * stuck does not need a cluster; it needs any block whose removal opens a way. That is
 * {@link StrandedExitPolicy.Exit#DIG}.
 *
 * <p>The area return cannot help either: {@code MinerStateMachine#shouldReturn} bails on
 * {@code area.contains(playerPos)}, and the body is inside the box — just on its floor.
 *
 * <p><b>Hence a destination from geometry rather than from the scan set.</b> The scan set is
 * provably empty of anything usable, so the anchor has to come from somewhere that does not
 * depend on it. {@code MiningArea#center} is exactly that, and it already returns null when no
 * area is configured, which is the "no anchor" case below.
 *
 * <h2>The two rules that are not obvious</h2>
 *
 * <p><b>A carve in flight outranks the walk.</b> Not a preference — abandoning a carve
 * mid-arc is a measured defect: leaving the drive releases the attack key, vanilla's
 * {@code stopDestroyBlock} throws the part-done break away, and {@code HopArc} never reports
 * LANDED, which then lets {@code MAX_HOP_ATTEMPTS} write off a column the body had just
 * climbed. So once there is a carve, it finishes.
 *
 * <p><b>An anchor we are already standing on is not an exit.</b> Walking to where we already
 * are would jitter the body on the spot for the whole budget and read exactly like the park it
 * replaced, only louder.
 */
class StrandedExitPolicyTest {

    private static final double FAR = 400.0;   // 20 blocks
    private static final double HERE = 0.25;   // half a block

    @Test
    void a_carve_in_flight_is_finished_before_anything_else() {
        // Even with a perfectly good anchor to walk to.
        assertEquals(StrandedExitPolicy.Exit.CLIMB,
            StrandedExitPolicy.exit(true, true, FAR, false, false));
    }

    @Test
    void a_carve_wins_with_no_anchor_at_all() {
        assertEquals(StrandedExitPolicy.Exit.CLIMB,
            StrandedExitPolicy.exit(true, false, 0.0, false, false));
    }

    @Test
    void with_nothing_to_carve_a_distant_anchor_is_walked_to() {
        // The measured case: asc arm, and the mass outside scan range.
        assertEquals(StrandedExitPolicy.Exit.WALK,
            StrandedExitPolicy.exit(false, true, FAR, false, false));
    }

    @Test
    void an_anchor_we_are_already_standing_on_is_not_an_exit() {
        assertEquals(StrandedExitPolicy.Exit.PARK,
            StrandedExitPolicy.exit(false, true, HERE, false, false));
    }

    @Test
    void with_no_carve_and_no_anchor_there_is_nothing_left_to_try() {
        // useArea off: MiningArea#center returns null and geometry offers nothing.
        assertEquals(StrandedExitPolicy.Exit.PARK,
            StrandedExitPolicy.exit(false, false, FAR, false, false));
    }

    @Test
    void the_walk_threshold_is_a_boundary_not_a_range() {
        double t = StrandedExitPolicy.MIN_WALK_DISTSQ;
        assertEquals(StrandedExitPolicy.Exit.PARK, StrandedExitPolicy.exit(false, true, t, false, false));
        assertEquals(StrandedExitPolicy.Exit.WALK, StrandedExitPolicy.exit(false, true, t + 0.01, false, false));
    }

    @Test
    void a_walk_that_is_not_moving_stops_being_the_answer() {
        // Measured 2026-08-19 22:29:05. The walk exit worked for two seconds (spd 8.0 then
        // 3.0, `wlk path 17`) and then the pathfinder ran out of route: `wlk cd 19`, no path
        // component, and spd 0.0 for eight consecutive seconds while the escape went on
        // claiming its budget. Nothing in the decision noticed, because progress was not an
        // input to it. The body was walled in and the anchor simply unreachable.
        assertEquals(StrandedExitPolicy.Exit.DIG,
            StrandedExitPolicy.exit(false, true, FAR, true, true));
    }

    @Test
    void a_stalled_walk_with_nothing_in_reach_has_nothing_left() {
        assertEquals(StrandedExitPolicy.Exit.PARK,
            StrandedExitPolicy.exit(false, true, FAR, true, false));
    }

    @Test
    void a_walk_that_is_still_moving_is_not_interrupted_to_dig() {
        // Digging out is the fallback, not a competitor: the walk was resolving strands in
        // 3.4 seconds when a route existed, and breaking that to mine would be a regression.
        assertEquals(StrandedExitPolicy.Exit.WALK,
            StrandedExitPolicy.exit(false, true, FAR, false, true));
    }

    @Test
    void with_no_anchor_at_all_a_block_in_reach_is_still_a_way_out() {
        // useArea off. There is nowhere named to walk, but a miner can still open its own way.
        assertEquals(StrandedExitPolicy.Exit.DIG,
            StrandedExitPolicy.exit(false, false, 0.0, false, true));
    }

    @Test
    void an_anchor_underfoot_falls_through_to_digging_rather_than_parking() {
        // Standing on the anchor is not an exit, but it is also not a reason to stop trying
        // while blocks remain within reach.
        assertEquals(StrandedExitPolicy.Exit.DIG,
            StrandedExitPolicy.exit(false, true, HERE, false, true));
    }

    @Test
    void a_carve_still_outranks_every_fallback() {
        assertEquals(StrandedExitPolicy.Exit.CLIMB,
            StrandedExitPolicy.exit(true, true, FAR, true, true));
    }

    @Test
    void the_threshold_is_far_enough_to_be_a_real_move() {
        // Squared. Anything under a couple of blocks is body jitter, not an exit; anything
        // over a few is a strand the walk could not tell from arrival.
        assertEquals(true, StrandedExitPolicy.MIN_WALK_DISTSQ >= 4.0);
        assertEquals(true, StrandedExitPolicy.MIN_WALK_DISTSQ <= 36.0);
    }
}
