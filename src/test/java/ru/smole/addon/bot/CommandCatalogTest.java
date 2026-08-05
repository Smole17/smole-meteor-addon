package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;

/**
 * Discord validates the catalogue server-side and answers a violation with an opaque
 * HTTP 400 at registration time — which is to say, on the user's first launch, with the
 * bot silently having no commands. Asserting the rules here turns that into a test.
 */
class CommandCatalogTest {

    /** Discord's documented constraint on CHAT_INPUT command and option names. */
    private static final Pattern NAME = Pattern.compile("^[-_\\p{L}\\p{N}]{1,32}$");

    private static JsonArray catalog() {
        return JsonParser.parseString(CommandCatalog.json()).getAsJsonArray();
    }

    @Test
    void every_command_we_promised_is_registered() {
        List<String> names = new ArrayList<>();
        for (JsonElement e : catalog()) names.add(e.getAsJsonObject().get("name").getAsString());

        assertEquals(
            List.of("status", "miner", "pause", "say", "disconnect", "reconnect", "connect",
                "shot", "modules", "toggle"),
            names);
    }

    @Test
    void every_name_satisfies_discords_pattern_and_is_lowercase() {
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            String name = command.get("name").getAsString();
            assertTrue(NAME.matcher(name).matches(), "bad command name: " + name);
            assertEquals(name.toLowerCase(java.util.Locale.ROOT), name, "must be lowercase: " + name);

            for (JsonElement o : options(command)) {
                String option = o.getAsJsonObject().get("name").getAsString();
                assertTrue(NAME.matcher(option).matches(), "bad option name: " + option);
                assertEquals(option.toLowerCase(java.util.Locale.ROOT), option,
                    "must be lowercase: " + option);
            }
        }
    }

    @Test
    void every_description_is_within_one_to_a_hundred_characters() {
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            assertDescription(command);
            for (JsonElement o : options(command)) assertDescription(o.getAsJsonObject());
        }
    }

    @Test
    void required_options_come_before_optional_ones() {
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            boolean seenOptional = false;
            for (JsonElement o : options(command)) {
                boolean required = o.getAsJsonObject().has("required")
                    && o.getAsJsonObject().get("required").getAsBoolean();
                if (!required) seenOptional = true;
                else assertFalse(seenOptional,
                    "required option after an optional one in /" + command.get("name").getAsString());
            }
        }
    }

    @Test
    void every_command_is_a_chat_input_command() {
        for (JsonElement e : catalog()) {
            assertEquals(1, e.getAsJsonObject().get("type").getAsInt());
        }
    }

    @Test
    void pause_bounds_its_minutes_so_discord_rejects_nonsense_for_us() {
        JsonObject minutes = null;
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            if (!"pause".equals(command.get("name").getAsString())) continue;
            minutes = options(command).get(0).getAsJsonObject();
        }

        assertEquals("minutes", minutes.get("name").getAsString());
        assertEquals(4, minutes.get("type").getAsInt(), "INTEGER");
        assertEquals(1, minutes.get("min_value").getAsInt());
        assertEquals(240, minutes.get("max_value").getAsInt());
    }

    @Test
    void miner_offers_exactly_the_three_states_the_executor_understands() {
        JsonObject state = null;
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            if (!"miner".equals(command.get("name").getAsString())) continue;
            state = options(command).get(0).getAsJsonObject();
        }

        List<String> values = new ArrayList<>();
        for (JsonElement c : state.getAsJsonArray("choices")) {
            values.add(c.getAsJsonObject().get("value").getAsString());
        }
        assertEquals(List.of("start", "stop", "toggle"), values);
    }

    @Test
    void connect_takes_one_required_address() {
        JsonObject address = null;
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            if (!"connect".equals(command.get("name").getAsString())) continue;
            assertEquals(1, options(command).size(), "/connect should declare exactly one option");
            address = options(command).get(0).getAsJsonObject();
        }

        assertEquals("address", address.get("name").getAsString());
        assertEquals(3, address.get("type").getAsInt(), "STRING");
        assertTrue(address.get("required").getAsBoolean());
    }

    @Test
    void no_command_exceeds_discords_option_and_choice_limits() {
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            String name = command.get("name").getAsString();

            JsonArray commandOptions = options(command);
            assertTrue(commandOptions.size() <= 25, "/" + name + " declares more than 25 options");

            for (JsonElement o : commandOptions) {
                JsonObject option = o.getAsJsonObject();
                if (!option.has("choices")) continue;

                JsonArray choices = option.getAsJsonArray("choices");
                assertTrue(choices.size() <= 25,
                    "/" + name + " option " + option.get("name").getAsString()
                        + " declares more than 25 choices");

                for (JsonElement c : choices) {
                    String label = c.getAsJsonObject().get("name").getAsString();
                    assertTrue(!label.isEmpty() && label.length() <= 100,
                        "choice label out of range: " + label);
                }
            }
        }
    }

    @Test
    void the_name_constants_match_the_registered_names() {
        assertEquals("status", CommandCatalog.STATUS);
        assertEquals("miner", CommandCatalog.MINER);
        assertEquals("pause", CommandCatalog.PAUSE);
        assertEquals("say", CommandCatalog.SAY);
        assertEquals("disconnect", CommandCatalog.DISCONNECT);
        assertEquals("reconnect", CommandCatalog.RECONNECT);
        assertEquals("connect", CommandCatalog.CONNECT);
        assertEquals("shot", CommandCatalog.SHOT);
        assertEquals("modules", CommandCatalog.MODULES);
        assertEquals("toggle", CommandCatalog.TOGGLE);
    }

    private static JsonArray options(JsonObject command) {
        return command.has("options") ? command.getAsJsonArray("options") : new JsonArray();
    }

    private static void assertDescription(JsonObject o) {
        String description = o.get("description").getAsString();
        assertTrue(!description.isEmpty() && description.length() <= 100,
            "description out of range: " + description);
    }
}
