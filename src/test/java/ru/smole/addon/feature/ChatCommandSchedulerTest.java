package ru.smole.addon.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class ChatCommandSchedulerTest {

    private static ChatCommandRow row(String regex, int delay, int cooldown) {
        return new ChatCommandRow(regex, "/cmd", delay, cooldown, false);
    }

    /** Runs n ticks and returns everything that came due, in order. */
    private static List<String> ticks(ChatCommandScheduler scheduler, int n) {
        List<String> sent = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) sent.addAll(scheduler.tick());
        return sent;
    }

    @Test
    void a_command_is_held_for_the_configured_delay() {
        ChatCommandScheduler scheduler = new ChatCommandScheduler();

        assertTrue(scheduler.offer(row("a", 3, 0), "/tpaccept Smole"));

        assertEquals(List.of(), ticks(scheduler, 2));
        assertEquals(List.of("/tpaccept Smole"), scheduler.tick());
        assertEquals(List.of(), ticks(scheduler, 5));
    }

    @Test
    void a_rule_without_a_delay_sends_on_the_next_tick() {
        ChatCommandScheduler scheduler = new ChatCommandScheduler();

        scheduler.offer(row("a", 0, 0), "/gg");

        assertEquals(List.of("/gg"), scheduler.tick());
    }

    @Test
    void a_rule_takes_no_second_trigger_while_its_command_is_still_in_flight() {
        ChatCommandScheduler scheduler = new ChatCommandScheduler();
        ChatCommandRow rule = row("a", 3, 0);

        assertTrue(scheduler.offer(rule, "/first"));
        assertFalse(scheduler.offer(rule, "/second"));

        assertEquals(List.of("/first"), ticks(scheduler, 4));
    }

    @Test
    void a_rule_is_blocked_until_its_cooldown_runs_out() {
        ChatCommandScheduler scheduler = new ChatCommandScheduler();
        ChatCommandRow rule = row("a", 0, 3);

        scheduler.offer(rule, "/first");
        assertEquals(List.of("/first"), scheduler.tick());

        // The cooldown is counted from the send, not from the match, and lasts exactly
        // as many ticks as it says: two of the three have gone by here.
        assertFalse(scheduler.offer(rule, "/blocked"));
        assertEquals(List.of(), ticks(scheduler, 2));
        assertFalse(scheduler.offer(rule, "/still blocked"));

        assertEquals(List.of(), ticks(scheduler, 1));
        assertTrue(scheduler.offer(rule, "/second"));
        assertEquals(List.of("/second"), scheduler.tick());
    }

    @Test
    void rules_wait_independently_and_come_due_in_the_order_they_were_offered() {
        ChatCommandScheduler scheduler = new ChatCommandScheduler();

        scheduler.offer(row("a", 2, 0), "/slow");
        scheduler.offer(row("b", 2, 0), "/also slow");

        assertEquals(List.of(), scheduler.tick());
        assertEquals(List.of("/slow", "/also slow"), scheduler.tick());
    }

    @Test
    void clear_forgets_both_the_queue_and_the_cooldowns() {
        ChatCommandScheduler scheduler = new ChatCommandScheduler();
        ChatCommandRow rule = row("a", 5, 100);

        scheduler.offer(rule, "/dropped");
        scheduler.clear();

        assertEquals(List.of(), ticks(scheduler, 10));
        assertTrue(scheduler.offer(rule, "/fresh"));
    }

    @Test
    void state_for_a_rule_that_is_no_longer_configured_is_dropped() {
        ChatCommandScheduler scheduler = new ChatCommandScheduler();
        ChatCommandRow edited = row("a", 0, 100);

        scheduler.offer(edited, "/first");
        assertEquals(List.of("/first"), scheduler.tick());
        assertFalse(scheduler.offer(edited, "/blocked"));

        // The row was edited away in the GUI: its long cooldown must not outlive it.
        scheduler.retain(List.of(row("b", 0, 100)));

        assertTrue(scheduler.offer(edited, "/fresh"));
    }
}
