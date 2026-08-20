package ru.smole.addon.feature.superminer;

/**
 * Whether the body should stop mining and get back on the ground first.
 *
 * <h2>Why the question exists</h2>
 *
 * <p>Vanilla divides mining speed by five unless {@code onGround()}. That is the last
 * operation of {@code Player.getDestroySpeed} in the 26.2 bytecode —
 * {@code invokevirtual onGround:()Z ; ldc 5.0f ; fdiv} — and nothing rescues it: not a ladder
 * holding the body, not water floating it. A pickaxe that takes ice in one hit at 1.67 takes
 * three ticks at 0.33, which also puts the block outside the named aperture entirely, since
 * that one only ever takes blocks the tool one-shots.
 *
 * <p>Measured over 218 diag windows with both break apertures on:
 *
 * <pre>
 *   airborne &lt;= 5%    1.036 breaks per mining tick   (= 20.7 BPS)   n=149
 *   airborne 5-30%     0.665                                          n=47
 *   airborne &gt;= 30%   0.432                                          n=22
 * </pre>
 *
 * <p>{@code corr(airborne share, breaks per mining tick) = -0.62} at t=11.5. <b>The module
 * already exceeds 20 BPS whenever the body is grounded</b>; the ~10% of mining ticks spent
 * hanging are the entire remaining gap, and closing them is worth more than anything left in
 * the head, the tool or the aperture. The bad windows carry {@code jmp 0} and
 * {@code takeoff 0} — a body hanging on one of the mine's ladders rather than one in flight.
 *
 * <h2>Bounded on both sides, and why each bound is there</h2>
 *
 * <p><b>A grace period.</b> The module's own step-hop leaves the ground by design for a few
 * ticks. Reacting to that would have this policy fighting {@code HopArc} for the keys, and the
 * hop is how the body climbs a one-block ledge — it must be allowed to finish.
 *
 * <p><b>A budget.</b> Letting go on a climbable means vanilla sinks the body at 0.15/tick
 * (26.2 {@code LivingEntity}, beside {@code isSuppressingSlidingDownLadder}) — three blocks a
 * second, and a deep shaft would swallow it. The unmanaged version of exactly this cost 17
 * blocks in six seconds and is what put the body below its own depth band in the first place;
 * see {@link LadderSlidePolicy}. Past the budget the answer returns to MINE and
 * {@code StrandedEscapePolicy}, which already owns "the body is below where it belongs", takes
 * the problem back. Nothing here is allowed to become a second escape mechanism.
 *
 * <p><b>A deliberate climb is never interrupted.</b> When {@code AscentGovernor} is carrying
 * the body up, being off the ground is the point.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class GroundingPolicy {

    private GroundingPolicy() {}

    /** What the body should do with this tick. */
    public enum Action {
        /** Carry on; either the stance is fine or nothing here can improve it. */
        MINE,
        /** Stop pressing into the climbable and let the body settle back onto the ground. */
        DISMOUNT
    }

    /** Ticks off the ground before hanging is distinguishable from a step-hop. */
    public static final int GRACE_TICKS = 4;

    /** Ticks of dismount before this gives up — at 0.15/tick that is three blocks. */
    public static final int DISMOUNT_BUDGET_TICKS = 20;

    /**
     * @param onGround      {@code Player.onGround()} — the only stance vanilla mines at full
     *                      speed in
     * @param onClimbable   {@code Player.onClimbable()}; without one there is nothing to step
     *                      off and a fall resolves itself
     * @param climbing      {@code AscentGovernor} is carrying the body up on purpose
     * @param airborneTicks consecutive ticks the body has been off the ground
     */
    public static Action decide(boolean onGround, boolean onClimbable,
                                boolean climbing, int airborneTicks) {
        if (onGround) return Action.MINE;
        if (climbing) return Action.MINE;
        if (!onClimbable) return Action.MINE;
        if (airborneTicks < GRACE_TICKS) return Action.MINE;
        if (airborneTicks >= GRACE_TICKS + DISMOUNT_BUDGET_TICKS) return Action.MINE;
        return Action.DISMOUNT;
    }
}
