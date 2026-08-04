package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalkProgressPolicyTest {

    @Test
    void identical_destination_is_the_same_approach() {
        assertTrue(WalkProgressPolicy.sameApproach(10, 64, 10, 10, 64, 10));
    }

    @Test
    void neighbour_of_the_same_cluster_is_the_same_approach() {
        // The rescan re-nominating an adjacent block of the cluster it already
        // walks to must NOT re-arm the give-up clock.
        assertTrue(WalkProgressPolicy.sameApproach(10, 64, 10, 11, 65, 12));
    }

    @Test
    void a_hop_sized_vertical_wobble_is_the_same_approach() {
        // A jump moves the eye ~1.25 blocks, which reshuffles the distance-weighted
        // scoring; the destination it hands back is still the same approach.
        assertTrue(WalkProgressPolicy.sameApproach(10, 64, 10, 10, 66, 10));
    }

    @Test
    void on_the_boundary_is_the_same_approach() {
        assertTrue(WalkProgressPolicy.sameApproach(0, 0, 0, 3, 0, 0));
    }

    @Test
    void a_different_cluster_is_a_new_approach() {
        // A real repick elsewhere still re-arms the clock, so the give-up timer
        // never fires against a target we only just started walking to.
        assertFalse(WalkProgressPolicy.sameApproach(10, 64, 10, 20, 64, 10));
    }

    @Test
    void just_beyond_the_boundary_is_a_new_approach() {
        assertFalse(WalkProgressPolicy.sameApproach(0, 0, 0, 4, 0, 0));
    }
}
