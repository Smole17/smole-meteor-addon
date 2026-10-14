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
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.IntSupplier;

public final class MinerStateMachine {

    private static final float SWEEP_ENDPOINT_REACHED_DEG = 8f;
    private static final float SWEEP_SPENT_PASS_HARVEST = 2f;
    private static final int EMPTY_CANDIDATE_GRACE = 3;
    private static final int TURN_REFUSAL_GRACE = 3;
    private static final int STRAGGLER_ABANDON_TICKS = 5;
    private static final float SWEEP_MAX_STROKE_DEG = 50f;
    private static final float SWEEP_FACE_DRIFT_DEG = 30f;
    private static final float FRONT_DRILL_YAW_DEG = 18f;
    private static final float FRONT_DRILL_MIN_DROP_DEG = 8f;
    private static final int MINING_STALL_TICKS = 25;
    private static final double STALL_MOVE_EPS_SQ = 0.04;
    private static final int NO_BREAK_STALL_TICKS = 30;
    private static final int NO_BREAK_RESEED_TICKS = 8;
    private static final int WEDGE_ESCAPE_TICKS = 20;
    private static final int PIN_WINDOW_TICKS = 30;
    private static final double PIN_PROGRESS_EPS_SQ = 0.25;
    private static final double AIM_REF_REPOSITION_DISTSQ = 2.25;
    private static final int WALKING_STUCK_THRESHOLD = 60;

    private final Minecraft mc = Minecraft.getInstance();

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

    private final BreakRateLimiter breakRate;

    private int airborneTicks = 0;
    private boolean wasAirborne = false;
    private final PathPilot path;
    private final MinerDiagnostics diag;
    private final IntSupplier dryBreakTicks;

    private BlockPos targetBlock = null;
    private BlockPos nextTarget = null;

    private BlockPos lastBreakPos = null;
    private float lastBreakProgress = 0f;
    private Block lastBreakBlock = null;

    private static final int SWEEP_FAILSAFE_TICKS = 40;
    private static final int MAX_RETURN_DISTANCE = 32;
    private SweepAimController sweep = new SweepAimController(SWEEP_FAILSAFE_TICKS, 100, new Random());

    public MinerStateMachine(MinerSettings cfg, MiningArea area, BlockScanner scanner,
                             DescentGovernor descent, AscentGovernor ascent,
                             TargetSelector selector, HeadDriver head,
                             Walker walker, BreakDriver breaker, PathPilot path,
                             MinerDiagnostics diag, PositionBreaker positionBreaker,
                             BreakRateLimiter breakRate, IntSupplier dryBreakTicks) {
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
        this.dryBreakTicks = dryBreakTicks;
        diag.deadAim = deadAim;
    }

    public BlockPos targetBlock() {
        return targetBlock;
    }

    public BlockPos nextTarget() {
        return nextTarget;
    }

    private MinerState state = MinerState.IDLE;

    private long sweepEndpointId = Long.MIN_VALUE;
    private long[] sweepChain = EMPTY_CHAIN;
    private float[] sweepPathYaw = new float[0], sweepPathPitch = new float[0];
    /** Bumped only when the run's BLOCKS change, so the head does not restart a walk it
     *  is already partway through. See {@link #adoptChain}. */
    private int sweepChainGen = 0;
    private static final long[] EMPTY_CHAIN = new long[0];
    private long frontDrillId = Long.MIN_VALUE;
    private float sweepFaceYaw;
    private boolean sweepFaceValid = false;
    private int sweepDir = 1;
    private float sweepStepSpeed = 0f;
    private long sweepStepSpeedId = Long.MIN_VALUE;
    private final List<SweepAimController.Candidate> sweepPool = new ArrayList<>();
    private boolean crosshairOnTarget = true;
    private long prevSweepTargetId = SweepAimController.NO_TARGET;
    private boolean sweepReaimNearest = false;
    private final Random passRandom = new Random();

    /** The target the current approach roll belongs to; see {@code approachBearing}. */
    private long approachTargetId = Long.MIN_VALUE;
    private double approachHoldDist = MiningApproachPolicy.HOLD_DIST;

    private int emptyCandidateTicks = 0;
    private int turnRefusedTicks = 0;
    private int thinMassTicks = 0;
    private int crumbStopTicks = 0;
    private int strandedEscapeTicks = 0;
    private boolean strandedEscapeThisTick = false;
    private boolean strandWalkStalled = false;
    private int ticksSinceBreak = 0;
    private int futilityEscapeTicks = 0;
    private long strandDestId = Long.MIN_VALUE;
    private static final int PACE_WINDOW_TICKS = 40;
    private Vec3 paceAnchor = null, paceLast = null;
    private double pacePath = 0;
    private int paceWindowTicks = 0;
    private int paceStillTicks = 0;
    private int mineStallTicks = 0;
    private Vec3 stallAnchor = null;
    private int noBreakMiningTicks = 0;
    private final WedgeEscapeLatch wedgeEscape = new WedgeEscapeLatch();
    private final TurnVetoFuse turnFuse = new TurnVetoFuse();
    private final DeadAimPolicy deadAim = new DeadAimPolicy();
    private float lastLookYaw, lastLookPitch;
    private boolean haveLastLook = false;
    private boolean headStillThisTick = false;
    private boolean committedBreakThisTick = false;
    private final BodyPinPolicy bodyPin = new BodyPinPolicy(PIN_WINDOW_TICKS, PIN_PROGRESS_EPS_SQ);
    private final HopArc stepHop = new HopArc();
    private BlockPos stepHopStep = null;
    private float stepHopBearing = Float.NaN;
    private long pinTargetId = Long.MIN_VALUE;
    private long aimCommitId = Long.MIN_VALUE;
    private long pinTriedId = Long.MIN_VALUE;

    private final ApproachArrivalWatch arrivalWatch = new ApproachArrivalWatch();
    private int walkingStuckTicks = 0;
    private BlockPos progressDest = null;
    private double bestProgressDist = Double.MAX_VALUE;
    private BlockPos returnTarget = null;

    public boolean strandedEscaping() {
        return strandedEscapeThisTick;
    }

    public MinerState state() {
        return state;
    }

    public float sweepStepSpeed() {
        return sweepStepSpeed;
    }

