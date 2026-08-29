package ru.smole.addon.feature.superminer;

public final class PositionBreakPolicy {

    private PositionBreakPolicy() {}

    public static final long NO_POS = Long.MIN_VALUE;

    public record Facts(long targetId,
                        boolean targetWanted,
                        boolean targetInReach,
                        boolean targetOneShot,
                        boolean breakPaused,
                        boolean attackLatched,
                        boolean grindInFlight,
                        boolean vanillaBreaksThisTick,
                        boolean grindCooling,
                        boolean multiBreak,
                        boolean sameAsVanillaTarget,
                        boolean withinAimCone) {

        public Facts withTargetId(long v) {
            return new Facts(v, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, vanillaBreaksThisTick, grindCooling, multiBreak, sameAsVanillaTarget, withinAimCone);
        }

        public Facts withTargetWanted(boolean v) {
            return new Facts(targetId, v, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, vanillaBreaksThisTick, grindCooling, multiBreak, sameAsVanillaTarget, withinAimCone);
        }

        public Facts withTargetInReach(boolean v) {
            return new Facts(targetId, targetWanted, v, targetOneShot, breakPaused,
                attackLatched, grindInFlight, vanillaBreaksThisTick, grindCooling, multiBreak, sameAsVanillaTarget, withinAimCone);
        }

        public Facts withTargetOneShot(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, v, breakPaused,
                attackLatched, grindInFlight, vanillaBreaksThisTick, grindCooling, multiBreak, sameAsVanillaTarget, withinAimCone);
        }

        public Facts withBreakPaused(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, v,
                attackLatched, grindInFlight, vanillaBreaksThisTick, grindCooling, multiBreak, sameAsVanillaTarget, withinAimCone);
        }

        public Facts withAttackLatched(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                v, grindInFlight, vanillaBreaksThisTick, grindCooling, multiBreak, sameAsVanillaTarget, withinAimCone);
        }

        public Facts withGrindInFlight(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, v, vanillaBreaksThisTick, grindCooling, multiBreak, sameAsVanillaTarget, withinAimCone);
        }

        public Facts withVanillaBreaksThisTick(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, v, grindCooling, multiBreak, sameAsVanillaTarget, withinAimCone);
        }

        public Facts withMultiBreak(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, vanillaBreaksThisTick, grindCooling, v,
                sameAsVanillaTarget, withinAimCone);
        }

        public Facts withSameAsVanillaTarget(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, vanillaBreaksThisTick, grindCooling, multiBreak, v, withinAimCone);
        }

        public Facts withWithinAimCone(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, vanillaBreaksThisTick, grindCooling, multiBreak,
                sameAsVanillaTarget, v);
        }

        public Facts withGrindCooling(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, vanillaBreaksThisTick, v, multiBreak,
                sameAsVanillaTarget, withinAimCone);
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
        if (f.sameAsVanillaTarget()) return NO_POS;
        if (!f.multiBreak() && f.vanillaBreaksThisTick()) return NO_POS;
        if (f.grindCooling()) return NO_POS;
        return f.targetId();
    }
}
