package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SweepRetargetPolicyTest {

    @Test
    void a_stroke_across_the_mass_is_not_a_retarget() {
        // The sweep's own working stroke is a few degrees from one block on a face to the
        // next. Easing THAT is what would cost the mode its throughput, so it keeps the
        // constant rate it was tuned at.
        assertFalse(SweepRetargetPolicy.retargets(2));
        assertFalse(SweepRetargetPolicy.retargets(20));
        assertFalse(SweepRetargetPolicy.retargets(SweepRetargetPolicy.MIN_STROKE_DEG - 0.01));
    }

    @Test
    void a_jump_to_a_block_across_the_field_is_a_retarget() {
        // 40-125 degrees is what the 2026-08-23 session measured between consecutive targets
        // once the field went sparse — `aim off109`, `off116`, `off125`.
        assertTrue(SweepRetargetPolicy.retargets(SweepRetargetPolicy.MIN_STROKE_DEG));
        assertTrue(SweepRetargetPolicy.retargets(109));
    }

    @Test
    void the_duration_is_the_length_a_peak_limited_bell_costs() {
        // A half-sine bell whose PEAK is the cruise speed delivers 2/pi of the distance a
        // constant-rate stroke would, so it takes pi/2 as long. 90 degrees at 320 deg/s is
        // 281 ms flat out; the bell is 442.
        double flatMs = 90.0 / 320.0 * 1000.0;
        assertEquals(281L, Math.round(flatMs), "the constant-rate stroke this replaces");
        assertEquals(Math.round(flatMs * SweepRetargetPolicy.PEAK_FACTOR),
            SweepRetargetPolicy.durationMs(90, 320, 0));
    }

    @Test
    void variation_stretches_and_shrinks_the_same_stroke() {
        // The module's whole premise is movement without a pattern, so the same geometry
        // twice must not take the same time twice.
        long slow = SweepRetargetPolicy.durationMs(90, 320, 0.15);
        long fast = SweepRetargetPolicy.durationMs(90, 320, -0.15);
        long flat = SweepRetargetPolicy.durationMs(90, 320, 0);
        assertTrue(slow > flat, "positive variation must lengthen the stroke");
        assertTrue(fast < flat, "negative variation must shorten it");
    }

    @Test
    void no_stroke_is_shorter_than_a_hand_or_longer_than_patience() {
        assertEquals(SweepRetargetPolicy.MIN_DURATION_MS,
            SweepRetargetPolicy.durationMs(35, 4000, 0));
        assertEquals(SweepRetargetPolicy.MAX_DURATION_MS,
            SweepRetargetPolicy.durationMs(180, 60, 0));
    }

    @Test
    void a_degenerate_stroke_gets_the_floor_rather_than_a_divide_by_zero() {
        assertEquals(SweepRetargetPolicy.MIN_DURATION_MS,
            SweepRetargetPolicy.durationMs(0, 320, 0));
        assertEquals(SweepRetargetPolicy.MIN_DURATION_MS,
            SweepRetargetPolicy.durationMs(90, 0, 0));
        assertEquals(SweepRetargetPolicy.MIN_DURATION_MS,
            SweepRetargetPolicy.durationMs(Double.NaN, 320, 0));
    }

    @Test
    void the_speed_profile_is_a_bell_that_peaks_in_the_middle() {
        float start = SweepRetargetPolicy.speedDegPerSec(0f, 320);
        float quarter = SweepRetargetPolicy.speedDegPerSec(0.25f, 320);
        float middle = SweepRetargetPolicy.speedDegPerSec(0.5f, 320);
        float end = SweepRetargetPolicy.speedDegPerSec(1f, 320);
        assertTrue(start < quarter, "the head must ease in, not leave at full speed");
        assertTrue(quarter < middle, "the fastest part of a mouse flick is its middle");
        assertTrue(end < middle, "the head must ease out, not stop dead on the block");
        assertEquals(320f, middle, 0.5f, "the peak is the cruise speed and never above it");
    }

    @Test
    void the_profile_never_stalls_the_head_completely() {
        // A bell that is exactly zero at its ends never leaves the origin: the first frame
        // would move nothing, so the second frame would still be at t=0. The floor is what
        // makes the stroke start at all.
        assertTrue(SweepRetargetPolicy.speedDegPerSec(0f, 320) > 0f);
        assertTrue(SweepRetargetPolicy.speedDegPerSec(1f, 320) > 0f);
    }

    @Test
    void the_profile_is_clamped_outside_its_own_window() {
        assertEquals(SweepRetargetPolicy.speedDegPerSec(0f, 320),
            SweepRetargetPolicy.speedDegPerSec(-1f, 320), 1e-4f);
        assertEquals(SweepRetargetPolicy.speedDegPerSec(1f, 320),
            SweepRetargetPolicy.speedDegPerSec(2f, 320), 1e-4f);
    }

    @Test
    void a_stroke_opened_from_rest_starts_at_the_foot_of_the_bell() {
        assertEquals(0f, SweepRetargetPolicy.carryPhase(0f), 1e-5f);
    }

    @Test
    void a_stroke_opened_mid_flight_picks_up_the_speed_the_head_already_had() {
        // The aim can change while a stroke is running — the target gets broken by the
        // crosshair crossing it, or excluded. Opening the new bell at zero would stop the
        // head dead at full speed, which is the same jerk this policy exists to remove, just
        // pointed the other way. So the new stroke opens at the phase whose speed matches.
        float live = 0.5f;
        float carried = SweepRetargetPolicy.carryPhase(live);
        assertEquals(SweepRetargetPolicy.speedDegPerSec(live, 320),
            SweepRetargetPolicy.speedDegPerSec(carried, 320), 0.5f);
    }

    @Test
    void a_stroke_opened_during_an_ease_out_re_enters_on_the_way_up() {
        // Past the peak the bell is falling. Re-entering there would have the new stroke
        // decelerate from the word go and never reach the block. The mirror puts the same
        // speed on the RISING side, so the head carries on accelerating.
        float carried = SweepRetargetPolicy.carryPhase(0.8f);
        assertTrue(carried <= 0.5f, "the carry must land on the rising half");
        assertEquals(SweepRetargetPolicy.speedDegPerSec(0.8f, 320),
            SweepRetargetPolicy.speedDegPerSec(carried, 320), 0.5f);
    }

    @Test
    void opening_part_way_up_the_bell_buys_a_shorter_stroke() {
        // A head already at speed has less bell left to climb, so the same angle costs less
        // time than it would from rest.
        long fromRest = SweepRetargetPolicy.durationMs(90, 320, 0, 0f);
        long fromSpeed = SweepRetargetPolicy.durationMs(90, 320, 0, 0.25f);
        assertTrue(fromSpeed < fromRest,
            "carried " + fromSpeed + "ms vs from rest " + fromRest + "ms");
    }

    @Test
    void opening_exactly_at_the_peak_costs_what_a_whole_bell_costs() {
        // Not an accident worth hiding: a half-sine has the same MEAN over its second half
        // as over the whole of itself, so a stroke that is pure ease-out from the peak
        // averages the same speed as one that climbs and falls. Pinned because it looks like
        // a bug in the arithmetic until you check it.
        assertEquals(SweepRetargetPolicy.durationMs(90, 320, 0, 0f),
            SweepRetargetPolicy.durationMs(90, 320, 0, 0.5f));
    }

    @Test
    void the_three_argument_duration_is_the_from_rest_case() {
        assertEquals(SweepRetargetPolicy.durationMs(90, 320, 0),
            SweepRetargetPolicy.durationMs(90, 320, 0, 0f));
    }

    @Test
    void a_carried_bell_still_delivers_its_whole_stroke() {
        assertBellDelivers(90, 320, 0f);
        assertBellDelivers(90, 320, 0.35f);
        assertBellDelivers(120, 900, 0.5f);
        assertBellDelivers(40, 500, 0.2f);
    }

    private static void assertBellDelivers(double strokeDeg, double cruise, float entryPhase) {
        long durMs = SweepRetargetPolicy.durationMs(strokeDeg, cruise, 0, entryPhase);
        double travelled = 0;
        int steps = 4000;
        for (int i = 0; i < steps; i++) {
            float t = SweepRetargetPolicy.phaseAt((i + 0.5f) / steps, entryPhase);
            travelled += SweepRetargetPolicy.speedDegPerSec(t, cruise) * (durMs / 1000.0 / steps);
        }
        assertTrue(travelled >= strokeDeg * 0.99,
            "entry " + entryPhase + " delivered " + travelled + " of " + strokeDeg);
        assertTrue(travelled <= strokeDeg * 1.15,
            "entry " + entryPhase + " overshot " + travelled + " of " + strokeDeg);
    }

    @Test
    void the_phase_map_runs_from_the_entry_to_the_end_of_the_bell() {
        assertEquals(0.35f, SweepRetargetPolicy.phaseAt(0f, 0.35f), 1e-5f);
        assertEquals(1f, SweepRetargetPolicy.phaseAt(1f, 0.35f), 1e-5f);
        assertEquals(0.675f, SweepRetargetPolicy.phaseAt(0.5f, 0.35f), 1e-5f);
    }

    @Test
    void the_bell_delivers_the_stroke_it_was_built_for() {
        // The contract that matters at the seat: integrate the profile over the duration the
        // policy chose and the head must land on the block, not short of it and not past it.
        double cruise = 320;
        double strokeDeg = 90;
        long durMs = SweepRetargetPolicy.durationMs(strokeDeg, cruise, 0);
        double travelled = 0;
        int steps = 2000;
        for (int i = 0; i < steps; i++) {
            float t = (i + 0.5f) / steps;
            travelled += SweepRetargetPolicy.speedDegPerSec(t, cruise) * (durMs / 1000.0 / steps);
        }
        // The MIN_SHAPE floor adds a sliver on top of the ideal bell; a few percent long is
        // the head arriving, which the constant-rate fallback would have done anyway.
        assertTrue(travelled >= strokeDeg,
            "profile delivered " + travelled + " of " + strokeDeg);
        assertTrue(travelled <= strokeDeg * 1.15,
            "profile overshot: " + travelled + " of " + strokeDeg);
    }
}
