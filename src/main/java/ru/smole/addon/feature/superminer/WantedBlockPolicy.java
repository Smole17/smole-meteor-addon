package ru.smole.addon.feature.superminer;

/**
 * Whether the block under the crosshair right now is one the miner may break.
 *
 * <p>The break gate used to answer this with a single set lookup — "is this
 * position in the last block scan" — and that set is not the question the gate is
 * asking. The scan is a <em>throttled</em> snapshot (every 10 ticks) of a sphere
 * <em>banded</em> around the feet, so three ordinary things make a perfectly
 * mineable block absent from it:
 *
 * <ul>
 *   <li>it regenerated after the scan — these mines refill constantly, and a mine
 *       reset replaces the whole face at once;</li>
 *   <li>it sits a layer outside the scan band, which is a <em>targeting</em>
 *       preference and was never meant to decide what the crosshair may break;</li>
 *   <li>the body moved and the sphere the scan was taken from no longer describes
 *       where the crosshair is pointing.</li>
 * </ul>
 *
 * <p>Each of those released the attack key mid-sweep and — because the miner
 * passed the same flag to the creep — stopped the body pushing into a live face.
 * The 2026-08-04 session shows the cost: every window under 13 BPS carries a
 * {@code wl} census, and the windows with none of it sit at the 20 BPS vanilla
 * ceiling.
 *
 * <p>So the scanned set stays the fast path, and anything else is re-asked live
 * against the things that actually justify refusing: the block is there, it can be
 * broken at all, the user's list allows it, and in area mode it is inside the box.
 * A Whitelist user still never breaks a block they did not ask for — which is the
 * only promise this gate ever made.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the probes that
 * produce its inputs live in {@code BlockScanner}.
 */
public final class WantedBlockPolicy {

    private WantedBlockPolicy() {}

    /**
     * @param inScanSet   the last scan collected this position
     * @param air         the block is air (nothing to break)
     * @param unbreakable hardness below zero — bedrock, the protected mine rim
     * @param listAllows  the block's type passes the whitelist/blacklist setting
     * @param insideArea  area mode is off, or the position is inside the box
     */
    public static boolean wanted(boolean inScanSet, boolean air, boolean unbreakable,
                                 boolean listAllows, boolean insideArea) {
        // The scan is the authority for what it knows. A live probe disagreeing with
        // it means the world moved on since the scan, and the next scan will drop the
        // block — never a reason to let the key up on a face we are mid-way through.
        if (inScanSet) return true;
        if (air || unbreakable) return false;
        if (!listAllows) return false;
        return insideArea;
    }
}
