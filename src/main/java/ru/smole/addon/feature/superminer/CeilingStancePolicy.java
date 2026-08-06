package ru.smole.addon.feature.superminer;

/**
 * Where the body belongs while the head mines the ceiling — and the words for why it
 * is not going there.
 *
 * <p><b>The bug this exists for.</b> During MINING the body has exactly one driver,
 * {@code MinerStateMachine#tickCreepIntoWall}, and it presses forward only when
 * {@code wallInFront} finds wanted mass along a single ray. {@link CreepProbePolicy}
 * used to refuse overhead mass inside {@code CeilingReachPolicy.OVERHEAD_HORIZ_MAX}
 * (2.0), so the moment the remaining work was the overhang above, the forward key was
 * released and the miner worked it from wherever it happened to stop. That is the
 * reported «стоит и копает медленно», and by the module's own measured law
 * ({@code BPS ~= 20 x fwd%}) a released forward key IS the missing throughput.
 *
 * <p>The bound was the aim rule's, sized so the 3x3 ring of columns overhead stays
 * aimable — its own javadoc derives it from the diagonal neighbour at
 * {@code hypot(1.2, 1.2) = 1.70}. Answering "may I look at it" is not answering "am I
 * under it", and using one constant for both parked the body two blocks short.
 *
 * <p><b>Why a stance and not a bigger creep.</b> Digging down has the same shape and
 * already has the answer: {@code tickDigDownStance} exists because "the creep releases
 * forward and drives nothing at all at exactly the moment the stance matters". Mining
 * up had no counterpart — the ascent asymmetry {@link AscentStepPolicy} opens by
 * naming, applied to the body instead of the feet.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The world probes that
 * find a goal column and test its footing live in {@code MinerStateMachine}, next to
 * the scanner they ask.
 */
public final class CeilingStancePolicy {

    private CeilingStancePolicy() {}

    /**
     * Whether an aim this far off the feet is the stance's business.
     *
     * <p>{@link CreepProbePolicy#OVERHEAD_MIN} rather than a literal 2: "the first
     * layer above the body's own 1x2 slot" is one question and the creep already asks
     * it. This is the reuse that is justified — the same question, one definition —
     * as against the {@code OVERHEAD_HORIZ_MAX} borrow this class exists to undo,
     * where one constant answered two different questions.
     *
     * @param targetDy committed aim block Y minus feet Y
     */
    public static boolean engages(int targetDy) {
        return targetDy >= CreepProbePolicy.OVERHEAD_MIN;
    }

    /**
     * Whether the body already stands under this column — the stop condition, and
     * deliberately a COLUMN test rather than a distance.
     *
     * <p>"Am I under it" is exactly "is it my column". The same correction
     * {@link AimConditioningPolicy#degenerate(int, int, int, int)} made when it
     * replaced a {@code horizDist < 0.8} threshold: "Same column is therefore not an
     * approximation of the old threshold: it is the precise characterisation, and it
     * needs no tuning."
     *
     * <p>Carries no height term on purpose. How high the mass is, is
     * {@link #engages}'s question; keeping the two apart is what stops one constant
     * answering both again.
     */
    public static boolean underneath(int blockX, int blockZ, int feetX, int feetZ) {
        return blockX == feetX && blockZ == feetZ;
    }

    // ------------------------------------------------------------------ state word

    /** {@code creep-into-wall} off, or {@code pause-mining-while-moving} on — the two
     *  settings that stand the creep down, standing the stance down for the same
     *  reasons. */
    public static final String OFF_CFG = "off:cfg";
    /** The committed aim is not overhead: the creep owns this tick, as it always did. */
    public static final String OFF_AIM = "off:aim";
    /** A step carve is committed, so the body belongs to the climb. Two of a carve's
     *  cells sit at {@code feet+2} and would otherwise engage this stance — and the one
     *  in the own column would engage it as {@link #UNDER}, standing the body down at
     *  exactly the moment {@code tickStepHop} needs the creep's forward press to take
     *  off with ("the take-off is correct by construction"). */
    public static final String OFF_CARVE = "off:carve";
    /** Nothing overhead inside the working sector has a column the body could stand in. */
    public static final String OFF_NONE = "off:none";
    /** Already under the goal. The terminal state, and the correct answer — pressing
     *  on from here walks the body out from under the mass it is mining. */
    public static final String UNDER = "under";
    /** A goal the body is not yet under, and the step-down brake refuses the next cell. */
    public static final String OFF_FOOT = "off:foot";
    /** Steering toward the goal. */
    public static final String WALK = "walk";

    /**
     * The live word for the {@code roof} diagnostics token.
     *
     * <p>Every refusal past the trigger leaves a DISTINGUISHABLE mark: a predecessor
     * of the ascent feature was proved dead purely by elimination from an unchanging
     * word, and "bare {@code off} silently meant three different things" is a defect a
     * unit test catches and no in-game session does.
     *
     * <p><b>The order here is the arbitration and must match the driver's</b> — a word
     * naming a guard that did not fire is worse than no word. {@link #UNDER} outranks
     * {@link #OFF_FOOT} because a body already under its goal has nowhere to step.
     *
     * @param enabled     the settings that gate the creep also permit the stance
     * @param aimOverhead {@link #engages} held for this tick's committed aim
     * @param carving     a step carve is committed, so the climb owns the body
     * @param haveGoal    a standable overhead column was found in the sector
     * @param under       {@link #underneath} that goal
     * @param footed      {@code StepDownPolicy.mayAdvance} permits the next cell
     */
    public static String stateWord(boolean enabled, boolean aimOverhead, boolean carving,
                                   boolean haveGoal, boolean under, boolean footed) {
        if (!enabled) return OFF_CFG;
        if (!aimOverhead) return OFF_AIM;
        if (carving) return OFF_CARVE;
        if (!haveGoal) return OFF_NONE;
        if (under) return UNDER;
        if (!footed) return OFF_FOOT;
        return WALK;
    }
}
