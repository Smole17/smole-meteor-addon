package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The guard on the final write to the player's head. */
class AimSafetyTest {

    @Test
    void a_clamp_does_not_stop_nan_which_is_why_this_class_exists() {
        // Mirrors MathHelper.clamp: min(max(v, lo), hi). Both propagate NaN, so the
        // pitch clamp that was already in applyRotationFrame let a degenerate angle
        // through to the packet.
        float clamped = Math.min(Math.max(Float.NaN, -90f), 90f);
        assertTrue(Float.isNaN(clamped), "sanity: the vanilla-style clamp propagates NaN");
    }

    @Test
    void non_finite_angles_are_not_writable() {
        assertFalse(AimSafety.isWritable(Float.NaN, 0f));
        assertFalse(AimSafety.isWritable(0f, Float.NaN));
        assertFalse(AimSafety.isWritable(Float.POSITIVE_INFINITY, 0f));
        assertFalse(AimSafety.isWritable(0f, Float.NEGATIVE_INFINITY));
        assertTrue(AimSafety.isWritable(725f, -90f), "an accumulated yaw is perfectly writable");
    }

    @Test
    void sanitize_pitch_clamps_to_the_legal_range() {
        assertEquals(90f, AimSafety.sanitizePitch(140f, 0f), 1e-4);
        assertEquals(-90f, AimSafety.sanitizePitch(-140f, 0f), 1e-4);
        assertEquals(42f, AimSafety.sanitizePitch(42f, 0f), 1e-4);
        // The boundary is legal: Grim's BadPacketsD flags strictly outside it.
        assertEquals(90f, AimSafety.sanitizePitch(90f, 0f), 1e-4);
    }

    @Test
    void sanitize_pitch_substitutes_the_fallback_for_a_non_finite_input() {
        assertEquals(30f, AimSafety.sanitizePitch(Float.NaN, 30f), 1e-4);
        assertEquals(90f, AimSafety.sanitizePitch(Float.NaN, 200f), 1e-4, "the fallback is clamped too");
        assertEquals(0f, AimSafety.sanitizePitch(Float.NaN, Float.NaN), 1e-4, "and a bad fallback yields 0");
    }

    @Test
    void restore_is_allowed_while_the_head_is_still_where_we_left_it() {
        assertTrue(AimSafety.restorable(100f, 20f, 100f, 20f, AimSafety.RESTORE_MAX_DEG));
        assertTrue(AimSafety.restorable(100f, 20f, 103f, 22f, AimSafety.RESTORE_MAX_DEG));
    }

    @Test
    void restore_is_refused_once_the_player_has_taken_the_mouse_back() {
        // The bug: we stop driving (IDLE / rotate off / a screen opens), the player
        // looks somewhere else, and deactivate assigns the stale mining angle — the
        // whole difference in a single packet.
        assertFalse(AimSafety.restorable(0f, 0f, 120f, 40f, AimSafety.RESTORE_MAX_DEG));
    }

    @Test
    void restore_measures_the_yaw_the_short_way_round_so_the_seam_is_not_a_false_refusal() {
        // 179 and -179 are 2 degrees apart, not 358.
        assertTrue(AimSafety.restorable(179f, 0f, -179f, 0f, AimSafety.RESTORE_MAX_DEG));
        // ...and an accumulated yaw is the same heading as its wrapped twin.
        assertTrue(AimSafety.restorable(725f, 0f, 5f, 0f, AimSafety.RESTORE_MAX_DEG));
    }

    @Test
    void restore_is_refused_for_non_finite_angles() {
        assertFalse(AimSafety.restorable(Float.NaN, 0f, 0f, 0f, AimSafety.RESTORE_MAX_DEG));
        assertFalse(AimSafety.restorable(0f, 0f, Float.NaN, 0f, AimSafety.RESTORE_MAX_DEG));
    }
}
