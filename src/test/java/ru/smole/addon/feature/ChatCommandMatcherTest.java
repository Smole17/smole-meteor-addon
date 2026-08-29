package ru.smole.addon.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

class ChatCommandMatcherTest {

    private static Matcher matched(String regex, String line) {
        Matcher matcher = Pattern.compile(regex).matcher(line);
        assertTrue(matcher.find(), "fixture regex did not match its own line");
        return matcher;
    }

    @Test
    void a_broken_pattern_compiles_to_null_instead_of_throwing() {
        // A half-typed regex in the GUI must not blow up the chat listener.
        assertNull(ChatCommandMatcher.compile("(unclosed"));
        assertNull(ChatCommandMatcher.compile("*"));
        assertNull(ChatCommandMatcher.compile(""));
        assertNull(ChatCommandMatcher.compile(null));

        assertNotNull(ChatCommandMatcher.compile("^(\\w+) wants to teleport"));
    }

    @Test
    void group_references_are_replaced_by_what_the_pattern_captured() {
        Matcher m = matched("^(\\w+) invited (\\w+) to the party", "Smole invited Steve to the party");

        assertEquals("/party accept Smole", ChatCommandMatcher.expand("/party accept $1", m));
        assertEquals("/msg Steve Smole", ChatCommandMatcher.expand("/msg $2 $1", m));
    }

    @Test
    void a_reference_to_a_group_the_pattern_does_not_have_stays_literal() {
        Matcher m = matched("^(\\w+) wants to teleport", "Smole wants to teleport");

        assertEquals("/tpaccept $2", ChatCommandMatcher.expand("/tpaccept $2", m));
    }

    @Test
    void a_group_that_did_not_participate_expands_to_nothing() {
        Matcher m = matched("^(\\w+)(?: to (\\w+))? wants to teleport", "Smole wants to teleport");

        assertEquals("/tpaccept Smole", ChatCommandMatcher.expand("/tpaccept $1$2", m));
    }

    @Test
    void a_dollar_that_is_not_a_group_reference_survives() {
        Matcher m = matched("^(\\w+) pays", "Smole pays");

        assertEquals("/pay 100$", ChatCommandMatcher.expand("/pay 100$", m));
        assertEquals("/pay $x", ChatCommandMatcher.expand("/pay $x", m));
        assertEquals("/pay $0", ChatCommandMatcher.expand("/pay $0", m));
    }

    @Test
    void a_doubled_dollar_escapes_one_that_would_otherwise_be_a_reference() {
        Matcher m = matched("^(\\w+) pays", "Smole pays");

        assertEquals("/pay Smole $100", ChatCommandMatcher.expand("/pay $1 $$100", m));
    }

    @Test
    void a_command_without_references_is_returned_untouched() {
        Matcher m = matched("wave", "gg wave activated");

        assertEquals("gg", ChatCommandMatcher.expand("gg", m));
        assertEquals("", ChatCommandMatcher.expand("", m));
    }
}
