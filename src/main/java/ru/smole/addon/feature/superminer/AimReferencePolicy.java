package ru.smole.addon.feature.superminer;

public final class AimReferencePolicy {

    private AimReferencePolicy() {}

    public static boolean repositioned(double fromX, double fromZ, double toX, double toZ, double thresholdSq) {
        double dx = toX - fromX;
        double dz = toZ - fromZ;
        return dx * dx + dz * dz > thresholdSq;
    }
}
