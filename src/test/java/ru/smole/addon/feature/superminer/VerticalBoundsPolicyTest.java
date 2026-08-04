package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VerticalBoundsPolicyTest {

    @Test
    void free_sweep_is_governed_by_the_feet_band() {
        assertTrue(VerticalBoundsPolicy.feetBandGoverns(true, false, false));
        // layer-mining is an area-only flag; with no area it cannot bound anything.
        assertTrue(VerticalBoundsPolicy.feetBandGoverns(true, false, true));
    }

    @Test
    void area_with_layer_mining_is_governed_by_the_layer_bounds() {
        // MiningArea#currentLayerBounds clamps the scan to one band, so the feet
        // band must stand down or two vertical regimes fight over the same tick.
        assertFalse(VerticalBoundsPolicy.feetBandGoverns(true, true, true));
    }

    @Test
    void area_without_layer_mining_is_governed_by_the_feet_band() {
        // THE REPORTED BUG. MiningArea#currentLayerBounds returns null here, so the
        // scan spans the whole box and nothing bounds descent. The old gate asked
        // "is area mode off?" and stood the feet band down anyway, leaving this one
        // configuration with no vertical control of any kind: the miner bored to the
        // bottom of the box at up to 17 floor blocks a second.
        assertTrue(VerticalBoundsPolicy.feetBandGoverns(true, true, false));
    }

    @Test
    void the_other_mine_modes_are_never_governed_by_it() {
        // Click/Hold/Adaptive aim one block at a time and never had the runaway the
        // band solves; the band's empty-set fallback would just be dead weight.
        assertFalse(VerticalBoundsPolicy.feetBandGoverns(false, false, false));
        assertFalse(VerticalBoundsPolicy.feetBandGoverns(false, true, false));
        assertFalse(VerticalBoundsPolicy.feetBandGoverns(false, true, true));
    }

    @Test
    void exactly_one_vertical_regime_is_always_in_force_in_sweep() {
        // The invariant the bug broke: for every Sweep configuration, either the
        // layer bounds govern or the feet band does — never neither.
        for (boolean area : new boolean[] {false, true}) {
            for (boolean layer : new boolean[] {false, true}) {
                boolean layerBounds = area && layer;
                boolean feetBand = VerticalBoundsPolicy.feetBandGoverns(true, area, layer);
                assertTrue(layerBounds ^ feetBand,
                    "area=" + area + " layerMining=" + layer + " left descent unbounded");
            }
        }
    }
}
