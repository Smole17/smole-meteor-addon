package ru.smole.addon.feature.superminer.failsafe;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The history exists to answer one question — "could the server be handing me back a
 * rotation of my own?" — so the tests are written as the situations that question
 * comes up in, and every one of them is a false positive the old check produced.
 */
class RotationHistoryTest {

    private static final float TOL = 10f;
    private static final long WINDOW = 1000L;

    /** A sweep across a mass at 500 deg/s, sampled per tick like the real thing: eight
     *  ticks, 25 degrees apart, 0 -> 175. */
    private static RotationHistory sweep() {
        RotationHistory h = new RotationHistory();
        for (int i = 0; i < 8; i++) {
            h.record(25f * i, 30f, 50L * i);
        }
        return h;
    }

    @Test
    void an_empty_history_matches_nothing() {
        assertFalse(new RotationHistory().held(0f, 0f, 1000L, WINDOW, TOL));
    }

    @Test
    void a_rotation_we_just_held_is_an_echo() {
        assertTrue(sweep().held(100f, 30f, 400L, WINDOW, TOL));
    }

    /**
     * The bug this class was written for. The server acknowledges a rotation it
     * received several ticks ago; at 25 deg/tick that is 100+ degrees from the live
     * head, which the plain threshold check reports as "somebody turned my head 100
     * degrees" — and with a Pause reaction, a 30 second stop per setback.
     */
    @Test
    void a_setback_carrying_a_stale_rotation_is_not_an_intervention() {
        RotationHistory h = sweep();                 // head is now at 175
        float staleByFiveTicks = 50f;
        assertTrue(Math.abs(175f - staleByFiveTicks) > 10 * TOL, "must be far from the live head");
        assertTrue(h.held(staleByFiveTicks, 30f, 400L, WINDOW, TOL));
    }

    /**
     * Samples are 25 degrees apart but the tolerance is 10, so matching sample points
     * alone would leave a hole in the middle of every gap — and the server may well
     * have received a rotation from inside one, since our per-tick sample and the
     * movement packet are not the same instant.
     */
    @Test
    void an_angle_between_two_samples_is_still_on_our_path() {
        assertTrue(sweep().held(112f, 30f, 400L, WINDOW, TOL),
            "12 degrees past a sample, 13 short of the next");
    }

    @Test
    void an_angle_we_never_swept_through_is_an_intervention() {
        assertFalse(sweep().held(-90f, 30f, 400L, WINDOW, TOL));   // the sweep covered 0..175
    }

    /** Staff look you at the floor. Same yaw, pitch nowhere near ours. */
    @Test
    void the_same_yaw_at_a_different_pitch_is_an_intervention() {
        assertFalse(sweep().held(100f, 89f, 400L, WINDOW, TOL));
    }

    /**
     * The honest limit of the whole idea, pinned so nobody has to rediscover it: yaw
     * alone stops discriminating once the window covers a full turn, because then
     * every direction is one we held. At the 500 deg/s sweep speed that takes about
     * 720 ms, which the default 1000 ms window allows.
     *
     * <p>What still separates a staff rotation from an echo in that case is the
     * PITCH — both axes have to match the same segment, and a mining head lives in a
     * narrow pitch band while a staff check does not. The test below is the reason
     * the pitch axis is not optional, and the reason the window is a setting.
     */
    @Test
    void a_sweep_past_a_full_turn_only_discriminates_on_pitch() {
        RotationHistory h = new RotationHistory();
        for (int i = 0; i < 16; i++) h.record(25f * i, 30f, 50L * i);   // 0 -> 375

        assertTrue(h.held(-90f, 30f, 800L, WINDOW, TOL), "-90 is 270, and we swept through 270");
        assertFalse(h.held(-90f, 85f, 800L, WINDOW, TOL), "but never at that pitch");
    }

    @Test
    void samples_older_than_the_window_do_not_count() {
        RotationHistory h = new RotationHistory();
        h.record(0f, 0f, 0L);
        assertTrue(h.held(0f, 0f, 900L, WINDOW, TOL));
        assertFalse(h.held(0f, 0f, 1100L, WINDOW, TOL));
    }

    /** The setting's off position: nothing is ever an echo. */
    @Test
    void a_zero_window_disables_the_test() {
        assertFalse(sweep().held(100f, 30f, 400L, 0L, TOL));
    }

    /**
     * Vanilla never reduces yaw mod 360, so a long session's head sits at 3000+ while
     * a server packet reports the same direction as -120. They are the same angle and
     * must match, or the failsafe fires on its own accumulated yaw.
     */
    @Test
    void an_accumulated_yaw_matches_the_wrapped_angle_the_server_sends() {
        RotationHistory h = new RotationHistory();
        h.record(3000f, 20f, 0L);
        assertTrue(h.held(3000f - 8 * 360f, 20f, 100L, WINDOW, TOL));
    }

    @Test
    void the_seam_is_not_a_gap() {
        RotationHistory h = new RotationHistory();
        h.record(179f, 0f, 0L);
        h.record(-176f, 0f, 50L);          // five degrees on, across the seam
        assertTrue(h.held(-179f, 0f, 100L, WINDOW, TOL), "182 in continuous terms — between the two");
    }

    @Test
    void the_buffer_wraps_without_losing_the_recent_past() {
        RotationHistory h = new RotationHistory();
        for (int i = 0; i < RotationHistory.CAPACITY * 3; i++) h.record(i, 0f, i * 50L);
        long now = RotationHistory.CAPACITY * 3 * 50L;
        assertTrue(h.held(RotationHistory.CAPACITY * 3 - 1, 0f, now, WINDOW, TOL));
        assertFalse(h.held(0f, 0f, now, WINDOW, TOL), "the very first sample is long out of the window");
    }

    @Test
    void a_reset_forgets_everything() {
        RotationHistory h = sweep();
        h.reset();
        assertFalse(h.held(100f, 30f, 400L, WINDOW, TOL));
    }

    @Test
    void a_non_finite_query_is_never_an_echo() {
        RotationHistory h = sweep();
        assertFalse(h.held(Float.NaN, 30f, 400L, WINDOW, TOL));
        assertFalse(h.held(100f, Float.POSITIVE_INFINITY, 400L, WINDOW, TOL));
    }

    @Test
    void a_non_finite_sample_is_never_recorded() {
        RotationHistory h = new RotationHistory();
        h.record(Float.NaN, 0f, 0L);
        h.record(0f, Float.NaN, 0L);
        assertFalse(h.held(0f, 0f, 10L, WINDOW, TOL));
    }
}
