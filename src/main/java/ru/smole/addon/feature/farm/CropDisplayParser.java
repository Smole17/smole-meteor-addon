package ru.smole.addon.feature.farm;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the lines of one crop's {@code text_display} into a reading.
 *
 * <p>Every crop is a single display entity, so all its lines arrive together and there is no
 * pairing to do — unlike the boss holograms, whose scanner this deliberately does not reuse.
 *
 * <p>Lines are matched by anchor, not by position: the mode prints a different number of them for a
 * maxed crop, and a display that has lost a line to a font glyph still parses.
 *
 * <p>The income of the next level is the one line with no label of its own — a bare "$1.8K/сек"
 * directly under the current income. It is recognised by its shape, which is why the pattern is
 * anchored at both ends: "След. дроп: 26 сек." sits in that same slot on a maxed crop.
 */
public final class CropDisplayParser {

    private static final Pattern LEVEL = Pattern.compile("(?iu)^Уровень\\s*:\\s*(\\d+)\\s*/\\s*(\\d+)$");
    private static final Pattern INCOME = Pattern.compile("(?iu)^Доход\\s*:\\s*(.+)$");
    private static final Pattern COST = Pattern.compile("(?iu)^Прокачка\\s*:\\s*(.+)$");
    private static final Pattern BARE_INCOME =
            Pattern.compile("(?iu)^\\$?\\s*[\\d.,]+\\s*\\p{L}*\\s*/\\s*сек\\.?$");

    private CropDisplayParser() {
    }

    /** A reading, or null when these lines are not a crop display. */
    public static CropDisplayReading parse(List<String> lines, long seenAt) {
        if (lines == null || lines.isEmpty()) return null;

        List<String> trimmed = new ArrayList<>(lines.size());
        for (String line : lines) trimmed.add(line == null ? "" : line.trim());

        int levelLine = -1;
        int level = 0;
        int maxLevel = 0;

        for (int i = 0; i < trimmed.size(); i++) {
            Matcher matcher = LEVEL.matcher(trimmed.get(i));
            if (!matcher.matches()) continue;

            level = Integer.parseInt(matcher.group(1));
            maxLevel = Integer.parseInt(matcher.group(2));
            levelLine = i;
            break;
        }

        if (levelLine < 0) return null;

        String crop = nameAbove(trimmed, levelLine);
        if (crop == null) return null;

        Double income = null;
        Double nextIncome = null;

        for (int i = levelLine + 1; i < trimmed.size(); i++) {
            Matcher matcher = INCOME.matcher(trimmed.get(i));
            if (!matcher.matches()) continue;

            income = FarmNumbers.parse(matcher.group(1));

            int next = i + 1;
            while (next < trimmed.size() && trimmed.get(next).isEmpty()) next++;

            if (next < trimmed.size() && BARE_INCOME.matcher(trimmed.get(next)).matches()) {
                nextIncome = FarmNumbers.parse(trimmed.get(next));
            }

            break;
        }

        if (income == null) return null;

        Double cost = null;
        for (String line : trimmed) {
            Matcher matcher = COST.matcher(line);
            if (!matcher.matches()) continue;

            cost = FarmNumbers.parse(matcher.group(1));
            break;
        }

        return new CropDisplayReading(crop, level, maxLevel, income, nextIncome, cost, seenAt);
    }

    /** The nearest non-empty line above the level, which is where the mode puts the crop name. */
    private static String nameAbove(List<String> lines, int levelLine) {
        for (int i = levelLine - 1; i >= 0; i--) {
            if (!lines.get(i).isEmpty()) return lines.get(i);
        }

        return null;
    }
}
