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
     * {@link BreakerArbiterPolicy#vanillaMayBreak} started guarding the one pair that
     * actually shares a movement window. Their removal is also what lets this decision be
     * taken BEFORE the vanilla key is set.
     *
     * <p>Being taken early is precisely why nothing decided here may release that key: the
     * aim gates in {@code PositionBreaker.drain()} refuse most of what this queues, and they
     * refuse it on the far side of the flying packet. A queue is not a fire.
     *
     * <p>A fourth, {@code withinAimCone}, has gone for a different reason: the aim gates
     * moved into {@code PositionBreaker.drain()}, which runs after the movement packet and so
     * measures from the eye position that packet published. Asking here as well only ever got
     * the literal {@code true}.
     */
    public record Facts(long targetId,
                        boolean targetWanted,
                        boolean targetInReach,
                        boolean targetOneShot,
                        boolean breakPaused,
                        boolean attackLatched,
                        boolean grindInFlight,
                        boolean grindCooling) {

        public Facts withTargetId(long v) {
            return new Facts(v, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling);
        }

        public Facts withTargetWanted(boolean v) {
            return new Facts(targetId, v, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling);
        }

        public Facts withTargetInReach(boolean v) {
            return new Facts(targetId, targetWanted, v, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling);
        }

        public Facts withTargetOneShot(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, v, breakPaused,
                attackLatched, grindInFlight, grindCooling);
        }

        public Facts withBreakPaused(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, v,
                attackLatched, grindInFlight, grindCooling);
        }

        public Facts withAttackLatched(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                v, grindInFlight, grindCooling);
        }

        public Facts withGrindInFlight(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, v, grindCooling);
        }

        public Facts withGrindCooling(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, v);
        }
    }

    public static long breakAt(Facts f) {
        if (f.targetId() == NO_POS) return NO_POS;
        if (f.breakPaused()) return NO_POS;
        if (f.attackLatched()) return NO_POS;
        if (!f.targetWanted()) return NO_POS;
        if (!f.targetInReach()) return NO_POS;
        if (!f.targetOneShot()) return NO_POS;
        if (f.grindInFlight()) return NO_POS;
        if (f.grindCooling()) return NO_POS;
        return f.targetId();
    }
}
