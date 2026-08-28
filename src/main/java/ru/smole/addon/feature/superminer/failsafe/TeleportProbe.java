package ru.smole.addon.feature.superminer.failsafe;

public final class TeleportProbe {

    public enum Verdict { NONE, PENDING, PERSISTED, REVERTED }

    private boolean armed;
    private long dueMs;
    private double snapX, snapY, snapZ;
    private double armedThreshold;

    public boolean onServerPosition(double targetX, double targetY, double targetZ,
                                    double curX, double curY, double curZ,
                                    long nowMs, double thresholdBlocks, long confirmMs) {
        if (!finite(targetX) || !finite(targetY) || !finite(targetZ)) return false;
        if (distance(targetX, targetY, targetZ, curX, curY, curZ) < thresholdBlocks) return false;

        if (!armed) {
            snapX = curX;
            snapY = curY;
            snapZ = curZ;
        }
        armedThreshold = armed ? Math.min(armedThreshold, thresholdBlocks) : thresholdBlocks;
        armed = true;
        dueMs = nowMs + Math.max(0L, confirmMs);
        return true;
    }

    public Verdict poll(long nowMs, double curX, double curY, double curZ) {
        if (!armed) return Verdict.NONE;
        if (nowMs < dueMs) return Verdict.PENDING;
        armed = false;
        return distance(snapX, snapY, snapZ, curX, curY, curZ) >= armedThreshold
            ? Verdict.PERSISTED : Verdict.REVERTED;
    }

    public boolean armed() {
        return armed;
    }

    public void reset() {
        armed = false;
    }

    static double distance(double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x1 - x2, dy = y1 - y2, dz = z1 - z2;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }
}
