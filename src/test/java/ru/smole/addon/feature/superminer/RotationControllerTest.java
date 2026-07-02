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

    @Test
    void ramp_eases_early_steps_below_full_rate() {
        RotationController full = new RotationController();
        full.sync(0f, 0f);
        full.follow(90f);
        full.sample(0L, 100f, 0f); // dt=0 seed

        RotationController ramped = new RotationController();
        ramped.sync(0f, 0f);
        ramped.follow(90f);
        ramped.rampTurn(10);
        ramped.sample(0L, 100f, 0f); // dt=0 seed

        // One 100ms frame at 90 deg/s: full moves 9 deg; ramped moves less.
        Aim fullAim = full.sample(100L, 100f, 0f);
        Aim rampedAim = ramped.sample(100L, 100f, 0f);
        assertTrue(rampedAim.yaw() < fullAim.yaw(),
            "ramped first step " + rampedAim.yaw() + " should be < full " + fullAim.yaw());
        assertTrue(rampedAim.yaw() > 0f, "ramped still moves a little");
    }

    @Test
    void ramp_reaches_full_rate_after_rampFrames() {
        RotationController r = new RotationController();
        r.sync(0f, 0f);
        r.follow(90f);
        r.rampTurn(4);
        r.sample(0L, 160f, 0f);                          // dt=0 seed, ramp frame 1
        r.sample(100L, 160f, 0f);                        // ramp frame 2
        r.sample(200L, 160f, 0f);                        // ramp frame 3
        float before = r.sample(300L, 160f, 0f).yaw();   // ramp frame 4 (scale=1)
        Aim a = r.sample(400L, 160f, 0f);                // ramp finished, full 9 deg
        assertEquals(9f, a.yaw() - before, 1e-2);
    }

    @Test
    void ramp_zero_behaves_like_no_ramp() {
        RotationController r = new RotationController();
        r.sync(0f, 0f);
        r.follow(90f);
        r.rampTurn(0);
        r.sample(0L, 100f, 0f);          // dt=0 seed
        Aim a = r.sample(100L, 100f, 0f);
        assertEquals(9f, a.yaw(), 1e-2); // full rate immediately, unchanged
    }

    @Test
    void sync_cancels_active_ramp() {
        RotationController r = new RotationController();
        r.sync(0f, 0f);
        r.follow(90f);
        r.rampTurn(10);
        r.sample(0L, 100f, 0f); // start ramp
        r.sync(0f, 0f);         // cancel it
        r.follow(90f);
        r.sample(0L, 100f, 0f);          // dt=0 seed
        Aim a = r.sample(100L, 100f, 0f);
        assertEquals(9f, a.yaw(), 1e-2); // full rate: ramp was cleared
    }
}
