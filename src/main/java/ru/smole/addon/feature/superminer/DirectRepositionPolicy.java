package ru.smole.addon.feature.superminer;

public final class DirectRepositionPolicy {

    private DirectRepositionPolicy() {}

    public static boolean isTrivial(int playerY, int spotY,
                                    double horizontalDistSq, double maxHorizontalSq) {
        if (Math.abs(spotY - playerY) > 1) return false;
        return horizontalDistSq <= maxHorizontalSq;
    }
}
