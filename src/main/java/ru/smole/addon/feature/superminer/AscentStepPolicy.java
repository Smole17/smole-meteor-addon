package ru.smole.addon.feature.superminer;

/**
 * Whether a step up can be carved here, what it costs, and whether it is time.
 *
 * <p><b>The asymmetry this exists for.</b> Descent is a first-class mechanism in this module —
 * a trigger ({@code DescentGovernor#descendNow}), a priority slot in the aim chain, two brakes
 * and a commitment. Ascent was nothing: the one climbing move the module has is a jump onto an
 * existing one-block step ({@link ClimbPolicy}), and in a mine that step never exists. The
 * body-level preference ({@link SweepPassPolicy#PREFERRED_WEIGHT}, {@code FrontDrillPolicy})
 * eats it as fast as the face produces it, so what is left overhead is an overhang.
 *
 * <p><b>The geometry.</b> With feet at {@code F} and the cell ahead {@code A = F.offset(travel)},
 * gaining a layer needs exactly this:
 *
 * <ul>
 *   <li>{@code A} <b>stays solid</b> — it is the step;</li>
 *   <li>{@code A.up(1)} cleared — the landing's lower half;</li>
 *   <li>{@code A.up(2)} cleared — the landing's upper half;</li>
 *   <li>{@code F.up(2)} cleared — take-off headroom, without which a two-high corridor
 *       leaves ~0.2 blocks of rise and the step top is unreachable however long forward is
 *       held (see {@link ClimbPolicy#mountable}).</li>
 * </ul>
 *
 * <p>Which is baritone's {@code MovementAscend} — {@code src.up(2)}, {@code dest},
 * {@code dest.up(1)} — arrived at independently and for the same reasons. So ascent is three
 * ordinary breaks plus one jump, and needs no new movement primitive.
 *
 * <p><b>What is deliberately not here.</b> Whether to jump. That question already has an
 * owner in {@link ClimbPolicy#climbHop}, and the two dead predecessors of this feature both
 * died of a second climber that reinvented its rules. The carve does not authorise a hop; it
 * changes the world until the existing model says yes.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The world probes that classify
 * the cells live in {@code AscentGovernor}, next to the block scanner they ask.
 */
public final class AscentStepPolicy {

    private AscentStepPolicy() {}

    /** How many cells a carve clears. Three, and the fourth is the one it spares. */
    public static final int CARVE_CELLS = 3;

    /**
     * What stands in a cell the carve needs open.
     *
     * <p>The distinction that matters is {@link #WANTED} against {@link #BLOCKED}: the first
     * is work the sweep will do on its own once the cell is nominated, the second is a
     * surface the break gate will never hold the attack key on — a WorldGuard-held rim
     * block, bedrock, anything outside the mine list. Treating the second as work is how a
     * miner ends up committed to a column it can never open.
     */
    public enum Cell {
        /** Already passable — costs nothing. */
        CLEAR,
        /** Solid, and the break gate would hold the key on it. */
        WANTED,
        /** Solid, and it will not break. One of these makes the column unusable. */
        BLOCKED
    }

    /**
     * Whether a step can be carved in this column at all.
     *
     * <p>{@code stepSolid} is asked as impassability, not as "is air" — a torch or a plant in
     * the travel column is not something to stand on, and reading it as one is the bug
     * {@link ClimbProbe} was built to stop repeating.
     *
     * @param stepSolid   the cell ahead at feet level is impassable, i.e. there is a step
     * @param landingLow  the cell one above the step
     * @param landingHigh the cell two above the step
     * @param headroom    the cell two above the player's own feet
     */
    public static boolean carvable(boolean stepSolid, Cell landingLow, Cell landingHigh,
                                   Cell headroom) {
        if (!stepSolid) return false;
        return landingLow != Cell.BLOCKED
            && landingHigh != Cell.BLOCKED
            && headroom != Cell.BLOCKED;
    }

    /**
     * How many of the three cells still need breaking. Zero means the step is ready and the
     * only thing left is the jump. Feeds the {@code asc} diagnostics token, which is the one
     * readout that separates "carves and cannot climb" from "never carves".
     */
    public static int remaining(Cell landingLow, Cell landingHigh, Cell headroom) {
        int n = 0;
        if (landingLow == Cell.WANTED) n++;
        if (landingHigh == Cell.WANTED) n++;
        if (headroom == Cell.WANTED) n++;
        return n;
    }

    /**
     * Whether to prefer climbing right now — the exact mirror of
     * {@link LayerDescentPolicy#descendNow}, and deliberately shaped the same way so the two
     * cannot drift.
     *
     * <p>Descent fires when the reachable mass at or above the feet has thinned to a scatter
     * while a solid column sits underfoot. Ascent fires when the reachable mass at or below
     * the feet has thinned to a scatter while a step can be carved ahead. The miner goes up
     * instead of standing there grinding the last crumbs, which is the design priority for
     * this module stated in the terms of one decision.
     *
     * <p><b>Not arguments here:</b> the layer dwell and the descend decision. They sit in
     * {@code AscentGovernor}, above the call to this method, exactly as {@code capped()} and
     * {@code dwelling()} sit in {@code DescentGovernor#descendNow} above its call to
     * {@link LayerDescentPolicy}. Keeping the arithmetic separate from the brakes is what
     * makes both of them testable.
     *
     * @param lowerReachableCount reachable, still-mineable, in-list blocks at or below the
     *                            feet within mining range
     * @param lowerThinMax        at or below this count the layer counts as thinned out
     * @param carvable            {@link #carvable} for the column the body is facing
     */
    public static boolean ascendNow(int lowerReachableCount, int lowerThinMax, boolean carvable) {
        return carvable && lowerReachableCount <= lowerThinMax;
    }
}
