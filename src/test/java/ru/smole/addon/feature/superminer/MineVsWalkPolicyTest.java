package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MineVsWalkPolicyTest {

    @Test
    void no_reachable_block_never_mines_in_place() {
        // Nothing to mine here -> the caller must walk (or idle), whatever the
        // walk target is. mineInPlace stays out of that decision.
        assertFalse(MineVsWalkPolicy.mineInPlace(false, false, true, false, false));
        assertFalse(MineVsWalkPolicy.mineInPlace(false, false, false, false, false));
    }

    @Test
    void reachable_and_no_walk_target_mines() {
        // Blocks in reach, nowhere denser to go -> mine what is here.
        assertTrue(MineVsWalkPolicy.mineInPlace(true, true, false, false, false));
    }

    @Test
    void near_mass_walk_target_mines_in_place() {
        // Snug against the mass already -> sweep here, don't shuffle on. Holds
        // even when only the floor is reachable (upper = false).
        assertTrue(MineVsWalkPolicy.mineInPlace(true, false, true, true, false));
    }

    @Test
    void local_mass_walk_target_mines_in_place() {
        // A solid local mass (>=4 in the gate) mines in place, floor or not.
        assertTrue(MineVsWalkPolicy.mineInPlace(true, false, true, false, true));
    }

    @Test
    void reachable_upper_mines_regardless_of_denser_mass_distance() {
        // Nearest-first: an at-or-above reachable block is mined now even when a
        // denser mass is the walk target, at ANY distance — the old trek gate
        // that walked off to close-ish masses is gone, so the miner never leaves
        // blocks in front of it to trek somewhere else.
        assertTrue(MineVsWalkPolicy.mineInPlace(true, true, true, false, false));
    }

    @Test
    void only_floor_reachable_does_not_bore_down() {
        // Floor carve-out: the only reachable block is below the feet, and the
        // walk target is neither near nor a local mass. Mining here would bore a
        // 1-wide shaft straight down, so defer to the top-down / dig-down
        // machinery (mineInPlace returns false -> caller walks/idles).
        assertFalse(MineVsWalkPolicy.mineInPlace(true, false, true, false, false));
    }
}
