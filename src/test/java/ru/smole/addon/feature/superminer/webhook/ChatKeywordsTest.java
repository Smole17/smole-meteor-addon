package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatKeywordsTest {

    // === matching ==========================================================

    @Test
    void a_regex_entry_matches_as_a_regex() {
        ChatKeywords k = ChatKeywords.of(List.of("\\bban(ned)?\\b"));
        assertTrue(k.matches("You have been banned"));
    }

    @Test
    void a_word_boundary_keeps_a_longer_word_from_firing() {
        // The reason this feature exists: "ban" must not alert on "banner".
        ChatKeywords k = ChatKeywords.of(List.of("\\bban(ned)?\\b"));
        assertFalse(k.matches("<Bob> selling a nice banner"));
    }

    @Test
    void a_plain_word_still_matches_as_a_substring() {
        // Every pre-regex configuration is a list of plain words. They must keep working.
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertTrue(k.matches("You have been banned"));
    }

    @Test
    void matching_ignores_case() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertTrue(k.matches("BANNED"));
    }

    @Test
    void matching_ignores_case_in_cyrillic_too() {
        // UNICODE_CASE: the ASCII-only default would not fold these.
        ChatKeywords k = ChatKeywords.of(List.of("бан"));
        assertTrue(k.matches("ты БАН получил"));
    }

    @Test
    void anchors_apply_to_the_whole_line() {
        ChatKeywords k = ChatKeywords.of(List.of("^\\[Admin\\]"));
        assertTrue(k.matches("[Admin] hey"));
        assertFalse(k.matches("<Bob> [Admin] hey"));
    }

    @Test
    void any_one_entry_matching_is_enough() {
        ChatKeywords k = ChatKeywords.of(List.of("staff", "^\\[Admin\\]"));
        assertTrue(k.matches("a staff member is watching"));
    }

    @Test
    void an_unrelated_line_does_not_match() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertFalse(k.matches("<Bob> selling diamonds"));
    }

    @Test
    void an_empty_list_matches_nothing() {
        assertFalse(ChatKeywords.of(List.of()).matches("anything at all"));
        assertFalse(ChatKeywords.NONE.matches("anything at all"));
    }

    @Test
    void a_null_or_blank_line_never_matches() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertFalse(k.matches(null));
        assertFalse(k.matches(""));
    }

    // === bad input =========================================================

    @Test
    void an_invalid_pattern_falls_back_to_literal_text() {
        // Dropping it would silently turn the alert off, which is the one failure
        // this feature must not have.
        ChatKeywords k = ChatKeywords.of(List.of("(unclosed"));
        assertTrue(k.matches("say (unclosed now"));
    }

    @Test
    void the_literal_fallback_still_ignores_case() {
        ChatKeywords k = ChatKeywords.of(List.of("(unclosed"));
        assertTrue(k.matches("say (UNCLOSED now"));
    }

    @Test
    void the_literal_fallback_is_not_reinterpreted_as_a_regex() {
        ChatKeywords k = ChatKeywords.of(List.of("(unclosed"));
        assertFalse(k.matches("say unclosed now"));
    }

    @Test
    void one_invalid_entry_does_not_disable_the_valid_ones() {
        ChatKeywords k = ChatKeywords.of(Arrays.asList("(unclosed", "staff"));
        assertTrue(k.matches("a staff member is watching"));
    }

    @Test
    void blank_and_null_entries_are_skipped_rather_than_matching_everything() {
        ChatKeywords k = ChatKeywords.of(Arrays.asList("", "   ", null));
        assertFalse(k.matches("<Bob> hi"));
    }

    @Test
    void a_null_source_list_compiles_to_nothing() {
        assertSame(ChatKeywords.NONE, ChatKeywords.of(null));
    }

    // === the recompile cache ===============================================

    @Test
    void unchanged_sources_return_the_same_instance() {
        // Chat is spammy; recompiling per line is work the feature does not need.
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertSame(k, k.updatedFor(List.of("banned")));
    }

    @Test
    void changed_sources_recompile() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        ChatKeywords next = k.updatedFor(List.of("staff"));
        assertNotSame(k, next);
        assertTrue(next.matches("a staff member is watching"));
        assertFalse(next.matches("You have been banned"));
    }

    @Test
    void a_source_list_mutated_in_place_is_still_seen_as_changed() {
        // StringListSetting.load() clears and refills the *same* list instance, so an
        // instance holding that reference would compare equal to itself forever and
        // never pick up a config loaded from disk.
        List<String> sources = new ArrayList<>(List.of("banned"));
        ChatKeywords k = ChatKeywords.of(sources);

        sources.clear();
        sources.add("staff");

        ChatKeywords next = k.updatedFor(sources);
        assertNotSame(k, next);
        assertTrue(next.matches("a staff member is watching"));
    }

    @Test
    void emptying_the_sources_compiles_to_nothing() {
        ChatKeywords k = ChatKeywords.of(List.of("banned"));
        assertSame(ChatKeywords.NONE, k.updatedFor(List.of()));
    }

    // === hasRegexSyntax ====================================================

    @Test
    void a_plain_word_has_no_regex_syntax() {
        assertFalse(ChatKeywords.hasRegexSyntax("banned"));
    }

    @Test
    void a_null_source_has_no_regex_syntax() {
        assertFalse(ChatKeywords.hasRegexSyntax(null));
    }

    @Test
    void a_pre_regex_literal_keyword_has_regex_syntax() {
        // The motivating case: this used to be a plain substring keyword and now
        // silently compiles as a character class matching v, i or p.
        assertTrue(ChatKeywords.hasRegexSyntax("[VIP]"));
    }

    @Test
    void square_brackets_are_regex_syntax() {
        assertTrue(ChatKeywords.hasRegexSyntax("a[bc]"));
    }

    @Test
    void parentheses_are_regex_syntax() {
        assertTrue(ChatKeywords.hasRegexSyntax("ban(ned)"));
    }

    @Test
    void braces_are_regex_syntax() {
        assertTrue(ChatKeywords.hasRegexSyntax("a{2,3}"));
    }

    @Test
    void quantifiers_are_regex_syntax() {
        assertTrue(ChatKeywords.hasRegexSyntax("ban?"));
        assertTrue(ChatKeywords.hasRegexSyntax("ban*"));
        assertTrue(ChatKeywords.hasRegexSyntax("ban+"));
    }

    @Test
    void a_dot_is_regex_syntax() {
        assertTrue(ChatKeywords.hasRegexSyntax("a.b"));
    }

    @Test
    void alternation_is_regex_syntax() {
        assertTrue(ChatKeywords.hasRegexSyntax("ban|kick"));
    }

    @Test
    void anchors_are_regex_syntax() {
        assertTrue(ChatKeywords.hasRegexSyntax("^banned"));
        assertTrue(ChatKeywords.hasRegexSyntax("banned$"));
    }

    @Test
    void a_backslash_is_regex_syntax() {
        assertTrue(ChatKeywords.hasRegexSyntax("\\bban\\b"));
    }
}
