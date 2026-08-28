package ru.smole.addon.feature.farm;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a "Прокачки" menu item into a reading.
 *
 * <p>The lore is key/value throughout, in two punctuations: "Ключ » значение" for what the crop is
 * now and "Ключ: значение" for what the purchase would do. Splitting on the first of either and
 * switching on the key beats a pattern per line — the keys are the schema, and a line with no
 * separator ("Увеличивает доход культуры", "➤ Прокачать") is simply not a field.
 *
 * <p>The key "Прокачка" means the tier here and the level price on the crop's display. They never
 * meet: the two sources have a parser each.
 */
public final class MenuLoreParser {

    private static final Pattern PAIR = Pattern.compile("^(\\d+)\\s*/\\s*(\\d+)$");
    private static final Pattern PERCENT = Pattern.compile("([+-]?\\d+(?:[.,]\\d+)?)\\s*%");
    private static final Pattern INTEGER = Pattern.compile("(\\d+)");

    private MenuLoreParser() {
    }

    /** A reading, or null when this item is not a crop upgrade. */
    public static CropMenuReading parse(String name, List<String> lore, long seenAt) {
        if (name == null || name.isBlank() || lore == null) return null;

        int level = -1;
        int maxLevel = -1;
        int tier = -1;
        int maxTier = -1;

        Double bonus = null;
        Double income = null;
        Double nextBonus = null;
        Double nextIncome = null;
        Double cost = null;
        Integer requiredLevel = null;

        for (String raw : lore) {
            if (raw == null) continue;

            String line = raw.trim();
            int separator = separatorIndex(line);
            if (separator < 0) continue;

            String key = line.substring(0, separator).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(separator + 1).trim();

            switch (key) {
                case "культура" -> {
                    int[] pair = pair(value);
                    if (pair != null) {
                        level = pair[0];
                        maxLevel = pair[1];
                    }
                }
                case "прокачка" -> {
                    int[] pair = pair(value);
                    if (pair != null) {
                        tier = pair[0];
                        maxTier = pair[1];
                    }
                }
                case "бонус" -> bonus = percent(value);
                case "доход" -> income = FarmNumbers.parse(value);
                case "след. бонус" -> nextBonus = percent(value);
                case "след. доход" -> nextIncome = FarmNumbers.parse(value);
                case "стоимость" -> cost = FarmNumbers.parse(value);
                case "нужен ур. культуры" -> requiredLevel = integer(value);
                default -> {
                }
            }
        }

        if (level < 0 || tier < 0 || income == null) return null;

        return new CropMenuReading(name.trim(), level, maxLevel, tier, maxTier,
                bonus == null ? 0.0 : bonus, income, nextBonus, nextIncome, cost, requiredLevel, seenAt);
    }

    /** The first of the two separators the lore uses, whichever comes first on the line. */
    private static int separatorIndex(String line) {
        int chevron = line.indexOf('»');
        int colon = line.indexOf(':');

        if (chevron < 0) return colon;
        if (colon < 0) return chevron;

        return Math.min(chevron, colon);
    }

    private static int[] pair(String value) {
        Matcher matcher = PAIR.matcher(value.trim());
        if (!matcher.matches()) return null;

        return new int[]{Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))};
    }

    /** "+30%" as 0.30. */
    private static Double percent(String value) {
        Matcher matcher = PERCENT.matcher(value);
        if (!matcher.find()) return null;

        try {
            return Double.parseDouble(matcher.group(1).replace(',', '.').replace("+", "")) / 100.0;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** "10 ✗" as 10 — the tick is decoration, the levels are compared here. */
    private static Integer integer(String value) {
        Matcher matcher = INTEGER.matcher(value);
        if (!matcher.find()) return null;

        try {
            return Integer.valueOf(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
