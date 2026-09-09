package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.regex.PatternSyntaxException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TreeLabelParserTest {

    private final TreeLabelParser parser = new TreeLabelParser(
        TreeLabelParser.DEFAULT_MARKER_REGEX, TreeLabelParser.DEFAULT_KIND_REGEX);

    @Test
    void a_regenerating_label_yields_its_kind_and_percent() {
        TreeLabelParser.Label label = parser.parse("DARK OAK TREE 80% regenerated");
        assertEquals(TreeKind.DARK_OAK, label.kind());
        assertEquals(80, label.percent());
    }

    @Test
    void colour_codes_are_stripped_first() {
        TreeLabelParser.Label label = parser.parse("§6BIRCH TREE §a20% §7regenerated");
        assertEquals(TreeKind.BIRCH, label.kind());
        assertEquals(20, label.percent());
    }

    @Test
    void a_marker_without_a_known_kind_keeps_the_percent_and_no_kind() {
        TreeLabelParser.Label label = parser.parse("SPRUCE TREE 34% regenerated");
        assertNull(label.kind());
        assertEquals(34, label.percent());
    }

    @Test
    void a_mushroom_label_is_mushroom() {
        assertEquals(TreeKind.MUSHROOM, parser.parse("MUSHROOM TREE 34% regenerated").kind());
    }

    @Test
    void a_line_without_the_marker_is_not_a_label() {
        assertNull(parser.parse("BIRCH TREE"));
        assertNull(parser.parse("[Lv 1] Bunny 8/8"));
        assertNull(parser.parse(""));
        assertNull(parser.parse(null));
    }

    @Test
    void percent_is_clamped_to_a_hundred() {
        assertEquals(100, parser.parse("OAK TREE 250% regenerated").percent());
    }

    @Test
    void a_broken_regex_is_refused_at_construction() {
        assertThrows(PatternSyntaxException.class,
            () -> new TreeLabelParser("(\\d+", TreeLabelParser.DEFAULT_KIND_REGEX));
    }
}
