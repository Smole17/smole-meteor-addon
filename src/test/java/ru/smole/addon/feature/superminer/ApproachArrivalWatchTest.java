package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApproachArrivalWatchTest {

    /** Two arbitrary but distinct packed stand spots. */
    private static final long SPOT_A = 1234L;
    private static final long SPOT_B = 5678L;

    private static boolean runFor(ApproachArrivalWatch w, long spot, int ticks) {
        boolean fired = false;
        for (int i = 0; i < ticks; i++) fired |= w.arrived(spot);
        return fired;
    }

    // ---- the regression this class exists for --------------------------------

    @Test
    void a_walk_that_cannot_move_is_written_off_far_sooner_than_the_no_progress_clock() {
        // 2026-08-06, 21:54:50-53: `wlk dir 21`, `froze 21`, `why nocand 21
        // <minecraft:tnt floor @ +0,-1,+0>` for three consecutive windows — 62 ticks
        // standing on the stand spot of a target the depth cap forbids mining, ended
        // only by checkNoProgress. This must fire an order of magnitude sooner.
        ApproachArrivalWatch watch = new ApproachArrivalWatch();
        assertTrue(runFor(watch, SPOT_A, 62));
        assertTrue(ApproachArrivalWatch.CONFIRM_TICKS < 60,
            "must beat WALKING_STUCK_THRESHOLD, or it changes nothing");
    }

    @Test
    void it_fires_exactly_on_the_confirm_tick() {
        ApproachArrivalWatch watch = new ApproachArrivalWatch();
        for (int i = 1; i < ApproachArrivalWatch.CONFIRM_TICKS; i++) {
            assertFalse(watch.arrived(SPOT_A), "fired early on tick " + i);
        }
        assertTrue(watch.arrived(SPOT_A));
    }

    // ---- it must not fire on a transient -------------------------------------

    @Test
    void one_refused_tick_never_writes_off_a_cluster() {
        // A single tick of `dwelling`, a stale scan set, a wedge latch about to
        // expire: standing still for one tick is not an exhausted approach.
        assertFalse(new ApproachArrivalWatch().arrived(SPOT_A));
    }

    @Test
    void a_tick_that_is_not_arrived_restarts_the_audit() {
        ApproachArrivalWatch watch = new ApproachArrivalWatch();
        runFor(watch, SPOT_A, ApproachArrivalWatch.CONFIRM_TICKS - 1);
        watch.clear();                       // the body moved / MINING was entered
        assertFalse(runFor(watch, SPOT_A, ApproachArrivalWatch.CONFIRM_TICKS - 1));
    }

    // ---- a new approach is a new audit ---------------------------------------

    @Test
    void a_different_stand_spot_restarts_the_run() {
        // Keyed on the spot, not just on the caller remembering to clear(): the walk
        // target is re-nominated every 40 ticks and a run carried across two different
        // approaches would write off a cluster this one never stood on.
        ApproachArrivalWatch watch = new ApproachArrivalWatch();
        runFor(watch, SPOT_A, ApproachArrivalWatch.CONFIRM_TICKS - 1);
        assertFalse(watch.arrived(SPOT_B));
        assertFalse(runFor(watch, SPOT_B, ApproachArrivalWatch.CONFIRM_TICKS - 2));
        assertTrue(watch.arrived(SPOT_B));
    }

    @Test
    void the_run_does_not_saturate_across_a_write_off() {
        // The saturating-counter trap: a counter that keeps climbing past its
        // threshold fires on every subsequent tick and writes off a cluster a second.
        ApproachArrivalWatch watch = new ApproachArrivalWatch();
        assertTrue(runFor(watch, SPOT_A, ApproachArrivalWatch.CONFIRM_TICKS));
        assertFalse(watch.arrived(SPOT_A), "re-fired on the tick after writing off");
    }

    // ---- reporting ------------------------------------------------------------

    @Test
    void the_run_length_is_readable_for_the_diagnostics_line() {
        ApproachArrivalWatch watch = new ApproachArrivalWatch();
        assertEquals(0, watch.run());
        watch.arrived(SPOT_A);
        watch.arrived(SPOT_A);
        assertEquals(2, watch.run());
        watch.clear();
        assertEquals(0, watch.run());
    }
}
