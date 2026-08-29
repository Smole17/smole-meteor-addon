package ru.smole.addon.feature.superminer;

public final class SweepFacePolicy {

    private SweepFacePolicy() {}

    private static final double DEGENERATE = 1e-6;

    public static float centroidYaw(float[] yaws, float fallback) {
        double sx = 0, sz = 0;
        for (float yaw : yaws) {
            double r = Math.toRadians(yaw);
            sx += Math.sin(r);
            sz += Math.cos(r);
        }
        if (sx * sx + sz * sz < DEGENERATE) return fallback;
        return (float) Math.toDegrees(Math.atan2(sx, sz));
    }

    public static float drift(float currentFaceYaw, float centroidYaw, float maxShiftDeg) {
        float cap = Math.abs(maxShiftDeg);
        float delta = SweepAimController.wrapDegrees(centroidYaw - currentFaceYaw);
        if (delta > cap) delta = cap;
        else if (delta < -cap) delta = -cap;
        return currentFaceYaw + delta;
    }
}
