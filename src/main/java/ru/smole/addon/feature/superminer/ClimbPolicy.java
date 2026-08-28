package ru.smole.addon.feature.superminer;

import java.util.function.IntPredicate;

public final class ClimbPolicy {

    private ClimbPolicy() {}

    public static final int MAX_CLIMB = 1;

    public static final int MAX_PROBE_RISE = 3;

    public static final int HOP_TICKS = 12;

    public static final int MAX_HOP_ATTEMPTS = 2;

    public static boolean mountable(int rise, boolean landingClear, boolean headroomClear,
                                    boolean onGround) {
        if (!onGround || !landingClear || !headroomClear) return false;
        return rise == MAX_CLIMB;
    }

    public static int measureRise(IntPredicate passableAhead, int cap) {
        int rise = 0;
        while (rise <= cap && !passableAhead.test(rise)) rise++;
        return rise;
    }

    public static boolean climbHop(int rise, boolean landingClear, boolean headroomClear,
                                   boolean onGround, int attempts) {
        return hopAllowed(attempts) && mountable(rise, landingClear, headroomClear, onGround);
    }

    public static boolean hopAllowed(int attempts) {
        return attempts < MAX_HOP_ATTEMPTS;
    }

    public static boolean hopLanded(int takeoffFeetY, int feetYNow) {
        return feetYNow > takeoffFeetY;
    }

    public static boolean chaseWorthwhile(int playerFeetY, int standSpotY) {
        return standSpotY - playerFeetY <= MAX_CLIMB;
    }
}
