package ru.smole.addon.feature.superminer;

public final class AscentStepPolicy {

    private AscentStepPolicy() {}

    public static final int CARVE_CELLS = 3;

    public enum Cell {
        CLEAR,
        WANTED,
        BLOCKED
    }

    public static boolean carvable(boolean stepSolid, Cell landingLow, Cell landingHigh,
                                   Cell headroom) {
        if (!stepSolid) return false;
        return landingLow != Cell.BLOCKED
            && landingHigh != Cell.BLOCKED
            && headroom != Cell.BLOCKED;
    }

    public static int remaining(Cell landingLow, Cell landingHigh, Cell headroom) {
        int n = 0;
        if (landingLow == Cell.WANTED) n++;
        if (landingHigh == Cell.WANTED) n++;
        if (headroom == Cell.WANTED) n++;
        return n;
    }

    public static boolean stillAhead(int dx, int dy, int dz) {
        return dy == 0 && Math.abs(dx) + Math.abs(dz) == 1;
    }

    public static final String OFF = "off";
    public static final String OFF_CFG = "off:cfg";
    public static final String OFF_STATE = "off:state";
    public static final String OFF_DWELL = "off:dwell";
    public static final String OFF_CREEP = "off:creep";
    public static final String OFF_MASS = "off:mass";
    public static final String OFF_TOP = "off:top";
    public static final String OFF_DRIFT = "off:drift";
    public static final String COOL = "cool";
    public static final String ARM = "arm";
    public static final String HOP = "hop";

    public static String stateWord(boolean carving, int remaining, boolean armed, String reason) {
        if (carving) return remaining == 0 ? HOP : "c " + remaining + "/" + CARVE_CELLS;
        return armed ? ARM : reason;
    }
}
