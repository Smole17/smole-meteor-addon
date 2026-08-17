package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LayerDescentPolicyTest {

    // THIN was the miner's hardcoded threshold until 2026-08-16; it is now the
    // `descend-leftover-max` setting (default 0, see the zero-threshold case below) and 3
    // is the value that restores this behaviour. SOLID is DescentGovernor's own constant.
    private static final int THIN = 3;
    private static final int SOLID = 5;

    @Test
    void thin_layer_over_solid_floor_descends() {
        // The reported bug: layer cleared to a couple of crumbs, a solid mass
        // still directly below -> descend instead of chasing the crumbs.
        assertTrue(LayerDescentPolicy.descendNow(1, 8, THIN, SOLID));
        assertTrue(LayerDescentPolicy.descendNow(0, 9, THIN, SOLID));
        assertTrue(LayerDescentPolicy.descendNow(THIN, SOLID, THIN, SOLID)); // exactly at both bounds
    }

    @Test
    void substantial_upper_mass_never_descends() {
        // A real wall/layer at or above the feet is still there: clear it
        // top-down, do not bore a shaft under it.
        assertFalse(LayerDescentPolicy.descendNow(THIN + 1, 20, THIN, SOLID));
        assertFalse(LayerDescentPolicy.descendNow(12, 12, THIN, SOLID));
    }

    @Test
    void thin_layer_without_a_floor_mass_does_not_tunnel() {
        // Flat field / last layer: nothing solid underfoot, so there is nothing
        // to descend into -> keep sweeping/repositioning, never dig a pit.
        assertFalse(LayerDescentPolicy.descendNow(1, 0, THIN, SOLID));
        assertFalse(LayerDescentPolicy.descendNow(0, SOLID - 1, THIN, SOLID));
    }

    @Test
    void fully_cleared_neighbourhood_does_not_descend() {
        // Nothing above and nothing below: the crumb-stop / walk logic handles
        // this, not descent.
        assertFalse(LayerDescentPolicy.descendNow(0, 0, THIN, SOLID));
    }

    /**
     * The shipped default of `descend-leftover-max`, and the reported symptom's own
     * boundary: «копает вниз, хотя блоки в упор рядом». At a threshold of 0 a single
     * reachable block at or above the feet is enough to refuse the floor, and descent
     * waits until the reach is genuinely empty. The threshold used to be the hardcoded
     * 3 — three blocks in arm's reach is not "the layer is done".
     */
    @Test
    void a_zero_threshold_refuses_while_anything_is_still_in_reach() {
        assertFalse(LayerDescentPolicy.descendNow(1, 20, 0, SOLID));
        assertFalse(LayerDescentPolicy.descendNow(3, 20, 0, SOLID));
        assertTrue(LayerDescentPolicy.descendNow(0, SOLID, 0, SOLID));
    }
}
