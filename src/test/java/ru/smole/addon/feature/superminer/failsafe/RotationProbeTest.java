package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.failsafe.RotationProbe.Verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Detecting a server-imposed rotation, and — the part that matters — telling a real
 *  one from a reverted one. */
class RotationProbeTest {

    private static final float THRESHOLD = 10f;
    private static final long CONFIRM = 500L;

    @Test
    void a_small_server_correction_is_ignored() {
        RotationProbe p = new RotationProbe();
        assertFalse(p.onServerRotation(94f, 12f, 90f, 10f, 0L, THRESHOLD, CONFIRM),
            "4 degrees of yaw is a resync, not an intervention");
        assertFalse(p.armed());
        assertEquals(Verdict.NONE, p.poll(1000L, 94f, 12f, THRESHOLD));
    }

    @Test
    void a_displacement_that_outlives_the_window_persists() {
        RotationProbe p = new RotationProbe();
        assertTrue(p.onServerRotation(180f, 10f, 90f, 10f, 0L, THRESHOLD, CONFIRM));
        assertEquals(Verdict.PENDING, p.poll(CONFIRM - 1, 180f, 10f, THRESHOLD));
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM, 180f, 10f, THRESHOLD),
            "the head is still 90 degrees from where it was before the packet");
    }

    @Test
    void a_displacement_that_was_reverted_does_not_persist() {
        // The bait, verbatim from FarmHelper: "the admin rotated you back. DO NOT
        // REACT TO THIS OR YOU WILL GET BANNED". Reacting is the confession.
        RotationProbe p = new RotationProbe();
        assertTrue(p.onServerRotation(180f, 10f, 90f, 10f, 0L, THRESHOLD, CONFIRM));
        assertEquals(Verdict.REVERTED, p.poll(CONFIRM, 90f, 10f, THRESHOLD),
            "the head came back to where it started");
    }

    @Test
    void the_verdict_is_delivered_once_then_disarms() {
        RotationProbe p = new RotationProbe();
        p.onServerRotation(180f, 10f, 90f, 10f, 0L, THRESHOLD, CONFIRM);
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM, 180f, 10f, THRESHOLD));
        assertEquals(Verdict.NONE, p.poll(CONFIRM + 1, 180f, 10f, THRESHOLD));
        assertFalse(p.armed());
    }

    @Test
    void a_burst_of_packets_keeps_the_original_before_snapshot() {
        // Several forced rotations in a row must still be measured against where the
        // head was before the FIRST one; re-snapshotting would compare the second
        // forced angle to the first and report "reverted".
        RotationProbe p = new RotationProbe();
        p.onServerRotation(180f, 10f, 90f, 10f, 0L, THRESHOLD, CONFIRM);
        p.onServerRotation(200f, 10f, 180f, 10f, 100L, THRESHOLD, CONFIRM);
        p.onServerRotation(220f, 10f, 200f, 10f, 200L, THRESHOLD, CONFIRM);
        assertEquals(Verdict.PERSISTED, p.poll(200L + CONFIRM, 220f, 10f, THRESHOLD));
    }

    @Test
    void the_whole_turn_artefact_is_exempt() {
        // Some servers echo a yaw exactly 360 away with the pitch untouched. Both
        // reference macros special-case it; it is the same heading, not a rotation.
        RotationProbe p = new RotationProbe();
        assertFalse(p.onServerRotation(450f, 10f, 90f, 10f, 0L, THRESHOLD, CONFIRM));
        assertFalse(p.armed());
    }

    @Test
    void pitch_alone_can_trip_it() {
        RotationProbe p = new RotationProbe();
        assertTrue(p.onServerRotation(90f, -40f, 90f, 10f, 0L, THRESHOLD, CONFIRM));
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM, 90f, -40f, THRESHOLD));
    }

    @Test
    void non_finite_packet_angles_are_rejected() {
        RotationProbe p = new RotationProbe();
        assertFalse(p.onServerRotation(Float.NaN, 10f, 90f, 10f, 0L, THRESHOLD, CONFIRM));
        assertFalse(p.onServerRotation(90f, Float.NaN, 90f, 10f, 0L, THRESHOLD, CONFIRM));
    }

    // === the shared predicate ==============================================

    @Test
    void suspicious_agrees_with_what_actually_arms_the_probe() {
        // The camera-release path keys on this predicate without arming the probe
        // (a relocation's rotation must not be read as an intervention), so the two
        // must not be able to drift apart.
        float[][] cases = {
            {94f, 12f, 90f, 10f},      // small correction
            {180f, 10f, 90f, 10f},     // a real turn
            {450f, 10f, 90f, 10f},     // the whole-turn artefact
            {90f, -40f, 90f, 10f},     // pitch only
            {-179f, 0f, 179f, 0f},     // across the seam
        };
        for (float[] c : cases) {
            RotationProbe p = new RotationProbe();
            boolean armed = p.onServerRotation(c[0], c[1], c[2], c[3], 0L, THRESHOLD, CONFIRM);
            boolean predicted = RotationProbe.suspicious(c[0], c[1], c[2], c[3], THRESHOLD);
            assertEquals(predicted, armed,
                "disagreement for yaw " + c[0] + " pitch " + c[1] + " from " + c[2] + "/" + c[3]);
        }
    }

    // === the seam ==========================================================

    @Test
    void the_seam_is_not_a_false_positive() {
        // Both reference implementations compare with abs(a - b) % 360, which reads
        // 179 -> -179 as a 358 degree rotation. Ours takes the short way round.
        assertFalse(RotationProbe.deviates(179f, 0f, -179f, 0f, THRESHOLD),
            "179 and -179 are two degrees apart");
    }

    @Test
    void an_accumulated_yaw_is_not_a_false_positive() {
        // Vanilla never reduces the player's yaw mod 360, so a head two turns in
        // sits at 725. A naive comparison against a wrapped packet value would read
        // that as a 720 degree intervention on the next routine server correction.
        assertFalse(RotationProbe.deviates(725f, 0f, 5f, 0f, THRESHOLD));
        assertTrue(RotationProbe.deviates(725f, 0f, 45f, 0f, THRESHOLD),
            "but a genuine 40 degree difference still registers");
    }

    @Test
    void a_probe_armed_across_the_seam_still_resolves_correctly() {
        RotationProbe p = new RotationProbe();
        assertTrue(p.onServerRotation(-90f, 0f, 179f, 0f, 0L, THRESHOLD, CONFIRM));
        assertEquals(Verdict.REVERTED, p.poll(CONFIRM, -181f, 0f, THRESHOLD),
            "-181 is the same heading as 179, just expressed continuously");
    }
}
