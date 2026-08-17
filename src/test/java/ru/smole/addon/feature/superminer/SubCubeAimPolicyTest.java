package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SubCubeAimPolicyTest {

    /** MinerStateMachine.SWEEP_ENDPOINT_REACHED_DEG. */
    private static final float FULL_CUBE_ARRIVAL = 8f;
    /** HeadDriver.SWEEP_WOBBLE_DEG + SWEEP_JITTER_DEG. */
    private static final double EXCURSION = 3.6;

    /** A player head: outline (4,0,4)-(12,8,12), i.e. 0.5 blocks across. */
    private static final double SKULL_HALF = 0.25;
    private static final double CUBE_HALF = 0.5;

    // ---- the regression this class exists for --------------------------------

    @Test
    void the_sweep_declared_arrival_before_the_crosshair_was_ever_on_a_skull() {
        // The whole bug in one assertion. At four blocks a skull is 3.58 degrees of
        // half-width, so the 8-degree full-cube arrival test fires while the crosshair
        // is still more than twice the block's own width away from it — the endpoint
        // latch drops, a fresh pass is picked, and the head glides off a block it
        // never touched.
        double half = SubCubeAimPolicy.halfAngleDeg(SKULL_HALF, 4.0);
        assertTrue(half < FULL_CUBE_ARRIVAL,
            "a skull at reach is narrower than the arrival tolerance — that is the bug");
        assertTrue(SubCubeAimPolicy.arrivalDeg(FULL_CUBE_ARRIVAL, SKULL_HALF, 4.0) < half,
            "the scaled tolerance must land the crosshair INSIDE the outline");
    }

    @Test
    void a_full_cube_at_the_same_range_is_wider_than_the_tolerance() {
        // Why the constant was right for eight years of full-cube mining and only
        // ever wrong for this one class of block.
        assertTrue(SubCubeAimPolicy.halfAngleDeg(CUBE_HALF, 3.0) > FULL_CUBE_ARRIVAL);
    }

    @Test
    void the_tremor_alone_walked_the_crosshair_off_a_skull() {
        // 3.6 degrees of humaniser excursion against 3.58 degrees of half-width: the
        // wobble spans the entire block from a dead-centre aim.
        assertTrue(EXCURSION >= SubCubeAimPolicy.halfAngleDeg(SKULL_HALF, 4.0));
        // Scaled, the excursion fits inside the outline with margin to spare.
        float scale = SubCubeAimPolicy.tremorScale(SKULL_HALF, 4.0, EXCURSION);
        assertTrue(EXCURSION * scale <= SubCubeAimPolicy.halfAngleDeg(SKULL_HALF, 4.0) / 2.0 + 1e-6);
    }

    // ---- the full-cube path must not move ------------------------------------

    @Test
    void a_full_cube_keeps_the_tuned_constants_exactly() {
        for (double d : new double[]{1.0, 2.0, 3.0, 4.5, 6.0}) {
            assertEquals(FULL_CUBE_ARRIVAL,
                SubCubeAimPolicy.arrivalDeg(FULL_CUBE_ARRIVAL, CUBE_HALF, d), 0f,
                "arrival tolerance must be untouched for full cubes at " + d);
            assertEquals(1f, SubCubeAimPolicy.tremorScale(CUBE_HALF, d, EXCURSION), 0f,
                "humaniser amplitude must be untouched for full cubes at " + d);
        }
    }

    // ---- the tombstone: a true observation with a backwards fix ---------------

    @Test
    void a_full_cube_at_the_rim_of_reach_really_is_angularly_a_skull() {
        // The observation is SOUND and stays pinned so nobody has to rediscover it: angular
        // size is atan(halfExtent/dist), so distance shrinks a target exactly as a small
        // outline does. A full cube subtends 6.34 degrees at the 4.5-block reach — narrower
        // than a skull at 2.2 blocks, and narrower than the 8-degree tolerance testing it.
        // Past 0.5/tan(8 deg) = 3.56 blocks, arrival fires while the crosshair is off the
        // block. Measured `xtgt` rises ~7x across exactly that crossover.
        assertTrue(SubCubeAimPolicy.halfAngleDeg(CUBE_HALF, 4.5) < FULL_CUBE_ARRIVAL);
        assertTrue(SubCubeAimPolicy.halfAngleDeg(CUBE_HALF, 3.0) > FULL_CUBE_ARRIVAL);
    }

    @Test
    void but_clamping_arrival_to_it_was_tried_and_made_things_worse() {
        // 2026-08-07, 1267 windows on one mine and one config. Clamping the tolerance to
        // the block's own half-width moved the far band the WRONG way: off 17.5 -> 18.0
        // degrees, glide 11.8 -> 12.4 ticks/window, xtgt 3.87 -> 4.12/s, BPS 14.98 -> 13.91.
        //
        // Arrival decides a pass is SPENT, so tightening it makes the sweep commit harder
        // to the far endpoint — hold longer, glide further, cross more emptiness. The right
        // response to "this endpoint is angularly too small to hold the crosshair on" is
        // not to try harder to arrive at it; it is not to pick it. Any retry belongs in
        // endpoint SELECTION. This test pins the revert, not the tuning.
        assertEquals(FULL_CUBE_ARRIVAL,
            SubCubeAimPolicy.arrivalDeg(FULL_CUBE_ARRIVAL, CUBE_HALF, 4.5), 0f,
            "the arrival clamp for full cubes is reverted — see SubCubeAimPolicy");
    }

    @Test
    void subCube_is_the_single_gate_and_it_answers_by_the_outline() {
        assertFalse(SubCubeAimPolicy.subCube(CUBE_HALF));   // stone, ore, dirt
        assertTrue(SubCubeAimPolicy.subCube(SKULL_HALF));   // skull, head
        assertTrue(SubCubeAimPolicy.subCube(0.25));         // bottom slab: half-height
        assertTrue(SubCubeAimPolicy.subCube(0.0625));       // a lever, a button
    }

    // ---- the scaling is monotone and bounded ---------------------------------

    @Test
    void closer_is_looser_because_the_block_is_angularly_bigger() {
        double near = SubCubeAimPolicy.arrivalDeg(FULL_CUBE_ARRIVAL, SKULL_HALF, 1.5);
        double far = SubCubeAimPolicy.arrivalDeg(FULL_CUBE_ARRIVAL, SKULL_HALF, 4.5);
        assertTrue(near > far, "a target that fills more of the screen needs less precision");
        assertTrue(near <= FULL_CUBE_ARRIVAL, "never looser than the full-cube constant");
    }

    @Test
    void a_small_target_pressed_against_the_face_keeps_the_full_humaniser() {
        // At half a block the skull subtends 26.6 degrees — the tremor cannot leave it,
        // so there is nothing to suppress and the head stays as human as ever.
        assertEquals(1f, SubCubeAimPolicy.tremorScale(SKULL_HALF, 0.5, EXCURSION), 0f);
    }

    @Test
    void the_arrival_tolerance_never_collapses_to_zero() {
        // A lever at maximum reach subtends a fraction of a degree; a tolerance that
        // small would be decided by float rounding, not by aim.
        assertTrue(SubCubeAimPolicy.arrivalDeg(FULL_CUBE_ARRIVAL, 0.0625, 6.0)
            >= SubCubeAimPolicy.MIN_ARRIVAL_DEG);
    }

    @Test
    void a_zero_distance_target_is_all_around_the_eye() {
        assertEquals(90.0, SubCubeAimPolicy.halfAngleDeg(SKULL_HALF, 0.0), 1e-9);
    }
}
