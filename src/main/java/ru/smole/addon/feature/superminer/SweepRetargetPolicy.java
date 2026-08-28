package ru.smole.addon.feature.superminer;

/**
 * The velocity shape of a sweep RETARGET — the head leaving one block for another that is
 * nowhere near it.
 *
 * <p>Sweep drives the head at a constant {@code sweep-speed} and that is right for what the
 * mode was built for: a dense face, where one target to the next is a couple of degrees and
 * the constant rate never shows. It is wrong for the other half of the job. The 2026-08-23
 * session mined a scattered surface field — {@code scan 0..10}, {@code cand~0.3-3.8} — and
 * every new target was a JUMP: {@code aim off109}, {@code off116}, {@code off125}. Those
 * strokes went out at the configured 900 deg/s (320 above the 50-degree stroke cap) from a
 * standing start, because nothing downstream shapes them:
 * {@link RotationSlew} runs at tau 40 ms with an acceleration ceiling of
 * {@code headSpeedCeiling()/0.06} — about 22 500 deg/s squared, which is 0 to 900 in three
 * milliseconds. The census read it plainly: up to 14 of 21 ticks a second over 15 deg/tick
 * ({@code hd 1/5/14}), 174 deg/s mean over the run, 65 degrees of head travel per block.
 *
 * <p>So a retarget gets a bell instead of a step. Speed rises from near nothing, peaks at the
 * cruise the caller was going to use anyway, and falls back to near nothing as the head
 * arrives — the shape a hand on a mouse makes. The peak is CAPPED at the cruise rather than
 * scaled to preserve the old duration, so the stroke never moves faster than the setting
 * allows; it costs {@link #PEAK_FACTOR} times the flat-out time to deliver the same angle.
 *
 * <p>The threshold is what keeps the throughput: below {@link #MIN_STROKE_DEG} this is the
 * sweep working across a face and the constant rate stands.
 *
 * <p>Pure; no Minecraft types.
 */
public final class SweepRetargetPolicy {

    private SweepRetargetPolicy() {}

    /**
     * At or above this a stroke is a retarget and gets the bell.
     *
     * <p>Sat deliberately below the 50-degree {@code SWEEP_MAX_STROKE_DEG} that decides
     * whether the constant rate is capped to {@code max-turn-speed}: everything that gate
     * calls large is eased, plus the 35-50 band it used to let out at the full sweep speed.
     * The caller hands the stroke the CAPPED cruise either way, so that band is no longer
     * the fastest thing the head does.
     */
    public static final float MIN_STROKE_DEG = 35f;

    /**
     * What a peak-limited half-sine costs in time against a constant-rate stroke.
     *
     * <p>A bell of peak {@code v} delivers {@code 2/pi} of the distance {@code v} flat out
     * would over the same window, so covering the same angle takes {@code pi/2} as long.
     */
    public static final double PEAK_FACTOR = Math.PI / 2.0;

    /** No stroke is quicker than this; a hand on a mouse cannot beat it either. */
    public static final long MIN_DURATION_MS = 90L;

    /**
     * Nor slower than this. A stroke long enough to hit the ceiling is one the head should
     * finish and get on with — past here the fallback constant rate takes over and closes
     * whatever is left, which is the old behaviour and no worse than it was.
     */
    public static final long MAX_DURATION_MS = 900L;

    /**
     * The floor under the bell, as a fraction of the cruise.
     *
     * <p>A bell that is exactly zero at its ends never leaves the origin: the first frame
     * moves nothing, so the second frame is still at t=0 and so is the third. The floor is
     * what makes the stroke start at all. It also costs the profile about 0.2% of extra
     * travel, which lands the head ON the block rather than a hair short of it.
     */
    public static final float MIN_SHAPE = 0.06f;

    /**
     * How far either side of nominal a stroke's duration is rolled.
     *
     * <p>The module's cover is that it does not repeat itself. Two identical geometries
     * taking two identical times is a signature; +-18% is enough spread that the same turn
     * never reads the same twice and small enough that the motion stays deliberate.
     */
    public static final double VARIATION = 0.18;

    public static boolean retargets(double strokeDeg) {
        return strokeDeg >= MIN_STROKE_DEG;
    }

    /**
     * How long the bell for {@code strokeDeg} runs, given the cruise speed it may peak at.
     *
     * @param variation caller's roll in [-{@link #VARIATION}, +{@link #VARIATION}]; 0 is the
     *                  nominal duration.
     */
    public static long durationMs(double strokeDeg, double cruiseDegPerSec, double variation) {
        return durationMs(strokeDeg, cruiseDegPerSec, variation, 0f);
    }

    /**
     * As above, for a stroke opening at {@code entryPhase} instead of from rest.
     *
     * <p>The bell that remains from {@code entryPhase} to its end has its own mean speed, and
     * the duration is whatever makes that mean deliver {@code strokeDeg}. Entering at the
     * peak costs exactly what a whole bell costs — a half-sine has the same mean over its
     * second half as over all of itself — and entering part way up costs less, because the
     * climb is already paid for.
     */
    public static long durationMs(double strokeDeg, double cruiseDegPerSec, double variation,
                                  float entryPhase) {
        if (!(strokeDeg > 0) || !(cruiseDegPerSec > 0)) return MIN_DURATION_MS;
        float t0 = Math.clamp(entryPhase, 0f, 0.5f);
        double meanShape = (Math.cos(Math.PI * t0) + 1.0) / (Math.PI * (1.0 - t0));
        if (!(meanShape > 0)) return MIN_DURATION_MS;
        double ms = strokeDeg / (cruiseDegPerSec * meanShape) * 1000.0 * (1.0 + variation);
        if (!Double.isFinite(ms)) return MIN_DURATION_MS;
        return Math.clamp(Math.round(ms), MIN_DURATION_MS, MAX_DURATION_MS);
    }

    /**
     * The phase a stroke should OPEN at so the head carries the speed it already has.
     *
     * <p>The sweep's aim can change while a stroke is in flight — the crosshair crosses the
     * target and vanilla takes it, or the pass excludes it. Opening the new bell at zero
     * would drop a head running at the peak to the {@link #MIN_SHAPE} floor in one frame,
     * which is the same discontinuity this policy exists to remove, only pointed the other
     * way. Mirroring onto the RISING half matters: re-entering past the peak would have the
     * new stroke decelerating from its first frame and never reaching the block.
     */
    public static float carryPhase(float livePhase) {
        float shape = (float) Math.sin(Math.PI * Math.clamp(livePhase, 0f, 1f));
        return (float) (Math.asin(Math.clamp(shape, 0f, 1f)) / Math.PI);
    }

    /**
     * Map a stroke's own elapsed fraction onto the phase of the bell it is riding.
     */
    public static float phaseAt(float elapsedFraction, float entryPhase) {
        float t0 = Math.clamp(entryPhase, 0f, 0.5f);
        return t0 + (1f - t0) * Math.clamp(elapsedFraction, 0f, 1f);
    }

    /**
     * The head's speed at {@code elapsedFraction} through its stroke.
     *
     * <p>Clamped outside [0,1] rather than zeroed: a frame that lands past the end still
     * wants the ease-out speed, and the caller retires the stroke on its own clock.
     */
    public static float speedDegPerSec(float elapsedFraction, double cruiseDegPerSec) {
        float t = Math.clamp(elapsedFraction, 0f, 1f);
        float shape = (float) Math.sin(Math.PI * t);
        return (float) (cruiseDegPerSec * Math.max(MIN_SHAPE, shape));
    }
}
