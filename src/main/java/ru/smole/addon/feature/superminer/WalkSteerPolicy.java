package ru.smole.addon.feature.superminer;

public final class WalkSteerPolicy {

    private WalkSteerPolicy() {}

    public static final float OCTANT_HALF_DEG = 22.5f;

    public static final float FORWARD_LIMIT_DEG = 67.5f;

    private static final float STRAFE_LIMIT_DEG = FORWARD_LIMIT_DEG + 2f * OCTANT_HALF_DEG;

    private static final float BACK_LIMIT_DEG = STRAFE_LIMIT_DEG + 2f * OCTANT_HALF_DEG;

    public record Steer(boolean forward, boolean back, int strafe, boolean sprintOk) {}

    public static Steer steer(float yawErrorDeg) {
        if (!Float.isFinite(yawErrorDeg)) return new Steer(false, false, 0, false);
        float e = wrapDegrees(yawErrorDeg);
        float a = Math.abs(e);
        int s = e > 0f ? 1 : -1;

        if (a <= OCTANT_HALF_DEG) return new Steer(true, false, 0, true);
        if (a <= FORWARD_LIMIT_DEG) return new Steer(true, false, s, true);
        if (a <= STRAFE_LIMIT_DEG) return new Steer(false, false, s, false);
        if (a <= BACK_LIMIT_DEG) return new Steer(false, true, s, false);
        return new Steer(false, true, 0, false);
    }

    public static float bearingOf(double dx, double dz) {
        if (dx == 0d && dz == 0d) return Float.NaN;
        return (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
    }

    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
