package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DigDownPolicyTest {

    // Near-mass gate for range 4.5: max(2.5, 4.5*0.6) = 2.7, squared = 7.29.
    private static final double NEAR_GATE_SQ = 2.7 * 2.7;

    @Test
    void no_walk_target_allows_digging_down() {
        assertTrue(DigDownPolicy.allowed(64, false, 0, 0.0, NEAR_GATE_SQ));
    }

    @Test
    void walk_target_below_feet_allows_digging_down() {
        // Layer descent / standing on top of a flat mass: the remaining work is
        // itself below, so the floor underfoot is the mass.
        assertTrue(DigDownPolicy.allowed(64, true, 60, 100.0, NEAR_GATE_SQ));
    }

    @Test
    void near_at_or_above_walk_target_forbids_digging_down() {
        // An adjacent upper mass is about to be worked: don't pit yourself
        // below it (top-down guarantee).
        assertFalse(DigDownPolicy.allowed(64, true, 66, 4.0, NEAR_GATE_SQ));
    }

    @Test
    void far_elevated_walk_target_still_allows_digging_down() {
        // The bug: a distant, denser terrace scores as the walk target and sits
        // above the feet, but being far away it cannot strand the player. The
        // abundant floor underfoot must stay minable instead of the miner
        // walking off across a flat field and stalling.
        assertTrue(DigDownPolicy.allowed(64, true, 70, 144.0, NEAR_GATE_SQ));
    }

    @Test
    void near_same_level_walk_target_forbids_digging_down() {
        assertFalse(DigDownPolicy.allowed(64, true, 64, 4.0, NEAR_GATE_SQ));
    }
}
