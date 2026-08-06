package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BreakthroughPolicyTest {

    // ---- the rule the field report asked for ---------------------------------

    @Test
    void a_dead_end_with_budget_may_open_a_door() {
        // «он скипает блок который ему мешает и не ломает» — the whole point.
        assertTrue(BreakthroughPolicy.mayOpen(true, 0));
    }

    @Test
    void an_ordinary_tick_never_opens_a_door() {
        // Agreed scope: the breakthrough lives ONLY in a dead end. With work in
        // reach the miner must behave exactly as it did before this feature.
        assertFalse(BreakthroughPolicy.mayOpen(false, 0));
        assertFalse(BreakthroughPolicy.mayOpen(false, BreakthroughPolicy.DOOR_BUDGET - 1));
    }

    // ---- the cap that makes this safe to ship unconditionally -----------------

    @Test
    void the_budget_is_three_doors() {
        assertEquals(3, BreakthroughPolicy.DOOR_BUDGET);
    }

    @Test
    void a_spent_budget_stops_the_breakthrough() {
        assertTrue(BreakthroughPolicy.mayOpen(true, BreakthroughPolicy.DOOR_BUDGET - 1));
        assertFalse(BreakthroughPolicy.mayOpen(true, BreakthroughPolicy.DOOR_BUDGET));
    }

    @Test
    void three_doors_and_no_ore_ends_the_episode() {
        // Punch, punch, punch, find nothing — walk away like before. This is the
        // sequence that guarantees a tunnel longer than three blocks is impossible.
        int opened = 0;
        for (int i = 0; i < BreakthroughPolicy.DOOR_BUDGET; i++) {
            assertTrue(BreakthroughPolicy.mayOpen(true, opened));
            opened = BreakthroughPolicy.afterDoorBroke(opened);
        }
        assertFalse(BreakthroughPolicy.mayOpen(true, opened));
    }

    // ---- refill: a door is not progress, ore is -------------------------------

    @Test
    void a_broken_door_never_refills_the_budget() {
        // The single rule that replaces a cooldown timer. If a door refilled, the
        // miner would tunnel forever one door at a time.
        int opened = BreakthroughPolicy.afterDoorBroke(0);
        assertEquals(1, opened);
        assertEquals(2, BreakthroughPolicy.afterDoorBroke(opened));
    }

    @Test
    void a_genuine_break_refills_the_budget() {
        // Punched through to the ore and broke it: the episode succeeded, so the
        // next pocket gets its own three doors.
        assertEquals(0, BreakthroughPolicy.afterGenuineBreak());
        assertTrue(BreakthroughPolicy.mayOpen(true, BreakthroughPolicy.afterGenuineBreak()));
    }

    @Test
    void the_counter_never_runs_past_the_budget() {
        // afterDoorBroke is called from a per-tick break watch; a duplicate call must
        // not push the counter somewhere mayOpen's comparison stops describing.
        int opened = BreakthroughPolicy.DOOR_BUDGET;
        assertEquals(BreakthroughPolicy.DOOR_BUDGET, BreakthroughPolicy.afterDoorBroke(opened));
    }
}
