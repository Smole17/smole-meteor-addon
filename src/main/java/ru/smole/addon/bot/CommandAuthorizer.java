package ru.smole.addon.bot;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Who is allowed to drive this client.
 *
 * <p>Ids are reduced to their digits before comparison, so the three things a person
 * actually pastes — {@code 123}, {@code <@123>}, {@code <@!123>}, with or without
 * spaces — all name the same user. An entry with no digits at all contributes nothing
 * rather than becoming a wildcard.
 *
 * <p><b>An empty allowlist denies everyone.</b> The alternative default would leave a
 * module that has a token but no list wide open to every member of the guild.
 */
public final class CommandAuthorizer {

    private final Set<String> allowed;

    public CommandAuthorizer(List<String> allowedIds) {
        Set<String> ids = new HashSet<>();
        if (allowedIds != null) {
            for (String raw : allowedIds) {
                String id = digitsOf(raw);
                if (!id.isEmpty()) ids.add(id);
            }
        }
        this.allowed = Set.copyOf(ids);
    }

    public boolean isAllowed(String userId) {
        if (allowed.isEmpty()) return false;
        String id = digitsOf(userId);
        return !id.isEmpty() && allowed.contains(id);
    }

    public boolean isEmpty() {
        return allowed.isEmpty();
    }

    private static String digitsOf(String raw) {
        if (raw == null) return "";
        StringBuilder digits = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
        }
        return digits.toString();
    }
}
