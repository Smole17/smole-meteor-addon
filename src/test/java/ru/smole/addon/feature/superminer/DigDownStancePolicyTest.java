package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DigDownStancePolicyTest {

    private static final double EPS = 1e-12;

    // --- centred ---

    @Test
    void dead_centre_is_centred() {
        assertTrue(DigDownStancePolicy.centred(0.5, 0.5));
    }

    @Test
    void dead_centre_needs_no_nudge() {
        DigDownStancePolicy.Nudge n = DigDownStancePolicy.nudge(0.5, 0.5);
        assertEquals(new DigDownStancePolicy.Nudge(0.0, 0.0), n);
    }

    @Test
    void the_low_edge_is_inclusive() {
        // The edge is measured against the PADDED window, so a body sitting exactly
        // on it still has MARGIN of real clearance from the rim.
        assertTrue(DigDownStancePolicy.centred(DigDownStancePolicy.LOW, DigDownStancePolicy.LOW));
    }

    @Test
    void the_high_edge_is_inclusive() {
        assertTrue(DigDownStancePolicy.centred(DigDownStancePolicy.HIGH, DigDownStancePolicy.HIGH));
    }

    @Test
    void just_below_the_low_edge_is_not_centred() {
        assertFalse(DigDownStancePolicy.centred(DigDownStancePolicy.LOW - 1e-9, 0.5));
    }

    @Test
    void just_above_the_high_edge_is_not_centred() {
        assertFalse(DigDownStancePolicy.centred(0.5, DigDownStancePolicy.HIGH + 1e-9));
    }

    @Test
    void one_good_axis_does_not_make_a_stance_centred() {
        // Both axes have to clear: the box overlaps the neighbouring column if
        // either one does, and that column's floor is what holds the player up.
        assertFalse(DigDownStancePolicy.centred(0.5, 0.15));
        assertFalse(DigDownStancePolicy.centred(0.15, 0.5));
    }

    @Test
    void a_body_pinned_against_a_block_face_is_not_centred() {
        // The creep-into-wall stops the body flush against a face, ~0.2 into the
        // cell. Breaking underfoot from there leaves the player on the rim of a
        // one-deep pit, which is the whole bug this policy exists to stop.
        assertFalse(DigDownStancePolicy.centred(0.2, 0.5));
    }

    // --- nudge ---

    @Test
    void a_body_low_on_one_axis_is_nudged_up_on_that_axis_only() {
        DigDownStancePolicy.Nudge n = DigDownStancePolicy.nudge(0.2, 0.5);
        assertTrue(n.dx() > 0.0);
        assertEquals(0.0, n.dz(), EPS);
    }

    @Test
    void the_low_nudge_is_exactly_the_gap_to_the_near_edge() {
        // Not to the cell centre: the shortest legal shuffle, not a re-approach.
        assertEquals(0.18, DigDownStancePolicy.nudge(0.2, 0.5).dx(), EPS);
    }

    @Test
    void a_body_high_on_one_axis_is_nudged_down_on_that_axis_only() {
        DigDownStancePolicy.Nudge n = DigDownStancePolicy.nudge(0.5, 0.9);
        assertEquals(0.0, n.dx(), EPS);
        assertEquals(-0.28, n.dz(), EPS);
    }

    @Test
    void a_corner_stance_is_nudged_on_both_axes() {
        // Low on X, high on Z: the two corrections are independent and both fire.
        DigDownStancePolicy.Nudge n = DigDownStancePolicy.nudge(0.1, 0.95);
        assertTrue(n.dx() > 0.0);
        assertTrue(n.dz() < 0.0);
    }

    @Test
    void a_body_on_the_cell_boundary_is_nudged_by_the_whole_low_edge() {
        // Degenerate but reachable: frac == 0 is the block corner.
        assertEquals(DigDownStancePolicy.LOW, DigDownStancePolicy.nudge(0.0, 0.0).dx(), EPS);
    }

    @Test
    void a_body_on_the_far_cell_boundary_is_nudged_back_by_the_whole_low_edge() {
        assertEquals(-DigDownStancePolicy.LOW, DigDownStancePolicy.nudge(1.0, 1.0).dz(), EPS);
    }

    @Test
    void applying_a_low_nudge_lands_on_the_window_edge_and_that_edge_drops_through() {
        double f = 0.2;
        double landed = f + DigDownStancePolicy.nudge(f, 0.5).dx();
        assertEquals(DigDownStancePolicy.LOW, landed, EPS);
        assertTrue(DigDownStancePolicy.centred(landed, 0.5));
    }

    @Test
    void applying_a_high_nudge_lands_on_the_window_edge_and_that_edge_drops_through() {
        double f = 0.9;
        double landed = f + DigDownStancePolicy.nudge(0.5, f).dz();
        assertEquals(DigDownStancePolicy.HIGH, landed, EPS);
        assertTrue(DigDownStancePolicy.centred(0.5, landed));
    }

    @Test
    void a_stance_already_inside_the_window_is_left_alone() {
        DigDownStancePolicy.Nudge n = DigDownStancePolicy.nudge(0.4, 0.6);
        assertEquals(0.0, n.dx(), EPS);
        assertEquals(0.0, n.dz(), EPS);
    }

    // --- the window itself ---

    @Test
    void the_window_edges_are_the_documented_values() {
        assertEquals(0.38, DigDownStancePolicy.LOW, EPS);
        assertEquals(0.62, DigDownStancePolicy.HIGH, EPS);
    }

    @Test
    void the_window_is_wider_than_zero() {
        // If LOW ever crept past HIGH nothing would ever be centred and the descent
        // would silently never fire — the stance would oscillate forever instead.
        assertTrue(DigDownStancePolicy.HIGH > DigDownStancePolicy.LOW);
    }

    @Test
    void the_window_keeps_the_whole_hitbox_off_the_rim() {
        // The raw fall-through window is [HALF_WIDTH, 1 - HALF_WIDTH]; ours is
        // strictly inside it, which is what MARGIN buys.
        assertTrue(DigDownStancePolicy.LOW > DigDownStancePolicy.HALF_WIDTH);
        assertTrue(DigDownStancePolicy.HIGH < 1.0 - DigDownStancePolicy.HALF_WIDTH);
    }

    // --- frac ---

    @Test
    void frac_of_a_positive_coordinate_is_the_part_inside_its_block() {
        assertEquals(0.25, DigDownStancePolicy.frac(3.25), EPS);
    }

    @Test
    void frac_of_a_negative_coordinate_counts_from_the_block_below() {
        // -3.25 sits in block -4, three quarters of the way across it. A plain
        // remainder would say -0.25 and every descent west/north of origin would
        // read as off centre.
        assertEquals(0.75, DigDownStancePolicy.frac(-3.25), EPS);
    }

    @Test
    void frac_of_an_exact_integer_is_zero() {
        assertEquals(0.0, DigDownStancePolicy.frac(64.0), EPS);
    }

    @Test
    void frac_of_a_negative_integer_is_zero() {
        assertEquals(0.0, DigDownStancePolicy.frac(-64.0), EPS);
    }

    @Test
    void a_negative_world_position_can_be_centred() {
        double fx = DigDownStancePolicy.frac(-3.5);
        double fz = DigDownStancePolicy.frac(-120.5);
        assertTrue(DigDownStancePolicy.centred(fx, fz));
    }

    // --- degenerate input ---

    @Test
    void nan_fractions_are_not_centred() {
        assertFalse(DigDownStancePolicy.centred(Double.NaN, 0.5));
        assertFalse(DigDownStancePolicy.centred(0.5, Double.NaN));
        assertFalse(DigDownStancePolicy.centred(Double.NaN, Double.NaN));
    }

    @Test
    void a_nan_fraction_asks_for_no_nudge_because_centred_is_the_gate() {
        // Neither comparison holds for NaN, so the axis reports "already inside".
        // Harmless: centred() refuses the stance anyway, so nothing is broken.
        DigDownStancePolicy.Nudge n = DigDownStancePolicy.nudge(Double.NaN, Double.NaN);
        assertEquals(0.0, n.dx(), EPS);
        assertFalse(DigDownStancePolicy.centred(Double.NaN, Double.NaN));
    }
}
