package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The 1x2-corridor regression, expressed as decisions.
 *
 * <p>Reported 2026-08-04: the miner bored a passage exactly its own gauge and nothing
 * else, for as long as a vertical brake was closed. The floor permission was answering two
 * different questions with one flag, so every vertical brake that closed descent also
 * deleted the whole low ring from the candidate set.
 */
class FloorScopePolicyTest {

    // ---------------------------------------------------------------- the sinking column

    @Test
    void the_block_under_the_feet_still_needs_the_descent_permission() {
        // This is the one block whose breaking actually lowers the player, so it stays
        // governed exactly as before — the depth cap and the layer dwell keep their teeth.
        assertFalse(FloorScopePolicy.mineable(false, true, 1, true));
        assertTrue(FloorScopePolicy.mineable(true, true, 1, true));
    }

    @Test
    void the_whole_own_column_needs_it_however_deep() {
        for (int depth = 1; depth <= 3; depth++) {
            assertFalse(FloorScopePolicy.mineable(false, true, depth, true),
                "own column at depth " + depth + " must obey the descent permission");
        }
    }

    // ------------------------------------------------------------------- the low ring

    @Test
    void the_ring_one_step_down_is_workable_with_descent_refused() {
        // The regression, in one assertion. A block at feet-1 beside the player does not
        // drop anybody — breaking it leaves the body standing exactly where it was — yet
        // the old single flag threw it out with the sinking column. That is what shrank the
        // workspace to feet..feet+3, and passage-first then collapsed THAT to feet..feet+1.
        assertTrue(FloorScopePolicy.mineable(false, false, 1, true));
    }

    @Test
    void a_refused_descent_still_bounds_how_deep_the_ring_goes() {
        // ...but only one step. Two layers down beside the body is a pit the miner would
        // have to climb out of, and a 2-block climb is exactly what ClimbPolicy refuses.
        // So the ring stops where a step-down stops being recoverable.
        assertFalse(FloorScopePolicy.mineable(false, false, 2, true));
        assertFalse(FloorScopePolicy.mineable(false, false, 3, true));
    }

    @Test
    void a_granted_descent_opens_the_ring_all_the_way_down() {
        // Nothing here may be STRICTER than the old flag: with the floor allowed the
        // candidate set must be exactly what it always was, or this "fix" is a throughput
        // regression wearing a bug fix's clothes.
        for (int depth = 1; depth <= 4; depth++) {
            assertTrue(FloorScopePolicy.mineable(true, false, depth, true),
                "granted descent must not be narrowed at depth " + depth);
            assertTrue(FloorScopePolicy.mineable(true, true, depth, true),
                "granted descent must not be narrowed in the column at depth " + depth);
        }
    }


    // ----------------------------------------------------------- the reach above the feet

    @Test
    void work_left_at_or_above_the_feet_shuts_the_deep_ring() {
        // Reported 2026-08-22: «SuperMiner модуль не должен копать на 7 ниже себя. он может
        // так сделать только если на том же y или выше больше нет блоков в радиусе от него.»
        // A granted descent used to be a blanket pass — its first line returned true for any
        // depth — so the only thing standing between the miner and a shaft was `range`.
        for (int depth = 2; depth <= 7; depth++) {
            assertFalse(FloorScopePolicy.mineable(true, false, depth, false),
                "depth " + depth + " must be refused while the reach still holds work above");
        }
    }

    @Test
    void work_left_at_or_above_the_feet_shuts_the_sinking_column() {
        // The shaft is not one deep decision, it is seven shallow ones: each step is the
        // player's own column at depth 1. Refusing that step is what stops the descent at
        // its first block rather than at its seventh.
        assertFalse(FloorScopePolicy.mineable(true, true, 1, false));
    }

    @Test
    void the_step_beside_the_body_survives_work_left_above() {
        // The rule is about the shaft, not about walking. A block one down and off the
        // column drops nobody, and refusing it is the 1x2-corridor regression again.
        assertTrue(FloorScopePolicy.mineable(true, false, 1, false));
    }

    @Test
    void an_empty_reach_above_hands_the_floor_back_untouched() {
        // The escape hatch, and the reason this cannot lock the miner in a worked-out pocket:
        // once nothing at or above the feet is left within reach, the floor is the only work
        // there is and the old permission applies verbatim.
        for (int depth = 1; depth <= 7; depth++) {
            assertTrue(FloorScopePolicy.mineable(true, false, depth, true),
                "an empty reach above must not narrow depth " + depth);
            assertTrue(FloorScopePolicy.mineable(true, true, depth, true),
                "an empty reach above must not narrow the column at depth " + depth);
        }
    }

    @Test
    void a_refused_descent_is_no_looser_when_the_reach_above_is_empty() {
        // upperClear opens the floor only where the descent permission already had; it is a
        // second lock on the same door, never a key to it.
        assertFalse(FloorScopePolicy.mineable(false, true, 1, true));
        assertFalse(FloorScopePolicy.mineable(false, false, 2, true));
    }

    @Test
    void the_step_depth_is_the_climb_the_miner_can_actually_make() {
        // Pinned to ClimbPolicy rather than to a 1 typed twice: if the miner ever learns to
        // mount two blocks, the ring may follow it down, and that has to be one edit.
        assertEquals(ClimbPolicy.MAX_CLIMB, FloorScopePolicy.STEP_DOWN_MAX);
    }
}
