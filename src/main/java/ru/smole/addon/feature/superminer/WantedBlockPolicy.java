package ru.smole.addon.feature.superminer;

public final class WantedBlockPolicy {

    private WantedBlockPolicy() {}

    public static boolean wanted(boolean inScanSet, boolean air, boolean unbreakable,
                                 boolean listAllows, boolean insideArea) {
        if (inScanSet) return true;
        if (air || unbreakable) return false;
        if (!listAllows) return false;
        return insideArea;
    }
}
