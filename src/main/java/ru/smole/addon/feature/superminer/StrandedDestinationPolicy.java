package ru.smole.addon.feature.superminer;

/**
 * Where a stranded body should walk to.
 *
 * <h2>The premise that was wrong</h2>
 *
 * <p>{@code MinerStateMachine#driveStrandedEscape} chose the operator-drawn area centre, on this
 * reasoning, written into the code: <i>"Every exit derived from the scan set is empty by
 * construction here — that is what being stranded MEANS."</i> That was true of the strand it was
 * written for, and it is false of the one the module actually gets into now.
 *
 * <p>Measured 2026-08-20 across the strand windows of a 295-window session:
 * {@code wtgt 1371 bur279 wx311 sx0 via781} — <b>1371 blocks in the scan and 781 viable walk
 * targets</b>, held steady for the whole strand. The body was not blind. It was standing in a
 * cleared pocket with nothing in REACH and nothing overhead to carve, which is a different
 * condition entirely, and the scan had plenty to offer.
 *
 * <p>What it did instead: walked at the drawn anchor, moved for a few ticks
 * ({@code spd 4.6 b/s}, {@code wlk path 4 ... arr 1}), then the pathfinder stopped producing a
 * route and went to cooldown — {@code wlk cd 18} with {@code spd 0.0 b/s} — the no-progress
 * latch fired, and every remaining tick fell through to PARK. Over 27 strand windows: 247 walk
 * ticks, 244 park ticks, <b>zero climbs and zero blocks broken</b>.
 *
 * <h2>Why the latch has to clear on a change of destination</h2>
 *
 * <p>{@code strandWalkStalled} means "the walk to THAT place is not closing distance". It is a
 * fact about one destination, and carrying it onto a different one is what turned a single
 * failed route into half the strand spent standing still. A new destination gets a fresh walk.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class StrandedDestinationPolicy {

    private StrandedDestinationPolicy() {}

    public enum Destination {
        /** A block the scan can see, chosen by the ordinary walk-target selector. */
        SCAN_TARGET,
        /** The area the operator drew — geometry rather than observation. */
        ANCHOR,
        /** Neither: there is genuinely nowhere to aim a walk. */
        NONE
    }

    /**
     * Prefer what the module can SEE over what it was given.
     *
     * <p>The walk-target selector already answers "somewhere worth going, that I could work
     * from when I arrived" — since {@link WalkReachPolicy} it also weighs footing — so its
     * answer is strictly better informed than a fixed point in the middle of a box. The anchor
     * stays as the fallback, because the original premise does hold sometimes and then the
     * drawn geometry is the only destination there is.
     */
    public static Destination choose(boolean haveScanTarget, boolean haveAnchor) {
        if (haveScanTarget) return Destination.SCAN_TARGET;
        if (haveAnchor) return Destination.ANCHOR;
        return Destination.NONE;
    }

    /** Whether a change of destination invalidates the no-progress latch. */
    public static boolean latchClears(long previousDestId, long currentDestId) {
        return previousDestId != currentDestId;
    }
}
