package ru.smole.addon.feature.farm;

import java.util.List;
import java.util.Locale;
import java.util.Set;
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

    /** Every key {@link #parse} switches on. Kept beside the switch, not derived from it — Java
     *  cannot switch on a {@link Set}, so the two must be read together when either changes. */
    private static final Set<String> KNOWN_KEYS = Set.of(
            "культура", "прокачка", "бонус", "доход",
            "след. бонус", "след. доход", "стоимость", "нужен ур. культуры");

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
        boolean malformed = false;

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
                    } else {
                        malformed = true;
                    }
                }
                case "прокачка" -> {
                    int[] pair = pair(value);
                    if (pair != null) {
                        tier = pair[0];
                        maxTier = pair[1];
                    } else {
                        malformed = true;
                    }
                }
                case "бонус" -> {
                    bonus = percent(value);
                    if (bonus == null) malformed = true;
                }
                case "доход" -> {
                    income = FarmNumbers.parse(value);
                    if (income == null) malformed = true;
                }
                case "след. бонус" -> {
                    nextBonus = percent(value);
                    if (nextBonus == null) malformed = true;
                }
                case "след. доход" -> {
                    nextIncome = FarmNumbers.parse(value);
                    if (nextIncome == null) malformed = true;
                }
                case "стоимость" -> {
                    cost = FarmNumbers.parse(value);
                    if (cost == null) malformed = true;
                }
                case "нужен ур. культуры" -> {
                    requiredLevel = integer(value);
                    if (requiredLevel == null) malformed = true;
                }
                default -> {
                }
            }
        }

        if (malformed) return null;
        if (level < 0 || tier < 0 || bonus == null || income == null) return null;

        return new CropMenuReading(name.trim(), level, maxLevel, tier, maxTier,
                bonus, income, nextBonus, nextIncome, cost, requiredLevel, seenAt);
    }

    /**
     * True when at least one line's key is one this parser understands, even though the item as a
     * whole failed to parse. Most slots in any GUI are not crop upgrades at all — a torch, a
     * "Закрыть" button, empty glass — and dumping every one of those to the debug log the moment a
     * single real upgrade goes unreadable would bury the line that matters in noise. This is the
     * filter {@code Farm.readMenu} uses to log only the slots that at least look like an upgrade.
     */
    public static boolean hasRecognisedKey(List<String> lore) {
        if (lore == null) return false;

        for (String raw : lore) {
            if (raw == null) continue;

            String line = raw.trim();
            int separator = separatorIndex(line);
            if (separator < 0) continue;

            String key = line.substring(0, separator).trim().toLowerCase(Locale.ROOT);
            if (KNOWN_KEYS.contains(key)) return true;
        }

        return false;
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
