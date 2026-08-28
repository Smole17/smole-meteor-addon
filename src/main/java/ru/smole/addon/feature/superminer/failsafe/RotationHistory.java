package ru.smole.addon.feature.superminer.failsafe;

import ru.smole.addon.feature.superminer.SweepAimController;

public final class RotationHistory {

    public static final int CAPACITY = 64;

    private final float[] yaw = new float[CAPACITY];
    private final float[] pitch = new float[CAPACITY];
    private final long[] at = new long[CAPACITY];

    private int size;
    private int head;

    public void record(float yawDeg, float pitchDeg, long nowMs) {
        if (!Float.isFinite(yawDeg) || !Float.isFinite(pitchDeg)) return;
        yaw[head] = yawDeg;
        pitch[head] = pitchDeg;
        at[head] = nowMs;
        head = (head + 1) % CAPACITY;
        if (size < CAPACITY) size++;
    }

    public boolean held(float yawDeg, float pitchDeg, long nowMs, long withinMs, float toleranceDeg) {
        if (withinMs <= 0L || size == 0) return false;
        if (!Float.isFinite(yawDeg) || !Float.isFinite(pitchDeg)) return false;

        long cutoff = nowMs - withinMs;
        for (int i = 0; i < size; i++) {
            int a = index(i);
            if (at[a] < cutoff) break;

            int b = i + 1 < size ? index(i + 1) : a;
            if (onSegment(yawDeg, pitchDeg, a, b, toleranceDeg)) return true;
        }
        return false;
    }

    private int index(int newestFirst) {
        return Math.floorMod(head - 1 - newestFirst, CAPACITY);
    }

    private boolean onSegment(float qYaw, float qPitch, int a, int b, float tol) {
        float aYaw = yaw[a];
        float bYaw = aYaw + SweepAimController.wrapDegrees(yaw[b] - aYaw);
        float q = aYaw + SweepAimController.wrapDegrees(qYaw - aYaw);

        if (q < Math.min(aYaw, bYaw) - tol || q > Math.max(aYaw, bYaw) + tol) return false;

        float loPitch = Math.min(pitch[a], pitch[b]);
        float hiPitch = Math.max(pitch[a], pitch[b]);
        return qPitch >= loPitch - tol && qPitch <= hiPitch + tol;
    }

    public int size() {
        return size;
    }

    public void reset() {
        size = 0;
        head = 0;
    }
}
