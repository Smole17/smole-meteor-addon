package ru.smole.addon.feature.superminer;

/**
 * Whether to start a ladder ascent — the Sweep answer to "the bottom of the
 * mine is worked out."
 *
 * <p>When the area around the player is starved (no viable walk-target mass
 * anywhere in scan range and only crumbs nearby — the same condition as the
 * crumb-stop), the miner used to grind leftovers or idle at 0 BPS. The human
 * move is to climb the mine-wall ladder back to a richer layer. This policy
 * decides <em>when</em> that commitment is made:
 * <ul>
 *   <li><b>Sustained starvation</b>: the starved condition must hold for
 *       {@code starveMinTicks} consecutive ticks (~2.5 s) so a single empty
 *       scan blip never sends the miner walking off to a ladder;</li>
 *   <li><b>Post-dismount cooldown</b>: after stepping off a ladder the miner
 *       commits to the new layer for {@code cooldownTicks} (~15 s) instead of
 *       oscillating climb/dismount/climb.</li>
 * </ul>
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The caller
 * (SuperMiner.tickAscent) applies the mode gates: climb-ladders setting on,
 * Sweep mode, non-area, state not MINING/RETURNING.
 */
public final class LadderAscentPolicy {

    private LadderAscentPolicy() {}

    /**
     * @param starvedTicks   consecutive ticks the sweep has been starved
     *                       (no viable mass + only crumbs nearby)
     * @param starveMinTicks required starvation duration before ascending
     * @param cooldownTicks  ticks left of the post-dismount cooldown
     *                       ({@code <= 0} means ready)
     * @return true to start an ascent (find a ladder and climb)
     */
    public static boolean shouldAscend(int starvedTicks, int starveMinTicks, int cooldownTicks) {
        return starvedTicks >= starveMinTicks && cooldownTicks <= 0;
    }

    /**
     * Whether the whole scan cube holds too little work to bother staying —
     * the second leg of "starved". Strict starvation (no viable mass at all)
     * proved too narrow in-game: a mined-out mine bottom keeps a scatter of
     * tiny 3-block pockets, each "viable" to the walk-target scorer, so the
     * bot ground pockets instead of climbing to the big mass above. A sweep
     * at ~20 BPS clears {@code poorAreaMin} blocks in seconds; below that
     * total the ladder trip wins.
     *
     * @param totalBlocks how many minable blocks the scan found in range
     * @param poorAreaMin threshold; {@code <= 0} disables the poor-area check
     */
    public static boolean areaPoor(int totalBlocks, int poorAreaMin) {
        return poorAreaMin > 0 && totalBlocks < poorAreaMin;
    }

    /**
     * Next value of the starvation accumulator that {@link #shouldAscend} reads.
     *
     * <p>The naive counter reset the accumulator to 0 on every MINING tick, so
     * the brief darts to scattered 3-block pockets at a worked-out bottom (the
     * {@code M11}/{@code M21} bursts in the diag) kept zeroing it and it never
     * reached the threshold — the ascent never fired. Instead of a hard reset,
     * a MINING tick LEAKS the counter by {@code mineDecay}:
     * <ul>
     *   <li><b>Rich area</b> ({@code !starved}) — hard-reset to 0, so real work
     *       reappearing always cancels a pending climb.</li>
     *   <li><b>Starved, walking</b> — rise by 1. A worked-out bottom is
     *       WALKING-dominant, so the counter climbs to the threshold.</li>
     *   <li><b>Starved, mining</b> — fall by {@code mineDecay}. A brief pocket
     *       burst only nibbles the accrued starvation, but a <em>sustained</em>
     *       productive vein produces enough consecutive mining ticks to drain
     *       the counter to 0 and pin it there, so a real vein is never abandoned
     *       mid-dig to chase the ladder.</li>
     * </ul>
     * Clamped to {@code [0, cap]}.
     *
     * @param prev       current accumulator value
     * @param starved    whether this tick is starved (empty / poor-area / crumbs)
     * @param mining     whether the miner is actively breaking a block this tick
     * @param mineDecay  leak per mining tick (>= 1 enforced)
     * @param cap        upper clamp (the starve threshold)
     */
    public static int nextStarvedTicks(int prev, boolean starved, boolean mining,
                                       int mineDecay, int cap) {
        if (!starved) return 0;
        int next = mining ? prev - Math.max(1, mineDecay) : prev + 1;
        return Math.max(0, Math.min(next, cap));
    }
}
