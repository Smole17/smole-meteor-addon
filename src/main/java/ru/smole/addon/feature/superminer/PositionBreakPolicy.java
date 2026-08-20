package ru.smole.addon.feature.superminer;

/**
 * Whether this tick may break the committed target by NAMING it, rather than waiting for the
 * crosshair to arrive on it.
 *
 * <h2>Why the question exists</h2>
 *
 * <p>Vanilla breaks {@code mc.hitResult} and nothing else — {@code Minecraft.continueAttack}
 * calls {@code continueDestroyBlock} with the crosshair's block or calls
 * {@code stopDestroyBlock}. So throughput is capped by crosshair ARRIVALS, and nothing about
 * breaking is involved at all. Measured over 238 seconds of a Sweep session: <b>0.393 breaks
 * per MINING tick</b> against a ceiling of 1.000, and the missing 0.607 is the aperture:
 *
 * <pre>
 *   22.0%  vanilla's post-break window (destroyDelay counting down)
 *   17.9%  head still in flight — the crosshair is between blocks
 *   10.5%  crosshair on air
 *    6.8%  crosshair on a block outside the mine set (protected geometry the sweep crosses)
 *    3.6%  crosshair on floor the vertical brakes are sparing
 * </pre>
 *
 * <p>{@code MultiPlayerGameMode.startDestroyBlock} reads none of these, and — the fact this
 * whole design rests on — <b>never reads {@code destroyDelay}</b> (verified against the 26.2
 * bytecode; see {@code IMultiPlayerGameModeAccessor}). One call a tick on a fresh position
 * that the tool one-shots is one block a tick, which is exactly 20 BPS, and it leaves the
 * head free to stay as slow and as human as the operator wants.
 *
 * <h2>Why it is not simply "always yes"</h2>
 *
 * <p>Five of the refusals below cost throughput on purpose, and each is a packet shape
 * rather than a preference:
 *
 * <ul>
 *   <li><b>A block the tool does not one-shot.</b> {@code startDestroyBlock} then sets
 *       {@code isDestroying}/{@code destroyBlockPos} and returns without breaking anything.
 *       The vanilla key driver owns that state and the next crosshair move aborts it — a
 *       start/abort churn that never lands a block. Grinding stays vanilla's, and its
 *       cadence is not ours to raise either: Grim's {@code FastBreak} wants ≥275 ms between
 *       START/FINISH pairs, which is very nearly the five ticks vanilla already spends.</li>
 *   <li><b>A grind already in flight.</b> {@code startDestroyBlock} at a different position
 *       opens with {@code ABORT_DESTROY_BLOCK} at {@code destroyBlockPos}, discarding every
 *       tick already paid into it.</li>
 *   <li><b>A tick vanilla will break on anyway.</b> Two breaks in one tick is what Grim's
 *       {@code MultiBreak} keys on, and the second buys nothing: one per tick already IS the
 *       ceiling.</li>
 *   <li><b>The vanilla attack latch.</b> A screen is open or {@code attackCooldown} is
 *       pending — states in which no client breaks a block. See {@link AttackLatchPolicy}.</li>
 *   <li><b>{@code pause-mining-while-moving}.</b> The operator asked for no mining; that is
 *       an instruction, not an optimisation to trade away.</li>
 * </ul>
 *
 * <p><b>The stand-off after a grind is the one input that was missing.</b> This class
 * originally had no {@code cooling} term at all, on the reasoning that the ticks reading
 * {@code dly} are the largest single block of throughput a named break recovers and refusing
 * on them would recover none of it. The throughput arithmetic was right and the conclusion
 * was wrong: {@code startDestroyBlock} not reading {@code destroyDelay} is exactly what lets
 * this driver put a START one tick after a grind finished, where no vanilla client can, and
 * Grim's {@code FastBreak} — armed in a stock install, unlike {@code MultiBreak} — has no
 * decay term below 275 ms, so those STARTs accumulate until they flag. Simulated against the
 * ported check, one named break a tick after each grind finish flags on the sixth grind.
 *
 * <p>So {@code grindCooling} withholds for the 300 ms vanilla itself spends, and nothing
 * longer. It costs 4.4% of mining ticks on this mine — the whole of {@code dly}, measured —
 * and it costs nothing at all on the one-shot stream this driver exists for, because a
 * one-shot break emits no {@code FINISHED_DIGGING} and {@code FastBreak} never sees it. See
 * {@link FastBreakCooldownPolicy}.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the caller reads the vanilla
 * facts through {@code IMultiPlayerGameModeAccessor}.
 */
public final class PositionBreakPolicy {

    private PositionBreakPolicy() {}

    /** No position — this tick names nothing. */
    public static final long NO_POS = Long.MIN_VALUE;

    /**
     * Everything the decision needs, as packed positions and vanilla state.
     *
     * @param targetId              the committed target, {@code BlockPos.asLong()}, or
     *                              {@link #NO_POS}
     * @param targetWanted          in the mine set, not excluded, and not a block a vertical
     *                              brake or a committed ascent carve is sparing
     * @param targetInReach         within the module's configured reach of the eye
     * @param targetOneShot         {@code getDestroyProgress(target) >= 1} with the held tool
     * @param breakPaused           {@code pause-mining-while-moving} is suppressing mining
     * @param attackLatched         {@link AttackLatchPolicy#mustReleaseAttack} says hold up
     * @param grindInFlight         {@code MultiPlayerGameMode.isDestroying()}
     * @param vanillaBreaksThisTick the key is down, the crosshair is on a wanted block that
     *                              one-shots, and vanilla is not inside its post-break window
     * @param grindCooling          fewer than 300 ms since vanilla last ground a block out —
     *                              see {@link FastBreakCooldownPolicy}
     * @param multiBreak            the operator turned {@code multi-break} on, spending the
     *                              tick vanilla is already breaking on
     * @param sameAsVanillaTarget   the committed target IS the block under the crosshair
     */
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

    /**
     * The position to name in a digging packet this tick, or {@link #NO_POS}.
     *
     * <p>Every refusal alone yields {@link #NO_POS}, so the order below is unobservable and
     * cannot become load-bearing. One term is no longer a refusal on its own:
     * {@code vanillaBreaksThisTick} is answered by {@code multiBreak}, which is the whole of
     * what that setting buys. {@code sameAsVanillaTarget} is not answerable by anything.
     */
    public static long breakAt(Facts f) {
        if (f.targetId() == NO_POS) return NO_POS;
        if (f.breakPaused()) return NO_POS;
        if (f.attackLatched()) return NO_POS;
        if (!f.targetWanted()) return NO_POS;
        if (!f.targetInReach()) return NO_POS;
        if (!f.targetOneShot()) return NO_POS;
        // Where the head is pointing, not where the pass would like to reach. The break is
        // what waits for the glide; the glide is never bent onto the break. See
        // BreakAimConePolicy.
        if (!f.withinAimCone()) return NO_POS;
        if (f.grindInFlight()) return NO_POS;
        // Never the block vanilla is taking: that is a START for a position Grim has already
        // emptied in its world copy, i.e. AirLiquidBreak, which is armed in a stock install.
        // multi-break does not reach this one.
        if (f.sameAsVanillaTarget()) return NO_POS;
        if (!f.multiBreak() && f.vanillaBreaksThisTick()) return NO_POS;
        if (f.grindCooling()) return NO_POS;
        return f.targetId();
    }
}
