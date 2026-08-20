package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalkReachPolicyTest {

    @Test
    void a_target_with_somewhere_to_stand_keeps_its_score() {
        assertEquals(6.0, WalkReachPolicy.adjust(6.0, true), 1e-9);
    }

    @Test
    void one_without_is_docked_the_whole_cluster_bonus_and_no_more() {
        // Soft on purpose. The penalty is exactly WalkTargetPolicy.CLUSTER_CAP, so an
        // unreachable mass is worth no more than an empty patch of ground -- but distance
        // still ranks it, and when nothing reachable is on offer it can still be chosen.
        // A hard refusal was the other option and was declined: an over-strict reach test
        // is how the 2026-07-09 descend-nearby-radius change locked the module up.
        assertEquals(6.0 - WalkTargetPolicy.CLUSTER_CAP,
            WalkReachPolicy.adjust(6.0, false), 1e-9);
        assertEquals(WalkTargetPolicy.CLUSTER_CAP, WalkReachPolicy.UNREACHED_PENALTY, 1e-9);
    }

    @Test
    void a_reachable_target_beats_an_unreachable_one_of_equal_quality() {
        assertTrue(WalkReachPolicy.adjust(4.0, true) > WalkReachPolicy.adjust(4.0, false));
    }

    @Test
    void a_much_nearer_unreachable_target_can_still_win() {
        // score = min(cluster, 8) - dist * 2, so eight blocks of distance is sixteen points.
        double near = WalkTargetPolicy.score(8, 2.0);    // unreachable but close
        double far  = WalkTargetPolicy.score(8, 10.0);   // reachable but far
        assertTrue(WalkReachPolicy.adjust(near, false) > WalkReachPolicy.adjust(far, true));
    }

    @Test
    void a_stand_spot_needs_room_for_the_body_and_ground_under_it() {
        assertTrue(WalkReachPolicy.standable(true, true, true));
        assertFalse(WalkReachPolicy.standable(false, true, true));   // feet in a wall
        assertFalse(WalkReachPolicy.standable(true, false, true));   // head in a wall
        assertFalse(WalkReachPolicy.standable(true, true, false));   // nothing to stand on
    }
}
