package ru.smole.addon.feature.superminer;

/**
 * Whether the block the module has COMMITTED TO has stopped producing — the watchdog for a
 * target that is aimed at and cannot be broken.
 *
 * <h2>The hole</h2>
 *
 * <p>{@code SuperMiner} already carries an unbreakable-block watch, and it is keyed on
 * {@code attacking && crosshairBlock != null}. Both halves fail together on the case that
 * matters most. When the crosshair cannot land on the block — because the aim point is past
 * the end of the {@code range}-long ray, or because an entity is in the way, or because the
 * block is not in the mine list — {@code BreakDriver#hold} refuses to hold the key. So there
 * is no attack AND no crosshair block, and the watch counts nothing at all. Measured
 * 2026-08-20: {@code stuck 0/0} in <b>all 1622 windows</b> of the session that produced the
 * ten-second park reported from the seat, on a block at (-348, 85, 921) whose nearest aim
 * point was 4.78 out against a range of 4.5.
 *
 * <p>Nothing downstream covered it either. {@link DeadAimPolicy} frees the head-turn when the
 * crosshair is resting somewhere that can produce no break, but freeing the turn only lets the
 * sweep re-pick — and it re-picks the same block, because nothing has told the pool the block
 * is not working. The stall watchdog in {@code MinerStateMachine} does eventually excludes the
 * target, but only on the SECOND failed escape ({@code wedgeEscape.failed()}), which is where
 * the ten seconds went.
 *
 * <h2>The question this asks instead</h2>
 *
 * <p>Not "is the crosshair on it" but <b>"is it producing"</b> — and a break is the only thing
 * that resets the clock. That is deliberately the same shape as {@link WalkFutilityPolicy},
 * one layer in: the walk asks it of the body, this asks it of the aim. It is also why the
 * reach gate does NOT have to answer it. Refusing the block up front was tried and measured on
 * 2026-08-21, and it cost blk/mining-tick 0.538 → 0.289 like-for-like, because the crosshair's
 * reach is not the module's reach — the named aperture reaches a block by naming it and casts
 * no ray. A block only the named aperture can take must stay in the pool; a block NEITHER
 * aperture can take has to leave it, and only time can tell the two apart.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class AimStallPolicy {

    private AimStallPolicy() {}

    /**
     * Ticks on one unproductive target before it is written off, for a block the tool takes in
     * a single hit.
     *
     * <p>Sixty — three seconds. The floor has to clear an ordinary glide by a wide margin or it
     * fires on healthy sweeping: the census measures 6.4 ticks of head travel per block on the
     * turning windows, and a pass endpoint is held for the whole flight. Three seconds is an
     * order of magnitude above that and still ends the reported ten-second park at less than a
     * third of its length.
     */
    public static final int MIN_STALL_TICKS = 60;

    /**
     * Multiple of the block's own expected break time allowed before writing it off, so a
     * legitimately slow block is never cut off mid-grind. Same slack the crosshair watch uses.
     */
    public static final int BREAK_SLACK = 2;

    /** Ticks this particular block is allowed to produce nothing for. */
    public static int limit(int breakTicks) {
        return Math.max(MIN_STALL_TICKS, breakTicks * BREAK_SLACK);
    }

    /**
     * @param ticksOnTarget consecutive ticks the module has held this target with nothing
     *                      breaking anywhere — any break resets it, so a pass endpoint held
     *                      across a productive glide never accumulates
     * @param breakTicks    the block's own expected break time, from {@code BlockEval}
     */
    public static boolean stalled(int ticksOnTarget, int breakTicks) {
        return ticksOnTarget >= limit(breakTicks);
    }
}
