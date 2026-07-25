package ru.smole.addon.feature.superminer.webhook;

/**
 * What the session has done so far, and whether it has quietly stopped doing it.
 *
 * <p>The stuck detector lives here rather than reading SuperMiner's internal stall
 * counters on purpose: those counters serve the miner's own recovery logic and change
 * as it is tuned. "No block has broken in five minutes" is the operator's definition
 * of stuck, is independent of every internal heuristic, and stays true no matter how
 * the miner is rewritten.
 *
 * <p>Pure; time arrives as {@code nowMs}.
 */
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

    /** Kept fresh every tick so a disconnect — where {@code mc.player} is already
     *  null — can still say where it happened. */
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

    /** Fires once per wedge; {@link #recordBreak} re-arms it. */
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
