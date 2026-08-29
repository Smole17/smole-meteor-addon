package ru.smole.addon.feature.superminer;

public final class SweepAbandonPolicy {

    private SweepAbandonPolicy() {}

    public static final int DENSE_FACE_CLUSTER = 12;

    public static final double DENSER_RATIO = 2.0;

    public static boolean abandon(int hereCluster, int thereCluster) {
        if (thereCluster < DENSE_FACE_CLUSTER) return false;
        return thereCluster >= hereCluster * DENSER_RATIO;
    }
}
