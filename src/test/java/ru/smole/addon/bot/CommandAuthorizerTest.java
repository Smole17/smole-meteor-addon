package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A slash command is visible to everyone in the guild, and these commands hand over a
 * Minecraft account. The default therefore has to be "nobody", not "anybody".
 */
class CommandAuthorizerTest {

    @Test
    void an_empty_allowlist_denies_everyone() {
        CommandAuthorizer a = new CommandAuthorizer(List.of());
        assertTrue(a.isEmpty());
        assertFalse(a.isAllowed("123"));
        assertFalse(a.isAllowed(""));
    }

    @Test
    void a_listed_id_is_allowed() {
        assertTrue(new CommandAuthorizer(List.of("123")).isAllowed("123"));
    }

    @Test
    void an_unlisted_id_is_denied() {
        assertFalse(new CommandAuthorizer(List.of("123")).isAllowed("456"));
    }

    @Test
    void a_pasted_mention_matches_the_same_user() {
        CommandAuthorizer a = new CommandAuthorizer(List.of("<@123>"));
        assertTrue(a.isAllowed("123"));
    }

    @Test
    void a_pasted_nickname_mention_matches_too() {
        assertTrue(new CommandAuthorizer(List.of("<@!123>")).isAllowed("123"));
    }

    @Test
    void surrounding_whitespace_is_not_a_different_user() {
        assertTrue(new CommandAuthorizer(List.of("  123 ")).isAllowed("123"));
    }

    @Test
    void entries_that_carry_no_digits_are_dropped_rather_than_matching_everything() {
        CommandAuthorizer a = new CommandAuthorizer(Arrays.asList("", "   ", null, "<@>"));
        assertTrue(a.isEmpty());
        assertFalse(a.isAllowed("123"));
    }

    @Test
    void a_null_or_blank_caller_is_denied() {
        CommandAuthorizer a = new CommandAuthorizer(List.of("123"));
        assertFalse(a.isAllowed(null));
        assertFalse(a.isAllowed("   "));
    }

    @Test
    void a_null_list_denies_everyone() {
        assertTrue(new CommandAuthorizer(null).isEmpty());
    }
}
