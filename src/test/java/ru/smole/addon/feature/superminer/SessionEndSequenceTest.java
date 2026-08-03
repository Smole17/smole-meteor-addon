package ru.smole.addon.feature.superminer;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionEndSequenceTest {

    @Test
    void nothing_is_due_before_the_first_gap() {
        // The tick that opens the sequence is the tick that releases the attack key;
        // a command in that same tick is a shape no hand produces.
        SessionEndSequence s = new SessionEndSequence(List.of("/spawn"), 1_000L, 1_000L);

        assertNull(s.next(1_000L));
        assertNull(s.next(1_999L));
        assertEquals("/spawn", s.next(2_000L));
    }

    @Test
    void commands_come_out_in_order_one_gap_apart() {
        SessionEndSequence s = new SessionEndSequence(
            List.of("/sell all", "/spawn", ".disconnect"), 0L, 1_000L);

        assertEquals("/sell all", s.next(1_000L));
        assertNull(s.next(1_500L));
        assertEquals("/spawn", s.next(2_000L));
        assertNull(s.next(2_999L));
        assertEquals(".disconnect", s.next(3_000L));
    }

    @Test
    void a_stall_hands_out_the_backlog_one_per_call() {
        // A lag spike must not dump three lines into chat in a single tick.
        SessionEndSequence s = new SessionEndSequence(List.of("a", "b", "c"), 0L, 1_000L);

        assertEquals("a", s.next(9_000L));
        assertEquals("b", s.next(9_000L));
        assertEquals("c", s.next(9_000L));
        assertNull(s.next(9_000L));
    }

    @Test
    void done_only_after_the_last_command() {
        SessionEndSequence s = new SessionEndSequence(List.of("a", "b"), 0L, 1_000L);

        assertFalse(s.done());
        s.next(1_000L);
        assertFalse(s.done());
        s.next(2_000L);
        assertTrue(s.done());
        assertNull(s.next(3_000L));
    }

    @Test
    void an_empty_list_is_done_immediately() {
        assertTrue(new SessionEndSequence(List.of(), 0L, 1_000L).done());
        assertTrue(new SessionEndSequence(null, 0L, 1_000L).done());
    }

    @Test
    void blank_entries_are_dropped_and_consume_no_slot() {
        SessionEndSequence s = new SessionEndSequence(
            Arrays.asList("  ", "/spawn", null, "", " /home "), 0L, 1_000L);

        assertEquals("/spawn", s.next(1_000L));
        assertEquals("/home", s.next(2_000L));
        assertTrue(s.done());
    }
}
