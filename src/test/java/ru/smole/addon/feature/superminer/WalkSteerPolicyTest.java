package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WalkSteerPolicyTest {

    // --- the eight octants ---

    @Test
    void dead_ahead_is_plain_forward_with_sprint_and_no_strafe() {
        assertEquals(new WalkSteerPolicy.Steer(true, false, 0, true), WalkSteerPolicy.steer(0f));
    }

    @Test
    void a_small_error_still_holds_forward_without_strafing() {
        // Inside the first octant the diagonal would push the body further off
        // course than the error itself, so W alone is the closest travel vector.
        assertEquals(new WalkSteerPolicy.Steer(true, false, 0, true), WalkSteerPolicy.steer(11f));
    }

    @Test
    void a_forty_five_degree_error_to_the_right_holds_forward_and_presses_d() {
        // The exact WD diagonal: positive yaw error means the target is to the
        // player's right, and W+D travels straight at it.
        assertEquals(new WalkSteerPolicy.Steer(true, false, 1, true), WalkSteerPolicy.steer(45f));
    }

    @Test
    void a_forty_five_degree_error_to_the_left_holds_forward_and_presses_a() {
        assertEquals(new WalkSteerPolicy.Steer(true, false, -1, true), WalkSteerPolicy.steer(-45f));
    }

    @Test
    void a_ninety_degree_error_is_a_pure_strafe_with_neither_forward_nor_back() {
        // The whole point of the policy: a target square to the side is not
        // "unreachable until the head turns", it is the D key.
        WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(90f);
        assertEquals(new WalkSteerPolicy.Steer(false, false, 1, false), s);
    }

    @Test
    void a_ninety_degree_error_refuses_sprint() {
        // Vanilla canStartSprinting requires hasForwardMovement(); asking to
        // sprint here would be a request the client cannot honour.
        assertFalse(WalkSteerPolicy.steer(90f).sprintOk());
    }

    @Test
    void a_hundred_and_thirty_five_degree_error_walks_back_while_strafing() {
        assertEquals(new WalkSteerPolicy.Steer(false, true, 1, false), WalkSteerPolicy.steer(135f));
    }

    @Test
    void a_half_turn_is_pure_back_with_no_strafe() {
        // The reported case. Instead of standing still for ~0.59 s waiting on the
        // head, the body leaves immediately on S.
        assertEquals(new WalkSteerPolicy.Steer(false, true, 0, false), WalkSteerPolicy.steer(180f));
    }

    // --- boundaries: every edge belongs to the LOWER band ---

    @Test
    void the_first_octant_boundary_belongs_to_plain_forward() {
        assertEquals(0, WalkSteerPolicy.steer(WalkSteerPolicy.OCTANT_HALF_DEG).strafe());
    }

    @Test
    void just_past_the_first_octant_starts_strafing() {
        assertEquals(1, WalkSteerPolicy.steer(WalkSteerPolicy.OCTANT_HALF_DEG + 0.1f).strafe());
    }

    @Test
    void the_forward_limit_belongs_to_the_forward_diagonal() {
        assertEquals(new WalkSteerPolicy.Steer(true, false, 1, true),
            WalkSteerPolicy.steer(WalkSteerPolicy.FORWARD_LIMIT_DEG));
    }

    @Test
    void just_past_the_forward_limit_drops_forward_and_sprint() {
        WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(WalkSteerPolicy.FORWARD_LIMIT_DEG + 0.1f);
        assertEquals(new WalkSteerPolicy.Steer(false, false, 1, false), s);
    }

    @Test
    void the_strafe_band_boundary_belongs_to_the_pure_strafe() {
        assertEquals(new WalkSteerPolicy.Steer(false, false, 1, false),
            WalkSteerPolicy.steer(112.5f));
    }

    @Test
    void just_past_the_strafe_band_starts_walking_backward() {
        assertTrue(WalkSteerPolicy.steer(112.6f).back());
    }

    @Test
    void the_back_diagonal_boundary_still_strafes() {
        assertEquals(new WalkSteerPolicy.Steer(false, true, 1, false),
            WalkSteerPolicy.steer(157.5f));
    }

    @Test
    void just_past_the_back_diagonal_drops_the_strafe() {
        assertEquals(new WalkSteerPolicy.Steer(false, true, 0, false),
            WalkSteerPolicy.steer(157.6f));
    }

    // --- sign, wrapping, degenerate inputs ---

    @Test
    void negative_errors_mirror_the_strafe_side() {
        assertEquals(-WalkSteerPolicy.steer(90f).strafe(), WalkSteerPolicy.steer(-90f).strafe());
    }

    @Test
    void negative_back_diagonals_mirror_too() {
        assertEquals(new WalkSteerPolicy.Steer(false, true, -1, false),
            WalkSteerPolicy.steer(-135f));
    }

    @Test
    void exactly_zero_error_yields_no_strafe() {
        // The sign helper is (e > 0 ? +1 : -1), so a zero error must be caught by
        // the straight-ahead band rather than leaking a phantom A press.
        assertEquals(0, WalkSteerPolicy.steer(0f).strafe());
    }

    @Test
    void a_full_turn_plus_a_diagonal_behaves_like_the_diagonal() {
        assertEquals(WalkSteerPolicy.steer(10f), WalkSteerPolicy.steer(370f));
    }

    @Test
    void a_negative_unwrapped_error_behaves_like_its_wrapped_equivalent() {
        assertEquals(WalkSteerPolicy.steer(10f), WalkSteerPolicy.steer(-350f));
    }

    @Test
    void one_and_a_half_turns_behaves_like_a_half_turn() {
        assertEquals(WalkSteerPolicy.steer(180f), WalkSteerPolicy.steer(540f));
    }

    @Test
    void many_turns_of_accumulated_yaw_still_wrap() {
        // Absolute yaws in this module are deliberately unwrapped (see the
        // continuity invariant in SweepAimController), so the difference handed
        // in can be arbitrarily large.
        assertEquals(WalkSteerPolicy.steer(45f), WalkSteerPolicy.steer(3645f));
    }

    @Test
    void a_nan_error_stands_still_rather_than_running_away() {
        // Every band test is false for NaN, so the fall-through used to be the pure-back
        // band: the body sprinting away from a target whose bearing we could not compute.
        WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(Float.NaN);
        assertFalse(s.forward());
        assertFalse(s.back());
        assertEquals(0, s.strafe());
        assertFalse(s.sprintOk());
    }

    @Test
    void an_infinite_error_also_stands_still() {
        for (float bad : new float[] {Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(bad);
            assertFalse(s.forward(), "forward on " + bad);
            assertFalse(s.back(), "back on " + bad);
            assertEquals(0, s.strafe());
        }
    }

    @Test
    void a_nan_error_never_throws_and_asks_for_no_strafe() {
        WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(Float.NaN);
        assertEquals(0, s.strafe());
    }

    @Test
    void a_nan_error_never_sprints() {
        assertFalse(WalkSteerPolicy.steer(Float.NaN).sprintOk());
    }

    // --- invariants ---

    @Test
    void sprint_is_offered_exactly_when_forward_is_held() {
        for (float e = -180f; e <= 180f; e += 0.5f) {
            WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(e);
            assertEquals(s.forward(), s.sprintOk(), "error " + e);
        }
    }

    @Test
    void forward_and_back_are_never_held_together() {
        for (float e = -180f; e <= 180f; e += 0.5f) {
            WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(e);
            assertFalse(s.forward() && s.back(), "error " + e);
        }
    }

    @Test
    void the_key_pattern_converges_to_plain_forward_as_the_head_catches_up() {
        // The sequence a real key trace shows while the view swings around: S,
        // then a strafe, then W plus strafe, then plain W — no tick of standing
        // still anywhere in it.
        assertTrue(WalkSteerPolicy.steer(170f).back());
        assertEquals(1, WalkSteerPolicy.steer(100f).strafe());
        assertTrue(WalkSteerPolicy.steer(50f).forward());
        assertEquals(new WalkSteerPolicy.Steer(true, false, 0, true), WalkSteerPolicy.steer(5f));
    }

    // --- bearingOf ---

    @Test
    void bearingOf_returns_the_yaw_that_faces_positive_z() {
        // Minecraft yaw 0 looks down +Z.
        assertEquals(0f, WalkSteerPolicy.bearingOf(0d, 1d), 1e-3f);
    }

    @Test
    void bearingOf_returns_the_yaw_that_faces_positive_x() {
        // Yaw -90 looks down +X: direction is (-sin yaw, cos yaw).
        assertEquals(-90f, WalkSteerPolicy.bearingOf(1d, 0d), 1e-3f);
    }

    @Test
    void bearingOf_returns_the_yaw_that_faces_negative_x() {
        assertEquals(90f, WalkSteerPolicy.bearingOf(-1d, 0d), 1e-3f);
    }

    @Test
    void bearingOf_round_trips_a_known_yaw_through_steer() {
        // Build the direction vector for yaw 135, ask for its bearing, subtract
        // the body yaw: a body already facing the target must steer plain W. The
        // raw bearing is -225 here — absolute, unwrapped — and steer() wraps it.
        float yaw = 135f;
        double dx = -Math.sin(Math.toRadians(yaw));
        double dz = Math.cos(Math.toRadians(yaw));

        assertEquals(new WalkSteerPolicy.Steer(true, false, 0, true),
            WalkSteerPolicy.steer(WalkSteerPolicy.bearingOf(dx, dz) - yaw));
    }

    @Test
    void bearingOf_round_trips_every_quarter_turn_through_steer() {
        for (float yaw = -180f; yaw < 180f; yaw += 22.5f) {
            double dx = -Math.sin(Math.toRadians(yaw));
            double dz = Math.cos(Math.toRadians(yaw));
            assertTrue(WalkSteerPolicy.steer(WalkSteerPolicy.bearingOf(dx, dz) - yaw).forward(),
                "yaw " + yaw);
        }
    }

    @Test
    void bearingOf_ignores_the_length_of_the_vector() {
        assertEquals(WalkSteerPolicy.bearingOf(3d, 3d), WalkSteerPolicy.bearingOf(48d, 48d), 1e-3f);
    }

    @Test
    void bearingOf_returns_nan_for_a_zero_vector() {
        // A walk target on top of the player has no bearing; the caller must be
        // able to see that rather than be handed a plausible-looking -90.
        assertTrue(Float.isNaN(WalkSteerPolicy.bearingOf(0d, 0d)));
    }
}
