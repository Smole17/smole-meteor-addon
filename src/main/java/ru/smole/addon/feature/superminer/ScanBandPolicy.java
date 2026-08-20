package ru.smole.addon.feature.superminer;

/**
 * How far above the feet the throttled scan reaches.
 *
 * <h2>The incoherence this closes</h2>
 *
 * <p>Two settings answered overlapping questions without knowing about each other.
 * {@code scan-height} bounds what the module can SEE upward; {@code max-descent-depth} bounds
 * how far below its own band the body is allowed to get. When the second is larger than the
 * first, the module may legally stand somewhere it cannot see its way out of: at
 * {@code max-descent-depth} 16 with {@code scan-height} 8 the body sits sixteen blocks under
 * the tracked cycle top and the scan stops eight blocks up, so the mass it descended through —
 * the entire reason the band exists — is outside the pool.
 *
 * <p>Measured 2026-08-20: the body mined from depth 1 to 16 in 49 seconds at 14.98 BPS, reached
 * the cap, and then read {@code depth 16/16 c100%} with {@code asc m0/0/0} for the next 265
 * seconds at 0.02 BPS. Nothing above, nothing at the feet, nothing below — from a position it
 * had just mined its way down through.
 *
 * <p><b>Stated honestly: this is reasoned, not measured.</b> The dead run had {@code scan 534}
 * — the pool was not empty, so a blind band was not proved to be what starved it, and
 * {@link WalkFutilityPolicy} is the fix that answers the measurement. This closes the design
 * hole beside it: a module must not be permitted to descend further than it can look back up.
 *
 * <h2>What it costs</h2>
 *
 * <p>The scan is throttled and vertically banded, so this widens the band rather than the ring:
 * at the defaults it goes from {@code 8 + BAND_BELOW} layers to {@code 16 + BAND_BELOW}, about
 * 1.7x the cells per rescan. Paid only when the depth cap permits more descent than the sight
 * setting covers, and readable in the {@code scan} token, which reports the live pool size.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class ScanBandPolicy {

    private ScanBandPolicy() {}

    /**
     * Blocks above the feet the scan should cover.
     *
     * @param scanHeight       the {@code scan-height} setting — what the operator asked to see
     * @param probeFloor       the creep's own probe height; the band may never end below what
     *                         the BODY can step into, or the two would drift the way they once did
     * @param maxDescentDepth  the {@code max-descent-depth} band; zero or less disables the cap,
     *                         and with no permitted descent there is nothing to cover
     */
    public static int above(int scanHeight, int probeFloor, int maxDescentDepth) {
        int band = Math.max(probeFloor, scanHeight);
        if (maxDescentDepth <= 0) return band;
        return Math.max(band, maxDescentDepth);
    }
}
