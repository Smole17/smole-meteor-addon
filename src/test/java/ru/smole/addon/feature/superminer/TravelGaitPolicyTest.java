package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TravelGaitPolicyTest {

    /** The reported threshold: "when the block is more than 10 blocks away". */
    private static final double SJD = 10.0;
    /** A real trek — the case that used to walk. */
    private static final double FAR = 12.0;
    /** A shuffle to the block next door. */
    private static final double NEAR = 3.0;

    /** A grounded, clear, standing, sprint-enabled travel tick on open ground. */
    private static TravelGaitPolicy.Gait travel(double dist, float yawErr, int hopIndex) {
        return TravelGaitPolicy.decide(dist, yawErr, true, true, false, false, false, true, true, SJD, hopIndex);
    }

    // --- the reported case ---

    @Test
    void a_far_aligned_approach_on_open_ground_sprints_and_hops() {
        // Twelve blocks out, pointed at the destination, nothing in the way: this
        // is exactly the trek the miner used to walk at 0 BPS.
        TravelGaitPolicy.Gait g = travel(FAR, 0f, 0);

        assertTrue(g.sprint());
        assertTrue(g.jump());
    }

    @Test
    void a_near_approach_sprints_but_never_hops() {
        // Sprinting three blocks is free; hopping them is bunny-hopping in place
        // with none of the speed benefit and all of the tell.
        TravelGaitPolicy.Gait g = travel(NEAR, 0f, 0);

        assertTrue(g.sprint());
        assertFalse(g.jump());
    }

    // --- the distance gate ---

    @Test
    void the_distance_boundary_is_exclusive() {
        assertFalse(travel(SJD, 0f, 0).jump());
        assertTrue(travel(SJD + 0.01, 0f, 0).jump());
    }

    @Test
    void a_zero_distance_destination_never_hops() {
        assertFalse(travel(0.0, 0f, 0).jump());
    }

    @Test
    void zero_sprint_jump_distance_disables_hops_but_leaves_sprint_alone() {
        // The setting's off position: the user still wants to run, just not to jump.
        TravelGaitPolicy.Gait g =
            TravelGaitPolicy.decide(FAR, 0f, true, true, false, false, false, true, true, 0.0, 0);

        assertTrue(g.sprint());
        assertFalse(g.jump());
    }

    @Test
    void a_negative_sprint_jump_distance_also_disables_hops() {
        // Degenerate setting value: must read as off, not as "every distance qualifies".
        assertFalse(TravelGaitPolicy.decide(FAR, 0f, true, true, false, false, false, true, true, -1.0, 0).jump());
    }

    // --- the world probes ---

    @Test
    void an_airborne_tick_never_hops() {
        // A jump input mid-arc is a no-op; re-pressing it every tick is only a tell.
        assertFalse(TravelGaitPolicy.decide(FAR, 0f, false, true, false, false, false, true, true, SJD, 0).jump());
    }

    @Test
    void a_corridor_without_headroom_never_hops() {
        // Two-high mined tunnel: the hop bumps the ceiling ~0.2 blocks up, carries
        // nothing, and reads as a bounce in place.
        assertFalse(TravelGaitPolicy.decide(FAR, 0f, true, false, false, false, false, true, true, SJD, 0).jump());
    }

    @Test
    void sneaking_never_hops_but_may_still_sprint() {
        // Sneaking scales the movement input by 0.3 in the AIR too, so the hop
        // leaves the ground with no carry and lands where it took off.
        TravelGaitPolicy.Gait g =
            TravelGaitPolicy.decide(FAR, 0f, true, true, false, false, true, true, true, SJD, 0);

        assertFalse(g.jump());
        assertTrue(g.sprint());
    }

    @Test
    void horizontal_collision_kills_the_hop_but_leaves_the_sprint_to_vanilla() {
        // A hop at contact is ClimbPolicy's move, not a travel move — so the collision
        // does gate that. It must NOT gate the sprint: vanilla's own condition is
        // isBlockedFromSprinting(), i.e. collided AND not collided SOFTLY, so a plain
        // !horizontalCollision test releases the key in the wall-brushing case vanilla
        // keeps sprinting through — the normal geometry of a mined corridor, which is
        // exactly the terrain this feature exists to cross quickly.
        TravelGaitPolicy.Gait g =
            TravelGaitPolicy.decide(FAR, 0f, true, true, true, false, false, true, true, SJD, 0);

        assertTrue(g.sprint());
        assertFalse(g.jump());
    }

    @Test
    void a_face_taller_than_one_block_ahead_kills_the_hop_but_not_the_sprint() {
        // The reported bug's travel half. horizontalCollision only suppresses a hop
        // once the body has ALREADY touched the wall, and this policy never looked
        // ahead — so on open ground it launched straight at a two-block face it had
        // not reached yet, landed, and did it again on every landing. Running at the
        // face is fine; leaving the ground for it is not.
        TravelGaitPolicy.Gait g =
            TravelGaitPolicy.decide(FAR, 0f, true, true, false, true, false, true, true, SJD, 0);

        assertTrue(g.sprint());
        assertFalse(g.jump());
    }

    @Test
    void a_single_block_step_ahead_still_hops() {
        // A one-block step is mountable, and hopping onto it mid-sprint is how a
        // player crosses terrain — the look-ahead must refuse the impossible climb
        // without also cancelling the possible one.
        assertTrue(travel(FAR, 0f, 0).jump());
    }

    @Test
    void a_travel_hop_needs_both_settings_that_describe_it() {
        // It is a sprint AND a jump, so either switch turns it off; sprint-jump-distance
        // is only the distance knob. allow-jump off must not silently leave the walker
        // bunny-hopping, which is what the setting says it prevents.
        assertFalse(TravelGaitPolicy.decide(FAR, 0f, true, true, false, false, false, true, false, SJD, 0).jump(),
            "allow-jump off still hopped");
        assertFalse(TravelGaitPolicy.decide(FAR, 0f, true, true, false, false, false, false, true, SJD, 0).jump(),
            "allow-sprint off still hopped");
        assertTrue(TravelGaitPolicy.decide(FAR, 0f, true, true, false, false, false, true, true, SJD, 0).jump(),
            "both on should hop");
    }

    // --- the heading gates ---

    @Test
    void a_heading_error_past_the_hop_limit_keeps_the_sprint_but_drops_the_hop() {
        // Still holding W, so still running — but too crooked to commit twelve
        // ticks of unsteerable trajectory to.
        TravelGaitPolicy.Gait g = travel(FAR, TravelGaitPolicy.HOP_LIMIT_DEG + 0.5f, 0);

        assertTrue(g.sprint());
        assertFalse(g.jump());
    }

    @Test
    void the_hop_limit_boundary_is_inclusive() {
        assertTrue(travel(FAR, TravelGaitPolicy.HOP_LIMIT_DEG, 0).jump());
        assertFalse(travel(FAR, TravelGaitPolicy.HOP_LIMIT_DEG + 0.01f, 0).jump());
    }

    @Test
    void a_heading_error_past_the_sprint_limit_kills_both() {
        // Past the forward octant the steering holds a strafe key, and vanilla's
        // hasForwardMovement() gate refuses the sprint.
        TravelGaitPolicy.Gait g = travel(FAR, TravelGaitPolicy.SPRINT_LIMIT_DEG + 0.5f, 0);

        assertFalse(g.sprint());
        assertFalse(g.jump());
    }

    @Test
    void the_sprint_limit_boundary_is_inclusive() {
        assertTrue(travel(FAR, TravelGaitPolicy.SPRINT_LIMIT_DEG, 0).sprint());
        assertFalse(travel(FAR, TravelGaitPolicy.SPRINT_LIMIT_DEG + 0.01f, 0).sprint());
    }

    @Test
    void the_heading_error_is_measured_by_magnitude_on_either_side() {
        assertEquals(travel(FAR, 40f, 0), travel(FAR, -40f, 0));
        assertEquals(travel(FAR, 90f, 0), travel(FAR, -90f, 0));
    }

    @Test
    void a_bearing_across_the_seam_is_wrapped_before_it_is_measured() {
        // 355 degrees is five degrees the other way, not a 355-degree error; without
        // the wrap every heading in the last quadrant would silently lose its hop.
        assertTrue(travel(FAR, 355f, 0).jump());
    }

    @Test
    void a_multi_turn_bearing_still_reads_as_dead_ahead() {
        // Degenerate input: the continuous-yaw plumbing hands out unwrapped angles.
        TravelGaitPolicy.Gait g = travel(FAR, -720f, 0);

        assertTrue(g.sprint());
        assertTrue(g.jump());
    }

    // --- the anti-metronome cadence ---

    @Test
    void exactly_one_landing_in_five_is_skipped() {
        int hops = 0;
        for (int i = 0; i < 10; i++) if (travel(FAR, 0f, i).jump()) hops++;

        assertEquals(8, hops);
    }

    @Test
    void the_skipped_landing_is_the_last_of_each_period() {
        assertFalse(travel(FAR, 0f, TravelGaitPolicy.HOP_SKIP_PERIOD - 1).jump());
        assertTrue(travel(FAR, 0f, TravelGaitPolicy.HOP_SKIP_PERIOD).jump());
    }

    @Test
    void a_negative_hop_index_still_skips_one_landing_in_five() {
        // floorMod, not %: with the remainder operator -1 lands on -1, never on 4,
        // so a counter that wrapped negative would skip one landing in ten.
        assertFalse(travel(FAR, 0f, -1).jump());
        assertTrue(travel(FAR, 0f, -5).jump());
    }

    // --- the sprint setting ---

    @Test
    void sprint_allowed_false_kills_the_sprint_and_the_hop_with_it() {
        // A hop taken at plain walking speed is the bunny-hopping tell with none of the
        // speed benefit, so allow-sprint governs both halves of a SPRINT-jump.
        TravelGaitPolicy.Gait g =
            TravelGaitPolicy.decide(FAR, 0f, true, true, false, false, false, false, true, SJD, 0);

        assertFalse(g.sprint());
        assertFalse(g.jump());
    }
}
