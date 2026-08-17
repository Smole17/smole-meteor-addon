package ru.smole.addon.feature.boss;

/**
 * The text side of a boss hologram: cleaning up what the server layers on top of the words, and
 * the countdown clock in both directions.
 *
 * <p>Which lines mean what is not decided here — {@link BossHologramScanner} owns the patterns, so
 * that a server rewording its holograms is a settings change rather than a rebuild.
 */
public final class BossText {

    private static final int SECTION_SIGN = '§';

    private BossText() {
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
