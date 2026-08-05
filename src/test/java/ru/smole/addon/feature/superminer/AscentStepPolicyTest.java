package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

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
    void a_thinned_out_lower_layer_with_a_carvable_step_arms_the_ascent() {
        assertTrue(AscentStepPolicy.ascendNow(0, 3, true));
        assertTrue(AscentStepPolicy.ascendNow(3, 3, true), "the threshold itself arms");
    }

    @Test
    void work_still_within_reach_at_or_below_the_feet_outranks_climbing() {
        // The mirror of the descent trigger: you leave a layer when it has thinned to a
        // scatter, not while there is a face in front of you.
        assertFalse(AscentStepPolicy.ascendNow(4, 3, true));
        assertFalse(AscentStepPolicy.ascendNow(40, 3, true));
    }

    @Test
    void an_uncarvable_column_refuses_at_any_count() {
        // Nowhere to go up means the trigger must not arm — a commitment with no column
        // is the dead-trigger failure mode both predecessors died of, made observable.
        assertFalse(AscentStepPolicy.ascendNow(0, 3, false));
    }
}
