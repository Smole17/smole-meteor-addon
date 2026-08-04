package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;
import ru.smole.addon.feature.superminer.RotationSlew.Aim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The head smoother is the last thing every applied rotation passes through, so
 * these tests are the guarantee that NO source — a driver hand-off, a REST
 * tracker snapping onto its target, a retarget, a wobble switching on, a
 * rotation applied underneath us — can move the head discontinuously.
 */
class RotationSlewTest {

    private static final float TAU = 0.04f;      // 40 ms
    private static final float MAX_SPEED = 900f; // deg/s
    private static final float DT = 1f / 60f;    // 60 fps

    /** Drive the slew for {@code frames} frames against a command supplied per
     *  frame, feeding each output back in as the live head (which is what
     *  applyRotationFrame does: it writes the result to the player). */
    private static float[] run(RotationSlew s, float[] head, CommandFn cmd, int frames) {
        for (int i = 0; i < frames; i++) {
            float wantYaw = cmd.yaw(i);
            float wantPitch = cmd.pitch(i);
            Aim a = s.advance(head[0], head[1], wantYaw, wantPitch, DT, TAU, MAX_SPEED);
            head[0] = a.yaw();
            head[1] = a.pitch();
        }
        return head;
    }

    private interface CommandFn {
        float yaw(int frame);
        default float pitch(int frame) { return 0f; }
    }

    @Test
    void first_frame_primes_without_moving_the_head() {
        RotationSlew s = new RotationSlew();
        Aim a = s.advance(10f, 5f, 90f, 40f, DT, TAU, MAX_SPEED);
        assertEquals(10f, a.yaw(), 1e-4, "a fresh slew anchors on the live head");
        assertEquals(5f, a.pitch(), 1e-4);
    }

    @Test
    void a_command_teleport_never_teleports_the_head() {
        // This is the reported bug in miniature: a driver hand-off hands the
        // frame a position 60 degrees away in one frame (RotationController REST
        // snapping onto a stale mining target). The head must not follow in one
        // frame.
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        s.advance(head[0], head[1], 0f, 0f, DT, TAU, MAX_SPEED); // prime, on target

        float maxAccel = RotationSlew.maxAccel(MAX_SPEED);
        float maxStep = 0f;
        float maxSeenAccel = 0f;
        float prev = head[0];
        float prevVel = 0f;
        for (int i = 0; i < 200; i++) {
            Aim a = s.advance(head[0], head[1], 60f, 0f, DT, TAU, MAX_SPEED);
            head[0] = a.yaw();
            head[1] = a.pitch();
            maxStep = Math.max(maxStep, Math.abs(head[0] - prev));
            float vel = (head[0] - prev) / DT;
            maxSeenAccel = Math.max(maxSeenAccel, Math.abs(vel - prevVel) / DT);
            prevVel = vel;
            prev = head[0];
        }
        assertTrue(maxStep <= MAX_SPEED * DT + 1e-3f,
            "single-frame yaw step " + maxStep + " exceeds the " + (MAX_SPEED * DT) + " deg ceiling");
        // The ceiling that matters: without it the damped law answers a teleport
        // by demanding top speed inside one frame, which is still a snap.
        assertTrue(maxSeenAccel <= maxAccel * 1.05f + 1f,
            "acceleration " + maxSeenAccel + " exceeds the " + maxAccel + " deg/s^2 ceiling");
        assertTrue(maxStep > 0.5f, "it still travels (not frozen): " + maxStep);
        assertEquals(60f, head[0], 0.5f, "and it does arrive");
    }

    @Test
    void velocity_is_continuous_so_there_is_no_jerk() {
        // Worst case for the constant-speed sweep glide: full speed one way, then
        // the endpoint flips and the command reverses. The head's velocity may
        // not step - it has to pass through zero at a bounded rate.
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        float maxAccel = RotationSlew.maxAccel(MAX_SPEED);

        float prev = head[0];
        float prevVel = 0f;
        for (int i = 0; i < 120; i++) {
            // Sweep right at 500 deg/s for 60 frames, then hard reverse.
            float t = i * DT;
            float want = i < 60 ? 500f * t : 500f * (60 * DT) - 500f * (t - 60 * DT);
            Aim a = s.advance(head[0], head[1], want, 0f, DT, TAU, MAX_SPEED);
            head[0] = a.yaw();
            head[1] = a.pitch();
            float vel = (head[0] - prev) / DT;
            if (i > 0) {
                float accel = Math.abs(vel - prevVel) / DT;
                assertTrue(accel <= maxAccel * 1.05f + 1f,
                    "frame " + i + ": acceleration " + accel + " exceeds the " + maxAccel + " deg/s^2 ceiling");
            }
            prevVel = vel;
            prev = head[0];
        }
    }

