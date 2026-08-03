package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.failsafe.TeleportScopePolicy.Decision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rule that finally makes the teleport check usable on a mine that resets by
 * teleporting you. It shipped disabled for exactly one reason: at a flat 10-block
 * bar, the every-cycle reset tripped it, and a detector drowned by its own false
 * positives detects nothing.
 */
class TeleportScopePolicyTest {

    private static final double NORMAL = 100.0;
    private static final double ESCAPE = 10.0;

    private static Decision decide(boolean enabled, boolean insideArea) {
        return TeleportScopePolicy.decide(enabled, insideArea, NORMAL, ESCAPE);
    }

    @Test
    void a_disabled_check_never_arms() {
        assertFalse(decide(false, true).arm());
        assertFalse(decide(false, false).arm());
    }

    @Test
    void inside_the_mine_the_bar_is_the_high_one() {
        // The reset lifts the player 10-60 blocks and leaves them in their own mine.
        // 100 clears that with margin.
        Decision d = decide(true, true);
        assertTrue(d.arm());
        assertEquals(NORMAL, d.thresholdBlocks());
    }

    @Test
    void thrown_out_of_the_mine_the_bar_drops() {
        // Landing outside the configured area is something the reset never does, so
        // a much shorter hop is already meaningful.
        Decision d = decide(true, false);
        assertTrue(d.arm());
        assertEquals(ESCAPE, d.thresholdBlocks());
    }

    @Test
    void with_no_area_configured_only_the_high_bar_exists() {
        // MiningArea.contains returns true unconditionally when use-area is off, so
        // free-Sweep sessions always take the in-area branch. Asserted so that
        // behaviour is a decision and not an accident of a helper's default.
        assertEquals(NORMAL, decide(true, true).thresholdBlocks());
    }
}
