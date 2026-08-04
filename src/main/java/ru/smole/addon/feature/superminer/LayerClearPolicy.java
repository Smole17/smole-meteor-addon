package ru.smole.addon.feature.superminer;

/**
 * How much of a mining band has to be gone before the miner may drop to the next
 * one, and the two events that hand a written-off mine back.
 *
 * <p>A band used to advance only when every in-list block of it was gone anywhere
 * in the box. That makes the endgame of every band the slowest and least human
 * part of a session: trekking the mine to pick off scattered leftovers one at a
 * time, at a fraction of the ~20 BPS a solid face gives. Mining a layer perfectly
 * is not the goal and never was — throughput that looks like a player is, and
 * grazing the band below on the way down is fine.
 *
 * <p><b>What the percentage is measured against.</b> In area mode
 * {@code BlockScanner.collect} applies no distance, reach or line-of-sight filter,
 * so the scan set is a census of every mineable, in-list block of the current band
 * across the whole box, and its size does not depend on where the player stands.
 * {@code baseline} is that size when the band became current; {@code remaining} is
 * that size now. Mined cells over band volume was the obvious alternative and is
 * wrong: blocks outside the list, and air that was there before the session
 * started, would inflate the reading with no work done.
 *
 * <p>{@link #trackBaseline} only ever grows, which is what makes
 * {@link #regenerated} possible — so callers must ask {@code regenerated} BEFORE
 * tracking, or the growth is absorbed and the signal is lost.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class LayerClearPolicy {

    /** No census has been taken for the current band yet. */
    public static final int UNSET = -1;

    private LayerClearPolicy() {}

    /**
     * The band's census to measure progress against: the first reading seen, and
     * from then on the largest. It never shrinks on its own — a band being mined
     * out must not quietly redefine "full" as it goes, or nothing would ever read
     * as cleared.
     */
    public static int trackBaseline(int baseline, int remaining) {
        if (baseline == UNSET) return remaining;
        return Math.max(baseline, remaining);
    }

    /** Whether the band now holds more than its baseline — the mine came back. */
    public static boolean regenerated(int baseline, int remaining) {
        return baseline != UNSET && remaining > baseline;
    }

    /**
     * Whether enough of the band is gone to allow dropping to the next one.
     *
     * <p>No special case is needed at either end: at 100 the inequality holds only
     * when nothing is left (the old mine-it-clean behaviour), and at 0 it holds
     * from the first measurement of a non-empty band.
     *
     * <p>The arithmetic is done in {@code long} deliberately — see the overflow
     * test.
     */
    public static boolean cleared(int baseline, int remaining, int percentRequired) {
        if (baseline <= 0) return false;
        long mined = (long) baseline - remaining;
        return mined * 100L >= (long) percentRequired * baseline;
    }

    /**
     * Consecutive ticks the band has been both cleared and starved (nothing
     * workable within reach). The threshold PERMITS the drop; running out of work
     * nearby TRIGGERS it, so the miner finishes the face around it and falls
     * instead of trekking off after the leftovers.
     */
    public static int settle(int ticks, boolean cleared, boolean workableInReach) {
        return cleared && !workableInReach ? ticks + 1 : 0;
    }

    /**
     * How long a band left for a POSITIONAL reason ({@link BandExit#writesOff()}
     * false) stays out of the picker. Five seconds, the same window the pre-2026-08-04
     * {@code layerRestartCooldown} used, and for the same reason: the band still holds
     * mass and still sits nearest, so without a hold the picker takes it straight back
     * and starves in the same corner. Long enough to be somewhere else by the time it
     * is offered again, short enough that the mass is not written off.
     */
    public static final int RELOCATE_COOLDOWN_TICKS = 100;

    /** One tick of a band's relocation cooldown, clamped at zero. */
    public static int coolDown(int ticks) {
        return Math.max(0, ticks - 1);
    }

    /**
     * Whether the band picker may take this band right now.
     *
     * <p>The two bars are deliberately different in kind: a write-off is permanent
     * and outranks the clock, a cooldown only defers. Reading them through one
     * predicate is what keeps the picker from growing a second, subtly different
     * copy of the rule — which is how the write-off came to cover cases it was never
     * meant to.
     */
    public static boolean pickable(boolean writtenOff, int cooldownTicks) {
        return !writtenOff && cooldownTicks <= 0;
    }

    /**
     * Whether the player is above the band it was working by more than the given
     * tolerance — the signature of the mine's reset teleport, and the one event
     * that makes written-off bands worth mining again. A FALL is not a lift, so
     * descending through the mine never hands anything back.
     */
    public static boolean liftedOffBand(int playerY, int bandMaxY, int tolerance) {
        return playerY > bandMaxY + tolerance;
    }
}
