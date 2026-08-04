package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MineGateTest {

    private static int[] counts() {
        return new int[MineGate.values().length];
    }

    // --- classify -----------------------------------------------------------

    @Test
    void handing_back_to_mining_is_not_a_refusal() {
        assertEquals(MineGate.ENTERED, MineGate.classify(true, true, false, true));
        assertFalse(MineGate.ENTERED.refused());
    }

    @Test
    void nothing_in_reach_is_the_plain_trek() {
        assertEquals(MineGate.NO_REACHABLE, MineGate.classify(false, false, false, false));
        assertTrue(MineGate.NO_REACHABLE.refused());
    }

    @Test
    void a_reachable_block_passed_over_for_a_denser_mass_is_the_walk_choice() {
        assertEquals(MineGate.WALK_WINS, MineGate.classify(true, false, false, false));
    }

    /**
     * The split the 2026-08-03 log could not make: mine-vs-walk said "mine here"
     * and MINING was still refused. That is a candidate-pool veto
     * (collectAimCandidates filters findBestReachableBlock does not apply), and it
     * leaves the miner standing on a stand spot until the 3s no-progress clock
     * abandons the cluster.
     */
    @Test
    void mine_wins_but_the_pool_is_empty_is_its_own_reason() {
        assertEquals(MineGate.NO_CANDIDATE, MineGate.classify(true, true, false, false));
    }

    @Test
    void the_wedge_escape_outranks_the_empty_pool_because_it_short_circuits_it() {
        assertEquals(MineGate.WEDGE, MineGate.classify(true, true, true, false));
        assertEquals(MineGate.WEDGE, MineGate.classify(true, true, true, true));
    }

    /** mine-vs-walk cannot say "mine" without a reachable block, but a caller that
     *  passes the pair inconsistently must still get a usable reason, not a lie. */
    @Test
    void an_inconsistent_pair_reports_the_missing_reach() {
        assertEquals(MineGate.NO_REACHABLE, MineGate.classify(false, true, false, true));
    }

    // --- census -------------------------------------------------------------

    @Test
    void empty_census_renders_as_dash() {
        assertEquals("-", MineGate.census(counts()));
    }

    @Test
    void entered_ticks_are_not_refusals_and_stay_out_of_the_census() {
        int[] c = counts();
        c[MineGate.ENTERED.ordinal()] = 19;

        assertEquals("-", MineGate.census(c));
    }

    @Test
    void biggest_reason_is_read_first() {
        int[] c = counts();
        c[MineGate.NO_REACHABLE.ordinal()] = 4;
        c[MineGate.NO_CANDIDATE.ordinal()] = 17;

        assertEquals("nocand 17 nr 4", MineGate.census(c));
    }

    @Test
    void ties_break_by_declaration_order_so_the_render_is_stable() {
        int[] c = counts();
        c[MineGate.WALK_WINS.ordinal()] = 6;
        c[MineGate.NO_REACHABLE.ordinal()] = 6;

        assertEquals("nr 6 walk 6", MineGate.census(c));
    }

    @Test
    void a_short_or_null_array_degrades_instead_of_throwing() {
        assertEquals("-", MineGate.census(null));
        assertEquals("-", MineGate.census(new int[2]));
    }
}
