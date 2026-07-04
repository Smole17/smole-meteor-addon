package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectRepositionPolicyTest {

    // Fast-path horizontal gate used by SuperMiner: 3 blocks, squared = 9.0.
    private static final double MAX_SQ = 9.0;

    @Test
    void flat_close_spot_is_trivial() {
        // Same Y, 2 blocks away (distSq 4) -> a plain forward step.
        assertTrue(DirectRepositionPolicy.isTrivial(64, 64, 4.0, MAX_SQ));
    }

    @Test
    void single_step_down_is_trivial() {
        assertTrue(DirectRepositionPolicy.isTrivial(64, 63, 2.0, MAX_SQ));
    }

    @Test
    void single_step_up_is_trivial() {
        assertTrue(DirectRepositionPolicy.isTrivial(64, 65, 2.0, MAX_SQ));
    }

    @Test
    void two_block_drop_is_not_trivial() {
        // A 2-block descent is a real navigation decision -> defer to A*.
        assertFalse(DirectRepositionPolicy.isTrivial(64, 62, 1.0, MAX_SQ));
    }

    @Test
    void two_block_climb_is_not_trivial() {
        assertFalse(DirectRepositionPolicy.isTrivial(64, 66, 1.0, MAX_SQ));
    }

    @Test
    void beyond_horizontal_gate_is_not_trivial() {
        // Flat but 4 blocks away (distSq 16 > 9): too far for a straight micro-walk.
        assertFalse(DirectRepositionPolicy.isTrivial(64, 64, 16.0, MAX_SQ));
    }

    @Test
    void on_the_gate_boundary_is_trivial() {
        assertTrue(DirectRepositionPolicy.isTrivial(64, 64, 9.0, MAX_SQ));
    }
}
