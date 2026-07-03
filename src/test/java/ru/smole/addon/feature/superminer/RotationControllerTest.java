package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.RotationController.Aim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RotationControllerTest {

    @Test
    void follow_moves_at_deg_per_sec_and_clamps_to_target() {
        RotationController r = new RotationController();
        r.sync(0f, 0f);
        r.follow(90f);
        r.sample(0L, 100f, 0f);            // first sample: dt=0 -> no move
        Aim a = r.sample(1000L, 100f, 0f); // 1s at 90 deg/s -> 90 deg
        assertEquals(90f, a.yaw(), 1e-2);
        Aim b = r.sample(2000L, 100f, 0f); // reaches and clamps at the target
        assertEquals(100f, b.yaw(), 1e-2);
        Aim c = r.sample(3000L, 100f, 0f); // holds without overshoot
        assertEquals(100f, c.yaw(), 1e-2);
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
    void rest_tracks_a_moving_target_exactly() {
        RotationController r = new RotationController();
        r.sync(50f, 0f);
        assertEquals(RotationController.Mode.REST, r.mode());
        Aim a = r.sample(20L, 53f, 1f);
        assertEquals(53f, a.yaw(), 1e-4);
        assertEquals(1f, a.pitch(), 1e-4);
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
