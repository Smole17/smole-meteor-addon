package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalkStarvationPolicyTest {

    @Test
    void clears_when_starved_by_a_non_empty_exclusion_set_off_cooldown() {
        // No walk target found, yet blocks are sitting in the exclusion set and
        // the retry cooldown has elapsed: the accumulated exclusions are what's
        // starving us. Clear them (the automatic equivalent of a module toggle).
        assertTrue(WalkStarvationPolicy.shouldClearExclusions(true, 5, 0));
        assertTrue(WalkStarvationPolicy.shouldClearExclusions(true, 1, -3));
    }

    @Test
    void does_not_clear_when_a_target_was_found() {
        // A walk target exists -> nothing is starved; never wipe exclusions.
        assertFalse(WalkStarvationPolicy.shouldClearExclusions(false, 5, 0));
    }

    @Test
    void does_not_clear_when_nothing_is_excluded() {
        // Empty exclusion set -> clearing it cannot recover a target; the null
        // result is genuinely "no candidates", not exclusion starvation.
        assertFalse(WalkStarvationPolicy.shouldClearExclusions(true, 0, 0));
    }

    @Test
    void does_not_clear_while_on_cooldown() {
        // Rate-limit: a recent safety clear leaves a cooldown so a truly dead
        // area does not spin in a tight clear -> retry -> fail loop.
        assertFalse(WalkStarvationPolicy.shouldClearExclusions(true, 5, 40));
    }
}
