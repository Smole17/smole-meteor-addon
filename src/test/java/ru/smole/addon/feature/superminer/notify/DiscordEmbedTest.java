package ru.smole.addon.feature.superminer.notify;

import java.util.List;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Body assembly and escaping — the half of the notifier that can be wrong without a
 * server being involved. A malformed body is dropped by Discord in silence, so a bug
 * here does not look like a bug; it looks like the alert never happening.
 */
class DiscordEmbedTest {

    private static NotifyEvent plain() {
        return NotifyEvent.of(NotifyKind.FAILSAFE, "Failsafe tripped", "forced rotation");
    }

    private static String build(NotifyEvent e, String mention, List<String> ctx,
                                List<String> attachments) {
        return DiscordEmbed.discord("SuperMiner", mention, e, ctx,
            "hypixel.net — Steve", attachments, "2026-07-25T12:00:00.000Z");
    }

    @Test
    void the_minimum_body_has_the_expected_shape() {
        String json = build(plain(), null, List.of(), List.of());
        assertEquals(
            "{\"username\":\"SuperMiner\",\"embeds\":[{\"title\":\"Failsafe tripped\","
                + "\"description\":\"forced rotation\",\"color\":15105570,"
                + "\"timestamp\":\"2026-07-25T12:00:00.000Z\","
                + "\"footer\":{\"text\":\"hypixel.net — Steve\"}}]}",
            json);
    }

    @Test
    void the_stripe_colour_follows_severity() {
        assertTrue(build(plain().withSeverity(Severity.CRITICAL), null, List.of(), List.of())
            .contains("\"color\":15158332"));
        assertTrue(build(plain().withSeverity(Severity.INFO), null, List.of(), List.of())
            .contains("\"color\":3447003"));
    }

    @Test
    void a_mention_becomes_the_message_content() {
        assertTrue(build(plain(), "<@42>", List.of(), List.of()).contains("\"content\":\"<@42>\""));
    }

    @Test
    void a_blank_mention_is_omitted_entirely() {
        assertFalse(build(plain(), "  ", List.of(), List.of()).contains("content"));
        assertFalse(build(plain(), null, List.of(), List.of()).contains("content"));
    }

    @Test
    void fields_become_embed_rows_in_order() {
        NotifyEvent e = plain().withFields(List.of(
            new NotifyEvent.Field("Uptime", "42 min", true),
            new NotifyEvent.Field("Blocks", "5128", true)));
        String json = build(e, null, List.of(), List.of());
        assertTrue(json.contains("\"fields\":[{\"name\":\"Uptime\",\"value\":\"42 min\","
            + "\"inline\":true},{\"name\":\"Blocks\",\"value\":\"5128\",\"inline\":true}]"), json);
    }

    @Test
    void chat_context_arrives_as_its_own_fenced_field() {
        String json = build(plain(), null, List.of("<Steve> hi", "<Admin> stop"), List.of());
        assertTrue(json.contains("\"name\":\"Chat\""), json);
        assertTrue(json.contains("<Steve> hi\\n<Admin> stop"), json);
        assertTrue(json.contains("```"), json);
    }

    @Test
    void empty_chat_context_adds_no_field() {
        assertFalse(build(plain(), null, List.of(), List.of()).contains("\"name\":\"Chat\""));
    }

    // === chat field cap =====================================================

    @Test
    void a_chat_line_at_exactly_the_field_cap_is_kept_in_full() {
        String line = "x".repeat(1000);
        String json = build(plain(), null, List.of(line), List.of());
        assertTrue(json.contains("\"value\":\"```\\n" + line + "\\n```\""), json);
    }

    @Test
    void a_chat_line_one_over_the_field_cap_is_dropped_entirely() {
        String line = "x".repeat(1001);
        String json = build(plain(), null, List.of(line), List.of());
        assertTrue(json.contains("\"value\":\"```\\n\\n```\""), json);
    }

    @Test
    void when_several_lines_overflow_the_oldest_is_dropped_and_survivors_stay_oldest_first() {
        String l1 = "A".repeat(300); // oldest — should not fit
        String l2 = "B".repeat(300);
        String l3 = "C".repeat(300);
        String l4 = "D".repeat(300); // newest — must survive
        String json = build(plain(), null, List.of(l1, l2, l3, l4), List.of());
        assertFalse(json.contains(l1), json);
        assertTrue(json.contains(
            "\"value\":\"```\\n" + l2 + "\\n" + l3 + "\\n" + l4 + "\\n```\""), json);
    }

