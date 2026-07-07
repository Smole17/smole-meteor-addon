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
}
