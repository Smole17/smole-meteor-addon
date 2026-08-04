package ru.smole.addon.feature.superminer;

import java.util.function.IntPredicate;

/**
 * How much elevation the plain walker ({@code SuperMiner.moveToward}) can gain
 * on its own, and therefore which repositions are worth attempting at all.
 *
 * <p>The walker has exactly one climbing move: a single-block step-up, taken by
 * holding forward while jumping. It has no ladder move, no two-block boost and
 * no staircase builder. Anything higher than one block is not "slow", it is
 * <em>impossible</em> — and a walker that keeps trying anyway is the
 * "starts jumping at a wall and hangs" failure: the obstacle branch fires every
 * tick, the hop changes nothing, and mining throughput goes to zero for as long
 * as the target stays nominated.
 *
 * <p>This matters most under layer mining, where {@code blocksToMine} is clamped
 * to the current layer: when that layer sits above the feet there is no other
 * mass in the set to fall back to, so the miner fixates on the unclimbable one
 * instead of working what is in front of it. The design priority is throughput
 * (~20 BPS), so the correct answer is to drop the cluster and let the layer
 * progression move on, not to grind at a wall.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes (mirrors
 * {@link DirectRepositionPolicy} / {@link MineVsWalkPolicy}). The world probes
 * that decide {@code landingClear} stay in {@code SuperMiner}.
 */
public final class ClimbPolicy {

    private ClimbPolicy() {}

    /** The only elevation gain the walker can make: one block, forward + jump. */
    public static final int MAX_CLIMB = 1;

    /**
     * How far up {@link #measureRise} counts before it gives up. Every rise above
     * {@link #MAX_CLIMB} is refused identically, so a two-block face and a cliff
     * are the same answer and there is no reason to scan the sky — the cap only
     * has to be high enough that "too tall" is never confused with "clear".
     */
    public static final int MAX_PROBE_RISE = 3;

    /**
     * Ticks a taken hop stays committed — forward held, no strafe — before the
     * walker re-decides. A vanilla jump leaves the ground at 0.42 b/t, apexes
     * ~1.25 blocks up around tick 6 and is back on the floor by tick 11-12, and
     * the body is only above the step for the middle of that arc. Releasing
     * forward earlier is the failure this constant exists to prevent: a jump
     * taken from wall contact starts with ~zero horizontal velocity, so without
     * forward air-control through the arc it goes straight up and lands exactly
     * where it started.
     */
    public static final int HOP_TICKS = 12;

    /**
     * Consecutive failed hops at one destination before the walker stops trying.
     * The probes below cannot see everything that defeats a carry (a mob in the
     * way, an entity collision, a shove, a slab-shaped face), so the bound is
     * what actually guarantees the bot never bounces at a wall indefinitely: at
     * two failures the climb is written off and the walk is abandoned by the
     * caller's normal no-progress path.
     */
    public static final int MAX_HOP_ATTEMPTS = 2;

    /**
     * Whether a hop at the obstacle in front can actually mount it.
     *
     * <p>Airborne is excluded because a second jump does nothing, and a zero or
     * negative rise means there is nothing to mount — the collision came from a
     * corner or a wall, where jumping only wastes the tick.
     *
     * <p>Both clearance probes are required and they are <em>different</em>
     * cells. {@code landingClear} is the body-height space above the obstacle
     * (where the player ends up); {@code headroomClear} is the space above the
     * player's own head at the take-off. A two-high corridor — the normal shape
     * of a mined tunnel — leaves only ~0.2 blocks of rise before the head hits
     * the ceiling, so the step top is unreachable however long forward is held.
     * That case must not jump at all: it is the "stands in front of a block and
     * keeps bouncing" report in its purest form.
     *
     * @param rise          obstacle top Y minus the player's feet Y
     * @param landingClear  body-height clearance above the obstacle
     * @param headroomClear body-height clearance above the player's head
     * @param onGround      player is standing (a mid-air jump input is a no-op)
     */
    public static boolean mountable(int rise, boolean landingClear, boolean headroomClear,
                                    boolean onGround) {
        if (!onGround || !landingClear || !headroomClear) return false;
        return rise == MAX_CLIMB;
    }

    /**
     * How tall the thing in the travel column actually is, in blocks above the
     * feet. This is the measurement every jump driver except the walker's obstacle
     * branch used to do without: they decided from where the <em>waypoint</em> was
     * ({@code dy > 0.5}) or from whether something had been <em>touched</em>
     * ({@code horizontalCollision}), neither of which says anything about height,
     * so a two-block face and a one-block step produced the same jump.
     *
     * <p>{@code passableAhead.test(h)} asks whether the cell {@code h} above the
     * feet, in the direction of travel, can be walked through. The count is of
     * consecutive impassable cells from feet level up, so {@code 0} means the way
     * is clear and {@code n} means the face is {@code n} blocks tall. An overhang
     * over a clear step is deliberately NOT counted — whether the landing survives
     * is {@code landingClear}'s question, and conflating the two would refuse a
     * legal hop for the wrong reason.
     *
     * @param cap stop counting here; the result is then {@code cap + 1}, which is
     *            still {@code > MAX_CLIMB} and therefore still refused
     */
    public static int measureRise(IntPredicate passableAhead, int cap) {
        int rise = 0;
        while (rise <= cap && !passableAhead.test(rise)) rise++;
        return rise;
    }

    /**
     * The single question every jump driver asks: should the body leave the ground
     * at the face in front of it? {@link #mountable} decides the geometry,
     * {@link #hopAllowed} bounds the retries.
     *
     * <p>Note what is <em>not</em> an input: the destination. A jump is a reaction
     * to what the body is walking into, not to where it is going — deciding it from
     * the target's height is what let a route node two layers up (a path planned
     * from a feet position the body has since left) hold the jump key down forever.
     */
    public static boolean climbHop(int rise, boolean landingClear, boolean headroomClear,
                                   boolean onGround, int attempts) {
        return hopAllowed(attempts) && mountable(rise, landingClear, headroomClear, onGround);
    }

    /**
     * Whether another take-off is allowed after {@code attempts} hops at this
     * destination failed to gain the layer. See {@link #MAX_HOP_ATTEMPTS}.
     */
    public static boolean hopAllowed(int attempts) {
        return attempts < MAX_HOP_ATTEMPTS;
    }

    /**
     * Whether a finished hop actually mounted anything. Measured in feet Y, not
     * in horizontal progress: the point of the hop is the layer, and landing
     * back on (or below) the take-off floor is a failure to be counted.
     */
    public static boolean hopLanded(int takeoffFeetY, int feetYNow) {
        return feetYNow > takeoffFeetY;
    }

    /**
     * Whether a resolved stand spot is worth walking to, elevation-wise. A spot
     * more than {@link #MAX_CLIMB} above the feet cannot be reached by walking,
     * so the caller should abandon the cluster rather than approach it.
     *
     * <p>Descending is never gated: dropping down costs nothing and is always
     * available.
     *
     * @param playerFeetY feet Y of the player
     * @param standSpotY  feet Y of the stand spot the target must be worked from
     */
    public static boolean chaseWorthwhile(int playerFeetY, int standSpotY) {
        return standSpotY - playerFeetY <= MAX_CLIMB;
    }
}
