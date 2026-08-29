package ru.smole.addon.feature.superminer;

public final class WalkGazePolicy {

    private WalkGazePolicy() {}

    public static final float DRIFT_DEG = 12f;

    public static final float PITCH_DRIFT_DEG = 15f;

    public static boolean shouldReAim(boolean holding, float heldYaw, float heldPitch,
                                      float desiredYaw, float desiredPitch,
                                      double distToTarget, double miningRange) {
        if (!holding) return true;

        if (!Float.isFinite(heldYaw) || !Float.isFinite(heldPitch)) return true;

        if (distToTarget <= miningRange) return true;

        if (Math.abs(wrapDegrees(desiredYaw - heldYaw)) > DRIFT_DEG) return true;

        if (Math.abs(desiredPitch - heldPitch) > PITCH_DRIFT_DEG) return true;

        return false;
    }

    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
