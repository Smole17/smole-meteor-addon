package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static ru.smole.addon.feature.superminer.AscentStepPolicy.Cell.*;

/**
 * The geometry of gaining a layer, expressed as decisions.
 *
 * <p>The miner descends freely and could not climb at all: its one climbing move is a jump
 * onto an existing one-block step, and in solid mass that step never exists. It has to be
 * carved — three cells cleared, one spared — and this is the arithmetic of that.
 */
class AscentStepPolicyTest {

    // ------------------------------------------------------------------ carvable

    @Test
    void a_solid_step_under_three_wanted_cells_is_carvable() {
        // The ordinary case in a mine face: the step is there, everything over it is ours.
        assertTrue(AscentStepPolicy.carvable(true, WANTED, WANTED, WANTED));
    }

    @Test
    void a_natural_step_costs_nothing_and_is_still_carvable() {
        // Cheapest ascent there is: the cells are already open, only the jump remains.
        assertTrue(AscentStepPolicy.carvable(true, CLEAR, CLEAR, CLEAR));
        assertEquals(0, AscentStepPolicy.remaining(CLEAR, CLEAR, CLEAR));
    }

    @Test
    void no_step_to_stand_on_is_never_carvable() {
        // Open air ahead: there is nothing to mount, whatever the cells above say.
        assertFalse(AscentStepPolicy.carvable(false, CLEAR, CLEAR, CLEAR));
        assertFalse(AscentStepPolicy.carvable(false, WANTED, WANTED, WANTED));
    }

    @Test
    void one_blocked_cell_kills_the_column_whichever_one_it_is() {
        // Bedrock, a WorldGuard-held rim block, anything outside the mine list that stops
        // the body: the column cannot be opened, so the tick must not commit to it.
        assertFalse(AscentStepPolicy.carvable(true, BLOCKED, WANTED, WANTED));
        assertFalse(AscentStepPolicy.carvable(true, WANTED, BLOCKED, WANTED));
        assertFalse(AscentStepPolicy.carvable(true, WANTED, WANTED, BLOCKED));
    }

    // ----------------------------------------------------------------- remaining

    @Test
    void remaining_counts_only_the_cells_that_still_need_breaking() {
        assertEquals(3, AscentStepPolicy.remaining(WANTED, WANTED, WANTED));
        assertEquals(2, AscentStepPolicy.remaining(CLEAR, WANTED, WANTED));
        assertEquals(1, AscentStepPolicy.remaining(CLEAR, CLEAR, WANTED));
        assertEquals(0, AscentStepPolicy.remaining(CLEAR, CLEAR, CLEAR));
    }

    @Test
    void remaining_never_exceeds_the_declared_cell_count() {
        assertEquals(AscentStepPolicy.CARVE_CELLS,
            AscentStepPolicy.remaining(WANTED, WANTED, WANTED));
    }

    // ------------------------------------------------------------------ trigger

    @Test
    void a_worked_out_body_slot_with_a_carvable_step_arms_the_ascent() {
        // The body slot — the cells at the feet and one above them — has been eaten through
        // while mass remains overhead. That is the moment climbing is the right move.
        assertTrue(AscentStepPolicy.ascendNow(0, 3, true));
        assertTrue(AscentStepPolicy.ascendNow(3, 3, true), "the threshold itself arms");
    }

    @Test
    void a_full_body_slot_outranks_climbing() {
        // Standing at a dense wall face: there is work at the miner's own working level, so
        // mine it. The count is deliberately NOT "everything at or below the feet" — that
        // includes the floor, the floor is always there, and the trigger could never arm.
        assertFalse(AscentStepPolicy.ascendNow(4, 3, true));
        assertFalse(AscentStepPolicy.ascendNow(40, 3, true));
    }

    @Test
    void an_uncarvable_column_refuses_at_any_count() {
        // Nowhere to go up means the trigger must not arm — a commitment with no column
        // is the dead-trigger failure mode both predecessors died of, made observable.
        assertFalse(AscentStepPolicy.ascendNow(0, 3, false));
    }

    // ---------------------------------------------------------------- stillAhead

    @Test
    void the_frozen_step_holds_while_it_is_orthogonally_adjacent_at_feet_level() {
        // All four horizontal directions are the same climb; nothing here may prefer an axis.
        assertTrue(AscentStepPolicy.stillAhead(1, 0, 0));
        assertTrue(AscentStepPolicy.stillAhead(-1, 0, 0));
        assertTrue(AscentStepPolicy.stillAhead(0, 0, 1));
        assertTrue(AscentStepPolicy.stillAhead(0, 0, -1));
    }

    @Test
    void a_step_on_another_layer_is_not_a_step_any_more() {
        // The body was carried a layer by its own hop, or dropped one. A cell one above the
        // feet is not something to climb onto and one below is the floor — keeping the
        // commitment through either would aim the jump at a cell it cannot use.
        assertFalse(AscentStepPolicy.stillAhead(1, 1, 0));
        assertFalse(AscentStepPolicy.stillAhead(1, -1, 0));
        assertFalse(AscentStepPolicy.stillAhead(0, 1, 1));
    }

