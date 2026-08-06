package ru.smole.addon.feature.superminer;

/**
 * How many blocks the miner may break purely to get at something it does want.
 *
 * <p>{@code BlockScanner.findVisibleAimPoint} refuses any block whose eye-ray stops
 * in a different block, and refuses it for a good reason: aiming at a ghost would
 * break the wall instead of the target. But nothing ever followed up on the
 * refusal. The block in the way became a target only by coincidence — when it
 * happened to pass the list filter, the scan band and the vertical brakes on its own
 * — and when it did not, two things were true at once: no selector ever nominated
 * it, and the break gate would have let the attack key up on it anyway
 * ({@code releaseForWhitelist}). A pocket of wanted mass behind one unwanted block
 * was a permanent dead end, and the sweep re-nominated elsewhere forever.
 *
 * <p>So the block in the way gets a name — a <b>door</b> — and a budget. The budget
 * is the whole safety mechanism, and it is deliberately not a timer:
 *
 * <ul>
 *   <li>a door may only be opened when the ordinary candidate set is <em>empty</em>,
 *       so ordinary mining is bit-for-bit unchanged;</li>
 *   <li>each door actually broken costs one of {@link #DOOR_BUDGET};</li>
 *   <li>the budget refills <em>only</em> on a genuine break — a block the user's list
 *       wants. A broken door never refills it.</li>
 * </ul>
 *
 * <p>That last rule is what bounds this arithmetically rather than by tuning. Punch
 * three doors, find ore, break it: three more. Find nothing: walk away as before, and
 * earn the next three only after a genuine break somewhere else. A tunnel longer than
 * {@link #DOOR_BUDGET} blocks cannot be produced by any sequence of ticks.
 *
 * <p>It matters because the alternative was rejected on sight: an unbounded
 * breakthrough turns a Whitelist user's ore miner into a full-face tunneller, which
 * is the opposite of this module's stated priority (balance throughput against
 * behaviour that reads as human, not mine the whole mine out).
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the door search that
 * consumes it lives in {@code TargetSelector}.
 */
public final class BreakthroughPolicy {

    private BreakthroughPolicy() {}

    /** Doors one dead-end episode may open before the miner walks away instead. */
    public static final int DOOR_BUDGET = 3;

    /**
     * @param deadEnd     the ordinary candidate set came out empty this tick
     * @param doorsOpened doors broken since the last genuine break
     */
    public static boolean mayOpen(boolean deadEnd, int doorsOpened) {
        // Not "prefer the door" and not "try the door first" — only ever the last
        // thing tried, on a tick that was otherwise about to walk away.
        if (!deadEnd) return false;
        return doorsOpened < DOOR_BUDGET;
    }

    /** A door came down. Clamped: the break watch that calls this is per-tick, and a
     *  counter drifting past the budget would stop describing anything. */
    public static int afterDoorBroke(int doorsOpened) {
        return Math.min(DOOR_BUDGET, doorsOpened + 1);
    }

    /** A block the list actually wants came down — the episode paid off. */
    public static int afterGenuineBreak() {
        return 0;
    }
}
