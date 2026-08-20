package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BreakSettlePolicyTest {

    @Test
    void a_budget_of_zero_or_less_is_off() {
        assertFalse(BreakSettlePolicy.outrunsHead(90, 15, 0));
        assertFalse(BreakSettlePolicy.outrunsHead(90, 15, -1));
    }

    @Test
    void a_target_the_head_reaches_inside_the_budget_is_allowed() {
        // 30 degrees away at 15 degrees a tick is two ticks; a budget of three covers it.
        assertFalse(BreakSettlePolicy.outrunsHead(30, 15, 3));
    }

    @Test
    void a_target_further_than_the_head_can_travel_is_refused() {
        // 90 degrees at 15 a tick is six ticks — the block would come off four ticks before
        // the crosshair got there, which is the thing being reported from the seat.
        assertTrue(BreakSettlePolicy.outrunsHead(90, 15, 3));
    }

    @Test
    void the_boundary_is_inclusive() {
        assertFalse(BreakSettlePolicy.outrunsHead(45, 15, 3));
        assertTrue(BreakSettlePolicy.outrunsHead(45.01, 15, 3));
    }

    @Test
    void a_head_that_is_not_moving_is_the_cones_problem_and_not_this_ones() {
        // With the head still, no amount of waiting brings the crosshair anywhere, so refusing
        // here would just be a second cone with a worse name — and it would refuse every named
        // break on every tick the glide pauses. Whether an off-axis block may be taken at all
        // is BreakAimConePolicy's question; this one only stops the break out-running a head
        // that IS on its way.
        assertFalse(BreakSettlePolicy.outrunsHead(90, 0, 3));
        assertFalse(BreakSettlePolicy.outrunsHead(90, -1, 3));
    }

    @Test
    void a_target_dead_ahead_is_never_refused() {
        assertFalse(BreakSettlePolicy.outrunsHead(0, 1, 1));
    }
}
