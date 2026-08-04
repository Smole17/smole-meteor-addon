package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClimbPolicyTest {

    // --- mountable ---

    @Test
    void single_step_with_headroom_is_mountable() {
        assertTrue(ClimbPolicy.mountable(1, true, true, true));
    }

    @Test
    void single_step_without_landing_clearance_is_not_mountable() {
        // A block above the step: landing there would suffocate, the hop is futile.
        assertFalse(ClimbPolicy.mountable(1, false, true, true));
    }

    @Test
    void ceiling_over_the_takeoff_is_not_mountable() {
        // The step itself is clear, but the player stands in a two-high corridor:
        // the jump bumps the ceiling ~0.2 blocks up and can NEVER reach the step
        // top, so every attempt is another bounce in place.
        assertFalse(ClimbPolicy.mountable(1, true, false, true));
    }

    @Test
    void two_block_wall_is_not_mountable() {
        // The whole bug: a vanilla jump clears one block, so this can never
        // succeed and must not be attempted at all.
        assertFalse(ClimbPolicy.mountable(2, true, true, true));
    }

    @Test
    void flat_collision_is_not_mountable() {
        // horizontalCollision against a corner/wall at feet level: nothing to
        // mount, jumping only burns the tick.
        assertFalse(ClimbPolicy.mountable(0, true, true, true));
    }

    @Test
    void airborne_is_not_mountable() {
        assertFalse(ClimbPolicy.mountable(1, true, true, false));
    }

    // --- committed hop ---

    @Test
    void hop_hold_covers_the_whole_jump_arc() {
        // A vanilla jump apexes around tick 6 and is back on the floor by ~12.
        // Anything shorter releases forward while the body is still above the
        // step, which is exactly how the carry fails.
        assertTrue(ClimbPolicy.HOP_TICKS >= 12);
    }

    @Test
    void first_hop_at_a_spot_is_allowed() {
        assertTrue(ClimbPolicy.hopAllowed(0));
    }

    @Test
    void a_second_hop_is_allowed_after_one_failure() {
        assertTrue(ClimbPolicy.hopAllowed(1));
    }

    @Test
    void hops_stop_after_the_attempt_bound() {
        // The user-visible symptom is "stands in front of a block and keeps
        // jumping". Even when every geometry probe says yes and the carry still
        // fails, the walker must stop re-taking the hop and let the walk be
        // abandoned instead of bouncing forever.
        assertFalse(ClimbPolicy.hopAllowed(ClimbPolicy.MAX_HOP_ATTEMPTS));
        assertFalse(ClimbPolicy.hopAllowed(ClimbPolicy.MAX_HOP_ATTEMPTS + 3));
    }

    @Test
    void a_hop_that_gained_a_layer_landed() {
        assertTrue(ClimbPolicy.hopLanded(64, 65));
    }

    @Test
    void a_hop_back_onto_the_same_floor_did_not_land() {
        assertFalse(ClimbPolicy.hopLanded(64, 64));
    }

    @Test
    void a_hop_that_ended_lower_did_not_land() {
        // Slid off the face and fell: not a mount, count it as a failure.
        assertFalse(ClimbPolicy.hopLanded(64, 63));
    }

    // --- measureRise ---
    //
    // The probe the whole fix rests on: every jump driver except the walker's
    // obstacle branch used to decide from where the WAYPOINT was, or from whether
    // something had been touched, and never from the height of the thing in front.
    // `passable.test(h)` asks about the cell h above the feet, in the travel column.

    /** A face `height` blocks tall standing in the travel column. */
    private static java.util.function.IntPredicate face(int height) {
        return h -> h >= height;
    }

    @Test
    void an_open_travel_column_measures_no_rise() {
        assertEquals(0, ClimbPolicy.measureRise(face(0), ClimbPolicy.MAX_PROBE_RISE));
    }

    @Test
    void a_single_step_measures_one() {
        assertEquals(1, ClimbPolicy.measureRise(face(1), ClimbPolicy.MAX_PROBE_RISE));
    }

    @Test
    void a_two_block_face_measures_two() {
        // The reported case. It must come back as 2 and not as 1, because 1 is the
        // only answer that jumps.
        assertEquals(2, ClimbPolicy.measureRise(face(2), ClimbPolicy.MAX_PROBE_RISE));
    }

    @Test
    void a_face_taller_than_the_cap_stops_at_the_cap() {
        // Every rise above MAX_CLIMB is refused identically, so there is no reason
        // to scan the sky — but the answer must still be > MAX_CLIMB.
        int tall = ClimbPolicy.measureRise(face(40), ClimbPolicy.MAX_PROBE_RISE);

        assertEquals(ClimbPolicy.MAX_PROBE_RISE + 1, tall);
        assertTrue(tall > ClimbPolicy.MAX_CLIMB);
    }

    @Test
    void an_overhang_above_a_clear_step_is_not_counted_into_the_rise() {
        // Solid at feet level, air above it, solid again two up: the STEP is one
        // block. Whether the landing is survivable is landingClear's question, not
        // the rise's — conflating them would refuse a legal hop under a low roof
        // for the wrong reason.
        java.util.function.IntPredicate overhang = h -> h == 1;

        assertEquals(1, ClimbPolicy.measureRise(overhang, ClimbPolicy.MAX_PROBE_RISE));
    }

    // --- climbHop: the one question every driver now asks ---

    @Test
    void a_clean_single_step_is_hopped() {
        assertTrue(ClimbPolicy.climbHop(1, true, true, true, 0));
    }

    @Test
    void a_two_block_face_is_never_hopped_however_clear_it_is() {
        // The report, stated as a test. landingClear and headroomClear are both true
        // here — a 2-high face with open air above it is the geometry that fooled
        // every rule in PathExecutor — and it still must not be jumped at.
        assertFalse(ClimbPolicy.climbHop(2, true, true, true, 0));
    }

    @Test
    void a_face_at_the_probe_cap_is_never_hopped() {
        assertFalse(ClimbPolicy.climbHop(ClimbPolicy.MAX_PROBE_RISE + 1, true, true, true, 0));
    }

    @Test
    void an_open_column_is_not_a_hop() {
        // Nothing in front: a jump here is a bunny-hop tell with no purpose.
        assertFalse(ClimbPolicy.climbHop(0, true, true, true, 0));
    }

    @Test
    void the_attempt_bound_applies_to_the_climb_hop() {
        // The probes cannot see a mob, a shove or an entity collision defeating the
        // carry, so the bound is what actually guarantees the bot stops re-taking a
        // hop that demonstrably does not work.
        assertTrue(ClimbPolicy.climbHop(1, true, true, true, ClimbPolicy.MAX_HOP_ATTEMPTS - 1));
        assertFalse(ClimbPolicy.climbHop(1, true, true, true, ClimbPolicy.MAX_HOP_ATTEMPTS));
    }

    @Test
    void climb_hop_still_answers_to_the_clearance_probes() {
        assertFalse(ClimbPolicy.climbHop(1, false, true, true, 0), "no landing clearance");
        assertFalse(ClimbPolicy.climbHop(1, true, false, true, 0), "no take-off headroom");
        assertFalse(ClimbPolicy.climbHop(1, true, true, false, 0), "airborne");
    }

    // --- chaseWorthwhile ---

    @Test
    void stand_spot_at_feet_level_is_worth_chasing() {
        assertTrue(ClimbPolicy.chaseWorthwhile(64, 64));
    }

    @Test
    void one_block_up_is_worth_chasing() {
        assertTrue(ClimbPolicy.chaseWorthwhile(64, 65));
    }

    @Test
    void two_blocks_up_is_not_worth_chasing() {
        // findMiningPosition searches dy -4..+2 around the TARGET, so a layer
        // above the feet resolves stand spots the walker cannot reach.
        assertFalse(ClimbPolicy.chaseWorthwhile(64, 66));
    }

    @Test
    void four_blocks_up_is_not_worth_chasing() {
        assertFalse(ClimbPolicy.chaseWorthwhile(64, 68));
    }

    @Test
    void descending_is_never_gated() {
        assertTrue(ClimbPolicy.chaseWorthwhile(64, 60));
    }
}
