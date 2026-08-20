package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LadderRoutePolicyTest {

    @Test
    void a_climbable_neighbour_that_rises_is_a_route() {
        assertTrue(LadderRoutePolicy.viable(true, 3, true));
    }

    @Test
    void a_neighbour_that_is_not_climbable_is_not_a_route() {
        assertFalse(LadderRoutePolicy.viable(false, 3, true));
    }

    @Test
    void a_climbable_that_does_not_rise_lifts_nothing() {
        // A single ladder block level with the feet is a wall decoration, not a way up.
        assertFalse(LadderRoutePolicy.viable(true, 0, true));
    }

    @Test
    void the_rise_must_clear_a_whole_layer() {
        // The climb exists to gain a layer. One block of ladder puts the feet where the head
        // already was and the body would sink straight back down it — vanilla clamps to
        // -0.15/tick the moment nothing presses in. See LadderSlidePolicy.
        assertFalse(LadderRoutePolicy.viable(true, LadderRoutePolicy.MIN_RISE - 1, true));
        assertTrue(LadderRoutePolicy.viable(true, LadderRoutePolicy.MIN_RISE, true));
    }

    @Test
    void a_ladder_with_nowhere_to_stand_at_the_top_is_refused() {
        // Riding to the top of a shaft with no floor to step onto ends with the body hanging
        // on the ladder, which is the stance that mines at a fifth speed and the one
        // GroundingPolicy then has to undo.
        assertFalse(LadderRoutePolicy.viable(true, 5, false));
    }

    // --- choosing among the four neighbours --------------------------------

    @Test
    void the_first_viable_neighbour_wins() {
        // Same tie-break as AscentRoutePolicy#bestRoute: the candidates arrive nearest the
        // body's own facing first, so taking the earliest is what stops a climb turning the
        // head for nothing.
        assertEquals(1, LadderRoutePolicy.best(new boolean[] {false, true, true, false}));
    }

    @Test
    void no_viable_neighbour_answers_minus_one() {
        assertEquals(-1, LadderRoutePolicy.best(new boolean[] {false, false, false, false}));
    }

    @Test
    void an_empty_candidate_set_answers_minus_one() {
        assertEquals(-1, LadderRoutePolicy.best(new boolean[0]));
    }

    // --- protecting the rungs ---------------------------------------------

    @Test
    void every_rung_of_the_committed_run_is_protected() {
        // The sweep treats a ladder as ordinary mass (hardness 0.4, and the default list mode
        // is an empty blacklist), so without this it eats the rungs it is about to ride.
        for (int y = 64; y <= 67; y++) {
            assertTrue(LadderRoutePolicy.onRungs(10, 64, 20, 67, 10, y, 20),
                "y=" + y + " is part of the run");
        }
    }

    @Test
    void a_block_above_the_run_is_ordinary_work_again() {
        assertFalse(LadderRoutePolicy.onRungs(10, 64, 20, 67, 10, 68, 20));
    }

    @Test
    void a_block_below_the_step_is_not_the_climbs_business() {
        assertFalse(LadderRoutePolicy.onRungs(10, 64, 20, 67, 10, 63, 20));
    }

    @Test
    void the_neighbouring_column_is_never_protected() {
        assertFalse(LadderRoutePolicy.onRungs(10, 64, 20, 67, 11, 65, 20));
        assertFalse(LadderRoutePolicy.onRungs(10, 64, 20, 67, 10, 65, 21));
    }
}
