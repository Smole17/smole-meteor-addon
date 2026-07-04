package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AimReferencePolicyTest {

    private static final double THRESHOLD_SQ = 2.25; // (1.5 blocks)^2

    @Test
    void standing_still_is_not_a_reposition() {
        assertFalse(AimReferencePolicy.repositioned(10.0, -4.0, 10.0, -4.0, THRESHOLD_SQ));
    }

    @Test
    void small_jostle_is_not_a_reposition() {
        // Half a block of drift: keep the committed mining heading.
        assertFalse(AimReferencePolicy.repositioned(0.0, 0.0, 0.5, 0.0, THRESHOLD_SQ));
    }

    @Test
    void walking_two_blocks_is_a_reposition() {
        assertTrue(AimReferencePolicy.repositioned(0.0, 0.0, 2.0, 0.0, THRESHOLD_SQ));
    }

    @Test
    void exactly_at_the_threshold_is_not_yet_a_reposition() {
        // dx = 1.5 -> distSq == thresholdSq: strictly-greater means still committed.
        assertFalse(AimReferencePolicy.repositioned(0.0, 0.0, 1.5, 0.0, THRESHOLD_SQ));
    }

    @Test
    void diagonal_distance_is_measured_in_the_plane() {
        assertFalse(AimReferencePolicy.repositioned(0.0, 0.0, 1.0, 1.0, THRESHOLD_SQ)); // distSq 2.0
        assertTrue(AimReferencePolicy.repositioned(0.0, 0.0, 1.2, 1.2, THRESHOLD_SQ));  // distSq 2.88
    }
}
