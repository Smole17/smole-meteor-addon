package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.protocol.DigPacketFilter;
import ru.smole.addon.protocol.FastBreakWatch;
import ru.smole.addon.feature.superminer.*;

import java.util.*;
import java.util.function.Supplier;

/**
 * The per-second throughput and stall readout, and the counters that feed it.
 *
 * <p>Deliberately a shared mutable counter bag rather than a tidy API: the
 * mining driver, the rotation driver and the tick loop all record into the same
 * window, and routing each increment through a method would add a call per tick
 * per counter for no gain. The counters are only ever written behind
 * {@code cfg.diagnostics}, so the whole thing is inert when the setting is off.
 *
 * <p>The one line it prints is built to discriminate the flat-vs-dig-down
 * throughput gap: down/flat BPS split, eased head-turns per broken block,
 * crosshair-arrival stall ticks, the MINING/WALKING/IDLE split plus state flips,
 * walk-past-reachable count, and the two censuses — {@link BreakGatePolicy} for
 * why nothing broke, {@link WalkBranch} for what the walking ticks actually did.
 * Without those a "W20 at 0.0 BPS" window is unreadable: a legitimate trek, a
 * frozen mine-hold and a body wedged against a wall all render identically.
 *
 * <p>{@link #blockedSinceBreak} is the same break-gate census but running since
 * the last real break and NOT gated on the setting. That is what the "Not
 * mining" Discord alert carries, and that alert has to name the gate on the
 * session where the bug happens — nobody can transcribe a chat line from a
 * machine they walked away from.
 */
public final class MinerDiagnostics {

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final DescentGovernor descent;
    private final MinerExclusions exclusions;
    private final Supplier<MinerState> state;

    private long winStartMs = 0;
    private MinerState lastState = null;

    public int brokeDown = 0, brokeFlat = 0;   // blocks broken below feet vs at/above
    /** Distinct horizontal columns (dx,dz off the feet) broken this window, and the
     *  height census of those breaks. Together they name the SHAPE of the hole:
     *  a 1x2 bore reads as roughly one column per block advanced with every break in
     *  the {@code 0} and {@code +1} buckets and none in {@code -1} or {@code +2}, while
     *  a worked face spreads across many columns and all four buckets. This is the
     *  readout the 2026-08-04 corridor report had to be diagnosed WITHOUT. */
    public final Set<Long> shapeColumns = new HashSet<>();
    public final int[] shapeDy = new int[4];   // [below, feet, +1, +2 and up]
    /** Breaks in the CEILING the player was standing under: {@code +2 or higher} within
     *  the 3x3 of columns around its own. {@code shapeDy[3]} cannot answer this — it
     *  lumps the block overhead together with one high and four blocks away, which is
     *  exactly the distinction the 2026-08-04 ceiling-reach change is about. A rising
     *  count is the exemption working; {@code ceil 0} beside a non-zero {@code +2}
     *  bucket says reachability is fixed and something downstream is not. */
    public int ceilingBreaks = 0;
    public int miningTicks = 0, walkingTicks = 0, idleTicks = 0;
    public int stateFlips = 0;                 // MINING<->WALKING<->IDLE transitions
    public int stallTicks = 0;                 // MINING ticks the break gate waited on crosshair arrival
    public int transitions = 0;                // scheduleTransition (eased head-turn) calls
    public int snaps = 0;                      // of those, small-turn snap-throughs
    public int candSum = 0;                    // sum of in-range candidate counts over mining ticks
    /**
     * The raw wanted-block count the scanner is holding, sampled on EVERY tick.
     *
     * <p>{@code cand~} divides by {@link #miningTicks}, so a window with no mining at all
     * prints {@code cand~0.0} — and "never sampled" renders identically to "nothing in
     * reach". That ambiguity is what cost the 2026-08-19 freeze its attribution: the line
     * read {@code cand~0.0} for twenty-four seconds while the scan set was demonstrably
     * non-empty, and the only reason we knew it was non-empty is that the ascent's own
     * mass gauge happens to read the same list. This is that list, counted where no state
     * can suppress it.
     */
    public int scanSizeMin = Integer.MAX_VALUE, scanSizeMax = 0;
    /**
     * Why IDLE did not leave, per IDLE tick. {@code tickIdle} has exactly three exits —
     * mine, walk, or stand still — and until now the line said only that it stood still.
     * {@code r} no reachable block, {@code w} no walk target, {@code g} a reachable block
     * that {@code mayEnterMining} refused. An IDLE run with {@code r} and {@code w} both
     * at the tick count is the terminal-IDLE livelock; {@code g} climbing instead names a
     * gate.
     */
    public int idleNoReach = 0, idleNoWalk = 0, idleGated = 0;
    /**
     * The walk-target scan's own census, written by {@code TargetSelector#scanWalkTarget}
     * on every scan it performs — which, while the target is null, is every tick, since
     * only a non-null winner is cached. Free: the loop already applies each of these
     * predicates.
     *
     * <p>This answers the question the 2026-08-19 freeze could not: the fallback accepts
     * ANY non-excluded block with an air neighbour, so a null walk target over a NON-EMPTY
     * scan set means every block failed one of these four tests, and there was no way to
     * tell which.
     */
    public int wtScanned = -1, wtBuried = 0, wtWalkExcluded = 0, wtStuckExcluded = 0, wtViable = 0;
    /**
     * Of the shortlisted walk targets, how many were probed for a stand spot and how many had
     * none. Printed as {@code rch<failed>/<probed>} on the walk-target census.
     *
     * <p>The number to watch is the ratio. {@code rch0/6} means the shortlist is fine and the
     * wandering is somewhere else; {@code rch6/6} means every strong mass in sight has no
     * footing, which is a body in a place the walk cannot fix and belongs to the strand
     * escape rather than to the walk. See
     * {@link ru.smole.addon.feature.superminer.WalkReachPolicy}.
     */
    public int wtReachProbed = 0, wtReachFailed = 0;
    /**
     * The vector: how often a chain of blocks along the committed step supplied the pass
     * endpoint, how long those chains were, and how often the tuned pass metric took the
     * endpoint instead. Shipped 2026-08-19 with no instrumentation at all, so the first
     * dataset could not say whether the code had ever run.
     */
    public int chainFires = 0, chainLinks = 0, chainPassFallback = 0;
    /**
     * Why the chain did not supply the aim, per call, and how often it was asked at all.
     *
     * <p>Measured after the chain walk shipped: the chain supplies the aim on <b>11% of
     * mining ticks</b> (91 fires against 208 metric-pick fallbacks over 814 ticks), and it is
     * the strongest positive term on the line — {@code corr(BPS, chain) = +0.29} against
     * {@code corr(BPS, passFallback) = -0.31}. So "why is it silent" is the question, and
     * {@code chainFires} alone could not tell a chain that was REFUSED from one that was
     * never asked.
     *
     * <p>{@code p} pool under two candidates, {@code r} no forward run within
     * {@code chain-distance}, {@code s} a run exists but no link falls inside
     * {@code SWEEP_MAX_STROKE_DEG}. The three want opposite fixes: {@code p} is a scan
     * problem, {@code r} is the chain-distance setting, {@code s} is the stroke ceiling.
     */
    public int chainCalls = 0, chainNoPool = 0, chainNoRun = 0, chainNoStroke = 0;
    /** Sweep-sector drifts at the end of a pass, and the total degrees moved. A drift count
     *  near the reversal count is the sector following the work; zero drifts beside a live
     *  reversal count means the cap or the centroid is refusing. */
    public int faceDrifts = 0;
    public float faceDriftDeg = 0f;
    /** Auto-tool: swaps made, and times a better slot was available but the swap was
     *  withheld because vanilla was holding break progress. A large {@code held} beside a
     *  small {@code swaps} is the policy working on a mine that does not one-shot. */
    public int toolSwaps = 0, toolHeld = 0;
    /**
     * The position-driven break: packets sent, blocks that actually came off, and a per-TERM
     * census of why the rest of the ticks named nothing.
     *
     * <p>{@code pb F/L} is the pair that matters and they should be equal. {@code F} counts
     * ticks {@link ru.smole.addon.feature.superminer.PositionBreakPolicy} said yes on,
     * {@code L} the ones where the position read air the instant {@code startDestroyBlock}
     * returned — which, since the break happens inside the prediction, is every one of them
     * unless {@code oneShot()} and vanilla disagree. That disagreement is {@code mis}, and it
     * is the only counter here that must stay at zero: a climbing one is a stream of starts
     * the server answers with nothing.
     *
     * <p>The skip census does NOT sum to the skipped ticks — several terms hold at once on a
     * normal tick, and which is dominant is the question. {@code gb} (the target is a block
     * the tool grinds) and {@code v} (vanilla is taking this tick's block itself) are healthy;
     * {@code gf} (a grind already in flight) large beside a small {@code gb} means the
     * crosshair path is holding a break somewhere the sweep is not looking.
     */
    /**
     * The glide's duty cycle, and the two things that spend it.
     *
     * <p>{@code duty} is degrees actually travelled over degrees the frame was ALLOWED to
     * travel. It is the one number that says whether the head is slow or merely parked, and
     * nothing in the line could tell those apart: the head read 245 deg/s against a 500 deg/s
     * setting across 1327 windows, and every cap in the rotation stack sits far above 500.
     * The command was arriving in ~24 ms and returning the same point for the other ~26 ms,
     * because the target was rewritten once a TICK and the glide runs once a FRAME.
     *
     * <p>{@code deg/blk} is the discriminator the same 1327 windows turned up: the top decile
     * breaks 14.7 blocks a second at 272 deg/s and 18.5 degrees per block, the bottom decile
     * 2.1 at 235 deg/s and 111 degrees per block. Head SPEED barely separates them.
     *
     * <p>{@code dry} is budget left on the table because the CHAIN ran out rather than because
     * the head arrived — the one part of the duty loss walking the chain cannot fix. A duty
     * near 100% with a climbing {@code dry} says the glide is healthy and the picker is
     * handing it passes that are too short. See SweepPassPolicy.
     */
    public double glideBudgetDeg = 0, glideSpentDeg = 0;
    public int glideLinks = 0, glideDry = 0, glidePathSum = 0, glidePathN = 0;
    public int pbFired = 0, pbLanded = 0, pbMisjudged = 0;
    public int rateHeldTicks = 0;
    /**
     * Ticks the attack key was released because the body was off the ground on a block it
     * cannot one-shot there — {@link ru.smole.addon.feature.superminer.AirborneGrindPolicy}.
     * Read against {@code air%}: these are the airborne mining ticks that used to become
     * grinds, and they are the whole feeder of FastBreak's {@code diff=...ms} half.
     */
    public int airGrindHeldTicks = 0;
    /** Ticks the attack key was released because the crosshair block is not one-shot — the
     *  no-grind guarantee. Read against `agr`: that one is a single landing tick, this one is
     *  every tick a multi-tick break would otherwise have been accumulating. */
    public int noGrindHeldTicks = 0;
    public int pbSkipCone = 0;
    /** Named breaks withheld because they would have beaten the head to the block. */
    public int pbSkipSettle = 0;
    /**
     * Every block that actually came off, bucketed by how far the crosshair was from it at the
     * moment it broke: under 10 degrees, under 25, under 45, and beyond. Both apertures report
     * here — the crosshair's own breaks land in the first bucket by construction, which is
     * exactly what makes the tail meaningful: it is the named aperture's contribution, and it
     * is the answer to "how much of what this thing digs was it actually looking at".
     *
     * <p>Distinct from {@link #coneBuckets}, which counts what was OFFERED. An offer that the
     * cone or the settle gate refuses never becomes a break, so the two answer different
     * questions and the difference between them is what those gates bought.
     */
    public final int[] brokeAim = new int[4];
    /** The same buckets for the NAMED aperture alone — the only half whose angle is meaningful.
     *  A crosshair break is on the crosshair by construction, so its distribution says nothing
     *  and averaging the two together hides the number that was actually asked for. */
    public final int[] brokeAimNamed = new int[4];

