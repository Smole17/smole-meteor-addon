package ru.smole.addon.pathfinder;

/**
 * Pure math for path following. No Minecraft classes — unit-testable.
 */
public final class WalkMath {

    private WalkMath() {}

    /**
     * A waypoint counts as reached only when the feet are on it, or the player
     * is horizontally close AND within one block vertically. The previous
     * "vertical < 2.0" rule accepted standing a full block below an ascend
     * waypoint, which desynced the executor from the planned path.
     */
    public static boolean isWaypointReached(boolean feetOnTarget, double horizontalDist,
                                            double verticalDist, double reachDistance) {
        if (feetOnTarget) return true;
        return horizontalDist < reachDistance && verticalDist <= 1.1;
    }

    /**
     * Pitch toward the waypoint's upper face, with the horizontal distance
     * padded so close waypoints don't force a steep stare at the ground:
     * mildly down on flat ground, slightly up on ascents. Clamped to ±45°.
     */
    public static float computeWalkPitch(double eyeY, double targetTopY, double horizontalDist) {
        double padded = Math.max(horizontalDist, 4.0);
        double pitch = -Math.toDegrees(Math.atan2(targetTopY - eyeY, padded));
        return (float) Math.max(-45.0, Math.min(45.0, pitch));
    }

    /**
     * Heading (Minecraft yaw) toward a look-ahead point on the path: the first
     * node at index >= fromIndex whose horizontal distance from the player is at
     * least minAheadBlocks, or the last node if none is that far. Anticipating a
     * node ahead (rather than the immediate waypoint) lets the body face the
     * direction of travel through a corner instead of crabbing sideways into it.
     * Returns Float.NaN if there is nothing to aim at.
     */
    public static float lookaheadYaw(double px, double pz, double[] xs, double[] zs,
                                     int fromIndex, double minAheadBlocks) {
        int n = Math.min(xs.length, zs.length);
        if (n == 0 || fromIndex >= n) return Float.NaN;
        int start = Math.max(0, fromIndex);
        int pick = n - 1;
        double minSq = minAheadBlocks * minAheadBlocks;
        for (int i = start; i < n; i++) {
            double dx = xs[i] - px;
            double dz = zs[i] - pz;
            if (dx * dx + dz * dz >= minSq) {
                pick = i;
                break;
            }
        }
        double dx = xs[pick] - px;
        double dz = zs[pick] - pz;
        if (dx == 0 && dz == 0) return Float.NaN;
        return (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
    }

    /**
     * Whether the body yaw is within alignDeg of the heading (wrap-aware).
     *
     * <p>No longer gates travel. Both walkers used to hold every movement key until this
     * returned true, which serialised the turn and the run into "pivot on the spot, then
     * break into a sprint" — see {@code WalkSteerPolicy}, which steers by quantising the
     * bearing to the eight WASD octants instead of waiting for the head. Kept because it
     * is the honest way to ask the question and callers still may.
     */
    public static boolean facingHeading(float bodyYaw, float headingYaw, float alignDeg) {
        float diff = ((headingYaw - bodyYaw) % 360f + 540f) % 360f - 180f;
        return Math.abs(diff) <= alignDeg;
    }
}
