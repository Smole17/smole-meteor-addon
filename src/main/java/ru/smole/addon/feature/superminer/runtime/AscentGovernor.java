package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import ru.smole.addon.feature.superminer.AscentRoutePolicy;
import ru.smole.addon.feature.superminer.LadderRoutePolicy;
import ru.smole.addon.feature.superminer.AscentStepPolicy;
import ru.smole.addon.feature.superminer.VerticalChoicePolicy;
import ru.smole.addon.pathfinder.MovementHelper;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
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
 * mine that has a mineable floor. {@code AscentStepPolicy#ascendNow (removed)} could then never
 * return true — the exact dead-trigger outcome both removed predecessors died of. <b>A signal
 * that is always present is not a signal.</b>
 *
 * <p>What shipped instead counted the BODY SLOT — the cells at the feet and one above them —
 * against a fixed threshold, so the trigger meant "the face at my own working level is worked
 * out". That never fired either: a mine's tunnel walls saturate the count on the fourth block
 * of the loop, every tick, forever — the defect this class was rewritten to fix. Since
 * 2026-08-06 there is no threshold to saturate against: {@link #measureMass} still counts that
 * same body slot, now as one of three bands (also above and below it), and
 * {@link VerticalChoicePolicy#choose} decides by comparing the three instead of testing one
 * against a constant.
 *
 * <p><b>It holds no decision.</b> The decision is {@link VerticalChoicePolicy}'s; the carve
 * geometry is {@link AscentStepPolicy}'s; which of the four candidate routes wins is
 * {@link AscentRoutePolicy}'s; the jump is {@code ClimbPolicy}; the pace is
 * {@code DescentGovernor#dwelling}. What is left here is the world probes and the memo —
 * {@link #measureMass} for the measurement, {@link #probeAt} for feasibility, classifying each
 * candidate for {@link AscentRoutePolicy#bestRoute} — which is exactly the split that makes
 * {@code DescentGovernor} untestable and everything it decides tested.
 *
 * <p><b>Why the column is frozen.</b> The head roams the sweep sector while the body creeps
 * along it, so a column read live off the yaw jitters between neighbours and no carve ever
 * finishes — the same reason {@code sweepEndpointId} and {@code frontDrillId} are latched. The
 * step is held as an ABSOLUTE position rather than a direction: the body moves, and a frozen
 * direction re-derived from moved feet names a different cell every time it advances.
 * Since 2026-08-06 the frozen column is also <em>chosen</em> rather than assumed: all four
 * orthogonal neighbours are probed and the cheapest route wins, so an already-standing step with
 * clear cells over it is climbed for no breaks at all. {@link AscentStepPolicy#stillAhead} already
 * accepted any orthogonal neighbour, so nothing about the commitment had to change.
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

    /**
     * Layers in each prospect band: {@code +2..+3} above, {@code 0..+1} here, {@code -1..-2}
     * below.
     *
     * <p><b>Equal thickness in every direction is the entire self-normalisation argument.</b> A
     * uniform wall lands in all three bands equally and the comparison ties, so the body stays and
     * mines — which is why this decision needs no threshold and therefore cannot saturate. Bands
     * of unequal thickness would put a constant bias in the comparison and reintroduce exactly
     * the failure mode ({@code descend-nearby-radius}, and both dead ascent triggers) that
     * comparing instead of thresholding exists to escape.
     *
     * <p>Two fits inside the free-Sweep scan band in both directions
     * ({@code BlockScanner.BAND_ABOVE} and {@code BAND_BELOW} are both 3), so nothing about the
     * scan has to change.
     */
    private static final int BAND_LAYERS = 2;

    /** How far up a climbable column is followed before the probe gives up. A shaft taller than
     *  this is still climbed — the commitment simply re-probes from the new feet each layer. */
    private static final int LADDER_MAX_RISE = 8;

    private final Minecraft mc = Minecraft.getInstance();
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

    /**
     * Per-column cooldown ledger: {@link BlockPos#asLong} to ticks remaining. Keyed per
     * column, not held as a single slot, so that abandoning one candidate cannot overwrite —
     * and so immediately re-arm — the cooldown on another; see {@link #CARVE_COOLDOWN_TICKS}
     * for the promise this keeps. Aged by one tick per tick in {@link #tick} via
     * {@link #ageCooldowns}, which drops entries once they reach zero so the map cannot grow
     * across a session; cleared in {@link #reset}.
     */
    private final Map<Long, Integer> cooldowns = new HashMap<>();

    // Per-tick memos. Every consumer on the tick asks the same question, and one of the
    // answers walks the scan set.
    private Carve carveTick = null;
    private boolean carveValid = false;
    /** The trigger's own half held this tick — {@link VerticalChoicePolicy#choose} returned
     *  {@link VerticalChoicePolicy.Choice#UP} — whether or not a column turned out to be
     *  carvable. Exists purely so the `asc` token can tell "never fired" from "fired and found
     *  nowhere to go", which are two different bugs with two different fixes. */
    private boolean armedTick = false;
    /** The specific silent cause of an {@code off}-family word this tick, named so a bare
     *  {@code off} is never asked to mean four different things at once. See {@link #word}. */
    private String reasonTick = AscentStepPolicy.OFF;
    /**
     * The three prospect counts and their memo. See {@link #measureMass}.
     *
     * <p>Package-visible so {@link MinerDiagnostics} can print them without a getter apiece: the
     * numbers exist to be read in a session log, and a token that shows only the verdict is
     * exactly what made three dead triggers in a row indistinguishable from healthy ones.
     */
    int massUpTick = 0, massHereTick = 0, massDownTick = 0;
    private boolean massValid = false;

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
                        BlockPos headroom, int remaining, boolean ladder) {

        /** Whether this position is one of the three cells the carve is clearing. Always false
         *  for a ladder route: it opens nothing, and its cells are rungs to preserve rather than
         *  blocks to aim at. Without this the aim branch would point the head straight at the
         *  ladder it is about to climb. */
        public boolean isCarveCell(BlockPos p) {
            if (ladder) return false;
            return p.equals(landingLow) || p.equals(landingHigh) || p.equals(headroom);
        }

        /** Whether breaking this position would destroy the route. For a carve that is the step
         *  alone; for a ladder it is every rung of the committed run. */
        public boolean protects(BlockPos p) {
            if (!ladder) return p.equals(step);
            return LadderRoutePolicy.onRungs(step.getX(), step.getY(), step.getZ(),
                landingHigh.getY(), p.getX(), p.getY(), p.getZ());
        }
    }

    // ------------------------------------------------------------------- lifecycle

    public void reset() {
        clearCarve();
        cooldowns.clear();
        carveValid = massValid = false;
        // Same shape as the empty-scanner staleness already fixed: without this the first
        // window after a re-toggle prints the previous session's mass gauges beside `off`.
        massUpTick = massHereTick = massDownTick = 0;
        publishMass();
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
        carveValid = massValid = false;
        ageCooldowns();

        // A completed climb used to be diagnosed right here, on the tick the feet settled
        // onto the new layer — it never actually fired. `step` names a cell on the OLD layer,
        // and stillAhead's dy == 0 requirement (checked in the `step != null` branch of
        // compute(), below) drops it the moment the feet's floored Y leaves that layer — which
        // a jump crosses on the way UP, well before touchdown, not just on landing. By the time
        // isOnGround() is true again, `step` had already been null for most of the arc. The one
        // place that still has the take-off floor once the carve is gone is the arc itself; the
        // completed-climb count now lives in {@code MinerStateMachine#tickStepHop}, the tick
        // HopArc reports Phase.LANDED.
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
        if (mc.player == null || mc.level == null) return null;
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

        BlockPos feet = mc.player.blockPosition();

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

        // The direction, from the one place that decides directions. Feasibility is NOT asked
        // here and must not be folded in: `arm` — the trigger fired and there was nowhere to go —
        // is the readout that separates a dead trigger from a starved one, and it only exists
        // because the two questions are answered in different places.
        measureMass();
        int depth = descent.cycleTopY() == Integer.MIN_VALUE
            ? 0
            : descent.cycleTopY() - feet.getY();
        boolean dwelling = descent.dwelling();
        armedTick = VerticalChoicePolicy.choose(dwelling, descent.capped(), descent.descendNow(),
            depth, massUpTick, massHereTick, massDownTick) == VerticalChoicePolicy.Choice.UP;
        if (!armedTick) {
            reasonTick = VerticalChoicePolicy.refusalWord(dwelling, depth);
            return null;
        }

        // Classify each of the four candidates — a world probe, this class's job — and hand
        // the arrays to AscentRoutePolicy to decide among them — the cheapest-route tie-break
        // and the cool/arm arbitration are decisions, not probes, so they live in a pure,
        // tested class rather than here. See AscentRoutePolicy's own javadoc for the defect
        // this extraction fixed: a single-slot cooldownColumn could never make `anyCooled &&
        // !anyRejected` reachable, so `cool` could never print.
        Direction[] order = routeOrder();

        // A ladder first: it is strictly cheaper than any carve — nothing breaks — and it is
        // the answer to the `arm` this governor spent 123 of 777 windows printing at a mean
        // depth of 7 against a limit of 5. Probed in the same facing-first order, and a hit
        // ends the search for the same reason a zero-break carve does. See LadderRoutePolicy.
        boolean[] ladders = new boolean[order.length];
        for (int i = 0; i < order.length; i++) {
            BlockPos cand = feet.relative(order[i]);
            if (cooldowns.containsKey(cand.asLong())) continue;
            ladders[i] = ladderViable(cand);
        }
        int ladderIdx = LadderRoutePolicy.best(ladders);
        if (ladderIdx >= 0) {
            BlockPos lad = feet.relative(order[ladderIdx]);
            step = lad;
            commitTicks = CARVE_COMMIT_TICKS;
            // landingHigh carries the TOP RUNG for a ladder route, not a cell to clear: the
            // whole run has to be protected, not just the cell the body stands against, because
            // a ladder is ordinary mass to the scanner and the rungs are what the sweep aims at
            // while it rides them. See LadderRoutePolicy#onRungs. remaining 0 — nothing opens.
            int top = ladderRise(lad) - 1;
            return new Carve(lad, lad, lad.above(Math.max(top, 0)), feet.above(2), 0, true);
        }

        AscentRoutePolicy.RouteOutcome[] outcomes = new AscentRoutePolicy.RouteOutcome[order.length];
        int[] remaining = new int[order.length];
        BlockPos[] cands = new BlockPos[order.length];
        Carve[] carves = new Carve[order.length];
        for (int i = 0; i < order.length; i++) {
            BlockPos cand = feet.relative(order[i]);
            cands[i] = cand;
            if (cooldowns.containsKey(cand.asLong())) {
                outcomes[i] = AscentRoutePolicy.RouteOutcome.COOLED;
                continue;
            }
            Carve c = probeAt(feet, cand);
            if (c == null) {
                outcomes[i] = AscentRoutePolicy.RouteOutcome.UNCARVABLE;
                continue;
            }
            outcomes[i] = AscentRoutePolicy.RouteOutcome.VIABLE;
            remaining[i] = c.remaining();
            carves[i] = c;
            // Nothing can beat free: a step that is already standing with three clear cells
            // over it costs no breaks at all, and no untried candidate can change that answer,
            // so the search stops here rather than probing the rest for nothing.
            if (c.remaining() == 0) break;
        }

        int chosen = AscentRoutePolicy.bestRoute(outcomes, remaining);
        if (chosen == -1) {
            String refusal = AscentRoutePolicy.routeRefusal(outcomes);
            if (refusal != null) {
                armedTick = false;
                reasonTick = refusal;
            }
            return null;   // otherwise armedTick stands and word() renders `arm`
        }

        step = cands[chosen];
        commitTicks = CARVE_COMMIT_TICKS;
        return carves[chosen];
    }

    /**
     * The four orthogonal neighbours to try, nearest the body's own facing first.
     *
     * <p>Order is the tie-break, and the tie-break is the only humanising control this search has:
     * with strictly-cheaper wins, equal-cost routes resolve to whichever the body already faces,
     * so a climb never turns the head for nothing. Behind is last and can therefore only win by
     * being strictly cheaper than everything in front — in practice, by being free.
     *
     * <p>Costs four world probes of four reads each, on a decision memoized once per tick.
     */
    private Direction[] routeOrder() {
        Direction facing = Direction.fromYRot(mc.player.getYRot());
        return new Direction[] {
            facing,
            facing.getClockWise(),
            facing.getCounterClockWise(),
            facing.getOpposite()
        };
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
        boolean stepSolid = !MovementHelper.canWalkThrough(mc.level, stepCell);
        AscentStepPolicy.Cell low = classify(stepCell.above(1));
        AscentStepPolicy.Cell high = classify(stepCell.above(2));
        AscentStepPolicy.Cell head = classify(feet.above(2));
        if (!AscentStepPolicy.carvable(stepSolid, low, high, head)) return null;
        return new Carve(stepCell, stepCell.above(1), stepCell.above(2), feet.above(2),
            AscentStepPolicy.remaining(low, high, head), false);
    }

    /**
     * Whether the column at {@code cell} is a climbable the body can ride a layer up and step
     * off at the top. The world half of {@link LadderRoutePolicy#viable}.
     */
    private boolean ladderViable(BlockPos cell) {
        if (mc.level == null) return false;
        // Refused here rather than at the drive so no candidate is ever probed, and so a carve
        // cannot stay committed to a route the operator has since switched off.
        if (!cfg.allowLadders.get()) return false;
        if (!mc.level.getBlockState(cell).is(BlockTags.CLIMBABLE)) return false;
        return LadderRoutePolicy.viable(true, ladderRise(cell),
            MovementHelper.isSafeToStandAt(mc.level, cell.above(ladderRise(cell))));
    }

    /** How many climbable cells stand in this column, counting from {@code cell} upward. */
    private int ladderRise(BlockPos cell) {
        int rise = 0;
        BlockPos p = cell;
        while (rise < LADDER_MAX_RISE && mc.level.getBlockState(p).is(BlockTags.CLIMBABLE)) {
            rise++;
            p = p.above();
        }
        return rise;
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
        if (MovementHelper.canWalkThrough(mc.level, p)) return AscentStepPolicy.Cell.CLEAR;
        return scanner.wantedAt(p) ? AscentStepPolicy.Cell.WANTED : AscentStepPolicy.Cell.BLOCKED;
    }

    /**
     * The three prospect counts: mineable in-list blocks two bands above the feet, at them, and
     * below them, over one horizontal disc. Memoized for the tick.
     *
     * <p><b>These are prospects, not a work queue, and the difference is the whole point.</b> The
     * count this replaced asked "what can I reach and see from here" and then compared it against
     * a constant — which in a mine is answered by the tunnel walls on the fourth block of the
     * loop, every tick, so {@code AscentStepPolicy#ascendNow (removed)} could never return true.
     * These ask "what would I gain by moving a layer", which is by definition about mass the body
     * cannot reach yet.
     *
     * <p>Three properties are load-bearing:
     *
     * <ul>
     *   <li><b>The radius is HORIZONTAL.</b> Measuring squared eye distance instead — as every
     *       other count in this module does — would sample each band over a different disc, since
     *       the eye sits 1.62 above the feet. The {@code +2} band would get a wider disc than the
     *       {@code -2} band and the equal-volume argument would simply be false.
     *   <li><b>No reach or accessibility gate.</b> Buried floor rock is never eye-visible, so a
     *       reach-gated {@code massDown} would read ~0 everywhere and UP would win everywhere —
     *       the exact inverse of the bug being fixed. {@link BlockScanner#collect} applies no
     *       visibility filter, so {@link BlockScanner#blocks} already holds what is wanted.
     *   <li><b>No saturation.</b> Saturation destroys a comparison's inputs exactly as a threshold
     *       destroys a count. All three are counted to completion.
     * </ul>
     *
     * <p>No per-block filtering beyond the bands and the disc: {@link BlockScanner#collect}
     * already rejects air, unbreakable blocks and everything off the mine list, so every member of
     * {@code scanner.blocks} is mineable mass by construction.
     */
    private void measureMass() {
        if (massValid) return;
        massValid = true;
        massUpTick = massHereTick = massDownTick = 0;
        if (mc.player == null || scanner.isEmpty()) {
            publishMass();
            return;
        }

        BlockPos feet = mc.player.blockPosition();
        double range = cfg.range.get();
        double radiusSq = range * range;

        for (BlockPos pos : scanner.blocks) {
            int dx = pos.getX() - feet.getX();
            int dz = pos.getZ() - feet.getZ();
            if (dx * dx + dz * dz > radiusSq) continue;   // horizontal, never eye distance
            int dy = pos.getY() - feet.getY();
            if (dy >= 2 && dy < 2 + BAND_LAYERS) massUpTick++;
            else if (dy >= 0 && dy < BAND_LAYERS) massHereTick++;
            else if (dy <= -1 && dy > -1 - BAND_LAYERS) massDownTick++;
        }

        publishMass();
    }

    /** Publish the counts to the diagnostics gauge. Called on EVERY exit of
     *  {@link #measureMass}, including the early return: a gauge that keeps the previous
     *  tick's numbers next to this tick's word is a stale reading dressed as a live one, and
     *  telling a starved signal from a broken measure is the only reason these numbers are
     *  printed at all. */
    private void publishMass() {
        diag.ascMassUp = massUpTick;
        diag.ascMassHere = massHereTick;
        diag.ascMassDown = massDownTick;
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
            cooldowns.put(step.asLong(), CARVE_COOLDOWN_TICKS);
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

    /** Age every per-column cooldown by one tick and drop the ones that have expired, so
     *  {@link #cooldowns} cannot grow without bound across a session. Mirrors the single
     *  {@code cooldownTicks--} this replaced, just per entry instead of for one slot. */
    private void ageCooldowns() {
        if (cooldowns.isEmpty()) return;
        Iterator<Map.Entry<Long, Integer>> it = cooldowns.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Integer> e = it.next();
            int left = e.getValue() - 1;
            if (left <= 0) it.remove();
            else e.setValue(left);
        }
    }

    /**
     * The live state word for the {@code asc} token. See {@link MinerDiagnostics#ascState}.
     *
     * <p>The full vocabulary, twelve words: {@code off} (no player/world yet — the only
     * genuinely uninformative case), {@code off:cfg} (the setting is off, or the feet band
     * does not govern), {@code off:state} (not MINING), {@code off:dwell} (the layer pace is
     * holding — what a correctly paced, WORKING ascent looks like for most of every layer),
     * {@code off:creep} (the forward creep is not running, so there is no run-up to jump
     * with), {@code off:mass} (the vertical comparison lost — the term that dominates a
     * healthy session), {@code off:top} (the feet are at or above the tracked top of the
     * mine), {@code off:drift} (the body left its own frozen column and the commitment was
     * realigned away), {@code cool} (the column ahead is inside its post-abandon cooldown),
     * {@code arm} (the trigger fired and the column ahead is genuinely not carvable),
     * {@code c n/3} (carving, n of 3 cells still solid) and {@code hop} (the carve is done;
     * only the jump is left).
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
