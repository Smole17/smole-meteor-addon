package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SweepAbandonPolicyTest {

    @Test
    void mines_in_place_when_the_far_mass_is_only_a_crumb_cluster() {
        // The reported bug, in one decision: the miner stands next to 3 reachable
        // blocks and a "denser mass" of 3 sits across the room. WalkTargetPolicy
        // calls that mass viable (MIN_VIABLE_CLUSTER == 3), and the old gate
        // abandoned on viability alone — trek, mine two, trek again, 0 BPS.
        assertTrue(WalkTargetPolicy.viable(3), "premise: 3 clears the straggler floor");

        assertFalse(SweepAbandonPolicy.abandon(4, 3));
    }

    @Test
    void walks_to_a_real_face_past_a_stray_block() {
        // A solid wall plane fills ~25 of the 125 cells; the stray block behind the
        // player has almost nothing around it. Abandoning is a big win here and the
        // gate must keep allowing it.
        assertTrue(SweepAbandonPolicy.abandon(2, 25));
    }

    @Test
    void refuses_to_trade_a_good_face_for_a_marginally_better_one() {
        // Both sides are real faces: walking buys ~30% more density and costs the
        // whole trek at 0 BPS. Mine where we stand.
        assertFalse(SweepAbandonPolicy.abandon(20, 26));
    }

    @Test
    void dense_face_floor_is_absolute_even_with_nothing_in_reach() {
        // hereCluster == 1 makes any ratio pass, so the floor is the only thing
        // standing between "one lone block over there" and another dead trek.
        assertFalse(SweepAbandonPolicy.abandon(1, SweepAbandonPolicy.DENSE_FACE_CLUSTER - 1));
        assertTrue(SweepAbandonPolicy.abandon(1, SweepAbandonPolicy.DENSE_FACE_CLUSTER));
    }

    @Test
    void ratio_boundary_is_inclusive() {
        assertTrue(SweepAbandonPolicy.abandon(10, 20));
        assertFalse(SweepAbandonPolicy.abandon(10, 19));
    }

    @Test
    void empty_neighbourhoods_never_abandon() {
        assertFalse(SweepAbandonPolicy.abandon(0, 0));
        assertFalse(SweepAbandonPolicy.abandon(5, 0));
    }
}
