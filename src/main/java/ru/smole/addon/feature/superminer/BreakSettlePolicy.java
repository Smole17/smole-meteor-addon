package ru.smole.addon.feature.superminer;

/**
 * The named break must not out-run a head that is on its way to the block.
 *
 * <p><b>The complaint.</b> "Когда он вскапывает блоки под ним или над ним, то не успевает
 * навестись головой" — blocks below and above coming off while the crosshair is still
 * swinging toward them. Measured: the pitch limits are not the cause, the head really does
 * reach -86..+88. The cause is that {@link BreakAimConePolicy} is a CONE. A block enters a
 * 60-degree cone sixty degrees before the crosshair gets there, and at the 220-310 deg/s the
 * glide actually runs that is two to three ticks of warning. The break has always been early
 * by construction; a floor or ceiling block just makes it visible, because a vertical target
 * is the one that needs the whole swing.
 *
 * <p><b>Why this is not simply a tighter cone.</b> A tighter cone refuses on every tick,
 * including the ones where the head is standing still and no amount of waiting would bring the
 * crosshair anywhere — and refusing those is what made 35 degrees cost 29% of the breaks per
 * mining tick. This asks a different question: given how fast the head is ACTUALLY moving right
 * now, will it be on this block within the budget? A block the glide is about to reach waits a
 * tick or two and then breaks under the crosshair, which is what a human looks like. A block
 * the glide is not heading for at all is not this class's problem — that is the cone's, and
 * answering it twice would just be the expensive cone under a better name.
 *
 * <p>The rate is measured rather than configured on purpose: {@code rotation-speed} governs the
 * walking turn, the mining glide is time-based and paced by {@code sweep-speed},
 * {@code max-turn-speed} and the arc it happens to be on, so the only honest source for "how
 * fast is the head moving" is how far it moved last tick.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class BreakSettlePolicy {

    private BreakSettlePolicy() {}

    /**
     * Whether naming this block now would beat the crosshair to it.
     *
     * @param offAxisDeg  degrees between the view vector and the block — {@link
     *                    BreakAimConePolicy#offAxisDeg}
     * @param degPerTick  how far the head actually moved last tick; {@code <= 0} means the head
     *                    is not travelling and this gate stands down
     * @param budgetTicks how many ticks of remaining travel are acceptable; {@code <= 0} is off
     */
    public static boolean outrunsHead(double offAxisDeg, double degPerTick, double budgetTicks) {
        if (budgetTicks <= 0) return false;
        if (degPerTick <= 0) return false;
        return offAxisDeg > budgetTicks * degPerTick;
    }
}
