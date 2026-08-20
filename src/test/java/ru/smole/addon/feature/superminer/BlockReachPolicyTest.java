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

    // ----------------------------------------------------------- the aim gate

    @Test
    void the_block_reported_as_unbreakable_is_admitted_by_the_box_and_refused_by_the_aim() {
        // Reported from the seat 2026-08-20: feet at (-345, 85, 917), the module locked onto
        // (-348, 85, 921) and spent about ten seconds failing to break it. It never could.
        //
        // The nearest CORNER of that block is 4.35 from the eye, inside the 4.5 range, so
        // nearestDistSq admits it and every selector keeps it in the pool. But the head has no
        // aim point there: BlockScanner#aimCandidatePoints only ever offers FACE CENTRES, and
        // the nearest of those is 4.78 away -- past the end of the 4.5-long ray
        // getCrosshairBlock() casts. So the crosshair can never rest on it, BreakDriver never
        // holds the key, and the block cannot break at all.
        double eyeY = 85 + 1.62;
        double nearest = Math.sqrt(BlockReachPolicy.nearestDistSq(-344.5, eyeY, 917.5, -348, 85, 921));
        double aim = Math.sqrt(BlockReachPolicy.aimDistSq(-344.5, eyeY, 917.5, -348, 85, 921));
        assertEquals(4.35, nearest, 0.01);
        assertEquals(4.78, aim, 0.01);

        assertTrue(BlockReachPolicy.withinReach(-344.5, eyeY, 917.5, -348, 85, 921, RANGE),
            "the box gate admits it -- which is how the module came to be parked on it");
        assertFalse(BlockReachPolicy.withinAimReach(-344.5, eyeY, 917.5, -348, 85, 921, RANGE),
            "the aim gate is the one the crosshair has to satisfy, and it does not");
    }

    @Test
    void the_block_proved_reachable_by_hand_is_still_admitted() {
        // The discriminating case. The seat proved (-1387, 103, 497) breakable by hand from
        // feet at (-1387, 97, 497), and that is what nearestDistSq was written for. The aim
        // gate must not take it back: its bottom-face point is 4.43 away, still inside 4.5.
        double eyeY = 97 + 1.62;
        assertEquals(4.43, Math.sqrt(BlockReachPolicy.aimDistSq(-1386.5, eyeY, 497.5, -1387, 103, 497)), 0.01);
        assertTrue(BlockReachPolicy.withinAimReach(-1386.5, eyeY, 497.5, -1387, 103, 497, RANGE));
    }

    @Test
    void the_aim_point_is_never_nearer_than_the_box_and_never_further_than_the_centre() {
        // Why this is the right gate and not a return to the centre measure. The aim point sits
        // ON a face, so it can never beat the box's nearest point -- and it is on the face
        // TURNED TOWARD THE EYE, so it can never be worse than the centre. The whole measured
        // win of the box correction (descent depth 12.9 -> 10.1, cap 42% -> 22%) lives in that
        // second half and is kept.
        double eyeY = 1.62;
        for (int x = -6; x <= 6; x++) {
            for (int y = -6; y <= 6; y++) {
                for (int z = -6; z <= 6; z++) {
                    if (x == 0 && y == 0 && z == 0) continue;
                    double near = BlockReachPolicy.nearestDistSq(0.5, eyeY, 0.5, x, y, z);
                    double aim = BlockReachPolicy.aimDistSq(0.5, eyeY, 0.5, x, y, z);
                    double cx = x + 0.5 - 0.5, cy = y + 0.5 - eyeY, cz = z + 0.5 - 0.5;
                    double centre = cx * cx + cy * cy + cz * cz;
                    assertTrue(aim >= near - 1e-9, "aim " + aim + " < box " + near + " at " + x + "," + y + "," + z);
                    // The one exception is the cell the eye is standing INSIDE, where every
                    // axis offset is smaller than the inset and the "nearest visible face" has
                    // no meaning. It is 0.33 against 0.12 blocks and is never a target.
                    boolean eyeInside = x == 0 && y == 1 && z == 0;
                    if (eyeInside) continue;
                    assertTrue(aim <= centre + 1e-9, "aim " + aim + " > centre " + centre + " at " + x + "," + y + "," + z);
                }
            }
        }
    }

    @Test
    void straight_on_the_aim_point_is_the_face_and_the_two_gates_agree() {
        // Head-on to a face there is nothing much to disagree about: the nearest point of the
        // box IS the centre of the face the eye looks at, and the aim point is the 0.05 inset
        // behind it. That 0.05 is the whole gap, which is why this correction costs almost
        // nothing on the mass in front of the body and everything on the far corner behind it.
        double box = Math.sqrt(BlockReachPolicy.nearestDistSq(0.5, 0.5, 0.5, 0, 0, 5));
        double aim = Math.sqrt(BlockReachPolicy.aimDistSq(0.5, 0.5, 0.5, 0, 0, 5));
        assertEquals(4.5, box, 1e-9);
        assertEquals(4.55, aim, 1e-9);
        assertEquals(0.5 - BlockReachPolicy.AIM_FACE_INSET, aim - box, 1e-9);
    }
}
