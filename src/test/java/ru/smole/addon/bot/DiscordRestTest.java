package ru.smole.addon.bot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Only the pure parts. Everything else in {@link DiscordRest} is one HTTP call.
 *
 * <p>Failures are logged at warn now, which is the level a Minecraft client actually
 * writes out — so these URLs go somewhere a human reads, and two of the four routes
 * carry a token in the path.
 */
class DiscordRestTest {

    private static final String SECRET = "aW50ZXJhY3Rpb24tdG9rZW4";

    @Test
    void an_interaction_token_never_reaches_the_log() {
        String url = DiscordRest.API + "/interactions/1234567890/" + SECRET + "/callback";
        String redacted = DiscordRest.redact(url);

        assertFalse(redacted.contains(SECRET), redacted);
        assertEquals(DiscordRest.API + "/interactions/1234567890/<token>", redacted);
    }

    @Test
    void a_webhook_token_never_reaches_the_log() {
        String url = DiscordRest.API + "/webhooks/999/" + SECRET + "/messages/@original";
        String redacted = DiscordRest.redact(url);

        assertFalse(redacted.contains(SECRET), redacted);
        assertEquals(DiscordRest.API + "/webhooks/999/<token>", redacted);
    }

    @Test
    void a_url_with_no_token_in_it_is_left_alone() {
        // The channel endpoint is the one whose failures matter most; it must stay
        // legible, id and all, or the warning cannot tell the operator where to look.
        String url = DiscordRest.channelEndpoint("42");
        assertEquals(url, DiscordRest.redact(url));
        assertEquals(DiscordRest.API + "/users/@me", DiscordRest.redact(DiscordRest.API + "/users/@me"));
    }

    @Test
    void a_truncated_token_route_is_not_mangled() {
        // No second path segment means there is no token to hide, and substring
        // arithmetic on a missing separator is where this kind of helper goes wrong.
        String url = DiscordRest.API + "/webhooks/999";
        assertEquals(url, DiscordRest.redact(url));
        assertEquals("", DiscordRest.redact(null));
    }
}
