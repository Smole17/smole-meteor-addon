package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import ru.smole.addon.feature.superminer.AscentStepPolicy;
import ru.smole.addon.feature.superminer.BlockEval;
import ru.smole.addon.pathfinder.MovementHelper;

import java.util.function.BooleanSupplier;

/**
 * Whether to climb a layer, and which column to carve to do it.
 *
 * <p>The counterpart of {@link DescentGovernor}, and deliberately the smaller half. Descent
 * needs three brakes because breaking the block underfoot moves the body whether or not
 * anything agreed to it; a climb cannot happen by accident, so what this class needs is a
 * trigger, one frozen column and a deadline.
 *
 * <p><b>Where the mirror stops, and why it has to.</b> The design this was built from called
 * the trigger "{@code computeUpperReachable} with the Y comparison inverted" — count what is
 * at or BELOW the feet where descent counts what is at or above it — and that is wrong, in a
 * way that made the feature completely inert on its first build. The two directions only look
 * symmetric. Everything at or above the feet is work the selectors will actually take, so
 * counting it answers a real question. Everything at or below the feet is dominated by
 * <b>the floor, and the floor is always there</b>: the surface ring under the body is in the
 * scan set, is unconditionally accessible, and is plainly visible from the eye, so an inverted
 * count saturates over its threshold on the first few blocks it walks, on every tick, in every
 * mine that has a mineable floor. {@code ascendNow} could then never return true — the exact
 * dead-trigger outcome both removed predecessors died of. <b>A signal that is always present
 * is not a signal.</b>
 *
 * <p>What is counted instead is the BODY SLOT — the cells at the feet and one above them —
 * so the trigger means "the face at my own working level is worked out", which is what
 * actually justifies climbing. See {@link #computeWorkHereReachable}.
 *
 * <p><b>It holds no decision.</b> The geometry and the trigger arithmetic are
 * {@link AscentStepPolicy}; the jump is {@code ClimbPolicy}; the pace is
 * {@code DescentGovernor#dwelling}. What is left here is the world probes and the memo, which
 * is exactly the split that makes {@code DescentGovernor} untestable and everything it decides
 * tested.
 *
 * <p><b>Why the column is frozen.</b> The head roams the sweep sector while the body creeps
 * along it, so a column read live off the yaw jitters between neighbours and no carve ever
 * finishes — the same reason {@code sweepEndpointId} and {@code frontDrillId} are latched. The
 * step is held as an ABSOLUTE position rather than a direction: the body moves, and a frozen
 * direction re-derived from moved feet names a different cell every time it advances.
 *
 * <p><b>Why there is a deadline.</b> Two reasons, and the second is the one that bites. A
 * commitment nobody can finish would hold the step protection open forever; and
 * {@code MinerStateMachine}'s body-pin watchdog is suspended while a carve is committed —
 * the creep is deliberately pressed into a block that is deliberately not being broken, so the
 * pin fires by construction and would latch the very step the climb needs. Suspending a
 * watchdog is only safe when the thing suspending it cannot last.
 */
public final class AscentGovernor {

    /**
     * The working level counts as worked out at this many reachable blocks in the BODY SLOT —
     * the cells at the feet and one above them. See {@link #computeWorkHereReachable} for why
     * that is the measure and not "everything at or below the feet".
     *
     * <p>Defined AS the descent threshold, not as a literal equal to it: the two are one idea
     * seen from opposite sides — "this layer has nothing left for me here" — and a miner that
     * left a layer downward at one density and upward at another would be describing a rule
     * nobody wrote. What each side counts differs, because the two directions are not
     * symmetric: descent counts everything AT OR ABOVE the feet, which is all of this layer's
     * remaining work, while ascent counts only the two cells of the body slot, which is the
     * part of it the miner can reach without going anywhere. Three still means "thinned to a
     * scatter" in both.
     */
    static final int ASCEND_WORK_HERE_MAX = DescentGovernor.DESCEND_UPPER_THIN_MAX;

