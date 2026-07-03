package ru.smole.addon.feature.superminer;

/**
 * Render-frame rotation driver: advances the applied crosshair rotation by real
 * wall-clock time so the motion is smooth at the render frame rate instead of
 * quantized to the 20 Hz tick. The mining sweep and the walking turn both use a
 * rate-limited FOLLOW toward a live target supplied per frame; REST holds the
 * last applied rotation and tracks a (possibly moving) target exactly.
 * Deliberately free of Minecraft classes so it is unit-testable; time is passed
 * in as {@code nowMs} (monotonic milliseconds).
 */
public final class RotationController {

    public enum Mode { FOLLOW, REST }

    public record Aim(float yaw, float pitch) {}

    private Mode mode = Mode.REST;
    private float curYaw, curPitch;

    // Follow state
    private float followDegPerSec;
    private long lastSampleMs = Long.MIN_VALUE;

    public Mode mode() { return mode; }
    public float curYaw() { return curYaw; }
    public float curPitch() { return curPitch; }

    /** Snap internal state to the live camera and rest there; cancels any follow. */
    public void sync(float yaw, float pitch) {
        curYaw = yaw;
        curPitch = pitch;
        mode = Mode.REST;
        lastSampleMs = Long.MIN_VALUE;
    }

    /** Switch to rate-limited follow at degPerSec; the target is supplied per
     *  frame to {@link #sample}. */
    public void follow(float degPerSec) {
        if (mode != Mode.FOLLOW) lastSampleMs = Long.MIN_VALUE;
        mode = Mode.FOLLOW;
        followDegPerSec = degPerSec;
    }

    /** Advance and return the rotation for this instant. */
    public Aim sample(long nowMs, float toYaw, float toPitch) {
        if (mode == Mode.FOLLOW) {
            float dtSec = lastSampleMs == Long.MIN_VALUE ? 0f
                : Math.max(0f, (nowMs - lastSampleMs) / 1000f);
            lastSampleMs = nowMs;
            float maxStep = followDegPerSec * dtSec;
            curYaw = SweepAimController.stepAngle(curYaw, toYaw, maxStep);
            curPitch = SweepAimController.stepAngle(curPitch, toPitch, maxStep);
        } else {
            // REST: hold on the live target, tracking it exactly if it drifts.
            curYaw = toYaw;
            curPitch = toPitch;
        }
        return new Aim(curYaw, curPitch);
    }
}
