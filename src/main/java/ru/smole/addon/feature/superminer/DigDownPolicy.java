package ru.smole.addon.feature.superminer;

public final class DigDownPolicy {

    private DigDownPolicy() {}

    public static boolean allowed(int playerY, boolean hasWalkTarget, int walkTargetY,
                                  double walkTargetDistSq, double nearGateSq) {
        if (!hasWalkTarget) return true;
        if (walkTargetY < playerY) return true;
        return walkTargetDistSq > nearGateSq;
    }

    public static boolean walkMassHolds(boolean hasWalkTarget, boolean viable,
                                        int playerY, int walkTargetY,
                                        double walkTargetDistSq, double holdRadiusSq) {
        if (holdRadiusSq <= 0.0) return false;
        if (!hasWalkTarget) return false;
        if (!viable) return false;
        if (walkTargetY < playerY) return false;
        return walkTargetDistSq <= holdRadiusSq;
    }
}
