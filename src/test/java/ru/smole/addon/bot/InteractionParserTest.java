package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class InteractionParserTest {

    private static final String GUILD_COMMAND = """
        {
          "id": "9001",
          "type": 2,
          "token": "int-token",
          "member": {"user": {"id": "123", "username": "slava"}},
          "data": {
            "name": "pause",
            "options": [{"name": "minutes", "type": 4, "value": 15}]
          }
        }
        """;

    private static final String DM_COMMAND = """
        {
          "id": "9002",
          "type": 2,
          "token": "int-token-2",
          "user": {"id": "456", "username": "someone"},
          "data": {"name": "status"}
        }
        """;

    @Test
    void a_guild_command_is_read_from_member_user() {
        BotCommand cmd = InteractionParser.parse(GUILD_COMMAND);

        assertNotNull(cmd);
        assertEquals("pause", cmd.name());
        assertEquals("123", cmd.userId());
        assertEquals("slava", cmd.userName());
        assertEquals("9001", cmd.interactionId());
        assertEquals("int-token", cmd.token());
        assertEquals(15, cmd.optionInt("minutes", 5));
    }

    @Test
    void a_dm_command_is_read_from_the_top_level_user() {
        BotCommand cmd = InteractionParser.parse(DM_COMMAND);

        assertNotNull(cmd);
        assertEquals("status", cmd.name());
        assertEquals("456", cmd.userId());
        assertTrue(cmd.options().isEmpty());
    }

    @Test
    void booleans_and_strings_survive_the_round_trip() {
        BotCommand cmd = InteractionParser.parse("""
            {"id":"1","type":2,"token":"t","user":{"id":"9","username":"u"},
             "data":{"name":"shot","options":[{"name":"inventory","type":5,"value":true}]}}
            """);

        assertNotNull(cmd);
        assertTrue(cmd.optionBool("inventory", false));
        assertEquals("true", cmd.option("inventory", ""));
    }

    @Test
    void a_missing_option_falls_back_without_throwing() {
        BotCommand cmd = InteractionParser.parse(DM_COMMAND);

        assertNotNull(cmd);
        assertEquals("fallback", cmd.option("nope", "fallback"));
        assertEquals(7, cmd.optionInt("nope", 7));
        assertTrue(cmd.optionBool("nope", true));
    }

    @Test
    void an_unparseable_option_value_falls_back_rather_than_throwing() {
        BotCommand cmd = InteractionParser.parse("""
            {"id":"1","type":2,"token":"t","user":{"id":"9","username":"u"},
             "data":{"name":"pause","options":[{"name":"minutes","type":3,"value":"soon"}]}}
            """);

        assertNotNull(cmd);
        assertEquals(5, cmd.optionInt("minutes", 5));
    }

    @Test
    void a_non_primitive_option_value_is_skipped() {
        BotCommand cmd = InteractionParser.parse("""
            {"id":"1","type":2,"token":"t","user":{"id":"9","username":"u"},
             "data":{"name":"miner","options":[{"name":"sub","type":1,"options":[]}]}}
            """);

        assertNotNull(cmd);
        assertTrue(cmd.options().isEmpty());
    }

    @Test
    void non_command_interactions_are_not_our_business() {
        // type 1 is PING, type 3 is a component click.
        assertNull(InteractionParser.parse("{\"id\":\"1\",\"type\":1}"));
        assertNull(InteractionParser.parse("{\"id\":\"1\",\"type\":3,\"data\":{\"name\":\"x\"}}"));
    }

    @Test
    void garbage_returns_null_instead_of_throwing() {
        assertNull(InteractionParser.parse("not json"));
        assertNull(InteractionParser.parse("[]"));
        assertNull(InteractionParser.parse(null));
        assertNull(InteractionParser.parse("{\"type\":2}"));
        assertNull(InteractionParser.parse("{\"type\":2,\"data\":{}}"));
    }
}
