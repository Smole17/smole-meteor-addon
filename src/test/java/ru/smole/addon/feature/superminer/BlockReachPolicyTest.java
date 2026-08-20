package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockReachPolicyTest {

    private static final double RANGE = 4.5;

    @Test
    void an_eye_inside_the_block_is_at_zero_distance() {
        assertEquals(0.0, BlockReachPolicy.nearestDistSq(0.5, 0.5, 0.5, 0, 0, 0), 1e-9);
    }

    @Test
    void the_block_reported_from_the_seat_is_in_reach_and_was_being_refused() {
        // Feet at (-1387, 97, 497), block at (-1387, 103, 497) -- straight overhead. Standing
        // eye height is 1.62, so the eye is at y 98.62 and the block's underside at y 103.0:
        // 4.38 blocks, inside the 4.5 the setting allows. The module measured to the block
        // CENTRE at y 103.5 instead -- 4.88 -- and refused a block the client breaks by hand.
        double eyeY = 97 + 1.62;
        double nearest = Math.sqrt(BlockReachPolicy.nearestDistSq(-1386.5, eyeY, 497.5,
            -1387, 103, 497));
        assertEquals(4.38, nearest, 0.01);
        assertTrue(BlockReachPolicy.withinReach(-1386.5, eyeY, 497.5, -1387, 103, 497, RANGE));

        double toCentre = Math.sqrt(
            Math.pow(103.5 - eyeY, 2));
        assertEquals(4.88, toCentre, 0.01);
        assertFalse(toCentre <= RANGE, "the old centre measure is what refused it");
    }

    @Test
    void the_gap_is_half_a_block_straight_up_and_more_on_the_diagonal() {
        // Straight up: the centre is half a block past the face.
        double up = Math.sqrt(BlockReachPolicy.nearestDistSq(0.5, 0.0, 0.5, 0, 5, 0));
        assertEquals(5.0, up, 1e-9);
        // Corner-on: the centre is up to the half-diagonal past the nearest corner.
        double diag = Math.sqrt(BlockReachPolicy.nearestDistSq(0.0, 0.0, 0.0, 3, 3, 3));
        assertEquals(Math.sqrt(27.0), diag, 1e-9);
    }

    @Test
    void it_never_reaches_further_than_the_centre_measure_did() {
        // The change can only ever ADMIT blocks, never refuse one that used to pass: the
        // nearest point of a box is never further away than its centre.
        for (int dy = 0; dy <= 8; dy++) {
            double nearest = BlockReachPolicy.nearestDistSq(0.5, 1.62, 0.5, 0, dy, 0);
            double centre = Math.pow(dy + 0.5 - 1.62, 2);
            assertTrue(nearest <= centre + 1e-9, "dy=" + dy);
        }
    }

    @Test
    void out_of_range_is_still_out_of_range() {
        assertFalse(BlockReachPolicy.withinReach(0.5, 1.62, 0.5, 0, 20, 0, RANGE));
    }
}
