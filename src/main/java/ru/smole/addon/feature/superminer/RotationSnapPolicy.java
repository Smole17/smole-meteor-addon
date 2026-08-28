package ru.smole.addon.feature.superminer;

public final class RotationSnapPolicy {

    private RotationSnapPolicy() {}

    public static boolean shouldSnap(float turnDeg, float thresholdDeg) {
        if (thresholdDeg <= 0f) return false;
        return turnDeg >= 0f && turnDeg <= thresholdDeg;
    }
}
