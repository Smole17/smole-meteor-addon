package ru.smole.addon.feature.superminer;

/**
 * A ladder beside the body is a way up that costs nothing to open.
 *
 * <p><b>Why this exists.</b> {@code AscentGovernor} knows exactly one way to gain a layer:
 * carve a step out of one of the four orthogonal neighbours and hop onto it. When none of the
 * four can be carved the token reads {@code arm} — "the trigger fired and there was nowhere to
 * go" — and the body stays where it is. Measured 2026-08-20 over 777 windows: {@code arm} held
 * <b>123 of them, at a mean depth of 7.0 against a limit of 5, with the depth cap engaged in
 * 97%</b>. The module had already decided to climb and could not.
 *
 * <p>A climbable block answers that directly and is strictly cheaper than any carve: nothing
 * has to break, and vanilla does the lifting the moment the body presses into it (+0.2 per
 * tick while {@code onClimbable}). So this is probed before the carve loop, and a viable
 * ladder ends the search the same way a zero-break carve does — nothing can beat free.
 *
 * <p><b>The two refusals are both stances this module has already paid for.</b> A climbable
 * that does not rise at least {@link #MIN_RISE} lifts the feet to where the head already was
 * and the body sinks straight back down it — vanilla clamps vertical motion to -0.15/tick the
 * instant nothing presses in ({@link LadderSlidePolicy}). And a ladder with nothing standable
 * at the top ends with the body hanging on it, which is the stance that mines at a fifth speed
 * ({@link LadderSlidePolicy#minesAtFullSpeed}) and that {@code GroundingPolicy} then has to
 * undo. Climbing into either is worse than not climbing.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class LadderRoutePolicy {

    private LadderRoutePolicy() {}

    /**
     * Blocks of climbable column above the feet a ladder must offer to be worth taking.
     *
     * <p>Two, because one is not a layer: the climb exists to put the feet where the head was,
     * and a single block leaves the body straddling the boundary with the sink still under it.
     */
    public static final int MIN_RISE = 2;

    /**
     * Whether this neighbour is a way up.
     *
     * @param climbable   the cell beside the feet is a ladder, vine or other climbable
     * @param rise        how many climbable cells stand in that column at or above the feet
     * @param topStandable there is somewhere to step off onto at the top of that column
     */
    public static boolean viable(boolean climbable, int rise, boolean topStandable) {
        if (!climbable) return false;
        if (rise < MIN_RISE) return false;
        return topStandable;
    }

    /**
     * The index of the first viable candidate, or {@code -1} when none is.
     *
     * <p>First rather than best on purpose: the candidates arrive nearest the body's own facing
     * first ({@code AscentGovernor#routeOrder}), and every viable ladder costs the same — zero
     * breaks — so there is nothing to rank them by except the turn they would cost. That is the
     * same tie-break {@link AscentRoutePolicy#bestRoute} uses for equal-cost carves, and for the
     * same reason: a climb must never turn the head for nothing.
     */
    public static int best(boolean[] viable) {
        for (int i = 0; i < viable.length; i++) {
            if (viable[i]) return i;
        }
        return -1;
    }

    /**
     * Whether this position is a rung of the committed run, and therefore must not break.
     *
     * <p>Protecting only the cell the body stands against is not enough, and this is the one
     * way the route dies by our own hand: a ladder is ordinary mass to the scanner — hardness
     * 0.4, and the default list mode is an empty blacklist, so {@code wantedAt} says yes — and
     * the rungs the climb is about to use are exactly what the sweep is aiming at while it
     * rides them. Bounded at the top of the run so the mass ABOVE the ladder stays ordinary
     * work; a climb that also froze everything overhead would protect the very blocks it
     * climbed up to reach.
     *
     * @param topY the highest climbable cell of the run
     */
    public static boolean onRungs(int stepX, int stepY, int stepZ, int topY,
                                  int x, int y, int z) {
        if (x != stepX || z != stepZ) return false;
        return y >= stepY && y <= topY;
    }
}
