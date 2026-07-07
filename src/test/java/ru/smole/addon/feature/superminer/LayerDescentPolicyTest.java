package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LayerDescentPolicyTest {

    // Same thresholds the miner uses (SuperMiner.DESCEND_UPPER_THIN_MAX / _FLOOR_SOLID_MIN).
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
}