    /** Of those, how many came from the named aperture rather than the crosshair. */
    public int brokeNamed = 0;

    /**
     * A block came off. {@code offAxisDeg} is the angle between the view vector and the block
     * at the instant it broke, measured to the block CENTRE — the aim point the reach check
     * used is gone by then, the position is already air.
     */
    public void recordBreakAim(double offAxisDeg, boolean named) {
        int i = offAxisDeg < 10 ? 0 : offAxisDeg < 25 ? 1 : offAxisDeg < 45 ? 2 : 3;
        brokeAim[i]++;
        if (named) {
            brokeNamed++;
            brokeAimNamed[i]++;
        }
    }
    /** Ticks spent riding a ladder the ascent committed to — LadderRoutePolicy. Read against
     *  `arm`: those were the windows where the trigger fired and no carve was viable. */
    public int ascLadderTicks = 0;
    /**
     * Every offered target bucketed by how far off the crosshair it sat: under 35 degrees,
     * under 60, under 90, and beyond. The cone's price at ANY threshold is then arithmetic
     * rather than another session — which matters, because the first threshold was picked
     * by eye and cost 32% of the breaks per mining tick.
     */
    public final int[] coneBuckets = new int[4];
    public int dismountTicks = 0;
    public int pbSkipWanted = 0, pbSkipReach = 0, pbSkipGrindBlock = 0,
        pbSkipGrindInFlight = 0, pbSkipVanilla = 0, pbSkipCooling = 0, pbSkipRate = 0,
        pbSkipSame = 0, pbNoTarget = 0;
    /**
     * Which selection branch owned the steepest DOWNWARD aim in the window, and how steep.
     *
     * <p>The line has always printed the pitch range and never what asked for it. "Смотрит
     * чуть ли не упором вниз" was answerable on 2026-08-19 only by correlating the pitch
     * against every other token in the window, which gives an association and never a
     * cause. This names the branch outright.
     */
    public String steepestAimSrc = null;
    public float steepestAimPitch = -999f;
    public int cappedTicks = 0;                // ticks the depth cap actively refused the floor
    public int dwellTicks = 0;                 // ticks the layer dwell held the floor
    public int walkHoldTicks = 0;              // ticks walk-before-descend held the floor
    public int walkPastReachable = 0;          // times mine-vs-walk chose WALK with a reachable block present
    /**
     * Times the approach commitment held the walk on because the block in reach was
     * only the leading crescent of the face being walked to.
     *
     * <p>Kept apart from {@code wpr} on purpose: that token means "abandoned what was
     * in reach for a DENSER mass elsewhere", this one means "did not stop short of the
     * mass it is already walking into". They want opposite readings — a large `wpr` is
     * a miner pacing between crumbs, a large `appr` is a miner refusing to nibble. The
     * bug this proves gone read {@code wpr 0} in every window precisely because the
     * refusal it counts was the one NOT happening. See ApproachCommitPolicy.
     */
    public int approachHolds = 0;
    /**
     * Doors broken this window, dead-end ticks that wanted a door and found none, and
     * the last door named.
     *
     * <p>Three readings, and only the trio tells them apart: {@code door 0/3 miss 0}
     * means the breakthrough was never needed; {@code door 0/3 miss 40} means it was
     * needed for two solid seconds and every candidate door was refused (protected, out
     * of the box, under the feet); {@code door 3/3 miss 5} means it punched its whole
     * budget and the mass behind it was still not worth reaching. See
     * BreakthroughPolicy.
     */
    public int doorsBroke = 0;
    public int doorMissTicks = 0;
    public String doorBlockId = null;
    public int doorDx, doorDy, doorDz;
    public int fwdTicks = 0;                   // MINING ticks the creep-into-wall pressed forward
    /**
     * The ceiling-stance readout, and the reason it cannot be inferred from {@code fwd}.
     *
     * <p>{@code fwdTicks} counts ticks the CREEP pressed forward, and on every tick the
     * stance owns, the creep never runs — so a working stance and a dead one both read
     * {@code fwd 0%}. This is the stance's own half of the same measurement.
     *
     * <p>{@code roofState} is the important one. Read beside {@code ceil} in {@code shape}
     * (breaks in the 3x3 of columns overhead): {@code roof 0% off:none} with a non-zero
     * {@code ceil} is the 2026-08-06 bug back — the head working a ceiling the body is not
     * standing under.
     */
    public int roofTicks = 0;
    /** MINING ticks the creep found a face to eat into and was held back anyway, because
     *  the cell ahead had no floor and this layer had not yet been worked its dwell. Read
     *  as a pair with {@code fwd}: the two together account for every tick there was a wall
     *  in front, and a depth that climbs with {@code ledge 0} means the body is going down
     *  by some route neither the brakes nor this pace can see (WALKING is the known one).
     *  A HIGH count is not health either — it is the pace costing throughput, and
     *  layer-dwell-ticks is the knob for it. See StepDownPolicy. */
    public int ledgeHolds = 0;
    /**
     * The step-ascent readout. {@code ascState} itself is written once a tick by
     * {@code AscentGovernor}; see {@link #ascClimbs} for why one of the two counters below
     * it is not.
     *
     * <p>{@code ascState} is the important half and the counters are the confirmation.
     * A gate chain that goes quiet is only diagnosable if every rejection past the trigger
     * leaves a mark: round 1 of the removed layer ascent was proved dead by elimination from
     * 45 consecutive windows of an unchanging state word, and nothing else in the log could
     * have said so.
     *
     * <p>Twelve words, and no two live paths share one — a word that stands for three
     * different things is a readout that cannot be read. {@code off} (no player/world yet —
     * the only genuinely uninformative case), {@code off:cfg} (the setting is off, or the feet
     * band does not govern), {@code off:state} (not MINING), {@code off:dwell} (the layer pace
     * is holding — what a correctly paced, WORKING ascent looks like for most of every layer,
     * not a failure), {@code off:creep} (the forward creep is not running, so there would be no
     * run-up to jump with), {@code off:mass} (the vertical comparison lost — the term that
     * dominates a healthy session), {@code off:top} (the feet are at or above the tracked top
     * of the mine), {@code off:drift} (the body left its own frozen column, so the commitment
     * was realigned away — routine, not a failure), {@code cool} (the column ahead is inside
     * its post-abandon cooldown), {@code arm} (the trigger fired and the column ahead is
     * genuinely not carvable), {@code c n/3} (carving, n of 3 cells still solid) or {@code hop}
     * (the carve is done; only the jump is left). {@code AscentStepPolicy#stateWord} is the
     * source of truth and is unit-tested; {@code AscentGovernor} names the silent causes.
     */
    public String ascState = "off";
    /** Live ceiling-stance word — see {@link CeilingStancePolicy}. Deliberately NOT
     *  cleared in {@link #clearWindow()}, for the same reason {@code ascState} is not:
     *  the window boundary falls on an arbitrary tick and a blanked word reads as a
     *  state that never occurred. */
    public String roofState = CeilingStancePolicy.OFF_AIM;
    /** The overhead shelf as {@code MinerStateMachine#ceilingGoal} sees it, held from the
     *  last tick that asked — standable columns carrying mass, blocks of it in the body's
     *  OWN column, and the horizontal distance to the nearest other column ({@code -1} when
     *  there is none). Not cleared with the window, for the same reason {@link #roofState}
     *  is not: the boundary lands on an arbitrary tick. */
    public int shelfColumns = 0, shelfOwnBlocks = 0;
    public double shelfAltDist = -1.0;

