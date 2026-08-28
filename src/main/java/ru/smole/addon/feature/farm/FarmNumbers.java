package ru.smole.addon.feature.farm;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The number side of everything the FARM mode prints: "$287.85K/сек" in, 287850 out, and back
 * again for the HUD.
 *
 * <p>Suffixes are accepted in both alphabets. The mode's resource pack draws a Cyrillic К and a
 * Latin K the same way, so which one the server actually sends cannot be told from a screenshot —
 * and reading "287.85К" as 287.85 is a thousandfold error in a figure a player spends money on.
 */
public final class FarmNumbers {

    private static final Pattern NUMBER =
            Pattern.compile("(-?\\d+(?:[.,]\\d+)?)\\s*(\\p{L}+)?");

    private FarmNumbers() {
    }

    /** The first number in the text with its suffix applied, or null when there is none. */
    public static Double parse(String text) {
        if (text == null || text.isEmpty()) return null;

        Matcher matcher = NUMBER.matcher(text);
        if (!matcher.find()) return null;

        double value;
        try {
            value = Double.parseDouble(matcher.group(1).replace(',', '.'));
        } catch (NumberFormatException ignored) {
            return null;
        }

        String suffix = matcher.group(2);
        if (suffix == null) return value;

        // A suffix this code does not know is a scale it cannot apply, and applying none would be
        // the same figure a thousand or a trillion times too small — in a number a player spends
        // against. Idle economies grow suffixes (Qa, Qi, Sx) the way this one grew B, so the
        // unknown case has to be a refusal rather than a bare number.
        double multiplier = suffix.length() == 1 ? multiplier(suffix.charAt(0)) : 0;
        return multiplier == 0 ? null : value * multiplier;
    }

    /** The scale of a suffix, or 0 when it is not one this code knows. */
    private static double multiplier(char suffix) {
        return switch (Character.toUpperCase(suffix)) {
            case 'K', 'К' -> 1e3;
            case 'M', 'М' -> 1e6;
            case 'B', 'В' -> 1e9;
            case 'T', 'Т' -> 1e12;
            default -> 0;
        };
    }

    public static String formatMoney(double value) {
        return "$" + formatCompact(value);
    }

    public static String formatCompact(double value) {
        double abs = Math.abs(value);

        if (abs >= 1e12) return trim(value / 1e12) + "T";
        if (abs >= 1e9) return trim(value / 1e9) + "B";
        if (abs >= 1e6) return trim(value / 1e6) + "M";
        if (abs >= 1e3) return trim(value / 1e3) + "K";

        return trim(value);
    }

    /**
     * A payback at the coarsest scale that still says something: seconds, minutes, hours, days.
     *
     * <p>Hours run all the way to a week before days take over. The purchases this ranks sit in the
     * tens of hours, which is exactly the band where the choice between two of them is decided, and
     * "1д" would erase the difference between a 25-hour payback and a 47-hour one.
     */
    public static String formatDuration(double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0) return "—";

        if (seconds < 60) return Math.round(seconds) + "с";
        if (seconds < 3_600) return Math.round(seconds / 60) + "м";
        if (seconds < 604_800) return Math.round(seconds / 3_600) + "ч";

        return Math.round(seconds / 86_400) + "д";
    }

    private static String trim(double value) {
        String text = String.format(Locale.ROOT, "%.2f", value);
        if (text.indexOf('.') < 0) return text;

        return text.replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