    /**
     * Ticks a committed carve has to finish before it is written off.
     *
     * <p>Twice {@code DESCEND_COMMIT_TICKS} because a carve is three breaks where a descent
     * is one, and comfortably past the {@code PIN_WINDOW_TICKS} it suspends — a deadline
     * shorter than the watchdog it silences would make the silence pointless.
     */
    private static final int CARVE_COMMIT_TICKS = 60;

    /**
     * Ticks a written-off column stays refused. Keyed to that column alone: a face the miner
     * could not open says nothing about the one beside it, and a global cooldown would turn
     * one bad column into a dead feature for five seconds at a time.
     */
    private static final int CARVE_COOLDOWN_TICKS = 100;

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final DescentGovernor descent;
    private final MinerDiagnostics diag;
    /** Whether the miner is actually MINING right now. The aim slot, the break gate and the
     *  hop this governor drives are all MINING-only (Tasks 4-6): a carve committed while
     *  WALKING or IDLE could only ever age out, burning a cooldown and an abandon count for
     *  nothing, so the whole decision is gated here rather than re-derived by every future
     *  consumer. Same shape as {@link DescentGovernor}'s own supplier. */
    private final BooleanSupplier mining;

    /** The cell that must NOT break: the step, ahead at feet level. Null when uncommitted. */
    private BlockPos step = null;
    private int commitTicks = 0;

    private BlockPos cooldownColumn = null;
    private int cooldownTicks = 0;

    // Per-tick memos. Every consumer on the tick asks the same question, and one of the
    // answers walks the scan set.
    private Carve carveTick = null;
    private boolean carveValid = false;
    /** The trigger's own half held this tick — the body slot has been worked out — whether or
     *  not a column turned out to be carvable. Exists purely so the `asc` token can tell
     *  "never fired" from "fired and found nowhere to go", which are two different bugs with
     *  two different fixes. */
    private boolean armedTick = false;
    /** The specific silent cause of an {@code off}-family word this tick, named so a bare
     *  {@code off} is never asked to mean four different things at once. See {@link #word}. */
    private String reasonTick = AscentStepPolicy.OFF;
    private int workHereReachableTick = 0;
    private boolean workHereReachableValid = false;

