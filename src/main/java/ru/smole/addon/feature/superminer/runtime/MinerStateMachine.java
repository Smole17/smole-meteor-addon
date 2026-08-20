package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.utils.player.Rotations;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superminer.*;
import ru.smole.addon.mixin.IMultiPlayerGameModeAccessor;
import ru.smole.addon.pathfinder.ClimbProbe;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * SuperMiner's IDLE / MINING / WALKING / RETURNING state machine.
 *
 * <p>Split out of {@link SuperMiner} purely for size: the module had grown past
 * 6000 lines and the machine — the transitions, the four state ticks and the
 * MINING-only body control (creep, dig-down stance, break-gate census) — is the
 * one part of it with a clean seam. Everything here is decision and actuation
 * <em>sequencing</em>; the world probes, the block scan, the rotation drivers,
 * the settings and the diagnostics all stay on the module, which this class
 * holds as {@code m}.
 *
 * <p>The seam is deliberately lopsided: this class reaches into the module
 * freely, while the module reaches back only through the eleven package-visible
 * members grouped at the top — the lifecycle ({@link #reset()},
 * {@link #shutdown()}), the per-tick entry ({@link #tick()}), the two
 * transitions the module still drives itself ({@link #setState},
 * {@link #tickMining()}, both reached from {@code giveUpWalk}), the two break
 * notifications ({@link #onBlockBroke()}, {@link #onBlockExcluded()}) and the
 * three readouts the render frame and the break gate sample
 * ({@link #state()}, {@link #sweepStepSpeed()}, {@link #crosshairOnTarget()}).
 * Everything else here is private, so "who owns this piece of state" has an
 * answer rather than a convention.
 *
 * <p>It holds the collaborators it actually uses, not the module. It used to
 * hold {@code SuperMiner} and reach ~97 of its members across ~250 sites, which
 * is why nothing in either class could be reasoned about alone.
 */
public final class MinerStateMachine {

    // =========================================================================
    // Constants
    // =========================================================================

    /** Sweep mode: the pass endpoint counts as "reached" (repick a new far block)
     *  once the head is within this angle of it — about half a block at reach. */
    private static final float SWEEP_ENDPOINT_REACHED_DEG = 8f;
    /** A held pass whose glide line still crosses no more than this much mass (the
     *  endpoint block itself counts 1, or 2 when it is body-level) has nothing left to
     *  mow and is dropped in favour of a fresh pick. */
    private static final float SWEEP_SPENT_PASS_HARVEST = 2f;
    private static final int EMPTY_CANDIDATE_GRACE = 3;
    // Consecutive ticks the pass pick must come back refused before the refusal is
    // acted on. Acting on one tick is expensive out of all proportion to the evidence:
    // a refusal costs a 20-tick MINING ban plus a 30-second walk-exclusion of the whole
    // cluster, and a single tick can read as "nothing worth turning for" without the
    // face having changed at all — a raycast flicker drops the candidates, a block is
    // briefly occluded, or the very first tick after arriving from a walk still carries
    // the walk heading and measures every turn from the wrong place. Same idiom and the
    // same reason as EMPTY_CANDIDATE_GRACE above.
    private static final int TURN_REFUSAL_GRACE = 3;
    // Sweep speed-first: consecutive MINING ticks the local face must stay thin
    // (mineBeatsWalk says "walk to a denser mass") before abandoning the
    // stragglers and moving on. A short grace so eating THROUGH a wall — a brief
    // dip in reachable count — does not flap MINING<->WALKING. ~0.25s.
    private static final int STRAGGLER_ABANDON_TICKS = 5;
    // Sweep anti-spin: the widest turn a single pass may command, measured from the
    // live head to the picked endpoint (see SweepPassPolicy). The working sector
    // (sweep-arc) says WHERE the head may point; this says how much of it may be
    // crossed in one go, so a wide sector is swept in passes instead of one whip.
    // Sized just above half the default sector so a full traverse is two passes.
    private static final float SWEEP_MAX_STROKE_DEG = 50f;
    // How far the frozen sweep sector may follow the remaining mass, per pass. Freezing
    // the heading is what stops the head spinning; freezing it for the whole MINING
    // episode is what makes the sweep lawnmower inside a cleared cone while the face it
    // should be eating sits just past the edge. Drifting it at the end of a pass, by no
    // more than this, is the middle ground. See SweepFacePolicy.
    private static final float SWEEP_FACE_DRIFT_DEG = 30f;
    // Sweep front-drill: before the wide farthest-by-angle sweep glides PAST it,
    // clear the block directly in front of and below the body. That block has a
    // steep aim pitch (close + below the eye) and sits BELOW the hull the wide-yaw
    // glide lines span, so a plain sweep never crosses it — it "mines the far
    // blocks and leaves the one right in front". Front-drill only fires for a block
    // within this half-window of the LIVE head yaw (dead ahead, not beside — a
    // near-but-beside block would win farthest-by-angle and pull the head off the
    // front column). A block subtends ~21° at the ~2.7-block near band.
    //
    // Measured from the CREEP BEARING, and it must be whatever the body is actually
    // travelling along — the gate's whole claim is "this is the block the body is
    // walking into". That used to be the live head, because the creep pressed a raw
    // W and W is head-relative; measuring from the frozen face back then left the
    // gate blind whenever the head sat >18° off it, which is most of the 45° sector,
    // and showed up as `front 0%` with a recurring `pin <… @ +0,+0,+1>` on a wanted
    // block. The creep now steers to creepBearing() through WalkSteerPolicy instead,
    // so the same claim points there. The two references are one decision and must
    // move together — keeping this on the live head after the creep left it would be
    // the identical blindness, mirrored. See FrontDrillPolicy's class doc.
    private static final float FRONT_DRILL_YAW_DEG = 18f;
    // ...and at least this far BELOW the current aim pitch (a block the head is
    // reaching OVER). Front-drill picks the NEAREST such block by eye distance
    // (nearest commits to one block and cannot ping-pong the way farthest-by-angle
    // would), latches it until it breaks, then resumes the parked far sweep.
    private static final float FRONT_DRILL_MIN_DROP_DEG = 8f;
    // Sweep stall watchdog: if the bot neither breaks a block nor advances for
    // this many ticks (~1.25s) it is wedged (creep mashing the body against a
    // non-mineable/occluding surface, crosshair pinned on a non-wanted block →
    // attack gated off → 0 BPS forever). Recover: stop creeping, exclude the
    // spot, walk elsewhere. STALL_MOVE_EPS_SQ = (0.2 block)^2 — below this net
    // move the body is not making forward progress.
    private static final int MINING_STALL_TICKS = 25;
    private static final double STALL_MOVE_EPS_SQ = 0.04;
    // Break-based stall watchdog: the movement watchdog above resets on ANY body
    // motion, so a head that keeps sliding (creep) while breaking NOTHING never
    // trips it ("moving but not mining" — e.g. a narrow corridor bored into an
    // occluded/empty pocket). Independently: this many consecutive MINING ticks
    // with ZERO breaks anywhere (regardless of motion) is a genuine 0-BPS wedge —
    // unstick the same way. Longer than the movement watchdog and any single
    // block's break time, so normal ~1-block/tick sweeping never trips it.
    private static final int NO_BREAK_STALL_TICKS = 30;
    // Sweep face re-seed: BEFORE the nuclear walk-away above, a shorter zero-break
    // stall usually means the FROZEN sweepFaceYaw went stale — the sweep+creep bored
    // the body-level corridor forward, so the frozen forward heading now points into
    // the dug-out pocket while the remaining mass has shifted to the side, and the
    // farthest-by-angle glide sweeps the crosshair across air / the non-wanted rim
    // (0 breaks). At this many zero-break ticks (~0.4s), re-seed the face from the
    // CURRENT candidate centroid + drop the endpoint so the aim re-anchors to where
    // the mass actually is — a cheap in-place re-aim that keeps MINING. Below the
    // movement/break watchdogs and above a legitimate small air-gap glide (a few
    // ticks), so healthy sweeping and short productive gap-crossings never trip it.
    private static final int NO_BREAK_RESEED_TICKS = 8;
    // How long a fired wedge watchdog bars MINING for. Without it the escape was
    // purely notional: excludeWalkCluster only touches the WALK-target exclusion
    // list, which the mine-vs-walk decision does not consult, so tickWalking
    // re-entered MINING in the same tick and enterState(MINING) wiped the very
    // counters that had just fired — the escape appearing in the log as `wlk mine`
    // on a window whose state census is W0 and whose flips are 0. One second: long
    // enough for the walk to move the body (which is what actually breaks a wedge),
    // short enough that a miner standing in good mass is not held off it. A real
    // break clears it early. See WedgeEscapeLatch.
    private static final int WEDGE_ESCAPE_TICKS = 20;
    // Body-pin watchdog: consecutive ticks the creep may hold the body forward
    // without it going anywhere before the obstacle in front is dealt with, and
    // the squared horizontal distance that counts as having gone somewhere.
    // 1.5s / 0.5 blocks — one broken front column moves the body a whole block, so
    // healthy eating-into-a-wall re-anchors several times inside one window, while
    // a body pressed against something that will not break never does.
    //
    // This is the ONLY watchdog that is not break-gated, and that is the point:
    // both wedge watchdogs above are zeroed by onBlockBroke(), so a miner pinned
    // against one block while the sweep mines the mass beside it at 13-18 BPS is
    // invisible to them (observed 2026-08-03: M20 W0, fwd 100%, stuck 0/0, healthy
    // BPS, body never advanced). See BodyPinPolicy.
    private static final int PIN_WINDOW_TICKS = 30;
    private static final double PIN_PROGRESS_EPS_SQ = 0.25;
    // Past this squared horizontal displacement a WALKING excursion was a real
    // reposition, so the committed mining heading is stale and target selection
    // re-syncs to the live head. (1.5 blocks)^2. See AimReferencePolicy.
    private static final double AIM_REF_REPOSITION_DISTSQ = 2.25;
    /** Consecutive WALKING ticks without getting any closer before the approach is
     *  written off. 3 seconds; see WalkProgressPolicy for why the anchor is sticky. */
    private static final int WALKING_STUCK_THRESHOLD = 60;

    // =========================================================================
    // Collaborators
    // =========================================================================

    /** Same instance {@code Module} resolves in its own constructor, which has
     *  already run by the time this field initialiser does. */
    private final Minecraft mc = Minecraft.getInstance();

    /** The module this machine drives; every world probe and setting lives there. */
    private final MinerSettings cfg;
    private final MiningArea area;
    private final BlockScanner scanner;
    private final DescentGovernor descent;
    private final AscentGovernor ascent;
    private final TargetSelector selector;
    private final HeadDriver head;
    private final Walker walker;
    private final BreakDriver breaker;
    private final PositionBreaker positionBreaker;

    /**
     * The server's own break ceiling, shared with {@link PositionBreaker}.
     *
     * <p>Held here as well because a budget is only a bound if every producer asks before
     * spending it, and the crosshair aperture spends it without a packet of ours: vanilla
     * breaks whatever the attack key rests on. Gating only the named break left the key
     * running past the budget — measured at a peak of 55 breaks in two seconds against
     * {@code AntiNuker}'s limit of 55. See {@link BreakRateLimiter}.
     */
    private final BreakRateLimiter breakRate;

    /**
     * Consecutive ticks the body has been off the ground.
     *
     * <p>Vanilla mines at a fifth speed off the ground and the module already exceeds 20 BPS
     * whenever it is on it, so this is the module's largest remaining throughput term rather
     * than a movement detail. See {@link GroundingPolicy}.
     */
    private int airborneTicks = 0;
    /** Last tick's stance, for the landing edge AirborneGrindPolicy keys on. */
    private boolean wasAirborne = false;
    private final PathPilot path;
    private final MinerDiagnostics diag;

    /** The block the miner has committed to, and the one it will take next. Owned
     *  here because this is what writes them; the renderer and the break driver
     *  read them back through the accessors below. */
    private BlockPos targetBlock = null;
    private BlockPos nextTarget = null;

    /** Last tick's vanilla break state, for {@link #sampleBreakProgress()}: which block
     *  progress stood on, how much of it, and what block it was. The type is kept because
     *  "the progress is gone" alone cannot tell a finished break from an abandoned one —
     *  vanilla zeroes the field for both — and only the block still standing says which. */
    private BlockPos lastBreakPos = null;
    private float lastBreakProgress = 0f;
    private Block lastBreakBlock = null;

    /** Sweep target budget = expected break ticks + this margin (MightyMiner uses 40). */
    private static final int SWEEP_FAILSAFE_TICKS = 40;
    /** Farther than this from the area, give up returning. */
    private static final int MAX_RETURN_DISTANCE = 32;
    private SweepAimController sweep = new SweepAimController(SWEEP_FAILSAFE_TICKS, 100, new Random());

    public MinerStateMachine(MinerSettings cfg, MiningArea area, BlockScanner scanner,
                             DescentGovernor descent, AscentGovernor ascent,
                             TargetSelector selector, HeadDriver head,
                             Walker walker, BreakDriver breaker, PathPilot path,
                             MinerDiagnostics diag, PositionBreaker positionBreaker,
                             BreakRateLimiter breakRate) {
        this.cfg = cfg;
        this.area = area;
        this.scanner = scanner;
        this.descent = descent;
        this.ascent = ascent;
        this.selector = selector;
        this.head = head;
        this.walker = walker;
        this.breaker = breaker;
        this.path = path;
        this.diag = diag;
        this.positionBreaker = positionBreaker;
        this.breakRate = breakRate;
        // The census the sweep's aim economy runs on is the same object the log reads,
        // so the two can never disagree about how long the head sat on dead mass.
        diag.deadAim = deadAim;
    }

    public BlockPos targetBlock() {
        return targetBlock;
    }

    public BlockPos nextTarget() {
        return nextTarget;
    }

    // =========================================================================
    // State
    // =========================================================================

    private MinerState state = MinerState.IDLE;

    // --- the Sweep episode: latches that survive from tick to tick within one
    //     MINING run and are re-seeded on entry (see enterState) ---
    private long sweepEndpointId = Long.MIN_VALUE;   // current Sweep pass endpoint (a far block), held until reached
    // The run of blocks the current pass travels along, in order: [0] is the block the
    // crosshair is on and the last entry is the endpoint. Empty when nothing lay along
    // the vector and the tuned pass pick chose the endpoint instead. See SweepChainPolicy.
    private long[] sweepChain = EMPTY_CHAIN;
    /** The chain's aim points, parallel to {@link #sweepChain} and built with it, so the
     *  head can WALK the pass instead of stopping at its endpoint. Only ever handed over
     *  when the tick's aim really is the chain endpoint; see SweepPathGlide. */
    private float[] sweepPathYaw = new float[0], sweepPathPitch = new float[0];
    private static final long[] EMPTY_CHAIN = new long[0];
    private long frontDrillId = Long.MIN_VALUE;      // latched front-drill block, held until it breaks (drops out of candidates)
    private float sweepFaceYaw;                       // frozen forward heading (candidate centroid) the sweep cone is bounded to
    private boolean sweepFaceValid = false;           // re-seeds sweepFaceYaw once per MINING episode
    // Committed sweep direction (+1 = increasing yaw, -1 = decreasing): a pass
    // carries on the way it was going and turns around only when that side of the
    // face is clear. Carried across ticks and across passes — re-picking the
    // farthest block from the head each time is what made the head reverse on
    // every pick. See SweepPassPolicy.
    private int sweepDir = 1;
    // Speed the current pass is being flown at, and the endpoint it was chosen
    // for. Normally sweep-speed; a FORCED re-aim (the picked block is farther than
    // one pass, i.e. the face in front is gone and only side mass is left) flies at
    // max-turn-speed instead — nothing is under the crosshair to break during that
    // traverse, so there is no throughput to lose and no reason to whip.
    private float sweepStepSpeed = 0f;
    private long sweepStepSpeedId = Long.MIN_VALUE;
    // Scratch pool for the pass pick (sector- and body-level-filtered candidates),
    // reused so a pick does not allocate.
    private final List<SweepAimController.Candidate> sweepPool = new ArrayList<>();
    private boolean crosshairOnTarget = true;// gates the break until the ease arrives
    // Last sweep target seen in tickMining; a change means a genuine block->block
    // switch, which is when the head-turn ramp fires.
    private long prevSweepTargetId = SweepAimController.NO_TARGET;
    private boolean sweepReaimNearest = false; // one-shot: next sweep pick snaps to the NEAREST block (stall re-aim)
    /** Draws the per-pick worth floor. Separate from the one inside SweepAimController:
     *  that one paces aim points, this one decides whether a turn happens at all, and
     *  sharing a stream would couple two unrelated behaviours. */
    private final Random passRandom = new Random();

    // --- watchdogs and hysteresis: every one of these counts consecutive ticks of
    //     something going wrong, so a single bad tick can never act on its own ---
    private int emptyCandidateTicks = 0;
    private int turnRefusedTicks = 0; // consecutive Sweep ticks the pass pick came back refused
    private int thinMassTicks = 0; // consecutive Sweep MINING ticks the face stayed thin
    private int crumbStopTicks = 0; // consecutive Sweep ticks only crumbs remained (→ full stop)
    /** Consecutive ticks spent climbing out of a strand instead of parking on it.
     *  Bounded by {@link StrandedEscapePolicy#ESCAPE_BUDGET_TICKS}; see that class for the
     *  31.4%-of-wall-clock deadlock this exists to break. */
    private int strandedEscapeTicks = 0;
    /** Whether THIS tick took the stranded-escape branch. The ascent's own gate reads it —
     *  see {@link #strandedEscaping()} — so it must be settled before the branch runs and
     *  cleared for every other path through {@link #tick}. */
    private boolean strandedEscapeThisTick = false;
    /** Once the walk out of THIS strand has failed to close distance, it stays failed.
     *  checkNoProgress reports the stall on a single tick and then re-arms its own counter,
     *  so without a latch the exit would flip DIG/WALK every few ticks and neither would get
     *  anywhere. Cleared with strandedEscapeTicks when the strand ends. */
    private boolean strandWalkStalled = false;
    /** Consecutive ticks since a block last came off, by EITHER aperture. The only honest
     *  evidence that the module is producing, and the sole input to
     *  {@link WalkFutilityPolicy} — a pool test cannot see a strand whose pool is full. */
    private int ticksSinceBreak = 0;
    /** Ticks spent on the current futility escape. Separate from {@link #strandedEscapeTicks}
     *  on purpose: that one is zeroed by the crumb-stop's else branch on every tick the pool
     *  is not crumbs, which on a full-pool strand is every tick there is. */
    private int futilityEscapeTicks = 0;
    /** Which destination the no-progress latch belongs to. See StrandedDestinationPolicy. */
    private long strandDestId = Long.MIN_VALUE;
    /** Ticks over which pacing is judged: path walked against net displacement. Two seconds
     *  is several circuits of the two-block loop that was measured. */
    private static final int PACE_WINDOW_TICKS = 40;
    private Vec3 paceAnchor = null, paceLast = null;
    private double pacePath = 0;
    private int paceWindowTicks = 0;
    /** Ticks left of a deliberate stand-still. See PacingPolicy. */
    private int paceStillTicks = 0;
    private int mineStallTicks = 0; // consecutive MINING ticks with no break AND no forward progress (wedged)
    private Vec3 stallAnchor = null; // body position the stall watchdog measures progress against
    private int noBreakMiningTicks = 0; // consecutive MINING ticks with zero breaks (motion-agnostic wedge)
    /** Bars MINING for a short window after a wedge watchdog fires, so the escape
     *  actually gets ticks to walk with. See WedgeEscapeLatch. */
    private final WedgeEscapeLatch wedgeEscape = new WedgeEscapeLatch();
    /** Holds the turn-worth veto to its own bargain: a refusal that fails to move the
     *  body bought nothing, so the pass it refused gets taken. See TurnVetoFuse. */
    private final TurnVetoFuse turnFuse = new TurnVetoFuse();
    /** Whether the crosshair is parked somewhere nothing can break, and the turn away
     *  from it is therefore free. See DeadAimPolicy. */
    private final DeadAimPolicy deadAim = new DeadAimPolicy();
    /** Last tick's look angles and this tick's verdict, for {@link #measureHeadStep()}. */
    private float lastLookYaw, lastLookPitch;
    private boolean haveLastLook = false;
    private boolean headStillThisTick = false;
    /** {@link #breakingCommittedAim()} for this MINING tick, sampled once because all
     *  three wedge watchdogs need the same answer and it costs a raycast. Only ever read
     *  on a tick that has just written it. */
    private boolean committedBreakThisTick = false;
    /** "Pushing forward, going nowhere" — the wedge the two watchdogs above cannot
     *  see because it keeps breaking blocks. See BodyPinPolicy. */
    private final BodyPinPolicy bodyPin = new BodyPinPolicy(PIN_WINDOW_TICKS, PIN_PROGRESS_EPS_SQ);
    /** The committed step-up arc. A hop is not a single-tick decision: ClimbPolicy.mountable
     *  needs onGround, which is false from the very next tick, so something has to remember
     *  the arc is in progress. Same class the walker uses, for the same reason. See HopArc. */
    private final HopArc stepHop = new HopArc();
    /** The step the arc was taken at; a different step is a different climb and its attempt
     *  count does not carry over. */
    private BlockPos stepHopStep = null;
    /** The bearing to {@link #stepHopStep}, latched at take-off rather than recomputed every
     *  tick. Once the body is airborne directly over the step's own column — the normal
     *  second half of a SUCCESSFUL arc — the live offset degenerates to (0, 0),
     *  {@link WalkSteerPolicy#bearingOf} returns NaN, and a live recompute releases forward
     *  for the rest of the flight: exactly the "without forward air-control ... lands exactly
     *  where it started" failure {@code ClimbPolicy}'s own javadoc warns about. */
    private float stepHopBearing = Float.NaN;
    /** The block the body is pinned against, latched as the aim until it breaks.
     *  Outranks the sweep pass: it is the passage, and nothing else can be worth
     *  more than the one block standing between the body and the rest of the mine. */
    private long pinTargetId = Long.MIN_VALUE;
    /** A target the sweep must STAY on, latched as the aim until it leaves the candidate
     *  pool — which is what breaking it does.
     *
     *  <p>The sweep is a glide-and-cross machine and its release condition is ARRIVAL:
     *  come within {@link #SWEEP_ENDPOINT_REACHED_DEG} of the endpoint and a fresh pass
     *  is picked. That is a sound definition of "done with this block" only for a block
     *  that is a full block wide AND falls in the one tick a pass gives it. A skull is
     *  3.6 degrees of half-width at four blocks, so the sweep arrived, released and
     *  glided away without the crosshair ever landing on it; a diamond block under a
     *  stone pickaxe is ~36 ticks, so the crosshair lands and leaves again long before
     *  vanilla's {@code destroyProgress} — which resets on every switch — gets anywhere.
     *  Both need a RUN of consecutive ticks that a pass leaving on arrival cannot give,
     *  so both take the same latch. See {@link AimCommitPolicy}. */
    private long aimCommitId = Long.MIN_VALUE;
    /** The block the last pin ALREADY tried to drill through, remembered separately
     *  from the live aim latch above. The latch drops itself the moment the block
     *  leaves the candidate pool — which happens both when it breaks (resolved) and
     *  when it was never selectable in the first place (wrong tool, no visible aim
     *  point). Deciding "have we tried this one?" off the latch alone therefore
     *  re-latched an unselectable block every window and never escaped: the same
     *  wedge, one layer up. */
    private long pinTriedId = Long.MIN_VALUE;

    // --- the approach: WALKING/RETURNING progress tracking ---
    /** How long the body has stood on the stand spot of a target MINING keeps refusing.
     *  The pathfinder walk branch had no arrival test at all, so that cost a full
     *  {@link #WALKING_STUCK_THRESHOLD} every round trip. See ApproachArrivalWatch. */
    private final ApproachArrivalWatch arrivalWatch = new ApproachArrivalWatch();
    private int walkingStuckTicks = 0;
    private BlockPos progressDest = null;
    private double bestProgressDist = Double.MAX_VALUE;
    private BlockPos returnTarget = null;


    // =========================================================================
    // Entry points — the whole surface SuperMiner may touch
    // =========================================================================

    /** Which state the machine is in; read for diagnostics, render and gating. */
    /**
     * Whether the module is climbing out of a strand this tick.
     *
     * <p>Read by {@code AscentGovernor}'s drive gate. The ascent refuses outside MINING — with
     * {@code off:state}, which is the word every freeze window of the 2026-08-19 session carried
     * — and the crumb-stop is what forces IDLE, so without this the one mechanism that can end a
     * strand is switched off by the strand itself. See {@link StrandedEscapePolicy}.
     */
    public boolean strandedEscaping() {
        return strandedEscapeThisTick;
    }

    public MinerState state() {
        return state;
    }

    /** Pace the current sweep pass is being flown at, 0 when none is committed. */
    public float sweepStepSpeed() {
        return sweepStepSpeed;
    }

    /** Whether the eased head-turn has landed on the committed target yet. */
    public boolean crosshairOnTarget() {
        return crosshairOnTarget;
    }

    /**
     * A wanted block just broke. Both stall watchdogs measure "are we making
     * progress", and a break is the definitive answer, so they clear here rather
     * than each re-deriving it from the world.
     */
    /**
     * Path walked against net displacement, over a rolling window, while nothing is breaking.
     *
     * <p>Gated on the strand so it can never touch productive mining: a body that is breaking
     * blocks resets {@code ticksSinceBreak} and is never judged. Speed alone cannot separate an
     * approach from a circuit -- both read 5 b/s -- so the measure is whether the walking
     * arrives anywhere. See {@link PacingPolicy}.
     */
    private void trackPacing() {
        if (mc.player == null) { paceAnchor = paceLast = null; return; }
        Vec3 now = mc.player.position();
        if (paceAnchor == null) {
            paceAnchor = paceLast = now;
            pacePath = 0;
            paceWindowTicks = 0;
            return;
        }
        double dx = now.x - paceLast.x, dz = now.z - paceLast.z;
        pacePath += Math.sqrt(dx * dx + dz * dz);
        paceLast = now;
        if (++paceWindowTicks < PACE_WINDOW_TICKS) return;

        double nx = now.x - paceAnchor.x, nz = now.z - paceAnchor.z;
        double net = Math.sqrt(nx * nx + nz * nz);
        boolean stranded = ticksSinceBreak >= WalkFutilityPolicy.DRY_TICKS;
        if (stranded && PacingPolicy.pacing(pacePath, net)) {
            paceStillTicks = PacingPolicy.STILL_TICKS;
            if (cfg.diagnostics.get()) diag.paceHolds++;
        }
        paceAnchor = now;
        pacePath = 0;
        paceWindowTicks = 0;
    }

    public void onBlockBroke() {
        mineStallTicks = 0;
        noBreakMiningTicks = 0;
        // A block came off, so whatever the module is doing is working. This is the ONLY
        // thing that resets the futility clock — see WalkFutilityPolicy for why state is
        // deliberately not evidence.
        ticksSinceBreak = 0;
        futilityEscapeTicks = 0;
        sweepReaimNearest = false;
        // Breaking is the definitive proof there is no wedge left to escape, so an
        // in-flight escape window ends here rather than holding the miner off a face
        // that has started producing again.
        wedgeEscape.clear();
    }

    /**
     * Whether a walk/idle tick may hand back to MINING: there is something to mine
     * <em>and</em> no wedge escape is still in flight.
     *
     * <p>Every hand-back goes through here rather than calling
     * {@code hasMineableCandidate()} directly, because the wedge the watchdog is
     * escaping is not "no mass here" — it is a crosshair pinned on a block outside
     * the pool while ~40 candidates sit in range. Asking "is there mass?" therefore
     * always answered yes and reversed the escape on the spot. See
     * {@link WedgeEscapeLatch}.
     */
    boolean mayEnterMining() {
        return wedgeEscape.mayResumeMining() && selector.hasMineableCandidate();
    }

    /**
     * A block was written off as unbreakable in practice. Drop every latch that
     * could aim at it again, so the next pick goes somewhere else at a freshly
     * decided pace.
     */
    public void onBlockExcluded() {
        sweepEndpointId = Long.MIN_VALUE;
        sweepChain = EMPTY_CHAIN;
        sweepStepSpeedId = Long.MIN_VALUE;
        frontDrillId = Long.MIN_VALUE;
        // Including the pinned-passage latch: a block the stuck-watch has written off
        // will not break however long the body leans on it, so the next pin has to be
        // free to take the walk-away branch instead of re-latching the same block.
        pinTargetId = Long.MIN_VALUE;
        // ...and the aim commit, for exactly the same reason: it holds until the
        // block leaves the pool, and an excluded block is one the pool will keep
        // offering (exclusion is a selector filter, not a scan filter).
        aimCommitId = Long.MIN_VALUE;
    }

    /** Fresh activation: no state survives a toggle. */
    /**
     * Abandon the current walk target: exclude its cluster and immediately mine
     * any reachable block instead of bouncing back into walk-target selection
     * (which would re-pick another far cluster and never mine). Falls to IDLE
     * only when nothing is reachable, so normal traversal can resume.
     */
    void giveUpWalk(BlockPos walkTarget) {
        selector.excludeWalkCluster(walkTarget);
        walker.releaseAllKeys();
        scanner.rescan();
        // mayEnterMining, not hasMineableCandidate: this is one more hand-back to
        // MINING, and a wedge escape in flight has to outrank it too.
        if (mayEnterMining()) {
            setState(MinerState.MINING);
            tickMining();
        } else {
            setState(MinerState.IDLE);
        }
    }

    boolean shouldReturn() {
        if (!cfg.useArea.get() || !cfg.returnToArea.get()) return false;
        if (mc.player == null) return false;

        BlockPos playerPos = mc.player.blockPosition();
        if (area.contains(playerPos)) return false;

        // If we can still mine blocks from outside the area, don't return
        if (selector.findBestReachableBlock(false) != null) return false;

        // Check if we're within return distance
        double distToArea = area.distanceTo(playerPos);
        return distToArea <= MAX_RETURN_DISTANCE;
    }

    public void reset() {
        state = MinerState.IDLE;
        sweepEndpointId = Long.MIN_VALUE;
        sweepChain = EMPTY_CHAIN;
        frontDrillId = Long.MIN_VALUE;
        sweepFaceYaw = 0f;
        sweepFaceValid = false;
        sweepDir = 1;
        sweepStepSpeed = 0f;
        sweepStepSpeedId = Long.MIN_VALUE;
        sweepPool.clear();
        sweepReaimNearest = false;
        prevSweepTargetId = SweepAimController.NO_TARGET;
        crosshairOnTarget = true;
        emptyCandidateTicks = 0;
        turnRefusedTicks = 0;
        thinMassTicks = 0;
        crumbStopTicks = 0;
        strandedEscapeTicks = 0;
        strandWalkStalled = false;
        ticksSinceBreak = 0;
        futilityEscapeTicks = 0;
        mineStallTicks = 0;
        noBreakMiningTicks = 0;
        wedgeEscape.clear();
        turnFuse.clear();
        deadAim.clear();
        bodyPin.reset();
        stepHop.reset();
        stepHopStep = null;
        stepHopBearing = Float.NaN;
        pinTargetId = Long.MIN_VALUE;
        pinTriedId = Long.MIN_VALUE;
        aimCommitId = Long.MIN_VALUE;
        committedBreakThisTick = false;
        lastBreakPos = null;
        lastBreakProgress = 0f;
        lastBreakBlock = null;
        head.aimTremorScale = 1f;
        stallAnchor = null;
        arrivalWatch.clear();
        walkingStuckTicks = 0;
        progressDest = null;
        bestProgressDist = Double.MAX_VALUE;
        returnTarget = null;
    }

    /** Deactivation: run the leave-behaviour of whatever state we are in. */
    public void shutdown() {
        exitState(state);
    }

    /**
     * The server moved the body somewhere else. Every latch in this class was
     * committed against the old surroundings, so all of them are now wrong in the
     * same way: the frozen {@code sweepFaceYaw} points at a face tens of blocks
     * away, the pass endpoint and the front-drill and pinned-passage latches name
     * blocks that are no longer in front of anything, the stall watchdogs are
     * counting against a body position that no longer exists, and an in-flight route
     * search is walking to a spot in the mine we were just lifted out of.
     *
     * <p>{@code exitState} first, then {@code reset}: the route has to be cancelled
     * and the keys and the attack latch released before the state is thrown away, or
     * the executor keeps steering toward the abandoned destination. Landing in IDLE
     * is not a stall — {@code tickIdle} runs later in this very tick and enters
     * MINING again the moment the fresh scan offers anything.
     */
    public void onRelocated() {
        exitState(state);
        reset();
    }

    /**
     * The tick, from the point the module has finished its per-tick bookkeeping:
     * the global RETURNING/IDLE transitions, the crumb stop, and the dispatch to
     * the current state. Owns the three distinct exits the old inline block had —
     * two of them deliberately skip the break watch and/or the diagnostics
     * accumulator, which is why this is one method and not a boolean the caller
     * branches on.
     */
    public void tick() {
        // Cleared before anything can set it: the ascent gate reads this, and a value left
        // over from the previous tick would let the climb act on a tick nothing is driving it.
        strandedEscapeThisTick = false;
        // What the head actually did this tick, sampled ONCE and before any gate runs.
        // driveBreakGate is reachable twice per tick (the ordinary mining path and
        // parkHeadKeepMining), and a measurement taken inside it would count the same
        // motion twice on one path and zero times on the other. See DeadAimPolicy.
        measureHeadStep();
        // Stance before anything else reads it: vanilla mines at a fifth speed off the
        // ground, so a hanging body is not a movement detail, it is the largest remaining
        // throughput term. See GroundingPolicy.
        airborneTicks = mc.player == null || mc.player.onGround() ? 0 : airborneTicks + 1;
        // ...and how long it has been since anything came off. Sampled here with the other
        // once-a-tick facts because every exit below must advance it -- a strand's whole
        // signature is that it takes an early exit and produces nothing. See
        // WalkFutilityPolicy.
        ticksSinceBreak++;
        trackPacing();
        if (PacingPolicy.holding(paceStillTicks)) {
            // Stand. The escape has already had its attempt and turned it into a circuit, and
            // the seat's judgement is that a jogged two-block loop reads worse than a person
            // stopping to look around. Movement keys only -- the break gate is left alone, so
            // anything the head does glide onto is still taken. See PacingPolicy.
            paceStillTicks--;
            if (cfg.diagnostics.get()) diag.paceHoldTicks++;
            walker.releaseAllKeys();
            if (mc.options != null) mc.options.keyJump.setDown(false);
            diag.tick();
            return;
        }
        // ...and what vanilla did with the break we were holding, sampled once and for the
        // same reason: an abandoned break is one released tick away at all times and shows up
        // on no other counter. See sampleBreakProgress.
        sampleBreakProgress();
        // Count the wedge-escape window down first, so the escape spans whole ticks
        // regardless of which exit this tick takes. The body position goes with it: an
        // escape exists to MOVE the body, so once it has, the escape is over and holding
        // MINING off for the rest of the window is a second of pure loss. See
        // WedgeEscapeLatch.
        if (mc.player != null) {
            wedgeEscape.tick(mc.player.getX(), mc.player.getZ());

            // ...and hold a turn refusal to the bargain it made. The refusal bars MINING on
            // the promise that walking pays better; an escape that leaves the body where it
            // stands has bought nothing, and standing out the rest of the window only to
            // refuse the identical geometry again is the 0 BPS livelock of 2026-08-04. Write
            // the refusal off, end the escape now, and mine the face it was refusing.
            if (turnFuse.tick(mc.player.getX(), mc.player.getZ(), wedgeEscape.active())) {
                wedgeEscape.clear();
            }
        }
        if (cfg.diagnostics.get() && turnFuse.vetoSuspended()) diag.turnVetoOffTicks++;

        // Get the feet back on the ground before spending the tick mining from a fifth of
        // full speed. Placed after RETURNING's own bookkeeping would be too late — this has
        // to own the keys for the tick — but ahead of every mining path, which is the only
        // thing it takes the tick away from. See GroundingPolicy for the measurement.
        if (driveDismount()) return;

        // Priority check: should we be RETURNING?
        if (shouldReturn()) {
            if (state != MinerState.RETURNING) setState(MinerState.RETURNING);
            tickReturning();
            return;
        }

        // If we were returning but are now back inside, transition out
        if (state == MinerState.RETURNING) {
            setState(MinerState.IDLE);
            // A return trip is a legitimate stretch with nothing to break, and it exits above
            // before the futility branch can see it -- so without this the clock arrives at
            // the first tick back inside already spent, and the escape fires on a body that
            // was about to mine perfectly well.
            ticksSinceBreak = 0;
            futilityEscapeTicks = 0;
        }

        // No blocks -> IDLE
        if (scanner.blocks.isEmpty()) {
            if (state != MinerState.IDLE) setState(MinerState.IDLE);
            targetBlock = null;
            nextTarget = null;
            releaseCreepForward();
            return;
        }

        // Speed-first + anti-detection (see superminer-design-priority): in Sweep,
        // once ONLY scattered crumbs remain nearby (no viable dense cluster anywhere
        // in scan range), STOP entirely instead of grinding / spinning on the
        // leftovers — the tell-tale bot behaviour. A denser mass in range is still
        // walked to (that path is productive, not crumbs); this fires only when
        // there is nothing worth mining. Short hysteresis avoids stopping on a
        // one-tick scan blip; resumes automatically when a real mass reappears
        // (regen) or the player repositions.
        // A full pool is not evidence of health. StrandedEscapePolicy hangs off the crumb-stop
        // below, which asks whether the POOL is crumbs -- and a body stranded at the bottom of
        // the shaft it dug has 534 blocks in scan and 44 viable walk targets, so that test can
        // never fire. Measured 2026-08-20: 265 seconds at 0.02 BPS, five blocks, 5125 walk
        // ticks, immediately after 45 seconds at 14.98 BPS. So ask the other question first --
        // is anything being produced -- and hand the tick to the same escape drive.
        if (WalkFutilityPolicy.escaping(ticksSinceBreak, futilityEscapeTicks)) {
            futilityEscapeTicks++;
            strandedEscapeThisTick = true;
            if (cfg.diagnostics.get()) {
                diag.strandedEscapeTicks++;
                diag.strandFutileTicks++;
            }
            if (state != MinerState.IDLE) setState(MinerState.IDLE);
            targetBlock = null;
            nextTarget = null;
            // Not releaseAllKeys, for the same reason the depth-triggered escape does not:
            // the carve executor this drives needs them.
            driveStrandedEscape();
            diag.tick();
            return;
        }
        if (WalkFutilityPolicy.exhausted(ticksSinceBreak, futilityEscapeTicks)) {
            // The budget went without a block coming off. The depth trigger falls back to
            // parking here, which is safe on an EMPTY pool; this pool is full, and parking on
            // it is the 265-second run again. Re-arm instead: another dry stretch, another
            // bounded attempt, for a 50% duty cycle that cannot run away.
            ticksSinceBreak = 0;
            futilityEscapeTicks = 0;
            // ...and the walk latch with them. It is cleared by the crumb-stop's else branch,
            // which this path returns before ever reaching, so without this the first failed
            // walk locks every later escape onto DIG for the rest of the strand -- which is
            // exactly what the 2026-08-20 census showed: 314 walk ticks early, then 286 dig
            // ticks and nothing else for the remainder.
            strandWalkStalled = false;
        }

        if (cfg.crumbStop.get() && cfg.mineMode.get() == MineMode.Sweep
                && selector.sweepOnlyCrumbsLeft()) {
            if (++crumbStopTicks >= STRAGGLER_ABANDON_TICKS) {
                // An empty neighbourhood means "the mass is gone" only when the body is
                // standing where it belongs. Below its own working band it means "I fell into
                // a hole", and parking is the one response that cannot fix that — it is also
                // what switches the climb off, since AscentGovernor refuses outside MINING.
                // See StrandedEscapePolicy for the measured deadlock.
                if (StrandedEscapePolicy.escaping(depthBelowCycleTop(),
                        cfg.maxDescentDepth.get(), strandedEscapeTicks)) {
                    strandedEscapeTicks++;
                    strandedEscapeThisTick = true;
                    if (cfg.diagnostics.get()) diag.strandedEscapeTicks++;
                    if (state != MinerState.IDLE) setState(MinerState.IDLE);
                    targetBlock = null;
                    nextTarget = null;
                    // NOT releaseAllKeys: the hop this exists to run needs them. The head is
                    // parked and the break gate held exactly as the turn-refusal path does,
                    // and tickCreepIntoWall inside it is what drives tickStepHop/driveHopKeys
                    // — the carve executor that lives nowhere else.
                    driveStrandedEscape();
                    diag.tick();
                    return;
                }
                if (cfg.diagnostics.get()) diag.crumbParkTicks++;
                if (state != MinerState.IDLE) setState(MinerState.IDLE);
                targetBlock = null;
                nextTarget = null;
                walker.releaseAllKeys();
                diag.tick();
                return;
            }
        } else {
            crumbStopTicks = 0;
            strandedEscapeTicks = 0;
            strandWalkStalled = false;
        }

        // State tick
        switch (state) {
            case IDLE -> tickIdle();
            case MINING -> tickMining();
            case WALKING -> tickWalking();
            case RETURNING -> tickReturning(); // fallthrough safety
        }

        // Watch the current mining target so the next tick's guard (c) can
        // detect the break and invalidate its neighbourhood. null is fine —
        // guard (c) no-ops on a null watch.
        scanner.evalBreakWatch = targetBlock;

        diag.tick();
    }

    // =========================================================================
    // State Machine
    // =========================================================================

    void setState(MinerState newState) {
        if (state == newState) return;
        exitState(state);
        state = newState;
        enterState(newState);
    }

    private void exitState(MinerState s) {
        switch (s) {
            case MINING -> {
                breaker.releaseAndReset();
                if (sweep != null) sweep.reset();
                if (head.miningRot != null) head.miningRot.clear();
                targetBlock = null;
                // A frozen arc must not resume in whatever state comes next: tickStepHop is
                // only reached from MINING, so leaving it mid-flight would otherwise stop
                // advancing the arc and pick it back up — forward and jump toward a step the
                // body may have long since walked away from — on the next MINING entry.
                // cancel(), not reset(): the attempt count is keyed to the destination and
                // must outlive one interrupted arc, per HopArc.cancel's own contract.
                stepHop.cancel();
            }
            case WALKING, RETURNING -> {
                if (path.pathExecutor != null) {
                    path.pathExecutor.stop();
                    path.pathExecutor.releaseAllKeys();
                }
                // Leaving a walking state: any in-flight route search is now for a
                // spot we no longer care about — cancel it so the worker bails.
                if (path.pathService != null) {
                    path.pathService.bumpGeneration();
                    path.pathService.requestStop();
                }
                // The cancelled search is abandoned; forget the target it was for
                // so re-entering WALKING issues a fresh one rather than treating
                // the stale request as still in flight.
                path.lastRequestedTarget = null;
                walker.releaseAllKeys();
                path.pathCooldown = 0;
                if (s == MinerState.RETURNING) returnTarget = null;
            }
            default -> {}
        }
    }

    /**
     * Park the walk turn on the look we are leaving MINING with.
     *
     * <p>{@code driveRotation} is still true on the tick we hand over, and the
     * walk driver only gets a real heading once the route is live —
     * {@link #turnTowardWalk} runs behind an {@code isActive()} gate, and the
     * route search is off-thread, so the first frames of a walk have none. Those
     * frames still sampled the FOLLOW controller, which sits in REST and tracks
     * its target EXACTLY: it yanked the head onto {@code rotTarget}, i.e. the
     * mining aim left over from the last mining tick, in a single frame. Mid-glide
     * that is the whole remaining turn applied at once — the visible "head jerks"
     * when a short walking excursion interrupts a sweep (typically as the descent
     * depth cap flips the aim from straight down to forward).
     *
     * <p>So: re-anchor the controller on the live look and point its target at
     * that same look. REST then holds still until a real walk heading arrives,
     * and {@code followFrom} eases into it from where the head actually is.
     */
    private void parkWalkTurn() {
        if (mc.player == null || head.rot == null) return;
        head.rot.sync(mc.player.getYRot(), mc.player.getXRot());
        head.rotTargetYaw = mc.player.getYRot();
        head.rotTargetPitch = mc.player.getXRot();
        // A new approach gets a fresh gaze: the held heading belonged to the last one.
        head.releaseGaze();
    }

    private void enterState(MinerState s) {
        switch (s) {
            case MINING -> {
                emptyCandidateTicks = 0;
                turnRefusedTicks = 0;
                if (mc.player != null) {
                    head.serverYaw = mc.player.getYRot();
                    head.serverPitch = mc.player.getXRot();
                    if (head.rot != null) head.rot.sync(head.serverYaw, head.serverPitch);
                }
                prevSweepTargetId = SweepAimController.NO_TARGET;
                if (head.miningRot != null) head.miningRot.clear();
                head.lastSweepFrameMs = Long.MIN_VALUE;
                sweepEndpointId = Long.MIN_VALUE;
                sweepChain = EMPTY_CHAIN;
                sweepStepSpeedId = Long.MIN_VALUE; // re-decide the pace for the new episode's first pass
                frontDrillId = Long.MIN_VALUE;
                sweepReaimNearest = false;
                sweepFaceValid = false; // re-seed the frozen sweep heading for this episode
                thinMassTicks = 0;
                mineStallTicks = 0;
                noBreakMiningTicks = 0;
                stallAnchor = null;
            }
            case WALKING -> {
                path.pathFailures = 0;
                arrivalWatch.clear();
                walkingStuckTicks = 0;
                progressDest = null;
                // Drop an arc left in flight by the previous walk; the failure
                // count stays keyed to its destination and clears with it.
                walker.cancelHop();
                parkWalkTurn();
            }
            case RETURNING -> {
                path.pathFailures = 0;
                returnTarget = null;
                walkingStuckTicks = 0;
                progressDest = null;
                walker.cancelHop();
                parkWalkTurn();
            }
            default -> {}
        }
    }
    // =========================================================================
    // State: IDLE
    // =========================================================================

    private void tickIdle() {
        // Mine the reachable clutter in front of us by default. Walk off to a
        // denser mass only when it is close enough to be worth approaching
        // (within the trek gate) or already snug (near/local mass) — a far
        // dense cluster must not strand the player next to mineable blocks it
        // can never reach. See mineBeatsWalk / MineVsWalkPolicy.
        BlockPos reachable = selector.findBestReachableBlock();
        BlockPos walkTarget = selector.findWalkTarget();
        boolean mineWins = selector.mineBeatsWalk(reachable, walkTarget);
        // Census the three exits. IDLE standing still was censused nowhere: a 24-second
        // freeze on 2026-08-19 printed `state M0 W0 I20` and not one token said whether
        // it was for want of a block, for want of somewhere to walk, or because a gate
        // refused a block that was right there.
        if (cfg.diagnostics.get()) {
            if (reachable == null) diag.idleNoReach++;
            if (walkTarget == null) diag.idleNoWalk++;
            if (reachable != null && mineWins && !mayEnterMining()) diag.idleGated++;
        }
        if (mineWins && mayEnterMining()) {
            recordMineGate(reachable, true, true);
            setState(MinerState.MINING);
            tickMining();
            return;
        }
        recordMineGate(reachable, mineWins, false);

        // Nothing worth mining here (or nothing reachable) - walk to the mass.
        // If every candidate is excluded as unworkable, stand still instead
        // of flapping states; exclusions expire, so this retries on its own.
        if (walkTarget != null) {
            setState(MinerState.WALKING);
            tickWalking();
        } else {
            releaseCreepForward();
        }
    }
    // =========================================================================
    // State: MINING
    // =========================================================================

    void tickMining() {
        if (mc.player == null || mc.level == null) return;

        List<SweepAimController.Candidate> candidates = selector.collectAimCandidates();

        if (candidates.isEmpty()) {
            // A dead-end tick that produced no candidate AND no door: the breakthrough
            // wanted to fire and had nothing workable to fire at. When a door IS found
            // collectAimCandidates returns it and this branch is never reached, so this
            // counts only genuine misses — which is the whole reason the token carries
            // `miss`. See BreakthroughPolicy.
            if (cfg.diagnostics.get()
                    && BreakthroughPolicy.mayOpen(true, selector.doorsOpened())) {
                diag.doorMissTicks++;
            }
            // No face to eat into this tick — stop creeping (the sweep resumes
            // pressing forward once a wanted block is back in front).
            releaseCreepForward();
            // A 1-tick raycast flicker must not thrash the state machine:
            // each MINING exit releases the attack key and resets vanilla
            // break progress. Hold the state (and LMB) briefly.
            if (++emptyCandidateTicks < EMPTY_CANDIDATE_GRACE) {
                breaker.hold(!(cfg.pauseMiningWhileMoving.get() && walker.isPlayerMoving()));
                return;
            }
            targetBlock = null;
            if (scanner.blocks.isEmpty()) {
                setState(MinerState.IDLE);
            } else {
                setState(MinerState.WALKING);
            }
            return;
        }
        emptyCandidateTicks = 0;
        if (cfg.diagnostics.get()) diag.candSum += candidates.size();

        // Pause-while-moving pauses only the breaking, not the aiming: the head
        // keeps smoothly tracking the target (no hand-back to manual, no snap on
        // resume). LMB still never fires while moving (the anti-cheat intent).
        // The sweep is told not to accrue its "stuck" budget while paused
        // (accrueStuck = !breakPaused) so a block the head rests on during the
        // walk is not burned as unmineable.
        boolean breakPaused = cfg.pauseMiningWhileMoving.get() && walker.isPlayerMoving();

        // Sweep mode: a fully separate, constant-velocity head drive (see
        // tickSweepMining) that never dwells on a single target — the max-
        // throughput path. Self-contained (aim + break + sneak), so it returns
        // before the per-block eased-selection machinery below.
        if (cfg.mineMode.get() == MineMode.Sweep && cfg.rotate.get()) {
            // Stall watchdog: a wedge = creeping/aiming but neither breaking (the
            // onTick crosshair-break check resets mineStallTicks) nor advancing.
            // The classic case: the creep mashes the body against a non-mineable /
            // occluding surface, the crosshair pins on a non-wanted block, the
            // whitelist gate holds LMB up, and it sits at 0 BPS forever. Reset the
            // counter on real forward progress so approach/active mining never trip
            // it; once genuinely wedged, un-stick: stop creeping, exclude the spot
            // briefly (so we don't re-wedge), and walk elsewhere (crumbs-stop / the
            // walk path decide the rest).
            // A tick spent breaking the committed block is progress whatever the body is
            // doing, and the body is deliberately doing nothing: the creep presses it
            // into the face it is mining, so the eye does not move 0.2 blocks for as long
            // as the block takes. At MINING_STALL_TICKS = 25 that watchdog fires partway
            // through any block slower than 25 ticks — a diamond block under a stone
            // pickaxe is ~36 — and its escape EXCLUDES the block and walks away, which
            // would undo the commit on exactly the targets the commit exists for. The
            // "held on something that will never break" case is not lost with it: the
            // module's stuck-watch scales its own threshold with the block's break time.
            committedBreakThisTick = breakingCommittedAim();
            boolean committedBreak = committedBreakThisTick;
            Vec3 ppos = mc.player.getEyePosition();
            if (committedBreak || stallAnchor == null
                    || ppos.distanceToSqr(stallAnchor) > STALL_MOVE_EPS_SQ) {
                stallAnchor = ppos;
                mineStallTicks = 0;
            } else {
                mineStallTicks++;
            }
            // Break-based watchdog (motion-agnostic): a head that keeps sliding
            // while breaking nothing (creep boring into an occluded/empty pocket)
            // never trips the movement watchdog. Count zero-break MINING ticks and
            // unstick on the same path. Paused-while-moving does not count (we are
            // not trying to break then).
            // ...and neither does a tick spent BREAKING a committed target. The watchdog
            // counts ticks, and its 30 is a wedge threshold borrowed from a mine where
            // every block falls in one or two — but a player head is hardness 1.0 with
            // no preferred tool and a diamond block under a stone pickaxe is ~36 ticks,
            // i.e. about that much honest work. Holding the crosshair on one until it
            // breaks (the whole point of the commit) therefore walks straight into the
            // backstop and gets the block excluded on the tick it was about to fall. A
            // tick with the crosshair resting on the committed block is progress by
            // definition, so it is not a stall tick. The raycast is behind the latch,
            // which is unset for every one-shot full cube.
            if (breakPaused || committedBreak) noBreakMiningTicks = 0;
            else noBreakMiningTicks++;
            // Cheaper-than-walking re-aim: a frozen sweepFaceYaw goes stale as the
            // sweep+creep bore the corridor forward (face points into the dug pocket,
            // mass has shifted to the side → glide crosses air/rim → 0 breaks). Every
            // NO_BREAK_RESEED_TICKS of the stall, re-seed the face from the current
            // candidate centroid + drop the endpoint/latch so the next pick re-anchors
            // to the remaining mass. Stays MINING; the walk-away below is the backstop
            // if even re-aiming finds nothing.
            if (noBreakMiningTicks > 0 && noBreakMiningTicks < NO_BREAK_STALL_TICKS
                    && noBreakMiningTicks % NO_BREAK_RESEED_TICKS == 0) {
                sweepFaceValid = false;
                sweepEndpointId = Long.MIN_VALUE;
                sweepChain = EMPTY_CHAIN;
                sweepStepSpeedId = Long.MIN_VALUE;
                frontDrillId = Long.MIN_VALUE;
                // Snap the re-aim to the NEAREST block (smallest head turn) instead
                // of re-gliding to a far endpoint across the same dug-out gap: the
                // closest block is almost always a solid tunnel wall right there, so
                // it breaks in ~1 tick and ends the stall instantly rather than over
                // several more no-break glide ticks.
                sweepReaimNearest = true;
                if (cfg.diagnostics.get()) diag.reseeds++;
            }
            if (mineStallTicks >= MINING_STALL_TICKS || noBreakMiningTicks >= NO_BREAK_STALL_TICKS) {
                mineStallTicks = 0;
                noBreakMiningTicks = 0;
                stallAnchor = null;
                releaseCreepForward();
                // Exclude only an at/above-feet wedge (a wall face). NEVER exclude
                // a below-feet wedge: that is the floor we descend into, and
                // excluding it would strand the dig-down (the "stuck, needed to go
                // lower" case). A dig-down rarely wedges anyway (descent = movement
                // resets the watchdog), so this just walks off without abandoning
                // the column.
                BlockPos wedged = selector.findBestReachableBlock();
                if (wedged != null && wedged.getY() >= mc.player.blockPosition().getY()) {
                    selector.excludeWalkCluster(wedged);
                }
                // The last escape spent its whole window without moving the body, so
                // walking is not on offer here and a second one buys another second of
                // standing still — the 2026-08-04 freeze, which repeated this exact bet
                // every 45 ticks for a session. Take away the thing that is not working
                // instead: the aim. A block the sweep has held for a full stall while
                // breaking nothing is by definition not producing, and the stuck set is
                // the one exclusion the aim pool actually reads, so the next pick HAS to
                // go somewhere else. The module's own stuck-watch cannot do this — it
                // only fires on a WANTED crosshair block, and a head parked on the mine's
                // un-whitelisted rim never gives it one (`stuck 0/0` all session).
                if (wedgeEscape.failed() && targetBlock != null) {
                    selector.excludeStuckAim(targetBlock);
                    onBlockExcluded();
                    if (cfg.diagnostics.get()) diag.stuckExcluded++;
                }
                // Commit to the escape BEFORE handing to tickWalking. That exclusion
                // only bars the cluster as a walk DESTINATION; the mine-vs-walk gate
                // reads the aim/reachability pools, which it never touched, so
                // without the latch the very next line handed straight back to MINING
                // and reset both watchdogs — the escape that never escaped.
                wedgeEscape.arm(WEDGE_ESCAPE_TICKS, mc.player.getX(), mc.player.getZ());
                targetBlock = null;
                setState(MinerState.WALKING);
                tickWalking();
                return;
            }

            // Speed-first straggler abandonment: tickMining otherwise only leaves
            // MINING on an EMPTY sweep, so a wall that thins to a few reachable
            // stragglers keeps getting ground out slowly. Re-run the mine-vs-walk
            // decision each tick; once it says "walk to a denser mass" for a short
            // sustained window (so eating THROUGH a wall does not flap), drop the
            // leftovers and move on. mineBeatsWalk (relaxed for Sweep above) then
            // keeps us walking rather than snapping back onto the same blocks.
            //
            // Asked with the airborne gate OFF, for the reason shouldReturn already states:
            // "an already-active MINING state must survive airborne blips, or every hop would
            // release LMB and reset progress". That gate refuses every block the tool cannot
            // one-shot while the feet are off the ground, and it belongs to the MINING ENTRY
            // paths, where it stops a jump-and-swing loop. Read here it says "nothing is
            // reachable" for the whole of a step-up hop — 8 airborne ticks against a
            // STRAGGLER_ABANDON_TICKS of 5 — on any mine the tool grinds, so the face is
            // abandoned mid-flight. Measured 2026-08-17: hop windows carried 112 of 240
            // abandoned breaks, because leaving MINING releases the key and vanilla's
            // stopDestroyBlock throws the part-done break away (see BreakDelayPolicy); and
            // exitState cancels the arc, so HopArc never reports LANDED — 1 climb counted
            // against 133 windows that provably ended a block higher, which then let
            // MAX_HOP_ATTEMPTS write off columns the body had just climbed.
            if (!selector.mineBeatsWalk(selector.findBestReachableBlock(false),
                    selector.findWalkTarget())) {
                if (++thinMassTicks >= STRAGGLER_ABANDON_TICKS) {
                    thinMassTicks = 0;
                    releaseCreepForward();
                    targetBlock = null;
                    setState(MinerState.WALKING);
                    tickWalking();
                    return;
                }
            } else {
                thinMassTicks = 0;
            }
            tickSweepMining(candidates, breakPaused);
            return;
        }

        float minP = cfg.minPitch.get().floatValue();
        float maxP = cfg.maxPitch.get().floatValue();

        if (cfg.rotate.get()) {
            // Select against the committed mining heading, not the live head: a
            // brief WALKING turn can have dragged the head toward a walk target
            // behind the mining face, and selecting from there picks a block
            // behind the player (the "digs a block behind, then turns back"
            // oscillation). Keep the committed heading until the player has
            // genuinely repositioned, then adopt the live head. The live head
            // (serverYaw/serverPitch) still drives on-target/dwell and the ease.
            boolean useCommittedRef = head.aimRefValid && !AimReferencePolicy.repositioned(
                head.aimRefX, head.aimRefZ, mc.player.getX(), mc.player.getZ(), AIM_REF_REPOSITION_DISTSQ);
            float selYaw = useCommittedRef ? head.aimRefYaw : head.serverYaw;
            float selPitch = useCommittedRef ? head.aimRefPitch : head.serverPitch;
            SweepAimController.TargetDecision d =
                sweep.tick(selYaw, selPitch, head.serverYaw, head.serverPitch, candidates, !breakPaused);

            // Endpoint pitch clamp follows the target's needed pitch when it
            // legitimately exceeds max-pitch (own-column straight-down digs,
            // which the reachability filter exempts) so the crosshair can land.
            // Symmetrically upward, for the ceiling targets the same filter exempts
            // via CeilingReachPolicy — without the mirror the endpoint would be
            // clamped straight back to min-pitch and the head would never reach them.
            boolean haveTarget = d.targetId() != SweepAimController.NO_TARGET;
            float clampMax = maxP;
            if (haveTarget && d.pitch() > clampMax) {
                clampMax = Math.min(90f, d.pitch());
            }
            float clampMin = minP;
            if (haveTarget && d.pitch() < clampMin) {
                clampMin = Math.max(-90f, d.pitch());
            }
            head.clampMaxPitch = clampMax;
            head.clampMinPitch = clampMin;
            head.rotTargetYaw = d.yaw();
            head.rotTargetPitch = Mth.clamp(d.pitch(), clampMin, clampMax);

            // Block->block switch: schedule a fresh MightyMiner-style eased
            // transition to the new block (timed ease + scattered aim point +
            // optional settle hop). Not on the resting-target drift re-glide
            // (same id) — the ease is already holding on that block.
            long sweepTid = d.targetId();
            if (sweepTid != SweepAimController.NO_TARGET && sweepTid != prevSweepTargetId) {
                if (cfg.diagnostics.get()) diag.transitions++;
                head.scheduleTransition(BlockPos.of(sweepTid));
            }
            prevSweepTargetId = sweepTid;

            // Commit to this target's heading as the selection reference for the
            // following ticks. It stays frozen while WALKING (tickMining is not
            // called there), anchored at the mining spot, so a walk turn cannot
            // yank the next selection behind — until AimReferencePolicy sees a
            // real reposition and the branch above falls back to the live head.
            if (sweepTid != SweepAimController.NO_TARGET) {
                head.aimRefYaw = head.rotTargetYaw;
                head.aimRefPitch = head.rotTargetPitch;
                head.aimRefX = mc.player.getX();
                head.aimRefZ = mc.player.getZ();
                head.aimRefValid = true;
            }

            head.driveRotation = true;
            // Gate the break on the block actually under the crosshair, not on the
            // sweep's angular distance to the deterministic aim-point centre. The
            // head eases to a randomized face-scatter point (scheduleTransition),
            // which can sit farther than the sweep dead-zone from that centre, so
            // d.onTarget() can read false while the crosshair visibly rests on the
            // target block — stalling the break. getCrosshairBlock() is the ground
            // truth for which block the next click hits.
            BlockPos crosshairBlock = scanner.getCrosshairBlock();
            crosshairOnTarget = crosshairBlock != null
                && sweepTid != SweepAimController.NO_TARGET
                && crosshairBlock.asLong() == sweepTid;

            // Diag: a MINING tick with a committed target whose crosshair has not
            // yet arrived is the break gate waiting out an eased head-turn — the
            // per-block re-aim cost that flat mining pays and dig-down does not.
            if (cfg.diagnostics.get() && !crosshairOnTarget
                    && sweepTid != SweepAimController.NO_TARGET) {
                diag.stallTicks++;
            }

            // Stall rescue: the head is driven by the SCATTERED ease
            // (scheduleTransition), which fires only on a target CHANGE. For a
            // stable target the ease comes to rest on a scatter/edge point whose
            // float-degree-quantized angle makes getCrosshairBlock() graze into
            // air — so the crosshair never lands, the break gate never opens, and
            // with no re-aim the head holds LMB on air indefinitely (the observed
            // mine=40/brk=0/xAir=40 dead stalls). When the ease has SETTLED but
            // the crosshair is not on the target, re-aim straight (no scatter, no
            // bow) at the sweep's own validated aim — rotTargetYaw/Pitch is the
            // yaw/pitch of visibleAimPoint, the reliable central strike point the
            // candidate was accepted on — so the crosshair lands and mining
            // resumes. Only fires when settled+off-target, so the humanized
            // block-to-block ease is untouched.
            if (!crosshairOnTarget && sweepTid != SweepAimController.NO_TARGET
                    && head.miningRot != null && !head.miningRot.active()) {
                head.miningRot.clear();
                head.miningRot.queue(EaseRotation.buildHop(head.serverYaw, head.serverPitch,
                    head.rotTargetYaw, head.rotTargetPitch,
                    Math.max(1L, HeadDriver.TRANSITION_BASE_MS / 3L), cfg.maxTurnSpeed.get(), 0f));
                head.miningRot.start(head.serverYaw, head.serverPitch, MinerClock.nowMs());
            }
        } else {
            // No mining rotation: track the vanilla crosshair, still keep a
            // target for the attack-key logic and render.
            head.serverYaw = mc.player.getYRot();
            head.serverPitch = mc.player.getXRot();
            head.rot.sync(head.serverYaw, head.serverPitch);
            if (head.miningRot != null) head.miningRot.clear();
            head.driveRotation = false;
            crosshairOnTarget = true; // manual aim: never gate the break
            sweep.tick(head.serverYaw, head.serverPitch, candidates, !breakPaused);
        }

        targetBlock = sweep.targetId() == SweepAimController.NO_TARGET
            ? null : BlockPos.of(sweep.targetId());
        if (cfg.renderNextTarget.get()) nextTarget = selector.findNextTarget(targetBlock); else nextTarget = null;

        if (breakPaused) {
            // Walking: keep aiming (above) but hold LMB up — do not break, and
            // do not force sneak (it would fight the walk).
            breaker.hold(false);
        } else {
            switch (cfg.mineMode.get()) {
                case Hold ->
                    // Hold means hold: LMB stays down for the entire MINING state.
                    // Releasing it even for one tick — a crosshair raycast flicker, a
                    // retarget gap — reads as a separate click and resets vanilla
                    // break progress, so blocks never finish and get cycled through.
                    breaker.hold(true);
                case Sweep -> { /* handled by tickSweepMining */ }
            }

            if (cfg.useSneak.get() && mc.options != null) {
                mc.options.keyShift.setDown(true);
            }
        }
    }

    /**
     * What a tick of grinding is worth in the units the pass metric costs travel in.
     *
     * <p>A method rather than a local because {@code onTurnRefused} needs the same number
     * and does not share a frame with the sweep tick — and the two MUST agree, or the
     * diagnostic names a block the sweep would never have taken. Read from the live
     * setting, so tuning {@code sweep-speed} retunes the charge with it.
     */
    private float latchDegPerTick() {
        return LatchCostPolicy.degPerTick(cfg.sweepSpeed.get());
    }

    /**
     * Sweep mode: replicate manual "hold LMB and glide the crosshair across the
     * mass" mining. Every tick the head is aimed at the nearest-by-angle wanted
     * block <em>other</em> than the one currently under the crosshair, and
     * {@link #applyRotationFrame} moves it there at a constant {@code sweep-speed}
     * with no ease-out braking — so the head never stops on a block and never
     * waits for a break to register before moving on. The attack key stays held
     * (whitelist-gated in {@link #mineBlockHold}), breaking whatever the crosshair
     * crosses. This trades the per-block dwell + rest-to-rest deceleration of the
     * other modes (which cap dense mining at ~8-10 BPS) for continuous motion that
     * approaches the manual ceiling.
     */
    private void tickSweepMining(List<SweepAimController.Candidate> candidates, boolean breakPaused) {
        // Aim at a FAR block and glide the crosshair THROUGH the nearer ones,
        // breaking each as it crosses — a continuous sweep line, not a hop to a
        // single block. Targeting the nearest instead ping-pongs the head between
        // two neighbours (each arrival makes that block the one to avoid), so in
        // sparse terrain it hovers on the air between them and breaks nothing.
        //
        // Hold the current sweep endpoint until the crosshair essentially reaches
        // it, then pick a fresh far endpoint: recomputing "farthest" every tick
        // would jitter as blocks break. This yields long, stable passes across the
        // mass (lawnmowering back and forth as endpoints flip sides).
        // Freeze a forward reference heading (the candidate-centroid yaw) once per
        // MINING episode — NOT the live head, which moves with the sweep. "Farthest
        // from the live head" over a mass that RINGS the player (after the creep
        // buries the body inside it) is always the block ~180° behind; re-picking
        // chains those into full 360° spins. Anchoring to a frozen forward heading
        // bounds every dense pick to a forward cone, so the head can never be sent
        // behind. Re-seeds on a real WALKING->MINING reposition (sweepFaceValid
        // cleared in enterState).
        //
        // This is the SECTOR reference and nothing else. Front-drill deliberately
        // does NOT share it: it asks "what is the body walking into", and the body
        // is pushed along the live head, which roams this whole sector. Sharing the
        // frozen face is what made that gate fire 0% of the time.
        if (!sweepFaceValid) {
            double sx = 0, sz = 0;
            for (SweepAimController.Candidate c : candidates) {
                double r = Math.toRadians(c.yaw());
                sx += -Math.sin(r);
                sz += Math.cos(r);
            }
            sweepFaceYaw = (sx == 0 && sz == 0) ? head.serverYaw
                : (float) Math.toDegrees(Math.atan2(-sx, sz));
            sweepFaceValid = true;
        }
        int feetY = mc.player.blockPosition().getY();

        SweepAimController.Candidate aim = null;
        // Which branch below ended up owning the aim. Diagnostics only, and the reason it
        // is a tag rather than something derived afterwards: several branches can select
        // the SAME block, so an id comparison after the fact cannot tell them apart. See
        // MinerDiagnostics#steepestAimSrc.
        String aimSrc = null;

        // OWN-COLUMN DIG (outranks everything, but only while committed to descending).
        // Once descendNow() holds, the block under the feet IS the work — and nothing
        // else can select it. The dense branch scores by yaw inside the frozen cone, and
        // a straight-down target's yaw is the degenerate bearing of a sub-block offset
        // (see AimConditioningPolicy), so it could only ever be reached by the
        // smallest-turn fallback, and only once the cone had emptied. That is why the
        // descent used to depend on the far crumbs happening to vanish first.
        if (descent.descendNow()) {
            long ownColumnId = mc.player.blockPosition().below().asLong();
            for (SweepAimController.Candidate c : candidates) {
                if (c.id() == ownColumnId) { aim = c; break; }
            }
            if (aim != null) aimSrc = "dig";
        }

        // STEP CARVE (up). The mirror of the own-column dig above, one rung below it — and,
        // since 2026-08-06, no longer a formality. AscentGovernor's held-carve path never
        // consults descendNow(), so a committed carve now coexists with a live descendNow().
        // A NEW carve can also arm on a tick descendNow() holds: VerticalChoicePolicy's mass
        // comparison (massUp beating both neighbours) returns UP on its own terms, independent
        // of descendNow — see VerticalChoicePolicyTest#up_outranks_down. This ordering is what
        // decides which one the head follows when both are live: own-column dig first, carve
        // second.
        //
        // While a carve is committed the aim is drawn from its three cells, nearest first —
        // which is also how it reads: clear what is in your face, then the ceiling. This is a
        // PREFERENCE, never a pool restriction: if none of the three is in the candidate pool
        // this tick (occluded, out of pitch, not yet rescanned) the branch yields to the ones
        // below rather than parking the head on nothing, and the carve's own deadline is what
        // bounds a column that never becomes selectable.
        if (aim == null) {
            AscentGovernor.Carve carve = ascent.carve();
            if (carve != null) {
                double best = Double.MAX_VALUE;
                for (SweepAimController.Candidate c : candidates) {
                    if (!carve.isCarveCell(BlockPos.of(c.id()))) continue;
                    double d = distSqOf(c);
                    if (d < best) {
                        best = d;
                        aim = c;
                    }
                }
                if (aim != null) aimSrc = "carve";
            }
        }

        // PINNED PASSAGE (outranks front-drill and the pass; only the own-column dig
        // outranks it). The body has spent a whole PIN window pressed forward without
        // advancing and the thing in the way is a block we want — so mine THAT block,
        // whatever the sweep would rather be doing. Held until it leaves the candidate
        // pool, which is what breaking it does; the un-breakable case is handled for us
        // by the module's stuck-watch, which excludes a wanted block the crosshair sits
        // on and does not break, and clears this latch through onBlockExcluded().
        if (aim == null && pinTargetId != Long.MIN_VALUE) {
            for (SweepAimController.Candidate c : candidates) {
                if (c.id() == pinTargetId) { aim = c; break; }
            }
            if (aim != null) aimSrc = "pin";
            // Gone from the pool: either it broke (the pin is resolved) or it is not
            // selectable at all, in which case the next pin takes the walk-away branch
            // rather than latching onto it again.
            if (aim == null) pinTargetId = Long.MIN_VALUE;
        }

        // AIM COMMIT (below the pin, above front-drill). A target the sweep cannot take
        // in passing has to be finished once started — either because it is narrower
        // than the sweep's own arrival tolerance (a skull), or because the tool needs
        // more than the one tick a pass gives it (any full cube the pickaxe does not
        // one-shot). In both cases releasing it the way a pass is released means letting
        // go of a block that is not down yet, and re-picking it later only repeats that:
        // vanilla's destroyProgress resets on every switch, so the second visit starts
        // from zero exactly like the first. See AimCommitPolicy.
        //
        // Outranks front-drill because front-drill is a preference about WHICH block to
        // take next, and this is the block already under the crosshair.
        //
        // Held until it leaves the candidate pool — it breaks, or it stops being
        // selectable — with the dead-aim watch as the escape hatch: if the crosshair is
        // resting on nothing (or on mass the gate refuses) for a run of ticks, then this
        // aim is not producing and the commit is what would keep it there. A block that
        // is wanted, under the crosshair and simply slow never reaches that watch; the
        // module's stuck-watch, whose threshold scales with the block's own break time,
        // is what bounds one that turns out to be unbreakable.
        if (aim == null && aimCommitId != Long.MIN_VALUE) {
            if (deadAim.dead()) {
                aimCommitId = Long.MIN_VALUE;
            } else {
                for (SweepAimController.Candidate c : candidates) {
                    if (c.id() == aimCommitId) { aim = c; break; }
                }
                if (aim == null) aimCommitId = Long.MIN_VALUE;
                else {
                    aimSrc = "cmt";
                    if (cfg.diagnostics.get()) diag.commitTicks++;
                }
            }
        }

        // FRONT-DRILL (next in priority; the own-column dig above outranks it, and when it
        // does the front latch is left standing so the dip resumes after the descent).
        // The wide farthest-by-angle lawnmower below
        // glides straight (yaw,pitch) lines between wide-yaw / moderate-pitch
        // endpoints; a block DEAD AHEAD and LOW has a steep aim pitch (close + below
        // the eye) and sits BELOW the hull those lines span, so the sweep never
        // crosses it — "mined the far blocks, left the one right in front". Before
        // sweeping past it, drive the head straight down-forward onto that block.
        // Confined to a tight yaw window around the CREEP BEARING — the heading the
        // creep steers the body along, so this is the block it is walking into
        // (dead ahead, not beside; a near-but-beside block would otherwise win
        // farthest-by-angle and pull the head sideways), body level only (no
        // below-feet dig,
        // no fall risk), strictly below the current aim (a block the head is reaching
        // OVER), and only in the immediate front (near band). Picks the NEAREST by
        // eye distance and LATCHES it (frontDrillId) until it breaks: nearest commits
        // to ONE block (eye distance to a fixed block does not invert on arrival), so
        // it cannot ping-pong the way farthest-by-angle would. Does NOT touch
        // sweepEndpointId — the parked far sweep resumes seamlessly once the front
        // block is gone. This is a brief forward dip, NOT a pool restriction: the
        // lawnmower keeps its full candidate pool, so flat-wall ~20 BPS is unchanged.
        // Self-limiting — once the head is on the lowest front block nothing is left
        // strictly below it, so the sweep resumes (the human "sweep across, glance
        // down to clear the block at your feet, sweep across" cadence).
        if (aim == null) {
            double nearBandSq = cfg.nearMassGate() * cfg.nearMassGate();
            // Hold the latched block until it actually breaks. The "strictly below
            // current aim" test is only an ENTRY condition; it is dropped for the
            // hold, since once the head has dipped onto the block it is no longer
            // below the aim — keeping it would release the block mid-break and let
            // the head oscillate back to the far sweep.
            if (frontDrillId != Long.MIN_VALUE) {
                SweepAimController.Candidate held = null;
                for (SweepAimController.Candidate c : candidates) {
                    if (c.id() == frontDrillId) { held = c; break; }
                }
                if (held != null && FrontDrillPolicy.holds(
                        held.yaw(), creepBearing(),
                        BlockPos.of(held.id()).getY(), feetY,
                        distSqOf(held), nearBandSq, FRONT_DRILL_YAW_DEG)) {
                    aim = held;
                } else {
                    frontDrillId = Long.MIN_VALUE; // broke / left the front → release the latch
                }
            }
            if (aim == null) {
                double bestD = Double.MAX_VALUE;
                for (SweepAimController.Candidate c : candidates) {
                    double d = distSqOf(c);
                    if (!FrontDrillPolicy.isEntry(
                            c.yaw(), creepBearing(),
                            BlockPos.of(c.id()).getY(), feetY,
                            c.pitch(), head.serverPitch, d, nearBandSq,
                            FRONT_DRILL_YAW_DEG, FRONT_DRILL_MIN_DROP_DEG)) continue;
                    if (d < bestD) { bestD = d; aim = c; } // nearest by eye distance
                }
                if (aim != null) frontDrillId = aim.id();
            }
            if (aim != null) {
                aimSrc = "front";
                if (cfg.diagnostics.get()) diag.frontDrillTicks++;
            }
        }

        // Held far endpoint: keep gliding to the current pass endpoint (a far block)
        // until the crosshair essentially reaches it, so the pass is one long stable
        // sweep and does not jitter as blocks break. Skipped when front-drill has
        // already claimed the aim this tick.
        if (aim == null && sweepEndpointId != Long.MIN_VALUE) {
            for (SweepAimController.Candidate c : candidates) {
                if (c.id() == sweepEndpointId) { aim = c; break; }
            }
            if (aim != null) aimSrc = "hold";
            // Reached (within a block) or the endpoint block is gone → repick. Measured
            // on SCREEN (AimConditioningPolicy.screenAngle), not in raw degrees: for a
            // steeply-pitched endpoint the yaw term is nearly free, and scoring it at
            // face value left the head "not yet arrived" while the crosshair was sitting
            // on the block — the endpoint then held for the whole travel cap.
            // "Within a block" is measured against THIS block's angular size, not
            // against a full cube's. The constant is the full-cube answer and stays
            // exactly that for every full cube; a smaller target gets a tolerance
            // scaled to what it actually subtends, because a tolerance wider than the
            // block is a release condition that fires before the crosshair arrives.
            // See SubCubeAimPolicy.
            float reachedDeg = aim == null ? SWEEP_ENDPOINT_REACHED_DEG : arrivalDegFor(aim);
            if (aim != null && AimConditioningPolicy.screenAngle(
                    head.serverYaw, head.serverPitch, aim.yaw(), aim.pitch()) <= reachedDeg) {
                aim = null;
            }
            // ...and let go early once the pass has stopped paying. The latch exists so a
            // pass is not re-picked every tick as blocks break, but a pass whose corridor
            // has emptied out is just a long glide across air to one remaining block, and
            // holding it is exactly the "walks/looks past nearer blocks to a far one" the
            // value metric is meant to end. Cheap: only runs while a latch is held.
            if (aim != null && SweepPassPolicy.harvest(candidates, head.serverYaw, head.serverPitch, aim)
                    <= SWEEP_SPENT_PASS_HARVEST
                    && AimConditioningPolicy.screenAngle(head.serverYaw, head.serverPitch,
                            aim.yaw(), aim.pitch()) > reachedDeg) {
                aim = null;
            }
            // ...and let go of a pass that is paying nothing WHERE THE CROSSHAIR ACTUALLY
            // IS. The harvest test above counts CANDIDATES along the corridor, and
            // protected mass was never a candidate — so a corridor made of WorldGuard rim
            // scores identically to one made of air, and the glide across it is held to
            // the endpoint. That is the second half of the 14-tick `wl` runs; the veto
            // exemption below is the first. See DeadAimPolicy.
            if (aim != null && deadAim.dead()) aim = null;
        }
        // Fresh endpoint pick. Selection depends on how much mass is in reach:
        //  • Dense face (>= LOCAL_MASS_MIN candidates): sweep a PASS across the
        //    working sector — aim at the farthest block that is still within one
        //    pass IN THE DIRECTION THE HEAD IS ALREADY GOING, and glide the
        //    crosshair through the nearer ones (the ~20 BPS lawnmower).
        //  • Thin / scattered (only a few stragglers left): aim at the NEAREST
        //    block instead. Farthest-by-angle flips between opposite-side
        //    stragglers each time one is reached, swinging the head; since the
        //    creep walks in the body-facing direction, that swing makes the bot
        //    weave AROUND the last blocks ("circles a few blocks to break them").
        //    Nearest minimises head travel, so the bot picks the leftovers off in
        //    place and then the empty-candidate path (below) walks it on to the
        //    next mass. Leaving a couple blocks behind is fine — cleaning out the
        //    shaft is explicitly not the goal.
        if (aim == null) {
            // One draw per fresh pick, never per tick: a per-tick draw would flip the
            // decision inside a single pass and stutter the head, which is the opposite
            // of what the jitter is for.
            //
            // The forced stall re-aim is exempt (floor 0). That path is a RECOVERY — the
            // sweep has broken nothing for eight ticks and is snapping to the nearest
            // block to end the stall — so refusing it on economic grounds would leave the
            // stall running, which is the failure the re-seed exists to fix.
            //
            // A blown fuse is exempt for the mirror-image reason: the last refusal made
            // from this spot failed to move the body, so "walk to a better face" is not
            // on offer here and the only thing a second refusal buys is another second of
            // standing still. Take the cheap pass; the fuse re-arms as soon as the body
            // has gone somewhere. See TurnVetoFuse.
            // A dead aim is exempt for the same reason again, one layer in: the floor
            // prices this turn against what the head would do instead, and what it would
            // do instead is go on resting on mass that cannot break. Measured 2026-08-04
            // in runs of 9 and 14 ticks, in the windows that scored 8.0 and 4.0 BPS
            // against a 20.0 ceiling. See DeadAimPolicy.
            //
            // And a face with nothing the tool one-shots is exempt for the same reason a
            // third time. The floor's whole premise is that a cheaper pass exists to
            // prefer; when every block in reach has to be stood on and ground through,
            // the corridor between them is worth nothing and every option is the same
            // stand-and-grind, so the only thing a refusal can buy is the escape — a
            // MINING ban plus a cluster exclusion — off a face that is perfectly
            // workable. The floor is sized in breaks-per-degree on a mine where a break
            // is one tick; it has no opinion worth having about a 36-tick one. See
            // AimCommitPolicy.
            boolean grindFace = !AimCommitPolicy.anyCrossable(candidates);
            float worthFloor = (sweepReaimNearest || turnFuse.vetoSuspended()
                    || deadAim.dead() || grindFace) ? 0f
                : TurnWorthPolicy.floor(SweepPassPolicy.MIN_TURN_VALUE,
                                        TurnWorthPolicy.JITTER, passRandom.nextDouble());
            // Whether the dense branch had a pool and still came back with nothing —
            // i.e. the veto refused its winner. Diagnostics only: a veto the wider
            // fallback below then rescues never reaches onTurnRefused, so without this
            // the `turn` token reads 0 for a floor that is firing on every pick.
            boolean passVetoed = false;
            // After a stall re-seed, force the NEAREST pick (skip the dense farthest
            // branch) so the head snaps to the closest block and breaks it at once,
            // instead of gliding to a far endpoint back across the gap that stalled us.
            if (!sweepReaimNearest && candidates.size() >= TargetSelector.LOCAL_MASS_MIN) {
                // Dense wall. Two bounds, both of them anti-spin (SweepPassPolicy):
                // the working SECTOR (|yaw - sweepFaceYaw| <= sweep-arc) says where
                // the head may point at all, dropping the blocks beside the body
                // that the creep buries it in; the PASS cap plus the committed
                // direction say how much of that sector one glide may cross, so a
                // sector is swept in passes that carry on the same way instead of
                // one edge-to-edge whip reversing on every pick.
                //
                // Passage-first: while any BODY-LEVEL block (feet Y or feet+1, the
                // walkable 1x2 slot) remains in the sector, sweep ONLY those first so
                // a corridor opens across the face before the blocks above head are
                // touched (the human "make a passage, then clear the rest" order).
                // Once the body level is clear, the same sweep takes the blocks
                // above. This reorders vertically WITHOUT narrowing the yaw sector
                // (no BPS loss) and never touches below-feet blocks (no fall risk).
                sweepPool.clear();
                for (SweepAimController.Candidate c : candidates) {
                    if (inSweepCone(c)) sweepPool.add(c);
                }
                // Vertical ordering, expressed as WEIGHTS rather than pool filters: floor
                // last, walkable slot first, everything else in between.
                //
                // Passage-first was a hard filter once — while ANY body-level block
                // remained, nothing else was even a candidate — which made a block one
                // level up and two degrees away unselectable while a body-level block
                // across the sector won: half of "picks blocks in a very strange order".
                // As a weight the corridor still opens first, because a pass that mows
                // through the walkable slot harvests roughly twice as much.
                //
                // There is deliberately NO floor discount here any more. One existed
                // briefly (FLOOR_WEIGHT 0.35) to answer "копает вниз, а не по сторонам",
                // but it was the wrong layer to answer it at: weighting the floor down
                // makes the sweep shave walls while standing on mass it has already been
                // GIVEN permission to break, which is the slow answer and not the one a
                // player picks. Permission is where that belongs — the depth cap, the
                // layer dwell and DigDownPolicy decide whether a floor block reaches this
                // pool at all, and once it has, it is worth exactly what any other block
                // is worth. Vertical discipline now comes structurally from the scan band
                // instead (see BlockScanner's free-Sweep band), the same way area mode has
                // always got it.
                // VECTOR CHAIN. A preference on WHICH endpoint, never a restriction on
                // the pool: if a run of blocks leads away from the crosshair along the
                // committed vector, fly THAT run, so the glide travels a row or a corridor
                // instead of the best-value line the metric happens to find. When nothing
                // lies along the vector this returns null and the tuned pass pick below
                // decides exactly as it always did — which is also what keeps every
                // measurement that pick was tuned on standing. See SweepChainPolicy.
                aim = chainEndpoint(sweepPool, SweepChainPolicy.step(
                    cfg.sweepPattern.get(), head.serverYaw, sweepDir), feetY);
                if (aim != null) {
                    aimSrc = "chain";
                    if (cfg.diagnostics.get()) {
                        diag.chainFires++;
                        diag.chainLinks += sweepChain.length;
                    }
                }

                final int fFeetY = feetY;
                SweepPassPolicy.Pass pass = aim != null ? null : SweepPassPolicy.pick(
                    sweepPool, head.serverYaw, head.serverPitch, sweepDir, SWEEP_MAX_STROKE_DEG,
                    id -> isBodyLevel(id, fFeetY) ? SweepPassPolicy.PREFERRED_WEIGHT : 1f,
                    worthFloor, latchDegPerTick());
                if (pass != null) {
                    // End of a pass, and it turned around: the committed side is spent, so
                    // let the sector follow what is left before the next stroke.
                    if (pass.direction() != sweepDir) driftSweepFace(candidates);
                    sweepDir = pass.direction();
                    for (SweepAimController.Candidate c : sweepPool) {
                        if (c.id() == pass.id()) { aim = c; break; }
                    }
                    if (aim != null) {
                        aimSrc = "pass";
                        // NOT routed. routeToPass shipped 2026-08-19 23:13 and was measured
                        // off again 40 minutes later: 257 routes at a mean 2.36 links moved
                        // `xtgt` by 0.8 points (17.6% -> 16.8%) while breaks/tick fell 0.477
                        // -> 0.432 (t = 2.24) and deg/blk rose 23.1 -> 23.9. That is exactly
                        // what a polyline costs against the chord it replaces: the route buys
                        // about one extra block per leg and pays more than that in travel.
                        // The policy and its tests are kept — restoring this is one line —
                        // but the leg flies direct until a measurement asks otherwise.
                        if (cfg.diagnostics.get()) diag.chainPassFallback++;
                    }
                } else if (aim == null && worthFloor > 0f && !sweepPool.isEmpty()) {
                    passVetoed = true;
                }
                sweepPool.clear();
            }
            if (aim == null) {
                // Thin face OR the working sector is empty (front cleared, only
                // side/rear blocks left): turn by the SMALLEST angle to the nearest
                // block — a single controlled turn, never a swing or a spin — and
                // commit the sweep to that side so the next pass carries on from
                // there rather than turning straight back. This is the anti-orbit
                // thin behaviour; the straggler-abandonment gate (tickMining, before
                // here) walks us off a genuinely cleared face.
                SweepPassPolicy.Pass reAim = SweepPassPolicy.reAim(
                    candidates, head.serverYaw, head.serverPitch, sweepDir, worthFloor,
                    latchDegPerTick());
                if (reAim != null) {
                    if (reAim.direction() != sweepDir) driftSweepFace(candidates);
                    sweepDir = reAim.direction();
                    for (SweepAimController.Candidate c : candidates) {
                        if (c.id() == reAim.id()) { aim = c; break; }
                    }
                    if (aim != null) aimSrc = "reaim";
                }
                if (aim != null && passVetoed && cfg.diagnostics.get()) diag.turnVetoRescued++;
            }
            sweepEndpointId = aim != null ? aim.id() : Long.MIN_VALUE;
            sweepReaimNearest = false; // one-shot consumed
        }
        if (aim == null) {
            // Nothing on offer returns what it would cost in head-turn. Leave these
            // blocks and move on, which is the whole point of the veto — the alternative,
            // standing here with the camera released, is what this branch used to do and
            // it reads as a lock-up.
            //
            // Only the veto can get here: with a zero floor reAim always returns a pass
            // for a non-empty pool, and tickMining has already returned on an empty one.
            //
            // ...but not on the strength of ONE tick: the escape is dear (a MINING ban
            // plus a cluster exclusion) and a single refused tick is weak evidence. Hold
            // the old stand-still behaviour for the grace window; only a face that keeps
            // coming back not worth turning for gets walked away from.
            if (++turnRefusedTicks < TURN_REFUSAL_GRACE) {
                parkHeadKeepMining(breakPaused);
                return;
            }
            turnRefusedTicks = 0;
            onTurnRefused(candidates, breakPaused);
            return;
        }
        turnRefusedTicks = 0;

        float minP = cfg.minPitch.get().floatValue();
        float maxP = cfg.maxPitch.get().floatValue();
        // Follow a steep own-column pitch when the target legitimately needs it, and a
        // steep ceiling pitch the same way — see CeilingReachPolicy.
        head.clampMaxPitch = aim.pitch() > maxP ? Math.min(90f, aim.pitch()) : maxP;
        head.clampMinPitch = aim.pitch() < minP ? Math.max(-90f, aim.pitch()) : minP;
        // Size the cosmetics to THIS target. The humaniser was written in absolute
        // degrees, and a degree buys more screen distance than a small block is wide:
        // 3.6 degrees of yaw excursion is a quarter of a block at reach, harmless
        // against a full cube and the whole width of a skull. Full cubes get scale 1,
        // i.e. the tuned lawnmower, untouched — extending it to full cubes by ANGULAR
        // size was tried on 2026-08-07 and reverted; see SubCubeAimPolicy for the
        // measurement and for why the fix pointed the wrong way.
        double aimHalfExtent = scanner.aimHalfExtent(BlockPos.of(aim.id()));
        double aimDist = Math.sqrt(distSqOf(aim));
        // ...and the commitment. Asked of the block's SIZE and of its BREAK TIME, which
        // are two independent ways for the glide-and-cross model to be unable to take a
        // target in passing. A one-shot full cube answers no to both and is crossed
        // exactly as it always was. See AimCommitPolicy.
        // ...unless the user has asked for none. Free is the "do not hold focus on one
        // block" setting, and the aim commit is precisely the mechanism that holds it:
        // this is the whole of what Free turns off. Front-drill and the body pin stay —
        // the first is a preference about which block to take NEXT and the second is
        // stuck-recovery, and neither parks the head on a block for longer than it takes
        // to break it.
        AimCorrection correction = cfg.sweepCorrection.get();
        boolean commits = correction != AimCorrection.Free
            && AimCommitPolicy.commits(aimHalfExtent, aim.breakTicks());
        aimCommitId = commits ? aim.id() : Long.MIN_VALUE;
        // The humaniser is sized by what the target can ABSORB, and on a block the tool
        // grinds that is the wrong question: what changes is not the block's size but the
        // price of leaving it. Vanilla keeps progress only while the crosshair stays put, so
        // one 3.6-degree excursion across a boundary throws away every tick already paid —
        // measured at 240 abandoned breaks and 100 blocks of lost work over 450s, a quarter of
        // it in windows where the body was still and no gate fired. So while progress stands
        // on this block, the head stops wandering; travel and the whole post-break window keep
        // the full tremor, where it costs nothing. See GrindHoldPolicy.
        head.aimTremorScale = GrindHoldPolicy.tremorScale(
            SubCubeAimPolicy.tremorScale(aimHalfExtent, aimDist, HeadDriver.SWEEP_EXCURSION_DEG),
            // Targeted asks for the still on EVERY held break, not only on the ones the
            // glide cannot take in passing — which is the one thing it adds over Focused.
            commits || correction == AimCorrection.Targeted,
            vanillaProgressOn(BlockPos.of(aim.id())));

        head.rotTargetYaw = aim.yaw();
        head.rotTargetPitch = Mth.clamp(aim.pitch(), head.clampMinPitch, head.clampMaxPitch);
        // ...and, when this tick's aim IS the chain endpoint, the whole chain, so the glide
        // keeps moving through the tick instead of landing on the endpoint and parking there
        // for the remaining frames. Handed over only on that branch: every other aim source
        // (the metric pick, a forced re-aim, the pin, the front drill, a held commit) is one
        // deliberate target and keeps the single-target glide unchanged. See SweepPathGlide.
        boolean chainAim = sweepChain.length >= 2
            && sweepChain[sweepChain.length - 1] == aim.id()
            && sweepPathYaw.length == sweepChain.length;
        head.setSweepPath(chainAim ? sweepPathYaw : null, chainAim ? sweepPathPitch : null);
        // Speed for this pass, fixed when the endpoint is chosen and held for the
        // whole glide (so the head never changes pace mid-turn). A normal pass runs
        // at sweep-speed — that is what keeps the crosshair crossing ~one block per
        // tick. A turn LARGER than a pass is a forced re-aim: the face in front is
        // gone and the only mass left is off to the side, so the crosshair crosses
        // nothing on the way and flying it at 500 deg/s buys no blocks and looks
        // like a spin. Those go at max-turn-speed instead.
        if (aim.id() != sweepStepSpeedId) {
            sweepStepSpeedId = aim.id();
            // Screen-weighted, for the same reason as the endpoint-reached test above: a
            // near-vertical re-aim covers almost no screen distance however many raw yaw
            // degrees it nominally spans, and pacing it as "a turn larger than a pass"
            // slowed a move the crosshair barely makes.
            float turn = AimConditioningPolicy.screenAngle(
                head.serverYaw, head.serverPitch, head.rotTargetYaw, head.rotTargetPitch);
            sweepStepSpeed = turn > SWEEP_MAX_STROKE_DEG && cfg.maxTurnSpeed.get() > 0
                ? (float) Math.min(cfg.sweepSpeed.get(), cfg.maxTurnSpeed.get())
                : cfg.sweepSpeed.get().floatValue();
        }
        targetBlock = BlockPos.of(aim.id());
        recordAim(targetBlock);
        if (cfg.diagnostics.get()) diag.recordAimSource(aimSrc, aim.pitch());
        crosshairOnTarget = true;          // Sweep never gates the break on one target
        head.driveRotation = true;
        if (head.miningRot != null) head.miningRot.clear(); // the sweep drives the head itself

        // The next block the glide will cross, which while a chain is live is simply the
        // next link — a better answer than a fresh nearest-to-the-endpoint guess, and the
        // one the user is actually being shown when they ask what the vector is doing.
        if (!cfg.renderNextTarget.get()) nextTarget = null;
        else if (sweepChain.length >= 2) nextTarget = BlockPos.of(sweepChain[1]);
        else nextTarget = selector.findNextTarget(targetBlock);

        // The continuous hold that earns the ~20 BPS, and the one gate on it. See
        // driveBreakGate — shared with the refused-pass path so a tick that withholds
        // the turn still mines through.
        driveBreakGate(breakPaused, targetBlock);
        if (!breakPaused && cfg.useSneak.get() && mc.options != null) {
            mc.options.keyShift.setDown(true);
        }

        // Digging the block under our own feet is a different movement problem from
        // eating into a wall: the body has to end up over the hole, not pressed against a
        // face. See tickDigDownStance.
        BlockPos feetPos = mc.player.blockPosition();
        if (targetBlock.getY() < feetPos.getY()
                && targetBlock.getX() == feetPos.getX()
                && targetBlock.getZ() == feetPos.getZ()) {
            tickDigDownStance();
            return;
        }

        // ...and the mirror. A block above the body's own slot is a different movement
        // problem again: nothing collides with a ceiling, so there is no face to press
        // against and the body has to be walked UNDER the mass instead. The creep cannot
        // do it — it steers by the live head, which a ceiling aim turns into the bearing
        // of a sub-block offset. See tickCeilingStance.
        if (CeilingStancePolicy.engages(targetBlock.getY() - feetPos.getY())) {
            if (tickCeilingStance(breakPaused)) return;
        } else {
            recordRoof(CeilingStancePolicy.OFF_AIM, false);
        }

        // The other half of manual mining: creep forward INTO the wall while
        // holding LMB so the mined face keeps feeding new blocks at ideal reach,
        // instead of exhausting the static reachable strip and handing off to a
        // WALKING reposition every ~0.5s (the MINING<->WALKING churn that caps
        // flat throughput at 5-8 BPS while dig-down — always fed — hits ~20).
        //
        // NOT gated on releaseForWhitelist, though it was until 2026-08-04. Where the
        // crosshair happens to be resting is a fact about the HEAD; whether to push the
        // body forward is a fact about what is in FRONT of it, and the sweep glides the
        // crosshair across the whole face while the body faces one spot. Every graze on
        // a block outside the mine set therefore stopped the body dead, and the session
        // log shows what that costs: `fwd` tracks BPS almost exactly, and the windows
        // carrying a `wl` census are the ones at 5-12 BPS against 20 for the clean ones.
        // The concern the gate was added for — mashing into a surface that will not
        // break — is already answered one layer down and better: wallInFront() requires
        // a WANTED block ahead and stops at the first cell the body cannot pass, and
        // BodyPinPolicy catches a body that leans on something and gets nowhere.
        tickCreepIntoWall(breakPaused);
    }

    /**
     * Nothing in reach is worth the turn it would cost.
     *
     * <p>Deliberately the SAME escape the stall watchdogs take, and for the same reason:
     * {@code excludeWalkCluster} writes only to the walk-target exclusion list, while
     * {@code mineBeatsWalk} reads the aim and reachability pools it never touches — so
     * without the latch the very next line hands straight back to MINING and the state
     * flaps inside one tick. Every escape in this class that skipped the latch failed
     * exactly that way; see {@link WedgeEscapeLatch}.
     */
    private void onTurnRefused(List<SweepAimController.Candidate> candidates, boolean breakPaused) {
        if (cfg.diagnostics.get()) diag.turnRefusals++;
        releaseCreepForward();

        // Bar what we just refused from being walked back to. Asked with a zero floor,
        // which names the block reAim WOULD have taken — the thing the refusal was about.
        SweepPassPolicy.Pass refused =
            SweepPassPolicy.reAim(candidates, head.serverYaw, head.serverPitch, sweepDir, 0f,
                                  latchDegPerTick());
        // ...and say what it was we refused. The counters alone cannot tell a veto
        // doing its job from a floor sized wrong; the harvest and the swing can. Paid
        // for once per escape, and only while diagnostics are on.
        if (refused != null && cfg.diagnostics.get()) {
            for (SweepAimController.Candidate c : candidates) {
                if (c.id() != refused.id()) continue;
                // crossed(), not harvest(): report the quantity the veto actually tested,
                // or the token cannot be read against the floor that refused it.
                diag.turnRefusedHarvest = SweepPassPolicy.crossed(
                    candidates, head.serverYaw, head.serverPitch, c);
                diag.turnRefusedAngle = AimConditioningPolicy.screenAngle(
                    head.serverYaw, head.serverPitch, c.yaw(), c.pitch());
                break;
            }
        }
        // Is the bet even on offer? Barring MINING here is justified by ONE thing — that
        // the ticks buy a denser face somewhere else — and mine-vs-walk is the module's
        // own answer to exactly that question, so ask it BEFORE making the bet instead of
        // auditing the result six ticks later.
        //
        // It answered "mine here" on every barred tick of the 2026-08-04 session, and not
        // by coincidence: `why wedge` is what MineGate records when a block was reachable
        // AND mineBeatsWalk said mine it, so the token that names these ticks is itself
        // the proof that walking was never the better move. Every one of those escapes
        // bought a second of standing still at 0 BPS next to ~34 reachable candidates.
        //
        // Airborne gate off, same as the straggler check above and for the same reason: this
        // runs with MINING already active, and the gate would answer "nowhere is minable"
        // for every tick of a hop, turning a refused turn into an escape on the strength of
        // the feet being off the ground.
        boolean walkOnOffer = !selector.mineBeatsWalk(
            selector.findBestReachableBlock(false), selector.findWalkTarget());

        // Anchor the bet as it is made: a refusal with no alternative on offer is written
        // off on the spot, one with a real alternative earns its window and is audited by
        // displacement. See TurnVetoFuse.
        if (mc.player != null) {
            turnFuse.refused(mc.player.getX(), mc.player.getZ(), walkOnOffer);
        }

        if (!walkOnOffer) {
            // Nowhere better to be. Take the cheap pass rather than stand still for it:
            // the fuse is suspended above, so the next tick's pick draws a zero floor and
            // mines, and the suspension lifts as soon as the body has got somewhere so the
            // next face is judged on its own merits. The face is NOT excluded — we are
            // about to mine it. Hold the head for this one tick, the same beat the grace
            // window holds for — and mine through it, for the same reason the grace window
            // now does (see parkHeadKeepMining): standing down was never part of the bet.
            parkHeadKeepMining(breakPaused);
            return;
        }

        if (refused != null && mc.player != null) {
            BlockPos p = BlockPos.of(refused.id());
            // At or above the feet only. A below-feet cluster is the floor we descend
            // into, and excluding it would strand the dig-down — the same guard the stall
            // watchdog applies for the same reason.
            if (p.getY() >= mc.player.blockPosition().getY()) selector.excludeWalkCluster(p);
        }

        if (mc.player != null) {
            wedgeEscape.arm(WEDGE_ESCAPE_TICKS, mc.player.getX(), mc.player.getZ());
        }
        sweepEndpointId = Long.MIN_VALUE;
        sweepChain = EMPTY_CHAIN;
        frontDrillId = Long.MIN_VALUE;
        targetBlock = null;
        setState(MinerState.WALKING);
        tickWalking();
    }

    /**
     * Drive the attack key from this tick's break gate, and census what it decided.
     *
     * <p>Continuous hold — the key difference from Hold mode and the reason manual
     * mining hits ~20 BPS: the attack key is NEVER released between blocks. Releasing
     * on every gap (as mineBlockHold does) resets vanilla break progress and makes the
     * re-press a fresh click with its own cooldown. Holds straight THROUGH air gaps
     * ({@code getCrosshairBlock() == null}); only a real, non-wanted, solid block lets
     * it up, so a whitelist user still never breaks the wrong block.
     *
     * <p>Drives the vanilla key DIRECTLY, not via {@code setAttackKeyPressed}: that
     * helper bumps vanilla's {@code timesPressed} on every released->pressed edge,
     * which a server reads as a discrete CLICK. A momentary release — a refused pass,
     * a whitelist graze, a brief candidate gap — must resume as a seamless hold, never
     * machine-gun into per-tick clicks (a public-server anti-cheat tell). Vanilla's
     * continuous block-breaking runs off {@code isPressed()}, not {@code timesPressed},
     * so a purely held key still mines at full speed.
     *
     * <p>{@code attackLatched} is the one release Sweep cannot skip: this mode never
     * lets the key up between blocks, so it is also the only mode that never
     * accidentally clears vanilla's attack-cooldown latch. Without that term a single
     * GUI open/close mid-session buys ~500 s of sweeping a live face and breaking
     * nothing ({@link AttackLatchPolicy}).
     *
     * <p>Shared with {@link #parkHeadKeepMining} so a tick that withholds the TURN
     * still runs the same gate — see there for why that matters.
     */
    /**
     * Whether the head moved at all this tick, by the same measure the {@code hd} census
     * prints.
     *
     * <p>Deliberately the LIVE angles and not the commanded ones. The question the aim
     * economy has to answer is "is the head doing anything, or is it sitting on dead mass"
     * — and an aim that is being refused, clamped or slewed reads as motion in the command
     * and as stillness in the world. Only the world can answer it.
     *
     * <p>Shares {@link MinerDiagnostics#HEAD_STILL_DEG} with the census on purpose: a
     * decision taken on one definition of "still" and logged against another is a
     * diagnosis that cannot be repeated.
     */
    private void measureHeadStep() {
        if (mc.player == null) {
            haveLastLook = false;
            headStillThisTick = false;
            return;
        }
        float yaw = mc.player.getYRot(), pitch = mc.player.getXRot();
        if (haveLastLook) {
            double step = Math.hypot(Mth.wrapDegrees(yaw - lastLookYaw), pitch - lastLookPitch);
            headStillThisTick = step < MinerDiagnostics.HEAD_STILL_DEG;
        } else {
            // First tick after a spawn or a relocation: no previous angle, so no step. Call
            // it moving — the rule may only ever FIRE on evidence, never on the absence of it.
            headStillThisTick = false;
        }
        lastLookYaw = yaw;
        lastLookPitch = pitch;
        haveLastLook = true;
    }

    private void driveBreakGate(boolean breakPaused, BlockPos posTarget) {
        // "Wanted" is asked of the BLOCK, not of the last scan's position set (see
        // WantedBlockPolicy). The set is a throttled snapshot of a banded sphere, so it
        // says no to blocks that regenerated since the scan — in a mine that refills,
        // most of the face after every reset — and to anything a layer outside the
        // band. Each of those was a released key on a live face.
        BlockPos cross = scanner.getCrosshairBlock();
        // ...and the one block outside the wanted set the miner may still break: the door
        // a dead-end breakthrough committed to this tick. committedDoor() READS the
        // selector's memo and never fills it, so an ordinary mining tick pays nothing and
        // a tick that never ran a candidate pass can never open this gate by accident.
        // Everything below — the floor, the step, the latch — still applies to a door
        // exactly as it applies to wanted mass. See BreakthroughPolicy.
        boolean releaseForWhitelist = cross != null && !scanner.wantedAt(cross)
            && !cross.equals(selector.committedDoor());
        // ...and the same question the SELECTORS ask about a below-feet block, asked
        // where the block actually breaks. The key is held continuously and vanilla
        // breaks whatever the crosshair crosses, so a pass between two perfectly legal
        // endpoints takes the ground out from under the player in passing — with the
        // depth cap engaged on every tick of the window. That is half of `depth 10/5
        // c100%`; see StepDownPolicy for the other half.
        boolean releaseForFloor = !releaseForWhitelist && floorRefuses(cross);
        // ...and the block a committed carve is sparing, asked where the block actually
        // breaks. The selectors never aim at it, which is exactly why this is needed: the
        // key is held continuously, so a pass crossing it breaks it with no decision behind
        // the break. See BreakBlocker.STEP.
        boolean releaseForStep = !releaseForWhitelist && !releaseForFloor && stepRefuses(cross);
        // Feed the aim economy its missing premise. These three — outside the wanted set,
        // a floor block the brakes refuse, no block under the crosshair at all — are the
        // states in which holding this aim breaks nothing NOW and nothing LATER, so the
        // turn away from it is free. breakPaused and the attack latch are deliberately not
        // here: those are timing, they clear themselves in a tick or two, and turning the
        // head does not help them. See DeadAimPolicy.
        //
        // ...and, with it, what the head was doing while it stood there. A gated tick with
        // the head MOVING is the transit DEAD_RUN_TICKS is sized for; the same tick with
        // the head STILL cannot be a transit at all, and gets the shorter threshold.
        deadAim.tick(releaseForWhitelist || releaseForFloor || releaseForStep || cross == null,
            headStillThisTick);
        // ...and the one state in which all three of those releases are guarding against
        // something that cannot happen. Inside vanilla's post-break window
        // (`destroyDelay > 0`) continueDestroyBlock returns before it looks at the position
        // at all: no progress, no packet, nothing to protect the crosshair block from. The
        // window only runs down while the key is HELD on a block, so releasing through it
        // does not shorten it — the five ticks are still owed afterwards, and the cycle
        // stretches one tick for one. Five ticks a block is half the cycle on a mine the
        // tool grinds, which is why this is the fix and not a tidy-up. See BreakDelayPolicy.
        //
        // breakPaused and the attack latch below are deliberately NOT excused: the operator
        // asked for the key up, and with `missTime` stamped continueAttack returns before
        // continueDestroyBlock is reached, so holding buys no decrement there either.
        int destroyDelay = vanillaDestroyDelay();
        boolean cooling = BreakDelayPolicy.cooling(destroyDelay);
        boolean holdThrough = BreakDelayPolicy.gateMayHold(destroyDelay);
        boolean keyUpForWhitelist = releaseForWhitelist && !holdThrough;
        boolean keyUpForFloor = releaseForFloor && !holdThrough;
        boolean keyUpForStep = releaseForStep && !holdThrough;
        // The server's ceiling, not vanilla's. Releasing the key is the only veto this module
        // has over the crosshair aperture, and without it the budget bounds nothing.
        boolean rateSpent = !breakRate.allowed(BreakRateLimiter.tickOf(MinerClock.nowMs()));
        if (rateSpent && cfg.diagnostics.get()) diag.rateHeldTicks++;
        // ...and Grim's, on the other half of FastBreak. A grind opened off the ground is
        // predicted at five ticks and finished in one the moment the body lands, which is
        // the whole of the `diff=...ms` alert. Releasing is the only way to stop vanilla
        // opening one. Excused inside the post-break window for the same reason the three
        // releases above are: continueDestroyBlock returns before it looks at the position,
        // so no grind can open there and the key would only chatter.
        // See AirborneGrindPolicy.
        //
        // ONE tick, on the landing edge. The first version released the key for every airborne
        // tick and cost far more than it bought: the key is the only veto this module has over
        // the CROSSHAIR aperture, so holding it up stops vanilla breaking too, and airborne
        // mining runs 0.454 breaks per mining tick rather than nothing. See AirborneGrindPolicy
        // for the measurement that killed it — and for why the landing tick is the only one that
        // can feed FastBreak's `diff` half.
        boolean onGroundNow = mc.player != null && mc.player.onGround();
        boolean airborneGrind = AirborneGrindPolicy.dropsGrind(
            wasAirborne, onGroundNow, mc.gameMode != null && mc.gameMode.isDestroying());
        wasAirborne = !onGroundNow;
        // ...and the structural half. The landing edge above times ONE tick right; this makes
        // the timing irrelevant by never letting a multi-tick break exist. A break that goes
        // through startDestroyBlock sends a START and nothing else, so no FINISHED_DIGGING is
        // ever emitted and neither half of FastBreak has anything to read. Needed because a
        // sweeping crosshair emits a START on every block it crosses (continueDestroyBlock
        // delegates to startDestroyBlock whenever sameDestroyTarget fails) and Grim keeps ONE
        // break context, so a finish is timed against the newest START rather than its own.
        // Excused inside the post-break window for the same reason the others are: nothing can
        // accumulate there, and the key would only chatter. See the no-grind setting for the
        // measured price — this is a superset of the blanket airborne refusal that was removed.
        boolean noGrind = cfg.noGrind.get() && !holdThrough
            && cross != null && !crosshairOneShot(cross);
        if (noGrind && cfg.diagnostics.get()) diag.noGrindHeldTicks++;
        if (airborneGrind && cfg.diagnostics.get()) diag.airGrindHeldTicks++;
        boolean keyDown = !breakPaused && !keyUpForWhitelist && !keyUpForFloor && !keyUpForStep
            && !breaker.attackLatched && !rateSpent && !airborneGrind && !noGrind;
        if (mc.options != null) {
            mc.options.keyAttack.setDown(keyDown);
        }
        recordBreakGate(breakPaused, keyUpForWhitelist, keyUpForFloor, keyUpForStep, cooling);

        // ...and the second aperture. Everything above decides what the CROSSHAIR is allowed
        // to break; this decides whether the block the pass actually CHOSE may be broken by
        // name. The two do not compete: the crosshair keeps its tick, and the named break is
        // withheld on any tick vanilla is going to take a block itself. See PositionBreaker.
        //
        // posTarget is null on the refused-pass path — that tick has no validated aim of its
        // own, and naming last tick's block would be breaking something nothing chose.
        // Deliberately NOT extended to a breakthrough door. A door is the one block outside
        // the wanted set the miner may break, and its three-block budget is decremented by
        // the crosshair watch in SuperMiner; routing it through a second path would need the
        // accounting in two places to agree, for a block that comes up once a dead end.
        boolean targetWanted = posTarget != null && scanner.wantedAt(posTarget)
            && !floorRefuses(posTarget) && !stepRefuses(posTarget);
        // What vanilla's key path will attack later this tick (Minecraft.tick calls
        // continueAttack after the entity tick the named break rides on), or null. Inside the
        // post-break window it attacks nothing, whatever the key says.
        BlockPos vanillaTarget = keyDown && !cooling ? cross : null;
        positionBreaker.offer(posTarget, targetWanted, breakPaused,
            breaker.attackLatched, vanillaTarget);
    }

    /**
     * {@code MultiPlayerGameMode.destroyDelay} — ticks vanilla will refuse to advance any
     * break. Zero when there is no game mode yet, which reads as "not cooling" and leaves
     * every gate exactly as it was.
     */
    /**
     * Whether the held tool takes the crosshair block off in a single tick RIGHT NOW —
     * penalty for being off the ground included, because that is the whole question
     * {@link AirborneGrindPolicy} asks. Same expression {@code PositionBreaker#oneShot}
     * uses, so the two apertures cannot disagree about what "one hit" means.
     */
    private boolean crosshairOneShot(BlockPos pos) {
        if (pos == null || mc.player == null || mc.level == null) return false;
        var state = mc.level.getBlockState(pos);
        if (state.isAir()) return false;
        return state.getDestroyProgress(mc.player, mc.player.level(), pos) >= 1.0f;
    }

    private int vanillaDestroyDelay() {
        return mc.gameMode == null ? 0
            : ((IMultiPlayerGameModeAccessor) mc.gameMode).getDestroyDelay();
    }

    /**
     * Vanilla's accumulated break progress ON {@code pos}, or zero when the progress it holds
     * belongs to some other block.
     *
     * <p>The position test is the whole of it: {@code destroyProgress} is a single field and
     * asking it without asking {@code destroyBlockPos} would read a neighbour's part-done break
     * as this target's, which is precisely the confusion the aim is being steadied to prevent.
     */
    private float vanillaProgressOn(BlockPos pos) {
        if (mc.gameMode == null || pos == null) return 0f;
        IMultiPlayerGameModeAccessor gm = (IMultiPlayerGameModeAccessor) mc.gameMode;
        return pos.equals(gm.getDestroyBlockPos()) ? gm.getDestroyProgress() : 0f;
    }

    /**
     * Notice a break that was thrown away part-done rather than finished.
     *
     * <p>Runs once per tick, before any gate: {@link #driveBreakGate} is reachable twice in a
     * tick and a sample taken inside it would count one path twice and the other never — the
     * same trap {@link #measureHeadStep} documents.
     *
     * <p>Nothing else can see this. Vanilla zeroes {@code destroyProgress} on a finished break
     * and on an abort alike, and an abort is one released tick away at all times: with the
     * attack key up, {@code Minecraft.continueAttack(false)} calls {@code stopDestroyBlock},
     * which zeroes the progress standing on {@code destroyBlockPos} and sends ABORT to the
     * server. On a mine the tool one-shots that costs a single tick and is invisible by right;
     * on one it grinds it costs everything paid for the block so far, and the loss showed up
     * nowhere on the diagnostics line.
     */
    private void sampleBreakProgress() {
        if (mc.gameMode == null || mc.level == null) {
            lastBreakPos = null;
            lastBreakProgress = 0f;
            return;
        }
        IMultiPlayerGameModeAccessor gm = (IMultiPlayerGameModeAccessor) mc.gameMode;
        BlockPos now = gm.getDestroyBlockPos();
        float progress = gm.getDestroyProgress();

        // A tick of grinding off the ground is worth a fifth of one — vanilla divides the
        // destroy progress by five when the player is airborne — and on a one-shot mine that
        // is invisible by right, since a block whose ground delta is >= 5 still falls in the
        // air. Counted, not acted on: a hop over a half-broken block is a movement decision
        // and the number has to exist before it is worth changing one.
        if (progress > 0f && cfg.diagnostics.get() && mc.player != null && !mc.player.onGround()) {
            diag.airborneBreakTicks++;
        }

        if (lastBreakPos != null && cfg.diagnostics.get()) {
            boolean stillThere = mc.level.getBlockState(lastBreakPos).getBlock() == lastBreakBlock;
            boolean stillOnIt = progress > 0f && lastBreakPos.equals(now);
            if (BreakDelayPolicy.abandoned(lastBreakProgress, stillThere, stillOnIt)) {
                diag.progressAborts++;
                diag.progressLostBlocks += BreakDelayPolicy.lostWork(lastBreakProgress);
            }
        }

        if (progress > 0f && now != null) {
            lastBreakPos = now.immutable();
            lastBreakProgress = progress;
            lastBreakBlock = mc.level.getBlockState(lastBreakPos).getBlock();
        } else {
            lastBreakPos = null;
            lastBreakProgress = 0f;
            lastBreakBlock = null;
        }
    }

    /**
     * Whether the vertical brakes refuse the block the crosshair is resting on.
     *
     * <p>Deliberately the selector's own rule and not one of its own: the candidate
     * set, the break gate and the body must refuse the same blocks, or the miner simply
     * does through one what it was forbidden through another. That is exactly how the
     * depth cap came to read {@code c100%} while the player sank a layer a second.
     *
     * <p><b>And it asked half of it for eleven days.</b> The rule grew a second half
     * ({@link StepDownPolicy#mayMineFooting}, which spares the footing of the cell the body
     * is creeping into while the layer dwell holds) and only the candidate set was taught
     * it. So nothing aimed at that block and nothing stopped the sweep from grazing it
     * either — and mining a feet-level face points the head at it by construction: the tick
     * the face breaks, the ray carries on into the cell behind and lands on its floor. That
     * is the reported «вскапывает блок ниже ног перед собой и падает в эту дыру». Both
     * halves now live in {@link BelowFeetPolicy} and both callers ask it.
     */
    private boolean floorRefuses(BlockPos cross) {
        if (cross == null || mc.player == null) return false;
        return !selector.stanceAllows(cross);
    }

    /**
     * Whether the crosshair is resting on the step a committed ascent carve is sparing.
     *
     * <p>Deliberately asked of {@code AscentGovernor} and not re-derived here: the candidate
     * set, the break gate and the body must refuse the same block, or the miner simply does
     * through one what it was forbidden through another.
     *
     * <p><b>The in-flight arc protects the step too, and it has to.</b> A committed carve is
     * not the protection's whole window — it is only the first part of it. {@code step} names
     * a cell on the OLD layer, and {@code AscentStepPolicy#stillAhead}'s {@code dy == 0}
     * requirement drops the carve the moment the hop's floored feet Y leaves that layer, which
     * happens on the way UP, well before touchdown — not on landing. For the rest of the
     * flight the body is airborne over its own take-off column and nothing else in the gate
     * names the step — {@link #floorRefuses} may or may not refuse it, depending on where the
     * airborne feet round to and on whether the dwell happens to be holding, so it protects
     * nothing reliably — while the attack key is still held and the sweep is still flying the
     * head. One graze takes the step out from under the
     * landing and the body drops back exactly where it started. So the arc carries the
     * protection for the rest of the flight; both fields below already hold exactly the right
     * values for exactly that window.
     */
    private boolean stepRefuses(BlockPos cross) {
        if (cross == null) return false;
        if (stepHop.flying() && cross.equals(stepHopStep)) return true;
        AscentGovernor.Carve carve = ascent.carve();
        return carve != null && carve.protects(cross);
    }

    /**
     * The worth veto refused this pass: hold the head still, but go on mining.
     *
     * <p>The veto answers one question — "is this head SWING worth making" — and the
     * two paths that acted on it answered a much larger one. Both parked the head, let
     * the attack key go and released the creep, so a refusal cost four consecutive
     * dead ticks (the {@link #TURN_REFUSAL_GRACE} window, then the refusal tick that
     * discovers there is nowhere better to walk and stands down for a beat). At 20
     * ticks a second that is a fifth of the window at 0 BPS for a decision that was
     * only ever about where to LOOK, and it is invisible in the log: neither path
     * censused the tick, so those ticks appear in {@code state M21} and in no other
     * token. That is the gap between {@code M21 / wl 9} and 5 breaks in the 2026-08-04
     * session — nine ticks gated, seven unaccounted, five productive.
     *
     * <p>So withhold the turn and nothing else. The crosshair is still resting on the
     * face it was mining, vanilla keeps breaking whatever is under it, and the creep
     * keeps the body eating forward — which is also what resolves the refusal, since a
     * body a block further in is looking at a different face. A human deciding where to
     * look next does not let go of the mouse button.
     */
    private void parkHeadKeepMining(boolean breakPaused) {
        head.driveRotation = false;
        // No named break on this path: the pick was refused, so there is no validated aim
        // this tick and last tick's target is not this tick's decision. The crosshair path
        // below carries the tick, exactly as it did before the second aperture existed.
        driveBreakGate(breakPaused, null);
        if (cfg.diagnostics.get()) diag.turnParkTicks++;
        tickCreepIntoWall(breakPaused);
    }

    /**
     * Blocks below the tracked cycle top — the numerator of the {@code depth} token.
     *
     * <p>Zero when there is no tracked top yet, which reads as "in the band" and so never
     * triggers an escape: a strand cannot be diagnosed against a reference that does not exist.
     */
    private int depthBelowCycleTop() {
        if (mc.player == null || descent.cycleTopY() == Integer.MIN_VALUE) return 0;
        return descent.cycleTopY() - mc.player.blockPosition().getY();
    }

    /**
     * Climb out of a strand instead of parking on it.
     *
     * <p>{@link StrandedEscapePolicy} decides WHETHER; this is the drive, and it exists because
     * unlocking the ascent alone would have been inert. The whole carve executor —
     * {@link #tickCreepIntoWall} into {@code tickStepHop} into {@code driveHopKeys} — hangs off
     * {@code tickSweepMining} and {@link #parkHeadKeepMining}, both under {@code tickMining}, and
     * the crumb-stop returns before the state dispatch ever reaches it. A carve would arm and
     * nothing would execute it.
     *
     * <p><b>The head is aimed explicitly here, and nowhere else needs to.</b> On the mining path
     * a carve's cells arrive as a PREFERENCE inside the candidate pool ({@code tickSweepMining}'s
     * {@code isCarveCell} branch) — and an empty pool is the entire reason this method is
     * running, so that route yields to nothing. Naming the cell directly is what lets the break
     * gate open on it.
     *
     * <p>Keys are deliberately NOT released: the hop needs them. {@link #driveBreakGate} still
     * refuses the key on anything unwanted, on the floor and on {@code carve.step()} — the block
     * being stood on to climb — so holding it costs nothing where there is nothing to take.
     */
    /**
     * Stop pressing into the climbable and let the body settle back onto the ground.
     *
     * <p>Releasing is the whole action: vanilla clamps a climbable descent to 0.15/tick with
     * nothing pressing in, so the body sinks to the floor by itself. Pressing anything is
     * what holds it there — forward climbs if it faces the ladder, and
     * {@code tickCreepIntoWall}'s arrest presses forward deliberately for exactly that
     * reason. So this releases the walk keys and takes the tick, and the budget in
     * {@link GroundingPolicy} is what keeps a deep shaft from turning that into a ride.
     *
     * <p>The head is left alone. Where it points has no bearing on the stance, and freezing
     * it for a few ticks would be visible for no gain.
     *
     * @return whether this tick belongs to the dismount
     */
    private boolean driveDismount() {
        if (mc.player == null || mc.options == null) return false;
        GroundingPolicy.Action action = GroundingPolicy.decide(
            mc.player.onGround(), mc.player.onClimbable(), ascent.ascendNow(), airborneTicks);
        if (action != GroundingPolicy.Action.DISMOUNT) return false;

        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyAttack.setDown(false);
        if (cfg.diagnostics.get()) diag.dismountTicks++;
        return true;
    }

    private void driveStrandedEscape() {
        if (mc.player == null || mc.level == null) {
            head.driveRotation = false;
            return;
        }
        // A stale chain from the last mining tick would walk the head away from the climb.
        head.setSweepPath(null, null);

        AscentGovernor.Carve carve = ascent.carve();

        // The destination used to be the operator-drawn area centre, always, on the reasoning
        // that a stranded body can see nothing -- true of the 2026-08-19 strand (`wtgt 12 ...
        // via0`) and false of the one measured 2026-08-20, which held `wtgt 1371 bur279 wx311
        // sx0 via781` for its whole length. The body was not blind; it was in a cleared pocket
        // with nothing in REACH. So ask the selector first and keep the drawn geometry as the
        // fallback it should always have been. See StrandedDestinationPolicy.
        BlockPos scanTarget = selector.findWalkTarget();
        BlockPos areaAnchor = area.center();
        StrandedDestinationPolicy.Destination pick =
            StrandedDestinationPolicy.choose(scanTarget != null, areaAnchor != null);
        BlockPos anchor = switch (pick) {
            case SCAN_TARGET -> scanTarget;
            case ANCHOR -> areaAnchor;
            case NONE -> null;
        };
        // The latch is a fact about ONE destination. Carrying it onto the next is what turned
        // a single failed route into 244 ticks of parking across 27 strand windows.
        long destId = anchor == null ? Long.MIN_VALUE : anchor.asLong();
        if (StrandedDestinationPolicy.latchClears(strandDestId, destId)) {
            strandWalkStalled = false;
            strandDestId = destId;
        }
        if (cfg.diagnostics.get()) diag.strandDestScan = pick == StrandedDestinationPolicy.Destination.SCAN_TARGET;
        double anchorDistSq = anchor == null ? 0.0
            : mc.player.distanceToSqr(Vec3.atCenterOf(anchor));
        // The walk was worth having — it resolved a strand in 3.4 seconds on 2026-08-19 —
        // but it fails silently when the anchor is unreachable: the pathfinder runs out of
        // route (`wlk cd 19`, no path component) and the body sits at spd 0.0 while the
        // budget drains. Progress has to be an input, and once it has failed it stays failed:
        // checkNoProgress reports the stall on one tick and re-arms itself.
        if (anchor != null && !strandWalkStalled && checkNoProgress(anchor)) {
            strandWalkStalled = true;
        }
        StrandedExitPolicy.Exit exit = StrandedExitPolicy.exit(
            carve != null, anchor != null, anchorDistSq,
            // hasMineableCandidate, not "the scan set is non-empty". The scan reaches
            // `search-range` (20) and breaking reaches `range` (4.5), so the second question
            // was answering the first: measured 2026-08-20, `scan 1489` with `r1485` of them
            // refused for range took DIG for 19 ticks and produced a motionless body.
            strandWalkStalled, selector.hasMineableCandidate());
        if (cfg.diagnostics.get()) {
            diag.strandAnchorDist = anchor == null ? -1 : Math.sqrt(anchorDistSq);
            diag.strandStalled = strandWalkStalled;
            switch (exit) {
                case CLIMB -> diag.strandClimbTicks++;
                case WALK -> diag.strandWalkTicks++;
                case DIG -> diag.strandDigTicks++;
                case PARK -> diag.strandStuckTicks++;
            }
        }

        if (exit == StrandedExitPolicy.Exit.WALK) {
            // The state is already IDLE by the time this runs, so exitState(MINING) — which
            // normally does this — has long since fired and will not fire again. Without an
            // explicit release, a tick that carved (and so held the key through
            // driveBreakGate) would hand a held attack key to every walking tick after it.
            breaker.releaseAndReset();
            // The same two drivers tickReturning uses, and for the same reason: this is
            // travel to a named point, not a mining approach.
            if (cfg.usePathfinder.get() && cfg.autoWalk.get()) {
                path.handlePathfinding(anchor);
            } else {
                walker.moveToward(anchor);
            }
            return;
        }
        if (exit == StrandedExitPolicy.Exit.DIG) {
            // The crumb-stop parked because nothing nearby forms a viable CLUSTER — which is
            // a requirement of walking somewhere worth mining, not of breaking a block. The
            // wtgt census on the dead run says those blocks passed the exclusion and
            // exposed-face tests: they are real and reachable. A body that is stuck does not
            // need a cluster, it needs any block whose removal opens a way, so hand the tick
            // back to the ordinary mining drive and let it take what is there.
            if (state != MinerState.MINING) setState(MinerState.MINING);
            tickMining();
            return;
        }
        if (exit == StrandedExitPolicy.Exit.PARK) {
            head.driveRotation = false;
            walker.releaseAllKeys();
            breaker.releaseAndReset();   // same reason as the WALK branch above
            return;
        }

        BlockPos cell = firstSolidCell(carve.landingLow(), carve.landingHigh(), carve.headroom());
        Vec3 point = cell == null ? null : scanner.visibleAimPoint(cell);
        if (point != null) {
            float minP = cfg.minPitch.get().floatValue();
            float maxP = cfg.maxPitch.get().floatValue();
            float pitch = (float) Rotations.getPitch(point);
            // Same widening the sweep does: a cell outside the configured band is still the
            // cell that has to go, and refusing to look at it would strand us against our own
            // clamp. See tickSweepMining's clampMaxPitch/clampMinPitch.
            head.clampMaxPitch = pitch > maxP ? Math.min(90f, pitch) : maxP;
            head.clampMinPitch = pitch < minP ? Math.max(-90f, pitch) : minP;
            head.rotTargetYaw = (float) Rotations.getYaw(point);
            head.rotTargetPitch = Mth.clamp(pitch, head.clampMinPitch, head.clampMaxPitch);
            head.driveRotation = true;
        } else {
            // Nothing to clear: either no carve yet, or its cells are already air and the climb
            // is a pure jump. Leave the head where it is and let the arc run.
            head.driveRotation = false;
        }
        driveBreakGate(false, null);
        tickCreepIntoWall(false);
    }

    /** The first of the carve's cells that is still standing, or null if all are already air. */
    private BlockPos firstSolidCell(BlockPos... cells) {
        for (BlockPos p : cells) {
            if (p != null && !mc.level.getBlockState(p).isAir()) return p;
        }
        return null;
    }

    /**
     * Name what the head is trying to look at, and how far from it the head actually
     * is. The counterpart to the break gate's offender tag: that says where the
     * crosshair IS, this says where it was asked to be, and only the pair can tell an
     * aim pointing at the wrong mass from an aim that is not being flown. See
     * {@link MinerDiagnostics#aimBlockId}.
     */
    private void recordAim(BlockPos aim) {
        if (!cfg.diagnostics.get() || aim == null || mc.player == null || mc.level == null) return;
        BlockPos feet = mc.player.blockPosition();
        diag.aimBlockId = BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(aim).getBlock()).toString();
        diag.aimDx = aim.getX() - feet.getX();
        diag.aimDy = aim.getY() - feet.getY();
        diag.aimDz = aim.getZ() - feet.getZ();
        // Against the LIVE head, not serverYaw: the break gate raycasts from the live
        // rotation, so this has to measure the same thing that gate does.
        diag.aimOffDeg = AimConditioningPolicy.screenAngle(
            mc.player.getYRot(), mc.player.getXRot(), head.rotTargetYaw, head.rotTargetPitch);
        diag.aimOwnColumn = head.ownColumn(aim);
    }

    /**
     * Census one sweep tick against every gate that can stop break progress.
     *
     * <p>The key-up terms are passed in because only the caller knows them; the
     * vanilla terms are probed here. All of it is read straight off the client
     * — no inference — so the diagnostics line names the actual gate rather than
     * the most recently suspected one. See {@link BreakGatePolicy}.
     */
    private void recordBreakGate(boolean breakPaused, boolean releaseForWhitelist,
                                 boolean releaseForFloor, boolean releaseForStep,
                                 boolean cooling) {
        if (mc.player == null) return;
        BreakBlocker blocker = BreakGatePolicy.classify(
            breakPaused,
            releaseForWhitelist,
            releaseForFloor,
            releaseForStep,
            breaker.attackLatched,
            mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed(),
            mc.player.isUsingItem(),
            mc.player.getMainHandItem().has(DataComponents.PIERCING_WEAPON),
            mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.BLOCK,
            cooling);
        diag.blockedSinceBreak[blocker.ordinal()]++;
        if (cfg.diagnostics.get()) {
            diag.blocked[blocker.ordinal()]++;
            // Name the block the whitelist gate tripped over. "wl 21" classifies the
            // gate but not its cause, and the pool is a set of POSITIONS, so the
            // offender could be an unbreakable surface, an un-whitelisted type, or a
            // stale scan — three different fixes. Last one of the window wins; the
            // gate is either firing constantly (all the same block) or not at all.
            if (blocker == BreakBlocker.WHITELIST) {
                BlockPos cross = scanner.getCrosshairBlock();
                BlockPos feet = mc.player.blockPosition();
                if (cross != null && mc.level != null) {
                    diag.wlBlockId = BuiltInRegistries.BLOCK
                        .getKey(mc.level.getBlockState(cross).getBlock()).toString();
                    diag.wlDx = cross.getX() - feet.getX();
                    diag.wlDy = cross.getY() - feet.getY();
                    diag.wlDz = cross.getZ() - feet.getZ();
                    // ...and tally the TYPE. Usually these are the mine's server-protected
                    // rim (WorldGuard), which the list correctly refuses — so the count is
                    // an aim measurement, not a misconfiguration. See BreakGatePolicy.
                    diag.wlTypes.merge(diag.wlBlockId, 1, Integer::sum);
                }
            }
        }
    }

    /**
     * Stand where the hole will actually let you through, while digging the block under
     * your own feet.
     *
     * <p>The player box is 0.6 wide and the hole one block breaking leaves is 1x1, so the
     * body drops only if its centre lies inside roughly the middle third on both axes —
     * about one stopping position in six. Nothing in the module ever put it there: the
     * simple walker stops within 0.5 of the cell centre, the path executor within 0.8, and
     * the creep pins the body flush against a face. Off centre, the box overlaps the
     * neighbouring column, whose floor is still solid, so the player finishes the block and
     * then stands on the rim of a one-deep pit. The descent is self-cancelling from there:
     * the column reads as empty, the far crumbs come back into the pool, and the miner
     * turns round and treks after them — exactly the reported behaviour.
     *
     * <p>So nudge the body into the window first. Deliberately a window with margin and
     * not the exact centre: a player does not centre themselves perfectly, and demanding
     * it would leave the stance oscillating on sub-block noise forever. The nudge reuses
     * the walking octant quantiser, so the keys look like ordinary WASD adjustment.
     *
     * <p>Replaces the creep on these ticks — {@code wallInFront} probes the mine set at
     * body height and finds air over a pit, so the creep releases forward and drives
     * nothing at all at exactly the moment the stance matters.
     */
    private void tickDigDownStance() {
        if (mc.options == null || mc.player == null) return;
        // This branch owns the movement keys and returns without ever reaching
        // tickCreepIntoWall, so an arc in flight stops being advanced here — and it can hold
        // MINING for many ticks, long enough for the resumed arc to drive forward and jump
        // along a bearing latched at a position the body left. Drop it. cancel(), not reset():
        // the attempt count is keyed to the destination and must outlive one interrupted arc.
        stepHop.cancel();
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);

        double fx = DigDownStancePolicy.frac(mc.player.getX());
        double fz = DigDownStancePolicy.frac(mc.player.getZ());
        if (DigDownStancePolicy.centred(fx, fz)) {
            // In the window: stand still and let the block finish. Any further input
            // would only walk the body back out of it.
            walker.releaseTravelKeys();
            return;
        }

        DigDownStancePolicy.Nudge n = DigDownStancePolicy.nudge(fx, fz);
        float bearing = WalkSteerPolicy.bearingOf(n.dx(), n.dz());
        if (Float.isNaN(bearing)) {
            walker.releaseTravelKeys();
            return;
        }
        WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(
            SweepAimController.wrapDegrees(bearing - mc.player.getYRot()));
        mc.options.keyUp.setDown(s.forward());
        mc.options.keyDown.setDown(s.back());
        mc.options.keyLeft.setDown(s.strafe() < 0);
        mc.options.keyRight.setDown(s.strafe() > 0);
    }

    /**
     * Walk the body under the ceiling it is mining.
     *
     * <p>The mirror of {@link #tickDigDownStance}, and it exists for the same sentence:
     * the creep drives nothing useful in this geometry. {@link #wallInFront} probes a
     * single ray along {@link #creepBearing}, which is the face being eaten — and a
     * ceiling target is not on it. (Before the creep was steered, that ray was the live
     * head, and for a ceiling target the head yaw is the bearing of a sub-block
     * horizontal offset: {@link AimConditioningPolicy} holds the yaw only when the aim is
     * own-column AND near-vertical, and explicitly excludes the ceiling aim point from the
     * second half — "a ratio of 1.4, nowhere near vertical". Correct for the head, which
     * needs that bearing to land the crosshair; wrong for the body, which inherited it and
     * stood still. Either way the creep is not the mechanism that walks under a roof.)
     *
     * <p>So the body gets a heading of its own. {@link WalkSteerPolicy} quantises it onto
     * the eight WASD octants, which are measured relative to the body yaw, so the body
     * travels correctly <em>while the head looks straight up</em> — the coupling this
     * whole change is about. Sprint off (a controlled walk, not a charge), and the
     * settings that stand the creep down stand this down too.
     *
     * @return whether this tick's body is the stance's to drive; {@code false} hands the
     *         tick back to {@link #tickCreepIntoWall} exactly as before this existed
     */
    private boolean tickCeilingStance(boolean breakPaused) {
        if (mc.options == null || mc.player == null || mc.level == null) return false;
        boolean enabled = cfg.creepIntoWall.get()
            && !breakPaused
            && !cfg.pauseMiningWhileMoving.get();
        if (!enabled) {
            recordRoof(CeilingStancePolicy.OFF_CFG, false);
            return false;
        }
        // A committed carve owns the body. Two of its three cells sit at feet+2, so this
        // stance engages on them — and the headroom cell is the OWN column, where it would
        // engage as UNDER and stand the body down on exactly the ticks tickStepHop needs
        // the creep's forward press to take off with. Hand the tick back rather than
        // reinvent the run-up: the carve carries its own deadline.
        if (ascent.carve() != null) {
            recordRoof(CeilingStancePolicy.OFF_CARVE, false);
            return false;
        }
        BlockPos goal = ceilingGoal();
        if (goal == null) {
            recordRoof(CeilingStancePolicy.OFF_NONE, false);
            return false;
        }

        // This branch owns the movement keys and returns without ever reaching
        // tickCreepIntoWall, so an arc in flight stops being advanced here. Drop it —
        // cancel(), not reset(): the attempt count is keyed to the destination and must
        // outlive one interrupted arc, per HopArc.cancel's contract.
        stepHop.cancel();
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);

        BlockPos feet = mc.player.blockPosition();
        if (CeilingStancePolicy.underneath(goal.getX(), goal.getZ(), feet.getX(), feet.getZ())) {
            // Under it: stand and let the head work. Pressing on from here is precisely
            // what walks the body out from under the mass it is mining.
            walker.releaseTravelKeys();
            bodyPin.reset();
            recordRoof(CeilingStancePolicy.UNDER, false);
            return true;
        }

        float bearing = WalkSteerPolicy.bearingOf(
            goal.getX() + 0.5 - mc.player.getX(), goal.getZ() + 0.5 - mc.player.getZ());
        if (!Float.isFinite(bearing)) {
            walker.releaseTravelKeys();
            bodyPin.reset();
            recordRoof(CeilingStancePolicy.UNDER, false);
            return true;
        }
        if (!StepDownPolicy.mayAdvance(groundAhead(bearing), descent.dwelling())) {
            // The same brake the creep answers to, asked about the cell this stance is
            // actually entering. Hold rather than hand back: the creep would only press
            // along the head yaw instead, which is where this went wrong to begin with.
            walker.releaseTravelKeys();
            bodyPin.reset();
            recordRoof(CeilingStancePolicy.OFF_FOOT, false);
            return true;
        }

        WalkSteerPolicy.Steer st = WalkSteerPolicy.steer(
            SweepAimController.wrapDegrees(bearing - mc.player.getYRot()));
        mc.options.keyUp.setDown(st.forward());
        mc.options.keyDown.setDown(st.back());
        mc.options.keyLeft.setDown(st.strafe() < 0);
        mc.options.keyRight.setDown(st.strafe() > 0);
        recordRoof(CeilingStancePolicy.WALK, true);
        // Same watchdog the creep feeds, for the same reason: a body leaning on something
        // it will never get past is caught by the policy that already exists rather than
        // by a second one written here.
        if (bodyPin.advance(true, mc.player.getX(), mc.player.getZ())) onBodyPinned(bearing);
        return true;
    }

    /** One tick of the {@code roof} token: the live word, and whether the body moved on it. */
    private void recordRoof(String word, boolean drove) {
        if (!cfg.diagnostics.get()) return;
        diag.roofState = word;
        if (drove) diag.roofTicks++;
    }

    /**
     * The nearest column with overhead mass in it that the body could stand in — the
     * stance's destination.
     *
     * <p><b>Not the committed aim target</b>, deliberately. The sweep retargets roughly
     * every tick, and a travel bearing recomputed from it would chatter the WASD octants
     * tick after tick — a key trace no player produces, and the exact stutter
     * {@link SweepPassPolicy}'s endpoint latch exists to keep out of the head. The nearest
     * qualifying column changes only when a block breaks.
     *
     * <p>Tests are ordered cheapest first: the band, then the running minimum, then the
     * sector, then the world probes. The own column short-circuits the last two — the body
     * is standing in it, so it is trivially standable, and its bearing is the sub-block
     * noise {@link AimConditioningPolicy} was written about, which no sector test should be
     * asked to interpret.
     */
    private BlockPos ceilingGoal() {
        if (mc.player == null || mc.level == null || scanner.blocks.isEmpty()) return null;
        BlockPos feet = mc.player.blockPosition();
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        BlockPos best = null;
        double bestSq = Double.MAX_VALUE;
        // Census only — see recordCeilingShelf. Nothing below reads these.
        boolean census = cfg.diagnostics.get();
        java.util.Set<Long> columns = census ? new java.util.HashSet<>() : null;
        int ownBlocks = 0;
        double altSq = Double.MAX_VALUE;
        for (BlockPos p : scanner.blocks) {
            int dy = p.getY() - feet.getY();
            if (dy < CreepProbePolicy.OVERHEAD_MIN || dy > CreepProbePolicy.PROBE_ABOVE) continue;
            double cx = p.getX() + 0.5 - px;
            double cz = p.getZ() + 0.5 - pz;
            double dsq = cx * cx + cz * cz;
            BlockPos stand = new BlockPos(p.getX(), feet.getY(), p.getZ());
            boolean own = CeilingStancePolicy.underneath(
                p.getX(), p.getZ(), feet.getX(), feet.getZ());
            boolean qualifies = own || (inSweepSector(cx, cz) && standable(stand));
            if (census && qualifies) {
                columns.add((((long) p.getX()) << 32) ^ (p.getZ() & 0xffffffffL));
                if (own) ownBlocks++;
                else if (dsq < altSq) altSq = dsq;
            }
            // The ranking is unchanged and stays below the census: a nearer block already
            // held means this one cannot win, but it still counts toward the shelf.
            if (dsq >= bestSq) continue;
            if (!qualifies) continue;
            best = stand;
            bestSq = dsq;
        }
        if (census) recordCeilingShelf(columns.size(), ownBlocks, altSq);
        return best;
    }

    /**
     * The overhead shelf, as the stance sees it: how many standable columns carry mass, how
     * much of it is in the body's own column, and how far the nearest OTHER column is.
     *
     * <p><b>Instrumentation, not a fix, and deliberately so.</b> The overhead regime is the
     * one measured cost left: windows whose harvest is mostly at {@code feet+2} run 12.72 BPS
     * with {@code wall 29 %} against 16.07 at {@code wall 79 %}, replicated across two mines,
     * and neither body driver closes on it — the creep probe cannot see above
     * {@link CreepProbePolicy#OVERHEAD_MIN} by construction, and this stance drives the body
     * in 1.6 % of windows while answering {@link CeilingStancePolicy#UNDER} on 12 %.
     *
     * <p>The suspicion is that {@link #ceilingGoal} taking the NEAREST column makes the body's
     * own column win the moment a single block sits overhead, so the stance reaches its
     * terminal state without ever travelling to the shelf. That is a guess. It failed a
     * {@code dead}-held control twice — {@code under} is not worse than {@code off:aim} at
     * equal gated ticks — and reasoning from geometry without a census has already cost this
     * investigation two rounds. So measure it: {@code shelf 4c own1 alt2.8} says four columns
     * carry mass, one block of it is overhead of the body, and the nearest other column is
     * 2.8 blocks away. A large {@code alt} beside a small {@code own} is the guess confirmed;
     * {@code own} carrying most of the shelf is the guess dead.
     */
    private void recordCeilingShelf(int columns, int ownBlocks, double altSq) {
        diag.ceilingShelf(columns, ownBlocks,
            altSq == Double.MAX_VALUE ? -1.0 : Math.sqrt(altSq));
    }

    /**
     * Whether the body could occupy this cell: both body cells clear, and something
     * solid under it.
     *
     * <p>Collision, not the mine set — this asks where a body can physically stand, so a
     * passable block (short grass, a flower) is not in the way and an un-whitelisted stone
     * is, exactly as {@link #frontObstacle} reads it.
     */
    private boolean standable(BlockPos cell) {
        return !blocksTheBody(cell)
            && !blocksTheBody(cell.above())
            && blocksTheBody(cell.below());
    }

    /**
     * Whether a horizontal offset points inside the working sector — the same anti-spin
     * bound {@link #inSweepCone} holds the aim pass to, asked of the body.
     *
     * <p>Without it the stance would happily walk off to a stray block behind the miner,
     * which is the "circles a few blocks to break them" the sweep arc was introduced to
     * end. A zero-length offset has no bearing and is the own column, which the caller has
     * already accepted.
     */
    private boolean inSweepSector(double dx, double dz) {
        float bearing = WalkSteerPolicy.bearingOf(dx, dz);
        if (!Float.isFinite(bearing)) return true;
        return Math.abs(SweepAimController.wrapDegrees(bearing - sweepFaceYaw))
            <= cfg.sweepArc.get().floatValue();
    }

    /**
     * Take the step the carve just finished cutting.
     *
     * <p>Nothing new is decided here. The carve does not authorise a jump — it changes the
     * world until {@link ClimbPolicy#climbHop} says yes, asked through {@link ClimbProbe} with
     * the same four inputs the walker's obstacle branch asks. This is a second CALLER of the
     * climb model, not a second climb model, and that distinction is the whole reason the two
     * removed ascent features are not being repeated.
     *
     * <p>The take-off is correct by construction: the creep has been pressing the body into
     * the face, so the jump leaves the ground with real horizontal velocity. A jump taken from
     * a standstill goes straight up and lands where it started, which is what
     * {@code ClimbPolicy}'s javadoc warns about and what killed the layer ascent's hop.
     *
     * <p>Steering goes through {@link WalkSteerPolicy} rather than pressing plain W: the head
     * is mining and can point up to 180 degrees away from the step, so a head-relative key
     * would carry the body past the step instead of onto it.
     *
     * <p>The arc is advanced BEFORE the carve is re-read, and that order is load-bearing.
     * {@code step} names a cell on the OLD layer, and {@link AscentStepPolicy#stillAhead}'s
     * {@code dy == 0} requirement — checked in {@code AscentGovernor#compute}'s
     * {@code step != null} branch — drops the carve the moment the hop's floored feet Y
     * leaves that layer, which a jump crosses on the way UP, well before touchdown, not just
     * on landing. So {@code ascent.carve()} reads null for essentially the whole flight, not
     * just the tick it lands. Reading the carve first would discard {@link #stepHop}'s
     * bookkeeping — its ticks remaining, its attempt count — one tick after take-off on
     * almost every real hop, which is exactly the "starts jumping and hangs" failure this
     * whole model exists to prevent. Asking the arc first means a flight already in progress
     * is never re-decided by a carve that vanished for a reason that has nothing to do with
     * whether the jump is still good. {@link Walker#moveToward} is the sibling this mirrors
     * and it asks the same way, for the same reason.
     *
     * <p>This method is the only MINING driver that ever presses {@code jumpKey}, which makes
     * it the only thing that can put it back down. The ordinary creep body below writes
     * forward/back/left/right/sprint but never jump, and {@link #releaseCreepForward} used to
     * omit it too — so a hop that reaches {@code IDLE}, {@code LANDED} or {@code FAILED} on a
     * tick where {@code onGround} happened to read true one tick earlier left the key latched
     * for the rest of the mining episode: vanilla re-jumps on every ground contact while it is
     * held, and the miner bunny-hops at a fraction of the mining rate. Every non-FLYING phase
     * therefore explicitly releases it below, unconditionally, before anything else runs.
     *
     * @return true when the arc owns this tick's movement keys
     */
    private boolean tickStepHop() {
        if (mc.player == null || mc.level == null || mc.options == null) return false;
        if (!cfg.allowJump.get()) return false;

        BlockPos feet = mc.player.blockPosition();

        HopArc.Phase phase = stepHop.advance(mc.player.onGround(), feet.getY());
        if (phase == HopArc.Phase.FLYING) {
            driveHopKeys();
            return true;
        }
        // The arc is not flying: it is the only MINING driver that ever presses jumpKey, so
        // it is also the only thing that can release it. Unconditional and first, before the
        // LANDED count or anything below gets a chance to return early and skip it.
        mc.options.keyJump.setDown(false);
        // The one place that still has the take-off floor once the carve is gone — see
        // AscentGovernor's own javadoc for why counting this there went dead.
        if (phase == HopArc.Phase.LANDED) diag.ascClimbs++;

        AscentGovernor.Carve carve = ascent.carve();
        if (carve == null) return false;
        // A ladder is ridden, not jumped onto. The cell is not standable — that is what makes
        // it a ladder — so a hop at it can only fail, and failing burns MAX_HOP_ATTEMPTS and
        // ends the commitment. tickLadderClimb below presses into it instead.
        if (carve.ladder()) return false;
        if (!carve.step().equals(stepHopStep)) {
            // A different step is a different climb: nothing about the arcs spent at the
            // previous one applies here. Deliberately NOT reset when carve merely reads null
            // (see the javadoc above) — a written-off attempt count must survive the governor
            // re-committing to the SAME column after dropping it mid-flight, or
            // MAX_HOP_ATTEMPTS bounds nothing.
            stepHop.reset();
            stepHopStep = carve.step();
        }
        if (carve.remaining() > 0) return false;

        // Out of attempts at this step: the climb is over, and the governor is the only thing
        // that can end the commitment. It cannot see this for itself — the carve is complete
        // and correct, the world says yes, and it is the BODY that could not make it — so
        // without this the carve would hold its whole 60-tick deadline at `remaining 0`, with
        // the step protected, the body pressed into a block that will not break, and the
        // body-pin watchdog held reset through three seconds of exactly the "pushing forward,
        // going nowhere" it exists to catch. Asked before the probe because it is a fact about
        // us, not about the world ahead.
        if (!ClimbPolicy.hopAllowed(stepHop.attempts())) {
            ascent.hopWrittenOff();
            return false;
        }

        // A hop over a break that is already paid for is the one take-off worth waiting out.
        // Off the ground vanilla divides the destroy progress by five, and the arc moves the
        // eye a block and a quarter in twelve ticks, which walks the crosshair off the target
        // and zeroes what it had — the same loss GrindHoldPolicy steadies the head against,
        // arriving by way of the body instead.
        //
        // Measured 2026-08-17, after the airborne mine-gate fix stopped the miner leaving
        // MINING mid-flight: hop windows still carry 0.90 abandoned breaks each against 0.495
        // over the session, and 28% of their ticks are airborne. Deferring costs nothing — the
        // block is down within its own break time and the carve holds a 60-tick deadline —
        // and it is a DEFERRAL, not a refusal: attempts and the carve are untouched, so the
        // climb happens on the next tick that is not mid-break.
        if (vanillaProgressOn(targetBlock) > 0f) return false;

        ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.level, feet, travelTo(feet, carve.step()));
        if (!ClimbPolicy.climbHop(ahead.rise(), ahead.landingClear(), ahead.headroomClear(),
                mc.player.onGround(), stepHop.attempts())) {
            return false;
        }
        stepHop.takeOff(feet.getY());
        // Latched HERE, not read live in driveHopKeys: stillAhead guarantees carve.step() is
        // exactly 1 away from feet at this exact moment, so the bearing can never be
        // degenerate at take-off. It would degenerate later, once the body flies directly
        // over the step's own column — see stepHopBearing's javadoc.
        stepHopBearing = WalkSteerPolicy.bearingOf(carve.step().getX() - feet.getX(),
            carve.step().getZ() - feet.getZ());
        diag.hopTaken();
        driveHopKeys();
        return true;
    }

    /** Hold the body along the arc's latched bearing for the whole arc, jumping only from
     *  the ground. Sneak is released: it scales the movement input by 0.3 in the AIR too, so
     *  a sneaked hop has no carry.
     *
     *  <p>Steers from {@link #stepHopBearing} rather than recomputing the offset to the step
     *  from the live feet every tick: once the body is airborne directly over the step's own
     *  column — the normal second half of a SUCCESSFUL arc — that live offset degenerates to
     *  (0, 0), {@link WalkSteerPolicy#bearingOf} returns NaN, and the travel keys release for
     *  the rest of the flight. That is exactly the failure {@code ClimbPolicy}'s own javadoc
     *  warns about ("without forward air-control ... lands exactly where it started") and the
     *  reason {@link ClimbPolicy#HOP_TICKS} exists at all. */
    private void driveHopKeys() {
        WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(
            SweepAimController.wrapDegrees(stepHopBearing - mc.player.getYRot()));
        mc.options.keyUp.setDown(s.forward());
        mc.options.keyDown.setDown(s.back());
        mc.options.keyLeft.setDown(s.strafe() < 0);
        mc.options.keyRight.setDown(s.strafe() > 0);
        mc.options.keySprint.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keyJump.setDown(mc.player.onGround());
    }

    /** The horizontal direction from the feet to an adjacent cell. */
    private static Direction travelTo(BlockPos feet, BlockPos step) {
        int dx = step.getX() - feet.getX();
        if (dx > 0) return Direction.EAST;
        if (dx < 0) return Direction.WEST;
        return step.getZ() - feet.getZ() > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    /**
     * Hold forward into the wall while sweeping so the freshly mined face keeps
     * feeding blocks — the missing half of manual mining (hold LMB <em>and</em>
     * walk forward). Collision pins the body at the face; the instant the front
     * block breaks the body slides in one block and the next block sits at ideal
     * reach, so mining never runs dry and never has to hand off to WALKING.
     * Pushes only when a solid, wanted block is directly ahead at body height
     * (so it never walks off a ledge or trundles around a dig-down pit), sprint
     * off (a controlled creep, not a charge), and stands down entirely while
     * {@code pause-mining-while-moving} is set — that setting forbids breaking
     * while walking, which the creep would violate.
     */
    /**
     * Ride the ladder the ascent committed to.
     *
     * <p>The whole climb: steer at the rungs and let vanilla do the lifting. There is no hop
     * and nothing to break — {@code BreakBlocker.STEP} is already protecting the ladder itself,
     * which is the one way this route can be destroyed by our own hand.
     *
     * <p>A STEER rather than a raw W for the reason the creep states: W is head-relative and
     * the head is sweeping, so a bare press walks the body along whatever the sweep happens to
     * be pointing at. The bearing here is the ladder, not the face.
     *
     * @return whether this tick was spent climbing
     */
    private boolean tickLadderClimb() {
        AscentGovernor.Carve carve = ascent.carve();
        if (carve == null || !carve.ladder()) return false;
        if (mc.player == null || mc.options == null) return false;

        BlockPos lad = carve.step();
        double dx = lad.getX() + 0.5 - mc.player.getX();
        double dz = lad.getZ() + 0.5 - mc.player.getZ();
        float bearing = (float) Math.toDegrees(Math.atan2(-dx, dz));
        WalkSteerPolicy.Steer out = WalkSteerPolicy.steer(
            SweepAimController.wrapDegrees(bearing - mc.player.getYRot()));
        mc.options.keyUp.setDown(out.forward());
        mc.options.keyDown.setDown(out.back());
        mc.options.keyLeft.setDown(out.strafe() < 0);
        mc.options.keyRight.setDown(out.strafe() > 0);
        mc.options.keySprint.setDown(false);
        // Belt and braces, and free. 26.2 LivingEntity.handleOnClimbable sets y to 0.2 under
        // `(horizontalCollision || jumping) && onClimbable` — an OR, verified in bytecode at
        // offsets 39-73 — so holding jump lifts the body whether or not the octant-quantised
        // steer happens to land it against the rungs this tick. It costs nothing while hanging:
        // aiStep reaches jumpFromGround only under `if (onGround())` (offset 435), so no jump is
        // consumed and no jump delay arms. Pressed ONLY once actually on the climbable — on the
        // approach the body IS grounded, and holding it there would be a bunny hop.
        mc.options.keyJump.setDown(mc.player.onClimbable());
        if (cfg.diagnostics.get()) diag.ascLadderTicks++;
        return true;
    }

    private void tickCreepIntoWall(boolean breakPaused) {
        if (mc.options == null) return;
        // The arc owns the movement keys while it is in flight. This suspends nothing: the
        // creep runs LAST in the mining tick, so the head and the attack key are already
        // driven by the time we get here.
        if (tickStepHop()) return;

        // A committed ladder route owns the keys: press INTO the rungs and vanilla lifts the
        // body at +0.2 a tick for as long as something is pressing. Ahead of the slide arrest
        // below because the two want opposite bearings — the arrest steers at the working face
        // to stop a sink whatever is behind it, this steers at the ladder the ascent chose, and
        // a climb that steers at the face would ride off the column it committed to.
        if (tickLadderClimb()) return;

        // A ladder does not hold the body. Vanilla clamps vertical motion to -0.15/tick while
        // onClimbable and applies it whenever nothing presses in, so a creep that stands down
        // over a shaft — which is exactly what it does, since it presses only when a wanted
        // block is ahead at body height — hands the body a three-block-a-second sink. Measured
        // 2026-08-19: six windows, ~17 blocks, BPS 1.0-2.0 against 12.3 either side, ending ten
        // blocks below a five-block band, which is the strand's own entry condition.
        //
        // Forward resolves it either way: facing the ladder the body climbs at +0.2, facing
        // away it steps off. Both stop the sink, so no bearing decision is needed here.
        // Ahead of the wall logic because a slide is not a mining stance and must not wait on
        // one; after the arc, which owns the keys while it flies. See LadderSlidePolicy.
        if (mc.player != null && LadderSlidePolicy.arrest(mc.player.onClimbable(),
                mc.player.onGround(), mc.player.getDeltaMovement().y)) {
            // A STEER, not a raw W, for the reason the creep below states and this was the
            // module's only exception to: W is head-relative and the head is sweeping, so a
            // bare press walks the body along whatever the sweep happens to be pointing at.
            // The bearing is the working face, the same one the creep uses.
            WalkSteerPolicy.Steer out = WalkSteerPolicy.steer(
                SweepAimController.wrapDegrees(creepBearing() - mc.player.getYRot()));
            mc.options.keyUp.setDown(out.forward());
            mc.options.keyDown.setDown(out.back());
            mc.options.keyLeft.setDown(out.strafe() < 0);
            mc.options.keyRight.setDown(out.strafe() > 0);
            mc.options.keySprint.setDown(false);
            if (cfg.diagnostics.get()) diag.ladderArrestTicks++;
            return;
        }

        // One heading for the whole tick: whether there is a wall that way, whether there
        // is floor that way, which way to travel, and what is in the way when the push
        // stops paying all have to be the same question or the pin latches a block off to
        // the side of where the body is actually going.
        float bearing = creepBearing();
        boolean wall = cfg.creepIntoWall.get()
            && !breakPaused
            && !cfg.pauseMiningWhileMoving.get()
            && wallInFront(bearing);
        // ...and the BACKSTOP for a drop the miner did not dig itself. wallInFront only asks
        // whether there is mass ahead; it never looked at what is under the cell the body is
        // walking into, so the body stepped off one-block ledges a layer per advance with
        // `c100% dw100%` in the same diag window. The pace itself now lives on the floor
        // (StepDownPolicy#mayMineFooting) precisely so this rarely fires: holding the body
        // paces the descent perfectly and costs a third of the throughput doing it, because
        // the creep is what keeps a face feeding the sweep. `ledge` counts what got through.
        boolean creep = wall && StepDownPolicy.mayAdvance(
            groundAhead(bearing), descent.dwelling());
        if (wall && !creep && cfg.diagnostics.get()) diag.ledgeHolds++;
        // Own all four travel keys, always. tickDigDownStance is the only other MINING
        // path that presses them and it returns without clearing them, so on the tick the
        // sweep moves off the block underfoot they would leak into an ordinary mining
        // tick: the body crabs sideways off the face it is eating into,
        // isPlayerMoving() stays true so pause-mining-while-moving holds the attack key
        // up, and the motion stall watchdog — which keys off the eye actually standing
        // still — never trips to rescue it.
        //
        // And the press is a STEER, not a W. W is head-relative, and the head is sweeping
        // the sector; quantising the bearing onto the WASD octants is what makes the body
        // eat straight into the face while the head goes on metering it. `creep` implies a
        // non-null player, since wallInFront answers false without one.
        if (creep) {
            WalkSteerPolicy.Steer steer = WalkSteerPolicy.steer(
                SweepAimController.wrapDegrees(bearing - mc.player.getYRot()));
            mc.options.keyUp.setDown(steer.forward());
            mc.options.keyDown.setDown(steer.back());
            mc.options.keyLeft.setDown(steer.strafe() < 0);
            mc.options.keyRight.setDown(steer.strafe() > 0);
            mc.options.keySprint.setDown(false);
            if (cfg.diagnostics.get()) diag.fwdTicks++;
        } else {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
        }
        // ...and watch whether the push is achieving anything — unless a carve is committed,
        // in which case the body is pressed into a block that is deliberately NOT being
        // broken, so the pin fires by construction and would latch the very step the climb
        // needs. Safe to suspend only because the carve carries its own deadline
        // (AscentGovernor.CARVE_COMMIT_TICKS), after which the pin resumes with nothing
        // changed.
        //
        // The aim commit is the same shape of exemption for the opposite reason: the body
        // is pressed into a block that IS being broken, and one that takes longer than the
        // PIN_WINDOW_TICKS this detector measures in — a diamond block under a stone
        // pickaxe is ~36 ticks against a 30-tick window. The pin would then fire six ticks
        // short of the break and latch whatever frontObstacle() names, which is not
        // necessarily the block mid-break; switching the aim there throws vanilla's
        // destroyProgress away and the same thing happens again on the next attempt. The
        // detector's own premise — "the sweep goes right on mining the mass beside it" —
        // is false while the commit holds, because the commit is what stops it doing that.
        // The backstop is the module's stuck-watch, the one wedge test that is sized in
        // the block's OWN break time rather than in a constant.
        if (ascent.ascendNow() || committedBreakThisTick) {
            bodyPin.reset();
        } else if (mc.player != null
                && bodyPin.advance(creep, mc.player.getX(), mc.player.getZ())) {
            onBodyPinned(bearing);
        }
    }

    /**
     * The creep has held the body forward for {@link #PIN_WINDOW_TICKS} ticks and it
     * has not gone anywhere. Something is in the way that the sweep is not dealing
     * with — deal with it here.
     *
     * <p>Two outcomes, decided by what is actually in the way:
     * <ul>
     *   <li><b>A block we want.</b> Latch it as the aim ({@link #pinTargetId}) and
     *       drop the sweep's own latches so the next tick re-picks with the pinned
     *       block in front of it. This is the common case and the cheap one — the
     *       block breaks, the body slides in, mining never left MINING. If it turns
     *       out not to break, the module's stuck-watch excludes it on its own break
     *       budget and {@link #onBlockExcluded()} releases the latch.</li>
     *   <li><b>Anything else</b> — an un-whitelisted or unbreakable surface, a body
     *       caught on a corner, or a block we already latched and still did not get
     *       past. Stop leaning on it and take the proven wedge escape: release the
     *       creep, bar MINING for a beat so the escape actually gets ticks, and walk.</li>
     * </ul>
     */
    private void onBodyPinned(float bearingDeg) {
        BlockPos obstacle = frontObstacle(bearingDeg);
        if (cfg.diagnostics.get()) {
            diag.pinFires++;
            if (obstacle != null && mc.level != null && mc.player != null) {
                BlockPos feet = mc.player.blockPosition();
                diag.pinBlockId = BuiltInRegistries.BLOCK
                    .getKey(mc.level.getBlockState(obstacle).getBlock()).toString();
                diag.pinDx = obstacle.getX() - feet.getX();
                diag.pinDy = obstacle.getY() - feet.getY();
                diag.pinDz = obstacle.getZ() - feet.getZ();
            }
        }

        // Wanted, and not the block we already tried to drill our way through: aim at it.
        if (obstacle != null && scanner.blockSet.contains(obstacle)
                && obstacle.asLong() != pinTriedId) {
            pinTriedId = obstacle.asLong();
            pinTargetId = obstacle.asLong();
            // Drop the sweep's held endpoint/pace and the front-drill latch, so the
            // next tick's pick is made fresh with the pinned block available rather
            // than gliding out the rest of a pass that is walking us into a wall.
            sweepEndpointId = Long.MIN_VALUE;
            sweepChain = EMPTY_CHAIN;
            sweepStepSpeedId = Long.MIN_VALUE;
            frontDrillId = Long.MIN_VALUE;
            return;
        }

        // Walking away is the escape, so the memory goes with it: whatever we meet
        // after the walk is a fresh obstacle and deserves its own drill attempt.
        pinTargetId = Long.MIN_VALUE;
        pinTriedId = Long.MIN_VALUE;
        releaseCreepForward();
        if (obstacle != null) selector.excludeWalkCluster(obstacle);
        if (mc.player != null) {
            wedgeEscape.arm(WEDGE_ESCAPE_TICKS, mc.player.getX(), mc.player.getZ());
        }
        targetBlock = null;
        setState(MinerState.WALKING);
        tickWalking();
    }

    /**
     * The first solid cell the body is pressed against: stepping out along the body
     * yaw, feet level before head level, nearest ring first.
     *
     * <p>Collision, not the mine set, is what decides — this is asking "what is
     * stopping the body", so a passable block (short grass, a flower) is not it,
     * and an un-whitelisted stone is, even though the sweep will never look at it.
     * The player's own column is skipped: standing inside a plant's cell would
     * otherwise report the block the body is already in.
     */
    private BlockPos frontObstacle(float bearingDeg) {
        if (mc.player == null || mc.level == null) return null;
        double yawRad = Math.toRadians(bearingDeg);
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        BlockPos own = mc.player.blockPosition();
        int feetY = own.getY();
        // 0.6 -> 1.4: the body half-width is 0.3, so the face it is flush against sits
        // just past 0.6; 1.4 still lands in the neighbouring cell from mid-cell.
        for (double d = 0.6; d <= 1.45; d += 0.4) {
            for (int dy = 0; dy <= 1; dy++) {
                BlockPos p = BlockPos.containing(px + fx * d, feetY + dy, pz + fz * d);
                if (p.getX() == own.getX() && p.getZ() == own.getZ()) continue;
                var state = mc.level.getBlockState(p);
                if (state.isAir()) continue;
                if (state.getCollisionShape(mc.level, p).isEmpty()) continue;
                return p;
            }
        }
        return null;
    }

    /** Release the creep keys — called on every MINING path that is not actively
     *  eating into a wall, so a forward press never leaks into IDLE or a stalled
     *  sweep. (WALKING re-drives forward itself via moveToward.) */
    private void releaseCreepForward() {
        // Not pushing any more, so the pin window means nothing: start it again from
        // the next push. (Every early exit from the sweep tick comes through here,
        // which is why the pin does not need a release path of its own.)
        bodyPin.reset();
        // ...and neither does the arc, now. This method drops forwardKey, and an arc that
        // loses forward air-control mid-flight goes straight up and lands exactly where it
        // started — the failure ClimbPolicy#HOP_TICKS exists to prevent. Two MINING paths
        // reach here while STAYING in MINING (tickMining's candidates-empty grace and the
        // turn-refusal park), so tickStepHop is not reached to advance the arc and would
        // otherwise pick a stale one back up ticks later along a bearing latched elsewhere.
        // cancel(), not reset(): the attempt count is keyed to the destination and must
        // outlive one interrupted arc, per HopArc.cancel's contract.
        stepHop.cancel();
        if (mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keySprint.setDown(false);
        // ...and the stance keys with it, for the same reason as tickCreepIntoWall.
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        // ...and jump: tickStepHop is the only MINING driver that ever presses it, and this
        // is one of the "every early exit" paths the class comment above claims covers it.
        mc.options.keyJump.setDown(false);
    }

    /**
     * True when a solid, wanted (in {@link #blocksToMineSet}) block sits ahead of the
     * body inside the worked band — i.e. we are facing a face to close on and eat
     * into, as opposed to facing open air or aiming down at the floor. Probing the
     * mine set (not raw collision) ties the creep to blocks we actually intend to
     * break: on a dig-down the blocks ahead are air, so this returns false and the
     * creep never trundles around the pit rim (and the dig-down stance returns before
     * the creep is reached at all).
     *
     * <p>The band is the body's own 1x2 slot. It probed {@code feet+2} and {@code feet+3}
     * too between 2026-08-05 and 2026-08-06; that half moved to
     * {@link CeilingStancePolicy}, which walks the body UNDER overhead mass rather than
     * toward it and so cannot stop short of it. See {@link CreepProbePolicy}.
     */
    /**
     * Whether the creep may count wanted mass in this cell — the mine set AND the height
     * rule, in one place. @see CreepProbePolicy#counts
     */
    private boolean creepSees(BlockPos cell, double feetY) {
        return scanner.blockSet.contains(cell)
            && CreepProbePolicy.counts(cell.getY() - Mth.floor(feetY));
    }

    private boolean wallInFront(float bearingDeg) {
        if (mc.player == null || scanner.blockSet.isEmpty()) return false;
        double yawRad = Math.toRadians(bearingDeg);
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        double feetY = mc.player.getY();
        double eyeY = mc.player.getEyePosition().y;
        // Probe the whole horizontal corridor out to mining range, not just the
        // 1-block skin: the bot mines from a stand-off (range ~4.5), so a wall it
        // is actively mining is typically 2-3 blocks ahead. Pressing forward then
        // both CLOSES that gap and keeps eating in — the human mines pressed right
        // against the face, we replicate by creeping up to it. A wanted block at
        // body height ahead means solid mass (not a hole), so forward is safe.
        double maxD = Math.min(cfg.range.get(), 4.0);
        for (double d = 0.5; d <= maxD; d += 0.5) {
            double ax = px + fx * d;
            double az = pz + fz * d;
            BlockPos feetCell = BlockPos.containing(ax, feetY, az);
            BlockPos eyeCell = BlockPos.containing(ax, eyeY, az);
            // Which HEIGHTS may count is CreepProbePolicy's to answer, not this loop's. That
            // class exists because the two drifted once already — the probe read the body
            // slot only while the mass hung at feet+2, and `fwd` was 0 % for a whole session
            // — and a hardcoded pair of cells here lets them drift again in silence. The
            // cells themselves are unchanged: counts() admits exactly dy 0 and dy +1 today.
            if (creepSees(feetCell, feetY) || creepSees(eyeCell, feetY)) return true;
            // Stop at the first cell the body cannot pass and we will never break.
            // The probe reads the mine set straight THROUGH solid matter, so without
            // this a perfectly good block three cells away — behind a bedrock rim, an
            // un-whitelisted stone, a wall outside the current layer — was reason
            // enough to hold W into the surface in front of it for the rest of the
            // session. A wanted block found first still wins: the cells between the
            // body and a face it is mining from a stand-off are air.
            if (blocksTheBody(feetCell) || blocksTheBody(eyeCell)) return false;
        }
        return false;
    }

    /**
     * Whether the cell the body is about to walk into has solid footing under it.
     *
     * <p>Two conditions, and the second one is what keeps this from costing throughput.
     * The cell has to be one the body can actually ENTER — if solid mass is standing in
     * it, the body is not going anywhere and the creep is doing its real job, pressing
     * into the face, so there is no step down to refuse and this answers yes. Only when
     * the way is open does the floor under it matter.
     *
     * <p><b>The bearing is a parameter and not the live yaw.</b> The creep passes the yaw,
     * because the creep pushes the body along the live head and that is the cell it walks
     * into — the same reading {@link #wallInFront} makes. {@link #tickCeilingStance}
     * travels on a bearing of its own, which is the whole point of it (the head is looking
     * straight up), so reading the yaw here would have tested the footing of a cell the
     * body was never going to enter.
     *
     * @param bearingDeg Minecraft yaw of the direction the body is travelling
     */
    private boolean groundAhead(float bearingDeg) {
        if (mc.player == null || mc.level == null) return true;
        double rad = Math.toRadians(bearingDeg);
        double ax = mc.player.getX() - Math.sin(rad) * StepDownPolicy.PROBE_AHEAD;
        double az = mc.player.getZ() + Math.cos(rad) * StepDownPolicy.PROBE_AHEAD;
        BlockPos cell = BlockPos.containing(ax, mc.player.getY(), az);
        if (blocksTheBody(cell)) return true;               // not going in there anyway
        return blocksTheBody(cell.below());
    }

    /** A cell that stops the body and is not in the mine set — i.e. one leaning on
     *  it can never clear. Passable blocks (plants) do not stop the body. */
    private boolean blocksTheBody(BlockPos pos) {
        if (mc.level == null) return false;
        var state = mc.level.getBlockState(pos);
        if (state.isAir()) return false;
        return !state.getCollisionShape(mc.level, pos).isEmpty();
    }

    /** Squared eye-to-block-center distance of a sweep candidate — the "how far in
     *  front" metric front-drill ranks by (nearest first). */
    private double distSqOf(SweepAimController.Candidate c) {
        return mc.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(BlockPos.of(c.id())));
    }

    /**
     * Whether this tick is being spent breaking the block the aim commit is holding —
     * the crosshair is on it, so the swing is landing and the block is coming down,
     * however many ticks that takes.
     *
     * <p>Exists for both stall watchdogs, which measure wedges in ticks and in body
     * movement and cannot otherwise tell "held on a block that takes thirty ticks" from
     * "held on nothing" / "pressed against something that will not give".
     */
    private boolean breakingCommittedAim() {
        if (aimCommitId == Long.MIN_VALUE) return false;
        BlockPos cross = scanner.getCrosshairBlock();
        return cross != null && cross.asLong() == aimCommitId && scanner.wantedAt(cross);
    }

    /**
     * How close the crosshair must come to this endpoint before the pass counts as
     * spent. {@link #SWEEP_ENDPOINT_REACHED_DEG} for a full cube — the tuned value —
     * and the block's own scaled half-width for anything smaller. See
     * {@link SubCubeAimPolicy}, including the tombstone on why tightening this for full
     * cubes at long range makes the far band worse rather than better.
     */
    private float arrivalDegFor(SweepAimController.Candidate c) {
        return SubCubeAimPolicy.arrivalDeg(SWEEP_ENDPOINT_REACHED_DEG,
            scanner.aimHalfExtent(BlockPos.of(c.id())), Math.sqrt(distSqOf(c)));
    }

    /**
     * The far end of the run of blocks that leads away from the crosshair along the
     * committed vector, or {@code null} when there is no such run.
     *
     * <p>The chain starts at the candidate the crosshair is already nearest to, not at the
     * far end of a row: a pass has to carry ON from where the head is, or it flies to the
     * end of the row and sweeps back over ground it just cleared, which is the behaviour
     * the vector exists to end.
     *
     * <p>A chain longer than one pass is not a reason to whip across the face. The
     * endpoint is the furthest link still inside {@link #SWEEP_MAX_STROKE_DEG}; the rest
     * of the run is picked up by the next pass, travelling the same way.
     *
     * <p><b>The chain path does not consult the turn-worth veto</b>, which only
     * {@link SweepPassPolicy#pick} applies. That is sound rather than an oversight: a chain
     * needs two blocks adjacent along the vector within {@code chain-distance} to exist at
     * all, so by construction it only ever proposes a short turn onto a dense face — which
     * is the case the veto passes anyway, and which its own dense-slow-face exemption
     * already says must not be walked away from. A face too thin to be worth turning for
     * produces no chain, and the veto gets the decision back with it.
     *
     * <p>Returns null — and leaves {@link #sweepChain} empty — when there is no run to
     * fly, which hands the endpoint back to {@link SweepPassPolicy#pick} unchanged. That
     * fallback is deliberate: the pass metric is tuned on measurements, and a vector is a
     * better answer only when a vector exists.
     */
    private SweepAimController.Candidate chainEndpoint(List<SweepAimController.Candidate> pool,
                                                       SweepChainPolicy.Step step, int feetY) {
        sweepChain = EMPTY_CHAIN;
        int n = pool.size();
        if (cfg.diagnostics.get()) diag.chainCalls++;
        if (n < 2) {
            if (cfg.diagnostics.get()) diag.chainNoPool++;
            return null;
        }

        // The chain carries the vertical ordering the pass metric expresses as a weight,
        // and it has to carry it HERE, in the origin: the run itself is horizontal, so
        // whichever level it starts on is the level it clears. Starting on the walkable
        // 1x2 slot whenever one is in the pool is passage-first — open a corridor across
        // the face before touching the blocks above head — and losing it is how a miner
        // shaves a wall while walling itself in.
        int[] xs = new int[n], ys = new int[n], zs = new int[n];
        int origin = -1, originAnywhere = 0;
        float nearestBody = Float.MAX_VALUE, nearestAny = Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            SweepAimController.Candidate c = pool.get(i);
            BlockPos at = BlockPos.of(c.id());
            xs[i] = at.getX();
            ys[i] = at.getY();
            zs[i] = at.getZ();
            float ang = AimConditioningPolicy.screenAngle(
                head.serverYaw, head.serverPitch, c.yaw(), c.pitch());
            if (ang < nearestAny) {
                nearestAny = ang;
                originAnywhere = i;
            }
            if (isBodyLevel(c.id(), feetY) && ang < nearestBody) {
                nearestBody = ang;
                origin = i;
            }
        }
        if (origin < 0) origin = originAnywhere;

        int[] chain = SweepChainPolicy.chain(xs, ys, zs, origin, step, cfg.chainDistance.get());
        if (chain.length < 2) {
            if (cfg.diagnostics.get()) diag.chainNoRun++;
            return null;
        }

        int end = -1;
        for (int i = chain.length - 1; i >= 1; i--) {
            SweepAimController.Candidate c = pool.get(chain[i]);
            if (AimConditioningPolicy.screenAngle(head.serverYaw, head.serverPitch,
                    c.yaw(), c.pitch()) <= cfg.chainMaxStroke.get()) {
                end = i;
                break;
            }
        }
        if (end < 1) {
            if (cfg.diagnostics.get()) diag.chainNoStroke++;
            return null;
        }

        sweepChain = new long[end + 1];
        sweepPathYaw = new float[end + 1];
        sweepPathPitch = new float[end + 1];
        for (int i = 0; i <= end; i++) {
            SweepAimController.Candidate c = pool.get(chain[i]);
            sweepChain[i] = c.id();
            sweepPathYaw[i] = c.yaw();
            sweepPathPitch[i] = c.pitch();
        }
        return pool.get(chain[end]);
    }

    /**
     * Lay a block-by-block route to a pick the vector chain did not produce.
     *
     * <p>The measurement that asked for this: over 870 seconds and 12336 MINING ticks,
     * <b>53% of mining ticks broke nothing</b>, and the crosshair spent 2191 of them resting
     * on AIR with 2042 more on geometry it may never break — 65% of the barren ticks between
     * them. A chain averages 2.2 links and a third of picks are this fallback, so the head
     * keeps finishing a short run and then flying one long free leg to a distant pick over
     * whatever lies between, which is mostly nothing.
     *
     * <p>{@link SweepChainPolicy#chainTo} turns that leg into stepping stones, and vanilla
     * breaks whatever the crosshair comes to rest on. Where the pool offers no stones the
     * route comes back short and the head flies the leg exactly as it did before — this can
     * only add breaks, never remove them.
     *
     * <p>Writes the same three arrays {@link #chainEndpoint} does, so the head picks it up by
     * the path it already reads. The aim itself is NOT changed: the pass chose it, and the
     * measurements that pick was tuned on stand.
     */
    private void routeToPass(List<SweepAimController.Candidate> pool,
                             SweepAimController.Candidate aim, int feetY) {
        int n = pool.size();
        if (n < 2 || aim == null) return;

        int[] xs = new int[n], ys = new int[n], zs = new int[n];
        int origin = 0, target = -1;
        float nearest = Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            SweepAimController.Candidate c = pool.get(i);
            BlockPos at = BlockPos.of(c.id());
            xs[i] = at.getX();
            ys[i] = at.getY();
            zs[i] = at.getZ();
            if (c.id() == aim.id()) target = i;
            // The origin is where the crosshair IS, by the same screen-angle measure
            // chainEndpoint uses — the route has to start under the head or its first hop
            // is itself a blind leg.
            float ang = AimConditioningPolicy.screenAngle(
                head.serverYaw, head.serverPitch, c.yaw(), c.pitch());
            if (ang < nearest) {
                nearest = ang;
                origin = i;
            }
        }
        if (target < 0 || target == origin) return;

        int[] route = SweepChainPolicy.chainTo(xs, ys, zs, origin, target, cfg.chainDistance.get());
        // A route of one is the direct flight by another name; leaving the arrays empty lets
        // the single-target glide carry it, which is the pre-existing behaviour.
        if (route.length < 2) return;

        sweepChain = new long[route.length];
        sweepPathYaw = new float[route.length];
        sweepPathPitch = new float[route.length];
        for (int i = 0; i < route.length; i++) {
            SweepAimController.Candidate c = pool.get(route[i]);
            sweepChain[i] = c.id();
            sweepPathYaw[i] = c.yaw();
            sweepPathPitch[i] = c.pitch();
        }
        if (cfg.diagnostics.get()) {
            diag.routeFires++;
            diag.routeLinks += route.length;
        }
    }

    /**
     * A pass ended by turning around, which means the committed side is spent. Let the
     * working sector follow the mass that is left, by a bounded step.
     *
     * <p>Over the WHOLE candidate list, not the cone-filtered pool: the point is to see
     * the face the cone is currently hiding. The bound is what keeps that from becoming
     * the spin the frozen heading was introduced to prevent. See SweepFacePolicy.
     */
    private void driftSweepFace(List<SweepAimController.Candidate> candidates) {
        if (candidates.isEmpty()) return;
        float[] yaws = new float[candidates.size()];
        for (int i = 0; i < yaws.length; i++) yaws[i] = candidates.get(i).yaw();
        float before = sweepFaceYaw;
        sweepFaceYaw = SweepFacePolicy.drift(sweepFaceYaw,
            SweepFacePolicy.centroidYaw(yaws, sweepFaceYaw), SWEEP_FACE_DRIFT_DEG);
        if (cfg.diagnostics.get()) {
            diag.faceDrifts++;
            diag.faceDriftDeg += Math.abs(sweepFaceYaw - before);
        }
    }

    /**
     * The heading the BODY travels while mining — the face being eaten, not the head.
     *
     * <p>The head sweeps the whole {@code sweep-arc} sector; the body has no business
     * following it there. A raw forward press is head-relative, so it made the body crab
     * sideways across the face at whatever angle the glide happened to be at, and every
     * probe that asked "what is ahead" answered about that same wandering ray.
     * {@code WalkSteerPolicy} has decoupled travel from aim everywhere else — walking, the
     * dig-down stance, the step hop, the carve, the pathfinder — and this is the last place
     * that still asked the head.
     *
     * <p>Falls back to the live head outside Sweep: {@code sweepFaceYaw} is seeded only by
     * the sweep, so Hold keeps exactly the behaviour it had.
     */
    private float creepBearing() {
        if (sweepFaceValid) return sweepFaceYaw;
        return mc.player == null ? 0f : mc.player.getYRot();
    }

    /** Candidate lies inside the frozen forward sweep sector (see sweep-arc). */
    private boolean inSweepCone(SweepAimController.Candidate c) {
        return Math.abs(SweepAimController.wrapDegrees(c.yaw() - sweepFaceYaw))
            <= cfg.sweepArc.get().floatValue();
    }

    /** Candidate sits in the walkable 1x2 body slot (feet or feet+1), keyed by the
     *  packed block position — the form the pass policy asks in. */
    private static boolean isBodyLevel(long id, int feetY) {
        int by = BlockPos.of(id).getY();
        return by == feetY || by == feetY + 1;
    }

    // =========================================================================
    // State: WALKING
    // =========================================================================

    private void tickWalking() {
        if (mc.player == null || mc.level == null) return;

        BlockPos walkTarget = selector.findWalkTarget();
        if (walkTarget == null) {
            // Walk targets exhausted - mine whatever is still workable here.
            if (mayEnterMining()) {
                diag.walkBranch(WalkBranch.TO_MINING);
                setState(MinerState.MINING);
                tickMining();
            } else {
                diag.walkBranch(WalkBranch.NO_TARGET);
                setState(MinerState.IDLE);
            }
            return;
        }

        // Set nextTarget for render
        nextTarget = walkTarget;

        // Mine instead of walking under the same rule as IDLE — an asymmetric
        // guard here re-strands the player, because tickMining exits to WALKING
        // on an empty sweep and this is where it lands. See mineBeatsWalk.
        BlockPos reachable = selector.findBestReachableBlock();
        boolean mineWins = selector.mineBeatsWalk(reachable, walkTarget);
        if (mineWins && mayEnterMining()) {
            recordMineGate(reachable, true, true);
            diag.walkBranch(WalkBranch.TO_MINING);
            setState(MinerState.MINING);
            tickMining();
            return;
        }
        recordMineGate(reachable, mineWins, false);

        // Decide: pathfinder or simple movement
        if (cfg.usePathfinder.get() && cfg.autoWalk.get()) {
            // Arrival. The non-pathfinder branch below has always had this test; this
            // one never did, and MineGate has named the cost of that since it was
            // written — "the approach has no arrival handling to notice, so each round
            // trip burns a full WALKING_STUCK_THRESHOLD of ticks". Standing on the stand
            // spot with MINING refused above is not an approach in progress: every route
            // PathPilot offers ends here, and all of them drive Walker#moveToward, which
            // releases the keys and returns inside ARRIVED_HORIZ_DIST. The walk cannot
            // move the body, so nothing about this tick differs from the next sixty.
            //
            // Write the cluster off instead and let the selector nominate one the body
            // can actually walk to. See ApproachArrivalWatch for the episode this fixes.
            long arrivedSpot = path.arrivedStandSpot(walkTarget);
            if (arrivedSpot == Long.MIN_VALUE) {
                arrivalWatch.clear();
            } else if (arrivalWatch.arrived(arrivedSpot)) {
                diag.walkBranch(WalkBranch.ARRIVED);
                giveUpWalk(walkTarget);
                return;
            }

            if (checkNoProgress(walkTarget)) {
                // Not getting any closer for 3s - give up this cluster and mine
                // whatever is reachable instead of re-picking another far one.
                diag.walkBranch(WalkBranch.GIVE_UP);
                giveUpWalk(walkTarget);
                return;
            }
            path.handlePathfinding(walkTarget);
        } else {
            // Walk to a spot the block is minable from, not to the block
            // itself: walking under a ceiling block wedges the player below it.
            BlockPos standSpot = path.miningSpotFor(walkTarget);
            if (standSpot == null) {
                selector.excludeWalkColumn(walkTarget);
                walker.releaseAllKeys();
                // No spot to work this column from: mine workable blocks here
                // rather than idling against an unworkable target.
                if (mayEnterMining()) {
                    diag.walkBranch(WalkBranch.TO_MINING);
                    setState(MinerState.MINING);
                    tickMining();
                } else {
                    diag.walkBranch(WalkBranch.NO_SPOT);
                }
                return;
            }
            // Standing on the mining spot is as close as it gets - sweep from
            // here even if the mass gate distance is not met (ceiling blocks).
            // Checked BEFORE the climb gate below: a spot straight overhead is
            // already "arrived at" horizontally, so mine from here rather than
            // writing the cluster off as unreachable.
            double spotDx = standSpot.getX() + 0.5 - mc.player.getX();
            double spotDz = standSpot.getZ() + 0.5 - mc.player.getZ();
            if (spotDx * spotDx + spotDz * spotDz <= 1.0 && mayEnterMining()) {
                walker.releaseAllKeys();
                diag.walkBranch(WalkBranch.TO_MINING);
                setState(MinerState.MINING);
                tickMining();
                return;
            }

            // Throughput gate: a stand spot more than one block above the feet is
            // a climb this walker cannot make (its only climbing move is a single
            // forward+jump step), so approaching it can only end in the obstacle
            // branch. With the scan band clamped around the feet there may be no
            // other mass to fall back to either, and the miner then fixates on the
            // unclimbable cluster at 0 BPS. Drop it instead — giveUpWalk mines
            // whatever is workable here, and the descent carries on rather than
            // trying to scale the mass above. See ClimbPolicy.
            if (!ClimbPolicy.chaseWorthwhile(mc.player.blockPosition().getY(), standSpot.getY())) {
                diag.walkBranch(WalkBranch.GIVE_UP);
                giveUpWalk(walkTarget);
                return;
            }

            if (checkNoProgress(standSpot)) {
                diag.walkBranch(WalkBranch.GIVE_UP);
                giveUpWalk(walkTarget);
                return;
            }
            // moveToward() pre-rotates toward the stand spot via the frame driver
            // and gates forward on facing, so it never crabs sideways.
            diag.walkBranch(WalkBranch.STEP);
            walker.moveToward(standSpot);
        }
    }

    /**
     * Census the mine-vs-walk decision this tick made, and why.
     *
     * <p>Called from both decision points ({@link #tickIdle} and
     * {@link #tickWalking}) with the values they already computed, so it costs no
     * extra world scan: {@code mayEnterMining} has by then evaluated the wedge
     * latch and the candidate pool, and the latch is a plain counter read.
     *
     * <p>The {@link MineGate#NO_CANDIDATE} case is the only one that pays for a
     * cause — {@link TargetSelector#candidateVeto} re-derives the refusing filter
     * for one block, and that runs at most once per tick and only while
     * diagnostics are on.
     */
    private void recordMineGate(BlockPos reachable, boolean mineWins, boolean entered) {
        if (!cfg.diagnostics.get()) return;
        MineGate gate = entered
            ? MineGate.ENTERED
            : MineGate.classify(reachable != null, mineWins,
                !wedgeEscape.mayResumeMining(), false);
        diag.mineGate(gate, reachable,
            gate == MineGate.NO_CANDIDATE ? selector.candidateVeto(reachable) : null);
        if (gate == MineGate.NO_REACHABLE) diag.reachVetoes(reachVetoTally());
    }

    /** Blocks probed for a reach veto on a {@code nr} tick — see {@link #reachVetoTally()}. */
    private static final int REACH_PROBE_LIMIT = 8;

    /**
     * Which FILTER refused the nearest scanned blocks, as {@code "floor 5 descend 2 - 1"}.
     *
     * <p>{@link MineGate#NO_REACHABLE} is misnamed: it fires when
     * {@link TargetSelector#findBestReachableBlock} returns null, and that is a whole filter
     * chain, with geometric reachability ({@code aim}) merely last in the list. So the cause
     * is whatever {@link TargetSelector#reachableVeto} names.
     *
     * <p><b>Read {@code reachableVeto} and not {@code candidateVeto}, and getting that wrong
     * cost a round.</b> {@code candidateVeto} mirrors {@code hasOrdinaryCandidate}, a
     * different method with a different filter set, so it reported {@code floor}/{@code
     * path}/{@code tool} vetoes this chain never applies and stayed silent on the airborne
     * insta-break ban, which is the one it does. Over 186 windows on 2026-08-08 that read out
     * as {@code -} on 68 % of probes. See {@link ReachVetoPolicy}.
     *
     * <p>Measured 2026-08-07 on the 2774-window census run: {@code nr} covered 396 windows
     * (14.3 %) at 7.63 BPS against a 12.73 mean, with {@code cand 25.4} — mass present — and
     * {@code W 4.23}, walking away from it. A first census asked pure GEOMETRY and answered
     * {@code ok} on 73 % of probes, which rules the geometry out and leaves exactly this
     * chain to name. With the chain finally named, the answer was the hop: {@code nr} windows
     * run 31 % airborne against 11 % elsewhere, last about a second, and recover the next.
     *
     * <p>A {@code -} in the tally is still the interesting one: it means the block passed
     * every filter this mirror knows about, so the selector refused it for a reason the
     * mirror does not model — the divergence that produced this note.
     *
     * <p>The nearest few only, only with diagnostics on, and only on a tick that already
     * found nothing — the same bargain {@code findOccluder} strikes for the door probe.
     */
    private String reachVetoTally() {
        if (mc.player == null || scanner.blocks.isEmpty()) return null;
        Vec3 eye = mc.player.getEyePosition();
        // Partial selection rather than a sort: the pool is a whole sphere and this wants
        // its nearest handful.
        BlockPos[] nearest = new BlockPos[REACH_PROBE_LIMIT];
        double[] best = new double[REACH_PROBE_LIMIT];
        java.util.Arrays.fill(best, Double.MAX_VALUE);
        int held = 0;
        for (BlockPos p : scanner.blocks) {
            double d = eye.distanceToSqr(Vec3.atCenterOf(p));
            if (held == REACH_PROBE_LIMIT && d >= best[held - 1]) continue;
            int at = held < REACH_PROBE_LIMIT ? held++ : REACH_PROBE_LIMIT - 1;
            while (at > 0 && best[at - 1] > d) {
                best[at] = best[at - 1];
                nearest[at] = nearest[at - 1];
                at--;
            }
            best[at] = d;
            nearest[at] = p;
        }
        java.util.Map<String, Integer> tally = new java.util.LinkedHashMap<>();
        for (int i = 0; i < held; i++) {
            String veto = selector.reachableVeto(nearest[i]);
            // "aim" is the chain's own name for "no visible aim point", which is three
            // different refusals wearing one label. Substitute the specific one — pitch
            // down, pitch up, occluder — since those want completely different fixes.
            if (ReachVetoPolicy.AIM.equals(veto)) veto = scanner.reachVeto(eye, nearest[i]);
            tally.merge(veto, 1, Integer::sum);
        }
        StringBuilder sb = new StringBuilder();
        tally.entrySet().stream()
            .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
            .forEach(e -> sb.append(sb.length() == 0 ? "" : " ").append(e.getKey()).append(' ').append(e.getValue()));
        return sb.length() == 0 ? null : sb.toString();
    }

    /**
     * Progress-based stuck detection: strafe/back-off oscillation and jumping
     * in place keep the player moving without ever getting closer, so
     * tick-to-tick displacement cannot detect them. Stuck = the horizontal
     * distance to the destination has not improved for WALKING_STUCK_THRESHOLD
     * ticks.
     */
    private boolean checkNoProgress(BlockPos dest) {
        // Re-arm only for a genuinely NEW destination. The walk target is cached
        // for 40 ticks but the give-up clock needs 60, and the target's score is
        // distance-weighted off the live eye — so while the player bobs (a hop
        // moves the eye ~1.25 blocks) the rescan can hand back a different block of
        // the same cluster every 40 ticks and reset the clock before it ever
        // matures. That is what turned a 3s abandon into an indefinite hang. Treat
        // a nearby re-nomination as the same approach and keep measuring against
        // the original anchor, so the wobble cannot flatter the progress distance
        // either. See WalkProgressPolicy.
        if (progressDest == null
                || !WalkProgressPolicy.sameApproach(
                        progressDest.getX(), progressDest.getY(), progressDest.getZ(),
                        dest.getX(), dest.getY(), dest.getZ())) {
            progressDest = dest;
            bestProgressDist = Double.MAX_VALUE;
            walkingStuckTicks = 0;
        }
        double dx = progressDest.getX() + 0.5 - mc.player.getX();
        double dz = progressDest.getZ() + 0.5 - mc.player.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < bestProgressDist - 0.05) {
            bestProgressDist = dist;
            walkingStuckTicks = 0;
            return false;
        }
        if (++walkingStuckTicks < WALKING_STUCK_THRESHOLD) return false;
        walkingStuckTicks = 0;
        return true;
    }

    // =========================================================================
    // State: RETURNING
    // =========================================================================

    private void tickReturning() {
        if (mc.player == null || mc.level == null) return;

        BlockPos playerPos = mc.player.blockPosition();

        // Check if back inside area
        if (area.contains(playerPos)) {
            setState(MinerState.IDLE);
            return;
        }

        // Check if we can mine from here (even though outside area)
        if (selector.hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
            return;
        }

        // Find return target if needed
        if (returnTarget == null) {
            returnTarget = area.findReturnTarget(playerPos);
            if (returnTarget == null) {
                // Can't find return target - try area center
                returnTarget = area.center();
            }
        }

        if (returnTarget == null) {
            setState(MinerState.IDLE);
            return;
        }

        // Stuck detection for returning too (progress-based, see tickWalking)
        if (checkNoProgress(returnTarget)) {
            // Give up returning, try mining from here
            setState(MinerState.IDLE);
            return;
        }

        // Move toward return target
        if (cfg.usePathfinder.get() && cfg.autoWalk.get()) {
            path.handlePathfinding(returnTarget);
        } else {
            // moveToward() pre-rotates via the frame driver and gates forward on facing.
            walker.moveToward(returnTarget);
        }
    }
}
