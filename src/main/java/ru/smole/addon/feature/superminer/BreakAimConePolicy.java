package ru.smole.addon.feature.superminer;

public final class BreakAimConePolicy {

    private BreakAimConePolicy() {}

    private static final double NO_BEARING_DEG = 180.0;

    public static double offAxisDeg(double viewX, double viewY, double viewZ,
                                    double dx, double dy, double dz) {
        double vLen = Math.sqrt(viewX * viewX + viewY * viewY + viewZ * viewZ);
        double dLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (vLen <= 0 || dLen <= 0) return NO_BEARING_DEG;

        double cos = (viewX * dx + viewY * dy + viewZ * dz) / (vLen * dLen);
        return Math.toDegrees(Math.acos(Math.clamp(cos, -1.0, 1.0)));
    }

    public static boolean withinCone(double offAxisDeg, double coneDeg) {
        if (coneDeg <= 0) return true;
        return offAxisDeg <= coneDeg;
    }
}
