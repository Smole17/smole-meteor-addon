package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ru.smole.addon.feature.superminer.LadderDismountPolicy.Decision.ABORT;
import static ru.smole.addon.feature.superminer.LadderDismountPolicy.Decision.CONTINUE;
import static ru.smole.addon.feature.superminer.LadderDismountPolicy.Decision.DISMOUNT;

class LadderDismountPolicyTest {

    // Same threshold the miner uses (SuperMiner.CLIMB_STUCK_TICKS).
    private static final int STUCK = 40;

    @Test
    void ore_with_a_floor_to_step_onto_dismounts() {
        // The "climb until you see ore" rule: viable mass at this height AND
        // somewhere to stand -> get off and mine.
        assertEquals(DISMOUNT, LadderDismountPolicy.decide(true, true, false, 0, STUCK));
        // Even at the very top, ore+exit is still a dismount.
        assertEquals(DISMOUNT, LadderDismountPolicy.decide(true, true, true, 0, STUCK));
    }

    @Test
    void ore_without_an_exit_keeps_climbing() {
        // Mass visible but sheer wall here — keep going, an exit may appear higher.
        assertEquals(CONTINUE, LadderDismountPolicy.decide(true, false, false, 0, STUCK));
    }

    @Test
    void top_of_ladder_dismounts_or_aborts_by_exit() {
        // Ran out of ladder: step off if possible, otherwise this column leads
        // nowhere -> abort (caller excludes it).
        assertEquals(DISMOUNT, LadderDismountPolicy.decide(false, true, true, 0, STUCK));
        assertEquals(ABORT, LadderDismountPolicy.decide(false, false, true, 0, STUCK));
    }

    @Test
    void stuck_climb_aborts() {
        // 2s without gaining height: blocked ladder / trapdoor / plugged shaft.
        assertEquals(ABORT, LadderDismountPolicy.decide(false, false, false, STUCK, STUCK));
        assertEquals(ABORT, LadderDismountPolicy.decide(true, false, false, STUCK + 1, STUCK));
        // One tick shy is still fine.
        assertEquals(CONTINUE, LadderDismountPolicy.decide(false, false, false, STUCK - 1, STUCK));
    }

    @Test
    void nothing_special_continues() {
        assertEquals(CONTINUE, LadderDismountPolicy.decide(false, false, false, 0, STUCK));
        assertEquals(CONTINUE, LadderDismountPolicy.decide(false, true, false, 0, STUCK));
    }
}
