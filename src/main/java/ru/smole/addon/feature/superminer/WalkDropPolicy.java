package ru.smole.addon.feature.superminer;

public final class WalkDropPolicy {

    private WalkDropPolicy() {}

    public static final int MAX_WALK_DROP = 3;

    public static final int PROBE_DEPTH = MAX_WALK_DROP + 1;

    public static boolean mayEnter(int dropBelow) {
        return dropBelow <= MAX_WALK_DROP;
    }

    public static double penalty(int holeColumns, int probedColumns) {
        if (probedColumns <= 0 || holeColumns <= 0) return 0.0;
        double share = Math.min(1.0, (double) holeColumns / probedColumns);
        return WalkTargetPolicy.CLUSTER_CAP * share;
    }
}
