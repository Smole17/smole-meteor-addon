package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Where the sweep's working sector points, and how it is allowed to move.
 *
 * <p>The sector is a frozen forward heading plus {@code sweep-arc} either side, and
 * freezing it is what stops the head spinning: "farthest from the LIVE head" over a mass
 * that rings the player is always the block ~180 degrees behind, and re-picking chains
 * those into full turns. So the heading is seeded once per MINING episode from the
 * candidate centroid and held.
 *
 * <p>Held for the whole episode, though, is too long. The head sweeps to one edge of the
 * sector, finds nothing further that way — the mass beyond is outside the cone, not
 * absent — reverses, sweeps to the other edge, and reverses again. It lawnmowers inside a
 * fixed cone over ground it has already cleared while the face it should be eating sits
 * just outside. That is the reported "ходит туда-сюда по сектору", and neither the
 * direction commitment nor the pass metric can see it: both only ever range over the pool
 * the cone already admits.
 *
 * <p>This class is the middle ground. At the end of a pass — the one moment the sweep is
 * between strokes anyway — the heading is allowed to DRIFT toward the mass that is left,
 * by no more than a cap. Bounded, so the cone walks around the mine with the work instead
 * of whipping to whatever is behind; live, so a cleared face is left behind rather than
 * swept a second time.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
class SweepFacePolicyTest {

    private static final float CAP = 30f;

    // === The centroid =====================================================

    @Test
    void the_centroid_of_one_block_is_that_block() {
        assertEquals(42f, SweepFacePolicy.centroidYaw(new float[]{42f}, 0f), 1e-3f);
    }

    @Test
    void the_centroid_is_circular_and_not_arithmetic() {
        // 170 and -170 straddle the seam. Their arithmetic mean is 0 — dead opposite the
        // mass. The circular mean is 180, which is where the blocks actually are.
        float c = SweepFacePolicy.centroidYaw(new float[]{170f, -170f}, 0f);
        assertEquals(0f, SweepAimController.wrapDegrees(c - 180f), 1e-2f);
    }

    @Test
    void an_empty_pool_keeps_the_fallback() {
        assertEquals(77f, SweepFacePolicy.centroidYaw(new float[]{}, 77f), 1e-3f);
    }

    @Test
    void a_pool_that_cancels_out_keeps_the_fallback() {
        // Mass dead ahead and dead behind sums to nothing, and atan2(0,0) is not an
        // answer. Keeping the current heading is: the sector is where the work was.
        assertEquals(77f, SweepFacePolicy.centroidYaw(new float[]{0f, 180f}, 77f), 1e-3f);
    }

    // === The drift ========================================================

    @Test
    void a_face_already_on_the_mass_does_not_move() {
        assertEquals(20f, SweepFacePolicy.drift(20f, 20f, CAP), 1e-3f);
    }

    @Test
    void the_face_follows_the_mass_when_it_is_within_the_cap() {
        assertEquals(35f, SweepFacePolicy.drift(20f, 35f, CAP), 1e-3f);
    }

    @Test
    void the_face_never_moves_further_than_the_cap_in_one_pass() {
        // The whole reason the heading was frozen: an unbounded re-seed onto mass that
        // rings the player is a spin. It may follow the work, one stroke at a time.
        assertEquals(50f, SweepFacePolicy.drift(20f, 170f, CAP), 1e-3f);
        // ...and the same the other way. Note -170 would NOT be it: from 20 that is 170
        // degrees to the RIGHT, not 190 to the left, so it drifts positive like the case
        // above. -100 is genuinely counter-clockwise.
        assertEquals(-10f, SweepFacePolicy.drift(20f, -100f, CAP), 1e-3f);
    }

    @Test
    void the_face_drifts_the_short_way_round_the_seam() {
        // Current 179, mass at -175: that is 6 degrees to the right, not 354 to the left.
        float out = SweepFacePolicy.drift(179f, -175f, CAP);
        assertEquals(185f, out, 1e-3f);
    }

    @Test
    void the_face_stays_continuous_and_is_never_wrapped() {
        // Yaw here is unreduced — the drivers accumulate it (see AimModulo360Test) and a
        // heading that suddenly comes back wrapped would hand the sweep a ~720 degree
        // command. Drifting from an accumulated 725 must land near 725, not near 5.
        float out = SweepFacePolicy.drift(725f, 10f, CAP);
        assertTrue(Math.abs(out - 725f) <= CAP + 1e-3f,
            "heading jumped off its accumulated branch: " + out);
        // ...and it moved toward the mass, which from 725 (== 5 mod 360) is +5.
        assertEquals(730f, out, 1e-3f);
    }

    @Test
    void the_cap_is_symmetric() {
        assertEquals(0f, SweepFacePolicy.drift(0f, 0f, CAP), 1e-3f);
        assertEquals(CAP, SweepFacePolicy.drift(0f, 90f, CAP), 1e-3f);
        assertEquals(-CAP, SweepFacePolicy.drift(0f, -90f, CAP), 1e-3f);
    }

    @Test
    void a_zero_cap_freezes_the_face_exactly_as_before() {
        // The escape hatch: with no drift allowed this is the behaviour that shipped.
        assertEquals(20f, SweepFacePolicy.drift(20f, 170f, 0f), 1e-3f);
    }
}
