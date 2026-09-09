package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.smole.addon.feature.foraging.ChopStallPolicy.Verdict;

class ChopStallPolicyTest {

    private static final long CHOP = 15_000L;
    private static final long APPROACH = 45_000L;

    @Test
    void nothing_committed_never_stalls() {
        ChopStallPolicy p = new ChopStallPolicy();
        assertFalse(p.committed());
        assertEquals(Verdict.NONE, p.verdict(1_000_000L, true, CHOP, APPROACH));
    }

    @Test
    void a_tree_never_reached_times_out_on_the_approach_clock() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        assertTrue(p.committed());
        assertEquals(Verdict.NONE, p.verdict(APPROACH - 1, false, CHOP, APPROACH));
        assertEquals(Verdict.APPROACH_TIMEOUT, p.verdict(APPROACH, false, CHOP, APPROACH));
    }

    @Test
    void chopping_without_progress_stalls_on_the_chop_clock() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(10_000L);
        assertEquals(Verdict.NONE, p.verdict(10_000L + CHOP - 1, true, CHOP, APPROACH));
        assertEquals(Verdict.CHOP_STALL, p.verdict(10_000L + CHOP, true, CHOP, APPROACH));
    }

    @Test
    void progress_resets_the_chop_clock() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(10_000L);
        p.progress(20_000L);
        assertEquals(Verdict.NONE, p.verdict(20_000L + CHOP - 1, true, CHOP, APPROACH));
        assertEquals(Verdict.CHOP_STALL, p.verdict(20_000L + CHOP, true, CHOP, APPROACH));
    }

    @Test
    void reaching_the_tree_stops_the_approach_clock() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(APPROACH - 1);
        assertEquals(Verdict.NONE, p.verdict(APPROACH + 1, true, CHOP, APPROACH));
    }

    @Test
    void walking_away_after_chopping_restarts_the_approach_clock_from_the_last_chop() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(10_000L);
        assertEquals(Verdict.NONE, p.verdict(10_000L + APPROACH - 1, false, CHOP, APPROACH));
        assertEquals(Verdict.APPROACH_TIMEOUT, p.verdict(10_000L + APPROACH, false, CHOP, APPROACH));
    }

    @Test
    void release_and_recommit_start_fresh() {
        ChopStallPolicy p = new ChopStallPolicy();
        p.commit(0L);
        p.chopping(5_000L);
        p.release();
        assertFalse(p.committed());
        assertEquals(Verdict.NONE, p.verdict(1_000_000L, true, CHOP, APPROACH));
        p.commit(1_000_000L);
        assertEquals(Verdict.NONE, p.verdict(1_000_000L + APPROACH - 1, false, CHOP, APPROACH));
    }
}
