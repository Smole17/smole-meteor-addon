package ru.smole.addon.feature.superminer;

public final class AimSafety {

    private AimSafety() {}

    public static final float PITCH_LIMIT = 90f;

    public static final float RESTORE_MAX_DEG = 10f;

    public static boolean isWritable(float yaw, float pitch) {
        return Float.isFinite(yaw) && Float.isFinite(pitch);
    }

    public static float sanitizePitch(float pitch, float fallback) {
        return clamp(Float.isFinite(pitch) ? pitch : fallback);
    }

    private static float clamp(float p) {
        if (!Float.isFinite(p)) return 0f;
        if (p > PITCH_LIMIT) return PITCH_LIMIT;
        if (p < -PITCH_LIMIT) return -PITCH_LIMIT;
        return p;
    }

    public static boolean restorable(float liveYaw, float livePitch,
                                     float savedYaw, float savedPitch, float maxDeg) {
        if (!isWritable(liveYaw, livePitch) || !isWritable(savedYaw, savedPitch)) return false;
        return SweepAimController.angularDistance(liveYaw, livePitch, savedYaw, savedPitch) <= maxDeg;
    }
}
