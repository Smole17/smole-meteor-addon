package ru.smole.addon.feature.superminer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The diagnostics line is one {@code String.format} with sixty-odd placeholders, and its
 * arguments are a comma list a screen away from them. Dropping a token means editing both,
 * and javac checks neither: a format that has one {@code %s} too many compiles, ships, and
 * throws {@link java.util.MissingFormatArgumentException} on the first tick with
 * diagnostics on — which is a crash in the client's tick loop, not a wrong log line.
 *
 * <p>That is not hypothetical. Removing the {@code no-grind} token left the {@code pb}
 * format one short and was caught by hand; removing {@code grind-still}'s {@code gs} token
 * left {@code | asc %s%s%s%s%s%s} with a sixth {@code %s} and no sixth string, and reached
 * the user as a crash at MinerDiagnostics:585. Counting by eye does not work at this width.
 *
 * <p>So this reads the source rather than the class: the mismatch exists in the text, and
 * there is no seam to reach it through at runtime without a Minecraft client behind it.
 */
class MinerDiagnosticsFormatTest {

    private static final Path SOURCE =
        Path.of("src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java");

    @Test
    void every_format_in_the_diagnostics_line_is_given_exactly_as_many_arguments_as_it_asks_for()
            throws IOException {
        String src = Files.readString(SOURCE);
        List<String> calls = formatCalls(src);
        assertTrue(calls.size() >= 2,
            "expected to find the diagnostics formats in the source, found " + calls.size());
        for (String call : calls) {
            int split = call.indexOf("\",\n");
            if (split < 0) continue;                       // format with no arguments at all
            String format = call.substring(0, split);
            String args = call.substring(split + 3);
            assertEquals(placeholders(format), arguments(args),
                "placeholder/argument mismatch in: " + firstLine(format));
        }
    }

    /** Every {@code String.format(...)} body in the file, brace-balanced. */
    private static List<String> formatCalls(String src) {
        List<String> out = new ArrayList<>();
        int at = 0;
        while ((at = src.indexOf("String.format(", at)) >= 0) {
            int open = at + "String.format(".length();
            int depth = 1;
            int i = open;
            boolean inString = false;
            for (; i < src.length() && depth > 0; i++) {
                char c = src.charAt(i);
                if (inString) {
                    if (c == '\\') i++;
                    else if (c == '"') inString = false;
                } else if (c == '"') inString = true;
                else if (c == '(') depth++;
                else if (c == ')') depth--;
            }
            out.add(src.substring(open, i - 1));
            at = i;
        }
        return out;
    }

    /** Conversions the format asks for. {@code %%} is a literal percent and asks for none. */
    private static int placeholders(String format) {
        Matcher m = Pattern.compile("%(?:[-+ 0,(#]*\\d*(?:\\.\\d+)?)?([a-zA-Z%])").matcher(format);
        int n = 0;
        while (m.find()) {
            if (!"%".equals(m.group(1))) n++;
        }
        return n;
    }

    /** Top-level commas separate arguments; commas inside calls, casts and strings do not. */
    private static int arguments(String args) {
        int depth = 0;
        int n = 1;
        boolean inString = false;
        boolean inChar = false;
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (inString) {
                if (c == '\\') i++;
                else if (c == '"') inString = false;
            } else if (inChar) {
                if (c == '\\') i++;
                else if (c == '\'') inChar = false;
            } else if (c == '"') inString = true;
            else if (c == '\'') inChar = true;
            else if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ',' && depth == 0) n++;
        }
        return n;
    }

    private static String firstLine(String format) {
        int nl = format.indexOf('\n');
        String head = nl < 0 ? format : format.substring(0, nl);
        return head.length() > 90 ? head.substring(0, 90) + "..." : head;
    }
}