    /** One tick of the shelf census — see {@code MinerStateMachine#recordCeilingShelf}. */
    public void ceilingShelf(int columns, int ownBlocks, double altDist) {
        if (!enabled()) return;
        shelfColumns = columns;
        shelfOwnBlocks = ownBlocks;
        shelfAltDist = altDist;
    }
    /** Layers actually gained this window — feet Y above the step it took off from.
     *  Written by {@code MinerStateMachine#tickStepHop}, on the tick its {@code HopArc}
     *  reports {@code Phase.LANDED} — deliberately NOT by {@code AscentGovernor}, whose own
     *  carve has already gone null by then (see {@code AscentGovernor#tick}'s javadoc): the
     *  arc is the one thing that still has the take-off floor once the carve is gone. */
    public int ascClimbs = 0;
    /** Carves abandoned on the deadline this window. Written by {@code AscentGovernor}. */
    public int ascAbandons = 0;
    /**
     * The three prospect counts behind the vertical verdict: mineable mass two bands above the
     * feet, at them, and below them. See {@code AscentGovernor#measureMass}.
     *
     * <p>Printed because the word alone is not enough. Three ascent triggers have now been killed
     * by a count that was saturated in every mine, and each time the token read exactly like a
     * healthy trigger with nothing to do — {@code off:work} in every window was indistinguishable
     * from a trigger that could not fire. With the numbers on the line, "the signal is starving"
     * and "the measure is broken" are one glance apart.
     *
     * <p>The last measurement the comparison actually took — refreshed on every tick
     * {@code AscentGovernor#measureMass} runs, including one that measures nothing (an empty
     * scanner publishes a genuine {@code 0/0/0}, not the previous tick's numbers left in
     * place). It does NOT run on a tick {@code AscentGovernor#compute} never reaches it: an
     * earlier gate refused first ({@code off}, {@code off:cfg}, {@code off:state}, {@code
     * off:creep}), or a carve is already committed ({@code off:drift}, {@code arm}, {@code
     * c n/3}, {@code hop}). On those ticks the three numbers hold their last reading rather
     * than this tick's — {@code ascState}'s word is what tells the two cases apart, and
     * reading the numbers without it is the one way to misread this token.
     *
     * <p>Deliberately NOT cleared in {@link #clearWindow()} — same reason {@link #ascState}
     * is not.
     */
    public int ascMassUp = 0, ascMassHere = 0, ascMassDown = 0;
    /** Per-tick head-motion profile: ticks the head barely moved / cruised / snapped.
     *  {@code head N deg/s} is a MEAN, and a mean cannot tell a steady glide from a
     *  human's snap-dwell-snap. The 2026-08-04 side-by-side needed exactly that
     *  distinction and could not make it: the bot averaged 230 deg/s against the
     *  human's 430, yet the two had no BPS correlation at all (146 deg/s scored 17.0,
     *  226 scored 8.0), which rules the MEAN out and leaves the SHAPE unmeasured.
     *  Printed as {@code hd still/glide/snap}; {@link ManualObserver} prints the same
     *  three in the same units. */
    public int headStillTicks = 0, headGlideTicks = 0, headSnapTicks = 0;
    /** Sum and count of feet-relative block-offset distance at each break, for a mean
     *  {@code dist}. Whether the miner works the mass at arm's length or across the
     *  room changes how much a degree of aim error costs, and nothing measured it. */
    public double breakDistSum = 0;
    public int breakDistN = 0;
    /** Ticks the jump key was down, and the net feet-Y drift over the window. The
     *  reported human technique is jumping continuously while advancing so as to climb
     *  onto each cleared layer and work a taller face; the bot prints {@code hop 0/0}
     *  and {@code W0} for whole sessions, so it does neither. Measured before anything
     *  is built on it — layer ascent has been cut twice for being fragile, and a fifth
     *  blind attempt is not worth more than one honest number. */
    public int jumpTicks = 0;
    public double windowStartY = Double.NaN, windowEndY = Double.NaN;
    /** Vertical RANGE, not just net drift: a jumper returns to the same Y every hop, so
     *  a net of zero cannot tell "bouncing in place" from "never left the ground". */
    public double yMin = 0, yMax = 0;
    /** Airborne ticks and ground-departures, whatever put the body in the air — broader
     *  than {@code hop}, which counts only the step-up driver's own jumps. */
    public int airTicks = 0, takeoffs = 0;
    public boolean wasOnGround = true;
    /** Ground actually covered this window. {@code fwd%} says the creep pressed forward
     *  and {@code pin} says it went nowhere for a whole window; neither is a speed. */
    public double travelled = 0;
    /** The yaw sector actually worked (unwrapped, so it survives the +/-180 seam) and the
     *  pitch range actually used — the two settings-facing numbers the log never had.
     *  {@code sweep-arc} is a half-width of 45 degrees and {@code min-pitch}/{@code
     *  max-pitch} are clamps, and nothing ever measured what a human needs of them. */
    public double unwrappedYaw = 0, yawMin = 0, yawMax = 0;
    public float pitchMin = 0, pitchMax = 0;
    public boolean havePitchRange = false;
    /** The sweep's own dead-aim census, shared by reference so the log and the decision
     *  can never disagree. Printed as {@code dead <ticks>/<longest run>}: the runs are
     *  what name the stall, and a mean would hide them. See DeadAimPolicy. */
    public DeadAimPolicy deadAim = null;
    /** A head step below this many degrees in a tick is "still", above the other is a
     *  "snap"; between them it is gliding. Shared with {@link ManualObserver} — the whole
     *  point is that the bot's line and the human's line are read in the same units. */
    public static final double HEAD_STILL_DEG = 1.0, HEAD_SNAP_DEG = 15.0;
    public int stuckExcluded = 0;              // unbreakable blocks excluded this window
    /** Excluded by the AIM watch rather than the crosshair one — a target the module committed
     *  to that produced nothing. Printed as `aim<n>` inside the stuck token, separately,
     *  because the crosshair watch reading zero is exactly what hid the 2026-08-20 park. */
    public int aimStallExcluded = 0;
    public int frontDrillTicks = 0;            // MINING ticks the front-drill preemption supplied the aim
    /**
     * MINING ticks the aim commit held the head on one target instead of sweeping past
     * it — either a target smaller than a block (skull, slab, pot) or one the tool
     * cannot take down in the single tick a pass gives it. Zero in a mine the tool
     * one-shots, so a non-zero {@code cmt} is the tell that the head is grinding rather
     * than mowing, and it should track {@code BPS x} the block's break time: {@code cmt}
     * climbing while BPS stays flat is a target the crosshair is on and the tool is not
     * getting through. See {@code AimCommitPolicy}.
     */
    public int commitTicks = 0;
    public int reseeds = 0;                    // mid-episode sweep-face re-seeds (stale-face re-aims)
    // The worth veto, printed as "turn <refused>/<rescued>". Refused = the miner
    // walked away from the face; rescued = pick() vetoed its winner but the wider
    // fallback re-aim found something acceptable anyway, so nothing was abandoned.
    // The split is the point: a floor set too high for the pick path alone still
    // reads `turn 0` on the refusal count, which is the exact ambiguity — "the rule
    // never fires" against "it fires constantly and is caught" — this token exists
    // to remove.
    public int turnRefusals = 0;               // passes refused as not worth the head-turn
    public int turnVetoRescued = 0;            // ...of those vetoes, the ones the fallback re-aim saved
    /** The last refusal's own arithmetic: how many blocks the pass the miner walked
     *  away from would have harvested, and how far the head would have had to swing
     *  for them. The counts above say the veto fired; only these two say whether it
     *  was RIGHT to. A refusal at one block and forty degrees is the rule working; the
     *  same refusal at six blocks and ten degrees is a floor sized wrong, and nothing
     *  else on this line can tell those apart. Written at the refusal, so it costs one
     *  pool walk per escape rather than one per tick. */
    public float turnRefusedHarvest = 0f;
    public float turnRefusedAngle = 0f;
    /** Ticks the turn-worth veto was suspended because the last refusal could not be paid
     *  for by walking (see TurnVetoFuse) — either no denser face was on offer when it was
     *  made, or the escape it bought failed to move the body. The counters above cannot
     *  show this on their own: a fuse doing its job SUPPRESSES refusals, so a healthy
     *  `turn 0/0` and a veto held off all window read identically. Sustained non-zero here
     *  means the miner is repeatedly refusing passes it then has to take anyway — a floor
     *  sized wrong for the geometry, not a livelock.
     *
     *  <p>Since 2026-08-04 an `off` can begin on the refusal tick itself rather than six
     *  ticks into an escape, so `turn 1/0 … off1` is the healthy reading of a refusal with
     *  nowhere better to go: fired, priced, taken anyway, no walking excursion. It is the
     *  ABSENCE of `off` next to a large `why wedge` census that means a real escape ran. */
    public int turnVetoOffTicks = 0;
    /** Ticks the veto withheld the head-turn and the miner mined on where it stood.
     *  Before 2026-08-04 these ticks stood down entirely and were censused NOWHERE —
     *  they showed up in the MINING tick count and in no other token, which is why a
     *  window could read `M21 / wl 9` and produce five breaks with seven ticks
     *  unaccounted for. See MinerStateMachine#parkHeadKeepMining. */
    public int turnParkTicks = 0;
    /**
     * Ticks the crumb-stop spent CLIMBING out of a strand, and ticks it spent parked.
     *
     * <p>The pair is the whole readout, because the two are the same branch taking opposite
     * decisions. Measured 2026-08-19 before the escape existed: 170 seconds of a 541-second
     * session — 31.4% of wall clock — at 0.0 BPS in four runs of 58s, 55s, 43s and 14s, every
     * one of them entered on a fall that put the body ten blocks below a five-block band and
     * left only by the server's mine reset. That whole 170s would have printed here as
     * {@code park3400} and nothing else; the token existing at all is what makes the next
     * session's answer readable rather than inferred.
     *
     * <p>Read it against {@code asc}: {@code strand} climbing with {@code up} climbing is the
     * escape working. {@code strand} climbing with {@code asc arm} is a strand with nowhere to
     * carve — the budget will end it and {@code park} will start moving instead. See
     * {@link ru.smole.addon.feature.superminer.StrandedEscapePolicy}.
     */
    public int strandedEscapeTicks = 0, crumbParkTicks = 0;
    /**
     * How the strand drive spent each escape tick: carving a way up, travelling to the
     * geometric anchor, or finding neither.
     *
     * <p>The split exists because the first shipped escape could not be told apart from a
     * useless one without it. On 2026-08-19 the escape fired correctly on 30 windows of
     * {@code depth 10/5 c100%} and burned its whole 200-tick budget reading {@code asc arm} —
     * the climb was starved, not broken, and only the ascent's own word said so. {@code stuck}
     * climbing here is that same state named directly: nothing to carve AND no anchor to walk
     * to. See {@link ru.smole.addon.feature.superminer.StrandedExitPolicy}.
     */
    public int strandClimbTicks = 0, strandWalkTicks = 0, strandDigTicks = 0, strandStuckTicks = 0;
    /**
     * Of the escape ticks, the ones the FUTILITY trigger claimed rather than the depth one —
     * printed as {@code fut<n>} beside {@code strand}. The split is the whole point of the
     * readout: the depth trigger fires on an empty pool and the futility trigger fires on a
     * full one, so {@code strand} climbing with {@code fut} at zero means the old deadlock,
     * and {@code fut} carrying the whole count means the body is somewhere the pool test
     * cannot see. See {@link ru.smole.addon.feature.superminer.WalkFutilityPolicy}.
     */
    public int strandFutileTicks = 0;
    /** Whether the escape's destination came from the SCAN rather than from the drawn area.
     *  Printed as {@code dscan} beside {@code strand}; its absence means the scan had nothing
     *  and the fallback geometry was used. See
     *  {@link ru.smole.addon.feature.superminer.StrandedDestinationPolicy}. */
    public boolean strandDestScan = false;
    /** Deliberate stand-stills and the ticks spent in them, printed as {@code pace<n>/<ticks>}.
     *  A body that paces a circuit instead of arriving is stopped rather than left jogging;
     *  see {@link ru.smole.addon.feature.superminer.PacingPolicy} for the judgement this
     *  reverses and why. */
    public int paceHolds = 0, paceHoldTicks = 0;
    /**
     * The shape of what is left, by layer, relative to the feet — printed as
     * {@code vol <total> rch<inRange> y[<lo>..<hi>] c,c,c,...}.
     *
     * <p>Every geometric question this session was argued blind: whether the body had mass
     * overhead, whether a layer was spent, whether the strand was a pocket or a shaft. The
     * counters answered "how many blocks" and never "arranged how". Reported from the seat as
     * "с самого низа он вырыл 5 слоев и не может вскопать блоки выше массой" — a profile shows
     * exactly that as five leading zeroes under a wall of counts.
     *
     * <p>{@code rch} is the subset inside {@code range}, so a layer with mass the body cannot
     * touch is distinguishable from one it can work. Sampled on a slow cadence, not per tick.
     */
    public String volProfile = null;
    /**
     * Why the escape chose what it chose: distance to the destination it would walk to, and
     * whether the walk latch has already given up on it. Printed as {@code a<dist> st<0|1>}
     * beside {@code strand}.
     *
     * <p>Added because the census could say the escape PARKED 667 ticks and not say whether
     * that was correct. {@code StrandedExitPolicy} refuses WALK on two conditions the line did
     * not carry — the destination being closer than {@code MIN_WALK_DISTSQ}, which makes
     * parking right because the body is already where it was going, and {@code walkStalled},
     * which makes it a giving-up. Without the split the two read identically.
     */
    /**
     * The descent trigger's own inputs, printed as {@code dsc u<reach>/<max> now<ticks>
     * lvl<atLevel>}. Added 2026-08-20 after a session spent arguing about the descent from
     * outside it: the seat reported "он очень часто под собой копает и быстро спускается вниз
     * шахты", the census could say the body sank with a median of 46 blocks of mass at its own
     * level, and NOTHING on the line said whether any of those blocks were reachable — which is
     * the only thing {@code descendNow} looks at. {@code u} is that count, {@code max} is
     * {@code descend-leftover-max} (already 0, its strictest, so the knob is not the answer),
     * and {@code lvl} is the wide, ungated count of wanted blocks within one block of the feet
     * out to {@code search-range}. {@code u0 lvl40} is the case the report describes: nothing
     * in arm's reach at this level, forty blocks of it a walk away, and the module drilling.
     */
    public int descUpper = -1, descLevel = 0, descNowTicks = 0;
    public double strandAnchorDist = -1;
    public boolean strandStalled = false;
    /**
     * Why {@code collectAimCandidates} came back EMPTY — a snapshot of the last such tick.
     *
     * <p>{@code tickMining} returns on an empty pool before the {@code blk} and {@code why}
     * censuses ever run, so a dead MINING tick printed {@code blk - why -} and named nothing.
     * That gap is what made 2026-08-19's DIG exit unreadable: it ran 370 ticks over a scan set
     * of 2 and broke nothing, and there was no way to tell "genuinely nothing there" from "a
     * filter is rejecting it". Ten filters, ten counters.
     *
     * <p>A snapshot of the last empty tick, not a sum: the question is what refused everything
     * on ONE tick, and adding two different causes across a window would blur them together.
     */
    public int aimxSeen = 0, aimxStuck = 0, aimxStance = 0, aimxStep = 0, aimxRange = 0,
               aimxGate = 0, aimxAir = 0, aimxHard = 0, aimxTool = 0, aimxAcc = 0,
               aimxVis = 0, aimxTicks = 0;
    /**
     * Ticks the creep spent pressing forward to stop a ladder slide.
     *
     * <p>Printed as {@code lad<n>} on the ascent token. Before the arrest existed this whole
     * state was invisible: the only trace of the 2026-08-19 slide was {@code dY -2.9} six
     * windows running with {@code fwd 0%}, and reading that as a ladder rather than a fall
     * took matching it against vanilla's -0.15/tick clamp by hand. A non-zero {@code lad}
     * next to a {@code dY} that is NOT sinking is the arrest working; {@code lad} climbing
     * while {@code dY} stays at -2.9 would mean forward is not reaching the body.
     * See {@link ru.smole.addon.feature.superminer.LadderSlidePolicy}.
     */
    public int ladderArrestTicks = 0;
    /**
     * Routes laid to a pass pick, and their total length in waypoints.
     *
     * <p>Printed as {@code route<fires>/<meanLinks>}. The pass fallback is a third of all
     * picks and its leg used to be flown blind: measured 2026-08-19, the crosshair rested on
     * air for 18% of MINING ticks and on unbreakable geometry for another 17%, together 65%
     * of every tick that broke nothing. A rising {@code route} with {@code xtgt} falling is
     * the leg being paved; {@code route} rising with {@code xtgt} flat means the pool has no
     * stepping stones and the legs are still blind.
     */
    public int routeFires = 0, routeLinks = 0;
    public int latchTicks = 0;                 // MINING ticks the vanilla attack-cooldown latch forced the key up
    public int noBlockTargetTicks = 0;         // MINING ticks the key was held but vanilla's crosshair was not a block

