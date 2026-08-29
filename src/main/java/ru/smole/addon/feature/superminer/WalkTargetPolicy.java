package ru.smole.addon.feature.superminer;

public final class WalkTargetPolicy {

    private WalkTargetPolicy() {}

    public static final int MIN_VIABLE_CLUSTER = 3;

    public static final int CLUSTER_CAP = 8;

    public static final double DIST_WEIGHT = 2.0;

    public static boolean viable(int cluster) {
        return cluster >= MIN_VIABLE_CLUSTER;
    }

    public static double score(int cluster, double dist) {
        return Math.min(cluster, CLUSTER_CAP) - dist * DIST_WEIGHT;
    }
}
