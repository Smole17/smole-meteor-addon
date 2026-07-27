package ru.smole.addon.bot;

import java.util.Locale;
import java.util.Map;

/**
 * One slash command, already separated from Discord's wire format.
 *
 * <p>Option values are kept as strings on purpose. Discord types them, but every
 * consumer here wants a string, an int or a boolean and has a sensible fallback for a
 * value that is missing or malformed — so a single stringly-typed map with three
 * total accessors beats a union type nobody would pattern-match on.
 */
public record BotCommand(
    String name,
    Map<String, String> options,
    String userId,
    String userName,
    String interactionId,
    String token
) {

    public BotCommand {
        name = name == null ? "" : name;
        options = options == null ? Map.of() : Map.copyOf(options);
        userId = userId == null ? "" : userId;
        userName = userName == null ? "" : userName;
        interactionId = interactionId == null ? "" : interactionId;
        token = token == null ? "" : token;
    }

    public String option(String key, String fallback) {
        String value = options.get(key);
        return value == null || value.isEmpty() ? fallback : value;
    }

    public int optionInt(String key, int fallback) {
        String value = options.get(key);
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public boolean optionBool(String key, boolean fallback) {
        String value = options.get(key);
        if (value == null) return fallback;
        String lower = value.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("true")) return true;
        if (lower.equals("false")) return false;
        return fallback;
    }
}
