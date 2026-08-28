package ru.smole.addon.feature.superminer;

public final class SubCubeAimPolicy {

    private SubCubeAimPolicy() {}

    public static final double FULL_CUBE_HALF = 0.5;

    public static final double ARRIVAL_FRACTION = 0.6;

    public static final double TREMOR_FRACTION = 0.5;

    public static final double MIN_ARRIVAL_DEG = 1.0;

    public static boolean subCube(double halfExtent) {
        return halfExtent < FULL_CUBE_HALF - 1e-6;
    }

    public static double halfAngleDeg(double halfExtent, double dist) {
        if (dist <= 0.0) return 90.0;
        return Math.toDegrees(Math.atan2(halfExtent, dist));
    }

    public static float arrivalDeg(float fullCubeDeg, double halfExtent, double dist) {
        if (!subCube(halfExtent)) return fullCubeDeg;
        double scaled = Math.max(MIN_ARRIVAL_DEG, halfAngleDeg(halfExtent, dist) * ARRIVAL_FRACTION);
        return (float) Math.min(fullCubeDeg, scaled);
    }

    public static float tremorScale(double halfExtent, double dist, double excursionDeg) {
        if (!subCube(halfExtent) || excursionDeg <= 0.0) return 1f;
        double allowed = halfAngleDeg(halfExtent, dist) * TREMOR_FRACTION;
        return (float) Math.min(1.0, allowed / excursionDeg);
    }
}
