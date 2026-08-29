package ru.smole.addon.feature.superminer;

public final class LocalMassPolicy {

    private LocalMassPolicy() {}

    public static int densestCluster(float[] yaw, float[] pitch, double coneDeg) {
        int n = yaw.length;
        if (n == 0) return 0;
        if (coneDeg <= 0) return n;

        int best = 0;
        for (int i = 0; i < n; i++) {
            int count = 0;
            for (int j = 0; j < n; j++) {
                if (AimConditioningPolicy.screenAngle(yaw[i], pitch[i], yaw[j], pitch[j])
                        <= coneDeg) {
                    count++;
                }
            }
            if (count > best) best = count;
        }
        return best;
    }
}