    @Test
    void tracks_a_constant_speed_sweep_with_no_steady_state_lag() {
        // Velocity feed-forward is what makes smoothing free: once settled, the
        // head sits ON the glide, so Sweep throughput is untouched.
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        run(s, head, i -> 500f * i * DT, 120);
        float want = 500f * 119 * DT;
        assertEquals(want, head[0], 1.0f, "settled head trails the constant-speed command by <1 deg");
    }

    @Test
    void a_position_step_settles_without_meaningful_overshoot() {
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        s.advance(0f, 0f, 0f, 0f, DT, TAU, MAX_SPEED); // prime

        float maxOver = 0f;
        for (int i = 0; i < 300; i++) {
            Aim a = s.advance(head[0], head[1], 40f, 0f, DT, TAU, MAX_SPEED);
            head[0] = a.yaw();
            head[1] = a.pitch();
            maxOver = Math.max(maxOver, head[0] - 40f);
        }
        assertTrue(maxOver < 4f, "overshoot " + maxOver + " deg on a 40 deg step");
        assertEquals(40f, head[0], 0.1f, "settles on the command");
    }

    @Test
    void yaw_and_pitch_are_limited_together_so_the_path_stays_straight() {
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        s.advance(0f, 0f, 0f, 0f, DT, TAU, MAX_SPEED);
        // Equal offsets must arrive in lockstep: a per-axis limiter would bend
        // the crosshair path instead of moving along the straight line.
        for (int i = 0; i < 200; i++) {
            Aim a = s.advance(head[0], head[1], 50f, 50f, DT, TAU, MAX_SPEED);
            head[0] = a.yaw();
            head[1] = a.pitch();
            assertEquals(head[0], head[1], 1e-3, "frame " + i + ": axes drifted apart");
        }
    }

    @Test
    void the_combined_speed_of_both_axes_respects_the_ceiling() {
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        s.advance(0f, 0f, 0f, 0f, DT, TAU, MAX_SPEED);
        float py = head[0];
        float pp = head[1];
        for (int i = 0; i < 200; i++) {
            Aim a = s.advance(head[0], head[1], 120f, 80f, DT, TAU, MAX_SPEED);
            head[0] = a.yaw();
            head[1] = a.pitch();
            float speed = (float) Math.hypot(head[0] - py, head[1] - pp) / DT;
            assertTrue(speed <= MAX_SPEED + 1e-2f, "frame " + i + ": combined speed " + speed);
            py = head[0];
            pp = head[1];
        }
    }

    @Test
    void crossing_the_180_seam_stays_a_small_raw_step() {
        // The AimModulo360 invariant, now enforced structurally: the output is
        // always liveHead + step, so the raw yaw delta on the wire is bounded no
        // matter how the command is expressed.
        RotationSlew s = new RotationSlew();
        float[] head = {179f, 0f};
        s.advance(head[0], head[1], 179f, 0f, DT, TAU, MAX_SPEED);
        float prev = head[0];
        for (int i = 0; i < 200; i++) {
            Aim a = s.advance(head[0], head[1], -175f, 0f, DT, TAU, MAX_SPEED);
            head[0] = a.yaw();
            head[1] = a.pitch();
            assertTrue(Math.abs(head[0] - prev) <= MAX_SPEED * DT + 1e-3f,
                "frame " + i + ": raw yaw step " + (head[0] - prev));
            prev = head[0];
        }
        assertEquals(0f, SweepAimController.wrapDegrees(head[0] + 175f), 0.2f,
            "lands facing the target the short way round");
    }

    @Test
    void a_rotation_applied_underneath_us_is_corrected_smoothly_not_snapped_back() {
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        run(s, head, i -> 0f, 30);              // settled on target
        head[0] += 45f;                          // a server look-at / another module yanks the head
        float prev = head[0];
        float maxStep = 0f;
        for (int i = 0; i < 300; i++) {
            Aim a = s.advance(head[0], head[1], 0f, 0f, DT, TAU, MAX_SPEED);
            head[0] = a.yaw();
            head[1] = a.pitch();
            maxStep = Math.max(maxStep, Math.abs(head[0] - prev));
            prev = head[0];
        }
        assertTrue(maxStep <= MAX_SPEED * DT + 1e-3f, "snapped back " + maxStep + " deg in one frame");
        assertEquals(0f, head[0], 0.2f, "and does come back to the command");
    }

