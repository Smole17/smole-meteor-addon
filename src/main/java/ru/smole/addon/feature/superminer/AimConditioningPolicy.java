package ru.smole.addon.feature.superminer;

public final class AimConditioningPolicy {

    private AimConditioningPolicy() {}

    public static final double MAX_MEAN_PITCH = 89.5;

    public static final double VERTICAL_DOMINANCE = 2.0;

    public static final double OVERHEAD_HORIZ_NOISE = 0.25;

    public static boolean nearVertical(double horizDist, double vertDist) {
        if (vertDist > 0) return horizDist <= OVERHEAD_HORIZ_NOISE;
        return Math.abs(vertDist) >= VERTICAL_DOMINANCE * horizDist;
    }

    public static boolean degenerate(int blockX, int blockZ, int feetX, int feetZ,
                                     double horizDist, double vertDist) {
        return degenerate(blockX, blockZ, feetX, feetZ) && nearVertical(horizDist, vertDist);
    }

    public static boolean degenerate(int blockX, int blockZ, int feetX, int feetZ) {
        return blockX == feetX && blockZ == feetZ;
    }

    public static float conditionYaw(float currentYaw, float rawYaw, boolean degenerate) {
        if (degenerate) return currentYaw;
        if (!Float.isFinite(rawYaw)) return currentYaw;
        return rawYaw;
    }

    public static float screenAngle(float yaw1, float pitch1, float yaw2, float pitch2) {
        double meanPitch = (pitch1 + pitch2) / 2.0;
        if (meanPitch > MAX_MEAN_PITCH) meanPitch = MAX_MEAN_PITCH;
        if (meanPitch < -MAX_MEAN_PITCH) meanPitch = -MAX_MEAN_PITCH;
        double scale = Math.cos(Math.toRadians(meanPitch));
        return (float) Math.hypot(wrapDegrees(yaw2 - yaw1) * scale, pitch2 - pitch1);
    }

    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
