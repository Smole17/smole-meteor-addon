package ru.smole.addon.feature.superminer;

/**
 * Render-frame rotation driver: advances the applied crosshair rotation by real
 * wall-clock time so the motion is smooth at the render frame rate instead of
 * quantized to the 20 Hz tick. The walking turn uses an eased FOLLOW toward a
 * live target supplied per frame — a trapezoidal/S-curve speed profile that
 * ramps the angular speed up at the start (ease-in) and brakes it down as it
 * nears the heading (ease-out) instead of whipping at a constant rate. REST
 * holds the last applied rotation and tracks a (possibly moving) target exactly.
 * Deliberately free of Minecraft classes so it is unit-testable; time is passed
 * in as {@code nowMs} (monotonic milliseconds).
 */
public final class RotationController {

    public enum Mode { FOLLOW, REST }

    public record Aim(float yaw, float pitch) {}

    /** Seconds the angular speed takes to ramp between rest and the cruise
     *  speed. Constant across cruise speeds so a faster {@code rotation-speed}
     *  yields a shorter — but still eased — turn rather than a harder edge. */
    private static final float RAMP_SECONDS = 0.25f;

    private Mode mode = Mode.REST;
    private float curYaw, curPitch;

    // Follow state
    private float followDegPerSec;      // cruise (peak) angular speed
    private float followAccelDegPerSec2; // ramp accel/decel, derived from cruise
    private float curSpeed;             // current angular speed along the turn
    private long lastSampleMs = Long.MIN_VALUE;

    public Mode mode() { return mode; }
    public float curYaw() { return curYaw; }
    public float curPitch() { return curPitch; }

    /** Resolve a follow cruise speed against an optional cap. {@code capDegPerSec
     *  <= 0} leaves the base untouched (old, uncapped turn); otherwise the cruise
     *  is floored to the cap so a walk/return turn never whips faster than it —
     *  the same {@code max-turn-speed} ceiling the mining turn already respects, so
     *  leaving a block to face another target eases instead of snapping. */
    public static float cappedCruise(float baseDegPerSec, double capDegPerSec) {
        if (capDegPerSec <= 0) return baseDegPerSec;
        return (float) Math.min(baseDegPerSec, capDegPerSec);
    }

    /** Snap internal state to the live camera and rest there; cancels any follow. */
    public void sync(float yaw, float pitch) {
        curYaw = yaw;
        curPitch = pitch;
        mode = Mode.REST;
        curSpeed = 0f;
        lastSampleMs = Long.MIN_VALUE;
    }

    /** Switch to eased follow with a cruise speed of degPerSec; the target is
     *  supplied per frame to {@link #sample}. Entering follow from rest resets
     *  the speed ramp so the turn eases in from a standstill. */
    public void follow(float degPerSec) {
        if (mode != Mode.FOLLOW) {
            lastSampleMs = Long.MIN_VALUE;
            curSpeed = 0f;
        }
        mode = Mode.FOLLOW;
        followDegPerSec = degPerSec;
        followAccelDegPerSec2 = degPerSec / RAMP_SECONDS;
    }

    /** Begin (or continue) an eased follow at {@code cruiseDegPerSec}. When not
     *  already following, re-anchor to the live look {@code (fromYaw,fromPitch)}
     *  so the turn eases from where the head actually is — not from a stale
     *  internal anchor left frozen while another driver (e.g. a mining ease) was
     *  moving the head. A follow already in progress keeps its anchor and just
     *  updates the cruise speed. */
    public void followFrom(float cruiseDegPerSec, float fromYaw, float fromPitch) {
        if (mode != Mode.FOLLOW) sync(fromYaw, fromPitch);
        follow(cruiseDegPerSec);
    }

    /** Advance and return the rotation for this instant. */
    public Aim sample(long nowMs, float toYaw, float toPitch) {
        if (mode == Mode.FOLLOW) {
            float dtSec = lastSampleMs == Long.MIN_VALUE ? 0f
                : Math.max(0f, (nowMs - lastSampleMs) / 1000f);
            lastSampleMs = nowMs;

            // Remaining rotation, yaw taken the short way around the seam.
            float remYaw = SweepAimController.wrapDegrees(toYaw - curYaw);
            float remPitch = toPitch - curPitch;
            float remaining = (float) Math.hypot(remYaw, remPitch);
            if (remaining <= 1e-4f || dtSec <= 0f) {
                if (remaining <= 1e-4f) curSpeed = 0f; // arrived → drop speed
                return new Aim(curYaw, curPitch);
            }

            // Trapezoidal speed profile. Ease-in: raise the speed by the accel
            // limit. Ease-out: never exceed the speed from which we can still
            // brake to a dead stop exactly at the target (v = sqrt(2*a*d)).
            float brakeSpeed = (float) Math.sqrt(2.0 * followAccelDegPerSec2 * remaining);
            curSpeed = Math.min(followDegPerSec,
                       Math.min(curSpeed + followAccelDegPerSec2 * dtSec, brakeSpeed));

            float stepMag = Math.min(curSpeed * dtSec, remaining);
            float k = stepMag / remaining; // 1.0 on the frame that lands
            // remYaw is already the wrapped short way round, so ADDING it keeps
            // the yaw continuous. Wrapping the sum instead would emit a ~360
            // degree raw jump across the seam — see SweepAimController#continuousYaw.
            curYaw = curYaw + remYaw * k;
            curPitch = curPitch + remPitch * k;
        } else {
            // REST: hold on the live target, tracking it exactly if it drifts —
            // at the continuous angle facing it, not the target's wrapped value.
            curYaw = SweepAimController.continuousYaw(curYaw, toYaw);
            curPitch = toPitch;
        }
        return new Aim(curYaw, curPitch);
    }
}
