package ru.smole.addon.bot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChannelIdTest {

    private static final String CHANNEL = "1234567890123456789";
    private static final String GUILD = "9876543210987654321";

    @Test
    void a_bare_snowflake_is_itself() {
        assertEquals(CHANNEL, ChannelId.parse(CHANNEL));
        assertEquals(CHANNEL, ChannelId.parse("  " + CHANNEL + "\n"));
    }

    @Test
    void a_copied_channel_link_yields_the_channel_not_the_guild() {
        // The guild id comes first in the path, so "last snowflake wins" is the rule
        // that makes this work — getting it backwards would post to a guild id and 404.
        assertEquals(CHANNEL,
            ChannelId.parse("https://discord.com/channels/" + GUILD + "/" + CHANNEL));
    }

    @Test
    void a_channel_mention_yields_the_channel() {
        assertEquals(CHANNEL, ChannelId.parse("<#" + CHANNEL + ">"));
    }

    @Test
    void anything_without_a_snowflake_yields_nothing() {
        assertEquals("", ChannelId.parse(""));
        assertEquals("", ChannelId.parse(null));
        assertEquals("", ChannelId.parse("general"));
        assertEquals("", ChannelId.parse("#general"));
        // Too short to be a snowflake: better to report "no channel set" than to post
        // at a number that cannot be one.
        assertEquals("", ChannelId.parse("12345"));
    }

    @Test
    void a_trailing_query_or_fragment_does_not_win_over_the_channel() {
        assertEquals(CHANNEL,
            ChannelId.parse("https://discord.com/channels/" + GUILD + "/" + CHANNEL + "?jump=42"));
    }
}
