package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The ceiling-reach exemption, expressed as geometry.
 *
 * <p>Reported 2026-08-04: «SuperMiner не ломает блоки прямо над ним». The scan band
 * reached {@code feet + 3} and the selector ranked at-or-above-feet blocks above the
 * floor, so the ceiling was in the candidate set the whole time — it simply could not
 * be aimed at, because nothing exempted an up-look from {@code min-pitch} the way
 * {@code ownColumnDig} has always exempted a down-look from {@code max-pitch}.
 */
class CeilingReachPolicyTest {

    /** Eye-to-aim-point offsets for a block two levels up, aimed at through its
     *  bottom face: the point sits at {@code feet + 2.05}, the eye at {@code feet + 1.62}. */
    private static final double PLUS_TWO_BOTTOM_FACE = 0.43;

    // ------------------------------------------------------------------ the own column

    @Test
    void the_block_straight_overhead_is_overhead() {
        // The literal complaint: dead centre in its own cell, horizontal distance zero.
        assertTrue(CeilingReachPolicy.overhead(0.0, PLUS_TWO_BOTTOM_FACE));
    }

    @Test
    void the_own_column_is_overhead_from_any_corner_of_the_cell() {
        // The player's hitbox keeps its centre 0.3 inside the cell, so the worst case
        // offset from its own column's centre is hypot(0.2, 0.2) ~= 0.28. Well inside.
        assertTrue(CeilingReachPolicy.overhead(0.28, PLUS_TWO_BOTTOM_FACE));
    }

    // -------------------------------------------------------------------- the 3x3 ring

    @Test
    void the_worst_case_diagonal_neighbour_is_overhead() {
        // hypot(1.2, 1.2) = 1.697: a diagonal neighbour's column centre seen from the
        // far corner of the player's own cell. This is what OVERHEAD_HORIZ_MAX is sized
        // for, so it must pass with margin to spare.
        assertTrue(CeilingReachPolicy.overhead(Math.hypot(1.2, 1.2), PLUS_TWO_BOTTOM_FACE));
    }

    @Test
    void the_bound_itself_is_overhead() {
        assertTrue(CeilingReachPolicy.overhead(CeilingReachPolicy.OVERHEAD_HORIZ_MAX,
                                               PLUS_TWO_BOTTOM_FACE));
    }

    // ------------------------------------------------------------- beyond the ceiling

    @Test
    void a_block_further_out_than_the_ring_is_not_overhead() {
        // The exemption must stay a rule about the ceiling. A high block two and a half
        // blocks away is a wall being craned at, and min-pitch keeps its say over it.
        assertFalse(CeilingReachPolicy.overhead(2.5, PLUS_TWO_BOTTOM_FACE));
    }

    @Test
    void the_5x5_corner_is_not_overhead() {
        // hypot(2.2, 2.2) = 3.11 — the next ring out, deliberately excluded.
        assertFalse(CeilingReachPolicy.overhead(Math.hypot(2.2, 2.2), PLUS_TWO_BOTTOM_FACE));
    }

    // ------------------------------------------------------------------- not a ceiling

    @Test
    void a_point_at_or_below_the_eye_is_never_overhead() {
        // Only an UP-look needs the exemption; a level or downward one is already
        // governed correctly (and downward has ownColumnDig of its own).
        for (double horiz : new double[] {0.0, 0.5, 1.0, 2.0}) {
            assertFalse(CeilingReachPolicy.overhead(horiz, 0.0),
                "level look at horiz " + horiz + " is not overhead");
            assertFalse(CeilingReachPolicy.overhead(horiz, -0.43),
                "downward look at horiz " + horiz + " is not overhead");
        }
    }

    @Test
    void a_block_at_head_level_beside_the_player_is_not_overhead() {
        // A block at feet+1 next to the player has its centre at feet+1.5, BELOW an eye
        // at feet+1.62 — so the "above the eye" test alone starts the exemption at
        // feet+2, with no height term to keep in sync with the scan band.
        assertFalse(CeilingReachPolicy.overhead(1.0, 1.5 - 1.62));
    }
}
