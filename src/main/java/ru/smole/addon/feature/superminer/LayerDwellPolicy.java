package ru.smole.addon.feature.superminer;

/**
 * How long the miner must work a layer before it is allowed to lose the next one —
 * the brake that turns a plunge into strip-mining.
 *
 * <p>Free-Sweep had exactly one descent brake, {@link DescentDepthPolicy#capped},
 * and that brake has a starvation escape valve: when no mineable mass remains
 * above the cap it yields, so a too-small cap degrades gracefully instead of
 * locking up. The valve is a plain boolean with no rate limit behind it, and its
 * input is the scan sphere — {@code search-range} blocks, twenty by default — not the
 * mine. So "the band is worked out" really means "the band is worked out
 * <em>within fourteen blocks of me</em>", and the answer to that is to walk along
 * the band, not to dig through it.
 *
 * <p>Instead the valve opened and nothing closed it. Observed 2026-08-03: the
 * miner dropped six layers in a single second ({@code down 8 / flat 9},
 * {@code depth 5/5} to {@code depth 11/5}), landed in a pit whose walls put mass
 * above the cap again, and sat there at 0 BPS. The user's word for it is
 * <em>всплеск вниз</em> — a downward burst — and the report is that the miner
 * "digs down stupidly and never lingers on a layer."
 *
 * <p>So: having changed layer, hold the floor shut for {@code dwellTicks} while
 * there is still work to do on this layer. With the floor shut and nothing at or
 * above the feet in arm's reach, the sweep runs out of candidates and the state
 * machine walks — which is the behaviour that was wanted all along.
 *
 * <p><b>The release must be reach-scoped, and originally it was not.</b> The first
 * version asked "is there any in-list block at or above the feet anywhere in the
 * scan sphere?", and the sphere is {@code search-range} — twenty blocks by default. In a
 * mine that question is answered YES by the wall beside you, the ceiling over you
 * and the mass you are standing next to, essentially always. So the escape valve
 * never opened and the floor was, in practice, shut unconditionally for the whole
 * dwell — three seconds per layer at the default. Worse, it shut precisely when it
 * hurt most: {@code descendNow} fires exactly when the reachable upper mass has
 * thinned out, which is the moment there is nothing left to mine here, so the miner
 * spent those three seconds trekking after crumbs at 0 BPS. That is the reported
 * "old builds dug noticeably better", and it is also the direct opposite of the
 * standing instruction — when few blocks remain on a layer and more sit below,
 * dig down and move on rather than chase the leftovers.
 *
 * <p>The rate brake survives as what it always should have been: an
 * <em>unconditional</em> {@link #BURST_GAP_TICKS} floor between layers. That alone
 * makes the six-layers-in-a-second plunge impossible, and it does not depend on
 * reading the surroundings correctly. Past the gap the full dwell still applies —
 * but only while the layer actually has reachable work left on it.
 *
 * <p>The reach scope is also what keeps this from being the reverted 2026-07-09
 * experiment (descend-nearby-radius/max). That one counted surface-exposed blocks
 * over {@code range * 2} with NO reach gate and used them to VETO the descend
 * decision, which in a solid area box is always over the threshold — so descent
 * could never happen and the miner ground the top of the box forever. This is the
 * mirror image: a reach-gated count that can only RELEASE a timed hold, never
 * create one, so its failure mode is descending too readily rather than not at all.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class LayerDwellPolicy {

    private LayerDwellPolicy() {}

    /**
     * The minimum number of ticks between two layer changes, enforced no matter what
     * the surroundings look like.
     *
     * <p>This is the part of the brake that actually stops the plunge, and it is
     * deliberately independent of any world reading: the burst being defended against
     * was six layers in a single second, so a floor of a little over half a second
     * between layers already bounds it to under two. Everything above this gap is a
     * preference about where to spend time; this is the hard limit.
     *
     * <p>Kept short on purpose. A staircase down at roughly one layer every 0.6&nbsp;s
     * is a pace a player produces without thinking, whereas the three seconds the
     * unconditional dwell was imposing is a bot standing on a spent layer.
     */
    public static final int BURST_GAP_TICKS = 12;

    /**
     * Whether floor mining is held shut right now.
     *
     * <p>Two brakes in one: an unconditional {@link #BURST_GAP_TICKS} gap that no
     * amount of starvation can shorten, and — past it — the full dwell, which applies
     * only while the layer still has reachable work on it.
     *
     * @param ticksSinceLayerChange ticks since the feet last changed layer
     * @param dwellTicks            the configured dwell; {@code <= 0} disables the brake
     *                              entirely, gap included
     * @param upperWorkInReach      whether more than a scatter of mineable in-list blocks
     *                              remains at or above the feet <em>within mining
     *                              reach</em> — the same reach-gated signal the descend
     *                              trigger keys off, so the hold releases exactly when
     *                              the trigger wants to fire. False means this layer is
     *                              spent where the body stands: dig down and move on
     *                              rather than trek after the leftovers.
     */
    public static boolean held(int ticksSinceLayerChange, int dwellTicks,
                               boolean upperWorkInReach) {
        if (dwellTicks <= 0) return false;
        // Never longer than the dwell itself: a user who sets a 5-tick dwell asked for a
        // 5-tick brake, and silently serving 12 would be the same kind of surprise this
        // whole class exists to remove.
        if (ticksSinceLayerChange < Math.min(BURST_GAP_TICKS, dwellTicks)) return true;
        if (!upperWorkInReach) return false;
        return ticksSinceLayerChange < dwellTicks;
    }

    /**
     * The dwell age to carry into the next tick.
     *
     * <p>Restarts on <em>any</em> change of layer, not only a descent. A layer is a
     * layer: after a mine reset teleports the player back to the top, the top band
     * deserves its dwell just as much, and a one-block step up on uneven ground
     * costs only that the miner keeps mining horizontally — the direction this whole
     * policy is pushing anyway. It cannot wedge, because {@code upperMassInScan}
     * releases the hold whenever horizontal work has actually run out.
     *
     * @param feetY     the player's current feet Y
     * @param lastFeetY the feet Y this counter was last advanced against
     * @param ticks     the current dwell age
     * @return the dwell age to store back (saturating, so a long stay never wraps)
     */
    public static int track(int feetY, int lastFeetY, int ticks) {
        if (feetY != lastFeetY) return 0;
        return ticks >= Integer.MAX_VALUE ? ticks : ticks + 1;
    }
}
