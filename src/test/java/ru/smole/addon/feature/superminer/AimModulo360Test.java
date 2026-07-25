package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Regression tests against Grim's {@code AimModulo360} check.
 *
 * <p>Vanilla never reduces the player's yaw mod 360 — it accumulates freely
 * (179.9 -> 180.4 -> ... -> 725) and the raw value is what goes out in the
 * movement packet. A client that wraps its yaw into [-180,180) therefore emits a
 * ~360 degree RAW jump the instant the head crosses the seam, and a ~720 degree
 * one the instant it takes over a head whose yaw had already accumulated past a
 * full turn. Grim flags exactly that shape; its own comment reads "It works on
 * clients who % 360 their rotation".
 *
 * <p>The invariant every rotation driver here must hold: only ever ADD a wrapped
 * DELTA onto the live angle; never assign a wrapped ABSOLUTE.
 */
class AimModulo360Test {

    /**
     * Grim's {@code ac.grim.grimac.checks.impl.aim.AimModulo360} predicate,
     * mirrored verbatim. {@code rawDelta} is deliberately NOT wrapped — the
     * unwrapped jump is the whole signal the check keys on.
     */
    private static boolean grimFlags(float prevRawDelta, float rawDelta, float newYaw) {
        return newYaw < 360f && newYaw > -360f
            && Math.abs(rawDelta) > 320f
            && Math.abs(prevRawDelta) < 30f;
    }

    /** Feed the successive absolute yaws a driver produced (i.e. what the client
     *  would put on the wire) through Grim's check and fail on the first flag. */
    private static void assertNeverFlags(List<Float> yaws) {
        float prevRawDelta = 0f;
        for (int i = 1; i < yaws.size(); i++) {
            float rawDelta = yaws.get(i) - yaws.get(i - 1);
            assertFalse(grimFlags(prevRawDelta, rawDelta, yaws.get(i)),
                "AimModulo360 flags at frame " + i + ": yaw " + yaws.get(i - 1) + " -> " + yaws.get(i)
                    + " (raw delta " + rawDelta + ", previous " + prevRawDelta + ")");
            prevRawDelta = rawDelta;
        }
    }

    private static List<Float> runController(RotationController r, float toYaw, int frames) {
        List<Float> yaws = new ArrayList<>();
        yaws.add(r.curYaw());
        for (int i = 1; i <= frames; i++) {
            yaws.add(r.sample(i * 10L, toYaw, 0f).yaw());
        }
        return yaws;
    }

    // === The Sweep glide ===================================================

    private static List<Float> runGlide(float fromYaw, float toYaw, float stepDeg, int frames) {
        List<Float> yaws = new ArrayList<>();
        float yaw = fromYaw, pitch = 0f;
        yaws.add(yaw);
        for (int i = 0; i < frames; i++) {
            SweepAimController.Aim a = SweepAimController.glide(yaw, pitch, toYaw, 0f, stepDeg);
            yaw = a.yaw();
            pitch = a.pitch();
            yaws.add(yaw);
        }
        return yaws;
    }

    @Test
    void sweepGlide_crossing_the_seam_never_flags() {
        // A mine face pointing north puts the sweep's whole arc across the seam.
        assertNeverFlags(runGlide(170f, -170f, 3f, 30));
    }

    @Test
    void sweepGlide_from_an_accumulated_yaw_never_flags() {
        // First Sweep frame after activation, taking over a head the player's own
        // mouse left two full turns in.
        assertNeverFlags(runGlide(725f, 45f, 3f, 30));
    }

    @Test
    void sweepGlide_lands_on_the_target_heading() {
        // Continuity must not cost accuracy: the landing yaw is still the target
        // heading, just expressed continuously (765 == 45 mod 360).
        List<Float> yaws = runGlide(725f, 45f, 3f, 30);
        float landed = yaws.get(yaws.size() - 1);
        assertEquals(765f, landed, 1e-3f);
        assertEquals(0f, SweepAimController.wrapDegrees(landed - 45f), 1e-3f);
    }

