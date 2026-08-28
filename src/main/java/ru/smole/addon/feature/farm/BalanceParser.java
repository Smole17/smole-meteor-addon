package ru.smole.addon.feature.farm;

import java.util.List;
import java.util.Locale;

/**
 * Reads the money panel out of the boss bar lines.
 *
 * <p>"Доходы" carries two figures — income per second with the boost, and without it in brackets.
 * Only the first is taken, which {@link FarmNumbers#parse} gives for free by stopping at the first
 * number it finds.
 *
 * <p>The panel is drawn with a resource pack, and a label and its figure may share one bar or sit
 * on two consecutive ones. Both are read: a label with no number of its own takes the next line's
 * — but only when that next line is itself bare. A line that carries a label of its own (its own
 * word before a number, whether that word is one this parser recognises or some other stat
 * entirely) is never borrowed: a figure that belongs to "Рейтинг #13" or to the other label is a
 * value that failed to be known for THIS field, and reading it anyway hands the player a number —
 * a balance, or worse an income, that they will spend real money against — that is not theirs.
 */
public final class BalanceParser {

    private static final String BALANCE = "баланс";
    private static final String INCOME = "доходы";

    private BalanceParser() {
    }

    /** A reading, or null when the panel carries neither figure. */
    public static AccountReading parse(List<String> lines, long seenAt) {
        if (lines == null || lines.isEmpty()) return null;

        Double balance = null;
        Double income = null;

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line == null) continue;

            String lower = line.toLowerCase(Locale.ROOT);

            // Separate ifs, not else-if: a line drawn narrow enough to carry both labels ("Баланс
            // 5.09B Доходы 20.53M", say) must yield both figures, not just whichever is checked
            // first.
            if (balance == null && lower.contains(BALANCE)) {
                balance = valueAt(lines, i, lower.indexOf(BALANCE) + BALANCE.length());
            }
            if (income == null && lower.contains(INCOME)) {
                income = valueAt(lines, i, lower.indexOf(INCOME) + INCOME.length());
            }
        }

        return balance == null && income == null ? null : new AccountReading(balance, income, seenAt);
    }

    /**
     * The number after the label, or — when the label stands alone — the one on the next line,
     * but only when that next line is itself bare. A line is bare when its content is nothing but
     * a value: it starts with a digit or a minus sign once trimmed. Anything else — "Рейтинг #13",
     * "Баланс 5.09B" borrowed by a stray "Доходы" line above it — carries a label of its own and
     * is never mistaken for the value of the label above it.
     */
    private static Double valueAt(List<String> lines, int index, int after) {
        Double own = FarmNumbers.parse(lines.get(index).substring(after));
        if (own != null) return own;

        if (index + 1 >= lines.size()) return null;

        String next = lines.get(index + 1);
        return next != null && isBareValue(next) ? FarmNumbers.parse(next) : null;
    }

    private static boolean isBareValue(String line) {
        String trimmed = line.trim();
        return !trimmed.isEmpty() && (Character.isDigit(trimmed.charAt(0)) || trimmed.charAt(0) == '-');
    }
}
