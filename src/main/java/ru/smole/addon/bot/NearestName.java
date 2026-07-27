package ru.smole.addon.bot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * "Did you mean" for a mistyped module name.
 *
 * <p>Answering a typo with "not found" makes the user open the client to read the list —
 * which is the one thing they cannot do, since the reason they are using a bot is that
 * they are not at the keyboard.
 */
public final class NearestName {

    private NearestName() {}

    /**
     * @return up to {@code limit} candidates, closest first, dropping anything whose
     *         edit distance exceeds a third of the needle's length — or 2, whichever is
     *         larger, so that a short name still tolerates a typo. Beyond that a
     *         "suggestion" is just a random name.
     */
    public static List<String> closest(String needle, Collection<String> candidates, int limit) {
        if (needle == null || needle.isBlank() || candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        String target = needle.trim().toLowerCase(Locale.ROOT);
        int tolerance = Math.max(2, target.length() / 3);

        record Scored(String name, int distance) {}
        List<Scored> scored = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) continue;
            int distance = distance(target, candidate.toLowerCase(Locale.ROOT));
            if (distance <= tolerance) scored.add(new Scored(candidate, distance));
        }

        scored.sort(Comparator.comparingInt(Scored::distance).thenComparing(Scored::name));

        List<String> names = new ArrayList<>(Math.min(limit, scored.size()));
        for (int i = 0; i < scored.size() && i < limit; i++) names.add(scored.get(i).name());
        return List.copyOf(names);
    }

    /** Levenshtein distance, two rows rather than a full matrix. */
    static int distance(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) previous[j] = j;

        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int substitution = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(substitution, Math.min(previous[j] + 1, current[j - 1] + 1));
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }
}
