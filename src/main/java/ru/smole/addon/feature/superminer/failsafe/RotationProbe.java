package ru.smole.addon.feature.superminer.failsafe;

import ru.smole.addon.feature.superminer.SweepAimController;

public final class RotationProbe {

    public enum Verdict {
        NONE,
        PENDING,
        PERSISTED,
        REVERTED
    }

    private boolean armed;
    private long dueMs;
    private float snapYaw;
    private float snapPitch;

    public boolean onServerRotation(float forcedYaw, float forcedPitch,
                                    float ownYaw, float ownPitch,
                                    long nowMs, float thresholdDeg, long confirmMs) {
        if (!suspicious(forcedYaw, forcedPitch, ownYaw, ownPitch, thresholdDeg)) return false;

        if (!armed) {
            snapYaw = ownYaw;
            snapPitch = ownPitch;
        }
        armed = true;
        dueMs = nowMs + Math.max(0L, confirmMs);
        return true;
    }

    public Verdict poll(long nowMs, float curYaw, float curPitch, float thresholdDeg) {
        if (!armed) return Verdict.NONE;
        if (nowMs < dueMs) return Verdict.PENDING;
        armed = false;
        return deviates(snapYaw, snapPitch, curYaw, curPitch, thresholdDeg)
            ? Verdict.PERSISTED : Verdict.REVERTED;
    }

    public boolean armed() {
        return armed;
    }

    public void reset() {
        armed = false;
    }

    public static boolean suspicious(float forcedYaw, float forcedPitch,
                                     float ownYaw, float ownPitch, float thresholdDeg) {
        if (!Float.isFinite(forcedYaw) || !Float.isFinite(forcedPitch)) return false;
        if (Math.abs(forcedYaw - ownYaw) == 360f && forcedPitch == ownPitch) return false;
        return deviates(forcedYaw, forcedPitch, ownYaw, ownPitch, thresholdDeg);
    }

    static boolean deviates(float yaw1, float pitch1, float yaw2, float pitch2, float thresholdDeg) {
        return Math.abs(SweepAimController.wrapDegrees(yaw1 - yaw2)) >= thresholdDeg
            || Math.abs(pitch1 - pitch2) >= thresholdDeg;
    }
}
