package ru.smole.addon.feature.superminer;

/**
 * What a candidate costs to mine, in degrees of head travel, so it can be added to the
 * degrees the head must turn to reach it and the two compared as one number.
 *
 * <p>Degrees, because the head is what runs out. A tick buys a fixed number of them, so
 * dividing any of these figures by that rate turns the score back into ticks — the score
 * {@link SweepAimController#tick} minimises IS the predicted ticks-per-block, in disguise.
 *
 * <p>This is a RANKING heuristic and not the bound in {@link #floorTicksPerBlock}. It
 * spends the hop additively because that is what the head measurably does: in the best
 * band of the wool sessions it travelled 15 degrees per block against a 15.9-degree
 * hop — one whole hop per block, paid on top of the grind — and in the worst band it
 * travelled 47. The bound says what the geometry allows; this says what the sweep
 * actually costs, and ordering candidates is the second question.
 *
 * <p>Two terms:
 *
 * <ul>
 *   <li><b>The grind</b>, {@code breakTicks} priced at one tick's worth of turn each. A
 *       block the tool takes off in a hit is worth a real detour; one it grinds is not.</li>
 *   <li><b>The next hop</b>, {@code 2*atan(0.5/d)} — the angle the block itself fills.
 *       Every block on the same face is one of these away, so it is what the block AFTER
 *       this one will cost the head. It falls with distance, and that is the whole point:
 *       a face worked at four blocks costs half the head travel per block of the same face
 *       worked at two.</li>
 * </ul>
 *
 * <p>Measured 2026-08-30 across 8517 diag windows of a black_wool mine and 128k breaks —
 * degrees per block against ticks per block is r = +0.589, t = 67, the strongest term in
 * the set, and the expensive windows are the ones mined closest (mean aim distance 2.0 at
 * 60-90 deg/blk against 3.1 at 10-20). {@code 2*atan(0.5/d)} reproduces that column to
 * within a degree, which is why the model is this and not a fitted curve.
 *
 * <p>The distance preference stops just inside the reach. A block at the very edge is one
 * step of the body from being unbreakable, and what that costs when it happens is one
 * wasted retarget — so the penalty is one tick, ramped over the last tenth of the reach.
 * The curve is a shallow U with its floor at the working radius: contact is expensive
 * because a block fills half the screen there, the edge because the block may not still be
 * in reach when the head arrives.
 *
 * <p>Pure — no Minecraft types.
 */
public final class AimCostPolicy {

    private AimCostPolicy() {}

    /** The angle a full block fills at one block from its centre — {@code 2*atan(0.5)}. */
    public static final double CONTACT_SUBTEND_DEG = 53.13010235415598;

    /** Fraction of the reach worth working at; past it a break starts risking refusal. */
    public static final double WORKING_FRACTION = 0.9;

    /** Where the distance preference tops out, in blocks. */
    /**
     * Degrees the head really delivers in a tick, which is neither {@code sweep-speed} nor
     * {@code max-turn-speed} but what the two of them leave.
     *
     * <p>Two things stand between the setting and the movement. {@code max-turn-speed} caps
     * the cruise of every stroke long enough to matter — {@link RotationController#cappedCruise}
     * takes the lower of the pair — and a stroke is a BELL, not a step, so it covers
     * {@code 2/pi} of what its peak would flat out ({@link SweepRetargetPolicy#PEAK_FACTOR}
     * is the same constant the other way up).
     *
     * <p><b>Both of those apply to a RETARGET STROKE, and only to one.</b> A stroke is a
     * retarget at {@link SweepRetargetPolicy#MIN_STROKE_DEG} — 35 degrees — or more;
     * {@code HeadDriver.beginRetarget} refuses anything shorter and leaves the constant rate
     * alone, and with no stroke in flight {@code HeadDriver.retargetStep}
     * ({@code HeadDriver.java:408-411}) hands back a flat {@code cruise * dtSec}. The cap has
     * its own threshold and it is higher still: {@code MinerStateMachine.sweepStepSpeed}
     * ({@code :944}) takes {@code min(sweep-speed, max-turn-speed)} only past
     * {@code SWEEP_MAX_STROKE_DEG = 50}, and below it the cruise is {@code sweep-speed}
     * uncapped — which is what {@code sweep-speed}'s own description means by "Not limited
     * by max-turn-speed."
     *
     * <p>So this function does NOT price the working sweep across a face. A block one step
     * away at a three-block stand-off is {@link #hopDeg}(3.0) = 16.3 degrees, under both
     * thresholds, and the head crosses it at the flat {@code sweep-speed / 20} — 25 deg/tick
     * at the shipped 500. Using this number for that motion under-states the head by 2.5x,
     * and doing so is what made the drift budget wrong; see the corrected budget section of
     * {@code docs/superpowers/specs/2026-09-01-superminer-long-horizon-drift-design.md} and
     * the drift-budget group in {@code AimCostPolicyTest}.
     *
     * <p>Measured 2026-08-31 over 313 windows at {@code sweepSpd 900 maxTurn 320}: this
     * returns 10.2 degrees a tick, and the head was clocked at 205 deg/s. There is no third
     * term to look for.
     */
    public static double headDegPerTick(double sweepDegPerSec, double maxTurnDegPerSec) {
        double cruise = maxTurnDegPerSec > 0
            ? Math.min(sweepDegPerSec, maxTurnDegPerSec) : sweepDegPerSec;
        return cruise * (2.0 / Math.PI) / 20.0;
    }

