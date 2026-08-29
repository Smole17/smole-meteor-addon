package ru.smole.addon.feature.superminer;

public final class LadderSlidePolicy {

    private LadderSlidePolicy() {}

    public enum Stance {
        OFF,
        HELD,
        SLIDING
    }

    public static final double SLIDE_DY = -0.05;

    public static Stance stance(boolean onClimbable, boolean onGround, double dy) {
        if (!onClimbable) return Stance.OFF;
        if (onGround) return Stance.HELD;
        return dy < SLIDE_DY ? Stance.SLIDING : Stance.HELD;
    }

    public static boolean holdsPosition(boolean onClimbable, boolean onGround, double dy) {
        return stance(onClimbable, onGround, dy) == Stance.HELD;
    }

    @SuppressWarnings("unused")
    public static boolean minesAtFullSpeed(boolean onClimbable, boolean onGround, double dy) {
        return onGround;
    }

    public static boolean arrest(boolean onClimbable, boolean onGround, double dy) {
        return stance(onClimbable, onGround, dy) == Stance.SLIDING;
    }
}
