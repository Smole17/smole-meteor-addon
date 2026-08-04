package ru.smole.addon.feature.superminer;

/**
 * Where the body has to be standing, horizontally, before the block underfoot is
 * worth breaking.
 *
 * <p>Once the current layer has thinned out, breaking the block under the feet and
 * dropping through it is both faster and more human than trekking after the last
 * scattered blocks — that is what the descent trigger is for. But the module has
 * never had any <em>horizontal</em> stance code, and the descent is pure geometry:
 * the player box is 0.6 blocks wide and the hole one broken block leaves is 1x1, so
 * the body clears it only while its centre lies inside {@code [0.3, 0.7]} on
 * <b>both</b> horizontal axes. That is about 16% of uniformly distributed stopping
 * positions, and every stopping rule in the module lands outside it most of the
 * time: the plain walker returns as soon as it is within 0.5 of the cell centre, the
 * path executor calls a waypoint reached at 0.8, and the creep-into-wall
 * deliberately pins the body flush against a block face, roughly 0.2 off centre.
 *
 * <p>Off centre, the box overlaps the neighbouring column, whose floor is still
 * solid — so when the block breaks the player does not fall, it stands on the rim of
 * a one-deep pit. That failure is self-cancelling in the worst way: the descent
 * trigger re-reads the column at the live feet position, finds air one block down,
 * concludes there is nothing to descend into, and sends the miner straight back to
 * trekking after the crumbs it had just decided to abandon. From the outside it
 * looks like the miner changed its mind for no reason, once per pit, forever.
 *
 * <p>So the descent gets a stance step: nudge the body into the window first, break
 * second. The target is a window <em>with margin</em>, not the exact centre. A human
 * does not centre themselves perfectly, and a rule that demanded it would never be
 * satisfied — sub-block movement noise would keep the stance oscillating and the
 * descent would never fire at all. The margin is also what makes the answer stable
 * across a tick: a body parked on the window edge can drift a little and still drop.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes (mirrors
 * {@link DigDownPolicy} / {@link ClimbPolicy}). Turning a {@link Nudge} into
 * movement input stays in {@code SuperMiner}.
 */
public final class DigDownStancePolicy {

    private DigDownStancePolicy() {}

    /** Half the player's 0.6-block hitbox width: how far the body extends from its centre. */
    public static final double HALF_WIDTH = 0.3;

    /**
     * Slack inside the hole so one tick of drift cannot put a corner back on the rim.
     * Walking moves the body ~0.13 blocks per tick and sneaking ~0.065, so this is
     * about one sneaking tick of room on each side — enough that the stance settles
     * instead of hunting, and small enough that the window it leaves (0.24 blocks
     * wide) is still comfortably reachable.
     */
    public static final double MARGIN = 0.08;

    /** Lower edge of the fall-through window within a cell. */
    public static final double LOW = HALF_WIDTH + MARGIN;

    /** Upper edge of the fall-through window within a cell. */
    public static final double HIGH = 1.0 - LOW;

    /**
     * Whether a body at these in-cell fractions will drop through a 1x1 hole beneath
     * it. Both edges are inclusive: a body exactly on the edge still has
     * {@link #MARGIN} of real clearance, because the edge is measured against the
     * padded window, not against the hitbox.
     *
     * <p>A NaN fraction is never centred. Coordinates only go NaN when something
     * upstream is already broken, and the safe reading of "unknown" is "do not break
     * the floor".
     */
    public static boolean centred(double fracX, double fracZ) {
        return fracX >= LOW && fracX <= HIGH
            && fracZ >= LOW && fracZ <= HIGH;
    }

    /** World-space horizontal direction the body must move to reach the window.
     *  Both components are 0 when already centred. Not normalised. */
    public record Nudge(double dx, double dz) {}

    /**
     * The nudge that carries a body at {@code (fracX, fracZ)} into the fall-through
     * window.
     *
     * <p>The axes are independent, and each one aims at the <em>near</em> edge rather
     * than at the cell centre. Walking to the centre would be a longer correction for
     * no benefit and would overshoot past the far edge as often as not; walking to
     * the near edge is the shortest move that makes the descent legal, which is also
     * what a player does — a small shuffle, not a re-approach.
     *
     * @param fracX in-cell fraction on X, see {@link #frac(double)}
     * @param fracZ in-cell fraction on Z
     * @return the signed world-space offsets, {@code (0, 0)} when already centred
     */
    public static Nudge nudge(double fracX, double fracZ) {
        return new Nudge(axisNudge(fracX), axisNudge(fracZ));
    }

    /** Signed distance from {@code f} to the near edge of {@code [LOW, HIGH]}, 0 inside it. */
    private static double axisNudge(double f) {
        if (f < LOW) return LOW - f;
        if (f > HIGH) return HIGH - f;
        return 0.0;
    }

    /** In-cell fraction of a world coordinate: the part of it inside its own block.
     *  Correct for negative coordinates (-3.25 is 0.75 inside block -4). */
    public static double frac(double worldCoord) {
        return worldCoord - Math.floor(worldCoord);
    }
}
