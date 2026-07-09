package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DescentDepthPolicyTest {

    // Mine top at Y=100, D=5 -> cap Y = 95: descent blocked once feet reach Y<=95.

    @Test
    void disabled_when_max_depth_is_zero() {
        // 0 = feature off: never capped, whatever the depth.
        assertFalse(DescentDepthPolicy.capped(10, 100, 0, true));
    }

    @Test
    void not_capped_while_within_the_band() {
        // Feet at Y=97, three below the top: still in the allowed band, descend freely.
        assertFalse(DescentDepthPolicy.capped(97, 100, 5, true));
    }

    @Test
    void not_capped_one_layer_above_the_cap() {
        // Feet at Y=96 (> cap 95): still allowed to drop to the cap layer.
        assertFalse(DescentDepthPolicy.capped(96, 100, 5, true));
    }

    @Test
    void capped_at_the_cap_layer_when_band_has_mass() {
        // Feet at Y=95 (== cap) with work still above: refuse to go deeper.
        assertTrue(DescentDepthPolicy.capped(95, 100, 5, true));
    }

    @Test
    void capped_below_the_cap_when_band_has_mass() {
        // Feet at Y=90 (already below cap, e.g. escape valve let it down earlier)
        // with band mass above: keep it working the band, not deeper.
        assertTrue(DescentDepthPolicy.capped(90, 100, 5, true));
    }

    @Test
    void escape_valve_when_band_is_empty() {
        // At/below the cap but the allowed band has NO mineable mass left in range:
        // ignore the cap and allow descent rather than lock up.
        assertFalse(DescentDepthPolicy.capped(95, 100, 5, false));
        assertFalse(DescentDepthPolicy.capped(90, 100, 5, false));
    }
}
