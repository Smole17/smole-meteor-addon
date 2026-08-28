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
 * on two consecutive ones. Both are read: a label with no number of its own takes the next line's.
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

            if (balance == null && lower.contains(BALANCE)) {
                balance = valueAt(lines, i, lower.indexOf(BALANCE) + BALANCE.length());
            } else if (income == null && lower.contains(INCOME)) {
                income = valueAt(lines, i, lower.indexOf(INCOME) + INCOME.length());
            }
        }

        return balance == null && income == null ? null : new AccountReading(balance, income, seenAt);
    }

    /** The number after the label, or — when the label stands alone — the one on the next line. */
    private static Double valueAt(List<String> lines, int index, int after) {
        Double own = FarmNumbers.parse(lines.get(index).substring(after));
        if (own != null) return own;

        return index + 1 < lines.size() ? FarmNumbers.parse(lines.get(index + 1)) : null;
    }
}
