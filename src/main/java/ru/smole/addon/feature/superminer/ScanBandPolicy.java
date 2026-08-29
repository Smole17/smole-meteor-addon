package ru.smole.addon.feature.superminer;

public final class ScanBandPolicy {

    private ScanBandPolicy() {}

    public static int above(int scanHeight, int probeFloor, int maxDescentDepth) {
        int band = Math.max(probeFloor, scanHeight);
        if (maxDescentDepth <= 0) return band;
        return Math.max(band, maxDescentDepth);
    }
}
