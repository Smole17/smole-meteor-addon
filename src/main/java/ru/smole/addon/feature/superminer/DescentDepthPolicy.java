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
     * @param bandHasMass whether any mineable block remains above {@link #starvationProbeY}
     *                    within scan range — ask it about THAT Y and no other, or the
     *                    valve silently hangs open (see {@link #starvationProbeY})
     * @return {@code true} to refuse descending this tick
     */
    public static boolean capped(int feetY, int cycleTopY, int maxDepth, boolean bandHasMass) {
        if (maxDepth <= 0) return false;               // feature off
        if (feetY > cycleTopY - maxDepth) return false; // still within the allowed band
        return bandHasMass;                             // at/below cap: hold only if work remains
    }

    /**
     * The Y the starvation valve must ask {@code massAbove} about: the band floor
     * ({@code cycleTopY - maxDepth}), except never above the feet.
     *
     * <p><b>The valve has to ask a question the scanner can answer.</b> It used to be
     * handed the band floor unconditionally, and the free-Sweep scan set is BANDED to
     * {@code feet - 3 .. feet + 3} ({@code BlockScanner.BAND_ABOVE}). So the probe only
     * sits inside the scan set while {@code cycleTopY - maxDepth < feetY + 3} — that
     * is, while {@code depth < maxDepth + 3}. Once the miner was that deep, no scanned
     * block could ever exceed the probe, {@code massAbove} was false <em>by
     * construction</em>, the valve read "the band is worked out" and released the cap
     * for good. The cap could only ever engage in a three-layer window, and below it
     * the depth readout ran free: observed 2026-08-03 as {@code depth 5/5 c90%} (the
     * cap binding hard) decaying to {@code depth 8/5 c0%} (the cap never refusing a
     * single tick) with the floor wide open the whole time.
     *
     * <p>Clamping to the feet is not a fudge, it is the same question asked where the
     * miner can see: once the feet are at or below the band floor the miner has already
     * overshot, and everything it can see above itself is work it should be doing
     * instead of digging deeper. At the design point — feet exactly at the cap layer —
     * the two coincide, so the cap's behaviour where it was working is unchanged.
     *
     * <p>The wide-vs-reach-scoped choice is untouched: this is still the scan set's
     * ~14-block question, deliberately, because a cap released on reach-local emptiness
     * would yield every time the miner opened a pocket (see {@code DescentGovernor
     * #massAbove}, and contrast {@code computeDwelling}, which wants the narrow one).
     *
     * @param feetY     the player's current feet Y
     * @param cycleTopY tracked top of the current mine
     * @param maxDepth  layers below the top the miner may dig
     * @return the Y to ask {@code massAbove} about; strictly below {@code feetY + BAND_ABOVE}
     *         for any depth, so the answer always carries information
     */
    public static int starvationProbeY(int feetY, int cycleTopY, int maxDepth) {
        return Math.min(cycleTopY - maxDepth, feetY);
    }

    /**
     * Whether floor blocks (strictly below the feet) may be mined this tick — the
     * single place the three floor permissions are combined.
     *
     * <p>The cap <em>dominates</em>. The original design assumed refusing
     * {@code descendNow} was enough ("the selectors then skip below-feet blocks"),
     * but floor permission is granted independently by {@link DigDownPolicy}, which
     * unlocks the floor whenever no <em>near</em> at-or-above walk target exists —
     * the common case in dense free-Sweep mass. So the cap engaged, the miner kept
     * breaking the block under its own feet, and the depth readout ran away
     * (observed in-game: {@code depth 12/5} and still climbing). Descent is only
     * bounded if the cap outranks both of the permissions below it.
     *
     * <p>{@link LayerDwellPolicy} outranks everything for the same reason, and it is
     * the brake that actually bounds the <em>rate</em>: the cap only says how deep,
     * never how fast, and its own starvation valve is what let the miner fall six
     * layers in a second.
     *
     * <p>{@code walkHold} is the third brake of that kind and is here for the third time
     * the same lesson was learned: refusing {@code descendNow} alone never bounds the floor,
     * because {@code topDownAllows} grants it independently whenever the walk target is past
     * the ~2.7-block near gate — which, for a mass the operator wants walked to, it always
     * is. See {@link DigDownPolicy#walkMassHolds}.
     *
     * @param capped        the depth cap is engaged right now ({@link #capped})
     * @param dwelling      the layer dwell is holding the floor ({@link LayerDwellPolicy#held})
     * @param walkHold      a walkable mass at or above the feet is holding the floor
     *                      ({@link DigDownPolicy#walkMassHolds})
     * @param descendNow    the "layer done → dig down" decision, which normally
     *                      overrides the top-down veto
     * @param topDownAllows {@link DigDownPolicy#allowed} for the current walk target
     */
    public static boolean floorAllowed(boolean capped, boolean dwelling, boolean walkHold,
                                       boolean descendNow, boolean topDownAllows) {
        if (capped || dwelling || walkHold) return false;
        return descendNow || topDownAllows;
    }

    /**
     * The mine top to carry into the next tick — the band follows a miner that ended
     * up underneath it.
     *
     * <p>The top used to only ever rise, which made the cap a one-way ratchet. The
     * failure that exposed it (2026-08-03): at the cap layer the column overhead was
     * already clear, so {@link #capped}'s {@code bandHasMass} escape valve read false
     * and released the floor; the miner dropped six layers in one second; mass then
     * existed above the cap again, so the cap re-engaged and locked the floor for
     * good. With both ascents tombstoned there was no way back to the band, and the
     * miner sat at {@code depth 16/5 c100%} and 0 BPS at a worked-out bottom.
     *
     * <p>So once the feet are a full band's worth <em>below</em> the band, stop
     * pretending the band overhead is still the workspace and adopt the current
     * layer as the new top. The threshold is deliberately {@code 2 * maxDepth} and
     * not "one layer past the cap": re-baselining on a mere overshoot would make any
     * slip the new top, which is the cap doing nothing at all. Between one and
     * {@code maxDepth} layers past the cap the miner is still expected to work the
     * walls where it stands — that is the cap binding correctly, not a strand.
     *
     * @param feetY     the player's current feet Y
     * @param cycleTopY the tracked top of the current mine
     * @param maxDepth  layers below the top the miner may dig; {@code <= 0} disables
     *                  the slide (the top still rises)
     * @return the top to store back
     */
    public static int trackTop(int feetY, int cycleTopY, int maxDepth) {
        if (feetY > cycleTopY) return feetY;                    // walked/teleported up: new top
        if (maxDepth <= 0) return cycleTopY;                    // feature off: never re-base
        if (cycleTopY - feetY > 2 * maxDepth) return feetY;     // stranded under the band
        return cycleTopY;
    }
}
