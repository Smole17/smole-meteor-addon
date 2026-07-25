package ru.smole.addon.feature.superminer.failsafe;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Payload assembly and the rate limit — the two parts of the webhook that can be
 *  wrong without a server being involved. */
class WebhookTest {

    @Test
    void the_payload_has_the_expected_shape() {
        String json = WebhookPayload.discord("SuperMiner", null, "forced rotation", "at 100 64 -20");
        assertEquals(
            "{\"username\":\"SuperMiner\",\"embeds\":[{\"title\":\"forced rotation\","
                + "\"description\":\"at 100 64 -20\",\"color\":15158332}]}",
            json);
    }

    @Test
    void a_mention_becomes_the_message_content() {
        String json = WebhookPayload.discord("SuperMiner", "@everyone", "teleport", "x");
        assertTrue(json.contains("\"content\":\"@everyone\""));
    }

    @Test
    void a_blank_mention_is_omitted_entirely() {
        assertFalse(WebhookPayload.discord("SuperMiner", "  ", "t", "d").contains("content"));
        assertFalse(WebhookPayload.discord("SuperMiner", null, "t", "d").contains("content"));
    }

    @Test
    void quotes_and_backslashes_are_escaped_so_the_body_stays_valid_json() {
        // A player name or a server message can contain either, and a malformed body
        // is silently dropped by Discord — the alert simply never arrives.
        String json = WebhookPayload.discord("bot", null, "he said \"hi\"", "C:\\path");
        assertTrue(json.contains("he said \\\"hi\\\""), json);
        assertTrue(json.contains("C:\\\\path"), json);
    }

    @Test
    void control_characters_are_escaped() {
        String json = WebhookPayload.discord("bot", null, "a\nb\tc", "d\u0001e");
        assertTrue(json.contains("a\\nb\\tc"), json);
        assertTrue(json.contains("d\\u0001e"), json);
    }

    @Test
    void nulls_do_not_blow_up_the_builder() {
        String json = WebhookPayload.discord(null, null, null, null);
        assertTrue(json.startsWith("{\"username\":\"\""), json);
    }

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
