package ru.smole.addon.feature.superminer;

public final class PositionBreakPolicy {

    private PositionBreakPolicy() {}

    public static final long NO_POS = Long.MIN_VALUE;

    /**
     * Whether the committed target may be broken by NAMING it this tick.
     *
     * <p>Three facts used to live here and no longer do — {@code vanillaBreaksThisTick},
     * {@code sameAsVanillaTarget} and {@code multiBreak}. All three asked "is vanilla also
     * going to break something", which stopped being a question once
     * {@link BreakerArbiterPolicy} started running exactly one breaker per tick. Their
     * removal is also what lets this decision be taken BEFORE the vanilla key is set, which
     * is what the arbiter needs.
     */
    public record Facts(long targetId,
                        boolean targetWanted,
                        boolean targetInReach,
                        boolean targetOneShot,
                        boolean breakPaused,
                        boolean attackLatched,
                        boolean grindInFlight,
                        boolean grindCooling,
                        boolean withinAimCone) {

        public Facts withTargetId(long v) {
            return new Facts(v, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withTargetWanted(boolean v) {
            return new Facts(targetId, v, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withTargetInReach(boolean v) {
            return new Facts(targetId, targetWanted, v, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withTargetOneShot(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, v, breakPaused,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withBreakPaused(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, v,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withAttackLatched(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                v, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withGrindInFlight(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, v, grindCooling, withinAimCone);
        }

        public Facts withGrindCooling(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, v, withinAimCone);
        }

        public Facts withWithinAimCone(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling, v);
        }
    }

    public static long breakAt(Facts f) {
        if (f.targetId() == NO_POS) return NO_POS;
        if (f.breakPaused()) return NO_POS;
        if (f.attackLatched()) return NO_POS;
        if (!f.targetWanted()) return NO_POS;
        if (!f.targetInReach()) return NO_POS;
        if (!f.targetOneShot()) return NO_POS;
        if (!f.withinAimCone()) return NO_POS;
        if (f.grindInFlight()) return NO_POS;
        if (f.grindCooling()) return NO_POS;
        return f.targetId();
    }
}
