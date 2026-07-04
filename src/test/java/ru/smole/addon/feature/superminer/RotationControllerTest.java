package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.RotationController.Aim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RotationControllerTest {

    /** Drive the follow toward a fixed target at a fixed frame step, collecting
     *  the per-frame yaw deltas until it lands (or the frame budget runs out). */
    private static List<Float> runFollow(RotationController r, float toYaw, long stepMs, long maxMs) {
        List<Float> deltas = new ArrayList<>();
        r.sample(0L, toYaw, 0f); // priming frame: dt=0, no motion
        float prev = r.curYaw();
        for (long t = stepMs; t <= maxMs; t += stepMs) {
            Aim a = r.sample(t, toYaw, 0f);
            deltas.add(SweepAimController.wrapDegrees(a.yaw() - prev));
            prev = a.yaw();
            if (Math.abs(SweepAimController.wrapDegrees(toYaw - a.yaw())) < 1e-3f) break;
        }
        return deltas;
    }

    @Test
    void follow_eases_in_from_a_standstill() {
        RotationController r = new RotationController();
        r.sync(0f, 0f);
        r.follow(200f);
        // Target far enough that the first frames are all in the accel ramp.
        List<Float> d = runFollow(r, 120f, 10L, 3000L);
        assertTrue(d.size() >= 4, "expected several frames of travel");
        assertTrue(d.get(0) > 0f, "starts moving");
        // Strictly accelerating over the first frames: each step larger than the last.
        assertTrue(d.get(1) > d.get(0) && d.get(2) > d.get(1) && d.get(3) > d.get(2),
            "per-frame step grows during ease-in: " + d.subList(0, 4));
        // ...and the very first step is far below the constant-velocity step
        // (200 deg/s * 0.01 s = 2 deg) because speed ramps from zero.
        assertTrue(d.get(0) < 1.0f, "first step " + d.get(0) + " should be well under the cruise step");
    }

    @Test
    void follow_eases_out_and_stops_exactly_on_target() {
        RotationController r = new RotationController();
        r.sync(0f, 0f);
        r.follow(200f);
        List<Float> d = runFollow(r, 90f, 10L, 3000L);
        // Ease-out: the last few frames decelerate toward zero.
        int n = d.size();
        assertTrue(n >= 6, "expected a multi-frame turn");
        assertTrue(d.get(n - 1) < d.get(n - 4),
            "per-frame step shrinks during ease-out: " + d.subList(n - 4, n));
        // Lands exactly and holds without overshoot.
        Aim end = r.sample(4000L, 90f, 0f);
        assertEquals(90f, end.yaw(), 1e-2, "settles on target");
        Aim hold = r.sample(5000L, 90f, 0f);
        assertEquals(90f, hold.yaw(), 1e-2, "holds without overshoot");
    }

    @Test
    void follow_bends_across_180_the_short_way() {
        RotationController r = new RotationController();
        r.sync(170f, 0f);
        r.follow(90f);
        r.sample(0L, -170f, 0f);           // target 20 deg away across the seam
        float prev = r.curYaw();
        for (long t = 100; t <= 1000; t += 100) {
            Aim a = r.sample(t, -170f, 0f);
            float delta = SweepAimController.wrapDegrees(a.yaw() - prev);
            assertTrue(delta >= 0f && delta < 20f, "t " + t + ": stepped " + delta + " (no full-circle snap)");
            prev = a.yaw();
        }
        assertEquals(0f, SweepAimController.wrapDegrees(r.curYaw() + 170f), 1e-2, "lands on the wrapped target");
    }

    @Test
    void follow_moves_yaw_and_pitch_together() {
        RotationController r = new RotationController();
        r.sync(0f, 0f);
        r.follow(200f);
        // Equal yaw/pitch offsets should arrive in lockstep the whole way.
        r.sample(0L, 40f, 40f);
        for (long t = 10; t <= 3000; t += 10) {
            Aim a = r.sample(t, 40f, 40f);
            assertEquals(a.yaw(), a.pitch(), 1e-3, "yaw and pitch stay synchronized");
            if (Math.abs(40f - a.yaw()) < 1e-3f) break;
        }
        assertEquals(40f, r.curPitch(), 1e-2);
    }

    @Test
    void rest_tracks_a_moving_target_exactly() {
        RotationController r = new RotationController();
        r.sync(50f, 0f);
        assertEquals(RotationController.Mode.REST, r.mode());
        Aim a = r.sample(20L, 53f, 1f);
        assertEquals(53f, a.yaw(), 1e-4);
        assertEquals(1f, a.pitch(), 1e-4);
    }

    @Test
    void follow_from_eases_from_the_live_look_not_a_stale_anchor() {
        RotationController r = new RotationController();
        // Anchor parked at yaw 0 (e.g. the heading when mining began). While
        // mining, the real head was swept to 90 without this controller ever
        // sampling — so its internal anchor is stale.
        r.sync(0f, 0f);
        // Starting the walk turn must ease from the live look (90), not snap to
        // the stale 0 for a frame.
        r.followFrom(200f, 90f, 0f);
        Aim first = r.sample(0L, 100f, 0f); // priming frame: dt=0, no motion yet
        assertEquals(90f, first.yaw(), 1e-4,
            "a fresh follow holds the live look, no one-frame flick to the stale anchor");
    }

    @Test
    void follow_from_keeps_its_anchor_while_already_following() {
        RotationController r = new RotationController();
        r.sync(0f, 0f);
        r.followFrom(200f, 0f, 0f);
        r.sample(0L, 90f, 0f);           // prime
        float mid = r.sample(100L, 90f, 0f).yaw();
        assertTrue(mid > 0f && mid < 90f, "mid-turn progress: " + mid);
        // A re-issued walk turn (still following) must ignore the passed look and
        // keep easing forward rather than yanking the anchor backward.
        r.followFrom(200f, -45f, 0f);
        float after = r.sample(110L, 90f, 0f).yaw();
        assertTrue(after >= mid,
            "already-following turn keeps its anchor: " + after + " >= " + mid);
    }

    @Test
    void capped_cruise_floors_a_fast_walk_turn_to_the_cap() {
        // Walk base is fast: rotationSpeed 25 * 20 * WALK_TURN_MULTIPLIER 1.5 = 750.
        // A 240 deg/s cap must slow it so the reorientation eases like mining does.
        assertEquals(240f, RotationController.cappedCruise(750f, 240.0), 1e-4);
    }

    @Test
    void capped_cruise_leaves_a_slow_base_untouched() {
        assertEquals(120f, RotationController.cappedCruise(120f, 240.0), 1e-4);
    }

    @Test
    void capped_cruise_off_when_cap_not_positive() {
        // 0 = no limit = old uncapped walk turn preserved.
        assertEquals(750f, RotationController.cappedCruise(750f, 0.0), 1e-4);
        assertEquals(750f, RotationController.cappedCruise(750f, -5.0), 1e-4);
    }

    @Test
    void follow_peak_speed_never_exceeds_the_cruise_cap() {
        // End to end: a big turn at a capped cruise must never step faster than the
        // cap on any frame (this is what makes the leave-to-walk turn gentle).
        RotationController r = new RotationController();
        r.sync(0f, 0f);
        float cruise = RotationController.cappedCruise(750f, 240.0); // = 240
        r.follow(cruise);
        long stepMs = 10L;
        float maxDegPerFrame = 240f * (stepMs / 1000f); // 2.4 deg/frame ceiling
        List<Float> d = runFollow(r, 170f, stepMs, 4000L);
        for (float step : d) {
            assertTrue(Math.abs(step) <= maxDegPerFrame + 1e-3f,
                "frame step " + step + " exceeds the " + maxDegPerFrame + " deg/frame cap");
        }
    }

    @Test
    void sync_snaps_to_rest_at_the_given_look() {
        RotationController r = new RotationController();
        r.follow(90f);
        r.sample(100L, 90f, 0f);
        r.sync(10f, -5f);
        assertEquals(RotationController.Mode.REST, r.mode());
        assertEquals(10f, r.curYaw(), 1e-4);
        assertEquals(-5f, r.curPitch(), 1e-4);
    }
}
