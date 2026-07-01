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
}
