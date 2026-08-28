package ru.smole.addon.feature.superminer.notify;

public final class SessionStats {

    private long startedMs;
    private long lastBreakMs;
    private int blocksBroken;
    private boolean stuckReported;
    private double lastX, lastY, lastZ;

    public void start(long nowMs) {
        startedMs = nowMs;
        lastBreakMs = nowMs;
        blocksBroken = 0;
        stuckReported = false;
    }

    public void recordBreak(long nowMs) {
        blocksBroken++;
        lastBreakMs = nowMs;
        stuckReported = false;
    }

    public void recordPosition(double x, double y, double z) {
        lastX = x;
        lastY = y;
        lastZ = z;
    }

    public long uptimeMs(long nowMs) {
        return Math.max(0L, nowMs - startedMs);
    }

    public int blocksBroken() {
        return blocksBroken;
    }

    public double bps(long nowMs) {
        long elapsed = uptimeMs(nowMs);
        return elapsed <= 0L ? 0.0 : blocksBroken * 1000.0 / elapsed;
    }

    public boolean stuckNow(long nowMs, long thresholdMs) {
        if (stuckReported) return false;
        if (nowMs - lastBreakMs < thresholdMs) return false;
        stuckReported = true;
        return true;
    }

    public double lastX() {
        return lastX;
    }

    public double lastY() {
        return lastY;
    }

    public double lastZ() {
        return lastZ;
    }
}
