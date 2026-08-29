package ru.smole.addon.feature.superminer;

public final class ApproachCommitPolicy {

    private ApproachCommitPolicy() {}

    public static boolean keepClosing(int targetCluster, double reachableDist, double nearMassGate) {
        if (targetCluster < SweepAbandonPolicy.DENSE_FACE_CLUSTER) return false;
        return reachableDist > nearMassGate;
    }
}
