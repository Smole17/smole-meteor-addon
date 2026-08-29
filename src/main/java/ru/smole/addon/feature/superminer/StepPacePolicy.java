package ru.smole.addon.feature.superminer;

/**
 * How long the BODY works a layer before it may walk down to the next.
 *
 * <p>{@link StepDownPolicy} established that the body walking off a one-block ledge is a
 * descent no floor permission governs, and paced it with {@code layer-dwell-ticks} — the
 * clock the sinking column already obeys. The clock was the right shape and the wrong
 * input: it is a pure timer, and nothing in it asks whether the layer being left behind was
 * worth staying on.
 *
 * <p><b>Reported 2026-08-22</b>, «слишком активно спускает вниз, хотя может копать массив не
 * спускаясь. Массивов прилично». The session sank thirteen layers in three and a half
 * minutes while every mass-aware brake read fully engaged — {@code depth 21/16 c100%},
 * {@code wh100%}, {@code dsc u1/0 now0} across all 154 windows — because all three of those
 * govern the column and the body was not using the column. One window is the whole story:
 * {@code (down 0 / flat 15)} with {@code dY -1.0 air 0% jmp 0}, a layer lost without a single
 * block broken below the feet. It ended standing at the bottom of its own workings with
 * {@code vol 2311 y[+0..+15]} — one hundred and thirty blocks at its level and two thousand
 * over its head.
 *
 * <p><b>The input is the walk hold, and that was measured rather than assumed.</b>
 * {@code walk-before-descend} already promises this behaviour in as many words — "while a
 * REAL mass (not a lone straggler) at or above your feet sits within this far, the bot walks
 * over and mines it instead of taking the ground out from under itself" — and the bug is
 * that the promise reached {@code DescentDepthPolicy#floorAllowed} and never reached the
 * body. Replaying the reported session's own census over the nineteen windows that actually
 * lost a layer ({@code dY <= -0.9}): the walk hold was engaged on fifteen of them.
 *
 * <p><b>A mass comparison was tried here first and is deliberately not used.</b> Holding
 * while {@code AscentGovernor}'s {@code massHere > massBelow} — the same self-normalising
 * band comparison {@link VerticalChoicePolicy} decides the ascent with — catches five of
 * those nineteen. It is dominated by the floor: in a solid mine the two layers under the
 * feet are always full, so "there is more below than here" is true almost everywhere and the
 * hold releases exactly when the operator wanted it to bite. Adding it beside the walk hold
 * bought one further window, and that window reads {@code massHere 1} — a single block, the
 * lone straggler {@code DigDownPolicy#walkMassHolds} already refuses to trade the ground
 * under the body for. Two inputs for one crumb is not a trade; if a future session shows the
 * walk exclusions writing off a dense level and the body sinking through it, this is the
 * measurement to redo.
 *
 * <p><b>Why this is a scale and not a permission.</b> {@link StepDownPolicy}'s javadoc
 * carries two reverted rounds: gating the body on the depth cap (which holds indefinitely
 * past its limit) produced a miner that "became afraid to step down and worked around it
 * every way it could", and gating the body outright cost {@code ledge 19 fwd 0% -> 14 BPS}
 * against {@code ledge 0 fwd 100% -> 20 BPS}. The walk hold is self-clearing — a mass the
 * body cannot actually reach is written off by the walk exclusions within seconds and the
 * hold lifts on its own — but self-clearing by design is not the same as provably, so the
 * hold may only ever LENGTHEN a clock that still runs out. {@link #MAX_DWELL_MULTIPLE} is
 * that guarantee, and it is why this cannot become the 2026-07-09 {@code
 * descend-nearby-radius} lock.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class StepPacePolicy {

    private StepPacePolicy() {}

    /**
     * The ceiling on the hold, as a multiple of the operator's own {@code layer-dwell-ticks}.
     *
     * <p><b>Stated honestly: this is reasoned from one session, not tuned over many.</b> The
     * reported session lost a layer roughly every five seconds — the three-second dwell plus
     * the couple of seconds it took to open the footing — and the walk hold was engaged in
     * 87% of its windows, so in practice this multiple IS the descent rate in a dense mine:
     * four dwells, twelve seconds at the default sixty, against the observed five. A body
     * that has genuinely run out of level still moves on within those twelve seconds.
     *
     * <p>No second setting. {@code layer-dwell-ticks} already says how long a layer is worth
     * working, and a pace answered by two knobs that do not know about each other is the
     * incoherence {@link ScanBandPolicy} was written to close. An operator who wants a slower
     * descent raises that one knob and this scales with it; one who wants the old behaviour
     * back sets it to zero, which disables the pace here exactly as it does everywhere else.
     */
    public static final int MAX_DWELL_MULTIPLE = 4;

    /**
     * Whether the body must go on working this layer before it may step down into the ring.
     *
     * <p>Feeds {@link StepDownPolicy#mayMineFooting} and {@link StepDownPolicy#mayAdvance} in
     * place of the raw {@code DescentGovernor#dwelling} they used to take, and nothing else.
     * The sinking column keeps the column's pace untouched, and so does the ascent, whose
     * rule-1 hysteresis ({@link VerticalChoicePolicy#choose}) is deliberately keyed to a
     * layer clock this must not lengthen — the reported session already climbed five layers
     * against twenty-nine lost, and suppressing the ascent further would deepen the ratchet
     * this is trying to slow.
     *
     * @param ticksSinceLayerChange ticks since the feet last changed layer —
     *                              {@code DescentGovernor#layerAgeTicks}
     * @param dwellTicks            the configured {@code layer-dwell-ticks}; {@code <= 0}
     *                              disables the brake, here as everywhere else
     * @param columnDwelling        {@code DescentGovernor#dwelling} — the pace the sinking
     *                              column obeys, already carrying the unconditional burst gap
     *                              and the reach-scoped early release
     * @param walkHold              {@code DescentGovernor#walkHeld} — a viable mass at or
     *                              above the feet within {@code walk-before-descend} is
     *                              already refusing the floor on the column's behalf
     */
    public static boolean held(int ticksSinceLayerChange, int dwellTicks,
                               boolean columnDwelling, boolean walkHold) {
        // Never weaker than the column. The column's clock folds in the burst gap and the
        // "layer spent within reach" release, and a body allowed down while the column is
        // still braked would simply be the faster way down — the defect restated.
        if (columnDwelling) return true;
        if (dwellTicks <= 0) return false;
        if (!walkHold) return false;
        return ticksSinceLayerChange < dwellTicks * MAX_DWELL_MULTIPLE;
    }
}
