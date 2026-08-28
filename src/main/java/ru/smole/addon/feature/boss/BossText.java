package ru.smole.addon.feature.boss;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text side of a boss hologram: cleaning up what the server layers on top of the words, and
 * the countdown clock in both directions.
 *
 * <p>Which lines mean what is not decided here — {@link BossHologramScanner} owns the patterns, so
 * that a server rewording its holograms is a settings change rather than a rebuild.
 */
public final class BossText {

    private static final int SECTION_SIGN = '§';

    /** One "21 мин." of a countdown spelled out in words; a line may carry up to three. */
    private static final Pattern UNIT = Pattern.compile("(?iu)(\\d{1,3})\\s*(ч|мин|сек)[а-яё]*");

    private BossText() {
    }

    /**
     * A countdown in either shape servers write it in — {@code 00:08:21} or "15 мин. 30 сек." — to
     * seconds; null when it is neither.
     */
    public static Long parseDuration(String text) {
        if (text == null || text.isEmpty()) return null;

        return text.indexOf(':') >= 0 ? parseClock(text) : parseUnits(text);
    }

    /** {@code HH:MM:SS} or {@code MM:SS} to seconds; null when the clock is malformed. */
    public static Long parseClock(String clock) {
        if (clock == null) return null;

        String[] parts = clock.split(":");
        if (parts.length < 2 || parts.length > 3) return null;

        long total = 0;
        for (String part : parts) {
            try {
                long value = Long.parseLong(part.trim());
                if (value < 0) return null;
                total = total * 60 + value;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        return total;
    }

    /**
     * "1 ч. 5 мин. 30 сек." to seconds. Missing fields are simply absent — a boss an hour away
     * reads "1 ч. 2 мин." and one about to spawn reads "45 сек.".
     */
    private static Long parseUnits(String text) {
        Matcher matcher = UNIT.matcher(text);

        long total = 0;
        boolean matched = false;

        while (matcher.find()) {
            total += Long.parseLong(matcher.group(1)) * unitSeconds(matcher.group(2));
            matched = true;
        }

        return matched ? total : null;
    }

    private static long unitSeconds(String unit) {
        return switch (unit.toLowerCase(Locale.ROOT)) {
            case "ч" -> 3600;
            case "мин" -> 60;
            default -> 1;
        };
    }

    /** Seconds back to the {@code HH:MM:SS} shape the server itself uses. */
    public static String formatClock(long seconds) {
        long clamped = Math.max(0, seconds);
        return String.format("%02d:%02d:%02d", clamped / 3600, (clamped % 3600) / 60, clamped % 60);
    }

    /**
     * Strips what the server layers on top of the words: legacy {@code §} codes and the private-use
     * glyphs its resource pack uses for icons. Both appear glued to boss names ("Демон преисподни"
     * plus a PUA glyph), so they are replaced by a space and the result is whitespace-collapsed.
     */
    public static String clean(String raw) {
        if (raw == null || raw.isEmpty()) return "";

        StringBuilder builder = new StringBuilder(raw.length());
        int index = 0;

        while (index < raw.length()) {
            int codePoint = raw.codePointAt(index);
            index += Character.charCount(codePoint);

            if (codePoint == SECTION_SIGN) {
                // Skip the format character that follows the section sign.
                if (index < raw.length()) index += Character.charCount(raw.codePointAt(index));
                continue;
            }

            if (isDroppable(codePoint) || Character.isSpaceChar(codePoint)) {
                builder.append(' ');
                continue;
            }

            builder.appendCodePoint(codePoint);
        }

        return builder.toString().replaceAll("\\s+", " ").trim();
    }

    private static boolean isDroppable(int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.PRIVATE_USE, Character.CONTROL, Character.FORMAT,
                 Character.SURROGATE, Character.UNASSIGNED -> true;
            default -> false;
        };
    }
}
