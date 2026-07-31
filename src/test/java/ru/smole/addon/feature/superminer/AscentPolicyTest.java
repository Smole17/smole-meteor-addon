package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AscentPolicyTest {

    // Baseline: ledge found at Y=97 under a cycle top of Y=100, 12 wanted blocks
    // above it in reach from there against 9 from where we stand (min 8),
    // cooldown ready, 35% chance.
    private static boolean baseline(int rollPct) {
        return AscentPolicy.shouldAscend(true, 12, 9, 8, 97, 100, true, rollPct, 35);
    }

    @Test
    void disabled_when_chance_is_zero() {
        // 0% = feature off: never ascends even with everything else satisfied.
        assertFalse(AscentPolicy.shouldAscend(true, 12, 9, 8, 97, 100, true, 0, 0));
    }

    @Test
    void never_ascends_without_a_ledge() {
        assertFalse(AscentPolicy.shouldAscend(false, 12, 9, 8, 97, 100, true, 0, 35));
    }

    @Test
    void never_ascends_when_the_upper_mass_is_too_thin() {
        // 7 < 8: not worth the hop even though the ledge would gain reach.
        assertFalse(AscentPolicy.shouldAscend(true, 7, 0, 8, 97, 100, true, 0, 35));
    }

    @Test
    void ascends_exactly_at_the_mass_threshold() {
        assertTrue(AscentPolicy.shouldAscend(true, 8, 7, 8, 97, 100, true, 0, 35));
    }

    // --- the ledge must actually gain reach over standing put ---

    @Test
    void never_ascends_when_the_ledge_gains_nothing() {
        // Same count from both vantage points: the hop buys no new work, so it
        // would be pure motion. This is the gate that replaced the old "layer
        // done" requirement, which in a dense mine never became true and left
        // the whole feature unreachable.
        assertFalse(AscentPolicy.shouldAscend(true, 12, 12, 8, 97, 100, true, 0, 35));
    }

    @Test
    void never_ascends_when_the_ledge_sees_less_than_here() {
        assertFalse(AscentPolicy.shouldAscend(true, 12, 13, 8, 97, 100, true, 0, 35));
    }

    @Test
    void ascends_when_the_ledge_sees_one_more_than_here() {
        // Strictly greater is the whole test: one block of new reach is enough.
        assertTrue(AscentPolicy.shouldAscend(true, 12, 11, 8, 97, 100, true, 0, 35));
    }

    @Test
    void the_mass_floor_outranks_a_positive_gain() {
        // A ledge that gains reach but still leaves too little to work is not
        // worth a hop: the absolute floor is checked as well as the comparison.
        assertFalse(AscentPolicy.shouldAscend(true, 7, 0, 8, 97, 100, true, 0, 35));
    }

    // --- ceiling ---

    @Test
    void ceiling_blocks_a_ledge_above_the_cycle_top() {
        // Ledge at Y=101 with the cycle anchored at Y=100: the ascent may only
        // recover height lost to descending, never climb past the cycle top.
        assertFalse(AscentPolicy.shouldAscend(true, 12, 9, 8, 101, 100, true, 0, 35));
    }

    @Test
    void ceiling_allows_a_ledge_exactly_at_the_cycle_top() {
        assertTrue(AscentPolicy.shouldAscend(true, 12, 9, 8, 100, 100, true, 0, 35));
    }

    @Test
    void fails_closed_when_the_cycle_top_is_unanchored() {
        // Integer.MIN_VALUE = no anchor yet (fresh activation): no ceiling can be
        // enforced, so refuse rather than climb blind.
        assertFalse(AscentPolicy.shouldAscend(true, 12, 9, 8, 97, Integer.MIN_VALUE, true, 0, 35));
    }

    @Test
    void never_ascends_while_cooling_down() {
        assertFalse(AscentPolicy.shouldAscend(true, 12, 9, 8, 97, 100, false, 0, 35));
    }

    // --- the roll ---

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
        assertTrue(AscentPolicy.shouldAscend(true, 12, 9, 8, 97, 100, true, 99, 100));
    }

    // --- massQualifies: the same rule the arming diagnostic reports on ---

    @Test
    void mass_qualifies_needs_both_the_floor_and_the_gain() {
        assertTrue(AscentPolicy.massQualifies(9, 8, 8));
    }

    @Test
    void mass_qualifies_rejects_a_gain_below_the_floor() {
        // Gains reach (7 > 0) but leaves too little to work.
        assertFalse(AscentPolicy.massQualifies(7, 0, 8));
    }

    @Test
    void mass_qualifies_rejects_a_tie_above_the_floor() {
        // Plenty of mass, but the hop buys none of it that we do not already have.
        assertFalse(AscentPolicy.massQualifies(30, 30, 8));
    }

    // --- countsAsUpperMass: the shared upper-mass predicate ---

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
