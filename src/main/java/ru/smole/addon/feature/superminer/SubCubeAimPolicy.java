package ru.smole.addon.feature.superminer;

/**
 * How close is close enough, and how much may the head tremble, when the target
 * is <em>smaller than a block</em> — a skull, a slab, a flower pot, a turtle egg.
 *
 * <p>The sweep is a glide-and-cross machine: it flies the crosshair from endpoint
 * to endpoint and vanilla breaks whatever it crosses. Every angular constant in
 * it is written in absolute degrees, and every one of them was sized — correctly,
 * but silently — for a target one block across. A block that is not one block
 * across falls through all three at once:
 *
 * <ul>
 *   <li><b>Arrival.</b> {@code SWEEP_ENDPOINT_REACHED_DEG} is 8 degrees, and
 *       reaching it drops the endpoint latch so a fresh pass is picked. A full
 *       cube subtends {@code atan(0.5/d)} — 9.5 degrees of half-width at three
 *       blocks — so "within 8 degrees" genuinely means "the crosshair is on it".
 *       A skull's outline is 0.5 blocks across, so its half-width is
 *       {@code atan(0.25/d)}: 4.8 degrees at three blocks, 3.6 at four. The sweep
 *       therefore declares arrival, releases the latch and glides away
 *       <em>while the crosshair is still off the block</em> — it never once
 *       lands on it, which is exactly the reported "не умеет наводиться".</li>
 *   <li><b>Tremor.</b> The humaniser adds {@code SWEEP_WOBBLE_DEG + SWEEP_JITTER_DEG}
 *       = 3.6 degrees of yaw excursion to the applied head. Against a full cube's
 *       half-width that is a quarter of the block and harmless. Against a skull at
 *       four blocks (3.58 degrees of half-width) it is the whole block: the wobble
 *       alone walks the crosshair off a target the aim is parked dead-centre on.</li>
 *   <li><b>Dwell.</b> Both of the above assume the block breaks the tick the
 *       crosshair touches it. Small blocks are decoration, not ore — a player head
 *       is hardness 1.0 with no preferred tool — so they need a run of consecutive
 *       ticks the glide-and-cross model never gives them.</li>
 * </ul>
 *
 * <p>The fix is one idea applied three times: <b>state the constants relative to
 * the target's own angular size instead of assuming a full cube.</b> Nothing here
 * changes what happens to a full cube — {@link #subCube} gates every rule, and it
 * is false for anything a full block across, so the tuned lawnmower is untouched.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class SubCubeAimPolicy {

    private SubCubeAimPolicy() {}

    /** Half-extent, in blocks, of the cube every absolute sweep constant was sized for. */
    public static final double FULL_CUBE_HALF = 0.5;

    /**
     * Fraction of the target's own half-width the crosshair may still be off and
     * count as arrived. Below 1 on purpose: arrival must mean the crosshair is
     * comfortably INSIDE the outline, not grazing its rim, because the tremor
     * below is still free to move it by half the remaining margin.
     */
    public static final double ARRIVAL_FRACTION = 0.6;

    /**
     * Fraction of the half-width the humaniser's total excursion may occupy. At
     * one half the crosshair cannot leave the outline at the extreme of the
     * wobble even from a dead-centre aim, which is the whole requirement.
     */
    public static final double TREMOR_FRACTION = 0.5;

    /**
     * Floor on the arrival tolerance, in degrees. The glide converges exactly on
     * its endpoint so an arbitrarily tight tolerance is reachable in principle,
     * but a tolerance below the head's own per-frame resolution would be decided
     * by rounding rather than by aim.
     */
    public static final double MIN_ARRIVAL_DEG = 1.0;

    /**
     * Whether this target is smaller than the full cube the sweep assumes.
     *
     * @param halfExtent smallest half-extent of the block's outline bounding box,
     *                   in blocks — 0.5 for any full cube
     */
    public static boolean subCube(double halfExtent) {
        return halfExtent < FULL_CUBE_HALF - 1e-6;
    }

    /**
     * Half-width the target subtends at the eye, in degrees: how far off centre the
     * crosshair may sit and still be on the block.
     *
     * @param halfExtent half-extent of the outline, in blocks
     * @param dist       eye-to-target distance, in blocks
     */
    public static double halfAngleDeg(double halfExtent, double dist) {
        if (dist <= 0.0) return 90.0;
        return Math.toDegrees(Math.atan2(halfExtent, dist));
    }

    /**
     * Arrival tolerance for this target.
     *
     * <p>Returns {@code fullCubeDeg} unchanged for a full cube — the lawnmower's
     * tuning is not up for renegotiation here — and the target's own scaled
     * half-width for anything smaller.
     *
     * <p><b>A full cube at the rim of reach IS angularly a skull, and clamping it here was
     * tried and REVERTED (2026-08-07). Read this before trying it again.</b> The geometry
     * is not in dispute: angular size is {@code atan(halfExtent/dist)}, distance shrinks it
     * exactly as a small outline does, and a full cube subtends only 6.34 degrees at the
     * 4.5-block reach — narrower than the 8-degree tolerance testing it, so past
     * {@code 0.5/tan(8 deg) = 3.56} blocks arrival fires while the crosshair is provably
     * off the block. The measurement agreed: holding candidate density fixed, {@code xtgt}
     * rises about sevenfold as the mean break distance crosses out of the 2.8-3.4 band,
     * across two mines and two builds.
     *
     * <p>Clamping the tolerance to the block's own half-width made it <em>worse</em>.
     * Measured over 1267 windows on one mine and one config, in the far band it moved
     * {@code off} 17.5 -> 18.0 degrees, glide ticks 11.8 -> 12.4 per window, {@code xtgt}
     * 3.87 -> 4.12/s and BPS 14.98 -> 13.91.
     *
     * <p>The reason is what arrival <em>does</em>: it decides a pass is spent. Tightening it
     * makes the sweep <b>commit harder to the far endpoint</b> — hold the pass longer, glide
     * further, cross more emptiness — which is the opposite of what a target the crosshair
     * cannot hold on needs. <b>The right response to "this endpoint is angularly too small
     * to hit" is not to try harder to arrive at it; it is not to pick it.</b> That fix
     * belongs in endpoint SELECTION, not in the arrival test.
     */
    public static float arrivalDeg(float fullCubeDeg, double halfExtent, double dist) {
        if (!subCube(halfExtent)) return fullCubeDeg;
        double scaled = Math.max(MIN_ARRIVAL_DEG, halfAngleDeg(halfExtent, dist) * ARRIVAL_FRACTION);
        return (float) Math.min(fullCubeDeg, scaled);
    }

    /**
     * Multiplier on the humaniser's wobble/jitter amplitude for this target.
     *
     * <p>1.0 for a full cube (and for a small target close enough that the full
     * excursion already fits inside it), shrinking as the target's angular size
     * falls below what the tremor spans.
     *
     * <p>Extending this to full cubes by their ANGULAR size — the crossover is
     * {@code 0.5/tan(7.2 deg) = 3.96} blocks, inside the 4.5 reach — was landed together
     * with the {@link #arrivalDeg} clamp on 2026-08-07 and reverted with it. On its own
     * merits it is untested: the two changed at once, the pair measured worse, and neither
     * half could be attributed. If it is worth retrying, land it ALONE and measure it
     * alone — its prediction is a fall in far-band {@code xtgt} with {@code off} and glide
     * ticks unchanged, which is exactly what distinguishes it from the arrival clamp.
     *
     * @param excursionDeg the humaniser's total one-sided yaw excursion at full
     *                     amplitude, in degrees
     */
    public static float tremorScale(double halfExtent, double dist, double excursionDeg) {
        if (!subCube(halfExtent) || excursionDeg <= 0.0) return 1f;
        double allowed = halfAngleDeg(halfExtent, dist) * TREMOR_FRACTION;
        return (float) Math.min(1.0, allowed / excursionDeg);
    }
}
