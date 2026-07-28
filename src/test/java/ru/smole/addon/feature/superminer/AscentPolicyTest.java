package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AscentPolicyTest {

    // Baseline: layer done, ledge found at Y=97 under a cycle top of Y=100,
    // 12 wanted blocks above it (min 8), cooldown ready, 35% chance.
    private static boolean baseline(int rollPct) {
        return AscentPolicy.shouldAscend(true, true, 12, 8, 97, 100, true, rollPct, 35);
    }

    @Test
    void disabled_when_chance_is_zero() {
        // 0% = feature off: never ascends even with everything else satisfied.
        assertFalse(AscentPolicy.shouldAscend(true, true, 12, 8, 97, 100, true, 0, 0));
    }

    @Test
    void never_ascends_when_the_layer_is_not_done() {
        // The fork only exists at the "layer done -> descend" decision. A dense
        // face being mined must never be interrupted to go climbing.
        assertFalse(AscentPolicy.shouldAscend(false, true, 12, 8, 97, 100, true, 0, 35));
    }

    @Test
    void never_ascends_without_a_ledge() {
        assertFalse(AscentPolicy.shouldAscend(true, false, 12, 8, 97, 100, true, 0, 35));
    }

    @Test
    void never_ascends_when_the_upper_mass_is_too_thin() {
        // 7 < 8: not worth the hop, dig down instead.
        assertFalse(AscentPolicy.shouldAscend(true, true, 7, 8, 97, 100, true, 0, 35));
    }

    @Test
    void ascends_exactly_at_the_mass_threshold() {
        assertTrue(AscentPolicy.shouldAscend(true, true, 8, 8, 97, 100, true, 0, 35));
    }

    @Test
    void ceiling_blocks_a_ledge_above_the_cycle_top() {
        // Ledge at Y=101 with the cycle anchored at Y=100: the ascent may only
        // recover height lost to descending, never climb past the cycle top.
        assertFalse(AscentPolicy.shouldAscend(true, true, 12, 8, 101, 100, true, 0, 35));
    }

    @Test
    void ceiling_allows_a_ledge_exactly_at_the_cycle_top() {
        assertTrue(AscentPolicy.shouldAscend(true, true, 12, 8, 100, 100, true, 0, 35));
    }

    @Test
    void fails_closed_when_the_cycle_top_is_unanchored() {
        // Integer.MIN_VALUE = no anchor yet (fresh activation): no ceiling can be
        // enforced, so refuse rather than climb blind.
        assertFalse(AscentPolicy.shouldAscend(true, true, 12, 8, 97, Integer.MIN_VALUE, true, 0, 35));
    }

    @Test
    void never_ascends_while_cooling_down() {
        assertFalse(AscentPolicy.shouldAscend(true, true, 12, 8, 97, 100, false, 0, 35));
    }

    @Test
    void roll_below_the_chance_ascends() {
        // 34 < 35 -> up.
        assertTrue(baseline(34));
    }

    @Test
    void roll_at_or_above_the_chance_descends() {
        // 35 is NOT < 35 -> down. With rollPct drawn from nextInt(100), a chance
        // of 35 therefore fires on exactly 35 of the 100 possible rolls.
        assertFalse(baseline(35));
        assertFalse(baseline(99));
    }

    @Test
    void chance_of_one_hundred_always_ascends() {
        // nextInt(100) tops out at 99, so 100% must fire on every roll.
        assertTrue(AscentPolicy.shouldAscend(true, true, 12, 8, 97, 100, true, 99, 100));
    }

    // --- countsAsUpperMass: the ascentUpperMass ranking predicate ---

    @Test
    void mass_counts_a_block_above_the_ledge_within_range() {
        assertTrue(AscentPolicy.countsAsUpperMass(98, 97, 50.0, 100.0));
    }

    @Test
    void mass_counts_a_block_exactly_at_the_ledge_feet_y() {
        // posY >= ledgeY is the boundary: equal counts.
        assertTrue(AscentPolicy.countsAsUpperMass(97, 97, 50.0, 100.0));
    }

    @Test
    void mass_excludes_a_block_one_below_the_ledge_even_at_zero_distance() {
        // Below feet level never counts, regardless of how close it is.
        assertFalse(AscentPolicy.countsAsUpperMass(96, 97, 0.0, 100.0));
    }

    @Test
    void mass_counts_a_block_exactly_at_range() {
        // distSq <= rangeSq is the boundary: equal counts.
        assertTrue(AscentPolicy.countsAsUpperMass(97, 97, 100.0, 100.0));
    }

    @Test
    void mass_excludes_a_block_just_past_range() {
        assertFalse(AscentPolicy.countsAsUpperMass(97, 97, 100.0001, 100.0));
    }
}
