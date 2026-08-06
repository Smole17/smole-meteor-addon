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
 * the cells live in {@code AscentGovernor}, next to the block scanner they ask — and so does
 * nothing else: the commitment's own geometry ({@link #stillAhead}) and the diagnostics state
 * word ({@link #stateWord}) live here too, because both are decisions and the governor is
 * where decisions go to become untestable.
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
     * Whether to prefer climbing right now — the counterpart of
     * {@link LayerDescentPolicy#descendNow}, and deliberately shaped the same way so the two
     * cannot drift.
     *
     * <p>Descent fires when the reachable mass at or above the feet has thinned to a scatter
     * while a solid column sits underfoot. Ascent fires when the reachable mass in the
     * <b>body slot</b> — the two cells the miner actually works from where it stands, feet
     * and feet+1 — has thinned to a scatter while a step can be carved ahead. "The face at my
     * own working level is worked out" is what justifies climbing; the miner goes up instead
     * of standing there grinding the last crumbs, which is the design priority for this module
     * stated in the terms of one decision.
     *
     * <p><b>Not "at or below the feet", which is what this measured first and why it never
     * fired.</b> See {@code AscentGovernor#computeWorkHereReachable}: below the feet is the
     * floor, the floor is always there, and a count that includes it saturates above every
     * threshold on every tick of every mine.
     *
     * <p><b>Not arguments here:</b> the layer dwell and the descend decision. They sit in
     * {@code AscentGovernor}, above the call to this method, exactly as {@code capped()} and
     * {@code dwelling()} sit in {@code DescentGovernor#descendNow} above its call to
     * {@link LayerDescentPolicy}. Keeping the arithmetic separate from the brakes is what
     * makes both of them testable.
     *
     * @param workHereCount reachable, still-mineable, in-list blocks in the body slot (feet
     *                      and feet+1) within mining range
     * @param workHereMax   at or below this count the working level counts as worked out
     * @param carvable      {@link #carvable} for the column the body is facing
     */
    public static boolean ascendNow(int workHereCount, int workHereMax, boolean carvable) {
        return carvable && workHereCount <= workHereMax;
    }

    // ------------------------------------------------------------ commitment geometry

    /**
     * Whether a frozen step cell is still the cell dead ahead at feet level.
     *
     * <p>The commitment names an ABSOLUTE cell, so it has to be re-checked against a body that
     * creeps, is shoved and is carried by its own hop. Same layer (a step is only a step from
     * the floor it is one block above) and orthogonally adjacent (a diagonal is not a cell the
     * hop can be aimed at, and distance 0 means the body is standing inside the step it meant
     * to climb).
     *
     * @param dx step X minus feet X
     * @param dy step Y minus feet Y
     * @param dz step Z minus feet Z
     */
    public static boolean stillAhead(int dx, int dy, int dz) {
        return dy == 0 && Math.abs(dx) + Math.abs(dz) == 1;
    }

    // ------------------------------------------------------------------ state word

    /** No player or world yet — the only genuinely uninformative word in the vocabulary. */
    public static final String OFF = "off";
    /** {@code climb-steps} is off, or the feet band does not govern this mine mode. */
    public static final String OFF_CFG = "off:cfg";
    /** Not MINING: the aim slot, the break gate and the hop are all MINING-only. */
    public static final String OFF_STATE = "off:state";
    /** The layer dwell or a live descend decision is holding — what a correctly paced,
     *  WORKING ascent looks like for most of every layer. */
    public static final String OFF_DWELL = "off:dwell";
    /** The forward creep is not running ({@code creep-into-wall} off, or
     *  {@code pause-mining-while-moving} on), so there would be no run-up to jump with. */
    public static final String OFF_CREEP = "off:creep";
    /** The vertical comparison lost: the mass overhead beat neither the body's own level nor the
     *  mass underfoot. The term that dominates a healthy session, exactly as {@code off:work}
     *  did before it — a wall in front of the miner feeds the here band and the up band alike. */
    public static final String OFF_MASS = "off:mass";
    /** The feet are at or above the tracked top of the mine, so there is nothing overhead to
     *  climb into whatever the mass says. See {@code DescentGovernor#cycleTopY}. */
    public static final String OFF_TOP = "off:top";
    /** The body slot still has work in it: mine the face you are standing at. */
    public static final String OFF_WORK = "off:work";
    /** The body drifted off its own frozen column, so the commitment was realigned away. */
    public static final String OFF_DRIFT = "off:drift";
    /** The column ahead is inside its post-abandon cooldown. */
    public static final String COOL = "cool";
    /** The trigger held and the column ahead is genuinely not carvable. */
    public static final String ARM = "arm";
    /** The carve is complete; only the jump is left. */
    public static final String HOP = "hop";

    /**
     * The live state word for the {@code asc} diagnostics token.
     *
     * <p>Pure, and separated from the governor for one reason: every refusal past the trigger
     * has to leave a DISTINGUISHABLE mark, a predecessor of this feature was proved dead
     * purely by elimination from an unchanging word, and "bare {@code off} silently meant
     * three different things" is a defect a unit test catches and no in-game session does.
     *
     * <p>The eleven words, in the order this decides them: {@link #HOP}, {@code c n/3},
     * {@link #ARM}, then whichever of {@link #OFF}, {@link #OFF_CFG}, {@link #OFF_STATE},
     * {@link #OFF_DWELL}, {@link #OFF_CREEP}, {@link #OFF_WORK}, {@link #OFF_DRIFT} or
     * {@link #COOL} the governor named as the silent cause.
     *
     * @param carving   a carve is committed this tick
     * @param remaining cells of that carve still to clear; ignored unless {@code carving}
     * @param armed     the trigger's own half held, but no column was carvable
     * @param reason    the silent cause the governor named; used only when nothing above holds
     */
    public static String stateWord(boolean carving, int remaining, boolean armed, String reason) {
        if (carving) return remaining == 0 ? HOP : "c " + remaining + "/" + CARVE_CELLS;
        return armed ? ARM : reason;
    }
}
