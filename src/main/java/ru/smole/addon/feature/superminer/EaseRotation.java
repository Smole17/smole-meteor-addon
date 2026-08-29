package ru.smole.addon.feature.superminer;

import java.util.ArrayDeque;
import java.util.Deque;

public final class EaseRotation {

    public record Aim(float yaw, float pitch) {}

    public record Step(float targetYaw, float targetPitch, long durationMs,
                       Ease ease, float curveMult) {}

    private final Deque<Step> queue = new ArrayDeque<>();

    private boolean active = false;
    private float startYaw, startPitch;
    private float deltaYaw, deltaPitch;
    private float c1Yaw, c2Yaw, c1Pitch, c2Pitch;
    private long startMs, endMs;
    private Ease ease = Ease.EASE_OUT_QUAD;
    private float curYaw, curPitch;

    public void queue(Step step) {
        queue.addLast(step);
    }

    public void start(float curYawIn, float curPitchIn, long nowMs) {
        this.curYaw = curYawIn;
        this.curPitch = curPitchIn;
        if (queue.isEmpty()) {
            active = false;
            return;
        }
        beginStep(queue.pollFirst(), curYawIn, curPitchIn, nowMs);
    }

    private void beginStep(Step s, float fromYaw, float fromPitch, long beginMs) {
        startYaw = fromYaw;
        startPitch = fromPitch;
        deltaYaw = SweepAimController.wrapDegrees(s.targetYaw() - fromYaw);
        deltaPitch = s.targetPitch() - fromPitch;
        ease = s.ease();
        float m = s.curveMult();
        c1Yaw = deltaYaw * 0.05f * m;
        c2Yaw = deltaYaw - deltaYaw * 0.05f * m;
        c1Pitch = deltaPitch * 0.10f * m;
        c2Pitch = deltaPitch - deltaPitch * 0.10f * m;
        startMs = beginMs;
        endMs = beginMs + Math.max(1L, s.durationMs());
        active = true;
    }

    public Aim sample(long nowMs) {
        if (!active) {
            return new Aim(curYaw, curPitch);
        }
        while (nowMs >= endMs) {
            curYaw = startYaw + deltaYaw;
            curPitch = startPitch + deltaPitch;
            if (queue.isEmpty()) {
                active = false;
                return new Aim(curYaw, curPitch);
            }
            beginStep(queue.pollFirst(), curYaw, curPitch, endMs);
        }
        float total = endMs - startMs;
        float t = total <= 0f ? 1f : (nowMs - startMs) / total;
        if (t < 0f) t = 0f;
        float p = ease.invoke(t);
        curYaw = startYaw + bezier(p, c1Yaw, c2Yaw, deltaYaw);
        curPitch = startPitch + bezier(p, c1Pitch, c2Pitch, deltaPitch);
        return new Aim(curYaw, curPitch);
    }

    public boolean active() {
        return active;
    }

    public void clear() {
        queue.clear();
        active = false;
    }

    public static float bezier(float t, float c1, float c2, float end) {
        float u = 1f - t;
        return 3f * u * u * t * c1 + 3f * u * t * t * c2 + t * t * t * end;
    }

    public static double pythagoras(float dYaw, float dPitch) {
        return Math.sqrt((double) dYaw * dYaw + (double) dPitch * dPitch);
    }

    public static long scaleDurationByDistance(double pythDeg, long baseMs) {
        if (baseMs <= 0) return 1L;
        if (pythDeg < 25) return (long) (baseMs * 0.65);
        if (pythDeg < 45) return (long) (baseMs * 0.77);
        if (pythDeg < 80) return (long) (baseMs * 0.90);
        if (pythDeg > 100) return (long) (baseMs * 1.10);
        return baseMs;
    }

    public static long capDuration(long scaledMs, double pythDeg, double maxDegPerSec) {
        if (maxDegPerSec <= 0) return scaledMs;
        long floor = (long) Math.ceil(pythDeg / maxDegPerSec * 1000.0);
        return Math.max(scaledMs, Math.max(1L, floor));
    }

    public static Step buildHop(float fromYaw, float fromPitch, float toYaw, float toPitch,
                                long baseMs, double capDegPerSec, float curveMult) {
        float dYaw = SweepAimController.wrapDegrees(toYaw - fromYaw);
        float dPitch = toPitch - fromPitch;
        double angle = pythagoras(dYaw, dPitch);
        long dur = capDuration(scaleDurationByDistance(angle, baseMs), angle, capDegPerSec);
        return new Step(toYaw, toPitch, dur, Ease.EASE_IN_OUT_SINE, curveMult);
    }

    public static Step buildSnap(float toYaw, float toPitch, long snapMs) {
        return new Step(toYaw, toPitch, Math.max(1L, snapMs), Ease.EASE_IN_OUT_SINE, 0f);
    }
}