    /** Failsafe readout, written by the module each tick rather than derived here:
     *  the layer is constructed after this class and is nullable. */
    public String failsafeToken = "off";

    /** Step-up hops actually taken this window, and ticks a hop was wanted at a face
     *  too tall to mount. Both halves are needed: "0 refused" alone cannot tell a
     *  bot that stopped attempting the impossible climb from one that stopped
     *  walking into faces at all, and "hops taken 0" alone cannot tell a fix from a
     *  jump that got gated off entirely. The offender names the face — the report
     *  this token exists for is "it tries to jump onto 2 blocks", and the honest
     *  answer to it is a rise, printed. */
    public int hopsTaken = 0;
    public int hopsRefused = 0;
    public String hopBlockId = null;
    public int hopDx, hopDy, hopDz;

    /**
     * The block the sweep last committed to, where it sits relative to the feet, and
     * how far the LIVE head is from the angle that aim commanded.
     *
     * <p>The line censused every reason a break did not happen and never once named
     * what the head was trying to look at, which is why the 2026-08-04 freeze could
     * not be read off a log at all. {@code blk wl 20 <… @ +2,+3,+0>} says the
     * crosshair is resting on mass the miner may not break; it cannot say whether
     * that block IS the target (the gate and the scan disagree about one block) or
     * whether the head simply is not where the aim asked (an aim that cannot be
     * flown). Those want opposite fixes, and the pair below decides between them:
     * {@code off} near zero means the head arrived and the aim itself is pointing at
     * the wrong mass; {@code off} large and not shrinking means the aim is fine and
     * something is refusing to fly it.
     *
     * <p>{@code col} marks an aim in the player's OWN column, where
     * {@link ru.smole.addon.feature.superminer.AimConditioningPolicy} is entitled to
     * throw the bearing away — so `col` next to a large, static `off` is that
     * discard, caught in the act.
     */
    public String aimBlockId = null;
    public int aimDx, aimDy, aimDz;
    public float aimOffDeg = 0f;
    public boolean aimOwnColumn = false;

    public int pinFires = 0;                   // body-pin watchdog fires this window
    /** The block the body was last pinned against, and where it sits relative to the
     *  feet. The whole point of the pin watchdog is that a pinned miner looks healthy
     *  on every other counter, so the offender has to be named or the next session's
     *  log says nothing more than this one did. */
    public String pinBlockId = null;
    public int pinDx, pinDy, pinDz;

    /**
     * Breaks abandoned part-done this window, and the work that went with them — in
     * BLOCKS, since {@code destroyProgress} is already a fraction of one.
     *
     * <p>Printed on the {@code blk} token as {@code lost <n>/<blocks>}, and suppressed
     * when zero: on a mine the tool one-shots it is structurally zero (no break ever
     * spans two ticks) and an always-blank field on a line this long costs more than it
     * tells.
     *
     * <p>The one loss no other counter can show. An abandoned break and a finished one
     * look identical in vanilla's state — {@code destroyProgress} goes to zero for both —
     * and an abandonment is one released tick away at all times, because
     * {@code Minecraft.continueAttack(false)} calls {@code stopDestroyBlock}. Where a
     * block falls in a single tick that is worth one tick and is invisible by right; where
     * it takes twenty-four it is worth everything paid so far, and {@code blk flr 3} was
     * the whole of what the line said about it. See
     * {@link ru.smole.addon.feature.superminer.BreakDelayPolicy}.
     */
    public int progressAborts = 0;
    public float progressLostBlocks = 0f;

    /**
     * Ticks a break was accumulating while the player was off the ground, where vanilla
     * divides the progress by five ({@code BlockState.getDestroyProgress}).
     *
     * <p>Printed as {@code airbrk N} on the {@code blk} token, and the third hole in the
     * grinding accounting. The existing {@code air %} counts airborne ticks over the whole
     * window, which on a one-shot mine is all it needs to: a block whose ground delta is
     * >= 5 still falls in one tick in the air, which is exactly what
     * {@code BreakTier.INSTANT} means. On a mine the tool grinds, the same tick is worth a
     * fifth of one, and nothing said so. A hop taken over a half-broken block is the case
     * to watch.
     */
    public int airborneBreakTicks = 0;

    /** Per-reason census of sweep ticks that made no break progress. */
    public final int[] blocked = new int[BreakBlocker.values().length];
    /** The block the whitelist gate last tripped over, and where it sits relative
     *  to the feet. The census names the gate; this names the cause. */
    public String wlBlockId = null;
    public int wlDx, wlDy, wlDz;
    /**
     * Every block TYPE the whitelist gate tripped over this window, by tick count.
     *
     * <p>The single last-offender tag above answers "which block" and keeps only the
     * last one, so it cannot say whether the gate is tripping over one type or over a
     * whole palette. Usually the answer is the mine's server-protected rim — the
     * WorldGuard-held frame and decoration — in which case the refusal is right and
     * this count is an AIM measurement: the share of the sweep's travel spent with the
     * crosshair on mass that can never break. Falling, it means the head is keeping to
     * the workable face. See {@link BreakGatePolicy#typeTally} for the other reading.
     */
    public final Map<String, Integer> wlTypes = new HashMap<>();