    public AscentGovernor(MinerSettings cfg, BlockScanner scanner, DescentGovernor descent,
                          MinerDiagnostics diag, BooleanSupplier mining) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.descent = descent;
        this.diag = diag;
        this.mining = mining;
    }

    /**
     * A committed carve: the step to spare and the cells to clear.
     *
     * @param step        the block ahead at feet level; breaking it destroys the climb
     * @param landingLow  {@code step.up(1)}
     * @param landingHigh {@code step.up(2)}
     * @param headroom    the cell two above the player's own feet, re-derived every tick
     *                    because it moves with the body
     * @param remaining   how many of the three are still solid
     */
    public record Carve(BlockPos step, BlockPos landingLow, BlockPos landingHigh,
                        BlockPos headroom, int remaining) {

        /** Whether this position is one of the three cells the carve is clearing. */
        public boolean isCarveCell(BlockPos p) {
            return p.equals(landingLow) || p.equals(landingHigh) || p.equals(headroom);
        }
    }

    // ------------------------------------------------------------------- lifecycle

    public void reset() {
        clearCarve();
        cooldownColumn = null;
        cooldownTicks = 0;
        carveValid = workHereReachableValid = false;
        diag.ascState = AscentStepPolicy.OFF;
    }

    /** A teleport invalidates the frozen column completely — it names a cell in a mine we
     *  were just lifted out of. */
    public void onRelocated() {
        reset();
    }

    /** Age the commitment and the cooldown, and prime the decision. Must run before any
     *  decision reads them, next to {@link DescentGovernor#tick()}. */
    public void tick() {
        carveValid = workHereReachableValid = false;
        if (cooldownTicks > 0) cooldownTicks--;

        // A completed climb used to be diagnosed right here, on the tick the feet settled
        // onto the new layer — it never actually fired. compute()'s own dwell veto (reached
        // through carve() below) clears `step` from the very first tick the feet's Y changes
        // AT ALL, because LayerDwellPolicy restarts the layer clock on any change of feet Y
        // and its unconditional BURST_GAP_TICKS gap (12) happens to equal
        // ClimbPolicy.HOP_TICKS (12) — so the carve is gone for essentially the whole flight,
        // not just the landing tick. stillAhead's Y-equality check (below, in compute()) is a
        // second, independent route to the same place: a jump's floored feet Y crosses the
        // layer boundary on the way UP as well as on the way down, well before touchdown. By
        // the time isOnGround() is true again, `step` had already been null for most of the
        // arc. The one place that still has the take-off floor once the carve is gone is the
        // arc itself; the completed-climb count now lives in
        // {@code MinerStateMachine#tickStepHop}, the tick HopArc reports Phase.LANDED.
        if (commitTicks > 0 && --commitTicks == 0) {
            abandon();
        }

        // Prime the memo once per tick (rather than leaving the decision lazy) so the `asc`
        // token reads a stable word regardless of which consumer — the aim chain, the break
        // gate, the creep — happens to ask first this tick. See MinerDiagnostics#ascState for
        // why an unchanging word ACROSS WINDOWS is the failure mode that matters, and note
        // this is the opposite concern: a word that is internally consistent WITHIN one tick.
        carve();
    }

    // --------------------------------------------------------------------- decision

    /** Whether a carve is committed this tick. Equivalent to {@code carve() != null}; kept
     *  under the descent's name so the two halves read alike at the call sites. */
    public boolean ascendNow() {
        return carve() != null;
    }

    /**
     * The carve committed this tick, or {@code null}.
     *
     * <p>Memoized and self-priming, so it is safe to read from any point in the tick: the aim
     * chain, the break gate and the creep all ask it, and making the answer depend on which
     * of them ran first is the kind of ordering coupling this module has already paid for.
     */
    public Carve carve() {
        if (carveValid) return carveTick;
        carveValid = true;
        armedTick = false;
        reasonTick = AscentStepPolicy.OFF;
        carveTick = compute();
        diag.ascState = word();
        return carveTick;
    }

    private Carve compute() {
        // No specific reasonTick here — the one truly uninformative case (word() falls
        // back to the "off" reasonTick was reset to at the top of carve()).
        if (mc.player == null || mc.world == null) return null;
        if (!cfg.climbSteps.get() || !cfg.feetBandGoverns()) {
            reasonTick = AscentStepPolicy.OFF_CFG;
            return null;
        }
        if (!mining.getAsBoolean()) {
            reasonTick = AscentStepPolicy.OFF_STATE;
            return null;
        }
        // No run-up, no climb. The whole take-off correctness argument is that the creep has
        // been pressing the body into the face, so the jump leaves the ground with real
        // horizontal velocity; with the creep switched off — or forbidden outright by
        // pause-mining-while-moving, which bars the forward press while breaking —
        // MinerStateMachine#driveHopKeys' air control alone cannot close the gap and the hop
        // fails deterministically. Committing anyway spends a full CARVE_COMMIT_TICKS
        // deadline, a cooldown and an abandon per attempt to learn that, with the step
        // protected and the body-pin watchdog suspended for the whole of it. Its own word
        // rather than off:cfg's: a setting COMBINATION nobody thought about reads very
        // differently in a session log from a feature somebody deliberately switched off.
        if (!cfg.creepIntoWall.get() || cfg.pauseMiningWhileMoving.get()) {
            reasonTick = AscentStepPolicy.OFF_CREEP;
            return null;
        }

        // The pace, and the incumbent. The dwell is the same brake, on the same clock, that
        // governs the sinking column — one layer, one move, then work it. And a descent
        // decision outranks a climb outright: they cannot both be right, and the depth cap
        // already bounds descent, so letting it win costs nothing.
        //
        // Note the dwell also supplies the anti-elevator hysteresis for free: LayerDwellPolicy
        // restarts the layer clock on ANY change of feet Y, upward included, so a completed
        // climb shuts both the floor and the next climb for the same window.
        //
        // This is also the single most common silent cause: the dwell holds for most of
        // every layer, so `off:dwell` is what a correctly paced, WORKING ascent looks like,
        // not a failure — collapsing it into a bare `off` was the bug a thin layer's
        // healthy pacing was misread as a dead trigger.
        if (descent.dwelling() || descent.descendNow()) {
            reasonTick = AscentStepPolicy.OFF_DWELL;
            clearCarve();
            return null;
        }

        BlockPos feet = mc.player.getBlockPos();

        if (step != null) {
            if (!stillAhead(feet)) {
                // Realignment, not failure: the creep is shoved off the frozen column
                // constantly and routinely as it works the face. Charging a cooldown here
                // would write off a column the miner is still actively working, and it
                // would read in the log as a stream of timeouts on a face that never
                // actually failed. It still gets its OWN word — a drop that left no mark
                // would be indistinguishable from a trigger that never armed, which is
                // exactly the ambiguity every refusal past the trigger has to avoid.
                reasonTick = AscentStepPolicy.OFF_DRIFT;
                dropCarve();
                return null;
            }
            Carve held = probeAt(feet, step);
            if (held != null) return held;
            // Unlike the realignment case above, the column WAS carvable a moment ago and
            // now genuinely is not — a real failure. Charge the cooldown so the miner does
            // not re-commit to the same dead face next tick.
            //
            // Reported as `arm` and not as a word of its own: `arm` means "the trigger held
            // and the column ahead is not carvable", and that is precisely what happened —
            // the trigger held when this column was committed to. Read `arm` alongside a
            // rising `x` as "carve columns keep going uncarvable under me".
            armedTick = true;
            abandon();
            return null;
        }

        BlockPos ahead = feet.offset(Direction.fromHorizontalDegrees(mc.player.getYaw()));
        if (cooldownTicks > 0 && ahead.equals(cooldownColumn)) {
            // Distinct from `arm`: a column written off a moment ago and a column that was
            // never carvable to begin with are two different diagnoses, and reading them
            // both as the same word is what let a written-off face look identical to one
            // that had simply never been tried.
            reasonTick = AscentStepPolicy.COOL;
            return null;
        }
        Carve fresh = probeAt(feet, ahead);
        // Recorded before the decision, not after it: a trigger that holds and finds nowhere
        // to climb has to be distinguishable in the log from one that never held at all.
        armedTick = workHereReachable() <= ASCEND_WORK_HERE_MAX;
        // ...and so does the other half. This is the term that dominates a healthy session —
        // the body slot is full whenever there is a face in front of the miner — so leaving
        // it to fall through to a bare `off` would hand the next reader the one word the
        // vocabulary reserves for "no player/world" and let it stand for "working normally".
        if (!armedTick) reasonTick = AscentStepPolicy.OFF_WORK;
        if (!AscentStepPolicy.ascendNow(workHereReachable(), ASCEND_WORK_HERE_MAX, fresh != null)) {
            return null;
        }
        step = ahead;
        commitTicks = CARVE_COMMIT_TICKS;
        return fresh;
    }

    /** Whether the frozen step is still the cell dead ahead at feet level. The body creeps
     *  and is shoved; once it is not, the commitment names a cell the climb cannot use.
     *  The decision itself is {@link AscentStepPolicy#stillAhead}; this only measures. */
    private boolean stillAhead(BlockPos feet) {
        return AscentStepPolicy.stillAhead(step.getX() - feet.getX(),
            step.getY() - feet.getY(), step.getZ() - feet.getZ());
    }

    /** Build the carve for an absolute step cell, or {@code null} if this column cannot be
     *  opened. */
    private Carve probeAt(BlockPos feet, BlockPos stepCell) {
        boolean stepSolid = !MovementHelper.canWalkThrough(mc.world, stepCell);
        AscentStepPolicy.Cell low = classify(stepCell.up(1));
        AscentStepPolicy.Cell high = classify(stepCell.up(2));
        AscentStepPolicy.Cell head = classify(feet.up(2));
        if (!AscentStepPolicy.carvable(stepSolid, low, high, head)) return null;
        return new Carve(stepCell, stepCell.up(1), stepCell.up(2), feet.up(2),
            AscentStepPolicy.remaining(low, high, head));
    }

    /**
     * What stands in a cell.
     *
     * <p>Passability, not {@code isAir} — a torch in the column is not a wall. And
     * {@link BlockScanner#wantedAt} rather than set membership: the set is a throttled
     * snapshot of a banded sphere and says no to plenty of blocks the gate would happily
     * break, so classifying from it would write off columns that are perfectly open.
     */
    private AscentStepPolicy.Cell classify(BlockPos p) {
        if (MovementHelper.canWalkThrough(mc.world, p)) return AscentStepPolicy.Cell.CLEAR;
        return scanner.wantedAt(p) ? AscentStepPolicy.Cell.WANTED : AscentStepPolicy.Cell.BLOCKED;
    }

    /**
     * Reachable, still-mineable, in-list blocks in the BODY SLOT — the two cells at the feet
     * and one above them — saturating at the threshold, because every caller only compares it
     * against the bound and a full layer would otherwise cost a reach check per block.
     *
     * <p><b>Why this is not "at or below the feet", which is the naive mirror of
     * {@code DescentGovernor#computeUpperReachable} and is what this counted first.</b> The two
     * directions look symmetric and are not. Everything at or above the feet is work the
     * selectors will actually take, so counting it answers "is there anything left up here".
     * Everything at or BELOW the feet is dominated by the floor — and <b>the floor is always
     * there</b>. The surface ring at {@code feet - 1} around the body is in the scan set, is
     * unconditionally {@code accessible} ({@code BlockScanner#isBlockAccessible} passes any
     * {@code heightDiff <= 2}, which every below-feet block satisfies) and is plainly visible
     * from the eye, so the count saturated above the threshold within the first handful of
     * loop iterations on every tick of every mine with a mineable floor. Past sessions read
     * {@code shape dy 8/2/1/0} — three quarters of the harvest below the feet. The trigger
     * could never arm, which is the exact dead-trigger outcome both removed predecessors died
     * of. A signal that is always present is not a signal.
     *
     * <p>So count the body slot instead, and the measurement means something a climb can be
     * justified by: <i>the face at my own working level is worked out</i>. In a dense wall the
     * slot is full and no ascent arms — correct, mine the wall. When the slot has been eaten
     * through while mass remains at {@code +2}/{@code +3} — the {@code shape dy 0/0/0/N}
     * situation {@code CreepProbePolicy} was written for — it arms, which is the moment
     * climbing is the right move.
     *
     * <p>Everything else in the loop is deliberately identical to the descent's count, down to
     * the saturation: same range test, same {@code evalAt}, same air/hardness/breakDelta
     * rejections, same accessibility and eye-reach gates. The duplication is the point — the
     * two halves are meant to answer the same shape of question — and it is human-ruled to
     * stand.
     */
    private int workHereReachable() {
        if (workHereReachableValid) return workHereReachableTick;
        workHereReachableValid = true;
        workHereReachableTick = computeWorkHereReachable();
        return workHereReachableTick;
    }

    private int computeWorkHereReachable() {
        if (mc.player == null || mc.world == null || scanner.isEmpty()) return 0;
        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = cfg.range.get() * cfg.range.get();

        int n = 0;
        for (BlockPos pos : scanner.blocks) {
            int dy = pos.getY() - playerPos.getY();
            if (dy != 0 && dy != 1) continue;            // the body slot, and nothing else
            if (eyePos.squaredDistanceTo(Vec3d.ofCenter(pos)) > rangeSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f) continue;
            if (!e.accessible || !scanner.reachableFromEye(pos)) continue;
            if (++n > ASCEND_WORK_HERE_MAX) return n;   // saturate; nobody needs the rest
        }
        return n;
    }

    // ------------------------------------------------------------------ bookkeeping

    /**
     * The body could not make the climb — write the column off now instead of at the deadline.
     *
     * <p>The one failure this governor cannot see for itself. Everything else it writes off is
     * a fact about the WORLD, which it probes: the column stopped being carvable, or nobody
     * finished it in time. This is a fact about the BODY, held by {@code MinerStateMachine}'s
     * {@code HopArc}: the carve is complete and correct — {@code remaining 0}, all three cells
     * open, the step standing — and {@link ru.smole.addon.feature.superminer.ClimbPolicy}
     * still refuses another take-off because the arcs already spent at this destination hit
     * {@code MAX_HOP_ATTEMPTS}.
     *
     * <p>Left unsaid, the carve holds its full {@code CARVE_COMMIT_TICKS}: three seconds with
     * the step protected against a break gate that would otherwise clear it, the body pressed
     * into a block that will not break, and {@code bodyPin} held reset every tick — the
     * "pushing forward, going nowhere" watchdog switched off during the one situation that
     * guarantees exactly that.
     */
    public void hopWrittenOff() {
        abandon();
    }

    /** Write a column off: it was committed and genuinely stopped being carvable, its
     *  deadline ran out, or the body failed the climb ({@link #hopWrittenOff}). Charges the
     *  cooldown and counts an abandon — the real failure paths, as opposed to
     *  {@link #dropCarve}'s routine realignment. */
    private void abandon() {
        if (step != null) {
            cooldownColumn = step;
            cooldownTicks = CARVE_COOLDOWN_TICKS;
            diag.ascAbandons++;
        }
        clearCarve();
    }

    /** Drop a stale commitment quietly: the creep re-aligned off the frozen column, which
     *  is routine, not a failure. No cooldown, no abandon count — see the call site in
     *  {@link #compute}. */
    private void dropCarve() {
        clearCarve();
    }

    private void clearCarve() {
        step = null;
        commitTicks = 0;
    }

    /**
     * The live state word for the {@code asc} token. See {@link MinerDiagnostics#ascState}.
     *
     * <p>The full vocabulary, eleven words: {@code off} (no player/world yet — the only
     * genuinely uninformative case), {@code off:cfg} (the setting is off, or the feet band
     * does not govern), {@code off:state} (not MINING), {@code off:dwell} (the descent/dwell
     * veto is holding — what a correctly paced, WORKING ascent looks like for most of every
     * layer), {@code off:creep} (the forward creep is not running, so there is no run-up to
     * jump with), {@code off:work} (the body slot still has work in it — the term that
     * dominates a healthy session), {@code off:drift} (the body left its own frozen column and
     * the commitment was realigned away), {@code cool} (the column ahead is inside its
     * post-abandon cooldown), {@code arm} (the trigger fired and the column ahead is genuinely
     * not carvable), {@code c n/3} (carving, n of 3 cells still solid) and {@code hop} (the
     * carve is done; only the jump is left).
     *
     * <p>The mapping itself is {@link AscentStepPolicy#stateWord} and is unit-tested there —
     * a bare {@code off} standing for three different live paths at once is exactly the class
     * of defect a test over this catches and no in-game session does.
     */
    private String word() {
        return AscentStepPolicy.stateWord(carveTick != null,
            carveTick == null ? 0 : carveTick.remaining(), armedTick, reasonTick);
    }
}
