package ru.smole.addon.feature.superminer;

public final class CreepProbePolicy {

    private CreepProbePolicy() {}

    public static final int PROBE_ABOVE = 3;

    public static final int OVERHEAD_MIN = 2;

    public static boolean counts(int dyOffFeet) {
        if (dyOffFeet < 0) return false;
        return dyOffFeet < OVERHEAD_MIN;
    }
}