    @Test
    void standing_in_the_step_cell_drops_the_commitment() {
        // Manhattan 0: the body drifted onto the column it meant to climb. There is no
        // bearing to the step from inside it (WalkSteerPolicy#bearingOf would return NaN).
        assertFalse(AscentStepPolicy.stillAhead(0, 0, 0));
    }

    @Test
    void a_two_away_or_diagonal_step_drops_the_commitment() {
        // The creep is shoved off its column constantly. A diagonal is Manhattan 2 and is
        // refused for the same reason a straight two-away cell is: the hop model is aimed at
        // ONE adjacent cell, and steering at anything else carries the body past the step.
        assertFalse(AscentStepPolicy.stillAhead(2, 0, 0));
        assertFalse(AscentStepPolicy.stillAhead(0, 0, -2));
        assertFalse(AscentStepPolicy.stillAhead(1, 0, 1));
        assertFalse(AscentStepPolicy.stillAhead(-1, 0, 1));
    }

    // ---------------------------------------------------------------- state word

    @Test
    void a_committed_carve_reports_how_much_of_it_is_left() {
        // `c n/3` is what a working carve looks like counting down; the denominator is the
        // declared cell count so the token cannot drift from the geometry.
        assertEquals("c 3/3", AscentStepPolicy.stateWord(true, 3, false, AscentStepPolicy.OFF));
        assertEquals("c 2/3", AscentStepPolicy.stateWord(true, 2, false, AscentStepPolicy.OFF));
        assertEquals("c 1/3", AscentStepPolicy.stateWord(true, 1, false, AscentStepPolicy.OFF));
    }

    @Test
    void a_finished_carve_reports_the_hop() {
        // Zero cells left means the world is ready and only the jump is outstanding —
        // `hop` with `up` staying at 0 is the signature of "carves fine, cannot climb".
        assertEquals(AscentStepPolicy.HOP,
            AscentStepPolicy.stateWord(true, 0, false, AscentStepPolicy.OFF));
    }

    @Test
    void a_commitment_outranks_every_silent_cause() {
        // The governor names a silent cause on paths that also clear the carve, so a stale
        // reason must never be able to mask a live commitment.
        assertEquals("c 2/3",
            AscentStepPolicy.stateWord(true, 2, true, AscentStepPolicy.OFF_DWELL));
        assertEquals(AscentStepPolicy.HOP,
            AscentStepPolicy.stateWord(true, 0, true, AscentStepPolicy.OFF_WORK));
    }

    @Test
    void an_armed_trigger_with_no_carvable_column_reports_arm() {
        // The one distinction the readout exists for: "fired and found nowhere to go" is a
        // different bug, with a different fix, from "never fired at all".
        assertEquals(AscentStepPolicy.ARM,
            AscentStepPolicy.stateWord(false, 0, true, AscentStepPolicy.OFF));
        assertEquals(AscentStepPolicy.ARM,
            AscentStepPolicy.stateWord(false, 0, true, AscentStepPolicy.OFF_WORK));
    }

    @Test
    void every_silent_cause_reaches_the_readout_under_its_own_name() {
        // The defect this pins: `off` used to be produced by three separate live paths — no
        // player/world, the trigger count not being met, and the stale-column drop — while
        // the javadoc claimed it meant only the first. The count-not-met path dominates every
        // window, so a healthy, correctly paced session was indistinguishable from a dead
        // trigger. Each cause must survive to the token intact.
        for (String reason : new String[] {
                AscentStepPolicy.OFF, AscentStepPolicy.OFF_CFG, AscentStepPolicy.OFF_STATE,
                AscentStepPolicy.OFF_DWELL, AscentStepPolicy.OFF_CREEP,
                AscentStepPolicy.OFF_WORK, AscentStepPolicy.OFF_DRIFT,
                AscentStepPolicy.COOL }) {
            assertEquals(reason, AscentStepPolicy.stateWord(false, 0, false, reason),
                "silent cause must reach the readout unchanged");
        }
    }

    @Test
    void the_eleven_words_are_eleven_distinct_words() {
        // A vocabulary with a collision in it is a vocabulary with a blind spot. Every word
        // the token can print, produced through stateWord exactly as the governor produces
        // it, and all of them different.
        Set<String> words = new HashSet<>();
        for (String reason : new String[] {
                AscentStepPolicy.OFF, AscentStepPolicy.OFF_CFG, AscentStepPolicy.OFF_STATE,
                AscentStepPolicy.OFF_DWELL, AscentStepPolicy.OFF_CREEP,
                AscentStepPolicy.OFF_WORK, AscentStepPolicy.OFF_DRIFT,
                AscentStepPolicy.COOL }) {
            words.add(AscentStepPolicy.stateWord(false, 0, false, reason));
        }
        words.add(AscentStepPolicy.stateWord(false, 0, true, AscentStepPolicy.OFF));  // arm
        words.add(AscentStepPolicy.stateWord(true, 1, false, AscentStepPolicy.OFF));  // c 1/3
        words.add(AscentStepPolicy.stateWord(true, 0, false, AscentStepPolicy.OFF));  // hop
        assertEquals(11, words.size(), "every asc word must be producible and distinct");
    }
}
