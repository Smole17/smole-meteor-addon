package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import ru.smole.addon.feature.superminer.AscentStepPolicy;
import ru.smole.addon.feature.superminer.BlockEval;
import ru.smole.addon.feature.superminer.ClimbPolicy;
import ru.smole.addon.pathfinder.MovementHelper;

import java.util.function.BooleanSupplier;

/**
 * Whether to climb a layer, and which column to carve to do it.
 *
 * <p>The mirror of {@link DescentGovernor}, and deliberately the smaller half. Descent needs
 * three brakes because breaking the block underfoot moves the body whether or not anything
 * agreed to it; a climb cannot happen by accident, so what this class needs is a trigger, one
 * frozen column and a deadline.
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
     * The layer counts as thinned out at this many reachable blocks at or below the feet.
     *
     * <p>Defined AS the descent threshold, not as a literal equal to it: the two are one
     * decision seen from opposite sides ("this layer is a scatter, leave it"), and a miner
     * that left a layer downward at one density and upward at another would be describing a
     * rule nobody wrote.
     */
    static final int ASCEND_LOWER_THIN_MAX = DescentGovernor.DESCEND_UPPER_THIN_MAX;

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
    /** The trigger's own half held this tick — the layer at and below the feet has thinned
     *  out — whether or not a column turned out to be carvable. Exists purely so the `asc`
     *  token can tell "never fired" from "fired and found nowhere to go", which are two
     *  different bugs with two different fixes. */
    private boolean armedTick = false;
    /** The specific silent cause of an {@code off}-family word this tick, named so a bare
     *  {@code off} is never asked to mean four different things at once. See {@link #word}. */
    private String reasonTick = "off";
    private int lowerReachableTick = 0;
    private boolean lowerReachableValid = false;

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
        carveValid = lowerReachableValid = false;
        diag.ascState = "off";
    }

    /** A teleport invalidates the frozen column completely — it names a cell in a mine we
     *  were just lifted out of. */
    public void onRelocated() {
        reset();
    }

    /** Age the commitment and the cooldown, notice a completed climb, and prime the
     *  decision. Must run before any decision reads them, next to
     *  {@link DescentGovernor#tick()}. */
    public void tick() {
        carveValid = lowerReachableValid = false;
        if (cooldownTicks > 0) cooldownTicks--;

        // A climb is finished once the feet have SETTLED on the new layer, not the moment
        // they first rise above it: a vanilla jump raises getBlockPos().getY() for several
        // ticks of the arc, including a jump that bounces off the un-carved face and lands
        // back where it started, so mid-air feet Y alone cannot tell a gained layer from a
        // failed hop. isOnGround is load-bearing for exactly that reason. hopLanded is
        // borrowed from ClimbPolicy — the same test HopArc uses to notice a landed hop —
        // rather than re-derived, so "gained a layer" means the same thing everywhere it
        // is asked.
        if (step != null && mc.player != null && mc.player.isOnGround()
                && ClimbPolicy.hopLanded(step.getY(), mc.player.getBlockPos().getY())) {
            diag.ascClimbs++;
            clearCarve();
        } else if (commitTicks > 0 && --commitTicks == 0) {
            abandon();
        }

        // Prime the memo once per tick, AFTER the ageing above (not before it): compute()'s
        // held-column branch treats a step whose Y no longer matches the feet as stale and
        // drops it, which is exactly what a just-landed climb looks like from here too — if
        // this ran before the completed-climb check above, it would clear `step` first and
        // the check above would find nothing to report, silently eating every climb. Priming
        // here (rather than leaving the decision lazy) is what makes AscentGovernor a
        // decision-maker with a stable per-tick answer instead of a lazy oracle whose state
        // word depends on whether a consumer happened to ask — see MinerDiagnostics#ascState
        // for why an unchanging word across windows is exactly the failure mode this guards.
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
        reasonTick = "off";
        carveTick = compute();
        diag.ascState = word();
        return carveTick;
    }

    private Carve compute() {
        // No specific reasonTick here — the one truly uninformative case (word() falls
        // back to the "off" reasonTick was reset to at the top of carve()).
        if (mc.player == null || mc.world == null) return null;
        if (!cfg.climbSteps.get() || !cfg.feetBandGoverns()) {
            reasonTick = "off:cfg";
            return null;
        }
        if (!mining.getAsBoolean()) {
            reasonTick = "off:state";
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
            reasonTick = "off:dwell";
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
                // actually failed.
                dropCarve();
                return null;
            }
            Carve held = probeAt(feet, step);
            if (held != null) return held;
            // Unlike the realignment case above, the column WAS carvable a moment ago and
            // now genuinely is not — a real failure. Charge the cooldown so the miner does
            // not re-commit to the same dead face next tick.
            abandon();
            return null;
        }

        BlockPos ahead = feet.offset(Direction.fromHorizontalDegrees(mc.player.getYaw()));
        if (cooldownTicks > 0 && ahead.equals(cooldownColumn)) {
            // Distinct from `arm`: a column written off a moment ago and a column that was
            // never carvable to begin with are two different diagnoses, and reading them
            // both as the same word is what let a written-off face look identical to one
            // that had simply never been tried.
            reasonTick = "cool";
            return null;
        }
        Carve fresh = probeAt(feet, ahead);
        // Recorded before the decision, not after it: a trigger that holds and finds nowhere
        // to climb has to be distinguishable in the log from one that never held at all.
        armedTick = lowerReachable() <= ASCEND_LOWER_THIN_MAX;
        if (!AscentStepPolicy.ascendNow(lowerReachable(), ASCEND_LOWER_THIN_MAX, fresh != null)) {
            return null;
        }
        step = ahead;
        commitTicks = CARVE_COMMIT_TICKS;
        return fresh;
    }

    /** Whether the frozen step is still the cell dead ahead at feet level. The body creeps
     *  and is shoved; once it is not, the commitment names a cell the climb cannot use. */
    private boolean stillAhead(BlockPos feet) {
        if (step.getY() != feet.getY()) return false;
        return Math.abs(step.getX() - feet.getX()) + Math.abs(step.getZ() - feet.getZ()) == 1;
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
     * Reachable, still-mineable, in-list blocks at or BELOW the feet, saturating at the
     * threshold — the exact mirror of {@code DescentGovernor#computeUpperReachable}, down to
     * the saturation, because every caller only compares it against the bound and a full
     * layer would otherwise cost a reach check per block.
     *
     * <p>The feet layer counts here and in the upper count both. That overlap is deliberate
     * and harmless: the two triggers are separated by their second terms and by the explicit
     * descent-wins test above, not by the boundary.
     */
    private int lowerReachable() {
        if (lowerReachableValid) return lowerReachableTick;
        lowerReachableValid = true;
        lowerReachableTick = computeLowerReachable();
        return lowerReachableTick;
    }

    private int computeLowerReachable() {
        if (mc.player == null || mc.world == null || scanner.isEmpty()) return 0;
        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = cfg.range.get() * cfg.range.get();

        int n = 0;
        for (BlockPos pos : scanner.blocks) {
            if (pos.getY() > playerPos.getY()) continue;
            if (eyePos.squaredDistanceTo(Vec3d.ofCenter(pos)) > rangeSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f) continue;
            if (!e.accessible || !scanner.reachableFromEye(pos)) continue;
            if (++n > ASCEND_LOWER_THIN_MAX) return n;   // saturate; nobody needs the rest
        }
        return n;
    }

    // ------------------------------------------------------------------ bookkeeping

    /** Write a column off: it was committed and genuinely stopped being carvable, or its
     *  deadline ran out. Charges the cooldown and counts an abandon — the two real failure
     *  paths, as opposed to {@link #dropCarve}'s routine realignment. */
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
     * <p>One of: {@code off} (no player/world yet — the only genuinely uninformative case),
     * {@code off:cfg} (the setting is off, or the feet band does not govern), {@code
     * off:state} (not MINING), {@code off:dwell} (the descent/dwell veto is holding — what a
     * correctly paced, WORKING ascent looks like for most of every layer), {@code cool} (the
     * column ahead is inside its post-abandon cooldown), {@code arm} (the trigger fired and
     * the column ahead is genuinely not carvable), {@code c n/3} (carving, n of 3 cells still
     * solid) or {@code hop} (the carve is done; only the jump is left).
     */
    private String word() {
        if (carveTick != null) {
            return carveTick.remaining() == 0 ? "hop" : "c " + carveTick.remaining() + "/"
                + AscentStepPolicy.CARVE_CELLS;
        }
        return armedTick ? "arm" : reasonTick;
    }
}
