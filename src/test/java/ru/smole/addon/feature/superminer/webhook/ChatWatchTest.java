package ru.smole.addon.feature.superminer.webhook;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatWatchTest {

    // === the ring ==========================================================

    @Test
    void lines_come_back_oldest_first() {
        ChatWatch w = new ChatWatch(10);
        w.record("a");
        w.record("b");
        w.record("c");
        assertEquals(List.of("a", "b", "c"), w.lastLines(10));
    }

    @Test
    void the_ring_keeps_the_newest_lines_when_it_wraps() {
        ChatWatch w = new ChatWatch(3);
        for (String s : List.of("a", "b", "c", "d", "e")) w.record(s);
        assertEquals(List.of("c", "d", "e"), w.lastLines(10));
    }

    @Test
    void asking_for_fewer_lines_returns_the_newest_ones() {
        ChatWatch w = new ChatWatch(10);
        for (String s : List.of("a", "b", "c", "d")) w.record(s);
        assertEquals(List.of("c", "d"), w.lastLines(2));
    }

    @Test
    void asking_for_none_returns_none() {
        ChatWatch w = new ChatWatch(10);
        w.record("a");
        assertEquals(List.of(), w.lastLines(0));
    }

    @Test
    void asking_for_a_negative_count_returns_none() {
        ChatWatch w = new ChatWatch(10);
        w.record("a");
        assertEquals(List.of(), w.lastLines(-1));
    }

    @Test
    void blank_and_null_lines_are_not_recorded() {
        ChatWatch w = new ChatWatch(10);
        w.record(null);
        w.record("   ");
        assertEquals(List.of(), w.lastLines(10));
    }

    @Test
    void clear_empties_the_ring_so_a_new_session_starts_clean() {
        ChatWatch w = new ChatWatch(10);
        w.record("a");
        w.clear();
        assertEquals(List.of(), w.lastLines(10));
    }

    // === the trigger =======================================================

    @Test
    void my_own_name_anywhere_in_a_line_is_a_mention() {
        assertTrue(ChatWatch.isAboutMe("[Admin] hey Steve come here", "Steve", ChatKeywords.NONE));
    }

    @Test
    void the_match_ignores_case_because_servers_do_not_agree_on_it() {
        assertTrue(ChatWatch.isAboutMe("hey STEVE", "Steve", ChatKeywords.NONE));
        assertTrue(ChatWatch.isAboutMe("hey steve", "Steve", ChatKeywords.NONE));
    }

    @Test
    void my_own_vanilla_chat_message_is_not_a_mention_of_me() {
        // Otherwise typing anything alerts the operator about themselves.
        assertFalse(ChatWatch.isAboutMe("<Steve> anyone here?", "Steve", ChatKeywords.NONE));
    }

    @Test
    void someone_else_saying_my_name_still_counts() {
        assertTrue(ChatWatch.isAboutMe("<Admin> Steve, stop", "Steve", ChatKeywords.NONE));
    }

    @Test
    void our_tag_appearing_mid_line_in_someone_elses_message_still_counts() {
        // Only a *leading* speaker tag marks a line as our own outgoing message.
        // The same tag text later in someone else's line is still about us.
        assertTrue(ChatWatch.isAboutMe(
            "<Admin> tell <Steve> to stop mining here", "Steve", ChatKeywords.NONE));
    }

    @Test
    void leading_whitespace_before_our_own_tag_is_still_our_own_message() {
        assertFalse(ChatWatch.isAboutMe("   <Steve> anyone here?", "Steve", ChatKeywords.NONE));
    }

    @Test
    void a_keyword_fires_even_when_my_name_is_absent() {
        assertTrue(ChatWatch.isAboutMe("You have been banned", "Steve",
            ChatKeywords.of(List.of("banned", "staff"))));
    }

    @Test
    void keywords_ignore_case_too() {
        assertTrue(ChatWatch.isAboutMe("BANNED", "Steve", ChatKeywords.of(List.of("banned"))));
    }

    @Test
    void a_keyword_is_a_regex() {
        assertTrue(ChatWatch.isAboutMe("[Admin] get off", "Steve",
            ChatKeywords.of(List.of("^\\[Admin\\]"))));
    }

    @Test
    void a_regex_keyword_that_does_not_match_is_not_a_mention() {
        assertFalse(ChatWatch.isAboutMe("<Bob> nice banner", "Steve",
            ChatKeywords.of(List.of("\\bban(ned)?\\b"))));
    }

    @Test
    void a_keyword_matches_against_the_raw_line_not_a_lowercased_one() {
        // (?-i) switches folding back off for the rest of the pattern, so this only
        // fires if the raw line reaches the matcher. Note that a plain uppercase class
        // would prove nothing here: CASE_INSENSITIVE makes [A-Z] match lowercase too.
        ChatKeywords k = ChatKeywords.of(List.of("(?-i)STOP"));
        assertTrue(ChatWatch.isAboutMe("<Admin> STOP mining", "Steve", k));
        assertFalse(ChatWatch.isAboutMe("<Admin> stop mining", "Steve", k));
    }

    @Test
    void an_unrelated_line_is_not_a_mention() {
        assertFalse(ChatWatch.isAboutMe("<Bob> selling diamonds", "Steve",
            ChatKeywords.of(List.of("banned"))));
    }

    @Test
    void a_blank_self_name_does_not_match_everything() {
        // "".contains-style logic would make every line a mention.
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", "", ChatKeywords.NONE));
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", null, ChatKeywords.NONE));
    }

    @Test
    void blank_keywords_are_ignored_rather_than_matching_everything() {
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", "Steve",
            ChatKeywords.of(List.of("", "   "))));
    }

    @Test
    void no_keywords_at_all_is_not_a_mention() {
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", "Steve", null));
    }

    @Test
    void a_null_line_is_never_a_mention() {
        assertFalse(ChatWatch.isAboutMe(null, "Steve", ChatKeywords.of(List.of("x"))));
    }
}
