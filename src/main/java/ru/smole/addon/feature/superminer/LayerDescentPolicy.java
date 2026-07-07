package ru.smole.addon.feature.superminer;

/**
 * Whether to <em>prefer descending</em> right now — abandon the last scattered
 * blocks of the current layer and dig into the solid floor underfoot instead of
 * picking the leftovers off one by one.
 *
 * <p>The top-down guards ({@link DigDownPolicy}, the at-or-above-feet preference
 * in block selection, the floor cost penalty in the sweep) correctly keep the
 * miner from boring a shaft while a <em>full</em> layer still needs work. But
 * they have no notion of "the layer is basically done." Once the layer around
 * the player has thinned to a sparse scatter of crumbs while a solid mass sits
 * directly below, those guards make the miner trek across the whole layer
 * grinding the last crumbs one at a time before it will touch the floor — the
 * slow, robotic "mined a layer then picked blocks one by one" behaviour instead
 * of simply descending. Leaving a small remnant of the layer behind is fine
 * (the design allows a &lt;20% remnant); descending is both faster and more
 * human than chasing scattered blocks.
 *
 * <p>This fires only when both hold, so it never bores a shaft under a real
 * upper mass and never tunnels on a thin flat field:
 * <ul>
 *   <li>the reachable at-or-above-feet blocks in range have thinned to
 *       {@code &lt;= upperThinMax} (the current layer is a scatter, not a wall);</li>
 *   <li>there is a solid floor mass to descend into
 *       ({@code &gt;= floorSolidMin} mineable blocks in the column underfoot).</li>
 * </ul>
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class LayerDescentPolicy {

    private LayerDescentPolicy() {}

    /**
     * @param upperReachableCount reachable blocks at or above the feet within mining range
     *                            (how much of the current layer is still workable right here)
     * @param floorMassCount      mineable blocks below the feet in the descendable column underfoot
     * @param upperThinMax        at or below this upper count the layer counts as "thinned to a scatter"
     * @param floorSolidMin       at or above this floor count there is a real mass to descend into
     * @return true to prefer descending (abandon the far upper scatter, dig the floor)
     */
    public static boolean descendNow(int upperReachableCount, int floorMassCount,
                                     int upperThinMax, int floorSolidMin) {
        return upperReachableCount <= upperThinMax && floorMassCount >= floorSolidMin;
    }
}
