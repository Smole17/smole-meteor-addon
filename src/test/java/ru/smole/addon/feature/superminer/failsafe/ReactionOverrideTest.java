package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Per-detector reactions. Each check in the failsafe group carries one of these, so
 * a world change can end the session while a player walking past only costs a pause.
 * {@link ReactionOverride#Default} is what keeps the change additive: a config
 * written before the per-detector rows existed reads back as Default everywhere and
 * behaves exactly as it did.
 */
class ReactionOverrideTest {

    @Test
    void default_defers_to_the_group_wide_reaction() {
        assertEquals(FailsafeReaction.Pause, ReactionOverride.Default.resolve(FailsafeReaction.Pause));
        assertEquals(FailsafeReaction.Disable, ReactionOverride.Default.resolve(FailsafeReaction.Disable));
        assertEquals(FailsafeReaction.AlertOnly, ReactionOverride.Default.resolve(FailsafeReaction.AlertOnly));
    }

    @Test
    void an_explicit_choice_wins_over_the_group_wide_reaction() {
        assertEquals(FailsafeReaction.Disable, ReactionOverride.Disable.resolve(FailsafeReaction.Pause));
        assertEquals(FailsafeReaction.Pause, ReactionOverride.Pause.resolve(FailsafeReaction.Disable));
        assertEquals(FailsafeReaction.AlertOnly, ReactionOverride.AlertOnly.resolve(FailsafeReaction.Disable));
    }

    @Test
    void an_explicit_choice_that_matches_the_fallback_is_still_that_choice() {
        // Pinning a detector to the value the group default happens to hold today
        // must survive the operator later changing the group default.
        assertEquals(FailsafeReaction.Pause, ReactionOverride.Pause.resolve(FailsafeReaction.Pause));
    }

    @Test
    void every_reaction_can_be_pinned() {
        // If a FailsafeReaction is ever added without a matching override the enum
        // would silently offer no way to select it. Counting is the cheapest guard.
        assertEquals(FailsafeReaction.values().length + 1, ReactionOverride.values().length,
            "ReactionOverride must be every FailsafeReaction plus Default");
    }
}
