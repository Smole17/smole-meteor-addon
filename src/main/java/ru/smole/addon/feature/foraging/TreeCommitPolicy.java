package ru.smole.addon.feature.foraging;

import java.util.List;

/**
 * Which tree to work. The nearest eligible one — and, once chosen, that one until it
 * stops being eligible or vanishes, however near a newcomer is. Sticky on purpose: the
 * server's progress is per tree, and two trees side by side would otherwise split the hits.
 */
public final class TreeCommitPolicy {

    public static final long NONE = Long.MIN_VALUE;

    public record Candidate(long id, double horizontalDistSq, boolean eligible) {}

    private TreeCommitPolicy() {}

    public static long choose(long currentId, List<Candidate> candidates) {
        for (Candidate c : candidates) {
            if (c.id() == currentId && c.eligible()) return currentId;
        }
        Candidate best = null;
        for (Candidate c : candidates) {
            if (!c.eligible()) continue;
            if (best == null || c.horizontalDistSq() < best.horizontalDistSq()) best = c;
        }
        return best == null ? NONE : best.id();
    }
}
