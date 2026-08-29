package ru.smole.addon.feature.superminer;

public final class FrontDrillPolicy {

    private FrontDrillPolicy() {}

    public static boolean isEntry(float candidateYawDeg, float aimYawDeg, int blockY, int feetY,
                                  float candidatePitch, float serverPitch,
                                  double distSq, double nearBandSq,
                                  float yawWindowDeg, float minDropDeg) {
        if (!inFront(candidateYawDeg, aimYawDeg, blockY, feetY, distSq, nearBandSq, yawWindowDeg)) return false;
        return candidatePitch > serverPitch + minDropDeg;
    }

    public static boolean holds(float candidateYawDeg, float aimYawDeg, int blockY, int feetY,
                                double distSq, double nearBandSq, float yawWindowDeg) {
        return inFront(candidateYawDeg, aimYawDeg, blockY, feetY, distSq, nearBandSq, yawWindowDeg);
    }

    private static boolean inFront(float candidateYawDeg, float aimYawDeg, int blockY, int feetY,
                                   double distSq, double nearBandSq, float yawWindowDeg) {
        if (Math.abs(wrapDegrees(candidateYawDeg - aimYawDeg)) > yawWindowDeg) return false;
        if (blockY != feetY && blockY != feetY + 1) return false;
        return distSq <= nearBandSq;
    }

    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