    // === The choke point: RotationSlew ====================================

    /** Drive the slew the way {@code applyRotationFrame} does — feeding each output
     *  back in as the live head — and collect the absolute yaws it puts on the wire.
     *  {@code gapAt} inserts a stall of {@code gapSec} at that frame index. */
    private static List<Float> runSlew(float startYaw, float sweepSpeed,
                                       int frames, int gapAt, float gapSec) {
        final float dt = 1f / 60f, tau = 0.04f, maxSpeed = 900f;
        RotationSlew s = new RotationSlew();
        List<Float> yaws = new ArrayList<>();
        float yaw = startYaw, pitch = 0f, cmd = startYaw, elapsed = 0f;
        yaws.add(yaw);
        for (int i = 0; i < frames; i++) {
            float step = i == gapAt ? gapSec : dt;
            elapsed += step;
            cmd = startYaw + sweepSpeed * elapsed;   // the command kept moving through the stall
            RotationSlew.Aim a = s.advance(yaw, pitch, cmd, 0f, step, tau, maxSpeed);
            yaw = a.yaw();
            pitch = a.pitch();
            yaws.add(yaw);
        }
        return yaws;
    }

    @Test
    void a_stall_mid_sweep_never_flags() {
        // An alt-tab or GC pause while the module is driving: the frame clock jumps,
        // and an unbounded integrator answers with maxSpeed * gap degrees in the one
        // packet that follows — the exact shape of this check (a huge raw delta after
        // a calm frame).
        for (float gap : new float[]{0.5f, 2f, 5f, 30f}) {
            assertNeverFlags(runSlew(0f, 500f, 120, 60, gap));
        }
    }

    @Test
    void a_stall_from_an_accumulated_yaw_never_flags() {
        // Same, but starting two full turns in — where the |yaw| < 360 gate of the
        // check is closed on entry and a big enough jump could land back inside it.
        assertNeverFlags(runSlew(725f, 500f, 120, 60, 2f));
    }

    // === The primitive ====================================================

    @Test
    void continuousYaw_crossing_the_seam_keeps_accumulating() {
        assertEquals(180.4f, SweepAimController.continuousYaw(179.9f, -179.6f), 1e-3f);
    }

    @Test
    void continuousYaw_never_reduces_an_accumulated_yaw() {
        assertEquals(725f, SweepAimController.continuousYaw(725f, 5f), 1e-3f);
    }

    // === RotationController: the walk/return turn ==========================

    @Test
    void follow_crossing_the_seam_never_flags() {
        RotationController r = new RotationController();
        r.sync(170f, 0f);
        r.follow(200f);
        // A 20-degree turn the short way, straight through the +180/-180 seam.
        assertNeverFlags(runController(r, -170f, 60));
    }

    @Test
    void follow_from_an_accumulated_yaw_never_flags() {
        RotationController r = new RotationController();
        // The player's own mouse left the head at 725 — two full turns in.
        r.sync(725f, 0f);
        r.follow(200f);
        // Targets come from atan2 and are therefore always wrapped. 45 is a real
        // 40-degree turn away from 725 (not the same heading), so the turn must
        // actually run — otherwise this test would pass without exercising it.
        assertNeverFlags(runController(r, 45f, 60));
    }

    @Test
    void rest_tracking_across_the_seam_never_flags() {
        RotationController r = new RotationController();
        r.sync(179.9f, 0f);
        // REST tracks a live target exactly; the target drifts over the seam.
        assertNeverFlags(runController(r, -179.9f, 5));
    }

    @Test
    void rest_holds_an_accumulated_yaw_instead_of_reducing_it() {
        RotationController r = new RotationController();
        r.sync(725f, 0f);
        // 725 and 5 are the same heading; resting on it must not move the head.
        assertEquals(725f, r.sample(10L, 5f, 0f).yaw(), 1e-3f);
    }
}