    public static double workingRadius(double range) {
        return range * WORKING_FRACTION;
    }

    /**
     * Degrees between one block and the next along the same face.
     *
     * @param nearestDist distance from the eye to the nearest point of the block, which is
     *                    what {@code BlockReachPolicy.nearestDistSq} yields and is zero in
     *                    contact; half a block converts it to the centre, which is what
     *                    actually subtends the angle
     */
    public static double hopDeg(double nearestDist) {
        double centre = Math.max(0.5, nearestDist + 0.5);
        return Math.toDegrees(2.0 * Math.atan(0.5 / centre));
    }

    /**
     * The whole price of this candidate, in degrees, excluding the turn to reach it.
     *
     * @param breakTicks  ticks the tool in hand needs on this block
     * @param nearestDist distance from the eye to the nearest point of the block
     * @param range       the configured break reach, in blocks
     * @param degPerTick  degrees the head covers in one tick at its sweeping cruise
     */
    public static double costDeg(int breakTicks, double nearestDist, double range,
                                 double degPerTick) {
        return Math.max(1, breakTicks) * degPerTick
            + hopDeg(nearestDist)
            + overreachDeg(nearestDist, range, degPerTick);
    }

    /**
     * The fewest ticks this block can cost, given the tool, where it stands, and how fast
     * the head sweeps. Two floors, and the block pays the higher:
     *
     * <ul>
     *   <li><b>The tool.</b> {@code breakTicks} ticks with the crosshair on the block, and
     *       no arrangement of anything else buys a fraction of one back.</li>
     *   <li><b>The head.</b> The next block is at least one block-width away in angle —
     *       {@link #hopDeg} — and the crosshair has to get there before it can break
     *       anything new. At {@code degPerTick} that is {@code hop/degPerTick} ticks.</li>
     * </ul>
     *
     * <p>The higher and not the sum, because a head crossing a block it is already
     * grinding is not idle: the travel and the grind are the same ticks until one of them
     * runs out. Which is why a one-shot mine reaches 20 BPS at all — the tick the crosshair
     * lands on a block is the tick it breaks.
     *
     * <p>Both measured mines fall out of it. black_wool with shears at 900 deg/s and a
     * 3.09-block stand-off: {@code max(2, 0.35) = 2}, a 10 BPS ceiling, against the 8.72
     * the best band actually ran at. rose_bush with the same glide: {@code max(1, 0.5) = 1},
     * 20 BPS, against 19.7 measured. A model that summed the two would have put the wool
     * ceiling at 8.5 and called a measured 8.72 impossible.
     *
     * @param degPerTick degrees the head covers in one tick; at or below zero nothing about
     *                   the head is known and only the tool floor is claimed
     */
    public static double floorTicksPerBlock(int breakTicks, double nearestDist,
                                            double degPerTick) {
        double grind = Math.max(1, breakTicks);
        if (!(degPerTick > 0)) return grind;
        return Math.max(grind, hopDeg(nearestDist) / degPerTick);
    }

    /**
     * The last of the reach, priced back. Zero inside the working radius, rising to one
     * tick at the edge — what a break the server refuses actually costs, which is the
     * retarget that has to follow it.
     */
    public static double overreachDeg(double nearestDist, double range, double degPerTick) {
        double inner = workingRadius(range);
        if (!(range > inner)) return 0.0;
        if (nearestDist <= inner) return 0.0;
        double over = Math.min(1.0, (nearestDist - inner) / (range - inner));
        return over * degPerTick;
    }
}
