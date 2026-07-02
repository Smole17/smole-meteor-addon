package ru.smole.addon.feature.superminer;

import java.util.Random;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.RotationController.Aim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RotationControllerTest {

    @Test
    void glide_lands_exactly_on_target_at_end_of_duration() {
        for (long seed = 0; seed < 8; seed++) {
            RotationController r = new RotationController(new Random(seed));
            r.sync(0f, 0f);
            r.glideTo(40f, 0f, 200L, 0L);
            // Sample early (t=0.1): an ease-out curve is already ~87% of the way
            // at the temporal midpoint, so "not landed" must be checked before
            // the schedule has all but arrived, not at t=0.5.
            Aim early = r.sample(20L, 40f, 0f);
            assertTrue(SweepAimController.angularDistance(early.yaw(), early.pitch(), 40f, 0f) > 2.5f,
                "seed " + seed + ": must not teleport onto the target early");
            Aim end = r.sample(200L, 40f, 0f);
            assertEquals(0f, SweepAimController.angularDistance(end.yaw(), end.pitch(), 40f, 0f), 1e-3,
                "seed " + seed + ": lands exactly at t=1");
            assertEquals(RotationController.Mode.REST, r.mode(), "seed " + seed + ": at end -> REST");
        }
    }

    @Test
    void glide_follows_moving_target_and_lands_on_live_angles() {
        RotationController r = new RotationController(new Random(1));
        r.sync(0f, 0f);
        r.glideTo(40f, 0f, 200L, 0L);
        r.sample(50L, 41f, 0f);
        r.sample(100L, 42f, 0f);
        r.sample(150L, 43f, 0f);
        Aim end = r.sample(200L, 44f, 0f); // target drifted to 44 by landing
        assertEquals(0f, SweepAimController.angularDistance(end.yaw(), end.pitch(), 44f, 0f), 1e-3);
    }

    @Test
    void drift_across_180_bends_instead_of_snapping() {
        for (long seed = 0; seed < 8; seed++) {
            RotationController r = new RotationController(new Random(seed));
            r.sync(0f, 0f);
            r.glideTo(179f, 0f, 400L, 0L);
            float yaw = 0f;
            boolean landed = false;
            for (long t = 40; t <= 800 && !landed; t += 40) {
                float live = t < 160 ? 179f : -179.5f; // drifts past the seam at t=160ms
                Aim a = r.sample(t, live, 0f);
                float delta = SweepAimController.wrapDegrees(a.yaw() - yaw);
                assertTrue(delta > -2f && delta < 90f,
                    "seed " + seed + " t " + t + ": tick moved " + delta);
                yaw = a.yaw();
                landed = Math.abs(SweepAimController.wrapDegrees(yaw + 179.5f)) < 0.5f;
            }
            assertTrue(landed, "seed " + seed + ": must land on the drifted target");
        }
    }

    @Test
    void follow_moves_at_deg_per_sec_and_clamps_to_target() {
        RotationController r = new RotationController(new Random(0));
        r.sync(0f, 0f);
        r.follow(90f);
        r.sample(0L, 100f, 0f);            // first sample: dt=0 -> no move
        Aim a = r.sample(1000L, 100f, 0f); // 1s at 90 deg/s -> 90 deg
        assertEquals(90f, a.yaw(), 1e-2);
        Aim b = r.sample(2000L, 100f, 0f); // reaches and clamps at 100
        assertEquals(100f, b.yaw(), 1e-2);
    }

    @Test
    void rest_tracks_a_moving_target_exactly() {
        RotationController r = new RotationController(new Random(0));
        r.sync(50f, 0f);
        r.glideTo(50f, 0f, 1L, 0L); // zero-distance -> REST at first sample
        r.sample(10L, 50f, 0f);
        assertEquals(RotationController.Mode.REST, r.mode());
        Aim a = r.sample(20L, 53f, 1f);
        assertEquals(53f, a.yaw(), 1e-4);
        assertEquals(1f, a.pitch(), 1e-4);
    }

    @Test
    void sync_cancels_in_flight_glide() {
        RotationController r = new RotationController(new Random(0));
        r.sync(0f, 0f);
        r.glideTo(90f, 0f, 500L, 0L);
        r.sample(100L, 90f, 0f);
        r.sync(10f, -5f);
        assertEquals(RotationController.Mode.REST, r.mode());
        assertEquals(10f, r.curYaw(), 1e-4);
        assertEquals(-5f, r.curPitch(), 1e-4);
    }

    @Test
    void subepsilon_retarget_does_not_restart_the_glide() {
        RotationController r = new RotationController(new Random(3));
        r.sync(0f, 0f);
        r.glideTo(40f, 0f, 200L, 0L);
        r.sample(100L, 40f, 0f);
        r.glideTo(40.5f, 0f, 200L, 100L); // 0.5 deg < 1 deg epsilon -> ignored
        Aim end = r.sample(200L, 40.5f, 0f);
        // If it had restarted at t=100ms it would be only halfway here; it must
        // instead honour the original schedule and be landed at t=200ms.
        assertEquals(0f, SweepAimController.angularDistance(end.yaw(), end.pitch(), 40.5f, 0f), 1e-2);
    }
}
