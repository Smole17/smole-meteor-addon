package ru.smole.addon.feature.superminer;

public final class RotationController {

    public enum Mode { FOLLOW, REST }

    public record Aim(float yaw, float pitch) {}

    private static final float RAMP_SECONDS = 0.25f;

    private Mode mode = Mode.REST;
    private float curYaw, curPitch;

    private float followDegPerSec;
    private float followAccelDegPerSec2;
    private float curSpeed;
    private long lastSampleMs = Long.MIN_VALUE;

    public Mode mode() { return mode; }
    public float curYaw() { return curYaw; }
    public float curPitch() { return curPitch; }

    public static float cappedCruise(float baseDegPerSec, double capDegPerSec) {
        if (capDegPerSec <= 0) return baseDegPerSec;
        return (float) Math.min(baseDegPerSec, capDegPerSec);
    }

    public void sync(float yaw, float pitch) {
        curYaw = yaw;
        curPitch = pitch;
        mode = Mode.REST;
        curSpeed = 0f;
        lastSampleMs = Long.MIN_VALUE;
    }

    public void follow(float degPerSec) {
        if (mode != Mode.FOLLOW) {
            lastSampleMs = Long.MIN_VALUE;
            curSpeed = 0f;
        }
        mode = Mode.FOLLOW;
        followDegPerSec = degPerSec;
        followAccelDegPerSec2 = degPerSec / RAMP_SECONDS;
    }

    public void followFrom(float cruiseDegPerSec, float fromYaw, float fromPitch) {
        if (mode != Mode.FOLLOW) sync(fromYaw, fromPitch);
        follow(cruiseDegPerSec);
    }

    public Aim sample(long nowMs, float toYaw, float toPitch) {
        if (mode == Mode.FOLLOW) {
            float dtSec = lastSampleMs == Long.MIN_VALUE ? 0f
                : Math.max(0f, (nowMs - lastSampleMs) / 1000f);
            lastSampleMs = nowMs;

            float remYaw = SweepAimController.wrapDegrees(toYaw - curYaw);
            float remPitch = toPitch - curPitch;
            float remaining = (float) Math.hypot(remYaw, remPitch);
            if (remaining <= 1e-4f || dtSec <= 0f) {
                if (remaining <= 1e-4f) curSpeed = 0f;
                return new Aim(curYaw, curPitch);
            }

            float brakeSpeed = (float) Math.sqrt(2.0 * followAccelDegPerSec2 * remaining);
            curSpeed = Math.min(followDegPerSec,
                       Math.min(curSpeed + followAccelDegPerSec2 * dtSec, brakeSpeed));

            float stepMag = Math.min(curSpeed * dtSec, remaining);
            float k = stepMag / remaining;
            curYaw = curYaw + remYaw * k;
            curPitch = curPitch + remPitch * k;
        } else {
            curYaw = SweepAimController.continuousYaw(curYaw, toYaw);
            curPitch = toPitch;
        }
        return new Aim(curYaw, curPitch);
    }
}
