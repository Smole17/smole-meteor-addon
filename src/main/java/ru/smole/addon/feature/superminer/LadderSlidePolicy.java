package ru.smole.addon.feature.superminer;

/**
 * A ladder underfoot is not a stance — it is a slide.
 *
 * <h2>The false premise</h2>
 *
 * <p>{@code TargetSelector} carried this, twice, verbatim:
 *
 * <blockquote>Water and ladders are not "mid-air": <b>the player holds position</b> and mines
 * fine there.</blockquote>
 *
 * <p>Half of it is right. Water does hold you. A ladder does not: vanilla's
 * {@code LivingEntity} clamps vertical motion to <b>-0.15 per tick</b> while
 * {@code onClimbable} — read out of the 26.2 bytecode, sitting next to
 * {@code isSuppressingSlidingDownLadder}, which is the sneak that zeroes it. Press nothing and
 * the body sinks at 0.15 * 20 = <b>3.0 blocks a second</b>.
 *
 * <h2>The measurement</h2>
 *
 * <p>2026-08-19 at 20:48:27, six consecutive windows:
 *
 * <pre>
 *   dY  -2.0 -3.0 -3.0 -2.9 -2.9 -2.9     ~17 blocks down
 *   bps  2.0  1.9  1.0  2.0  2.0  2.0     12.3 / 9.5 / 13.0 either side
 *   fwd   0%   0%   0%   0%   0%   0%
 *   asc  off:dwell throughout
 * </pre>
 *
 * <p>The rate matches the vanilla clamp exactly, which is what makes this a mechanism rather
 * than a correlation.
 *
 * <p>The chain: the face was eaten through into a ladder shaft, so {@code tickCreepIntoWall} —
 * which presses only when a wanted block stands ahead at body height — stood down and
 * {@code fwd} fell from 85% to 0. Nothing held the body, so it sank. Feet Y then changed every
 * tick, so {@code LayerDwellPolicy} restarted the layer clock every tick, so {@code dwelling}
 * stayed true, so {@link VerticalChoicePolicy#choose} rule 1 answered STAY and <b>the ascent
 * was locked out of the entire descent</b>. Mining carried on throughout — because of the
 * premise above — aiming at mass that was receding upward ({@code cmt} climbing 11 to 19).
 *
 * <p>It also leaves the body ten blocks below a five-block band, which is precisely the entry
 * condition {@link StrandedEscapePolicy} exists to handle. <b>The ladder is upstream of the
 * strand.</b>
 *
 * <h2>What this changes, and what it deliberately does not</h2>
 *
 * <p>Three vertical motions are possible on a climbable and only one is a slide: sinking at the
 * clamp, climbing at +0.2 when forward presses the body into the ladder, and standing still
 * under sneak. Only sinking invalidates "holds position", so only sinking changes a decision —
 * the original premise stays correct, and stays in force, for the other two.
 *
 * <p>{@code LayerDwellPolicy} is NOT touched. Its restart-on-any-Y-change is the anti-elevator
 * hysteresis and is right for digging; the problem was never the clock but the sinking that
 * drove it, and arresting the slide removes the input rather than special-casing the rule.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class LadderSlidePolicy {

    private LadderSlidePolicy() {}

    /** What the body is doing on a climbable. */
    public enum Stance {
        /** Not on a climbable; nothing here applies. */
        OFF,
        /** On a climbable and under control — still, climbing, or stood on the floor. */
        HELD,
        /** On a climbable and sinking. */
        SLIDING
    }

    /**
     * Vertical speed at or below which the body counts as sliding, in blocks per tick.
     *
     * <p>-0.05, a third of vanilla's -0.15 clamp. Loose enough that float noise around a
     * standing body is never a slide, tight enough that the real clamp always is. The guard
     * {@code the_threshold_sits_between_stillness_and_the_vanilla_clamp} ties it to both ends
     * so it cannot drift away from the constant it exists to detect.
     */
    public static final double SLIDE_DY = -0.05;

    /**
     * @param onClimbable {@code Player#onClimbable}
     * @param onGround    feet on a solid floor — the base of a ladder is not a slide
     * @param dy          vertical delta movement, blocks per tick
     */
    public static Stance stance(boolean onClimbable, boolean onGround, double dy) {
        if (!onClimbable) return Stance.OFF;
        if (onGround) return Stance.HELD;
        return dy < SLIDE_DY ? Stance.SLIDING : Stance.HELD;
    }

    /**
     * Whether the climbable is holding the body still enough to mine from.
     *
     * <p>Replaces the bare {@code onClimbable()} term at the two airborne sites. <b>False when
     * OFF</b>, so a body merely in the air reads exactly as it did before this class existed —
     * the airborne test must not change meaning for anyone who is not on a ladder.
     */
    public static boolean holdsPosition(boolean onClimbable, boolean onGround, double dy) {
        return stance(onClimbable, onGround, dy) == Stance.HELD;
    }

    /**
     * Whether the body should press forward to stop sinking.
     *
     * <p>Forward on a ladder resolves the slide either way: facing the ladder it climbs at
     * +0.2, facing away it steps off. Both end the sink, which is the whole requirement — this
     * class does not need to know which way the body is pointed.
     */
    /**
     * Whether vanilla will mine at full speed in this stance.
     *
     * <p><b>Takes the same three inputs as {@link #holdsPosition} and gives a different
     * answer, deliberately.</b> That pair is the whole reason this method exists rather than
     * a bare {@code onGround} at each call site. {@code holdsPosition} answers a MOVEMENT
     * question — is the body staying where it is vertically — and a ladder pressed into
     * answers yes. Mining speed is a different question, and vanilla answers it with
     * {@code onGround()} alone: the last operation of {@code Player.getDestroySpeed} in the
     * 26.2 bytecode is {@code invokevirtual onGround:()Z ; ldc 5.0f ; fdiv}. Nothing else
     * rescues it — not a ladder, not water, not a held stance.
     *
     * <p><b>What confusing the two cost.</b> {@code holdsPosition} was wired into
     * {@code TargetSelector}'s {@code airborne} term, which vetoes targets the tool cannot
     * take in one hit. Told that a hanging body was not airborne, the veto stood down and
     * the selector committed to blocks that then took three ticks each — while the named
     * break, which only takes one-shot blocks, refused them outright. Measured on the live
     * mine: {@code corr(airborne share, gb rate)} of <b>+0.81 at t=14.1</b>, the strongest
     * term in the module's telemetry. The gb rate ran 0.25 with the body grounded and 0.65
     * above 30% airborne, and four windows sat at 100% airborne with <b>zero jumps and zero
     * takeoffs</b> — the signature of a body standing on a ladder rather than falling.
     * Airborne was 13% of mining ticks over the session.
     *
     * @param onClimbable accepted and unused: the signature is the point, so a call site
     *                    cannot pass the movement question's inputs to one and not the other
     * @param dy          likewise
     */
    @SuppressWarnings("unused")
    public static boolean minesAtFullSpeed(boolean onClimbable, boolean onGround, double dy) {
        return onGround;
    }

    public static boolean arrest(boolean onClimbable, boolean onGround, double dy) {
        return stance(onClimbable, onGround, dy) == Stance.SLIDING;
    }
}
