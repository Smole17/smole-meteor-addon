package ru.smole.addon.feature.superminer.failsafe;

/**
 * The position twin of {@link RotationProbe}: detects a server-imposed move and
 * distinguishes one that stuck from one that did not.
 *
 * <p>Same two-phase shape and for the same reason — a lag rubber-band, an anti-cheat
 * setback and a legitimate warp all look like a teleport on arrival, and only the
 * ones that are still in effect a moment later mean anything. The caller resolves
 * the packet's relative-position flags before calling: a routine relative correction
 * carries a small delta against the current position and must not read as a jump.
 *
 * <p>Pure; no Minecraft types, time passed in as {@code nowMs}.
 */
public final class TeleportProbe {

    public enum Verdict { NONE, PENDING, PERSISTED, REVERTED }

    private boolean armed;
    private long dueMs;
    private double snapX, snapY, snapZ;
    private double armedThreshold;

    /**
     * Feed a server-imposed position.
     *
     * @param targetX absolute destination the server asked for
     * @param curX    where we are right now — also the "before" snapshot
     * @return true when the displacement was large enough to arm the window
     */
    public boolean onServerPosition(double targetX, double targetY, double targetZ,
                                    double curX, double curY, double curZ,
                                    long nowMs, double thresholdBlocks, long confirmMs) {
        if (!finite(targetX) || !finite(targetY) || !finite(targetZ)) return false;
        if (distance(targetX, targetY, targetZ, curX, curY, curZ) < thresholdBlocks) return false;

        if (!armed) {                 // keep the ORIGINAL "before" across a burst
            snapX = curX;
            snapY = curY;
            snapZ = curZ;
        }
        // Across a burst the LOOSEST bar wins. The two bars mean "inside the mine"
        // and "thrown out of it"; if either qualified, the displacement is real, and
        // judging persistence by the stricter one would discard the very case the
        // looser bar exists to catch.
        armedThreshold = armed ? Math.min(armedThreshold, thresholdBlocks) : thresholdBlocks;
        armed = true;
        dueMs = nowMs + Math.max(0L, confirmMs);
        return true;
    }

    /** Verdict for this instant, given where we actually are now. Terminal verdicts
     *  disarm, so each is delivered exactly once. Judged against the threshold this
     *  probe armed with, not whatever the caller would use today. */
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
