package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalkGazePolicyTest {

    // A destination well outside mining range, so only the drift bands decide.
    private static final double FAR = 12.0;
    private static final double RANGE = 4.5;

    // --- the hold itself ---

    @Test
    void the_first_tick_of_an_approach_always_aims() {
        // Nothing is held yet, so there is nothing to hold onto: this is the one
        // aim the whole walk gets.
        assertTrue(WalkGazePolicy.shouldReAim(false, 0f, 0f, 90f, 10f, FAR, RANGE));
    }

    @Test
    void a_held_heading_with_no_drift_does_not_re_aim() {
        assertFalse(WalkGazePolicy.shouldReAim(true, 90f, 10f, 90f, 10f, FAR, RANGE));
    }

    @Test
    void a_jump_mid_walk_does_not_re_aim_because_the_eye_height_is_latched() {
        // The reported defect: with a live eye height the hop swings the desired
        // pitch down ~17 degrees and back, and the servo counter-rotated the head so
        // the crosshair never moved. The caller latches the eye at aim time, so the
        // desired pitch simply does not move during the arc — and the policy holds,
        // letting the view rise and fall with the body like a human's does.
        assertFalse(WalkGazePolicy.shouldReAim(true, 90f, 10f, 90f, 10f, 8.0, RANGE));
    }

    // --- yaw band, exclusive ---

    @Test
    void yaw_drift_past_the_band_re_aims() {
        assertTrue(WalkGazePolicy.shouldReAim(true, 0f, 0f, 12.5f, 0f, FAR, RANGE));
    }

    @Test
    void yaw_drift_exactly_at_the_band_still_holds() {
        assertFalse(WalkGazePolicy.shouldReAim(true, 0f, 0f, WalkGazePolicy.DRIFT_DEG, 0f, FAR, RANGE));
    }

    @Test
    void yaw_drift_is_symmetric_about_the_held_heading() {
        // Drifting left is drifting: the band is on the magnitude, not the sign.
        assertTrue(WalkGazePolicy.shouldReAim(true, 0f, 0f, -12.5f, 0f, FAR, RANGE));
    }

    @Test
    void yaw_drift_just_inside_the_band_holds() {
        assertFalse(WalkGazePolicy.shouldReAim(true, 90f, 0f, 101f, 0f, FAR, RANGE));
    }

    // --- pitch band, exclusive ---

    @Test
    void pitch_drift_past_the_band_re_aims() {
        assertTrue(WalkGazePolicy.shouldReAim(true, 0f, 5f, 0f, 20.5f, FAR, RANGE));
    }

    @Test
    void pitch_drift_exactly_at_the_band_still_holds() {
        assertFalse(WalkGazePolicy.shouldReAim(true, 0f, 5f, 0f,
                5f + WalkGazePolicy.PITCH_DRIFT_DEG, FAR, RANGE));
    }

    @Test
    void pitch_gets_a_wider_band_than_yaw() {
        // A drift that trips yaw must not trip pitch: pitch changes far more slowly
        // on approach, so the narrower yaw band would correct for nothing.
        assertFalse(WalkGazePolicy.shouldReAim(true, 0f, 0f, 0f, WalkGazePolicy.DRIFT_DEG + 1f, FAR, RANGE));
        assertTrue(WalkGazePolicy.PITCH_DRIFT_DEG > WalkGazePolicy.DRIFT_DEG);
    }

    @Test
    void pitch_drift_is_symmetric_about_the_held_pitch() {
        assertTrue(WalkGazePolicy.shouldReAim(true, 0f, 5f, 0f, -10.5f, FAR, RANGE));
    }

    // --- arrival ---

    @Test
    void arriving_inside_mining_range_re_aims_even_when_nothing_drifted() {
        // A break is imminent, and the break gate needs the crosshair on the block:
        // precision finally buys something, so the hold is released.
        assertTrue(WalkGazePolicy.shouldReAim(true, 90f, 10f, 90f, 10f, 2.0, RANGE));
    }

    @Test
    void the_mining_range_boundary_is_inclusive() {
        assertTrue(WalkGazePolicy.shouldReAim(true, 90f, 10f, 90f, 10f, RANGE, RANGE));
    }

    @Test
    void just_outside_mining_range_still_holds() {
        assertFalse(WalkGazePolicy.shouldReAim(true, 90f, 10f, 90f, 10f, RANGE + 0.01, RANGE));
    }

    @Test
    void standing_on_the_destination_with_a_zero_range_still_re_aims() {
        // Degenerate but reachable: range set to 0 and the walk already finished.
        assertTrue(WalkGazePolicy.shouldReAim(true, 90f, 10f, 90f, 10f, 0.0, 0.0));
    }

    @Test
    void a_zero_mining_range_does_not_disable_the_drift_bands() {
        assertTrue(WalkGazePolicy.shouldReAim(true, 0f, 0f, 40f, 0f, FAR, 0.0));
    }

    // --- the yaw seam ---

    @Test
    void drift_is_measured_the_short_way_round_the_yaw_seam() {
        // 179 -> -179 is 2 degrees of drift, not 358. Measuring it the long way
        // would re-aim on every seam crossing and produce a visible twitch.
        assertFalse(WalkGazePolicy.shouldReAim(true, 179f, 0f, -179f, 0f, FAR, RANGE));
    }

    @Test
    void real_drift_across_the_yaw_seam_still_re_aims() {
        // 175 -> -170 is 15 degrees the short way: past the band, so correct it.
        assertTrue(WalkGazePolicy.shouldReAim(true, 175f, 0f, -170f, 0f, FAR, RANGE));
    }

    @Test
    void a_large_unwrapped_desired_yaw_is_compared_correctly_against_the_held_one() {
        // Vanilla lets yaw accumulate without bound, so a head two turns in can hand
        // us 710 for what is the same heading as 350: zero drift, keep holding.
        assertFalse(WalkGazePolicy.shouldReAim(true, 350f, 0f, 710f, 0f, FAR, RANGE));
    }

    @Test
    void a_large_unwrapped_desired_yaw_that_really_drifted_re_aims() {
        // Same accumulated head, but 730 is 20 degrees off 350.
        assertTrue(WalkGazePolicy.shouldReAim(true, 350f, 0f, 730f, 0f, FAR, RANGE));
    }

    // --- degenerate holds ---

    @Test
    void a_non_finite_held_yaw_forces_a_re_aim() {
        // Every drift comparison against NaN is false, so a corrupt hold would
        // otherwise freeze the head at a garbage angle for the whole approach.
        assertTrue(WalkGazePolicy.shouldReAim(true, Float.NaN, 10f, 90f, 10f, FAR, RANGE));
    }

    @Test
    void an_infinite_held_yaw_forces_a_re_aim() {
        assertTrue(WalkGazePolicy.shouldReAim(true, Float.POSITIVE_INFINITY, 10f, 90f, 10f, FAR, RANGE));
    }

    @Test
    void a_non_finite_held_pitch_forces_a_re_aim() {
        assertTrue(WalkGazePolicy.shouldReAim(true, 90f, Float.NaN, 90f, 10f, FAR, RANGE));
    }

    @Test
    void a_non_finite_desired_angle_does_not_disturb_the_hold() {
        // Documented degenerate: an unresolvable bearing is not a reason to fling
        // the head somewhere, and the caller clamps aims through AimSafety anyway.
        assertFalse(WalkGazePolicy.shouldReAim(true, 90f, 10f, Float.NaN, Float.NaN, FAR, RANGE));
    }
}
