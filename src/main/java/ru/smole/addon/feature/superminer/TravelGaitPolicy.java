package ru.smole.addon.feature.superminer;

public final class TravelGaitPolicy {

    private TravelGaitPolicy() {}

    public static final float SPRINT_LIMIT_DEG = 67.5f;

    public static final float HOP_LIMIT_DEG = 45f;

    public static final int HOP_SKIP_PERIOD = 5;

    public record Gait(boolean sprint, boolean jump) {}

    public static Gait decide(double distToDestination, float yawErrorDeg, boolean onGround,
                              boolean headroomClear, boolean horizontalCollision,
                              boolean unmountableAhead, boolean sneaking,
                              boolean sprintAllowed, boolean jumpAllowed,
                              double sprintJumpDistance, int hopIndex) {
        float e = Math.abs(wrapDegrees(yawErrorDeg));

        boolean sprint = sprintAllowed && e <= SPRINT_LIMIT_DEG;

        boolean jump = sprintAllowed && jumpAllowed
            && sprintJumpDistance > 0
            && distToDestination > sprintJumpDistance
            && onGround && headroomClear && !horizontalCollision && !unmountableAhead && !sneaking
            && e <= HOP_LIMIT_DEG
            && Math.floorMod(hopIndex, HOP_SKIP_PERIOD) != HOP_SKIP_PERIOD - 1;

        return new Gait(sprint, jump);
    }

    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
