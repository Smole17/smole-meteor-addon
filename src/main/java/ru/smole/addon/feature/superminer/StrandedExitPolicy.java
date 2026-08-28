package ru.smole.addon.feature.superminer;

public final class StrandedExitPolicy {

    private StrandedExitPolicy() {}

    public enum Exit {
        CLIMB,
        WALK,
        DIG,
        PARK
    }

    public static final double MIN_WALK_DISTSQ = 9.0;

    public static Exit exit(boolean carving, boolean anchorKnown, double anchorDistSq,
                            boolean walkStalled, boolean candidateInReach) {
        if (carving) return Exit.CLIMB;
        if (anchorKnown && !walkStalled && anchorDistSq > MIN_WALK_DISTSQ) return Exit.WALK;
        if (candidateInReach) return Exit.DIG;
        return Exit.PARK;
    }
}
