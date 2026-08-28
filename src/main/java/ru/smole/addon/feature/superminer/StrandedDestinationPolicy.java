package ru.smole.addon.feature.superminer;

public final class StrandedDestinationPolicy {

    private StrandedDestinationPolicy() {}

    public enum Destination {
        SCAN_TARGET,
        ANCHOR,
        NONE
    }

    public static Destination choose(boolean haveScanTarget, boolean haveAnchor) {
        if (haveScanTarget) return Destination.SCAN_TARGET;
        if (haveAnchor) return Destination.ANCHOR;
        return Destination.NONE;
    }

    public static boolean latchClears(long previousDestId, long currentDestId) {
        return previousDestId != currentDestId;
    }
}
