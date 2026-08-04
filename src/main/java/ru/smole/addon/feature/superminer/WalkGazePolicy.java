package ru.smole.addon.feature.superminer;

/**
 * When the head is allowed to re-aim while the miner is <em>walking</em> to a
 * destination.
 *
 * <p>Without this rule the walking head is a servo that is never released. The
 * walk heading and pitch are recomputed every tick and re-applied every render
 * frame, and the follow controller brakes to a dead stop exactly on target and
 * then tracks it with zero error — so the crosshair is welded to the destination
 * for the entire approach. No hand on a mouse produces that.
 *
 * <p>The jump makes it unmistakable. The walk pitch aims at the destination's
 * upper face measured from the <em>live</em> eye height, and a hop raises the eye
 * by about 1.25 blocks against a horizontal distance that is padded to at least
 * four — so the head pitches down by up to ~17&deg; on the way up and back up by
 * the same amount on the way down. That is an exact counter-rotation to the body:
 * the view stays nailed to one point through the whole arc instead of rising and
 * falling with the player. It is the reported defect, it is physically impossible
 * for a human, and it is trivially separable from real input by anything sampling
 * rotation at 20&nbsp;Hz.
 *
 * <p>A real player turns toward the block, aims once, runs, and only aims again
 * when they can actually mine it. So the gaze is a <b>hold</b>, not a track: aim
 * once, keep the heading, and re-aim only when the bearing has genuinely drifted
 * (the destination is no longer where the head is pointing) or when the target has
 * come inside mining range, where precision finally buys something because a break
 * is about to matter. For the same reason the eye height that produced the pitch is
 * latched by the caller at aim time — vertical body motion should <em>move</em> the
 * view, not be compensated away.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the caller in
 * {@code SuperMiner} owns the held heading and the latched eye height.
 */
public final class WalkGazePolicy {

    private WalkGazePolicy() {}

    /**
     * How far the bearing to the destination may drift from the held heading before
     * the head bothers to correct. Roughly the width of a block at ten paces
     * (atan(1/10) is ~5.7&deg;, and a block subtends about twice that once the walk
     * line is off-centre), so the destination stays comfortably inside the
     * crosshair's neighbourhood while the head sits still — yet a real course
     * change, which swings the bearing far further, still gets an honest turn.
     */
    public static final float DRIFT_DEG = 12f;

    /**
     * Pitch drifts more slowly than yaw while walking, so it gets a wider band. Yaw
     * bearing swings hard as the player passes beside the destination, but the pitch
     * to a block a few metres out changes only a few degrees per second of approach;
     * a tighter band here would be tripped by the jump arc itself, which is the very
     * motion this policy exists to stop correcting for.
     */
    public static final float PITCH_DRIFT_DEG = 15f;

    /**
     * Whether the walking head should re-aim at the destination this tick.
     *
     * <p>Both drift bands are <em>exclusive</em>: drift of exactly
     * {@link #DRIFT_DEG} (or {@link #PITCH_DRIFT_DEG}) still holds. The mining-range
     * boundary is <em>inclusive</em>: arriving exactly at range re-aims.
     *
     * @param holding      whether a heading is currently held (false on the first tick of an approach)
     * @param heldYaw      the held heading
     * @param heldPitch    the held pitch
     * @param desiredYaw   the live bearing to the destination
     * @param desiredPitch the live pitch to the destination
     * @param distToTarget horizontal blocks to the destination
     * @param miningRange  the mining range setting: inside it a break is imminent, so aim precisely
     */
    public static boolean shouldReAim(boolean holding, float heldYaw, float heldPitch,
                                      float desiredYaw, float desiredPitch,
                                      double distToTarget, double miningRange) {
        // Nothing held yet — the first tick of an approach is the aim.
        if (!holding) return true;

        // A corrupt hold must never stick: it would freeze the head at a garbage
        // angle for the whole walk, since every drift test against NaN is false.
        if (!Float.isFinite(heldYaw) || !Float.isFinite(heldPitch)) return true;

        // Arrived. A break is imminent, so re-acquire precisely, every tick.
        if (distToTarget <= miningRange) return true;

        // The short way round the seam: 179 -> -179 is 2 degrees of drift, not 358.
        if (Math.abs(wrapDegrees(desiredYaw - heldYaw)) > DRIFT_DEG) return true;

        // Pitch is clamped to +/-90, so it has no seam to wrap.
        if (Math.abs(desiredPitch - heldPitch) > PITCH_DRIFT_DEG) return true;

        // Hold: let the head sit where the player put it.
        return false;
    }

    /** Same wrap as {@code SweepAimController}: the signed short way round, in [-180, 180). */
    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
