package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EaseRotationTest {

    @Test
    void starts_at_anchor_and_lands_on_target() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(90f, 30f, 200L, Ease.EASE_OUT_QUAD, 0f));
        r.start(0f, 0f, 1000L);

        EaseRotation.Aim at0 = r.sample(1000L);
        assertEquals(0f, at0.yaw(), 1e-3);
        assertEquals(0f, at0.pitch(), 1e-3);
        assertTrue(r.active());

        EaseRotation.Aim atEnd = r.sample(1200L);
        assertEquals(90f, atEnd.yaw(), 1e-3);
        assertEquals(30f, atEnd.pitch(), 1e-3);
        assertFalse(r.active());
    }

    @Test
    void lands_exactly_for_all_eases_and_both_curve_signs() {
        for (Ease e : Ease.values()) {
            for (float m : new float[]{-2f, 0f, 2f}) {
                EaseRotation r = new EaseRotation();
                r.queue(new EaseRotation.Step(45f, -20f, 100L, e, m));
                r.start(10f, 5f, 0L);
                EaseRotation.Aim end = r.sample(100L);
                assertEquals(45f, end.yaw(), 1e-3, e + " m=" + m + " yaw");
                assertEquals(-20f, end.pitch(), 1e-3, e + " m=" + m + " pitch");
            }
        }
    }

    @Test
    void straight_path_is_monotonic_in_yaw() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(100f, 0f, 1000L, Ease.EASE_OUT_SINE, 0f));
        r.start(0f, 0f, 0L);
        float prev = -1f;
        for (long t = 0; t <= 1000; t += 50) {
            float yaw = r.sample(t).yaw();
            assertTrue(yaw >= prev - 1e-3, "monotonic@" + t + ": " + yaw + " < " + prev);
            prev = yaw;
        }
    }

    @Test
    void takes_shortest_yaw_path_across_wrap() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(-170f, 0f, 100L, Ease.EASE_OUT_QUAD, 0f));
        r.start(170f, 0f, 0L);
        float mid = r.sample(50L).yaw();
        assertTrue(mid > 170f, "should turn +20 the short way, got " + mid);
        float end = r.sample(100L).yaw();
        assertEquals(190f, end, 1e-3); // 170 + 20 == -170 (mod 360)
    }

    @Test
    void second_hop_anchors_at_first_target() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(30f, 0f, 100L, Ease.EASE_OUT_QUAD, 0f));
        r.queue(new EaseRotation.Step(50f, 10f, 100L, Ease.EASE_OUT_QUAD, 0f));
        r.start(0f, 0f, 0L);

        EaseRotation.Aim afterFirst = r.sample(100L);
        assertEquals(30f, afterFirst.yaw(), 1e-3);
        assertTrue(r.active());
        float mid = r.sample(150L).yaw();
        assertTrue(mid > 30f && mid < 50f, "second hop mid " + mid);
        EaseRotation.Aim end = r.sample(200L);
        assertEquals(50f, end.yaw(), 1e-3);
        assertEquals(10f, end.pitch(), 1e-3);
        assertFalse(r.active());
    }

    @Test
    void distance_scaling_buckets() {
        assertEquals((long) (1000 * 0.65), EaseRotation.scaleDurationByDistance(10, 1000));
        assertEquals((long) (1000 * 0.77), EaseRotation.scaleDurationByDistance(30, 1000));
        assertEquals((long) (1000 * 0.90), EaseRotation.scaleDurationByDistance(60, 1000));
        assertEquals(1000L, EaseRotation.scaleDurationByDistance(90, 1000));
        assertEquals((long) (1000 * 1.10), EaseRotation.scaleDurationByDistance(120, 1000));
        assertEquals(1L, EaseRotation.scaleDurationByDistance(50, 0));
    }

    @Test
    void clear_deactivates() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(90f, 0f, 100L, Ease.EASE_OUT_QUAD, 0f));
        r.start(0f, 0f, 0L);
        assertTrue(r.active());
        r.clear();
        assertFalse(r.active());
    }

    @Test
    void cap_disabled_returns_scaled_unchanged() {
        assertEquals(500L, EaseRotation.capDuration(500L, 180.0, 0.0));
        assertEquals(500L, EaseRotation.capDuration(500L, 180.0, -1.0));
    }

    @Test
    void small_turn_is_not_capped() {
        // 20 deg at 240 deg/s needs ~84 ms; scaled 300 ms already exceeds it -> unchanged.
        assertEquals(300L, EaseRotation.capDuration(300L, 20.0, 240.0));
    }

    @Test
    void large_turn_is_floored_to_the_speed_cap() {
        // 180 deg at 240 deg/s -> ceil(180/240*1000) = 750 ms > scaled 450 -> floored.
        long dur = EaseRotation.capDuration(450L, 180.0, 240.0);
        assertEquals(750L, dur);
        assertTrue(dur >= 450L);
    }

    @Test
    void cap_duration_is_monotonic_in_angle() {
        long small = EaseRotation.capDuration(1L, 45.0, 120.0);
        long large = EaseRotation.capDuration(1L, 170.0, 120.0);
        assertTrue(large >= small, "larger angle -> >= duration: " + large + " vs " + small);
    }

    @Test
    void build_hop_uses_rest_start_ease_and_respects_speed_cap() {
        // Small adjacent turn (the common mining case that used to lurch).
        EaseRotation.Step near = EaseRotation.buildHop(0f, 0f, 15f, 4f, 250L, 240.0, 1f);
        assertEquals(Ease.EASE_IN_OUT_SINE, near.ease());
        assertEquals(15f, near.targetYaw(), 1e-3);
        assertEquals(4f, near.targetPitch(), 1e-3);

        // A 90-degree turn must be floored so the AVERAGE speed stays <= the cap.
        EaseRotation.Step big = EaseRotation.buildHop(0f, 0f, 90f, 0f, 250L, 240.0, 1f);
        assertEquals(Ease.EASE_IN_OUT_SINE, big.ease());
        double avgSpeed = 90.0 / (big.durationMs() / 1000.0);
        assertTrue(avgSpeed <= 240.0 + 1e-6, "avg speed " + avgSpeed + " exceeds cap");
    }

    /** The fix: a rest-start hop opens far gentler than a front-loaded ease-out,
     *  which commands near-peak speed on frame one (the "jerky snap"). */
    @Test
    void rest_start_hop_opens_far_gentler_than_front_loaded() {
        float restOpen = openingFrameYaw(Ease.EASE_IN_OUT_SINE);
        float frontOpen = openingFrameYaw(Ease.EASE_OUT_QUAD);
        assertTrue(frontOpen > 5f * restOpen,
            "front-loaded opening " + frontOpen + " should dwarf rest-start opening " + restOpen);

        // And the rest-start opening is a small fraction of the average step, i.e.
        // it accelerates from rest rather than starting at speed.
        float avgPerFrame = 90f / (375f / 16f);
        assertTrue(restOpen < 0.3f * avgPerFrame,
            "rest-start opening " + restOpen + " not gentle vs avg " + avgPerFrame);
    }

    /** buildSnap uses a FIXED duration regardless of angle — it must not be
     *  floored by an angular-speed cap the way buildHop is, so a wide-ish snap
     *  still lands in ~1 tick. */
    @Test
    void buildSnap_fixedDuration_notFlooredByTurnSpeed() {
        EaseRotation.Step small = EaseRotation.buildSnap(3f, 88f, 40L);
        EaseRotation.Step wide = EaseRotation.buildSnap(30f, 0f, 40L);
        assertEquals(40L, small.durationMs());
        assertEquals(40L, wide.durationMs(), "wide snap must keep the fixed 40ms, not stretch to the turn cap");
        assertEquals(Ease.EASE_IN_OUT_SINE, wide.ease());
        assertEquals(0f, wide.curveMult(), "snap is straight — no bow");
    }

    @Test
    void buildSnap_clampsDurationToAtLeastOne() {
        assertEquals(1L, EaseRotation.buildSnap(5f, 5f, 0L).durationMs());
    }

    /** For contrast: buildHop DOES floor a 30-degree turn to the speed cap, so it
     *  is much slower than the snap — the reason the snap exists. */
    @Test
    void buildHop_flooredByTurnSpeed_slowerThanSnap() {
        EaseRotation.Step hop = EaseRotation.buildHop(0f, 0f, 30f, 0f, 40L, 320.0, 0f);
        assertTrue(hop.durationMs() > 40L,
            "buildHop should floor 30deg to the 320deg/s cap (~93ms), well above the 40ms snap");
    }

    /** |yaw(16ms) - yaw(0)| for a 90-degree, 375ms hop from rest with the given ease. */
    private static float openingFrameYaw(Ease ease) {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(90f, 0f, 375L, ease, 1f));
        r.start(0f, 0f, 0L);
        float y0 = r.sample(0L).yaw();
        float y1 = r.sample(16L).yaw();
        return Math.abs(y1 - y0);
    }
}
