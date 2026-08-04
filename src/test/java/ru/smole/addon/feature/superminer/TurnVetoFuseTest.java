package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TurnVetoFuseTest {

    /** Drive {@code n} stationary escape ticks at the anchor, returning the last verdict. */
    private static boolean stationary(TurnVetoFuse fuse, int n) {
        boolean last = false;
        for (int i = 0; i < n; i++) last = fuse.tick(0, 0, true);
        return last;
    }

    @Test
    void an_escape_that_moves_the_body_leaves_the_veto_live() {
        // The refusal's premise held: there really was somewhere better to go, the walk
        // took us there, and the next face gets judged on its own merits.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, true);

        assertFalse(fuse.tick(3, 0, true), "a walk that relocated the body is not a failed escape");
        assertFalse(fuse.vetoSuspended());
    }

    @Test
    void an_escape_that_moves_nothing_writes_the_refusal_off() {
        // The reported livelock: refuse a pass, bar MINING for 20 ticks, walk to a stand
        // spot that is the cell we already occupy, expire, refuse the identical geometry.
        // Standing still is not the alternative the veto was promised, so it loses.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, true);

        assertFalse(stationary(fuse, TurnVetoFuse.PROOF_TICKS - 1),
            "the escape must be given its ticks before being written off");
        assertFalse(fuse.vetoSuspended());

        assertTrue(fuse.tick(0, 0, true), "a stationary escape is a failed escape");
        assertTrue(fuse.vetoSuspended(), "the next pick must not be vetoed");
    }

    @Test
    void the_write_off_fires_once_so_the_caller_ends_one_escape() {
        // The caller clears the wedge latch on a true. Repeating it would re-clear a
        // latch some other watchdog has since armed for its own reasons.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, true);
        stationary(fuse, TurnVetoFuse.PROOF_TICKS);

        assertFalse(fuse.tick(0, 0, true));
        assertFalse(fuse.tick(0, 0, true));
        assertTrue(fuse.vetoSuspended(), "...while the suspension itself stays up");
    }

    @Test
    void the_suspension_lifts_once_the_body_gets_somewhere() {
        // Mining the cheap face creeps the body forward, and once it has actually moved
        // the refusal's premise is testable again. Without this the veto would be dead
        // for the rest of the session after one bad face.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, true);
        stationary(fuse, TurnVetoFuse.PROOF_TICKS);
        assertTrue(fuse.vetoSuspended());

        fuse.tick(0, 2, false);
        assertFalse(fuse.vetoSuspended(), "the body relocated: judge the next pass on its merits");
    }

    @Test
    void drift_short_of_a_block_is_not_getting_somewhere() {
        // A stand spot half a block away is the same stand spot. If sub-block wobble
        // counted as an escape the fuse would never blow and the livelock would stand.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, true);

        boolean last = false;
        for (int i = 0; i < TurnVetoFuse.PROOF_TICKS; i++) last = fuse.tick(0.4, 0.4, true);
        assertTrue(last, "0.57 blocks of drift is not a relocation");
    }

    @Test
    void only_escape_ticks_count_toward_the_write_off() {
        // The proof window measures the ESCAPE, not the session. Counting mining ticks
        // would blow the fuse on a miner standing still because it is busy breaking a
        // block — the healthiest thing it does.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, true);

        for (int i = 0; i < 100; i++) assertFalse(fuse.tick(0, 0, false));
        assertFalse(fuse.vetoSuspended());
    }

    @Test
    void a_fuse_that_was_never_armed_does_nothing() {
        TurnVetoFuse fuse = new TurnVetoFuse();

        for (int i = 0; i < 100; i++) assertFalse(fuse.tick(0, 0, true));
        assertFalse(fuse.vetoSuspended());
    }

    @Test
    void a_clear_disarms_everything() {
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, true);
        stationary(fuse, TurnVetoFuse.PROOF_TICKS);

        fuse.clear();
        assertFalse(fuse.vetoSuspended());
        assertFalse(stationary(fuse, TurnVetoFuse.PROOF_TICKS * 2),
            "a cleared fuse is unarmed, not merely un-suspended");
    }

    @Test
    void a_fresh_refusal_re_anchors_the_proof_window() {
        // A refusal made somewhere else is a different bet, and it gets its own ticks.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, true);
        stationary(fuse, TurnVetoFuse.PROOF_TICKS - 1);

        fuse.refused(50, 50, true);
        assertFalse(fuse.tick(50, 50, true), "the new anchor starts its window at zero");
    }

    @Test
    void a_refusal_with_nowhere_better_to_go_is_written_off_on_the_spot() {
        // The 2026-08-04 stutter. Mine-vs-walk had already answered "mine here" — that is
        // the only condition under which the barred ticks are censused as `why wedge` at
        // all — so the walk the refusal is spending a second on was never on offer. There
        // is nothing to wait six ticks to find out.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, false);

        assertTrue(fuse.vetoSuspended(), "no alternative on offer: take the cheap pass now");
    }

    @Test
    void a_refusal_with_nowhere_better_still_lifts_once_the_body_moves() {
        // The suspension is not a kill switch. Mining the cheap face creeps the body
        // forward, and the next face is judged on its own merits like any other.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, false);
        assertTrue(fuse.vetoSuspended());

        fuse.tick(2, 0, false);
        assertFalse(fuse.vetoSuspended(), "the body relocated: the veto is live again");
    }

    @Test
    void a_refusal_with_somewhere_to_go_still_earns_its_proof_window() {
        // The up-front test only short-circuits the case it can decide. When a denser
        // face IS on offer the bet is worth making, and the veto stays live while the
        // walk is given its ticks to pay off.
        TurnVetoFuse fuse = new TurnVetoFuse();
        fuse.refused(0, 0, true);

        assertFalse(fuse.vetoSuspended(), "a live alternative gets walked to, not written off");
        assertFalse(stationary(fuse, TurnVetoFuse.PROOF_TICKS - 1));
        assertTrue(fuse.tick(0, 0, true), "...and is written off only if it goes nowhere");
    }
}
