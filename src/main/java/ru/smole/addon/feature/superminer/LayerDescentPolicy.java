package ru.smole.addon.feature.superminer;

public final class LayerDescentPolicy {

    private LayerDescentPolicy() {}

    public static boolean descendNow(int upperReachableCount, int floorMassCount,
                                     int upperThinMax, int floorSolidMin) {
        return upperReachableCount <= upperThinMax && floorMassCount >= floorSolidMin;
    }
}
