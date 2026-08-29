package ru.smole.addon.feature.superminer;

public final class WalkReachPolicy {

    private WalkReachPolicy() {}

    public static final double UNREACHED_PENALTY = WalkTargetPolicy.CLUSTER_CAP;

    public static double adjust(double score, boolean standableBeside) {
        return standableBeside ? score : score - UNREACHED_PENALTY;
    }

    public static boolean standable(boolean feetPassable, boolean headPassable,
                                    boolean floorSolid) {
        return feetPassable && headPassable && floorSolid;
    }
}
