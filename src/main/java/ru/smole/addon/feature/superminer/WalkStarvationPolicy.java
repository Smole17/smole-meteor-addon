package ru.smole.addon.feature.superminer;

public final class WalkStarvationPolicy {

    private WalkStarvationPolicy() {}

    public static boolean shouldClearExclusions(boolean noTargetFound,
                                                int exclusionCount,
                                                int clearCooldown) {
        return noTargetFound && exclusionCount > 0 && clearCooldown <= 0;
    }
}