    public boolean crosshairOnTarget() {
        return crosshairOnTarget;
    }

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
        boolean stranded = ticksSinceBreak >= dryBreakTicks.getAsInt();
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
        ticksSinceBreak = 0;
        futilityEscapeTicks = 0;
        sweepReaimNearest = false;
        wedgeEscape.clear();
    }

    boolean mayEnterMining() {
        return wedgeEscape.mayResumeMining() && selector.hasMineableCandidate();
    }

    public void onBlockExcluded() {
        sweepEndpointId = Long.MIN_VALUE;
        sweepChain = EMPTY_CHAIN;
        sweepStepSpeedId = Long.MIN_VALUE;
        frontDrillId = Long.MIN_VALUE;
        pinTargetId = Long.MIN_VALUE;
        aimCommitId = Long.MIN_VALUE;
    }

    void giveUpWalk(BlockPos walkTarget) {
        selector.excludeWalkCluster(walkTarget);
        walker.releaseAllKeys();
        scanner.rescan();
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

        if (selector.findBestReachableBlock(false) != null) return false;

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

    public void shutdown() {
        exitState(state);
    }

    public void onRelocated() {
        exitState(state);
        reset();
    }

    public void tick() {
        strandedEscapeThisTick = false;
        measureHeadStep();
        airborneTicks = mc.player == null || mc.player.onGround() ? 0 : airborneTicks + 1;
        ticksSinceBreak++;
        trackPacing();
        if (PacingPolicy.holding(paceStillTicks)) {
            paceStillTicks--;
            if (cfg.diagnostics.get()) diag.paceHoldTicks++;
            walker.releaseAllKeys();
            if (mc.options != null) mc.options.keyJump.setDown(false);
            diag.tick();
            return;
        }
        sampleBreakProgress();
        if (mc.player != null) {
            wedgeEscape.tick(mc.player.getX(), mc.player.getZ());

            if (turnFuse.tick(mc.player.getX(), mc.player.getZ(), wedgeEscape.active())) {
                wedgeEscape.clear();
            }
        }
        if (cfg.diagnostics.get() && turnFuse.vetoSuspended()) diag.turnVetoOffTicks++;

        if (driveDismount()) return;

        if (shouldReturn()) {
            if (state != MinerState.RETURNING) setState(MinerState.RETURNING);
            tickReturning();
            return;
        }

        if (state == MinerState.RETURNING) {
            setState(MinerState.IDLE);
            ticksSinceBreak = 0;
            futilityEscapeTicks = 0;
        }

        if (scanner.blocks.isEmpty()) {
            if (state != MinerState.IDLE) setState(MinerState.IDLE);
            targetBlock = null;
            nextTarget = null;
            releaseCreepForward();
            return;
        }

        if (WalkFutilityPolicy.escaping(ticksSinceBreak, futilityEscapeTicks, dryBreakTicks.getAsInt())) {
            futilityEscapeTicks++;
            strandedEscapeThisTick = true;
            if (cfg.diagnostics.get()) {
                diag.strandedEscapeTicks++;
                diag.strandFutileTicks++;
            }
            if (state != MinerState.IDLE) setState(MinerState.IDLE);
            targetBlock = null;
            nextTarget = null;
            driveStrandedEscape();
            diag.tick();
            return;
        }
        if (WalkFutilityPolicy.exhausted(ticksSinceBreak, futilityEscapeTicks, dryBreakTicks.getAsInt())) {
            ticksSinceBreak = 0;
            futilityEscapeTicks = 0;
            strandWalkStalled = false;
        }

        if (cfg.crumbStop.get() && cfg.mineMode.get() == MineMode.Sweep
                && selector.sweepOnlyCrumbsLeft()) {
            if (++crumbStopTicks >= STRAGGLER_ABANDON_TICKS) {
                if (StrandedEscapePolicy.escaping(depthBelowCycleTop(),
                        cfg.maxDescentDepth.get(), strandedEscapeTicks)) {
                    strandedEscapeTicks++;
                    strandedEscapeThisTick = true;
                    if (cfg.diagnostics.get()) diag.strandedEscapeTicks++;
                    if (state != MinerState.IDLE) setState(MinerState.IDLE);
                    targetBlock = null;
                    nextTarget = null;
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

        switch (state) {
            case IDLE -> tickIdle();
            case MINING -> tickMining();
            case WALKING -> tickWalking();
            case RETURNING -> tickReturning();
        }

        scanner.evalBreakWatch = targetBlock;

        diag.tick();
    }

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
                stepHop.cancel();
            }
            case WALKING, RETURNING -> {
                if (path.pathExecutor != null) {
                    path.pathExecutor.stop();
                    path.pathExecutor.releaseAllKeys();
                }
                if (path.pathService != null) {
                    path.pathService.bumpGeneration();
                    path.pathService.requestStop();
                }
                path.lastRequestedTarget = null;
                walker.releaseAllKeys();
                path.pathCooldown = 0;
                if (s == MinerState.RETURNING) returnTarget = null;
            }
            default -> {}
        }
    }

    private void parkWalkTurn() {
        if (mc.player == null || head.rot == null) return;
        head.rot.sync(mc.player.getYRot(), mc.player.getXRot());
        head.rotTargetYaw = mc.player.getYRot();
        head.rotTargetPitch = mc.player.getXRot();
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
                sweepStepSpeedId = Long.MIN_VALUE;
                frontDrillId = Long.MIN_VALUE;
                sweepReaimNearest = false;
                sweepFaceValid = false;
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

    private void tickIdle() {
        BlockPos reachable = selector.findBestReachableBlock();
        BlockPos walkTarget = selector.findWalkTarget();
        boolean mineWins = selector.mineBeatsWalk(reachable, walkTarget);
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

        if (walkTarget != null) {
            setState(MinerState.WALKING);
            tickWalking();
        } else {
            releaseCreepForward();
        }
    }

    void tickMining() {
        if (mc.player == null || mc.level == null) return;

        List<SweepAimController.Candidate> candidates = selector.collectAimCandidates();

        if (candidates.isEmpty()) {
            if (cfg.diagnostics.get()
                    && BreakthroughPolicy.mayOpen(true, selector.doorsOpened())) {
                diag.doorMissTicks++;
            }
            releaseCreepForward();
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

        boolean breakPaused = cfg.pauseMiningWhileMoving.get() && walker.isPlayerMoving();

        if (cfg.mineMode.get() == MineMode.Sweep && cfg.rotate.get()) {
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
            if (breakPaused || committedBreak) noBreakMiningTicks = 0;
            else noBreakMiningTicks++;
            if (noBreakMiningTicks > 0 && noBreakMiningTicks < NO_BREAK_STALL_TICKS
                    && noBreakMiningTicks % NO_BREAK_RESEED_TICKS == 0) {
                sweepFaceValid = false;
                sweepEndpointId = Long.MIN_VALUE;
                sweepChain = EMPTY_CHAIN;
                sweepStepSpeedId = Long.MIN_VALUE;
                frontDrillId = Long.MIN_VALUE;
                sweepReaimNearest = true;
                if (cfg.diagnostics.get()) diag.reseeds++;
            }
            if (mineStallTicks >= MINING_STALL_TICKS || noBreakMiningTicks >= NO_BREAK_STALL_TICKS) {
                mineStallTicks = 0;
                noBreakMiningTicks = 0;
                stallAnchor = null;
                releaseCreepForward();
                BlockPos wedged = selector.findBestReachableBlock();
                if (wedged != null && wedged.getY() >= mc.player.blockPosition().getY()) {
                    selector.excludeWalkCluster(wedged);
                }
                if (wedgeEscape.failed() && targetBlock != null) {
                    selector.excludeStuckAim(targetBlock);
                    onBlockExcluded();
                    if (cfg.diagnostics.get()) diag.stuckExcluded++;
                }
                wedgeEscape.arm(WEDGE_ESCAPE_TICKS, mc.player.getX(), mc.player.getZ());
                targetBlock = null;
                setState(MinerState.WALKING);
                tickWalking();
                return;
            }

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
            boolean useCommittedRef = head.aimRefValid && !AimReferencePolicy.repositioned(
                head.aimRefX, head.aimRefZ, mc.player.getX(), mc.player.getZ(), AIM_REF_REPOSITION_DISTSQ);
            float selYaw = useCommittedRef ? head.aimRefYaw : head.serverYaw;
            float selPitch = useCommittedRef ? head.aimRefPitch : head.serverPitch;
            SweepAimController.TargetDecision d =
                sweep.tick(selYaw, selPitch, head.serverYaw, head.serverPitch, candidates, !breakPaused);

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

            long sweepTid = d.targetId();
            if (sweepTid != SweepAimController.NO_TARGET && sweepTid != prevSweepTargetId) {
                if (cfg.diagnostics.get()) diag.transitions++;
                head.scheduleTransition(BlockPos.of(sweepTid));
            }
            prevSweepTargetId = sweepTid;

            if (sweepTid != SweepAimController.NO_TARGET) {
                head.aimRefYaw = head.rotTargetYaw;
                head.aimRefPitch = head.rotTargetPitch;
                head.aimRefX = mc.player.getX();
                head.aimRefZ = mc.player.getZ();
                head.aimRefValid = true;
            }

            head.driveRotation = true;
            BlockPos crosshairBlock = scanner.getCrosshairBlock();
            crosshairOnTarget = crosshairBlock != null
                && sweepTid != SweepAimController.NO_TARGET
                && crosshairBlock.asLong() == sweepTid;

            if (cfg.diagnostics.get() && !crosshairOnTarget
                    && sweepTid != SweepAimController.NO_TARGET) {
                diag.stallTicks++;
            }

            if (!crosshairOnTarget && sweepTid != SweepAimController.NO_TARGET
                    && head.miningRot != null && !head.miningRot.active()) {
                head.miningRot.clear();
                head.miningRot.queue(EaseRotation.buildHop(head.serverYaw, head.serverPitch,
                    head.rotTargetYaw, head.rotTargetPitch,
                    Math.max(1L, HeadDriver.TRANSITION_BASE_MS / 3L), cfg.maxTurnSpeed.get(), 0f));
                head.miningRot.start(head.serverYaw, head.serverPitch, MinerClock.nowMs());
            }
        } else {
            head.serverYaw = mc.player.getYRot();
            head.serverPitch = mc.player.getXRot();
            head.rot.sync(head.serverYaw, head.serverPitch);
            if (head.miningRot != null) head.miningRot.clear();
            head.driveRotation = false;
            crosshairOnTarget = true;
            sweep.tick(head.serverYaw, head.serverPitch, candidates, !breakPaused);
        }

        targetBlock = sweep.targetId() == SweepAimController.NO_TARGET
            ? null : BlockPos.of(sweep.targetId());
        nextTarget = selector.findNextTarget(targetBlock);

        if (breakPaused) {
            breaker.hold(false);
        } else {
            switch (cfg.mineMode.get()) {
                case Hold ->
                    breaker.hold(true);
                case Sweep -> { }
            }

            if (cfg.useSneak.get() && mc.options != null) {
                mc.options.keyShift.setDown(true);
            }
        }
    }

    private float latchDegPerTick() {
        return LatchCostPolicy.degPerTick(cfg.sweepSpeed.get());
    }

    private void tickSweepMining(List<SweepAimController.Candidate> candidates, boolean breakPaused) {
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
        String aimSrc = null;

        if (descent.descendNow()) {
            long ownColumnId = mc.player.blockPosition().below().asLong();
            for (SweepAimController.Candidate c : candidates) {
                if (c.id() == ownColumnId) { aim = c; break; }
            }
            if (aim != null) aimSrc = "dig";
        }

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

        if (aim == null && pinTargetId != Long.MIN_VALUE) {
            for (SweepAimController.Candidate c : candidates) {
                if (c.id() == pinTargetId) { aim = c; break; }
            }
            if (aim != null) aimSrc = "pin";
            if (aim == null) pinTargetId = Long.MIN_VALUE;
        }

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

        if (aim == null) {
            double nearBandSq = cfg.nearMassGate() * cfg.nearMassGate();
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
                    frontDrillId = Long.MIN_VALUE;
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
                    if (d < bestD) { bestD = d; aim = c; }
                }
                if (aim != null) frontDrillId = aim.id();
            }
            if (aim != null) {
                aimSrc = "front";
                if (cfg.diagnostics.get()) diag.frontDrillTicks++;
            }
        }

        if (aim == null && sweepEndpointId != Long.MIN_VALUE) {
            for (SweepAimController.Candidate c : candidates) {
                if (c.id() == sweepEndpointId) { aim = c; break; }
            }
            if (aim != null) aimSrc = "hold";
            float reachedDeg = aim == null ? SWEEP_ENDPOINT_REACHED_DEG : arrivalDegFor(aim);
            if (aim != null && AimConditioningPolicy.screenAngle(
                    head.serverYaw, head.serverPitch, aim.yaw(), aim.pitch()) <= reachedDeg) {
                aim = null;
            }
            if (aim != null && SweepPassPolicy.harvest(candidates, head.serverYaw, head.serverPitch, aim)
                    <= SWEEP_SPENT_PASS_HARVEST
                    && AimConditioningPolicy.screenAngle(head.serverYaw, head.serverPitch,
                            aim.yaw(), aim.pitch()) > reachedDeg) {
                aim = null;
            }
            if (aim != null && deadAim.dead()) aim = null;
        }
        if (aim == null) {
            boolean grindFace = !AimCommitPolicy.anyCrossable(candidates);
            float worthFloor = (sweepReaimNearest || turnFuse.vetoSuspended()
                    || deadAim.dead() || grindFace) ? 0f
                : TurnWorthPolicy.floor(SweepPassPolicy.MIN_TURN_VALUE,
                                        TurnWorthPolicy.JITTER, passRandom.nextDouble());
            boolean passVetoed = false;
            if (!sweepReaimNearest && candidates.size() >= TargetSelector.LOCAL_MASS_MIN) {
                sweepPool.clear();
                for (SweepAimController.Candidate c : candidates) {
                    if (inSweepCone(c)) sweepPool.add(c);
                }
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
                    if (pass.direction() != sweepDir) driftSweepFace(candidates);
                    sweepDir = pass.direction();
                    for (SweepAimController.Candidate c : sweepPool) {
                        if (c.id() == pass.id()) { aim = c; break; }
                    }
                    if (aim != null) {
                        aimSrc = "pass";
                        if (cfg.diagnostics.get()) diag.chainPassFallback++;
                    }
                } else if (aim == null && worthFloor > 0f && !sweepPool.isEmpty()) {
                    passVetoed = true;
                }
                sweepPool.clear();
            }
            if (aim == null) {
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
            sweepReaimNearest = false;
        }
        if (aim == null) {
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
        head.clampMaxPitch = aim.pitch() > maxP ? Math.min(90f, aim.pitch()) : maxP;
        head.clampMinPitch = aim.pitch() < minP ? Math.max(-90f, aim.pitch()) : minP;
        double aimHalfExtent = scanner.aimHalfExtent(BlockPos.of(aim.id()));
        double aimDist = Math.sqrt(distSqOf(aim));
        AimCorrection correction = cfg.sweepCorrection.get();
        boolean commits = correction != AimCorrection.Free
            && AimCommitPolicy.commits(aimHalfExtent, aim.breakTicks());
        aimCommitId = commits ? aim.id() : Long.MIN_VALUE;
        // The humaniser is sized by what the target can ABSORB, and on a block the tool
        // grinds that is the wrong question: what changes is not the block's size but the
        // price of leaving it. Vanilla keeps progress only while the crosshair stays put, so
        // one 3.6-degree excursion across a boundary throws away every tick already paid.
        // Gated on ARRIVAL as well as on progress: on the tick the head lands nothing is
        // paid for yet, and applying the full excursion exactly then is how a break that
        // needs a run of ticks never opens one. Travel and the post-break window keep the
        // full tremor, where it costs nothing. See GrindHoldPolicy.
        BlockPos aimPos = BlockPos.of(aim.id());
        head.aimTremorScale = GrindHoldPolicy.tremorScale(
            SubCubeAimPolicy.tremorScale(aimHalfExtent, aimDist, HeadDriver.SWEEP_EXCURSION_DEG),
            // Targeted asks for the still on EVERY held break, not only on the ones the
            // glide cannot take in passing — which is the one thing it adds over Focused.
            commits || correction == AimCorrection.Targeted,
            vanillaProgressOn(aimPos),
            aimPos.equals(scanner.getCrosshairBlock()));

        head.rotTargetYaw = aim.yaw();
        head.rotTargetPitch = Mth.clamp(aim.pitch(), head.clampMinPitch, head.clampMaxPitch);
        // ...and, when this tick's aim IS the chain endpoint, the whole chain, so the glide
        // keeps moving through the tick instead of landing on the endpoint and parking there
        // for the remaining frames. The GENERATION is what says whether this is a run the
        // head has already started: hand the same one twice and the walk carries on from
        // where it got to, rather than restarting at waypoint 0 and dragging the head back
        // across the face. See adoptChain and SweepPathGlide.
        boolean chainAim = sweepChain.length >= 2
            && sweepChain[sweepChain.length - 1] == aim.id()
            && sweepPathYaw.length == sweepChain.length;
        head.setSweepPath(chainAim ? sweepPathYaw : null, chainAim ? sweepPathPitch : null,
            sweepChainGen);
        if (aim.id() != sweepStepSpeedId) {
            sweepStepSpeedId = aim.id();
            float turn = AimConditioningPolicy.screenAngle(
                head.serverYaw, head.serverPitch, head.rotTargetYaw, head.rotTargetPitch);
            sweepStepSpeed = turn > SWEEP_MAX_STROKE_DEG && cfg.maxTurnSpeed.get() > 0
                ? (float) Math.min(cfg.sweepSpeed.get(), cfg.maxTurnSpeed.get())
                : cfg.sweepSpeed.get().floatValue();
            // Only here: this is the tick the aim actually CHANGED, so the angle measured
            // above is a stroke the head is about to start rather than the remainder of one
            // it is already walking. Re-opening the profile on every tick of the same target
            // would restart the ease-in twenty times a second, which is the stutter the
            // sweep-path generation was introduced to stop.
            //
            // The stroke gets its OWN peak, and it is max-turn-speed's, not sweep-speed's.
            // The line above only caps strokes past SWEEP_MAX_STROKE_DEG, which exempted the
            // 35-50 band and let it out at the full setting -- 45 degrees a TICK at 900,
            // the single most mechanical thing the head does. max-turn-speed's own contract
            // is "leaving a block to go to another target eases instead of snapping", which
            // is this stroke exactly. sweepStepSpeed is left alone so that once the head has
            // ARRIVED the working sweep across the face still runs at the tuned rate.
            head.beginRetarget(turn, RotationController.cappedCruise(
                cfg.sweepSpeed.get().floatValue(), cfg.maxTurnSpeed.get()));
        }
        targetBlock = BlockPos.of(aim.id());
        recordAim(targetBlock);
        if (cfg.diagnostics.get()) {
            diag.recordAimSource(aimSrc, aim.pitch());
            diag.recordAimFloor(AimCostPolicy.floorTicksPerBlock(
                aim.breakTicks(), Math.sqrt(distSqOf(aim)),
                AimCostPolicy.headDegPerTick(cfg.sweepSpeed.get(), cfg.maxTurnSpeed.get())),
                scanner.evalAt(mc.player.blockPosition(), aimPos).breakTicks);
        }
        crosshairOnTarget = true;
        head.driveRotation = true;
        if (head.miningRot != null) head.miningRot.clear();

        else if (sweepChain.length >= 2) nextTarget = BlockPos.of(sweepChain[1]);
        else nextTarget = selector.findNextTarget(targetBlock);

        driveBreakGate(breakPaused, targetBlock);
        if (!breakPaused && cfg.useSneak.get() && mc.options != null) {
            mc.options.keyShift.setDown(true);
        }

        BlockPos feetPos = mc.player.blockPosition();
        if (targetBlock.getY() < feetPos.getY()
                && targetBlock.getX() == feetPos.getX()
                && targetBlock.getZ() == feetPos.getZ()) {
            tickDigDownStance();
            return;
        }

        if (CeilingStancePolicy.engages(targetBlock.getY() - feetPos.getY())) {
            if (tickCeilingStance(breakPaused)) return;
        } else {
            recordRoof(CeilingStancePolicy.OFF_AIM, false);
        }

        tickCreepIntoWall(breakPaused, true);
    }

    private void onTurnRefused(List<SweepAimController.Candidate> candidates, boolean breakPaused) {
        if (cfg.diagnostics.get()) diag.turnRefusals++;
        releaseCreepForward();

        SweepPassPolicy.Pass refused =
            SweepPassPolicy.reAim(candidates, head.serverYaw, head.serverPitch, sweepDir, 0f,
                                  latchDegPerTick());
        if (refused != null && cfg.diagnostics.get()) {
            for (SweepAimController.Candidate c : candidates) {
                if (c.id() != refused.id()) continue;
                diag.turnRefusedHarvest = SweepPassPolicy.crossed(
                    candidates, head.serverYaw, head.serverPitch, c);
                diag.turnRefusedAngle = AimConditioningPolicy.screenAngle(
                    head.serverYaw, head.serverPitch, c.yaw(), c.pitch());
                break;
            }
        }
        boolean walkOnOffer = !selector.mineBeatsWalk(
            selector.findBestReachableBlock(false), selector.findWalkTarget());

        if (mc.player != null) {
            turnFuse.refused(mc.player.getX(), mc.player.getZ(), walkOnOffer);
        }

        if (!walkOnOffer) {
            parkHeadKeepMining(breakPaused);
            return;
        }

        if (refused != null && mc.player != null) {
            BlockPos p = BlockPos.of(refused.id());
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

    private void measureHeadStep() {
        if (mc.player == null) {
            haveLastLook = false;
            headStillThisTick = false;
            return;
        }
        float yaw = ServerAim.yaw(mc.player.getYRot()), pitch = ServerAim.pitch(mc.player.getXRot());
        if (haveLastLook) {
            double step = Math.hypot(Mth.wrapDegrees(yaw - lastLookYaw), pitch - lastLookPitch);
            headStillThisTick = step < MinerDiagnostics.HEAD_STILL_DEG;
        } else {
            headStillThisTick = false;
        }
        lastLookYaw = yaw;
        lastLookPitch = pitch;
        haveLastLook = true;
    }

    private void driveBreakGate(boolean breakPaused, BlockPos posTarget) {
        BlockPos cross = scanner.getCrosshairBlock();
        boolean releaseForWhitelist = cross != null && !scanner.wantedAt(cross)
            && !cross.equals(selector.committedDoor());
        boolean releaseForFloor = !releaseForWhitelist && floorRefuses(cross);
        boolean releaseForStep = !releaseForWhitelist && !releaseForFloor && stepRefuses(cross);
        deadAim.tick(releaseForWhitelist || releaseForFloor || releaseForStep || cross == null,
            headStillThisTick);
        int destroyDelay = vanillaDestroyDelay();
        boolean cooling = BreakDelayPolicy.cooling(destroyDelay);
        boolean holdThrough = BreakDelayPolicy.gateMayHold(destroyDelay);
        boolean keyUpForWhitelist = releaseForWhitelist && !holdThrough;
        boolean keyUpForFloor = releaseForFloor && !holdThrough;
        boolean keyUpForStep = releaseForStep && !holdThrough;
        boolean rateSpent = !breakRate.allowed(BreakRateLimiter.tickOf(MinerClock.nowMs()));
        if (rateSpent && cfg.diagnostics.get()) diag.rateHeldTicks++;
        boolean onGroundNow = mc.player != null && mc.player.onGround();
        boolean airborneGrind = AirborneGrindPolicy.dropsGrind(
            wasAirborne, onGroundNow, mc.gameMode != null && mc.gameMode.isDestroying());
        wasAirborne = !onGroundNow;
        if (airborneGrind && cfg.diagnostics.get()) diag.airGrindHeldTicks++;
        // The named break is offered here and SENT after the flying packet, so what it does
        // with the offer cannot reach this tick's attack key: its dig lands in the window
        // ahead of the packet, vanilla's in the window behind. Queuing one therefore takes
        // nothing from vanilla -- and a queue the aim gates go on to refuse must take nothing
        // from it either, which is what releasing the key on `namedQueued` used to do for
        // two thirds of every second. See BreakerArbiterPolicy.
        boolean targetWanted = posTarget != null && scanner.wantedAt(posTarget)
            && !floorRefuses(posTarget) && !stepRefuses(posTarget);
        positionBreaker.offer(posTarget, targetWanted, breakPaused, breaker.attackLatched);

        // firedLastTick() is read-and-clear, and it is an ARGUMENT rather than a term in the
        // && chain on purpose: the chain short-circuits, and a fire left unconsumed because
        // some earlier refusal answered first would go on standing vanilla down on a later,
        // unrelated tick. The gate has to spend it every time it runs.
        boolean vanillaWouldBreak = BreakerArbiterPolicy.vanillaMayBreak(
            !breakPaused && !keyUpForWhitelist && !keyUpForFloor
                && !keyUpForStep && !breaker.attackLatched && !rateSpent && !airborneGrind,
            positionBreaker.firedLastTick());
        boolean keyDown = BreakerArbiterPolicy.vanillaKeyDown(vanillaWouldBreak);
        // The latch is now the only thing that stands vanilla down, so this counts the latch:
        // ticks vanilla was otherwise ready for and gave up to the named break that fired one
        // tick earlier. Its old reading -- the arbiter's same-tick stand-down -- is gone with
        // the arbiter, and logs do not compare across that.
        if (cfg.diagnostics.get() && !keyDown && !breakPaused && !keyUpForWhitelist
                && !keyUpForFloor && !keyUpForStep && !breaker.attackLatched && !rateSpent
                && !airborneGrind && cross != null && scanner.wantedAt(cross)) {
            diag.vanillaStoodDown++;
        }
        // Everything above this line — whitelist, floor, step, rate limiter, airborne
        // grind, latch, cooling — decides WHETHER to break, and that
        // decision is mode-independent: Silent must see exactly the same refusals a Client-mode
        // key press would. Only HOW the decision is actuated differs below. Any new
        // break-driving path added here must branch the same way — see BreakDriver's
        // hold() Silent branch and driveSilent() for the sibling actuation in Hold mode.
        if (cfg.silent()) {
            breaker.driveSilent(keyDown);
        } else if (mc.options != null) {
            mc.options.keyAttack.setDown(keyDown);
        }
        recordBreakGate(breakPaused, keyUpForWhitelist, keyUpForFloor, keyUpForStep, cooling);
    }


    private int vanillaDestroyDelay() {
        return mc.gameMode == null ? 0
            : ((IMultiPlayerGameModeAccessor) mc.gameMode).getDestroyDelay();
    }

    private float vanillaProgressOn(BlockPos pos) {
        if (mc.gameMode == null || pos == null) return 0f;
        IMultiPlayerGameModeAccessor gm = (IMultiPlayerGameModeAccessor) mc.gameMode;
        return pos.equals(gm.getDestroyBlockPos()) ? gm.getDestroyProgress() : 0f;
    }

    private void sampleBreakProgress() {
        if (mc.gameMode == null || mc.level == null) {
            lastBreakPos = null;
            lastBreakProgress = 0f;
            return;
        }
        IMultiPlayerGameModeAccessor gm = (IMultiPlayerGameModeAccessor) mc.gameMode;
        BlockPos now = gm.getDestroyBlockPos();
        float progress = gm.getDestroyProgress();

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

    private boolean floorRefuses(BlockPos cross) {
        if (cross == null || mc.player == null) return false;
        return !selector.stanceAllows(cross);
    }

    private boolean stepRefuses(BlockPos cross) {
        if (cross == null) return false;
        if (stepHop.flying() && cross.equals(stepHopStep)) return true;
        AscentGovernor.Carve carve = ascent.carve();
        return carve != null && carve.protects(cross);
    }

    private void parkHeadKeepMining(boolean breakPaused) {
        head.driveRotation = false;
        driveBreakGate(breakPaused, null);
        if (cfg.diagnostics.get()) diag.turnParkTicks++;
        // No approach here on purpose: this IS the park. The turn was refused and nothing
        // was on offer to walk to, so the target still on the field is one the module has
        // just declined to aim at — closing on it would be the body acting on a decision
        // the head did not make.
        tickCreepIntoWall(breakPaused, false);
    }

    private int depthBelowCycleTop() {
        if (mc.player == null || descent.cycleTopY() == Integer.MIN_VALUE) return 0;
        return descent.cycleTopY() - mc.player.blockPosition().getY();
    }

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
        // A Silent grind lives in MultiPlayerGameMode, not in the key: releasing keyAttack
        // alone would leave it running. releaseAndReset() releases the real key AND aborts
        // a Silent grind through the game mode — one path for both, not a second abort.
        breaker.releaseAndReset();
        if (cfg.diagnostics.get()) diag.dismountTicks++;
        return true;
    }

    private void driveStrandedEscape() {
        if (mc.player == null || mc.level == null) {
            head.driveRotation = false;
            return;
        }
        head.setSweepPath(null, null);

        AscentGovernor.Carve carve = ascent.carve();

        BlockPos scanTarget = selector.findWalkTarget();
        BlockPos areaAnchor = area.center();
        StrandedDestinationPolicy.Destination pick =
            StrandedDestinationPolicy.choose(scanTarget != null, areaAnchor != null);
        BlockPos anchor = switch (pick) {
            case SCAN_TARGET -> scanTarget;
            case ANCHOR -> areaAnchor;
            case NONE -> null;
        };
        long destId = anchor == null ? Long.MIN_VALUE : anchor.asLong();
        if (StrandedDestinationPolicy.latchClears(strandDestId, destId)) {
            strandWalkStalled = false;
            strandDestId = destId;
        }
        if (cfg.diagnostics.get()) diag.strandDestScan = pick == StrandedDestinationPolicy.Destination.SCAN_TARGET;
        double anchorDistSq = anchor == null ? 0.0
            : mc.player.distanceToSqr(Vec3.atCenterOf(anchor));
        if (anchor != null && !strandWalkStalled && checkNoProgress(anchor)) {
            strandWalkStalled = true;
        }
        StrandedExitPolicy.Exit exit = StrandedExitPolicy.exit(
            carve != null, anchor != null, anchorDistSq,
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
            breaker.releaseAndReset();
            if (cfg.usePathfinder.get() && cfg.autoWalk.get()) {
                path.handlePathfinding(anchor);
            } else {
                walker.moveToward(anchor);
            }
            return;
        }
        if (exit == StrandedExitPolicy.Exit.DIG) {
            if (state != MinerState.MINING) setState(MinerState.MINING);
            tickMining();
            return;
        }
        if (exit == StrandedExitPolicy.Exit.PARK) {
            head.driveRotation = false;
            walker.releaseAllKeys();
            breaker.releaseAndReset();
            return;
        }

        BlockPos cell = firstSolidCell(carve.landingLow(), carve.landingHigh(), carve.headroom());
        Vec3 point = cell == null ? null : scanner.visibleAimPoint(cell);
        if (point != null) {
            float minP = cfg.minPitch.get().floatValue();
            float maxP = cfg.maxPitch.get().floatValue();
            float pitch = (float) Rotations.getPitch(point);
            head.clampMaxPitch = pitch > maxP ? Math.min(90f, pitch) : maxP;
            head.clampMinPitch = pitch < minP ? Math.max(-90f, pitch) : minP;
            head.rotTargetYaw = (float) Rotations.getYaw(point);
            head.rotTargetPitch = Mth.clamp(pitch, head.clampMinPitch, head.clampMaxPitch);
            head.driveRotation = true;
        } else {
            head.driveRotation = false;
        }
        driveBreakGate(false, null);
        // Nor here: the ceiling stance owns where the body stands relative to the carve, and
        // a horizontal approach to the mining target would be a second opinion on it.
        tickCreepIntoWall(false, false);
    }

    private BlockPos firstSolidCell(BlockPos... cells) {
        for (BlockPos p : cells) {
            if (p != null && !mc.level.getBlockState(p).isAir()) return p;
        }
        return null;
    }

    private void recordAim(BlockPos aim) {
        if (!cfg.diagnostics.get() || aim == null || mc.player == null || mc.level == null) return;
        BlockPos feet = mc.player.blockPosition();
        diag.aimBlockId = BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(aim).getBlock()).toString();
        diag.aimDx = aim.getX() - feet.getX();
        diag.aimDy = aim.getY() - feet.getY();
        diag.aimDz = aim.getZ() - feet.getZ();
        diag.aimOffDeg = AimConditioningPolicy.screenAngle(
            ServerAim.yaw(mc.player.getYRot()), ServerAim.pitch(mc.player.getXRot()),
            head.rotTargetYaw, head.rotTargetPitch);
        diag.aimOwnColumn = head.ownColumn(aim);
    }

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
            cfg.silent() ? scanner.getAimHit() != null
                         : mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.BLOCK,
            cooling,
            cfg.silent());
        diag.blockedSinceBreak[blocker.ordinal()]++;
        if (cfg.diagnostics.get()) {
            diag.blocked[blocker.ordinal()]++;
            if (blocker == BreakBlocker.WHITELIST) {
                BlockPos cross = scanner.getCrosshairBlock();
                BlockPos feet = mc.player.blockPosition();
                if (cross != null && mc.level != null) {
                    diag.wlBlockId = BuiltInRegistries.BLOCK
                        .getKey(mc.level.getBlockState(cross).getBlock()).toString();
                    diag.wlDx = cross.getX() - feet.getX();
                    diag.wlDy = cross.getY() - feet.getY();
                    diag.wlDz = cross.getZ() - feet.getZ();
                    diag.wlTypes.merge(diag.wlBlockId, 1, Integer::sum);
                }
            }
        }
    }

    private void tickDigDownStance() {
        if (mc.options == null || mc.player == null) return;
        stepHop.cancel();
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);

        double fx = DigDownStancePolicy.frac(mc.player.getX());
        double fz = DigDownStancePolicy.frac(mc.player.getZ());
        if (DigDownStancePolicy.centred(fx, fz)) {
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
            SweepAimController.wrapDegrees(bearing - ServerAim.yaw(mc.player.getYRot())));
        mc.options.keyUp.setDown(s.forward());
        mc.options.keyDown.setDown(s.back());
        mc.options.keyLeft.setDown(s.strafe() < 0);
        mc.options.keyRight.setDown(s.strafe() > 0);
    }

    private boolean tickCeilingStance(boolean breakPaused) {
        if (mc.options == null || mc.player == null || mc.level == null) return false;
        boolean enabled = cfg.creepIntoWall.get()
            && !breakPaused
            && !cfg.pauseMiningWhileMoving.get();
        if (!enabled) {
            recordRoof(CeilingStancePolicy.OFF_CFG, false);
            return false;
        }
        if (ascent.carve() != null) {
            recordRoof(CeilingStancePolicy.OFF_CARVE, false);
            return false;
        }
        BlockPos goal = ceilingGoal();
        if (goal == null) {
            recordRoof(CeilingStancePolicy.OFF_NONE, false);
            return false;
        }

        stepHop.cancel();
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);

        BlockPos feet = mc.player.blockPosition();
        if (CeilingStancePolicy.underneath(goal.getX(), goal.getZ(), feet.getX(), feet.getZ())) {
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
        boolean deep = !WalkDropPolicy.mayEnter(dropAhead(bearing));
        if (deep || !StepDownPolicy.mayAdvance(groundAhead(bearing), descent.stepDwelling())) {
            walker.releaseTravelKeys();
            bodyPin.reset();
            if (deep && cfg.diagnostics.get()) diag.deepDropHolds++;
            recordRoof(CeilingStancePolicy.OFF_FOOT, false);
            return true;
        }

        WalkSteerPolicy.Steer st = WalkSteerPolicy.steer(
            SweepAimController.wrapDegrees(bearing - ServerAim.yaw(mc.player.getYRot())));
        mc.options.keyUp.setDown(st.forward());
        mc.options.keyDown.setDown(st.back());
        mc.options.keyLeft.setDown(st.strafe() < 0);
        mc.options.keyRight.setDown(st.strafe() > 0);
        recordRoof(CeilingStancePolicy.WALK, true);
        if (bodyPin.advance(true, mc.player.getX(), mc.player.getZ())) onBodyPinned(bearing);
        return true;
    }

    private void recordRoof(String word, boolean drove) {
        if (!cfg.diagnostics.get()) return;
        diag.roofState = word;
        if (drove) diag.roofTicks++;
    }

    private BlockPos ceilingGoal() {
        if (mc.player == null || mc.level == null || scanner.blocks.isEmpty()) return null;
        BlockPos feet = mc.player.blockPosition();
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        BlockPos best = null;
        double bestSq = Double.MAX_VALUE;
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
            if (dsq >= bestSq) continue;
            if (!qualifies) continue;
            best = stand;
            bestSq = dsq;
        }
        if (census) recordCeilingShelf(columns.size(), ownBlocks, altSq);
        return best;
    }

    private void recordCeilingShelf(int columns, int ownBlocks, double altSq) {
        diag.ceilingShelf(columns, ownBlocks,
            altSq == Double.MAX_VALUE ? -1.0 : Math.sqrt(altSq));
    }

    private boolean standable(BlockPos cell) {
        return !blocksTheBody(cell)
            && !blocksTheBody(cell.above())
            && blocksTheBody(cell.below());
    }

    // Were settings, frozen at the values they shipped with. The chain terms describe one
    // stroke of the head across a face; the arc describes the face itself.
    /** Half-width of the sweep face, in degrees. */
    private static final float SWEEP_ARC_DEG = 45.0f;
    /** Greatest gap, in blocks, two candidates may have and still chain into one stroke. */
    private static final double CHAIN_DISTANCE = 2.5;
    /** Whether a chain may only link blocks the tool takes off in a single hit. */
    private static final boolean CHAIN_ONE_SHOT = true;
    /** Greatest screen angle, in degrees, one chained stroke may cover. */
    private static final double CHAIN_MAX_STROKE_DEG = 90.0;

    private boolean inSweepSector(double dx, double dz) {
        float bearing = WalkSteerPolicy.bearingOf(dx, dz);
        if (!Float.isFinite(bearing)) return true;
        return Math.abs(SweepAimController.wrapDegrees(bearing - sweepFaceYaw))
            <= SWEEP_ARC_DEG;
    }

    private boolean tickStepHop() {
        if (mc.player == null || mc.level == null || mc.options == null) return false;
        if (!cfg.allowJump.get()) return false;

        BlockPos feet = mc.player.blockPosition();

        HopArc.Phase phase = stepHop.advance(mc.player.onGround(), feet.getY());
        if (phase == HopArc.Phase.FLYING) {
            driveHopKeys();
            return true;
        }
        mc.options.keyJump.setDown(false);
        if (phase == HopArc.Phase.LANDED) diag.ascClimbs++;

        AscentGovernor.Carve carve = ascent.carve();
        if (carve == null) return false;
        if (carve.ladder()) return false;
        if (!carve.step().equals(stepHopStep)) {
            stepHop.reset();
            stepHopStep = carve.step();
        }
        if (carve.remaining() > 0) return false;

        if (!ClimbPolicy.hopAllowed(stepHop.attempts())) {
            ascent.hopWrittenOff();
            return false;
        }

        if (vanillaProgressOn(targetBlock) > 0f) return false;

        ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.level, feet, travelTo(feet, carve.step()));
        if (!ClimbPolicy.climbHop(ahead.rise(), ahead.landingClear(), ahead.headroomClear(),
                mc.player.onGround(), stepHop.attempts())) {
            return false;
        }
        stepHop.takeOff(feet.getY());
        stepHopBearing = WalkSteerPolicy.bearingOf(carve.step().getX() - feet.getX(),
            carve.step().getZ() - feet.getZ());
        diag.hopTaken();
        driveHopKeys();
        return true;
    }

    private void driveHopKeys() {
        WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(
            SweepAimController.wrapDegrees(stepHopBearing - ServerAim.yaw(mc.player.getYRot())));
        mc.options.keyUp.setDown(s.forward());
        mc.options.keyDown.setDown(s.back());
        mc.options.keyLeft.setDown(s.strafe() < 0);
        mc.options.keyRight.setDown(s.strafe() > 0);
        mc.options.keySprint.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keyJump.setDown(mc.player.onGround());
    }

    private static Direction travelTo(BlockPos feet, BlockPos step) {
        int dx = step.getX() - feet.getX();
        if (dx > 0) return Direction.EAST;
        if (dx < 0) return Direction.WEST;
        return step.getZ() - feet.getZ() > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private boolean tickLadderClimb() {
        AscentGovernor.Carve carve = ascent.carve();
        if (carve == null || !carve.ladder()) return false;
        if (mc.player == null || mc.options == null) return false;

        BlockPos lad = carve.step();
        double dx = lad.getX() + 0.5 - mc.player.getX();
        double dz = lad.getZ() + 0.5 - mc.player.getZ();
        float bearing = (float) Math.toDegrees(Math.atan2(-dx, dz));
        WalkSteerPolicy.Steer out = WalkSteerPolicy.steer(
            SweepAimController.wrapDegrees(bearing - ServerAim.yaw(mc.player.getYRot())));
        mc.options.keyUp.setDown(out.forward());
        mc.options.keyDown.setDown(out.back());
        mc.options.keyLeft.setDown(out.strafe() < 0);
        mc.options.keyRight.setDown(out.strafe() > 0);
        mc.options.keySprint.setDown(false);
        mc.options.keyJump.setDown(mc.player.onClimbable());
        if (cfg.diagnostics.get()) diag.ascLadderTicks++;
        return true;
    }

    private void tickCreepIntoWall(boolean breakPaused, boolean mayApproach) {
        if (mc.options == null) return;
        if (tickStepHop()) return;

        if (tickLadderClimb()) return;

        if (mc.player != null && LadderSlidePolicy.arrest(mc.player.onClimbable(),
                mc.player.onGround(), mc.player.getDeltaMovement().y)) {
            WalkSteerPolicy.Steer out = WalkSteerPolicy.steer(
                SweepAimController.wrapDegrees(creepBearing() - ServerAim.yaw(mc.player.getYRot())));
            mc.options.keyUp.setDown(out.forward());
            mc.options.keyDown.setDown(out.back());
            mc.options.keyLeft.setDown(out.strafe() < 0);
            mc.options.keyRight.setDown(out.strafe() > 0);
            mc.options.keySprint.setDown(false);
            if (cfg.diagnostics.get()) diag.ladderArrestTicks++;
            return;
        }

        float bearing = creepBearing();
        boolean wall = cfg.creepIntoWall.get()
            && !breakPaused
            && !cfg.pauseMiningWhileMoving.get()
            && wallInFront(bearing);
        // Second drive, for the half of the job the wall creep never covered: a scattered
        // field, where there IS no wall to lean on and the body used to stand for whole
        // seconds while the head did the walking in degrees. See MiningApproachPolicy.
        float approach = wall || !mayApproach ? Float.NaN : approachBearing();
        boolean closing = !wall && Float.isFinite(approach);
        float driveBearing = closing ? approach : bearing;
        boolean paced = StepDownPolicy.mayAdvance(
            groundAhead(driveBearing), descent.stepDwelling());
        boolean shallow = WalkDropPolicy.mayEnter(dropAhead(driveBearing));
        boolean creep = (wall || closing) && paced && shallow;
        if (wall && !paced && cfg.diagnostics.get()) diag.ledgeHolds++;
        if (wall && paced && !shallow && cfg.diagnostics.get()) diag.deepDropHolds++;
        if (creep) {
            WalkSteerPolicy.Steer steer = WalkSteerPolicy.steer(
                SweepAimController.wrapDegrees(driveBearing - ServerAim.yaw(mc.player.getYRot())));
            mc.options.keyUp.setDown(steer.forward());
            mc.options.keyDown.setDown(steer.back());
            mc.options.keyLeft.setDown(steer.strafe() < 0);
            mc.options.keyRight.setDown(steer.strafe() > 0);
            mc.options.keySprint.setDown(false);
            if (cfg.diagnostics.get()) {
                diag.fwdTicks++;
                if (closing) diag.closeInTicks++;
            }
        } else {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
        }
        if (ascent.ascendNow() || committedBreakThisTick) {
            bodyPin.reset();
        } else if (mc.player != null
                && bodyPin.advance(creep, mc.player.getX(), mc.player.getZ())) {
            onBodyPinned(driveBearing);
        }
    }

    /**
     * Bearing to close on while mining, or {@code NaN} to leave the body where it stands.
     *
     * <p>The hold distance is rolled once per TARGET, not once per tick: re-rolling every
     * tick would average straight back to the nominal distance and hand back the fixed
     * geometry the roll exists to break up.
     */
    private float approachBearing() {
        if (mc.player == null || targetBlock == null) return Float.NaN;
        if (mc.options == null || cfg.pauseMiningWhileMoving.get()) return Float.NaN;
        long id = targetBlock.asLong();
        if (id != approachTargetId) {
            approachTargetId = id;
            approachHoldDist = MiningApproachPolicy.holdDist(passRandom.nextDouble());
        }
        double dx = targetBlock.getX() + 0.5 - mc.player.getX();
        double dz = targetBlock.getZ() + 0.5 - mc.player.getZ();
        if (!MiningApproachPolicy.closeIn(false, true, scanner.blocks.size(),
                Math.hypot(dx, dz), approachHoldDist)) {
            return Float.NaN;
        }
        return WalkSteerPolicy.bearingOf(dx, dz);
    }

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

        if (obstacle != null && scanner.blockSet.contains(obstacle)
                && obstacle.asLong() != pinTriedId) {
            pinTriedId = obstacle.asLong();
            pinTargetId = obstacle.asLong();
            sweepEndpointId = Long.MIN_VALUE;
            sweepChain = EMPTY_CHAIN;
            sweepStepSpeedId = Long.MIN_VALUE;
            frontDrillId = Long.MIN_VALUE;
            return;
        }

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

    private BlockPos frontObstacle(float bearingDeg) {
        if (mc.player == null || mc.level == null) return null;
        double yawRad = Math.toRadians(bearingDeg);
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        BlockPos own = mc.player.blockPosition();
        int feetY = own.getY();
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

    private void releaseCreepForward() {
        bodyPin.reset();
        stepHop.cancel();
        if (mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyJump.setDown(false);
    }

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
        double maxD = Math.min(cfg.range.get(), 4.0);
        for (double d = 0.5; d <= maxD; d += 0.5) {
            double ax = px + fx * d;
            double az = pz + fz * d;
            BlockPos feetCell = BlockPos.containing(ax, feetY, az);
            BlockPos eyeCell = BlockPos.containing(ax, eyeY, az);
            if (creepSees(feetCell, feetY) || creepSees(eyeCell, feetY)) return true;
            if (blocksTheBody(feetCell) || blocksTheBody(eyeCell)) return false;
        }
        return false;
    }

    private boolean groundAhead(float bearingDeg) {
        if (mc.player == null || mc.level == null) return true;
        double rad = Math.toRadians(bearingDeg);
        double ax = mc.player.getX() - Math.sin(rad) * StepDownPolicy.PROBE_AHEAD;
        double az = mc.player.getZ() + Math.cos(rad) * StepDownPolicy.PROBE_AHEAD;
        BlockPos cell = BlockPos.containing(ax, mc.player.getY(), az);
        if (blocksTheBody(cell)) return true;
        return blocksTheBody(cell.below());
    }

    private int dropAhead(float bearingDeg) {
        if (mc.player == null || mc.level == null) return 0;
        double rad = Math.toRadians(bearingDeg);
        double ax = mc.player.getX() - Math.sin(rad) * StepDownPolicy.PROBE_AHEAD;
        double az = mc.player.getZ() + Math.cos(rad) * StepDownPolicy.PROBE_AHEAD;
        BlockPos cell = BlockPos.containing(ax, mc.player.getY(), az);
        if (blocksTheBody(cell)) return 0;
        return dropBelow(cell);
    }

    private int dropBelow(BlockPos cell) {
        for (int d = 1; d <= WalkDropPolicy.PROBE_DEPTH; d++) {
            if (blocksTheBody(cell.below(d))) return d - 1;
        }
        return WalkDropPolicy.PROBE_DEPTH;
    }

    private boolean blocksTheBody(BlockPos pos) {
        if (mc.level == null) return false;
        var state = mc.level.getBlockState(pos);
        if (state.isAir()) return false;
        return !state.getCollisionShape(mc.level, pos).isEmpty();
    }

    private double distSqOf(SweepAimController.Candidate c) {
        return mc.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(BlockPos.of(c.id())));
    }

    private boolean breakingCommittedAim() {
        if (aimCommitId == Long.MIN_VALUE) return false;
        BlockPos cross = scanner.getCrosshairBlock();
        return cross != null && cross.asLong() == aimCommitId && scanner.wantedAt(cross);
    }

    private float arrivalDegFor(SweepAimController.Candidate c) {
        return SubCubeAimPolicy.arrivalDeg(SWEEP_ENDPOINT_REACHED_DEG,
            scanner.aimHalfExtent(BlockPos.of(c.id())), Math.sqrt(distSqOf(c)));
    }

    private SweepAimController.Candidate chainEndpoint(List<SweepAimController.Candidate> pool,
                                                       SweepChainPolicy.Step step, int feetY) {
        sweepChain = EMPTY_CHAIN;
        int n = pool.size();
        if (cfg.diagnostics.get()) diag.chainCalls++;
        if (n < 2) {
            if (cfg.diagnostics.get()) diag.chainNoPool++;
            return null;
        }

        // The chain IS the glide-and-cross model: the run is handed to the head as a
        // polyline and flown at sweep-speed, on the premise that vanilla takes each link
        // down in the tick the crosshair is on it. That premise is AimCommitPolicy
        // .crossable, so a block that fails it is not a link — flying over it pays a tick
        // of destroyProgress and throws it away, and on a face of them the same run is
        // rebuilt from the same origin every tick and nothing ever breaks. The ORIGIN is
        // held to the same rule: it is the first waypoint, crossed like any other.
        // Such a block is mined by the path built for it — with no run, the endpoint goes
        // back to SweepPassPolicy.pick, whose harvest already counts only crossable
        // corridor blocks and therefore takes the NEAREST block on a slow face, and the
        // aim commit holds it until it breaks. See SweepChainPolicy#chain.
        boolean oneShotOnly = CHAIN_ONE_SHOT;
        int[] xs = new int[n], ys = new int[n], zs = new int[n], ticks = new int[n];
        int origin = -1, originAnywhere = -1, crossable = 0;
        float nearestBody = Float.MAX_VALUE, nearestAny = Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            SweepAimController.Candidate c = pool.get(i);
            BlockPos at = BlockPos.of(c.id());
            xs[i] = at.getX();
            ys[i] = at.getY();
            zs[i] = at.getZ();
            ticks[i] = c.breakTicks();
            if (oneShotOnly && !AimCommitPolicy.crossable(c.breakTicks())) continue;
            crossable++;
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
        // Nothing the glide can take in passing, so there is no pass to fly. Censused
        // apart from `r`: that one is the chain-distance setting, this one is the tool.
        if (crossable < 2 || origin < 0) {
            if (cfg.diagnostics.get()) diag.chainNoShot++;
            return null;
        }

        int[] chain = SweepChainPolicy.chain(xs, ys, zs, oneShotOnly ? ticks : null,
            origin, step, CHAIN_DISTANCE);
        if (chain.length < 2) {
            if (cfg.diagnostics.get()) diag.chainNoRun++;
            return null;
        }

        int end = -1;
        for (int i = chain.length - 1; i >= 1; i--) {
            SweepAimController.Candidate c = pool.get(chain[i]);
            if (AimConditioningPolicy.screenAngle(head.serverYaw, head.serverPitch,
                    c.yaw(), c.pitch()) <= CHAIN_MAX_STROKE_DEG) {
                end = i;
                break;
            }
        }
        if (end < 1) {
            if (cfg.diagnostics.get()) diag.chainNoStroke++;
            return null;
        }

        long[] ids = new long[end + 1];
        sweepPathYaw = new float[end + 1];
        sweepPathPitch = new float[end + 1];
        for (int i = 0; i <= end; i++) {
            SweepAimController.Candidate c = pool.get(chain[i]);
            ids[i] = c.id();
            sweepPathYaw[i] = c.yaw();
            sweepPathPitch[i] = c.pitch();
        }
        adoptChain(ids);
        return pool.get(chain[end]);
    }

    /**
     * Take a freshly built run as the live chain, and say whether it is a NEW one.
     *
     * <p>The generation is the whole of it. {@link HeadDriver#setSweepPath} restarts the
     * walk at waypoint 0 whenever it is handed a path, and the path is handed once a tick,
     * so a chain that is rebuilt identically — which is what happens the moment the pool
     * stops emptying, i.e. on any face the tool does not one-shot — drags the head back to
     * the origin every tick and sweeps it forward again at sweep-speed. Nothing breaks,
     * because vanilla keeps progress only while the crosshair stays put; that is the
     * «активно двигает мышкой» half of the report, and it is the aim points that move,
     * never the blocks, so the identity has to be asked of the IDS.
     *
     * <p>Same chain, same generation, and the head goes on walking the run it is already
     * partway through — and rests on its endpoint once the run is walked out, which is
     * exactly what a block being ground out needs.
     */
    private void adoptChain(long[] ids) {
        if (!Arrays.equals(sweepChain, ids)) sweepChainGen++;
        sweepChain = ids;
    }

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
            float ang = AimConditioningPolicy.screenAngle(
                head.serverYaw, head.serverPitch, c.yaw(), c.pitch());
            if (ang < nearest) {
                nearest = ang;
                origin = i;
            }
        }
        if (target < 0 || target == origin) return;

        int[] route = SweepChainPolicy.chainTo(xs, ys, zs, origin, target, CHAIN_DISTANCE);
        if (route.length < 2) return;

        long[] ids = new long[route.length];
        sweepPathYaw = new float[route.length];
        sweepPathPitch = new float[route.length];
        for (int i = 0; i < route.length; i++) {
            SweepAimController.Candidate c = pool.get(route[i]);
            ids[i] = c.id();
            sweepPathYaw[i] = c.yaw();
            sweepPathPitch[i] = c.pitch();
        }
        adoptChain(ids);
        if (cfg.diagnostics.get()) {
            diag.routeFires++;
            diag.routeLinks += route.length;
        }
    }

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

    private float creepBearing() {
        if (sweepFaceValid) return sweepFaceYaw;
        return mc.player == null ? 0f : ServerAim.yaw(mc.player.getYRot());
    }

    private boolean inSweepCone(SweepAimController.Candidate c) {
        return Math.abs(SweepAimController.wrapDegrees(c.yaw() - sweepFaceYaw))
            <= SWEEP_ARC_DEG;
    }

    private static boolean isBodyLevel(long id, int feetY) {
        int by = BlockPos.of(id).getY();
        return by == feetY || by == feetY + 1;
    }

    private void tickWalking() {
        if (mc.player == null || mc.level == null) return;

        BlockPos walkTarget = selector.findWalkTarget();
        if (walkTarget == null) {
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

        nextTarget = walkTarget;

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

        if (cfg.usePathfinder.get() && cfg.autoWalk.get()) {
            long arrivedSpot = path.arrivedStandSpot(walkTarget);
            if (arrivedSpot == Long.MIN_VALUE) {
                arrivalWatch.clear();
            } else if (arrivalWatch.arrived(arrivedSpot)) {
                diag.walkBranch(WalkBranch.ARRIVED);
                giveUpWalk(walkTarget);
                return;
            }

            if (checkNoProgress(walkTarget)) {
                diag.walkBranch(WalkBranch.GIVE_UP);
                giveUpWalk(walkTarget);
                return;
            }
            path.handlePathfinding(walkTarget);
        } else {
            BlockPos standSpot = path.miningSpotFor(walkTarget);
            if (standSpot == null) {
                selector.excludeWalkColumn(walkTarget);
                walker.releaseAllKeys();
                if (mayEnterMining()) {
                    diag.walkBranch(WalkBranch.TO_MINING);
                    setState(MinerState.MINING);
                    tickMining();
                } else {
                    diag.walkBranch(WalkBranch.NO_SPOT);
                }
                return;
            }
            double spotDx = standSpot.getX() + 0.5 - mc.player.getX();
            double spotDz = standSpot.getZ() + 0.5 - mc.player.getZ();
            if (spotDx * spotDx + spotDz * spotDz <= 1.0 && mayEnterMining()) {
                walker.releaseAllKeys();
                diag.walkBranch(WalkBranch.TO_MINING);
                setState(MinerState.MINING);
                tickMining();
                return;
            }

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
            diag.walkBranch(WalkBranch.STEP);
            walker.moveToward(standSpot);
        }
    }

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

    private static final int REACH_PROBE_LIMIT = 8;

    private String reachVetoTally() {
        if (mc.player == null || scanner.blocks.isEmpty()) return null;
        Vec3 eye = mc.player.getEyePosition();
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
            if (ReachVetoPolicy.AIM.equals(veto)) veto = scanner.reachVeto(eye, nearest[i]);
            tally.merge(veto, 1, Integer::sum);
        }
        StringBuilder sb = new StringBuilder();
        tally.entrySet().stream()
            .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
            .forEach(e -> sb.append(sb.length() == 0 ? "" : " ").append(e.getKey()).append(' ').append(e.getValue()));
        return sb.length() == 0 ? null : sb.toString();
    }

    private boolean checkNoProgress(BlockPos dest) {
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

    private void tickReturning() {
        if (mc.player == null || mc.level == null) return;

        BlockPos playerPos = mc.player.blockPosition();

        if (area.contains(playerPos)) {
            setState(MinerState.IDLE);
            return;
        }

        if (selector.hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
            return;
        }

        if (returnTarget == null) {
            returnTarget = area.findReturnTarget(playerPos);
            if (returnTarget == null) {
                returnTarget = area.center();
            }
        }

        if (returnTarget == null) {
            setState(MinerState.IDLE);
            return;
        }

        if (checkNoProgress(returnTarget)) {
            setState(MinerState.IDLE);
            return;
        }

        if (cfg.usePathfinder.get() && cfg.autoWalk.get()) {
            path.handlePathfinding(returnTarget);
        } else {
            walker.moveToward(returnTarget);
        }
    }
}
