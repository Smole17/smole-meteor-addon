package ru.smole.addon.feature.superminer.failsafe;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rate limit — the part of the webhook that can be wrong without a server
 *  being involved. */
class WebhookTest {

    // === the rate limit ====================================================

    @Test
    void the_first_message_goes_out_immediately() {
        List<String> sent = new ArrayList<>();
        WebhookNotifier n = new WebhookNotifier(60_000L, sent::add);
        assertTrue(n.send("body", 0L));
        assertEquals(List.of("body"), sent);
    }

    @Test
    void a_flapping_detector_cannot_flood_the_channel() {
        // Discord answers a flood with 429 and then silence — exactly when the one
        // message that matters is trying to get through.
        List<String> sent = new ArrayList<>();
        WebhookNotifier n = new WebhookNotifier(60_000L, sent::add);
        for (long t = 0; t < 60_000L; t += 1000L) n.send("body", t);
        assertEquals(1, sent.size(), "sent " + sent.size() + " messages inside the window");
    }

    @Test
    void the_next_message_goes_out_once_the_window_has_passed() {
        List<String> sent = new ArrayList<>();
        WebhookNotifier n = new WebhookNotifier(60_000L, sent::add);
        n.send("a", 0L);
        assertFalse(n.send("b", 59_999L));
        assertTrue(n.send("c", 60_000L));
        assertEquals(List.of("a", "c"), sent);
    }

    @Test
    void reset_clears_the_limit_so_a_new_session_is_never_silenced() {
        List<String> sent = new ArrayList<>();
        WebhookNotifier n = new WebhookNotifier(60_000L, sent::add);
        n.send("a", 0L);
        n.reset();
        assertTrue(n.send("b", 1L));
    }

    @Test
    void an_empty_body_is_never_sent() {
        List<String> sent = new ArrayList<>();
        WebhookNotifier n = new WebhookNotifier(0L, sent::add);
        assertFalse(n.send(null, 0L));
        assertFalse(n.send("", 0L));
        assertTrue(sent.isEmpty());
    }
}
