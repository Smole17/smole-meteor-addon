package ru.smole.addon.feature.superminer;

public final class MineVsWalkPolicy {

    private MineVsWalkPolicy() {}

    public static boolean mineInPlace(boolean hasReachable,
                                      boolean reachableIsUpper,
                                      boolean hasWalkTarget,
                                      boolean walkTargetNearMass,
                                      boolean walkTargetLocalMass) {
        if (!hasReachable) return false;
        if (!hasWalkTarget) return true;
        if (walkTargetNearMass || walkTargetLocalMass) return true;
        return reachableIsUpper;
    }
}
