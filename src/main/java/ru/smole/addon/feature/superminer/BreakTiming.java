package ru.smole.addon.feature.superminer;

/**
 * Pure classifier for vanilla block-breaking. Given the actual per-tick break
 * delta (as returned by {@code BlockState.calcBlockBreakingDelta}, which vanilla
 * has already divided by 5 when the player is airborne) and whether the player is
 * on the ground, it reconstructs the on-ground delta to pick a {@link BreakTier}
 * and estimates how many ticks the break takes. No Minecraft types.
 */
public final class BreakTiming {

    public static final int MAX_BREAK_TICKS = 1200;

    public record Result(BreakTier tier, int breakTicks) {}

    private BreakTiming() {}

    /**
     * @param actualDelta calcBlockBreakingDelta for the held tool at the target
     *                    (already ÷5 if the player is airborne); ≤ 0 means the
     *                    current tool makes no progress / the block is unbreakable.
     * @param onGround    whether the player is on the ground this tick.
     */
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
