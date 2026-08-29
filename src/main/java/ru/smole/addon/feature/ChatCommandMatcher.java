package ru.smole.addon.feature;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Regex side of {@link AutoChatCommand}, kept free of Minecraft so it can be tested. */
public final class ChatCommandMatcher {

    private ChatCommandMatcher() {}

    /**
     * Compiles a rule's regex, or returns null when it does not compile. A rule is edited
     * character by character in the GUI, so half-written patterns are the normal case and
     * must not throw out of the chat listener.
     */
    public static Pattern compile(String regex) {
        if (regex == null || regex.isEmpty()) return null;

        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            return null;
        }
    }

    /**
     * Replaces {@code $1}..{@code $9} in the command with what the matcher captured.
     * {@code $$} is a literal dollar; anything else after a dollar — a digit the pattern
     * has no group for included — is left exactly as typed.
     */
    public static String expand(String command, Matcher matcher) {
        if (command == null || command.isEmpty()) return "";
        if (command.indexOf('$') < 0) return command;

        StringBuilder out = new StringBuilder(command.length());

        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);

            if (c != '$' || i + 1 >= command.length()) {
                out.append(c);
                continue;
            }

            char next = command.charAt(i + 1);

            if (next == '$') {
                out.append('$');
                i++;
                continue;
            }

            if (next < '1' || next > '9') {
                out.append(c);
                continue;
            }

            int group = next - '0';

            if (group > matcher.groupCount()) {
                out.append(c).append(next);
                i++;
                continue;
            }

            String value = matcher.group(group);
            if (value != null) out.append(value);
            i++;
        }

        return out.toString();
    }
}