    /**
     * Why the named break refused for "not one-shot", keyed {@code block/helditem}.
     *
     * <p>{@code gb} is 30.3% of mining ticks — the largest refusal by far, and the one thing
     * standing between this module and a named-only aperture, because it is also the only
     * large refusal that would NOT disappear with the crosshair path. The count alone cannot
     * say whether the tool is wrong for that target or the block is genuinely hard; two
     * rate-normalised correlations put both at t=3 and neither near 30%. The pair does say
     * it. See PositionBreaker.
     */
    public final Map<String, Integer> gbTypes = new HashMap<>();

    /** Per-reason census of why a walk/idle tick did not hand back to MINING. */
    private final int[] mineGate = new int[MineGate.values().length];
    /** One gate per tick, for the same reason {@link #walkBranchTaken} exists: a
     *  walking tick can re-enter the decision, and counting each re-entry would
     *  inflate the census past the tick count. */
    private boolean mineGateTaken = false;
    /** The reachable block {@link MineGate#NO_CANDIDATE} last tripped over, which
     *  filter refused it, and where it sits relative to the feet. The census names
     *  the disagreement; this names its cause. */
    public String gateBlockId = null;
    public int gateDx, gateDy, gateDz;

    /**
     * Times the mouse grab had to be forced back this window — appended to {@code blk}
     * because it is the cure for that census's {@code cur} entry.
     *
     * <p>Reads three ways, and they are told apart by size. Absent: the client was
     * grabbed all window, which rules the whole {@code cur} class out. {@code grab 1}:
     * a screen closed on an unfocused window and the recovery took it back — exactly one
     * per episode, because {@code lockCursor()} sets the flag before anything else can
     * fail. A count climbing with the tick count: {@code MouseMixin} did not apply, so
     * every call is bouncing off vanilla's focus guard and the miner is still dead.
     */
    public int cursorGrabs = 0;

    /** WALKING/RETURNING ticks the body did not move horizontally. Separates "a
     *  legitimate trek" from "standing on the stand spot running out the
     *  no-progress clock" — {@code wlk dir 20} renders both identically. */
    public int walkFrozenTicks = 0;
    private double lastWalkX = Double.NaN, lastWalkZ = Double.NaN;
    /** (0.02 blocks)^2 — below this a walking tick went nowhere. */
    private static final double WALK_FROZEN_EPS_SQ = 0.0004;

    /**
     * Head travel this window, in degrees — measured exactly the way
     * {@link ManualObserver} measures the human's, so the two lines are directly
     * comparable: {@code hypot(wrapped yaw delta, pitch delta)} summed per tick.
     *
     * <p>The observe line has always printed the player's number and this line never
     * printed the bot's, so the single comparison the sweep is tuned on — {@code
     * sweep-speed} against the ~450-550 deg/s a human sustains for 20 BPS — could not
     * be made from a log at all. It is not the setting read back either: the head only
     * travels at sweep-speed while a pass is gliding, so a bot that spends its ticks
     * arriving, re-picking and parking reads far below its own setting, and that gap
     * is the measurement.
     */
    private double headTravelDeg = 0;
    private float lastYaw = 0, lastPitch = 0;
    private boolean haveLastLook = false;

    /** Per-branch census of what each WALKING tick actually did. */
    private final int[] walkBranch = new int[WalkBranch.values().length];
    /** One branch per tick: the first one the tick commits to. The walking tick can
     *  be re-entered within a tick, and counting each re-entry would inflate the
     *  census past the W tick count and hide which branch actually drove the body. */
    private boolean walkBranchTaken = false;

    /** Break-gate census since the last real break; ungated, for the stuck alert. */
    public final int[] blockedSinceBreak = new int[BreakBlocker.values().length];

    public MinerDiagnostics(MinerSettings cfg, DescentGovernor descent, MinerExclusions exclusions,
                            Supplier<MinerState> state) {
        this.cfg = cfg;
        this.descent = descent;
        this.exclusions = exclusions;
        this.state = state;
    }

    public void reset() {
        winStartMs = 0; // re-sync the window on (re)activation
        lastState = null;
        clearWindow();
        // The walk-branch census was added after the original reset block and never
        // joined it, so its counts leaked across a deactivate/activate boundary into
        // the first window.
        Arrays.fill(walkBranch, 0);
        Arrays.fill(mineGate, 0);
        Arrays.fill(blockedSinceBreak, 0);
        lastWalkX = lastWalkZ = Double.NaN;
        // Same reason the walk anchor is dropped: a look anchor left over from before
        // a deactivate/activate (or a teleport) would charge the whole discontinuity
        // to the first tick of the new window as head travel.
        haveLastLook = false;
    }

    public boolean enabled() {
        return cfg.diagnostics.get();
    }

    /**
     * One line of the settings that decide which code paths are even live, logged
     * on every activation.
     *
     * <p>Every SuperMiner diagnosis so far has begun by inferring the config from
     * the behaviour — "{@code depth off} means area mode or the cap is zero",
     * "{@code fwd 0%} might mean the mode is not Sweep" — because the per-second
     * line reports what happened but never under which rules. Those inferences are
     * ambiguous by construction and cost a round trip each. This is the whole
     * decision surface in one line, so the next log answers it outright.
     *
     * <p>Goes to the log at INFO and not through {@code debug}: a Minecraft client
     * logs at INFO, so a debug line is an invisible line. It also goes to chat only
     * when the diagnostics setting is on, since that is the switch the user already
     * uses to ask for readouts.
     */
    public void logConfig() {
        String line = String.format(
            "[SM cfg] mode %s | area %s | range %.1f near %.1f | "
                + "maxDepth %d dwell %d | rotate %s pitch %.0f..%.0f | "
                + "path %s autoWalk %s jump %s sprint %s | pauseWhileMoving %s creep %s sneak %s | "
                + "list %s (wl %d bl %d) | autoTool %s onlyPickaxe %s | returnToArea %s "
                + "| pattern %s chain %.1f correction %s | sweepSpd %.0f maxTurn %.0f packetBreak %s | gcd %.3f",
            cfg.mineMode.get(), cfg.useArea.get(), cfg.range.get(), cfg.nearMassGate(),
            cfg.maxDescentDepth.get(), cfg.layerDwellTicks.get(),
            cfg.rotate.get(), cfg.minPitch.get(), cfg.maxPitch.get(),
            cfg.usePathfinder.get(), cfg.autoWalk.get(), cfg.allowJump.get(), cfg.allowSprint.get(),
            cfg.pauseMiningWhileMoving.get(), cfg.creepIntoWall.get(), cfg.useSneak.get(),
            cfg.listMode.get(), cfg.whitelist.get().size(), cfg.blacklist.get().size(),
            cfg.autoTool.get(), cfg.onlyPickaxe.get(), cfg.returnToArea.get(),
            cfg.sweepPattern.get(), cfg.chainDistance.get(), cfg.sweepCorrection.get(),
            cfg.sweepSpeed.get(), cfg.maxTurnSpeed.get(), cfg.packetBreak.get(),
            mouseQuantum());
        // Log only. This used to be echoed to chat as well, through a "%s" wrapper because
        // Meteor's ChatUtils re-runs whatever it is given through String.format — an
        // already-formatted line went through a second pass, and the moment a token rendered
        // a literal percent sign that pass read it as a conversion and threw
        // UnknownFormatConversionException out of onActivate before the module had done
        // anything. That shipped once, when this line carried a "clear %d%%" token. The chat
        // half is gone now, and with it that whole hazard.
        SmoleAddon.LOG.info(line);

    }

    /** Called on every real break: whatever gated the sweep before now is history,
     *  and carrying it into the next stall's alert would blame the wrong gate.
     *
     *  <p>Offsets are the broken block relative to the FEET, and they feed the `shape`
     *  census — see {@link #shapeColumns}. */
    public void onBlockBroke(int dx, int dy, int dz) {
        Arrays.fill(blockedSinceBreak, 0);
        if (!enabled()) return;
        if (dy < 0) brokeDown++; else brokeFlat++;

        // Excavation shape. Every other token on this line describes a DECISION; none of
        // them describes the hole those decisions actually dig, which is what the field
        // reports are always about ("копает туннели в 1 слой"). Diagnosing that once cost
        // a whole session of reading source against a log, because the shape had to be
        // inferred from `fwd`, `front` and the state census rather than read off.
        breakDistSum += Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz);
        breakDistN++;