    @Test
    void zero_tau_disables_smoothing_and_passes_the_command_through() {
        RotationSlew s = new RotationSlew();
        Aim a = s.advance(0f, 0f, 123f, -45f, DT, 0f, MAX_SPEED);
        assertEquals(123f, a.yaw(), 1e-4);
        assertEquals(-45f, a.pitch(), 1e-4);
    }

    @Test
    void a_stall_never_becomes_a_giant_single_step() {
        // The gap the module CANNOT reset away: lastRotFrameMs is only forgotten
        // when driving stops, so an alt-tab / GC pause / chunk hitch mid-drive hands
        // advance() the whole wall-clock gap. Integrated, that is maxSpeed * gap
        // degrees in one packet — 1800 at a two-second stall.
        //
        // The bound is the module's own speed ceiling over the time that actually
        // elapsed, and a genuine stall (past STALL_FRAME_SEC) is additionally clamped to
        // one MAX_FRAME_SEC frame. A merely slow frame is NOT clamped — see
        // a_slow_client_is_tracked_in_full_instead_of_falling_behind_every_frame for why
        // clamping those was what made the head reverse — but it is still bounded by the
        // ceiling, which is the invariant AimModulo360 cares about.
        for (float gap : new float[]{0.11f, 0.2f, 0.26f, 0.5f, 1f, 2f, 5f, 10f, 120f}) {
            float bound = Math.min(MAX_SPEED * gap, RotationSlew.MAX_RAW_STEP_DEG) + 1e-3f;
            RotationSlew s = new RotationSlew();
            float[] head = {0f, 0f};
            run(s, head, i -> 500f * i * DT, 60);   // moving at full sweep speed when it hits
            float before = head[0];
            // The command kept advancing across the stall, so it is now far away.
            Aim a = s.advance(head[0], head[1], before + 3000f, 0f, gap, TAU, MAX_SPEED);
            float step = Math.abs(a.yaw() - before);
            assertTrue(step <= bound,
                "a " + gap + "s stall produced a single-frame step of " + step
                    + " deg (bound " + bound + ")");
        }
    }

    @Test
    void a_stall_is_absorbed_rather_than_frozen() {
        // Bounding the step must not strand the head: the following frames still
        // close the gap under the normal law.
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        s.advance(0f, 0f, 0f, 0f, DT, TAU, MAX_SPEED);   // prime, on target
        Aim a = s.advance(head[0], head[1], 200f, 0f, 3f, TAU, MAX_SPEED); // 3s stall
        head[0] = a.yaw();
        head[1] = a.pitch();
        assertTrue(Math.abs(head[0]) > 1f, "it does move (not frozen): " + head[0]);
        run(s, head, i -> 200f, 300);
        // The command is a HEADING: 200 is reached the short way round, so the
        // absolute yaw settles on -160. Same direction, continuously expressed.
        assertEquals(0f, SweepAimController.wrapDegrees(head[0] - 200f), 0.5f,
            "and it arrives on the commanded heading afterwards: " + head[0]);
    }

    @Test
    void a_low_frame_rate_converges_instead_of_oscillating() {
        // Explicit integration of a critically damped law diverges once the step
        // exceeds twice the time constant — 80 ms at the default 40 ms tau, which a
        // sub-12 fps client and the clamped stall step both exceed. Unstable, the
        // clamps do not calm it down: they turn the divergence into a full-speed
        // shudder, and every one of those frames is a look packet.
        float dt10 = 0.0999f;   // just inside the stall clamp
        RotationSlew s = new RotationSlew();
        float yaw = 0f, pitch = 0f;
        float prevStep = 0f;
        for (int i = 0; i < 60; i++) {
            float want = 500f * i * dt10;
            Aim a = s.advance(yaw, pitch, want, 0f, dt10, TAU, MAX_SPEED);
            float step = a.yaw() - yaw;
            yaw = a.yaw();
            pitch = a.pitch();
            if (i > 3) {
                // A converging tracker holds a steady step; an oscillating one
                // alternates sign at the speed ceiling.
                assertTrue(step > 0f, "frame " + i + ": step reversed (" + step + ") — oscillating");
                assertTrue(Math.abs(step - prevStep) < 20f,
                    "frame " + i + ": step jumped from " + prevStep + " to " + step);
            }
            prevStep = step;
        }
        assertEquals(500f * 59 * dt10, yaw, 5.0f,
            "a constant-speed sweep is still tracked with no meaningful lag at 10 fps");
    }

