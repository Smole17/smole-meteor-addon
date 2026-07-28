package ru.smole.addon.feature.superminer;

/**
 * Whether the miner should leave a finished layer by climbing ONE layer up onto
 * an adjacent ledge instead of digging down.
 *
 * <p>SuperMiner's vertical movement was one-way: {@link LayerDescentPolicy}
 * decided "this layer is spent" and the only outcome was to dig the floor. This
 * policy is the fork at that same decision — the layer is spent either way, so
 * the only question is which direction to leave it in. Because it is reachable
 * only at that fork, a dense wall face being mined at full speed can never be
 * interrupted to go climbing.
 *
 * <p>The roll ({@code rollPct} vs {@code chancePct}) is what makes the behaviour
 * read as human: sometimes up, sometimes down, with no fixed alternation for an
 * observer to lock onto. The caller draws the roll so this class stays
 * deterministic.
 *
 * <p>{@code ledgeY <= cycleTopY} is a hard ceiling: an ascent may only recover
 * height lost to descending, never climb above where the mine cycle started. An
 * unanchored {@code cycleTopY} ({@link Integer#MIN_VALUE}) fails closed.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes (mirrors
 * {@link DescentDepthPolicy} / {@link DigDownPolicy}). The ledge search and the
 * hop itself need the world and stay in {@code SuperMiner}.
 */
public final class AscentPolicy {

    private AscentPolicy() {}

    /**
     * @param layerDone     whether the existing descend gate says this layer is spent
     * @param ledgeFound    whether a standable ledge one block up was located
     * @param upperMass     wanted blocks at or above the ledge that would be in reach from it
     * @param minUpperMass  how much of that mass makes the hop worth it
     * @param ledgeY        feet Y of the candidate ledge
     * @param cycleTopY     tracked top of the current mine; {@link Integer#MIN_VALUE} = unanchored
     * @param cooldownReady whether the post-attempt cooldown has elapsed
     * @param rollPct       caller's dice roll, 0..99
     * @param chancePct     configured ascent chance in percent; {@code <= 0} disables
     * @return {@code true} to climb instead of descending
     */
    public static boolean shouldAscend(boolean layerDone,
                                       boolean ledgeFound,
                                       int upperMass, int minUpperMass,
                                       int ledgeY, int cycleTopY,
                                       boolean cooldownReady,
                                       int rollPct, int chancePct) {
        if (chancePct <= 0) return false;                  // feature off
        if (!layerDone || !ledgeFound || !cooldownReady) return false;
        if (cycleTopY == Integer.MIN_VALUE) return false;  // no anchor: fail closed
        if (ledgeY > cycleTopY) return false;              // ceiling
        if (upperMass < minUpperMass) return false;
        return rollPct < chancePct;
    }

    /**
     * Whether one scanned block counts toward a candidate ledge's "is the layer
     * above worth climbing to" mass: it must sit at or above the ledge's own feet
     * level, and be within reach of an eye standing on that ledge.
     *
     * @param posY     block Y
     * @param ledgeY   feet Y of the candidate ledge
     * @param distSq   squared distance from the ledge eye to the block centre
     * @param rangeSq  squared mining range
     */
    public static boolean countsAsUpperMass(int posY, int ledgeY, double distSq, double rangeSq) {
        return posY >= ledgeY && distSq <= rangeSq;
    }
}