        shapeColumns.add((((long) dx) << 32) ^ (dz & 0xffffffffL));
        shapeDy[dy < 0 ? 0 : dy >= 2 ? 3 : dy + 1]++;   // below | feet | +1 | +2 and up
        if (dy >= 2 && Math.abs(dx) <= 1 && Math.abs(dz) <= 1) ceilingBreaks++;
    }

    /**
     * What Grim's FastBreak is reading off this client, mirrored locally so the check can be
     * argued with from here instead of from the server console.
     *
     * <p>{@code fb d<delay balance> b<break balance> <delay flags>/<break flags> w<worst diff>}.
     * Both balances flag above 1000. The two halves answer different questions and only one
     * of them was ever mitigated: {@code d} is the 300 ms between breaks that
     * {@link ru.smole.addon.feature.superminer.FastBreakCooldownPolicy} stands off from, and
     * {@code b} is whether a break came off faster than the tool allows — the half that
     * alerted live on 2026-08-20 ({@code diff=48.0ms}, {@code diff=206.0ms}, type=calcite).
     *
     * <p>Printed whole-session rather than per-window on purpose: a balance is an
     * accumulator, and a window's worth of it means nothing.
     */
    private static String fastBreakTag() {
        FastBreakWatch fb = DigPacketFilter.fastBreak();
        return String.format(" fb d%.0f b%.0f %d/%d w%.0f",
            fb.delayBalanceMs(), fb.breakBalanceMs(),
            fb.delayFlags(), fb.breakFlags(), fb.worstDiffMs());
    }

    /** A breakthrough door came down. Named the same way the whitelist offender is
     *  named, because the two answer the same kind of question: which block was the
     *  crosshair actually on. */
    public void onDoorBroke(String blockId, int dx, int dy, int dz) {
        if (!enabled()) return;
        doorsBroke++;
        doorBlockId = blockId;
        doorDx = dx;
        doorDy = dy;
        doorDz = dz;
    }

    /** A step-up hop left the ground this tick. */
    public void hopTaken() {
        if (!enabled()) return;
        hopsTaken++;
    }

    /**
     * A hop was wanted this tick and the face was too tall to mount. Names the
     * offending block, so the next session's log says which face rather than only
     * how often.
     */
    public void hopRefused(BlockPos face) {
        if (!enabled()) return;
        hopsRefused++;
        if (face == null || mc.level == null || mc.player == null) return;
        BlockPos feet = mc.player.blockPosition();
        hopBlockId = BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(face).getBlock()).toString();
        hopDx = face.getX() - feet.getX();
        hopDy = face.getY() - feet.getY();
        hopDz = face.getZ() - feet.getZ();
    }

    /** Record what this walking tick did; the first call each tick wins. */
    public void walkBranch(WalkBranch branch) {
        if (!enabled() || walkBranchTaken) return;
        walkBranchTaken = true;
        walkBranch[branch.ordinal()]++;
    }

    /**
     * Record why this tick's mine-vs-walk decision point did not enter MINING;
     * the first call each tick wins.
     *
     * @param offender the reachable block the decision was made about, or null
     * @param veto     {@link TargetSelector#candidateVeto} for that block — only
     *                 meaningful for {@link MineGate#NO_CANDIDATE}, and only asked
     *                 for there, since it costs a raycast
     */
    public void mineGate(MineGate gate, BlockPos offender, String veto) {
        if (!enabled() || mineGateTaken) return;
        mineGateTaken = true;
        mineGate[gate.ordinal()]++;
        if (gate != MineGate.NO_CANDIDATE || offender == null
                || mc.level == null || mc.player == null) {
            return;
        }
        BlockPos feet = mc.player.blockPosition();
        gateBlockId = BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(offender).getBlock())
            + " " + veto;
        gateDx = offender.getX() - feet.getX();
        gateDy = offender.getY() - feet.getY();
        gateDz = offender.getZ() - feet.getZ();
    }

    /**
     * Per-reason tally of why the nearest scanned blocks all failed reachability, as
     * {@code "pdn 6 occ 2"} — rendered inside the gate token as {@code nr[...]}.
     *
     * <p>{@link MineGate#NO_CANDIDATE} has named its own cause for a while;
     * {@code NO_REACHABLE} never did, and it is the bigger of the two. See
     * {@link BlockScanner#reachVeto}.
     */
    public String reachVetoTally = null;

    /** Record the reach-veto tally for this window (last writer wins, like every offender tag). */
    public void reachVetoes(String tally) {
        if (enabled()) reachVetoTally = tally;
    }

    /** Re-arm the once-per-tick census latches. */
    public void startTick() {
        walkBranchTaken = false;
        mineGateTaken = false;
    }

    public void tick() {
        if (!enabled()) { lastState = state.get(); return; }
        long now = MinerClock.nowMs();
        if (winStartMs == 0) winStartMs = now;

        switch (state.get()) {
            case MINING -> miningTicks++;
            case WALKING, RETURNING -> {
                walkingTicks++;
                if (mc.player != null) {
                    double dx = mc.player.getX() - lastWalkX;
                    double dz = mc.player.getZ() - lastWalkZ;
                    // NaN on the very first tick compares false, which is the wanted
                    // answer: there is nothing to measure against yet.
                    if (dx * dx + dz * dz < WALK_FROZEN_EPS_SQ) walkFrozenTicks++;
                }
            }
            case IDLE -> idleTicks++;
        }
        // Anchored every tick, not only on walking ticks: a stale anchor left over
        // from the previous walk run would read the first tick of the next one as
        // movement however frozen the body actually is.
        if (mc.player != null) {
            // Ground actually covered, accumulated before the anchor moves. `fwd%` says
            // the creep PRESSED forward and `pin` says it went nowhere for a whole
            // window; neither says how fast the body is really travelling, which is what
            // the human's `spd` is measured against.
            if (!Double.isNaN(lastWalkX)) {
                travelled += Math.hypot(mc.player.getX() - lastWalkX, mc.player.getZ() - lastWalkZ);
            }
            lastWalkX = mc.player.getX();
            lastWalkZ = mc.player.getZ();
            double py = mc.player.getY();
            if (Double.isNaN(windowStartY)) {
                windowStartY = py;
                yMin = yMax = py;
            } else {
                yMin = Math.min(yMin, py);
                yMax = Math.max(yMax, py);
            }
            windowEndY = py;
            if (mc.options != null && mc.options.keyJump.isDown()) jumpTicks++;
            // Airborne share and TAKEOFFS, against the human's. The bot's `hop` token
            // counts only the step-up driver's own jumps; these count the body actually
            // leaving the ground, whatever put it there.
            boolean onGround = mc.player.onGround();
            if (!onGround) airTicks++;
            if (wasOnGround && !onGround) takeoffs++;
            wasOnGround = onGround;
            float y = mc.player.getYRot(), p = mc.player.getXRot();
            if (!havePitchRange) {
                pitchMin = pitchMax = p;
                havePitchRange = true;
            } else {
                pitchMin = Math.min(pitchMin, p);
                pitchMax = Math.max(pitchMax, p);
            }
            if (haveLastLook) {
                float dYaw = Mth.wrapDegrees(y - lastYaw);
                double step = Math.hypot(dYaw, p - lastPitch);
                headTravelDeg += step;
                // Unwrapped, so the sector the sweep actually works is a real range and
                // does not collapse across the +/-180 seam. This is what `sweep-arc`
                // (45 degrees half-width) is to be judged against.
                unwrappedYaw += dYaw;
                yawMin = Math.min(yawMin, unwrappedYaw);
                yawMax = Math.max(yawMax, unwrappedYaw);
                // Same thresholds as ManualObserver, or the two lines do not compare.
                if (step < HEAD_STILL_DEG) headStillTicks++;
                else if (step > HEAD_SNAP_DEG) headSnapTicks++;
                else headGlideTicks++;
            }
            lastYaw = y;
            lastPitch = p;
            haveLastLook = true;
        }
        if (lastState != null && lastState != state.get()) stateFlips++;
        lastState = state.get();
        if (descent.capped()) cappedTicks++;
        if (descent.dwelling()) dwellTicks++;
        if (descent.walkHeld()) walkHoldTicks++;

        long elapsed = now - winStartMs;
        if (elapsed < 1000) return;

        int broke = brokeDown + brokeFlat;
        double bps = broke * 1000.0 / elapsed;
        double easesPerBlock = broke > 0 ? (double) transitions / broke : 0.0;
        double avgCand = miningTicks > 0 ? (double) candSum / miningTicks : 0.0;
        int fwdPct = miningTicks > 0 ? fwdTicks * 100 / miningTicks : 0;
        int roofPct = miningTicks > 0 ? roofTicks * 100 / miningTicks : 0;
        int frontPct = miningTicks > 0 ? frontDrillTicks * 100 / miningTicks : 0;
        // Depth-cap readout: "layers-below-top / cap c<pct>", where pct is the share
        // of the window the cap actually refused the floor. Both halves are needed:
        // the depth alone cannot tell a depth past the cap that the starvation valve
        // legitimately opened (c0%) from one the cap failed to bind (c high). "off"
        // when the cap does not apply, so the log never shows a meaningless depth for
        // a cap that isn't governing.
        // "off" ALONE IS NOT A READOUT. For hours this line printed the same bare "off"
        // whether the operator had disabled the brake or the code had silently exempted
        // it, while the miner bored to the bottom of the box. Naming the reason is what
        // turns "the brake is not engaging" into a diagnosis instead of a question.
        boolean bandGoverns = cfg.feetBandGoverns();
        boolean capOn = bandGoverns && cfg.maxDescentDepth.get() > 0;
        int winTicks = miningTicks + walkingTicks + idleTicks;
        int capPct = winTicks > 0 ? cappedTicks * 100 / winTicks : 0;
        String depthStr = (capOn && descent.cycleTopY() != Integer.MIN_VALUE && mc.player != null)
            ? (descent.cycleTopY() - mc.player.blockPosition().getY()) + "/" + cfg.maxDescentDepth.get()
                + " c" + capPct + "%"
            : offReason(bandGoverns, cfg.maxDescentDepth.get());
        // Layer-dwell readout: "<age>/<dwell> dw<pct>%" — how long the current layer
        // has been worked, the configured dwell, and the share of the window the
        // floor was actually held shut. The cap says how deep; this says how fast,
        // and the pair is what makes a runaway depth readable: depth climbing with
        // dw0% is the brake never engaging, depth climbing with dw high would mean
        // something is mining the floor behind it.
        int dwellSet = cfg.layerDwellTicks.get();
        String dwellStr = (bandGoverns && dwellSet > 0)
            ? Math.min(descent.layerAgeTicks(), dwellSet) + "/" + dwellSet
                + " dw" + (winTicks > 0 ? dwellTicks * 100 / winTicks : 0) + "%"
            : offReason(bandGoverns, dwellSet);
        // walk-before-descend readout, appended to the dwell token because it is the third
        // brake on the same floor: "wh<pct>%" is the share of the window a walkable mass at
        // or above the feet refused it. Depth climbing with wh0% is the veto never engaging;
        // 0 BPS with wh100% is the veto holding for a mass the body cannot reach, and the
        // walk exclusions are then the thing to read. Suppressed when the knob is off so the
        // line never carries a permanently-zero field.
        if (bandGoverns && cfg.walkBeforeDescend.get() > 0) {
            dwellStr += " wh" + (winTicks > 0 ? walkHoldTicks * 100 / winTicks : 0) + "%";
        }
        // Break-gate census: every sweep tick that made no progress, by reason.
        // Only non-zero blockers are listed (the line is already chat-width), and
        // "-" means the sweep was never gated this window — which itself rules the
        // whole class of "head sweeps, nothing breaks" bugs out for that second.
        // `dly N` inside that census is vanilla's own post-break window — five ticks a
        // block in which nothing can break, absent entirely from a one-shot mine and half
        // the cycle on a mine the tool grinds. `lost n/blocks` is the other half of the
        // grinding economy: breaks paid for and thrown away, which no counter on this line
        // could show before. Both suppressed when zero.
        String blkStr = BreakGatePolicy.census(blocked)
            + BreakGatePolicy.typeTally(wlTypes)
            + BreakGatePolicy.offenderTag(wlBlockId, wlDx, wlDy, wlDz)
            + (cursorGrabs > 0 ? " grab " + cursorGrabs : "")
            + (progressAborts > 0
                ? String.format(" lost %d/%.1f", progressAborts, progressLostBlocks) : "")
            + (airborneBreakTicks > 0 ? " airbrk " + airborneBreakTicks : "");
        // ...and what the head was TRYING to look at while that gate fired. Read as a
        // pair with `blk`: same block means the gate and the scan disagree about one
        // block, different block means the head is not where the aim asked. See the
        // aim fields for why the line was unreadable without it.
        String aimStr = aimBlockId == null ? "-"
            : BreakGatePolicy.offenderTag(aimBlockId, aimDx, aimDy, aimDz).trim()
                + (aimOwnColumn ? " col" : "") + String.format(" off%.0f", aimOffDeg);
        String wlkStr = WalkBranch.census(walkBranch);
        // Body-pin readout: how many times the creep held the body forward for a
        // whole window without it moving, and what it was leaning on. "fwd 100%"
        // with a healthy BPS reads as perfect health on every other token in this
        // line; this is the one that separates "eating into a face" from "pressed
        // against something it will never break, mining the mass beside it".
        String pinStr = pinFires + BreakGatePolicy.offenderTag(pinBlockId, pinDx, pinDy, pinDz);
        // Why the miner was walking at all, and whether it got anywhere while doing
        // it. `wlk` says what the tick did; these two say why it had to and what it
        // achieved — the pair that tells a legitimate trek from a stand-spot vigil
        // waiting out the no-progress clock. See MineGate.
        String gateStr = MineGate.census(mineGate)
            + (reachVetoTally == null ? "" : " nr[" + reachVetoTally + "]")
            + BreakGatePolicy.offenderTag(gateBlockId, gateDx, gateDy, gateDz);
        // Climb readout: hops taken / hops refused as unmountable, plus the last face
        // that refused one. The reported bug was jumping at things a vanilla jump can
        // never clear, and a jump key is invisible in every other counter on this line
        // — a bounce at a wall and a legitimate trek both render as walking ticks.
        String hopStr = hopsTaken + "/" + hopsRefused
            + BreakGatePolicy.offenderTag(hopBlockId, hopDx, hopDy, hopDz);
        // Step-ascent readout: the live state word, layers gained, carves abandoned. The
        // word matters more than the counters. Bare `off` is now the ONLY genuinely
        // uninformative case (no player/world yet) — `off:cfg`/`off:state`/`off:dwell` name
        // a specific silent cause instead, and `off:dwell` in particular is what a
        // correctly paced, WORKING ascent looks like for most of every layer, not a
        // failure. `cool` is a column written off within the last few seconds, distinct
        // from `arm` (the trigger fired on a column that was never carvable to begin
        // with); `c n/3` means it is carving; and `hop` with no `up` means the carve
        // works and the jump does not.
        // `m<up>/<here>/<down>` is the vertical comparison's own input: mass two bands above the
        // feet, at them, below them. `off:mass` with the three roughly equal is the comparison
        // correctly declining to move on a uniform wall; `off:mass` with `up` pinned at 0 all
        // session means the band above is genuinely empty, not that the measure is broken.
        String ascStr = ascState
            + " m" + ascMassUp + "/" + ascMassHere + "/" + ascMassDown
            + " up" + ascClimbs + " x" + ascAbandons
            + (ascLadderTicks > 0 ? " lad" + ascLadderTicks : "")
            + (strandedEscapeTicks > 0 || crumbParkTicks > 0
                ? " strand" + strandedEscapeTicks + "/" + crumbParkTicks
                    + " [c" + strandClimbTicks + " w" + strandWalkTicks
                    + " d" + strandDigTicks + " s" + strandStuckTicks + "]"
                    + (strandFutileTicks > 0 ? " fut" + strandFutileTicks : "")
                    + (strandDestScan ? " dscan" : "")
                    + (strandAnchorDist >= 0
                        ? String.format(" a%.1f st%d", strandAnchorDist, strandStalled ? 1 : 0)
                        : "")
                : "")
            + (paceHoldTicks > 0 ? " pace" + paceHolds + "/" + paceHoldTicks : "")
            + (volProfile != null ? " " + volProfile : "")
            + (ladderArrestTicks > 0 ? " lad" + ladderArrestTicks : "")
            + (routeFires > 0
                ? String.format(" route%d/%.1f", routeFires, (double) routeLinks / routeFires)
                : "")
            + (descUpper >= 0
                ? String.format(" dsc u%d/%d now%d lvl%d",
                    descUpper, cfg.descendLeftoverMax.get(), descNowTicks, descLevel)
                : "")
            + (aimxTicks > 0
                ? " aimx" + aimxTicks + "/" + aimxSeen
                    + " st" + aimxStuck + " sta" + aimxStance + " sp" + aimxStep
                    + " r" + aimxRange + " g" + aimxGate + " air" + aimxAir
                    + " h" + aimxHard + " t" + aimxTool + " ac" + aimxAcc + " v" + aimxVis
                : "");
        // Turn-economy readout: refused / rescued, and what the last refusal was about.
        // `park` closes the accounting hole: a refusal used to consume ticks that no
        // token on this line counted, so `state M21` never reconciled with the breaks.
        String turnStr = turnRefusals + "/" + turnVetoRescued
            + (turnRefusals > 0
                ? String.format(" <h%.0f a%.0f>", turnRefusedHarvest, turnRefusedAngle)
                : "")
            + (turnVetoOffTicks > 0 ? " off" + turnVetoOffTicks : "")
            + (turnParkTicks > 0 ? " park" + turnParkTicks : "");
        // The shape of the hole, not of the decisions. `col` is distinct horizontal
        // columns broken; the four counts are heights off the feet. A 1x2 bore reads
        // `col ~N dy 0/N/N/0` with N tracking the blocks advanced; a worked face reads
        // many more columns with all four buckets populated.
        String shapeStr = shapeColumns.size() + "col dy " + shapeDy[0] + "/" + shapeDy[1]
            + "/" + shapeDy[2] + "/" + shapeDy[3] + " ceil " + ceilingBreaks;
        // The bot's own head speed, in the same units the observe line prints for the
        // human — that pair is the comparison sweep-speed is tuned on.
        double headDegPerSec = headTravelDeg * 1000.0 / elapsed;
        // The four tokens that make this line comparable to the human's, added after the
        // 2026-08-04 side-by-side showed the two lines shared only three metrics: how long
        // the head sat somewhere nothing could break, the SHAPE of its motion rather than
        // the mean, how far off the mass it works is, and whether it climbs.
        // `dead <gated>/<longest run> still<n>`: of the gated ticks, the ones the head spent
        // motionless. That split is the diagnosis the 2026-08-07 session had to be
        // reconstructed offline to get — gated ticks with a MOVING head are transit and are
        // meant to be there, the same ticks with it STILL are the park DeadAimPolicy ends.
        // `still` near the gated total is a head that never glides; `still 0` beside a live
        // `dead` count means the shorter threshold is costing nothing and buying nothing.
        String deadStr = deadAim == null ? "-"
            : deadAim.windowTicks() + "/" + deadAim.windowLongestRun()
                + (deadAim.windowStillTicks() > 0 ? " still" + deadAim.windowStillTicks() : "");
        String headShape = headStillTicks + "/" + headGlideTicks + "/" + headSnapTicks;
        // The shelf rides on the roof word rather than taking a token of its own: it is only
        // ever read beside that word, and on a line this long an always-present token that is
        // blank most of the time costs more than it tells. Suppressed when nothing is
        // overhead, which is the majority of windows.
        String roofStr = shelfColumns == 0 ? roofState
            : String.format("%s [%dc own%d alt%s]", roofState, shelfColumns, shelfOwnBlocks,
                shelfAltDist < 0 ? "-" : String.format("%.1f", shelfAltDist));
        double meanDist = breakDistN > 0 ? breakDistSum / breakDistN : 0;
        double dY = (Double.isNaN(windowStartY) || Double.isNaN(windowEndY))
            ? 0 : windowEndY - windowStartY;
        double yRange = Double.isNaN(windowStartY) ? 0 : yMax - yMin;
        double speed = travelled * 1000.0 / elapsed;
        int airPct = winTicks > 0 ? airTicks * 100 / winTicks : 0;
        // door <broke>/<budget> miss <ticks> <last door>. The offender tag is shared with
        // the whitelist gate's on purpose — same question, same rendering.
        // scan <min>..<max>: state-independent, unlike cand~. One number when it never moved.
        String scanStr = scanSizeMax == 0 && scanSizeMin == Integer.MAX_VALUE ? "-"
            : scanSizeMin == scanSizeMax ? String.valueOf(scanSizeMax)
                : scanSizeMin + ".." + scanSizeMax;
        // Suppressed unless the state actually sat in IDLE — on a working window it would
        // be three zeroes on an already long line.
        String idleStr = idleTicks == 0 ? ""
            : String.format(" idle r%d w%d g%d", idleNoReach, idleNoWalk, idleGated);
        // ...and the walk-target census only while there is an IDLE run to explain.
        String wtStr = (idleTicks == 0 || wtScanned < 0) ? ""
            : String.format(" wtgt %d bur%d wx%d sx%d via%d",
                wtScanned, wtBuried, wtWalkExcluded, wtStuckExcluded, wtViable)
                + (wtReachProbed > 0 ? String.format(" rch%d/%d", wtReachFailed, wtReachProbed) : "");
        String chainStr = (chainFires == 0 && chainPassFallback == 0 && faceDrifts == 0
                && chainCalls == 0) ? ""
            : String.format(" | chain %d/%d len%.1f pass%d no p%d r%d s%d drift%d/%.0f",
                chainFires, chainCalls,
                chainFires > 0 ? (double) chainLinks / chainFires : 0.0,
                chainPassFallback, chainNoPool, chainNoRun, chainNoStroke,
                faceDrifts, faceDriftDeg);
        String toolStr = !cfg.autoTool.get() ? ""
            : String.format(" | tool %d held%d", toolSwaps, toolHeld);
        int brokeAll = brokeDown + brokeFlat;
        String glideStr = glideBudgetDeg <= 0 ? ""
            : String.format(" | glide duty %.0f%% deg/blk %.1f link %.1f dry %d path %.1f n%d",
                100.0 * glideSpentDeg / glideBudgetDeg,
                brokeAll > 0 ? headTravelDeg / brokeAll : 0.0,
                glidePathN > 0 ? (double) glideLinks / glidePathN : 0.0,
                glideDry,
                glidePathN > 0 ? (double) glidePathSum / glidePathN : 0.0,
                glidePathN);
        String pbStr = !cfg.packetBreak.get() ? ""
            : String.format(" | pb %d/%d skip w%d r%d gb%d gf%d v%d cd%d rt%d same%d none%d mis%d key%d cone%d[%d/%d/%d/%d] set%d agr%d ng%d",
                pbFired, pbLanded, pbSkipWanted, pbSkipReach, pbSkipGrindBlock,
                pbSkipGrindInFlight, pbSkipVanilla, pbSkipCooling, pbSkipRate, pbSkipSame,
                pbNoTarget, pbMisjudged, rateHeldTicks, pbSkipCone,
                coneBuckets[0], coneBuckets[1], coneBuckets[2], coneBuckets[3],
                pbSkipSettle, airGrindHeldTicks, noGrindHeldTicks)
                + BreakGatePolicy.typeTally(gbTypes)
                + fastBreakTag();
        int brokeAimN = brokeAim[0] + brokeAim[1] + brokeAim[2] + brokeAim[3];
        String brkStr = brokeAimN == 0 ? ""
            : String.format(" | brk %d off[<10:%d <25:%d <45:%d 45+:%d] look%.0f%% "
                    + "| named %d off[<10:%d <25:%d <45:%d 45+:%d] look%.0f%%",
                brokeAimN, brokeAim[0], brokeAim[1], brokeAim[2], brokeAim[3],
                100.0 * brokeAim[0] / brokeAimN,
                brokeNamed, brokeAimNamed[0], brokeAimNamed[1], brokeAimNamed[2],
                brokeAimNamed[3], brokeNamed == 0 ? 0.0 : 100.0 * brokeAimNamed[0] / brokeNamed);
        String steepStr = steepestAimSrc == null ? ""
            : String.format(" <%s %.0f>", steepestAimSrc, steepestAimPitch);
        String doorStr = doorsBroke + "/" + BreakthroughPolicy.DOOR_BUDGET
            + " miss " + doorMissTicks
            + BreakGatePolicy.offenderTag(doorBlockId, doorDx, doorDy, doorDz);
        // Log only, never chat. The window line is 1500 characters of census once a second
        // and it drowns the chat it shares with the server's own output; `latest.log` holds
        // the same lines with far more history than a chat buffer does, and reading them
        // there is how every measurement in this file was actually taken.
        SmoleAddon.LOG.info(String.format("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "head %.0f deg/s | "
                + "stall %d | state M%d W%d I%d flips %d | shape %s | fwd %d%% ledge %d roof %d%% %s front %d%% cmt %d reseed %d turn %s depth %s "
                + "| dwell %s | scan %s cand~%.1f | stuck %d/%d%s | latch %d xtgt %d "
                + "| dead %s | hd %s | yaw %.0f pitch %.0f..%.0f%s | spd %.1f b/s | dist %.1f "
                + "| air %d%% jmp %d takeoff %d dis%d dY %+.1f Yrng %.1f "
                + "%s| blk %s | aim %s | wpr %d appr %d door %s | wlk %s | froze %d | why %s | pin %s | hop %s | asc %s%s%s%s%s | fs %s",
            elapsed / 1000.0, bps, brokeDown, brokeFlat, easesPerBlock,
            snaps, transitions, headDegPerSec,
            stallTicks, miningTicks, walkingTicks, idleTicks,
            stateFlips, shapeStr + idleStr + wtStr, fwdPct, ledgeHolds, roofPct, roofStr,
            frontPct, commitTicks, reseeds, turnStr,
            depthStr, dwellStr, scanStr,
            avgCand, stuckExcluded, exclusions.stuckSize(),
            aimStallExcluded > 0 ? " aim" + aimStallExcluded : "", latchTicks,
            noBlockTargetTicks, deadStr, headShape, yawMax - yawMin, pitchMin, pitchMax, steepStr,
            speed, meanDist, airPct, jumpTicks, takeoffs, dismountTicks, dY, yRange, brkStr, blkStr, aimStr,
            walkPastReachable, approachHolds, doorStr, wlkStr,
            walkFrozenTicks, gateStr, pinStr, hopStr, ascStr, chainStr, toolStr, glideStr, pbStr, failsafeToken));

        winStartMs = now;
        clearWindow();
    }

    /**
     * The rotation lattice the head is quantised onto, or 0 when it is not — smooth camera
     * runs vanilla's own deltas through a smoother, so there is no lattice to match and
     * {@code GcdQuantizer} stands down. Printed because "is the quantiser on, and at what
     * spacing" is otherwise a question no log can answer.
     */
    private float mouseQuantum() {
        return mc.options == null || mc.options.smoothCamera ? 0f
            : GcdQuantizer.quantum(mc.options.sensitivity().get());
    }

    /**
     * Sample the scanner's wanted-block count. Called once a tick by the module, before the
     * state machine runs, so it is written on every tick regardless of which state that
     * tick ends up in — which is the entire point. See {@link #scanSizeMax}.
     */
    public void sampleScan(int size) {
        if (size < scanSizeMin) scanSizeMin = size;
        if (size > scanSizeMax) scanSizeMax = size;
    }

    /** Record the branch that produced an aim, keeping the steepest DOWNWARD one in the
     *  window. See {@link #steepestAimSrc}. */
    public void recordAimSource(String src, float pitch) {
        if (src != null && pitch > steepestAimPitch) {
            steepestAimPitch = pitch;
            steepestAimSrc = src;
        }
    }

    /**
     * Why a feet-band brake is not reading out — never a bare "off".
     *
     * <p>{@code off:mode} the mine mode is not Sweep, which is the only mode the
     * feet band governs; {@code off:cfg} the operator zeroed the setting. A third
     * reason, {@code off:layer}, went with layer mining — the area's own band used
     * to make the brake redundant by design, and that exemption being invisible on
     * this line is what cost the 2026-08-04 session.
     */
    private String offReason(boolean bandGoverns, int setting) {
        if (!bandGoverns) return "off:mode";
        return setting <= 0 ? "off:cfg" : "off";
    }

    private void clearWindow() {
        brokeDown = brokeFlat = 0;
        shapeColumns.clear();
        Arrays.fill(shapeDy, 0);
        ceilingBreaks = 0;
        miningTicks = walkingTicks = idleTicks = 0;
        stateFlips = stallTicks = transitions = snaps = 0;
        candSum = walkPastReachable = approachHolds = fwdTicks = ledgeHolds = roofTicks = 0;
        scanSizeMin = Integer.MAX_VALUE;
        scanSizeMax = 0;
        idleNoReach = idleNoWalk = idleGated = 0;
        wtScanned = -1;
        wtBuried = wtWalkExcluded = wtStuckExcluded = wtViable = 0;
        wtReachProbed = wtReachFailed = 0;
        chainFires = chainLinks = chainPassFallback = faceDrifts = 0;
        chainCalls = chainNoPool = chainNoRun = chainNoStroke = 0;
        faceDriftDeg = 0f;
        toolSwaps = toolHeld = 0;
        glideBudgetDeg = glideSpentDeg = 0;
        glideLinks = glideDry = glidePathSum = glidePathN = 0;
        pbFired = pbLanded = pbMisjudged = 0;
        rateHeldTicks = 0;
        airGrindHeldTicks = 0;
        noGrindHeldTicks = 0;
        pbSkipCone = 0;
        pbSkipSettle = 0;
        java.util.Arrays.fill(brokeAim, 0);
        java.util.Arrays.fill(brokeAimNamed, 0);
        brokeNamed = 0;
        ascLadderTicks = 0;
        java.util.Arrays.fill(coneBuckets, 0);
        dismountTicks = 0;
        pbSkipWanted = pbSkipReach = pbSkipGrindBlock = 0;
        pbSkipGrindInFlight = pbSkipVanilla = pbSkipCooling = pbSkipRate = 0;
        pbSkipSame = pbNoTarget = 0;
        steepestAimSrc = null;
        steepestAimPitch = -999f;
        doorsBroke = doorMissTicks = 0;
        doorBlockId = null;
        cursorGrabs = 0;
        headStillTicks = headGlideTicks = headSnapTicks = 0;
        breakDistSum = 0;
        breakDistN = 0;
        jumpTicks = airTicks = takeoffs = 0;
        windowStartY = windowEndY = Double.NaN;
        yMin = yMax = 0;
        travelled = 0;
        unwrappedYaw = yawMin = yawMax = 0;
        havePitchRange = false;
        // Window census only — the LIVE run must survive, or a stall straddling the
        // window boundary would hand the veto back to a head still parked on dead mass
        // once a second for as long as it lasted. See DeadAimPolicy#clearWindow.
        if (deadAim != null) deadAim.clearWindow();
        stuckExcluded = aimStallExcluded = frontDrillTicks = commitTicks = reseeds = turnRefusals = turnVetoRescued = 0;
        turnRefusedHarvest = turnRefusedAngle = 0f;
        turnVetoOffTicks = turnParkTicks = 0;
        strandedEscapeTicks = crumbParkTicks = 0;
        strandClimbTicks = strandWalkTicks = strandDigTicks = strandStuckTicks = 0;
        strandFutileTicks = 0;
        strandDestScan = false;
        paceHolds = paceHoldTicks = 0;
        strandAnchorDist = -1;
        descUpper = -1;
        descLevel = 0;
        descNowTicks = 0;
        strandStalled = false;
        aimxTicks = 0;
        ladderArrestTicks = 0;
        routeFires = routeLinks = 0;
        headTravelDeg = 0;
        latchTicks = noBlockTargetTicks = cappedTicks = 0;
        dwellTicks = walkHoldTicks = pinFires = 0;
        walkFrozenTicks = 0;
        hopsTaken = hopsRefused = 0;
        ascClimbs = ascAbandons = 0;
        progressAborts = 0;
        progressLostBlocks = 0f;
        airborneBreakTicks = 0;
        wlBlockId = null;
        aimBlockId = null;
        aimOffDeg = 0f;
        aimOwnColumn = false;
        wlTypes.clear();
        gbTypes.clear();
        pinBlockId = null;
        gateBlockId = null;
        reachVetoTally = null;
        hopBlockId = null;
        Arrays.fill(blocked, 0);
        Arrays.fill(walkBranch, 0);
        Arrays.fill(mineGate, 0);
    }
}
