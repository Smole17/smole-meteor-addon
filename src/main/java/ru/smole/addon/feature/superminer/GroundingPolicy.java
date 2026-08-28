package ru.smole.addon.feature.superminer;

public final class GroundingPolicy {

    private GroundingPolicy() {}

    public enum Action {
        MINE,
        DISMOUNT
    }

    public static final int GRACE_TICKS = 4;

    public static final int DISMOUNT_BUDGET_TICKS = 20;

    public static Action decide(boolean onGround, boolean onClimbable,
                                boolean climbing, int airborneTicks) {
        if (onGround) return Action.MINE;
        if (climbing) return Action.MINE;
        if (!onClimbable) return Action.MINE;
        if (airborneTicks < GRACE_TICKS) return Action.MINE;
        if (airborneTicks >= GRACE_TICKS + DISMOUNT_BUDGET_TICKS) return Action.MINE;
        return Action.DISMOUNT;
    }
}
