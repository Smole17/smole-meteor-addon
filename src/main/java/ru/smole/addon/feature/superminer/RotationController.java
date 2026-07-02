package ru.smole.addon.feature.superminer;

import java.util.Random;

/**
 * Render-frame rotation driver: advances the applied crosshair rotation by real
 * wall-clock time so the motion is smooth at the render frame rate instead of
 * quantized to the 20 Hz tick. Ported from MightyMiner's RotationHandler — each
 * retarget schedules a fixed-duration eased cubic-bezier GLIDE that lands
 * exactly on the (possibly moving) target; walking uses a rate-limited FOLLOW
 * toward a live heading. Deliberately free of Minecraft classes so it is
 * unit-testable; time is passed in as {@code nowMs} (monotonic milliseconds).
 */
public final class RotationController {

    public enum Mode { GLIDE, FOLLOW, REST }

    public record Aim(float yaw, float pitch) {}

    /** Progress of the current glide at the last {@link #sample} call; drives
     *  the caller's jitter bell. {@code remaining} is the schedule-progress
     *  estimate {@code (1-eased)·initialDistance} in degrees, not the live
     *  instantaneous distance to a drifting target. */
    public record Progress(float t, float eased, float remaining) {}

    /** MightyMiner's rotation eases (ease-out-circ excluded: its infinite
     *  initial slope reads as a snap). */
    private enum Ease {
        OUT_SINE { float apply(float t) { return (float) Math.sin(t * Math.PI / 2.0); } },
        IN_OUT_SINE { float apply(float t) { return (float) (-(Math.cos(t * Math.PI) - 1.0) / 2.0); } },
        OUT_QUAD { float apply(float t) { return 1f - (1f - t) * (1f - t); } },
        OUT_CUBIC { float apply(float t) { return 1f - (1f - t) * (1f - t) * (1f - t); } };

        abstract float apply(float t);

        private static final Ease[] VALUES = values();
    }

    /** A glide within this angular distance of its target rests (jitter dies,
     *  break progress accumulates). */
    private static final float DEAD_ZONE_DEG = 2.5f;
    /** A retarget whose endpoint moved less than this does not restart a live
     *  glide — avoids per-tick re-anchor stutter when the target barely moves. */
    private static final float RETARGET_EPSILON_DEG = 1.0f;

    private final Random random;

    private Mode mode = Mode.REST;
    private float curYaw, curPitch;

    // Glide state
    private float glideStartYaw, glideStartPitch;
    private float glideInitialDist;
    private float endYaw, endPitch;
    private long glideStartMs;
    private long glideDurationMs;
    private float prevDYaw;
    private float curveSign = 1f;
    private Ease ease = Ease.OUT_SINE;
    private Progress progress = new Progress(0f, 0f, 0f);

    // Follow state
    private float followDegPerSec;
    private long lastSampleMs = Long.MIN_VALUE;

    public RotationController(Random random) {
        this.random = random;
    }

    public Mode mode() { return mode; }
    public float curYaw() { return curYaw; }
    public float curPitch() { return curPitch; }
    public Progress progress() { return progress; }

    /** Snap internal state to the live camera; cancels any glide/follow. */
    public void sync(float yaw, float pitch) {
        curYaw = yaw;
        curPitch = pitch;
        mode = Mode.REST;
        lastSampleMs = Long.MIN_VALUE;
    }

    /** Start a timed mining glide from the current rotation to (toYaw,toPitch)
     *  over durationMs. A sub-epsilon change to an in-flight glide is ignored. */
    public void glideTo(float toYaw, float toPitch, long durationMs, long nowMs) {
        if (mode == Mode.GLIDE
            && SweepAimController.angularDistance(endYaw, endPitch, toYaw, toPitch) < RETARGET_EPSILON_DEG) {
            return;
        }
        glideStartYaw = curYaw;
        glideStartPitch = curPitch;
        glideInitialDist = SweepAimController.angularDistance(curYaw, curPitch, toYaw, toPitch);
        glideStartMs = nowMs;
        glideDurationMs = Math.max(1L, durationMs);
        prevDYaw = SweepAimController.wrapDegrees(toYaw - curYaw);
        curveSign = random.nextBoolean() ? 1f : -1f;
        ease = Ease.VALUES[random.nextInt(Ease.VALUES.length)];
        endYaw = toYaw;
        endPitch = toPitch;
        mode = Mode.GLIDE;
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
        if (mode == Mode.FOLLOW) return sampleFollow(nowMs, toYaw, toPitch);

        endYaw = toYaw;
        endPitch = toPitch;

        if (mode == Mode.REST) {
            curYaw = toYaw;
            curPitch = toPitch;
            progress = new Progress(1f, 1f, 0f);
            return new Aim(curYaw, curPitch);
        }

        float t = glideDurationMs <= 0 ? 1f
            : clamp01((float) (nowMs - glideStartMs) / (float) glideDurationMs);
        float eased = ease.apply(t);

        float rawDYaw = SweepAimController.wrapDegrees(toYaw - glideStartYaw);
        float dYaw = prevDYaw + SweepAimController.wrapDegrees(rawDYaw - prevDYaw);
        prevDYaw = dYaw;
        float dPitch = toPitch - glideStartPitch;

        float c1Yaw = dYaw * 0.05f * curveSign;
        float c1Pitch = dYaw * 0.1f * curveSign;
        float yaw = glideStartYaw + bezier(eased, c1Yaw, dYaw);
        float pitch = glideStartPitch + bezier(eased, c1Pitch, dPitch);

        float remaining = (1f - eased) * glideInitialDist;
        progress = new Progress(t, eased, remaining);
        curYaw = yaw;
        curPitch = pitch;

        // Land: at t>=1, or once the eased schedule has all but arrived
        // (remaining is the schedule-progress estimate, not the instantaneous
        // arc position, so the sideways bow never rests the glide early), snap
        // onto the live target and rest so vanilla break progress accumulates.
        if (t >= 1f || remaining <= DEAD_ZONE_DEG) {
            mode = Mode.REST;
            curYaw = toYaw;
            curPitch = toPitch;
        }
        return new Aim(curYaw, curPitch);
    }

    private Aim sampleFollow(long nowMs, float toYaw, float toPitch) {
        float dtSec = lastSampleMs == Long.MIN_VALUE ? 0f
            : Math.max(0f, (nowMs - lastSampleMs) / 1000f);
        lastSampleMs = nowMs;
        float maxStep = followDegPerSec * dtSec;
        curYaw = SweepAimController.stepAngle(curYaw, toYaw, maxStep);
        curPitch = SweepAimController.stepAngle(curPitch, toPitch, maxStep);
        progress = new Progress(1f, 1f, 0f);
        return new Aim(curYaw, curPitch);
    }

    /** Cubic bezier from 0 to end; the far control point mirrors the near one
     *  (c2 = end - c1), guaranteeing bezier(1) == end exactly. */
    private static float bezier(float t, float c1, float end) {
        float u = 1f - t;
        float c2 = end - c1;
        return 3f * u * u * t * c1 + 3f * u * t * t * c2 + t * t * t * end;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
