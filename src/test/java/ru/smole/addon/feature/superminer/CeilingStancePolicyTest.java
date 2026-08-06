package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CeilingStancePolicyTest {

    // ---- engages: which aims are the stance's business ----------------------

    @Test
    void an_aim_above_the_body_slot_engages_the_stance() {
        assertTrue(CeilingStancePolicy.engages(2));
        assertTrue(CeilingStancePolicy.engages(3));
    }

    @Test
    void the_body_slot_and_the_floor_belong_to_the_creep_and_the_dig_down_stance() {
        assertFalse(CeilingStancePolicy.engages(1));
        assertFalse(CeilingStancePolicy.engages(0));
        assertFalse(CeilingStancePolicy.engages(-1));
    }

    @Test
    void the_engage_boundary_is_the_creep_probe_band() {
        // "Above the body's own 1x2 slot" is one question, asked once.
        assertTrue(CeilingStancePolicy.engages(CreepProbePolicy.OVERHEAD_MIN));
        assertFalse(CeilingStancePolicy.engages(CreepProbePolicy.OVERHEAD_MIN - 1));
    }

    // ---- underneath: the stop condition -------------------------------------

    @Test
    void the_own_column_is_underneath() {
        assertTrue(CeilingStancePolicy.underneath(10, -4, 10, -4));
    }

    @Test
    void a_neighbour_column_is_not_underneath_however_close_it_is() {
        // The regression this whole change is about: the old rule stopped the body
        // at a DISTANCE (CeilingReachPolicy.OVERHEAD_HORIZ_MAX = 2.0), which reads
        // "close enough to look at" and was used to mean "close enough to stand
        // under". One column over is under a metre away and is still not under it.
        assertFalse(CeilingStancePolicy.underneath(11, -4, 10, -4));
        assertFalse(CeilingStancePolicy.underneath(10, -3, 10, -4));
        assertFalse(CeilingStancePolicy.underneath(11, -3, 10, -4));
        assertFalse(CeilingStancePolicy.underneath(12, -4, 10, -4));
    }

    @Test
    void underneath_is_a_column_test_and_carries_no_height_term() {
        // Same x/z answers the same way whatever the caller's block is doing
        // vertically — the height question is engages()'s, and keeping the two
        // apart is what stops a single constant answering both again.
        assertTrue(CeilingStancePolicy.underneath(0, 0, 0, 0));
        assertFalse(CeilingStancePolicy.underneath(0, 1, 0, 0));
    }

    // ---- stateWord: no refusal may be silent --------------------------------

    @Test
    void every_guard_has_its_own_word() {
        assertEquals(CeilingStancePolicy.OFF_CFG,
            CeilingStancePolicy.stateWord(false, true, false, true, false, true));
        assertEquals(CeilingStancePolicy.OFF_AIM,
            CeilingStancePolicy.stateWord(true, false, false, true, false, true));
        assertEquals(CeilingStancePolicy.OFF_CARVE,
            CeilingStancePolicy.stateWord(true, true, true, true, false, true));
        assertEquals(CeilingStancePolicy.OFF_NONE,
            CeilingStancePolicy.stateWord(true, true, false, false, false, true));
        assertEquals(CeilingStancePolicy.UNDER,
            CeilingStancePolicy.stateWord(true, true, false, true, true, true));
        assertEquals(CeilingStancePolicy.OFF_FOOT,
            CeilingStancePolicy.stateWord(true, true, false, true, false, false));
        assertEquals(CeilingStancePolicy.WALK,
            CeilingStancePolicy.stateWord(true, true, false, true, false, true));
    }

    @Test
    void under_outranks_the_footing_refusal() {
        // A body already under its goal has nowhere to step, so a footing refusal
        // there would name a guard that never fired. Same requirement
        // VerticalChoicePolicy.refusalWord carries.
        assertEquals(CeilingStancePolicy.UNDER,
            CeilingStancePolicy.stateWord(true, true, false, true, true, false));
    }

    @Test
    void a_committed_carve_outranks_every_goal_the_stance_could_have() {
        // Two of a carve's three cells sit at feet+2, so this stance engages on them —
        // and on the headroom cell, which is the OWN column, it would engage as UNDER
        // and stand the body down. tickStepHop takes off on the creep's forward press,
        // so standing down there is how a climb loses its horizontal velocity.
        assertEquals(CeilingStancePolicy.OFF_CARVE,
            CeilingStancePolicy.stateWord(true, true, true, true, true, true));
        assertEquals(CeilingStancePolicy.OFF_CARVE,
            CeilingStancePolicy.stateWord(true, true, true, false, false, false));
    }

    @Test
    void the_guard_order_holds_over_the_whole_input_space() {
        // Sweep every combination and assert the word is the FIRST failing guard in
        // the driver's own order, not merely a word consistent with the inputs.
        for (int bits = 0; bits < 64; bits++) {
            boolean enabled = (bits & 1) != 0;
            boolean aimOverhead = (bits & 2) != 0;
            boolean carving = (bits & 4) != 0;
            boolean haveGoal = (bits & 8) != 0;
            boolean under = (bits & 16) != 0;
            boolean footed = (bits & 32) != 0;

            String expected;
            if (!enabled) expected = CeilingStancePolicy.OFF_CFG;
            else if (!aimOverhead) expected = CeilingStancePolicy.OFF_AIM;
            else if (carving) expected = CeilingStancePolicy.OFF_CARVE;
            else if (!haveGoal) expected = CeilingStancePolicy.OFF_NONE;
            else if (under) expected = CeilingStancePolicy.UNDER;
            else if (!footed) expected = CeilingStancePolicy.OFF_FOOT;
            else expected = CeilingStancePolicy.WALK;

            assertEquals(expected,
                CeilingStancePolicy.stateWord(enabled, aimOverhead, carving, haveGoal, under, footed),
                "bits=" + bits);
        }
    }
}