    /** Drive a constant-speed sweep at a given frame time and report the worst lag
     *  behind the command and whether the head ever stepped backwards. */
    private static float[] sweepAt(float dt, int frames) {
        RotationSlew s = new RotationSlew();
        float yaw = 0f, pitch = 0f;
        float worstLag = 0f;
        float reversals = 0f;
        for (int i = 0; i < frames; i++) {
            float want = 500f * i * dt;
            Aim a = s.advance(yaw, pitch, want, 0f, dt, TAU, MAX_SPEED);
            float step = a.yaw() - yaw;
            yaw = a.yaw();
            pitch = a.pitch();
            if (i > 3) {
                if (step < 0f) reversals++;
                worstLag = Math.max(worstLag, Math.abs(want - yaw));
            }
        }
        return new float[] {worstLag, reversals, yaw};
    }

    @Test
    void a_slow_client_is_tracked_in_full_instead_of_falling_behind_every_frame() {
        // Below 10 fps every frame used to exceed MAX_FRAME_SEC and take the stall
        // branch, which zeroed the carried velocity AND clamped the step. The command
        // still advanced by the whole wall-clock frame, so the head lost the difference
        // on every single frame and the lag grew without bound: simulated at 6 fps it
        // reached 420 degrees, at which point the wrapped error flips sign and the head
        // physically reverses between frames. That is the low-frame-rate shake.
        for (float dt : new float[] {0.125f, 1f / 6f, 0.25f}) {   // 8, 6 and 4 fps
            float[] r = sweepAt(dt, 80);
            assertEquals(0f, r[1], "at dt=" + dt + "s the head reversed direction " + r[1] + " times");
            assertTrue(r[0] < 45f,
                "at dt=" + dt + "s the head fell " + r[0] + " deg behind a constant sweep");
        }
    }

    @Test
    void a_slow_client_still_arrives_where_the_command_went() {
        // Bounded lag is only half of it — the head has to end up on the command, not
        // merely near it. 4 fps over 80 frames is 20 s of sweeping.
        float dt = 0.25f;
        float[] r = sweepAt(dt, 80);
        assertEquals(500f * 79 * dt, r[2], 45f,
            "a constant-speed sweep is still followed to its end at 4 fps");
    }

    @Test
    void no_frame_ever_emits_a_raw_step_an_anticheat_would_flag() {
        // The invariant that survives the slow-frame relaxation: whatever the frame time
        // and the speed ceiling ask for between them, one frame never puts more than
        // MAX_RAW_STEP_DEG of yaw in a single packet. Swept across the settings range —
        // sweep-speed maxes at 1200, which resolves to an 1800 deg/s ceiling.
        for (float ceiling : new float[] {600f, 900f, 1350f, 1800f}) {
            for (float dt : new float[] {0.05f, 0.1f, 0.125f, 0.2f, 0.25f, 0.4f, 1f, 5f}) {
                RotationSlew s = new RotationSlew();
                float yaw = 0f, pitch = 0f;
                for (int i = 0; i < 40; i++) {
                    // A command running away at the ceiling — the worst case the head is
                    // ever asked to chase.
                    Aim a = s.advance(yaw, pitch, ceiling * (i + 1) * dt, 0f, dt, TAU, ceiling);
                    float step = Math.abs(a.yaw() - yaw);
                    assertTrue(step <= RotationSlew.MAX_RAW_STEP_DEG + 1e-3f,
                        "ceiling " + ceiling + " at dt=" + dt + "s emitted " + step + " deg in one frame");
                    yaw = a.yaw();
                    pitch = a.pitch();
                }
            }
        }
    }

    @Test
    void a_real_stall_is_still_clamped_even_though_a_slow_frame_is_not() {
        // The relaxation must not reopen the whip the stall clamp closed. A gap past
        // STALL_FRAME_SEC still drops the velocity and advances by one clamped frame.
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        run(s, head, i -> 500f * i * DT, 60);
        float before = head[0];
        Aim a = s.advance(head[0], head[1], before + 3000f, 0f,
                          RotationSlew.STALL_FRAME_SEC + 0.05f, TAU, MAX_SPEED);
        float step = Math.abs(a.yaw() - before);
        assertTrue(step <= MAX_SPEED * RotationSlew.MAX_FRAME_SEC + 1f,
            "a stall still yields at most one clamped frame of travel, got " + step);
    }

    @Test
    void reset_re_primes_so_a_gap_in_driving_does_not_fling_the_head() {
        RotationSlew s = new RotationSlew();
        float[] head = {0f, 0f};
        run(s, head, i -> 500f * i * DT, 60);   // moving fast
        s.reset();                              // module stopped driving the head
        Aim a = s.advance(head[0], head[1], 300f, 0f, DT, TAU, MAX_SPEED);
        assertEquals(head[0], a.yaw(), 1e-4, "re-primes on the live head, no carried velocity");
    }
}
