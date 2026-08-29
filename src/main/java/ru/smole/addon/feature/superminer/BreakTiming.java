package ru.smole.addon.feature.superminer;

public final class BreakTiming {

    public static final int MAX_BREAK_TICKS = 1200;

    public record Result(BreakTier tier, int breakTicks) {}

    private BreakTiming() {}

    public static Result classify(float actualDelta, boolean onGround) {
        if (actualDelta <= 0f) {
            return new Result(BreakTier.MULTI_TICK, MAX_BREAK_TICKS);
        }

        float deltaGround = onGround ? actualDelta : actualDelta * 5f;
        BreakTier tier =
            deltaGround >= 5f ? BreakTier.INSTANT :
            deltaGround >= 1f ? BreakTier.INSTANT_GROUND_ONLY :
                                BreakTier.MULTI_TICK;

        int breakTicks = actualDelta >= 1f
            ? 1
            : Math.min(MAX_BREAK_TICKS, (int) Math.ceil(1f / actualDelta));

        return new Result(tier, breakTicks);
    }
}
