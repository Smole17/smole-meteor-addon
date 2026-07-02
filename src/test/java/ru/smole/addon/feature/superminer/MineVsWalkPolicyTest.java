package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MineVsWalkPolicyTest {

    // Trek gate for range 4.5: max(8.0, 4.5*1.8) = 8.1, squared = 65.61.
    private static final double TREK_GATE_SQ = 8.1 * 8.1;

    @Test
    void no_reachable_block_never_mines_in_place() {
        // Nothing to mine here -> the caller must walk (or idle), whatever the
        // walk target is. mineInPlace stays out of that decision.
        assertFalse(MineVsWalkPolicy.mineInPlace(
            false, false, true, false, false, 4.0, TREK_GATE_SQ));
        assertFalse(MineVsWalkPolicy.mineInPlace(
            false, false, false, false, false, 0.0, TREK_GATE_SQ));
    }

    @Test
    void reachable_and_no_walk_target_mines() {
        // Blocks in reach, nowhere denser to go -> mine what is here.
        assertTrue(MineVsWalkPolicy.mineInPlace(
            true, true, false, false, false, 0.0, TREK_GATE_SQ));
    }

    @Test
    void near_mass_walk_target_mines_in_place() {
        // Snug against the mass already -> sweep here, don't shuffle on.
        assertTrue(MineVsWalkPolicy.mineInPlace(
            true, true, true, true, false, 4.0, TREK_GATE_SQ));
    }

    @Test
    void local_mass_walk_target_mines_in_place() {
        // A solid local mass (>=4 in the gate) beats trekking to a denser one.
        assertTrue(MineVsWalkPolicy.mineInPlace(
            true, false, true, false, true, 25.0, TREK_GATE_SQ));
    }

    @Test
    void far_walk_target_with_upper_reachable_mines_the_reachable_clutter() {
        // THE BUG: a ~10-block-far dense cluster is the walk target, but an
        // at-or-above reachable block sits right here. Mine it instead of
        // walking off across the room and stalling. (10^2 = 100 > 65.61)
        assertTrue(MineVsWalkPolicy.mineInPlace(
            true, true, true, false, false, 100.0, TREK_GATE_SQ));
    }

    @Test
    void far_walk_target_with_only_floor_reachable_does_not_bore_down() {
        // Floor carve-out: the only reachable block is below the feet. Firing
        // the trek gate here would mine the floor and bore a 1-wide shaft
        // straight down, stranding everything above. Defer to the top-down /
        // dig-down machinery instead (mineInPlace returns false).
        assertFalse(MineVsWalkPolicy.mineInPlace(
            true, false, true, false, false, 100.0, TREK_GATE_SQ));
    }

    @Test
    void close_denser_mass_within_trek_gate_is_approached_not_nibbled() {
        // A genuinely-close denser mass (~6 blocks, center inside the trek
        // gate) must be WALKED to and swept snug — mining the leading edge from
        // range here is the nibble-and-shuffle the approach rule prevents.
        // 6^2 = 36 < 65.61, and it is neither near nor a local mass yet.
        assertFalse(MineVsWalkPolicy.mineInPlace(
            true, true, true, false, false, 36.0, TREK_GATE_SQ));
    }

    @Test
    void walk_target_exactly_at_trek_gate_is_approached_not_mined() {
        // Strict '>' at the boundary: a mass sitting exactly at the gate is
        // approached (WALK), never mined from the far edge of reach.
        assertFalse(MineVsWalkPolicy.mineInPlace(
            true, true, true, false, false, TREK_GATE_SQ, TREK_GATE_SQ));
    }
}
