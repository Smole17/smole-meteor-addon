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

    // Turn ramp: ease the FOLLOW velocity from ~0 up to full over rampFrames
    // render frames after a new turn is scheduled, so a block-to-block switch
    // does not snap. rampFrames == 0 disables it; rampFrame counts consumed frames.
    private int rampFrames = 0;
    private int rampFrame = 0;

    public Mode mode() { return mode; }
    public float curYaw() { return curYaw; }
    public float curPitch() { return curPitch; }

    /** Snap internal state to the live camera and rest there; cancels any follow. */
    public void sync(float yaw, float pitch) {
        curYaw = yaw;
        curPitch = pitch;
        mode = Mode.REST;
        lastSampleMs = Long.MIN_VALUE;
        rampFrames = 0;
        rampFrame = 0;
    }

    /** Switch to rate-limited follow at degPerSec; the target is supplied per
     *  frame to {@link #sample}. */
    public void follow(float degPerSec) {
        if (mode != Mode.FOLLOW) lastSampleMs = Long.MIN_VALUE;
        mode = Mode.FOLLOW;
        followDegPerSec = degPerSec;
    }

    /** Ease the next turn's velocity up to full over {@code frames} render
     *  frames (smoothstep). {@code frames <= 0} turns easing off. Call when the
     *  sweep commits to a new target block. Not touched by {@link #follow}, so a
     *  ramp survives the per-tick follow() re-arm until it completes or sync(). */
    public void rampTurn(int frames) {
        rampFrames = Math.max(0, frames);
        rampFrame = 0;
    }

    /** Advance and return the rotation for this instant. */
    public Aim sample(long nowMs, float toYaw, float toPitch) {
        if (mode == Mode.FOLLOW) {
            float dtSec = lastSampleMs == Long.MIN_VALUE ? 0f
                : Math.max(0f, (nowMs - lastSampleMs) / 1000f);
            lastSampleMs = nowMs;
            float scale = 1f;
            if (rampFrames > 0 && rampFrame < rampFrames) {
                rampFrame++;
                float p = (float) rampFrame / rampFrames;   // (0, 1]
                scale = p * p * (3f - 2f * p);              // smoothstep ease-in-out
            }
            float maxStep = followDegPerSec * dtSec * scale;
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
