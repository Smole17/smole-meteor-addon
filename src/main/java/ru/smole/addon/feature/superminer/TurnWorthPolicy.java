package ru.smole.addon.feature.superminer;

/**
 * How hard a bargain the sweep drives on any given turn.
 *
 * <p>{@link SweepPassPolicy#MIN_TURN_VALUE} says what a pass has to be worth before the
 * head will make the swing. Applying that number as written would answer one tell with
 * another: a miner that refuses at exactly 0.038 every single time has a boundary anybody
 * can measure by watching it, which is the same kind of evidence as a miner that cleans
 * out every last block. A player's own bar moves — sometimes you go back for the odd
 * block, sometimes you walk past it — and that inconsistency is the point.
 *
 * <p>So the floor is drawn per pick from a band around the base value.
 *
 * <p><b>The band is deliberately narrow.</b> The cases the veto has to separate sit
 * within about fifteen per cent of each other — one block at twenty degrees is worth
 * 0.0435, three blocks at sixty are worth 0.035 — so a wide spread would not add chaos,
 * it would dissolve the rule and hand the decision to the die. At {@link #JITTER} the
 * floor spans 0.029 to 0.048: a dense pass is always taken, a lone far straggler is
 * always left, and only the genuinely marginal cases go either way.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the caller supplies the
 * random draw, so the policy itself is deterministic.
 */
public final class TurnWorthPolicy {

    private TurnWorthPolicy() {}

    /** Half-width of the band, as a fraction of the base value. */
    public static final float JITTER = 0.25f;

    /**
     * The floor to judge this pick against.
     *
     * @param base      the centre of the band, normally {@link SweepPassPolicy#MIN_TURN_VALUE}
     * @param jitter    half-width as a fraction of {@code base}; 0 returns the base
     * @param random01  a uniform draw in [0, 1)
     * @return the floor, never negative — a negative floor would silently switch the veto
     *         off rather than loosen it
     */
    public static float floor(float base, float jitter, double random01) {
        double r = (random01 * 2.0 - 1.0) * jitter;
        return (float) Math.max(0.0, base * (1.0 + r));
    }
}
