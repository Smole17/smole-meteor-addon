package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApproachCommitPolicyTest {

    /** The mine the 2026-08-05 session ran in: range 4.5, so the gate is 2.7. */
    private static final double GATE = 2.7;

    // ---- the regression this class exists for --------------------------------

    @Test
    void leading_crescent_of_the_approached_face_keeps_closing() {
        // The reported cadence: two or three blocks, a pause, half a step, repeat.
        // `dist 4.4` against `range 4.5` and `shape dy 0/0/0/N` — every break at the
        // outer skin of the reach sphere, none at the feet or head slot.
        assertTrue(ApproachCommitPolicy.keepClosing(30, 4.4, GATE));
    }

    @Test
    void the_ratio_test_cannot_see_this_case_and_this_one_can() {
        // Both blocks belong to the SAME face, so the 5x5x5 counts tie and
        // SweepAbandonPolicy — a RELATIVE density test — correctly answers "do not
        // abandon". Consulted as an approach-termination test it then terminates the
        // approach at arm's length. That gap is the whole reason for this policy.
        int here = 25, there = 25;
        assertFalse(SweepAbandonPolicy.abandon(here, there));
        assertTrue(ApproachCommitPolicy.keepClosing(there, 4.4, GATE));
    }

    // ---- arrival stops the closing -------------------------------------------

    @Test
    void inside_the_working_gate_stops_closing() {
        // At working distance hasLocalMass fires on its own and the sweep takes over;
        // holding the walk here would refuse to mine a face the body is standing on.
        assertFalse(ApproachCommitPolicy.keepClosing(30, 2.0, GATE));
    }

    @Test
    void exactly_at_the_gate_stops_closing() {
        // Strictly greater: the gate is the arrival line, not a band to creep past.
        assertFalse(ApproachCommitPolicy.keepClosing(30, GATE, GATE));
    }

    // ---- stragglers keep nearest-first ---------------------------------------

    @Test
    void a_crumb_target_is_never_worth_walking_for() {
        // The old "fixates on a far point and never mines what is in front of it"
        // bug: a three-block leftover must not hold off a block already in reach.
        assertFalse(ApproachCommitPolicy.keepClosing(5, 4.4, GATE));
    }

    @Test
    void dense_face_threshold_is_shared_with_the_abandonment_test() {
        // One definition of "a real face" across both policies, or they disagree
        // about the same mass and the miner oscillates between them.
        assertFalse(ApproachCommitPolicy.keepClosing(
            SweepAbandonPolicy.DENSE_FACE_CLUSTER - 1, 4.4, GATE));
        assertTrue(ApproachCommitPolicy.keepClosing(
            SweepAbandonPolicy.DENSE_FACE_CLUSTER, 4.4, GATE));
    }

    // ---- degenerate inputs ----------------------------------------------------

    @Test
    void an_empty_target_neighbourhood_never_holds_the_walk() {
        assertFalse(ApproachCommitPolicy.keepClosing(0, 4.4, GATE));
    }
}
