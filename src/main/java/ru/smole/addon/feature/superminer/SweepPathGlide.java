package ru.smole.addon.feature.superminer;

public final class SweepPathGlide {

    private SweepPathGlide() {}

    private static final float REACHED_DEG = 1e-4f;

    public record Landing(float yaw, float pitch, int index) {

        public boolean exhausted(int pathLength) {
            return index >= pathLength;
        }
    }

    public static Landing advance(float curYaw, float curPitch,
                                  float[] yaws, float[] pitches, int from, float stepDeg) {
        if (yaws == null || pitches == null) return new Landing(curYaw, curPitch, from);

        int n = Math.min(yaws.length, pitches.length);
        int i = Math.max(0, from);
        float yaw = curYaw;
        float pitch = curPitch;
        float budget = stepDeg > 0f ? stepDeg : 0f;

        while (i < n) {
            float remYaw = SweepAimController.wrapDegrees(yaws[i] - yaw);
            float remPitch = pitches[i] - pitch;
            float leg = (float) Math.hypot(remYaw, remPitch);

            if (leg <= REACHED_DEG || budget >= leg) {
                yaw += remYaw;
                pitch = pitches[i];
                budget -= Math.min(budget, leg);
                i++;
                continue;
            }

            float k = budget / leg;
            yaw += remYaw * k;
            pitch += remPitch * k;
            break;
        }

        return new Landing(yaw, pitch, i);
    }
}
