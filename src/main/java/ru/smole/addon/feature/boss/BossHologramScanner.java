package ru.smole.addon.feature.boss;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.smole.addon.feature.boss.BossReading;
import ru.smole.addon.feature.boss.BossText;
import ru.smole.addon.feature.boss.HologramLine;

/**
 * Turns raw hologram lines into boss readings for the common two-line boss hologram — the bare
 * boss name ("ЛЕШИЙ") over a countdown ("ВРЕМЯ ДО СПАВНА: 00:08:21", or just "15 мин. 30 сек.").
 *
 * <p>The name line carries no marker of its own, so the countdown is what gets recognised and the
 * name is simply the line sitting above it: an earlier line of the same {@code text_display}, or a
 * separate hologram entity stacked directly on top of it.
 *
 * <p>The window a separate entity may sit in is deliberately tight. It used to be 1.5 blocks wide
 * and 2.5 tall, and that let a countdown whose own name line had been dropped — a line of
 * resource-pack glyphs cleans down to nothing — reach over and claim the name of the boss standing
 * next to it, which put a stranger's countdown on the wrong boss for a scan or two. A countdown
 * with no name right above it is now simply thrown away.
 */
public final class BossHologramScanner {

    /**
     * Either shape a countdown line comes in: the wording plus a clock ("ВРЕМЯ ДО СПАВНА: 00:08:21")
     * or a bare duration in words ("15 мин. 30 сек."), which no wording sets apart — the units are
     * the marker, so a line naming any of them is read as a countdown.
     */
    public static final String DEFAULT_TIME_PATTERN =
            "(?iu)до\\s+спавна\\s*:?\\s*(\\d{1,3}(?::\\d{1,2}){1,2})"
                    + "|((?:\\d{1,3}\\s*(?:ч|мин|сек)[а-яё]*\\.?[\\s,]*){1,3})";

    /** Anything goes — geometry, not wording, is what tells the name line apart here. */
    public static final String DEFAULT_NAME_PATTERN = "(.+)";

    /** Stacked hologram entities share their x/z, so anything off to the side is another hologram. */
    public static final double DEFAULT_MAX_HORIZONTAL = 0.6;

    /** One text line apart is about 0.25 blocks; a whole block above is already a stretch. */
    public static final double DEFAULT_MAX_VERTICAL = 1.2;

    /** Lines of one entity are all at the same spot, so their distance is counted in line steps. */
    private static final double LINE_STEP_COST = 0.05;

    /**
     * Paid by every pair spanning two entities, so a line of the display that already carries the
     * countdown outranks a neighbouring hologram standing at the very same height.
     */
    private static final double SEPARATE_ENTITY_COST = 10.0;

    /** Large enough that any name above always outranks a name below. */
    private static final double BELOW_PENALTY = 1_000.0;

    private final Pattern timePattern;
    private final Pattern namePattern;
    private final double maxHorizontal;
    private final double maxVertical;

    public BossHologramScanner() {
        this(DEFAULT_TIME_PATTERN, DEFAULT_NAME_PATTERN);
    }

    public BossHologramScanner(String timePattern, String namePattern) {
        this(timePattern, namePattern, DEFAULT_MAX_HORIZONTAL, DEFAULT_MAX_VERTICAL);
    }

    public BossHologramScanner(String timePattern, String namePattern, double maxHorizontal, double maxVertical) {
        this.timePattern = Pattern.compile(timePattern);
        this.namePattern = Pattern.compile(namePattern);
        this.maxHorizontal = maxHorizontal;
        this.maxVertical = maxVertical;
    }

    /** Remaining seconds from a hologram line, or null when the line carries no countdown. */
    public Long remainingSeconds(String line) {
        String clock = firstGroup(timePattern, line);
        return clock == null ? null : BossText.parseDuration(clock);
    }

    public List<BossReading> scan(Collection<HologramLine> lines) {
        List<Named> names = new ArrayList<>();
        List<Timed> times = new ArrayList<>();

        for (HologramLine line : lines) {
            String text = BossText.clean(line.text());
            if (text.isEmpty()) continue;

            // Countdowns are classified first: the default name pattern matches them too.
            Long remaining = remainingSeconds(text);
            if (remaining != null) {
                times.add(new Timed(line, remaining));
                continue;
            }

            String boss = firstGroup(namePattern, text);
            if (boss != null) names.add(new Named(line, boss));
        }

        return pair(names, times);
    }

    /**
     * Scores every candidate pair, then hands out the cheapest ones first. Letting each countdown
     * grab its nearest free name in scan order would let a far-away countdown take a name before
     * the countdown standing right under it ever asked for it.
     */
    private List<BossReading> pair(List<Named> names, List<Timed> times) {
        List<Candidate> candidates = new ArrayList<>();

        for (int t = 0; t < times.size(); t++) {
            for (int n = 0; n < names.size(); n++) {
                Double cost = cost(names.get(n).line(), times.get(t).line());
                if (cost != null) candidates.add(new Candidate(n, t, cost));
            }
        }

        candidates.sort(Comparator.comparingDouble(Candidate::cost));

        boolean[] usedName = new boolean[names.size()];
        boolean[] usedTime = new boolean[times.size()];
        List<BossReading> readings = new ArrayList<>();

        for (Candidate candidate : candidates) {
            if (usedName[candidate.name()] || usedTime[candidate.time()]) continue;

            usedName[candidate.name()] = true;
            usedTime[candidate.time()] = true;
            readings.add(new BossReading(names.get(candidate.name()).boss(), times.get(candidate.time()).remaining()));
        }

        return readings;
    }

    /** Pairing cost, or null when the two lines are too far apart to belong to one hologram. */
    private Double cost(HologramLine name, HologramLine time) {
        // Lines of one text_display belong together whatever their order, so a name below the
        // countdown is still taken there — it just loses to any name above.
        if (name.sourceId() == time.sourceId()) {
            int step = time.lineIndex() - name.lineIndex();
            if (step == 0) return null;

            return Math.abs(step) * LINE_STEP_COST + (step > 0 ? 0 : BELOW_PENALTY);
        }

        // Across entities there is no such guarantee: only a name standing right on top counts.
        double vertical = name.y() - time.y();
        if (vertical <= 0 || vertical > maxVertical) return null;

        double horizontal = horizontalDistance(name, time);
        if (horizontal > maxHorizontal) return null;

        return SEPARATE_ENTITY_COST + vertical + horizontal;
    }

    private static double horizontalDistance(HologramLine a, HologramLine b) {
        double dx = a.x() - b.x();
        double dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static String firstGroup(Pattern pattern, String input) {
        if (input == null || input.isEmpty()) return null;

        Matcher matcher = pattern.matcher(input);
        if (!matcher.find()) return null;

        // The first group that took part, not group 1: a pattern spelling out several wordings as
        // alternatives leaves every branch it did not take null.
        for (int group = 1; group <= matcher.groupCount(); group++) {
            String value = matcher.group(group);
            if (value == null) continue;

            String trimmed = value.trim();
            if (!trimmed.isEmpty()) return trimmed;
        }

        return null;
    }

    private record Named(HologramLine line, String boss) {
    }

    private record Timed(HologramLine line, long remaining) {
    }

    private record Candidate(int name, int time, double cost) {
    }
}
