package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The ledger behind two rules that both hinge on "how often lately": promoting a
 * Pause to a Disable when the same client keeps getting probed, and disarming the
 * chat trigger when it turns out to match a routine server broadcast.
 */
class FailsafeHistoryTest {

    private static final long WINDOW = 10_000L;

    @Test
    void an_empty_ledger_counts_nothing() {
        assertEquals(0, new FailsafeHistory().countWithin(WINDOW, 5_000L));
    }

    @Test
    void entries_inside_the_window_are_counted() {
        FailsafeHistory h = new FailsafeHistory();
        h.record(1_000L);
        h.record(2_000L);
        h.record(3_000L);
        assertEquals(3, h.countWithin(WINDOW, 5_000L));
    }

    @Test
    void entries_older_than_the_window_fall_out() {
        FailsafeHistory h = new FailsafeHistory();
        h.record(1_000L);
        h.record(2_000L);
        h.record(30_000L);
        assertEquals(1, h.countWithin(WINDOW, 35_000L),
            "only the 30s entry is inside a 10s window ending at 35s");
    }

    @Test
    void an_entry_exactly_on_the_window_edge_still_counts() {
        // The boundary has to be decided one way and stay decided: an escalation
        // that flickers on a millisecond is worse than either answer.
        FailsafeHistory h = new FailsafeHistory();
        h.record(5_000L);
        assertEquals(1, h.countWithin(WINDOW, 15_000L));
        assertEquals(0, h.countWithin(WINDOW, 15_001L));
    }

    @Test
    void a_zero_window_counts_only_this_instant() {
        FailsafeHistory h = new FailsafeHistory();
        h.record(5_000L);
        assertEquals(1, h.countWithin(0L, 5_000L));
        assertEquals(0, h.countWithin(0L, 5_001L));
    }

    @Test
    void reset_empties_it() {
        FailsafeHistory h = new FailsafeHistory();
        h.record(1_000L);
        h.reset();
        assertEquals(0, h.countWithin(WINDOW, 1_000L));
    }

    @Test
    void the_ledger_does_not_grow_without_bound() {
        // A session runs for hours; a detector that fires in a loop must not turn
        // the ledger into a leak.
        FailsafeHistory h = new FailsafeHistory();
        for (int i = 0; i < 10_000; i++) h.record(i);
        assertEquals(FailsafeHistory.MAX_ENTRIES, h.size());
    }
}
