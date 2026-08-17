package ru.smole.addon.feature.superminer;

/**
 * How much the head may tremble while a break is <em>already paid for</em>.
 *
 * <p>The humaniser adds {@code SWEEP_WOBBLE_DEG + SWEEP_JITTER_DEG} = 3.6 degrees of yaw
 * excursion (and half that in pitch) to the APPLIED head, deliberately leaving the clean
 * driver value in {@code serverYaw}/{@code serverPitch} so the aim arithmetic is untouched.
 * That split is what makes it invisible: {@code off} measures the commanded angle against the
 * live head and never sees the excursion at all, so a log can read {@code off1} on a tick the
 * crosshair is a block away from where the aim asked.
 *
 * <p>On a mine the tool one-shots the excursion is not merely harmless, it is profitable: a
 * grazed neighbour is a broken neighbour. {@link SubCubeAimPolicy#tremorScale} therefore
 * shrinks it only for targets smaller than a block, and a full cube keeps the full 3.6
 * degrees, which is a quarter of the block at reach.
 *
 * <p><b>What changes on a block the tool cannot one-shot is not the target's size — it is the
 * price of leaving it.</b> Vanilla accumulates {@code destroyProgress} only while the
 * crosshair stays on the same block: the tick it lands on a neighbour,
 * {@code continueDestroyBlock} delegates to {@code startDestroyBlock} and the progress is
 * zeroed. So one excursion across a block boundary throws away every tick paid so far, and
 * the wobble's own periods (0.85s yaw, 1.1s pitch) put one or two boundary crossings inside
 * every second the head is parked near an edge.
 *
 * <p>Measured 2026-08-17 over 448 diagnostics windows (~450s, 568 blocks) with the new
 * {@code lost} census: 240 breaks abandoned part-done, 100 blocks' worth of grinding thrown
 * away — 13% of everything paid for. Two readings name the excursion rather than the body or
 * the gate:
 *
 * <ul>
 *   <li><b>Quiet windows.</b> 213 windows with no state flip, no walking tick, no gate firing
 *       and the body on the ground still held 64 of those aborts and 30 blocks of loss. With
 *       the body still, the target latched and {@code off} at 1-7 degrees, nothing but the
 *       humaniser can have moved the crosshair.</li>
 *   <li><b>Point blank is the worst case.</b> Aborts per window run 0.83 below 1.2 blocks
 *       against 0.38 in the 1.2-1.8 band, and BPS 1.04 against 1.60. That is the geometry:
 *       the scanner's aim points sit 0.05 inside a face, so at close range the ray meets the
 *       target near-tangentially and a couple of degrees decides which block it lands in.
 *       Angular block WIDTH is largest there, which is why {@link SubCubeAimPolicy}'s
 *       half-width test sees nothing wrong.</li>
 * </ul>
 *
 * <p>So the rule: <b>while vanilla holds progress on the target, the head stops wandering.</b>
 * Gated on {@link AimCommitPolicy#commits} and on the progress being non-zero, which makes it
 * exactly as narrow as the evidence — a one-shot mine never satisfies either term, and even on
 * a grind face the head humanises normally while travelling and through the whole post-break
 * window ({@link BreakDelayPolicy}), where an excursion costs nothing and is most of what an
 * observer sees. What it removes is the tremor on the ticks it can only destroy work.
 *
 * <p>Not zero, on purpose: a head that is perfectly rigid for the twenty-four ticks a
 * wrong-tier diamond block takes is a stiller head than a hand can hold, which is the tell the
 * humaniser exists to avoid. {@link #HELD_TREMOR_SCALE} keeps a tremor that reads as a hand
 * and cannot reach a block boundary.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class GrindHoldPolicy {

    private GrindHoldPolicy() {}

    /**
     * Fraction of the humaniser's amplitude left while a paid-for break is in flight.
     *
     * <p>0.2 of 3.6 degrees is 0.72 degrees of yaw excursion and 0.36 of pitch. Against the
     * narrowest thing this has to survive — a full cube at the 4.5-block rim of reach, 6.3
     * degrees of half-width — that is a ninth of the margin, and at the point-blank range where
     * the loss actually concentrates it is far less. Still visibly a hand: the jitter's random
     * walk and the wobble's two periods are intact, only smaller.
     */
    public static final float HELD_TREMOR_SCALE = 0.2f;

    /**
     * The tremor multiplier for this tick.
     *
     * @param baseScale       what {@link SubCubeAimPolicy#tremorScale} says the target's size
     *                        allows — never widened here, only narrowed
     * @param commits         {@link AimCommitPolicy#commits}: this target needs the crosshair
     *                        to STAY, either for its size or for its break time
     * @param destroyProgress vanilla's accumulated progress ON THIS BLOCK, in [0, 1); zero
     *                        when the break has not started or belongs to another block
     */
    public static float tremorScale(float baseScale, boolean commits, float destroyProgress) {
        if (!commits || destroyProgress <= 0f) return baseScale;
        return Math.min(baseScale, HELD_TREMOR_SCALE);
    }
}
