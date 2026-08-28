package ru.smole.addon.feature.superminer;

public final class VerticalChoicePolicy {

    private VerticalChoicePolicy() {}

    public enum Choice {
        STAY,
        UP,
        DOWN
    }

    public static Choice choose(boolean dwelling, boolean capped, boolean descendNow,
                                int depth, int massUp, int massHere, int massDown) {
        if (dwelling) return Choice.STAY;
        if (capped) return Choice.UP;
        if (depth <= 0) return descendNow ? Choice.DOWN : Choice.STAY;
        if (massUp > massHere && massUp > massDown) return Choice.UP;
        return descendNow ? Choice.DOWN : Choice.STAY;
    }

    public static String refusalWord(boolean dwelling, int depth) {
        if (dwelling) return AscentStepPolicy.OFF_DWELL;
        if (depth <= 0) return AscentStepPolicy.OFF_TOP;
        return AscentStepPolicy.OFF_MASS;
    }
}
