package ru.smole.addon.feature.superminer;

/**
 * How fast the miner crosses open ground between mining spots — whether it holds
 * sprint, and whether it sprint-jumps on the way.
 *
 * <p>The module has no concept of travel speed at all. Jump is wired in exactly
 * one place, {@link ClimbPolicy}, as a one-block <em>climbing</em> primitive taken
 * at an obstacle, and no jump decision anywhere reads the distance to the
 * destination. A twelve-block trek across an empty floor and a one-block shuffle
 * therefore emit the identical key pattern: W, held, at walking speed for as long
 * as it takes. That is the reported "spacebar is not used; when the block is more
 * than 10 blocks away it could hold space to run there" — the miner spends
 * seconds at 0 BPS walking somewhere a player would have covered in a third of
 * the time.
 *
 * <p>Sprint-jumping is not merely absent, it is structurally impossible in the
 * current walker: {@code PathExecutor} requires {@code !input.jump} before it will
 * sprint at all, and {@code moveToward} drops sprint on both of its hop paths. The
 * two inputs a real player uses <em>together</em> are today mutually exclusive, so
 * neither half can be fixed on its own. This class decides them together, as one
 * gait, and leaves the callers to stop vetoing the combination.
 *
 * <p>Two facts read out of the 1.21.11 client bytecode bound the hop:
 * <ul>
 *   <li>{@code canStartSprinting} requires {@code hasForwardMovement()} AND
 *       {@code !horizontalCollision}. Vanilla refuses to start a sprint while the
 *       body is against something, so a travel hop is a move made on open ground
 *       <em>before</em> contact and never at it. A hop at contact is
 *       {@link ClimbPolicy}'s job — a different move, with a different failure
 *       mode (the "bounces at a wall and hangs" report), and the two must not be
 *       confused for one another.</li>
 *   <li>Sneaking scales the movement input by 0.3 in the AIR as well as on the
 *       ground. A hop taken while sneaking leaves the floor with almost no carry
 *       and lands roughly where it took off: slower than just walking, and a
 *       conspicuous bounce-in-place tell on top of that.</li>
 * </ul>
 *
 * <p>The cadence itself is the last tell. Jumping on every single landing is a
 * perfectly periodic square wave on the jump key that no hand produces, so one
 * landing in {@link #HOP_SKIP_PERIOD} is deliberately let pass. The cost is a few
 * percent of travel speed; the gain is that the key trace has no exact period.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. Every world probe it
 * consumes — ground contact, headroom, collision — stays in {@code SuperMiner}.
 */
public final class TravelGaitPolicy {

    private TravelGaitPolicy() {}

    /**
     * Widest heading error that still holds W and can therefore sprint. Mirrors
     * {@code WalkSteerPolicy.FORWARD_LIMIT_DEG}: it is the half-width of the
     * forward octant, past which the steering holds a strafe key instead of W and
     * vanilla's {@code hasForwardMovement()} gate would refuse the sprint anyway.
     * Duplicated as a literal so this class stays standalone.
     */
    public static final float SPRINT_LIMIT_DEG = 67.5f;

    /**
     * A travel hop is only taken while running nearly straight at the
     * destination. A jump commits about twelve ticks of trajectory with only a
     * sliver of air control per tick, so a heading error at take-off is mostly
     * flown out rather than steered out. At 45 degrees — two thirds of
     * {@link #SPRINT_LIMIT_DEG}, so the hop cone is strictly inside the sprint
     * cone — the arc still lands broadly toward the destination; wider than that
     * and the hop buys lateral drift that has to be walked back off.
     */
    public static final float HOP_LIMIT_DEG = 45f;

    /**
     * One landing in HOP_SKIP_PERIOD is deliberately not jumped, so the cadence
     * is not a metronome. A sprint-jump cycle is roughly twelve ticks, so five of
     * them is about three seconds: short enough that the irregularity appears
     * within a single trek, long enough that four hops in five survive and the
     * gait still reads as sprint-jumping rather than as a stutter.
     */
    public static final int HOP_SKIP_PERIOD = 5;

