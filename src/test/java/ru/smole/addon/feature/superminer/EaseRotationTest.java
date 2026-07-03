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
}
