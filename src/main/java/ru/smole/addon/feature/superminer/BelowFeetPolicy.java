package ru.smole.addon.feature.superminer;

public final class BelowFeetPolicy {

    private BelowFeetPolicy() {}

    public static boolean mineable(boolean descentAllowed, boolean ownColumn, int depthBelowFeet,
                                   boolean inWalkPath, boolean dwellHolding, boolean upperClear) {
        if (depthBelowFeet <= 0) return true;
        if (!FloorScopePolicy.mineable(descentAllowed, ownColumn, depthBelowFeet, upperClear)) return false;
        return StepDownPolicy.mayMineFooting(depthBelowFeet == 1 && inWalkPath, dwellHolding);
    }
}
