package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeChatParserTest {

    private final TreeChatParser parser = new TreeChatParser(
        TreeChatParser.DEFAULT_PROGRESS_REGEX, TreeChatParser.DEFAULT_REWARD_REGEX);

    @Test
    void a_progress_line_yields_kind_and_percent() {
        TreeChatParser.Progress p = parser.progress("Dark Oak Tree progress: 45%");
        assertEquals(TreeKind.DARK_OAK, p.kind());
        assertEquals(45, p.percent());
    }

    @Test
    void the_trailing_count_at_a_hundred_is_ignored() {
        TreeChatParser.Progress p = parser.progress("§eDark Oak Tree progress: §a100% §7(3)");
        assertEquals(TreeKind.DARK_OAK, p.kind());
        assertEquals(100, p.percent());
    }

    @Test
    void oak_is_not_mistaken_for_dark_oak() {
        assertEquals(TreeKind.OAK, parser.progress("Oak Tree progress: 28%").kind());
    }

    @Test
    void an_unknown_kind_still_reports_the_percent() {
        TreeChatParser.Progress p = parser.progress("Spruce Tree progress: 28%");
        assertNull(p.kind());
        assertEquals(28, p.percent());
    }

    @Test
    void other_chat_is_not_progress() {
        assertNull(parser.progress("[5] MEDIA POSEIDON Wesselreal: who has 64 red sand for me?"));
        assertNull(parser.progress("TREE REWARD! Oak Wood x617"));
        assertNull(parser.progress(null));
    }

    @Test
    void the_reward_line_is_recognised() {
        assertTrue(parser.reward("TREE REWARD! Birch Wood x203"));
        assertTrue(parser.reward("§a§lTREE REWARD! §fOak Wood x617"));
        assertFalse(parser.reward("Oak Tree progress: 100%"));
        assertFalse(parser.reward(null));
    }
}