    /**
     * One tick of travel gait. Sprint is a steady-state hold; jump is a per-tick
     * press that only ever means something on the tick a landing is available.
     */
    public record Gait(boolean sprint, boolean jump) {}

    /**
     * Decides both travel inputs for this tick.
     *
     * <p>The two are independent of each other but share the heading test: sprint
     * needs W held ({@link #SPRINT_LIMIT_DEG}), while the hop needs the tighter
     * {@link #HOP_LIMIT_DEG} because it cannot be steered once airborne. Distance
     * gates only the hop — walking a short way at a sprint is free and harmless,
     * whereas hopping the last two blocks to a destination is the bunny-hopping
     * tell with none of the speed benefit.
     *
     * @param distToDestination  horizontal blocks to the FINAL destination, not the next waypoint
     * @param yawErrorDeg        signed travel-bearing minus body-yaw error (wrapped internally)
     * @param onGround           the hop can only be taken from the ground
     * @param headroomClear      two blocks of air above the feet; a hop in a 2-high corridor is a
     *                           head-on-ceiling bounce
     * @param horizontalCollision gates the HOP only — never launch into a wall. It does not
     *                           gate the sprint: vanilla's own condition is
     *                           {@code isBlockedFromSprinting()}, i.e. collided AND not
     *                           collided SOFTLY, and a plain {@code !horizontalCollision}
     *                           test releases the key in the wall-brushing case vanilla
     *                           keeps sprinting through — which is the normal geometry of a
     *                           mined corridor. Asking to sprint when vanilla will not is
     *                           harmless; it simply does not sprint.
     * @param unmountableAhead   a face taller than {@link ClimbPolicy#MAX_CLIMB} stands in the
     *                           travel column. {@code horizontalCollision} only speaks once the
     *                           body has ALREADY touched something, and this policy looked no
     *                           further — so on open ground it launched at a two-block face it
     *                           had not reached yet, landed short, and hopped again on every
     *                           landing until contact finally suppressed it. Running at the face
     *                           is fine and stays; leaving the ground for it is the tell. A
     *                           ONE-block step is not unmountable and is still hopped: that is
     *                           how a player crosses terrain.
     * @param sneaking           sneaking scales air control to 0.3, so a hop cannot carry
     * @param sprintAllowed      the allow-sprint setting
     * @param jumpAllowed        the allow-jump setting. A travel hop is a jump, so the
     *                           setting that says "do not jump" governs it too;
     *                           sprint-jump-distance is the separate distance knob.
     * @param sprintJumpDistance the sprint-jump-distance setting; &lt;= 0 disables travel hops
     * @param hopIndex           a counter advanced once per grounded tick on which a hop is
     *                           geometrically on the table, so one suppression costs a
     *                           single tick of ground contact rather than latching hops off
     * @return the gait; {@code jump} additionally requires {@code sprintAllowed}, because a
     *         hop at plain walking speed is the bunny-hop tell with none of the speed
     */
    public static Gait decide(double distToDestination, float yawErrorDeg, boolean onGround,
                              boolean headroomClear, boolean horizontalCollision,
                              boolean unmountableAhead, boolean sneaking,
                              boolean sprintAllowed, boolean jumpAllowed,
                              double sprintJumpDistance, int hopIndex) {
        float e = Math.abs(wrapDegrees(yawErrorDeg));

        boolean sprint = sprintAllowed && e <= SPRINT_LIMIT_DEG;

        boolean jump = sprintAllowed && jumpAllowed
            && sprintJumpDistance > 0
            && distToDestination > sprintJumpDistance
            && onGround && headroomClear && !horizontalCollision && !unmountableAhead && !sneaking
            && e <= HOP_LIMIT_DEG
            // floorMod, not %, so a hop counter that wrapped negative still skips
            // one landing in five instead of one in ten.
            && Math.floorMod(hopIndex, HOP_SKIP_PERIOD) != HOP_SKIP_PERIOD - 1;

        return new Gait(sprint, jump);
    }

    /** Shortest signed way round, so a bearing across the +-180 seam reads as a
     *  small error rather than a near-full circle. */
    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
