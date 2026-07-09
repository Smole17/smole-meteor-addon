package ru.smole.addon.feature.superminer;

/**
 * Whether free-Sweep descent should be <em>refused</em> right now because the
 * miner has reached the bottom of its allowed top band.
 *
 * <p>A reset-mine regenerates after N blocks are mined and teleports the player
 * back to the top, so the miner never needs to reach the true bottom — boring
 * straight down only strands the wide upper layers and drops it into a
 * ~1&nbsp;BPS nibble-trek at a worked-out bottom. Capping descent to a band of
 * {@code maxDepth} layers below the tracked mine top keeps it in dense mass at
 * full speed; the reset then cycles it back up on its own.
 *
 * <p>The cap yields (allows descent) when the band above the cap is genuinely
 * out of mineable mass in range ({@code bandHasMass == false}) — a starvation
 * escape valve so a too-small {@code maxDepth} degrades gracefully to the old
 * behaviour instead of locking up.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class DescentDepthPolicy {

    private DescentDepthPolicy() {}

    /**
     * @param feetY       the player's current feet Y
     * @param cycleTopY   tracked top of the current mine (max feet-Y seen this cycle)
     * @param maxDepth    layers below the top the miner may dig; {@code <= 0} disables the cap
     * @param bandHasMass whether any mineable block remains above the cap Y within scan range
     * @return {@code true} to refuse descending this tick
     */
    public static boolean capped(int feetY, int cycleTopY, int maxDepth, boolean bandHasMass) {
        if (maxDepth <= 0) return false;               // feature off
        if (feetY > cycleTopY - maxDepth) return false; // still within the allowed band
        return bandHasMass;                             // at/below cap: hold only if work remains
    }
}
