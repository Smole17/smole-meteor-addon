package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BreakAimConePolicyTest {

    // A view vector pointing due +X, level.
    private static final double VX = 1, VY = 0, VZ = 0;

    @Test
    void a_block_dead_ahead_is_zero_degrees_off() {
        assertEquals(0.0, BreakAimConePolicy.offAxisDeg(VX, VY, VZ, 5, 0, 0), 1e-6);
    }

    @Test
    void a_block_square_to_the_side_is_ninety() {
        assertEquals(90.0, BreakAimConePolicy.offAxisDeg(VX, VY, VZ, 0, 0, 5), 1e-6);
        assertEquals(90.0, BreakAimConePolicy.offAxisDeg(VX, VY, VZ, 0, 5, 0), 1e-6);
    }

    @Test
    void a_block_directly_behind_is_a_hundred_and_eighty() {
        assertEquals(180.0, BreakAimConePolicy.offAxisDeg(VX, VY, VZ, -5, 0, 0), 1e-6);
    }

    @Test
    void the_diagonal_is_forty_five() {
        assertEquals(45.0, BreakAimConePolicy.offAxisDeg(VX, VY, VZ, 3, 0, 3), 1e-6);
    }

    @Test
    void distance_along_the_axis_does_not_change_the_angle() {
        double near = BreakAimConePolicy.offAxisDeg(VX, VY, VZ, 1, 1, 0);
        double far = BreakAimConePolicy.offAxisDeg(VX, VY, VZ, 10, 10, 0);
        assertEquals(near, far, 1e-6);
    }

    @Test
    void the_view_vector_need_not_be_a_unit_vector() {
        assertEquals(45.0, BreakAimConePolicy.offAxisDeg(7, 0, 0, 3, 0, 3), 1e-6);
    }

    @Test
    void a_block_at_the_eye_is_refused_rather_than_producing_a_nan() {
        // Degenerate: no direction to measure. 180 reads as "outside every cone", which is
        // the safe answer — a break with no bearing is exactly what must not be named.
        assertEquals(180.0, BreakAimConePolicy.offAxisDeg(VX, VY, VZ, 0, 0, 0), 1e-6);
        assertEquals(180.0, BreakAimConePolicy.offAxisDeg(0, 0, 0, 1, 0, 0), 1e-6);
    }

    // --- the gate ---------------------------------------------------------

    @Test
    void a_cone_of_zero_or_less_is_off() {
        assertTrue(BreakAimConePolicy.withinCone(179.0, 0.0));
        assertTrue(BreakAimConePolicy.withinCone(179.0, -1.0));
    }

    @Test
    void the_cone_is_a_half_angle_and_its_edge_is_inside() {
        assertTrue(BreakAimConePolicy.withinCone(30.0, 30.0));
        assertFalse(BreakAimConePolicy.withinCone(30.01, 30.0));
    }
}
