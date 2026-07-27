package ru.smole.addon.bot;

import java.util.List;

/**
 * Fits a list of lines into a Discord message body, and says so when it could not.
 *
 * <p>It lives here rather than as a private static inside {@code CommandExecutor}
 * because it is pure logic over a {@code List<String>} — no client, no network, no
 * threading — and {@code CommandExecutor} is the deliberately-untested game edge. The
 * off-by-one in "does this line still fit" and the arithmetic behind "… and N more" are
 * exactly the sort of thing that is wrong once and then wrong forever, unnoticed,
 * because the person it is wrong for is asleep.
 *
 * <p><b>The tail is not decoration.</b> A list that quietly stops looks complete. The
 * operator asked {@code /modules} precisely because they cannot see the client, so a
 * truncation that does not announce itself is a wrong answer, not a short one.
 */
public final class MessageBudget {

    /**
     * Discord's message body cap is 2000 characters. This leaves room for the tail, for
     * the code fence the caller wraps the result in, and for a margin that means a
     * newly-registered module can never be the thing that pushes a reply over.
     */
    public static final int DISCORD_LIST_BUDGET = 1800;

    private MessageBudget() {}

    /** {@link #fit(List, int)} against {@link #DISCORD_LIST_BUDGET}. */
    public static String fit(List<String> lines) {
        return fit(lines, DISCORD_LIST_BUDGET);
    }

    /**
     * Joins {@code lines} with newlines for as long as they fit inside {@code budget},
     * then appends {@code "… and N more"} naming everything left over.
     *
     * <p>Each line is charged its own length plus one for the separator, including the
     * first — a deliberate over-charge of one character that keeps the arithmetic
     * uniform and costs nothing at any real budget.
     *
     * <p>A line that does not fit <em>stops</em> the list rather than being skipped
     * over. Skipping would leave the caller's ordering full of holes and would make the
     * remainder count describe a scatter rather than a suffix; the count is only
     * truthful if what was dropped is everything after a point.
     *
     * @param lines  the lines, in the order they should appear; null is treated as
     *               empty and null entries as blank lines
     * @param budget characters available to the joined lines, before the tail
     * @return the joined lines, the tail alone when not even the first line fits, or the
     *         empty string for an empty input — never null, never with a leading newline
     */
    public static String fit(List<String> lines, int budget) {
        if (lines == null || lines.isEmpty()) return "";

        StringBuilder sb = new StringBuilder(Math.max(16, Math.min(budget, 4096)));
        int shown = 0;
        for (String raw : lines) {
            String line = raw == null ? "" : raw;
            if (sb.length() + line.length() + 1 > budget) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
            shown++;
        }

        if (shown < lines.size()) {
            // No separator when nothing fit: a body that opens with a blank line inside
            // a code fence reads as a rendering fault rather than as a truncation.
            if (sb.length() > 0) sb.append('\n');
            sb.append("… and ").append(lines.size() - shown).append(" more");
        }
        return sb.toString();
    }
}
