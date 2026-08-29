package ru.smole.addon.feature.superminer;

public class ApproachArrivalWatch {

    public static final int CONFIRM_TICKS = 5;

    private long spot = Long.MIN_VALUE;
    private int ticks;

    public boolean arrived(long standSpot) {
        if (standSpot != spot) {
            spot = standSpot;
            ticks = 0;
        }
        if (++ticks < CONFIRM_TICKS) return false;
        ticks = 0;
        return true;
    }

    public int run() {
        return ticks;
    }

    public void clear() {
        spot = Long.MIN_VALUE;
        ticks = 0;
    }
}
