package ru.smole.addon.feature.superminer;

public final class CeilingStancePolicy {

    private CeilingStancePolicy() {}

    public static boolean engages(int targetDy) {
        return targetDy >= CreepProbePolicy.OVERHEAD_MIN;
    }

    public static boolean underneath(int blockX, int blockZ, int feetX, int feetZ) {
        return blockX == feetX && blockZ == feetZ;
    }

    public static final String OFF_CFG = "off:cfg";
    public static final String OFF_AIM = "off:aim";
    public static final String OFF_CARVE = "off:carve";
    public static final String OFF_NONE = "off:none";
    public static final String UNDER = "under";
    public static final String OFF_FOOT = "off:foot";
    public static final String WALK = "walk";

    public static String stateWord(boolean enabled, boolean aimOverhead, boolean carving,
                                   boolean haveGoal, boolean under, boolean footed) {
        if (!enabled) return OFF_CFG;
        if (!aimOverhead) return OFF_AIM;
        if (carving) return OFF_CARVE;
        if (!haveGoal) return OFF_NONE;
        if (under) return UNDER;
        if (!footed) return OFF_FOOT;
        return WALK;
    }
}
