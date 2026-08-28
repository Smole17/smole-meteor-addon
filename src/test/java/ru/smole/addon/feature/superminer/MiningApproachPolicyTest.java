package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MiningApproachPolicyTest {

    private static final double HOLD = MiningApproachPolicy.HOLD_DIST;

    @Test
    void a_wall_in_front_keeps_the_body_on_the_creep_it_already_has() {
        // Dense mining is not this policy's business: the creep-into-wall drive owns the body
        // there and has its own ledge and drop gates. Two drives on one pair of keys is how
        // you get a body that fights itself.
        assertFalse(MiningApproachPolicy.closeIn(true, true, 2, 5.0, HOLD));
    }

    @Test
    void a_thick_mass_is_mined_from_where_the_body_stands() {
        // With the mass in reach there is nothing to walk to — everything the head wants is
        // already inside `range`, and closing in would only bury the body in it.
        assertFalse(MiningApproachPolicy.closeIn(false, true,
            MiningApproachPolicy.THIN_MASS + 1, 5.0, HOLD));
    }

    @Test
    void a_thin_mass_with_the_target_out_ahead_is_walked_to() {
        // The 2026-08-23 session: scan 0..10 blocks, MINING 63% of ticks, body at 0.94 b/s
        // in the windows where MINING ran 85%+. This is the case that was standing still.
        assertTrue(MiningApproachPolicy.closeIn(false, true, 3, 4.0, HOLD));
        assertTrue(MiningApproachPolicy.closeIn(false, true, 1, 3.5, HOLD));
    }

    @Test
    void nothing_to_mine_means_nothing_to_close_on() {
        assertFalse(MiningApproachPolicy.closeIn(false, false, 1, 5.0, HOLD));
    }

    @Test
    void the_body_stops_at_working_distance_instead_of_standing_on_the_block() {
        // Walking onto the target is worse than standing off it: the aim goes vertical and
        // the module ends up in its own column.
        assertFalse(MiningApproachPolicy.closeIn(false, true, 2, HOLD, HOLD));
        assertFalse(MiningApproachPolicy.closeIn(false, true, 2, 0.5, HOLD));
        assertTrue(MiningApproachPolicy.closeIn(false, true, 2, HOLD + 0.01, HOLD));
    }

    @Test
    void the_thin_mass_bound_is_inclusive_of_the_thin_side() {
        assertTrue(MiningApproachPolicy.closeIn(false, true,
            MiningApproachPolicy.THIN_MASS, 4.0, HOLD));
    }

    @Test
    void the_hold_distance_is_rolled_fresh_so_two_approaches_never_end_alike() {
        // Same principle as the eased stroke: the module's cover is that it does not repeat
        // itself. A fixed stop distance would put the body on the same spot relative to every
        // target it ever walks to.
        double lo = MiningApproachPolicy.holdDist(0.0);
        double mid = MiningApproachPolicy.holdDist(0.5);
        double hi = MiningApproachPolicy.holdDist(1.0);
        assertTrue(lo < mid && mid < hi, "the roll must move the stop distance");
        assertEquals(HOLD, mid, 1e-6, "the middle of the roll is the nominal distance");
        assertEquals(HOLD - MiningApproachPolicy.HOLD_SPREAD / 2, lo, 1e-6);
        assertEquals(HOLD + MiningApproachPolicy.HOLD_SPREAD / 2, hi, 1e-6);
    }

    @Test
    void a_degenerate_distance_never_walks() {
        assertFalse(MiningApproachPolicy.closeIn(false, true, 2, Double.NaN, HOLD));
    }
}
