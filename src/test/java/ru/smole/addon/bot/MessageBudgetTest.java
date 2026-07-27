package ru.smole.addon.bot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The truncation rule, which used to live as a private static in {@code CommandExecutor}
 * where no test could reach it.
 *
 * <p>What matters here is the tail: a list that quietly stops looks complete, and the
 * operator who asked for it is not at the keyboard to notice the difference. So every
 * case below checks the remainder count as well as the content.
 */
class MessageBudgetTest {

    @Test
    void a_list_that_fits_is_returned_whole_with_no_tail() {
        List<String> lines = List.of("alpha", "bravo", "charlie");

        String out = MessageBudget.fit(lines, 100);

        assertEquals("alpha\nbravo\ncharlie", out);
        assertFalse(out.contains("more"), out);
    }

    @Test
    void a_list_that_does_not_fit_is_truncated_and_the_tail_names_the_remainder() {
        // Six lines of 9 characters ("line-1" is 6, plus padding) against a budget that
        // admits exactly two of them.
        List<String> lines = List.of("aaaaaaaaa", "bbbbbbbbb", "ccccccccc",
            "ddddddddd", "eeeeeeeee");

        // Each accepted line costs length + 1, so 20 admits two and refuses the third.
        String out = MessageBudget.fit(lines, 20);

        assertEquals("aaaaaaaaa\nbbbbbbbbb\n… and 3 more", out);
    }

    @Test
    void the_boundary_is_where_one_more_line_would_not_fit() {
        List<String> lines = List.of("abcd", "efgh");

        // The second line is admitted while `written + length + 1 <= budget`, i.e. while
        // 4 + 4 + 1 = 9 fits. At 9 it is the last line that fits; at 8 it is refused and
        // the tail has to account for it. That is the boundary the tail exists for.
        assertEquals("abcd\nefgh", MessageBudget.fit(lines, 9));
        assertEquals("abcd\n… and 1 more", MessageBudget.fit(lines, 8));
    }

    @Test
    void an_empty_list_is_the_empty_string_and_never_claims_a_remainder() {
        assertEquals("", MessageBudget.fit(List.of(), 100));
        assertEquals("", MessageBudget.fit(new ArrayList<>(), 0));
    }

    @Test
    void a_single_line_longer_than_the_budget_yields_the_tail_alone() {
        List<String> lines = List.of("this line is far too long to fit anywhere");

        String out = MessageBudget.fit(lines, 10);

        // No leading newline: nothing was written before the tail, and a body that opens
        // with a blank line inside a code fence reads as a rendering bug.
        assertEquals("… and 1 more", out);
        assertFalse(out.startsWith("\n"), out);
    }

    @Test
    void an_over_long_line_stops_the_list_rather_than_being_skipped_over() {
        // break, not continue: the order the caller sorted into must survive, and a
        // count of what was dropped is only truthful if the drop is a suffix.
        List<String> lines = List.of("ok", "wwwwwwwwwwwwwwwwwwwwwwwwww", "also-ok");

        assertEquals("ok\n… and 2 more", MessageBudget.fit(lines, 20));
    }

    @Test
    void a_null_list_and_null_entries_do_not_throw() {
        assertEquals("", MessageBudget.fit(null, 100));
        assertEquals("a\n\nb", MessageBudget.fit(Arrays.asList("a", null, "b"), 100));
    }

    @Test
    void the_default_budget_leaves_room_under_discords_two_thousand_character_cap() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 500; i++) lines.add("module-" + i);

        String out = MessageBudget.fit(lines);

        assertTrue(out.length() < 2000, "length was " + out.length());
        assertTrue(out.endsWith(" more"), out);
    }
}
