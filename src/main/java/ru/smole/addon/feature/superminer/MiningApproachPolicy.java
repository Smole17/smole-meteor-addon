package ru.smole.addon.feature.superminer;

/**
 * Whether the body should keep closing on what it is mining instead of standing to mine it.
 *
 * <p>While MINING the body has exactly one drive: {@code tickCreepIntoWall}, which advances
 * only when {@code wallInFront} sees a solid face of whitelisted blocks straight ahead. That
 * is the dense case and it is served. On a scattered field there is no wall, so every tick
 * releases the movement keys and the body stands — the 2026-08-23 session ran MINING for 63%
 * of its ticks and the windows at 85%+ MINING averaged 0.94 blocks a second, against 4.3 for
 * a player who is simply walking. The head was doing all the work, 65 degrees of travel per
 * block, and the body was watching.
 *
 * <p>That is also what pays for {@link SweepRetargetPolicy}. Easing the stroke makes the head
 * slower on purpose; if the body kept standing through it the module would stand LONGER than
 * it does now. The two changes are one change.
 *
 * <p>The stop distance is rolled, not fixed. A constant would park the body at the same
 * offset from every target it ever walked to, which is the kind of repeatable geometry the
 * module exists to avoid.
 *
 * <p>Pure; no Minecraft types.
 */
public final class MiningApproachPolicy {

    private MiningApproachPolicy() {}

    /**
     * Blocks in the scan at or below which the mass counts as thin.
     *
     * <p>Above it there is nothing to walk to — what the head wants is already inside
     * {@code range} — and closing in would only bury the body in the mass it is mining.
     * Six is where the measured session sat while it was standing ({@code scan 0..10}, most
     * windows 1-6) and comfortably under a face worth creeping into.
     */
    public static final int THIN_MASS = 6;

    /**
     * Nominal horizontal distance to hold off a mining target, in blocks.
     *
     * <p>Walking onto the block is worse than standing off it: the aim goes vertical, the
     * target ends up in the body's own column and {@code AimConditioningPolicy} has to treat
     * the bearing as degenerate. Just over two blocks keeps the block comfortably in front.
     */
    public static final double HOLD_DIST = 2.2;

    /** Full width of the roll around {@link #HOLD_DIST}. */
    public static final double HOLD_SPREAD = 1.2;

    /**
     * Turn a roll in [0,1] into the distance this approach holds at.
     */
    public static double holdDist(double roll) {
        return HOLD_DIST + (Math.clamp(roll, 0.0, 1.0) - 0.5) * HOLD_SPREAD;
    }

    /**
     * @param wallInFront      the creep-into-wall drive already owns the body this tick
     * @param haveTarget       there is a block being mined to close on
     * @param massInReach      blocks the scanner is holding
     * @param horizDistToTarget horizontal distance from the body to that block
     * @param holdDist         this approach's rolled stop distance, from {@link #holdDist}
     */
    public static boolean closeIn(boolean wallInFront, boolean haveTarget, int massInReach,
                                  double horizDistToTarget, double holdDist) {
        if (wallInFront) return false;
        if (!haveTarget) return false;
        if (massInReach > THIN_MASS) return false;
        return horizDistToTarget > holdDist;
    }
}
