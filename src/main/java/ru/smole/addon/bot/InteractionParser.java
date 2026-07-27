package ru.smole.addon.bot;

import java.util.LinkedHashMap;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Turns an INTERACTION_CREATE payload into a {@link BotCommand}.
 *
 * <p>Returns null for anything that is not a chat-input command — pings, component
 * clicks, autocomplete — rather than throwing. This runs on the socket callback thread,
 * where an exception is invisible except as a command that silently never happened.
 */
public final class InteractionParser {

    /** Discord's InteractionType.APPLICATION_COMMAND. */
    private static final int APPLICATION_COMMAND = 2;

    private InteractionParser() {}

    public static BotCommand parse(String json) {
        JsonObject root = parseObject(json);
        if (root == null) return null;

        if (!root.has("type") || !root.get("type").isJsonPrimitive()) return null;
        try {
            if (root.get("type").getAsInt() != APPLICATION_COMMAND) return null;
        } catch (Exception e) {
            return null;
        }

        JsonObject data = object(root, "data");
        if (data == null) return null;

        String name = string(data, "name");
        if (name.isEmpty()) return null;

        Map<String, String> options = new LinkedHashMap<>();
        if (data.has("options") && data.get("options").isJsonArray()) {
            for (JsonElement element : data.getAsJsonArray("options")) {
                if (!element.isJsonObject()) continue;
                JsonObject option = element.getAsJsonObject();
                String key = string(option, "name");
                JsonElement value = option.get("value");
                // A sub-command carries nested options rather than a value; we register
                // no sub-commands, so anything non-primitive is not ours to read.
                if (key.isEmpty() || value == null || !value.isJsonPrimitive()) continue;
                options.put(key, value.getAsString());
            }
        }

        JsonObject user = null;
        JsonObject member = object(root, "member");
        if (member != null) user = object(member, "user");
        if (user == null) user = object(root, "user");

        return new BotCommand(
            name,
            options,
            user == null ? "" : string(user, "id"),
            user == null ? "" : string(user, "username"),
            string(root, "id"),
            string(root, "token"));
    }

    private static JsonObject parseObject(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent.has(key) && parent.get(key).isJsonObject() ? parent.getAsJsonObject(key) : null;
    }

    private static String string(JsonObject parent, String key) {
        if (!parent.has(key) || !parent.get(key).isJsonPrimitive()) return "";
        try {
            return parent.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }
}
