package ru.smole.addon.feature.superminer;

public final class BreakthroughPolicy {

    private BreakthroughPolicy() {}

    public static final int DOOR_BUDGET = 3;

    public static boolean mayOpen(boolean deadEnd, int doorsOpened) {
        if (!deadEnd) return false;
        return doorsOpened < DOOR_BUDGET;
    }

    public static int afterDoorBroke(int doorsOpened) {
        return Math.min(DOOR_BUDGET, doorsOpened + 1);
    }

    public static int afterGenuineBreak() {
        return 0;
    }
}