    @Test
    void the_first_attachment_is_embedded_and_the_rest_are_listed() {
        String json = build(plain(), null, List.of(), List.of("game.jpg", "inventory.jpg"));
        assertTrue(json.contains("\"image\":{\"url\":\"attachment://game.jpg\"}"), json);
        assertTrue(json.contains("\"attachments\":[{\"id\":0,\"filename\":\"game.jpg\"},"
            + "{\"id\":1,\"filename\":\"inventory.jpg\"}]"), json);
    }

    @Test
    void no_attachments_means_no_image_and_no_attachments_array() {
        String json = build(plain(), null, List.of(), List.of());
        assertFalse(json.contains("image"));
        assertFalse(json.contains("attachments"));
    }

    // === escaping ==========================================================

    @Test
    void quotes_and_backslashes_are_escaped_so_the_body_stays_valid_json() {
        NotifyEvent e = NotifyEvent.of(NotifyKind.STATUS, "he said \"hi\"", "C:\\path");
        String json = build(e, null, List.of(), List.of());
        assertTrue(json.contains("he said \\\"hi\\\""), json);
        assertTrue(json.contains("C:\\\\path"), json);
    }

    @Test
    void control_characters_are_escaped() {
        NotifyEvent e = NotifyEvent.of(NotifyKind.STATUS, "a\nb\tc", "d\u0001e");
        String json = build(e, null, List.of(), List.of());
        assertTrue(json.contains("a\\nb\\tc"), json);
        assertTrue(json.contains("d\\u0001e"), json);
    }

    @Test
    void nulls_do_not_blow_up_the_builder() {
        String json = DiscordEmbed.discord(null, null,
            NotifyEvent.of(NotifyKind.STATUS, null, null), null, null, null, null);
        assertTrue(json.startsWith("{\"embeds\":"), json);
    }

    // === username (bot posts as itself; only a webhook needed this) =======

    @Test
    void a_blank_bot_name_omits_the_username_field() {
        // Bot messages have no username to override — only a webhook did. Emitting an
        // empty one puts a field in every payload that means nothing.
        String json = DiscordEmbed.discord("", null,
            NotifyEvent.of(NotifyKind.STATUS, "t", "d"), List.of(), null, List.of(), null);

        assertFalse(json.contains("\"username\""));
        assertTrue(json.startsWith("{\"embeds\":"));
    }

    @Test
    void a_present_bot_name_is_still_emitted() {
        String json = DiscordEmbed.discord("SuperMiner", null,
            NotifyEvent.of(NotifyKind.STATUS, "t", "d"), List.of(), null, List.of(), null);

        assertTrue(json.contains("\"username\":\"SuperMiner\""));
    }

    @Test
    void the_body_is_well_formed_json_in_every_blank_or_present_combination() {
        // The optional username and content fields carry their own trailing commas, so a
        // mistake in either one produces a doubled or missing separator — which Discord
        // answers by silently dropping the message rather than by an error. Parsing is the
        // only assertion that catches that; a `contains` check reads straight past it.
        // Attachments are included too since they add their own optional, comma-joined
        // segments (the embedded image and the top-level attachments array) after the
        // part this task changed.
        List<List<String>> attachmentsCases = List.of(List.of(), List.of("game.jpg"));
        for (String botName : new String[] {"", "SuperMiner"}) {
            for (String mention : new String[] {"", "<@1>"}) {
                for (List<String> attachments : attachmentsCases) {
                    String json = DiscordEmbed.discord(botName, mention,
                        NotifyEvent.of(NotifyKind.STATUS, "t", "d"), List.of(), "footer",
                        attachments, "2026-07-27T00:00:00Z");

                    JsonObject parsed = assertDoesNotThrow(
                        () -> JsonParser.parseString(json).getAsJsonObject(),
                        "malformed JSON for botName=\"" + botName + "\" mention=\"" + mention
                            + "\" attachments=" + attachments);

                    assertEquals(!botName.isEmpty(), parsed.has("username"));
                    assertEquals(!mention.isEmpty(), parsed.has("content"));
                    assertTrue(parsed.has("embeds"));
                    assertEquals(!attachments.isEmpty(), parsed.has("attachments"));
                }
            }
        }
    }
}
