package ru.smole.addon.feature.superminer;

/**
 * Which of {@code AscentGovernor}'s four candidate columns a climb should commit to, and
 * whether a refusal to commit has a word of its own.
 *
 * <p><b>Why this was pulled out of the route loop.</b> A review found the loop's
 * {@code cool}/{@code arm} arbitration was unreachable: the governor kept a single
 * {@code cooldownColumn}, so at most one of the four orthogonal neighbours could ever be
 * reported cooled — the other three were always probed on their merits. {@code best == null}
 * therefore always implied at least one candidate was tried and rejected, so the guard that
 * was supposed to report {@code cool} could never see a tick where nothing was tried at all.
 * The cheapest-route tie-break and this arbitration are decisions, not probes, and a decision
 * that needs a test belongs in a pure class in this package rather than inside the governor in
 * {@code runtime}. {@code AscentGovernor} now classifies each of the four neighbours — a world
 * probe, its job — and hands the arrays here to decide among them.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class AscentRoutePolicy {

    private AscentRoutePolicy() {}

    /** One candidate route's outcome, in the order the body would try them. */
    public enum RouteOutcome {
        /** Inside its post-abandon cooldown; never probed. */
        COOLED,
        /** Probed, and this column cannot be carved. */
        UNCARVABLE,
        /** Probed, and this column can be carved. */
        VIABLE
    }

    /**
     * The index of the cheapest {@link RouteOutcome#VIABLE} candidate, or {@code -1} when none
     * of them is.
     *
     * <p>Strictly cheaper wins, so a tie keeps the earliest entry — the candidate nearest the
     * direction the body already faces, which is the order {@code AscentGovernor#routeOrder}
     * hands the arrays in.
     *
     * @param outcomes  the candidates' outcomes, one per route
     * @param remaining how many of the carve's cells that candidate still needs broken —
     *                  {@code Carve.remaining()}; ignored wherever the matching
     *                  {@code outcomes} entry is not {@link RouteOutcome#VIABLE}
     */
    public static int bestRoute(RouteOutcome[] outcomes, int[] remaining) {
        int best = -1;
        for (int i = 0; i < outcomes.length; i++) {
            if (outcomes[i] != RouteOutcome.VIABLE) continue;
            if (best == -1 || remaining[i] < remaining[best]) best = i;
        }
        return best;
    }

    /**
     * The {@code asc} word for a tick where {@link #bestRoute} returned {@code -1} — no
     * candidate was carvable.
     *
     * <p>{@link AscentStepPolicy#COOL} when every candidate was skipped unprobed: a cooldown
     * only exists after an abandon, so the word already implies the trigger fired, and
     * {@link AscentStepPolicy#ARM} would claim the columns were tried and found unusable when
     * they were never tried at all. {@code null} the moment even one candidate was actually
     * probed and rejected — a real carvability failure must not be masked by an unrelated
     * column's cooldown, so the caller is expected to leave {@code armedTick} standing and let
     * the token render {@link AscentStepPolicy#ARM} instead.
     */
    public static String routeRefusal(RouteOutcome[] outcomes) {
        for (RouteOutcome o : outcomes) {
            if (o != RouteOutcome.COOLED) return null;
        }
        return AscentStepPolicy.COOL;
    }
}
