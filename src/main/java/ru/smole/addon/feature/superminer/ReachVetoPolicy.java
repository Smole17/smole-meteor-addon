package ru.smole.addon.feature.superminer;

public final class ReachVetoPolicy {

    private ReachVetoPolicy() {}

    public static final String STUCK = "stuck";
    public static final String RANGE = "range";
    public static final String DESCEND = "descend";
    public static final String AIR = "air";
    public static final String UNBREAKABLE = "unbreakable";
    public static final String AIRBORNE = "airb";
    public static final String ACCESS = "access";
    public static final String AIM = "aim";
    public static final String NONE = "-";

    public static String veto(boolean stuck, boolean outOfRange, boolean farWhileDescending,
                              boolean air, boolean unbreakable, boolean airborneTooSlow,
                              boolean inaccessible, boolean unaimable) {
        if (stuck) return STUCK;
        if (outOfRange) return RANGE;
        if (farWhileDescending) return DESCEND;
        if (air) return AIR;
        if (unbreakable) return UNBREAKABLE;
        if (airborneTooSlow) return AIRBORNE;
        if (inaccessible) return ACCESS;
        if (unaimable) return AIM;
        return NONE;
    }
}
