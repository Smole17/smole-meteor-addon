package ru.smole.addon.feature.superminer;

/**
 * Whether two successive walk destinations are the same approach.
 *
 * <p>{@code SuperMiner.checkNoProgress} gives up on a walk target after
 * {@code WALKING_STUCK_THRESHOLD} (60) ticks without getting closer, and it
 * re-arms that clock whenever the destination changes. The walk target itself is
 * only cached for {@code WALK_TARGET_CACHE_TICKS} (40) ticks, and its score is
 * distance-weighted off the live eye position — so while the player bobs (a hop
 * moves the eye ~1.25 blocks) the rescan can hand back a different block of the
 * <em>same</em> cluster. 40 &lt; 60, so a destination that flips on every rescan
 * resets the give-up clock before it can ever mature, and an unwalkable cluster
 * is chased indefinitely instead of for three seconds.
 *
 * <p>Treating a nearby re-nomination as the same approach keeps the clock (and
 * the best-distance anchor) running across it. Cluster scoring uses a 5x5x5
 * neighbourhood, so two blocks of one cluster sit within a few blocks of each
 * other; {@link #SAME_APPROACH} is sized for that and no wider, so a genuinely
 * new destination still re-arms the clock.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class WalkProgressPolicy {

    private WalkProgressPolicy() {}

    /** Destinations within this many blocks of each other are one approach. */
    public static final double SAME_APPROACH = 3.0;

    private static final double SAME_APPROACH_SQ = SAME_APPROACH * SAME_APPROACH;

    /**
     * Whether {@code b} is a re-nomination of the approach already being tracked
     * toward {@code a}, rather than a new destination.
     */
    public static boolean sameApproach(int ax, int ay, int az, int bx, int by, int bz) {
        double dx = ax - bx, dy = ay - by, dz = az - bz;
        return dx * dx + dy * dy + dz * dz <= SAME_APPROACH_SQ;
    }
}
