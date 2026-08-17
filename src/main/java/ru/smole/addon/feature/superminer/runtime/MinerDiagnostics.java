package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import ru.smole.addon.SmoleAddon;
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
                + "list %s (wl %d bl %d) | onlyPickaxe %s | returnToArea %s",
            cfg.mineMode.get(), cfg.useArea.get(), cfg.range.get(), cfg.nearMassGate(),
            cfg.maxDescentDepth.get(), cfg.layerDwellTicks.get(),
            cfg.rotate.get(), cfg.minPitch.get(), cfg.maxPitch.get(),
            cfg.usePathfinder.get(), cfg.autoWalk.get(), cfg.allowJump.get(), cfg.allowSprint.get(),
            cfg.pauseMiningWhileMoving.get(), cfg.creepIntoWall.get(), cfg.useSneak.get(),
            cfg.listMode.get(), cfg.whitelist.get().size(), cfg.blacklist.get().size(),
            cfg.onlyPickaxe.get(), cfg.returnToArea.get());
        SmoleAddon.LOG.info(line);
        // Handed through as an ARGUMENT, never as the format. Meteor's ChatUtils runs
        // whatever it is given through String.format, so an already-formatted line is
        // formatted a second time: the moment any token above renders a literal percent
        // sign, the second pass reads it as a conversion and throws
        // UnknownFormatConversionException out of onActivate, before the module has done
        // anything. That is not hypothetical — it shipped once, when this line carried a
        // "clear %d%%" token. Keep the "%s" wrapper whatever the tokens become.
        if (enabled()) ChatUtils.info("%s", line);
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
            + " up" + ascClimbs + " x" + ascAbandons;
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
        String doorStr = doorsBroke + "/" + BreakthroughPolicy.DOOR_BUDGET
            + " miss " + doorMissTicks
            + BreakGatePolicy.offenderTag(doorBlockId, doorDx, doorDy, doorDz);
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "head %.0f deg/s | "
                + "stall %d | state M%d W%d I%d flips %d | shape %s | fwd %d%% ledge %d roof %d%% %s front %d%% cmt %d reseed %d turn %s depth %s "
                + "| dwell %s | cand~%.1f | stuck %d/%d | latch %d xtgt %d "
                + "| dead %s | hd %s | yaw %.0f pitch %.0f..%.0f | spd %.1f b/s | dist %.1f "
                + "| air %d%% jmp %d takeoff %d dY %+.1f Yrng %.1f "
                + "| blk %s | aim %s | wpr %d appr %d door %s | wlk %s | froze %d | why %s | pin %s | hop %s | asc %s | fs %s",
            elapsed / 1000.0, bps, brokeDown, brokeFlat, easesPerBlock,
            snaps, transitions, headDegPerSec,
            stallTicks, miningTicks, walkingTicks, idleTicks,
            stateFlips, shapeStr, fwdPct, ledgeHolds, roofPct, roofStr,
            frontPct, commitTicks, reseeds, turnStr,
            depthStr, dwellStr,
            avgCand, stuckExcluded, exclusions.stuckSize(), latchTicks,
            noBlockTargetTicks, deadStr, headShape, yawMax - yawMin, pitchMin, pitchMax,
            speed, meanDist, airPct, jumpTicks, takeoffs, dY, yRange, blkStr, aimStr,
            walkPastReachable, approachHolds, doorStr, wlkStr,
            walkFrozenTicks, gateStr, pinStr, hopStr, ascStr, failsafeToken);

        winStartMs = now;
        clearWindow();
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
        stuckExcluded = frontDrillTicks = commitTicks = reseeds = turnRefusals = turnVetoRescued = 0;
        turnRefusedHarvest = turnRefusedAngle = 0f;
        turnVetoOffTicks = turnParkTicks = 0;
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
        pinBlockId = null;
        gateBlockId = null;
        reachVetoTally = null;
        hopBlockId = null;
        Arrays.fill(blocked, 0);
        Arrays.fill(walkBranch, 0);
        Arrays.fill(mineGate, 0);
    }
}
