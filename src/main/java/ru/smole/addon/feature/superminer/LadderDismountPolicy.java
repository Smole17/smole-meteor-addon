package ru.smole.addon.feature.superminer;

/**
 * Per-tick exit decision while riding a ladder up (see LadderAscentPolicy for
 * how the climb starts). Encodes the user-confirmed dismount rule — "climb
 * until you see ore" — plus the failure exits, in strict priority order:
 * <ol>
 *   <li>viable mass at a workable height AND a floor to step onto → DISMOUNT
 *       (this beats everything, including being at the top);</li>
 *   <li>ran out of ladder → DISMOUNT onto the top floor if there is one,
 *       otherwise ABORT (the column leads nowhere — caller excludes it);</li>
 *   <li>no upward progress for {@code stuckTicksMax} ticks → ABORT (blocked
 *       shaft, trapdoor, entity in the way);</li>
 *   <li>otherwise CONTINUE climbing.</li>
 * </ol>
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The caller
 * computes the inputs (cluster viability, standable neighbours, column top,
 * Y-progress watchdog) and executes the chosen action.
 */
public final class LadderDismountPolicy {

    public enum Decision { CONTINUE, DISMOUNT, ABORT }

    private LadderDismountPolicy() {}

    /**
     * @param viableMassNearby a candidate cluster worth mining sits within
     *                         horizontal reach at a workable height
     * @param standableExit    a horizontal neighbour of the ladder cell at the
     *                         current height can be stood on
     * @param atTop            the feet reached the top cell of the column
     * @param noProgressTicks  ticks since the climb last gained height
     * @param stuckTicksMax    abort threshold for {@code noProgressTicks}
     */
    public static Decision decide(boolean viableMassNearby, boolean standableExit,
                                  boolean atTop, int noProgressTicks, int stuckTicksMax) {
        if (viableMassNearby && standableExit) return Decision.DISMOUNT;
        if (atTop) return standableExit ? Decision.DISMOUNT : Decision.ABORT;
        if (noProgressTicks >= stuckTicksMax) return Decision.ABORT;
        return Decision.CONTINUE;
    }
}
