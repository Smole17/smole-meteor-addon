package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superminer.*;

import java.util.ArrayList;
import java.util.List;

public final class TargetSelector {

    public static final int LOCAL_MASS_MIN = 4;
    private static final int CRUMB_STOP_MIN = 8;
    private static final int DOOR_PROBE_LIMIT = 12;
    private static final int WALK_TARGET_CACHE_TICKS = 40;
    private static final double WALK_TARGET_RESCAN_DISTSQ = 4.0;
    /**
     * Degrees added to a candidate for each level it sits below the feet. In the same unit
     * as everything else the selector scores in, so it reads as "worth this much of a turn
     * to avoid" — the body has to stand somewhere, and a floor mined out from under it
     * costs more than the block was worth.
     */
    private static final float BELOW_FEET_DEG = 10.0f;

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final DescentGovernor descent;
    private final AscentGovernor ascent;
    private final MinerExclusions exclusions;
    private final HeadDriver head;
    private final MinerDiagnostics diag;
    private final DriftField drift;

    private BlockPos walkTargetTick = null;
    private boolean walkTargetTickValid = false;

    private boolean stuckOverrideTick = false;
    private boolean stuckOverrideValid = false;

    private boolean upperClearTick = false;
    private boolean upperClearValid = false;

    private BlockPos doorTick = null;
    private boolean doorTickValid = false;
    private int doorsOpened = 0;

    private BlockPos walkTargetCached = null;
    private int walkTargetCacheAge = 0;
    private double walkTargetCachedAtX = Double.MAX_VALUE;
    private double walkTargetCachedAtZ = Double.MAX_VALUE;
    private boolean walkTargetViable = false;
    private boolean walkTargetCachedViable = false;

    public TargetSelector(MinerSettings cfg, BlockScanner scanner, DescentGovernor descent,
                          MinerExclusions exclusions, HeadDriver head, MinerDiagnostics diag,
                          AscentGovernor ascent, DriftField drift) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.descent = descent;
        this.exclusions = exclusions;
        this.head = head;
        this.diag = diag;
        this.ascent = ascent;
        this.drift = drift;
    }

    public void reset() {
        walkTargetTick = null;
        walkTargetTickValid = false;
        stuckOverrideValid = false;
        upperClearValid = false;
        doorTick = null;
        doorTickValid = false;
        doorsOpened = 0;
        walkTargetCached = null;
        walkTargetCacheAge = 0;
        walkTargetCachedAtX = Double.MAX_VALUE;
        walkTargetCachedAtZ = Double.MAX_VALUE;
        walkTargetViable = false;
        walkTargetCachedViable = false;
    }

    public void clearWalkTargetCache() {
        walkTargetCached = null;
    }

    public void startTick() {
        walkTargetTickValid = false;
        stuckOverrideValid = false;
        upperClearValid = false;
        doorTickValid = false;
    }

    /**
     * Is there no mineable work left at the feet's own layer or above it, within {@code range}?
     *
     * <p>The permission the whole below-feet rule now hangs on. Reported 2026-08-22:
     * «SuperMiner модуль не должен копать на 7 ниже себя. он может так сделать только если на
     * том же y или выше больше нет блоков в радиусе от него.» It never reached seven down —
     * {@code range} caps at 6.0 and the eye rides 1.62 above the feet, so that block sits
     * 7.62 away and was never a candidate. It SANK there, one own-column step at a time,
     * because {@link ru.smole.addon.feature.superminer.FloorScopePolicy} treated a granted
     * descent as a blanket pass and the only thing left guarding the floor was reach.
     *
     * <p>Counted with the candidate set's own filters, deliberately — the candidate set, the
     * break gate and the body have to refuse the same blocks, and a probe that counted work
     * the sweep would never aim at is a probe that shuts the floor over nothing. Stuck-excluded
     * and ascent-spared blocks are therefore not work, which is also what keeps this from
     * wedging the miner in a pocket it has already given up on.
     *
     * <p>Compared against {@link DescentGovernor#leftoverMax()} rather than against zero: that
     * threshold drifts 0..3 with the shared drift field, and reading it here — the same
     * accessor {@code descent}'s own descent decision reads — is what keeps this call and that
     * decision agreeing on how many still-reachable blocks at or above the feet may be written
     * off before digging down. At its floor of 0 this still reproduces the reported rule
     * exactly; above it, a leftover the miner would otherwise walk back for is one the governor
     * is already willing to go down past.
     *
     * <p>Memoized per tick — {@link #stanceAllows} is asked once per scanned block, so this
     * must be one pass over the scan set per tick, not one per candidate.
     */
    public boolean upperClear() {
        if (upperClearValid) return upperClearTick;
        upperClearValid = true;
        upperClearTick = computeUpperClear();
        return upperClearTick;
    }

    private boolean computeUpperClear() {
        if (mc.player == null || mc.level == null || scanner.isEmpty()) return true;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();

        int cap = descent.leftoverMax();
        int n = 0;
        for (BlockPos pos : scanner.blocks) {
            if (pos.getY() < playerPos.getY()) continue;
            if (isStuckSkipped(pos)) continue;
            if (sparedStep(pos)) continue;
            if (reachDistSq(eyePos, pos) > rangeSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f) continue;
            if (!e.accessible) continue;
            if (scanner.visibleAimPoint(pos) == null) continue;
            if (++n > cap) return false;
        }
        return true;
    }

    public boolean walkTargetViable() {
        return walkTargetViable;
    }

    /**
     * Was a setting. How wide a group of blocks may be spread and still count as one mass
     * worth sweeping in place, in degrees — measured 2026-08-20, when a plain count held the
     * module in place at 265 degrees of head travel per block.
     */
    private static final double LOCAL_MASS_CONE_DEG = 60.0;

    /** Was a setting. How near a walk target must be before the floor stops holding. */
    private static final double WALK_BEFORE_DESCEND = 8.0;

    public boolean walkMassHoldsFloor() {
        if (mc.player == null) return false;
        double hold = WALK_BEFORE_DESCEND;
        if (hold <= 0) return false;
        BlockPos target = findWalkTarget();
        double distSq = target == null ? 0.0
            : reachDistSq(mc.player.getEyePosition(), target);
        return DigDownPolicy.walkMassHolds(
            target != null, walkTargetViable,
            mc.player.blockPosition().getY(), target == null ? 0 : target.getY(),
            distSq, hold * hold);
    }

    private boolean isNearMass(BlockPos target) {
        if (mc.player == null) return true;
        double gate = cfg.nearMassGate();
        return reachDistSq(mc.player.getEyePosition(), target) <= gate * gate;
    }
    private boolean hasLocalMass(BlockPos walkTarget) {
        if (mc.player == null || mc.level == null) return false;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double gate = cfg.nearMassGate();
        double gateSq = gate * gate;
        int minCountedY = playerPos.getY() - 1;

        FloatList yaws = new FloatList(), pitches = new FloatList();
        for (BlockPos pos : scanner.blocks) {
            if (pos.getY() < minCountedY) continue;
            Vec3 blockCenter = Vec3.atCenterOf(pos);
            if (eyePos.distanceToSqr(blockCenter) > gateSq) continue;

            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0) continue;
            if (!e.accessible) continue;
            if (!scanner.reachableFromEye(pos)) continue;

            double dx = blockCenter.x - eyePos.x, dy = blockCenter.y - eyePos.y,
                dz = blockCenter.z - eyePos.z;
            double horiz = Math.sqrt(dx * dx + dz * dz);
            yaws.add((float) (Math.toDegrees(Math.atan2(-dx, dz))));
            pitches.add((float) (-Math.toDegrees(Math.atan2(dy, horiz))));
        }
        return LocalMassPolicy.densestCluster(yaws.toArray(), pitches.toArray(),
            LOCAL_MASS_CONE_DEG) >= LOCAL_MASS_MIN;
    }

    private static final class FloatList {
        private float[] a = new float[32];
        private int n = 0;

        void add(float v) {
            if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2);
            a[n++] = v;
        }

        float[] toArray() {
            return java.util.Arrays.copyOf(a, n);
        }
    }
    private boolean isStuckSkipped(BlockPos pos) {
        return !stuckOverride() && exclusions.stuckExcluded(pos.asLong());
    }
    private boolean stuckOverride() {
        if (stuckOverrideValid) return stuckOverrideTick;
        stuckOverrideTick = computeStuckOverride();
        stuckOverrideValid = true;
        return stuckOverrideTick;
    }
    private boolean computeStuckOverride() {
        if (mc.player == null || mc.level == null || exclusions.stuckSize() == 0) return false;
        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        boolean sawExcluded = false;
        for (BlockPos pos : scanner.blocks) {
            if (reachDistSq(eyePos, pos) > rangeSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f || !e.accessible) continue;
            if (scanner.visibleAimPoint(pos) == null) continue;
            if (exclusions.stuckExcluded(pos.asLong())) { sawExcluded = true; continue; }
            return false;
        }
        return sawExcluded;
    }
    public boolean mineBeatsWalk(BlockPos reachable, BlockPos walkTarget) {
        if (reachable == null || mc.player == null) return false;
        if (walkTarget == null) return true;

        boolean upper = reachable.getY() >= mc.player.blockPosition().getY();
        if (upper) {
            if (cfg.mineMode.get() != MineMode.Sweep) return true;
            boolean near = isNearMass(walkTarget);
            boolean local = !near && hasLocalMass(walkTarget);
            if (near || local || !walkTargetViable) return true;
            int hereCluster = clusterAround(reachable);
            int thereCluster = clusterAround(walkTarget);
            if (SweepAbandonPolicy.abandon(hereCluster, thereCluster)) {
                if (cfg.diagnostics.get()) diag.walkPastReachable++;
                return false;
            }
            double reachDist = Math.sqrt(reachDistSq(mc.player.getEyePosition(), reachable));
            if (ApproachCommitPolicy.keepClosing(thereCluster, reachDist, cfg.nearMassGate())) {
                if (cfg.diagnostics.get()) diag.approachHolds++;
                return false;
            }
            return true;
        }
        boolean near = isNearMass(walkTarget);
        boolean local = !near && hasLocalMass(walkTarget);
        boolean mine = MineVsWalkPolicy.mineInPlace(true, false, true, near, local);
        if (cfg.diagnostics.get() && !mine) diag.walkPastReachable++;
        return mine;
    }
    public boolean sweepOnlyCrumbsLeft() {
        findWalkTarget();
        if (walkTargetViable) return false;
        return nearbyMineableCount() < CRUMB_STOP_MIN;
    }
    private int nearbyMineableCount() {
        if (mc.player == null) return 0;
        Vec3 eye = mc.player.getEyePosition();
        double r = cfg.range.get() * 1.5;
        double rSq = r * r;
        int n = 0;
        for (BlockPos pos : scanner.blocks) {
            if (reachDistSq(eye, pos) <= rSq && ++n >= CRUMB_STOP_MIN) {
                return n;
            }
        }
        return n;
    }
    private boolean stanceAllows(BlockPos pos, BlockPos playerPos,
                                 boolean digDownAllowed, boolean dwelling, boolean upperClear) {
        if (pos.getY() >= playerPos.getY()) return true;
        return BelowFeetPolicy.mineable(digDownAllowed,
            pos.getX() == playerPos.getX() && pos.getZ() == playerPos.getZ(),
            playerPos.getY() - pos.getY(),
            inWalkPath(pos, playerPos),
            dwelling,
            upperClear);
    }

    public boolean stanceAllows(BlockPos pos) {
        if (pos == null || mc.player == null) return true;
        BlockPos playerPos = mc.player.blockPosition();
        if (pos.getY() >= playerPos.getY()) return true;
        return stanceAllows(pos, playerPos, descent.floorAllowed(findWalkTarget()),
            descent.stepDwelling(), upperClear());
    }

    private boolean sparedStep(BlockPos pos) {
        AscentGovernor.Carve carve = ascent.carve();
        return carve != null && pos.equals(carve.step());
    }

    public List<SweepAimController.Candidate> collectAimCandidates() {
        List<SweepAimController.Candidate> candidates = new ArrayList<>();
        if (mc.player == null || mc.level == null) return candidates;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();

        BlockPos walkTarget = findWalkTarget();
        boolean descend = descent.descendNow();
        boolean digDownAllowed = descent.floorAllowed(walkTarget);
        // The BODY's pace, not the column's: this local only ever reaches
        // StepDownPolicy#mayMineFooting, through stanceAllows. The candidate set, the break
        // gate and the body have to refuse the same blocks — see BelowFeetPolicy.
        boolean dwelling = descent.stepDwelling();
        boolean upperClear = upperClear();
        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();

        int cxStuck=0, cxStance=0, cxStep=0, cxRange=0, cxGate=0,
            cxAir=0, cxHard=0, cxTool=0, cxAcc=0, cxVis=0;

        for (BlockPos pos : scanner.blocks) {
            if (isStuckSkipped(pos)) { cxStuck++; continue; }
            boolean below = pos.getY() < playerPos.getY();
            if (!stanceAllows(pos, playerPos, digDownAllowed, dwelling, upperClear)) { cxStance++; continue; }
            if (sparedStep(pos)) { cxStep++; continue; }

            Vec3 blockCenter = Vec3.atCenterOf(pos);
            double distSq = reachDistSq(eyePos, pos);
            if (outOfBreakReach(eyePos, pos, playerPos, cfg.range.get())) { cxRange++; continue; }
            if (descend && !below && distSq > nearGateSq) { cxGate++; continue; }

            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir()) { cxAir++; continue; }
            if (e.hardness < 0) { cxHard++; continue; }

            if (e.breakDelta <= 0f) { cxTool++; continue; }

            if (!e.accessible) { cxAcc++; continue; }
            Vec3 aimPoint = scanner.visibleAimPoint(pos);
            if (aimPoint == null) { cxVis++; continue; }

            // NOT e.breakTicks: that is the tool's grind model, and on a mine that takes
            // the block off the start packet it describes nothing. See BreakGrantWatch.
            int breakTicks = scanner.grantedBreakTicks(e);
            // Degrees, the same unit SweepAimController#selectBest adds the turn in, so the
            // score it minimises is the predicted ticks-per-block times the head's rate.
            // See AimCostPolicy for the measurement this is drawn from.
            float costBias = (float) AimCostPolicy.costDeg(
                breakTicks, Math.sqrt(distSq), cfg.range.get(), sweepDegPerTick());
            if (pos.getY() < playerPos.getY()) {
                costBias += (playerPos.getY() - pos.getY()) * BELOW_FEET_DEG;
            }
            // Long-horizon drift. A one-sided penalty in the same degrees selectBest already
            // scores in, bounded by drift-bias — so it can only reorder candidates that were
            // already within one budget of each other, and the ceiling arithmetic holds. The
            // direction is horizontal from the FEET, not the eye: this bends where the face
            // advances, which is a ground-plane question, and mixing the eye's height into it
            // would make the bias flap as the head pitches.
            costBias += (float) drift.biasDeg(
                pos.getX() + 0.5 - (playerPos.getX() + 0.5),
                pos.getZ() + 0.5 - (playerPos.getZ() + 0.5),
                cfg.driftBias.get());
            candidates.add(new SweepAimController.Candidate(
                pos.asLong(), head.yawTo(aimPoint, pos), head.pitchTo(aimPoint), costBias, breakTicks));
        }
        if (candidates.isEmpty()) {
            BlockPos door = breakthroughDoor();
            if (door != null) {
                Vec3 doorAim = scanner.visibleAimPoint(door);
                if (doorAim != null) {
                    candidates.add(new SweepAimController.Candidate(
                        door.asLong(), head.yawTo(doorAim, door), head.pitchTo(doorAim),
                        0f, scanner.grantedBreakTicks(
                            scanner.evalAt(mc.player.blockPosition(), door))));
                }
            }
        }
        if (candidates.isEmpty() && cfg.diagnostics.get()) {
            diag.aimxSeen = scanner.blocks.size();
            diag.aimxStuck = cxStuck;   diag.aimxStance = cxStance; diag.aimxStep = cxStep;
            diag.aimxRange = cxRange;   diag.aimxGate = cxGate;     diag.aimxAir = cxAir;
            diag.aimxHard = cxHard;     diag.aimxTool = cxTool;     diag.aimxAcc = cxAcc;
            diag.aimxVis = cxVis;       diag.aimxTicks++;
        }
        return candidates;
    }
    public boolean hasOrdinaryCandidate() {
        if (mc.player == null || mc.level == null) return false;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        boolean descend = descent.descendNow();
        boolean digDownAllowed = descent.floorAllowed(findWalkTarget());
        // The BODY's pace, not the column's: this local only ever reaches
        // StepDownPolicy#mayMineFooting, through stanceAllows. The candidate set, the break
        // gate and the body have to refuse the same blocks — see BelowFeetPolicy.
        boolean dwelling = descent.stepDwelling();
        boolean upperClear = upperClear();
        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();

        for (BlockPos pos : scanner.blocks) {
            if (isStuckSkipped(pos)) continue;
            boolean below = pos.getY() < playerPos.getY();
            if (!stanceAllows(pos, playerPos, digDownAllowed, dwelling, upperClear)) continue;
            if (sparedStep(pos)) continue;
            double distSq = reachDistSq(eyePos, pos);
            if (outOfBreakReach(eyePos, pos, playerPos, cfg.range.get())) continue;
            if (descend && !below && distSq > nearGateSq) continue;

            BlockState blockState = mc.level.getBlockState(pos);
            if (blockState.isAir() || blockState.getDestroySpeed(mc.level, pos) < 0) continue;
            if (blockState.getDestroyProgress(mc.player, mc.level, pos) <= 0f) continue;
            if (!BlockScanner.isBlockAccessible(playerPos, pos)) continue;
            if (scanner.visibleAimPoint(pos) == null) continue;

            return true;
        }
        return false;
    }

    public boolean hasMineableCandidate() {
        return hasOrdinaryCandidate() || breakthroughDoor() != null;
    }

    public BlockPos breakthroughDoor() {
        if (doorTickValid) return doorTick;
        doorTickValid = true;
        doorTick = computeBreakthroughDoor();
        return doorTick;
    }

    public BlockPos committedDoor() {
        return doorTickValid ? doorTick : null;
    }

    public int doorsOpened() {
        return doorsOpened;
    }

    public void onDoorBroke() {
        doorsOpened = BreakthroughPolicy.afterDoorBroke(doorsOpened);
    }

    public void onGenuineBreak() {
        doorsOpened = BreakthroughPolicy.afterGenuineBreak();
    }

    private BlockPos computeBreakthroughDoor() {
        if (mc.player == null || mc.level == null) return null;
        if (!BreakthroughPolicy.mayOpen(true, doorsOpened)) return null;
        if (hasOrdinaryCandidate()) return null;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        boolean descend = descent.descendNow();
        boolean digDownAllowed = descent.floorAllowed(findWalkTarget());
        // The BODY's pace, not the column's: this local only ever reaches
        // StepDownPolicy#mayMineFooting, through stanceAllows. The candidate set, the break
        // gate and the body have to refuse the same blocks — see BelowFeetPolicy.
        boolean dwelling = descent.stepDwelling();
        boolean upperClear = upperClear();
        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();
        int probed = 0;

        for (BlockPos pos : scanner.blocks) {
            if (probed >= DOOR_PROBE_LIMIT) break;
            if (isStuckSkipped(pos)) continue;
            if (!stanceAllows(pos, playerPos, digDownAllowed, dwelling, upperClear)) continue;
            double distSq = reachDistSq(eyePos, pos);
            if (outOfBreakReach(eyePos, pos, playerPos, cfg.range.get())) continue;
            if (descend && pos.getY() >= playerPos.getY() && distSq > nearGateSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f || !e.accessible) continue;
            if (scanner.visibleAimPoint(pos) != null) continue;

            probed++;
            BlockPos door = scanner.findOccluder(eyePos, pos);
            if (door != null && doorWorkable(door, playerPos, eyePos, rangeSq,
                                             digDownAllowed, dwelling)) {
                return door;
            }
        }
        return null;
    }

    private boolean doorWorkable(BlockPos door, BlockPos playerPos, Vec3 eyePos,
                                 double rangeSq, boolean digDownAllowed, boolean dwelling) {
        if (exclusions.stuckExcluded(door.asLong())) return false;
        if (!scanner.insideArea(door)) return false;
        if (reachDistSq(eyePos, door) > rangeSq) return false;
        BlockEval e = scanner.evalAt(playerPos, door);
        if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f || !e.accessible) return false;
        if (!stanceAllows(door, playerPos, digDownAllowed, dwelling, upperClear())) return false;
        if (sparedStep(door)) return false;
        return scanner.visibleAimPoint(door) != null;
    }
    public String candidateVeto(BlockPos pos) {
        if (pos == null) return "nopos";
        if (mc.player == null || mc.level == null) return "noworld";

        BlockPos playerPos = mc.player.blockPosition();
        if (isStuckSkipped(pos)) return "stuck";
        if (sparedStep(pos)) return "step";

        boolean below = pos.getY() < playerPos.getY();
        if (below && !FloorScopePolicy.mineable(descent.floorAllowed(findWalkTarget()),
                pos.getX() == playerPos.getX() && pos.getZ() == playerPos.getZ(),
                playerPos.getY() - pos.getY(), upperClear())) return "floor";
        if (below && !StepDownPolicy.mayMineFooting(inWalkPath(pos, playerPos), descent.stepDwelling()))
            return "path";

        double distSq = reachDistSq(mc.player.getEyePosition(), pos);
        if (distSq > cfg.range.get() * cfg.range.get()) return "range";
        // Inside the box, outside every path that could break it: the shell with no
        // one-shot. Named apart from "range" because the body can fix it by stepping
        // closer, where a true out-of-range block needs the walker.
        if (outOfBreakReach(mc.player.getEyePosition(), pos, playerPos, cfg.range.get()))
            return "shell";

        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();
        if (descent.descendNow() && !below && distSq > nearGateSq) return "descend";

        BlockState state = mc.level.getBlockState(pos);
        if (state.isAir()) return "air";
        if (state.getDestroySpeed(mc.level, pos) < 0) return "unbreakable";
        if (state.getDestroyProgress(mc.player, mc.level, pos) <= 0f) return "tool";
        if (!BlockScanner.isBlockAccessible(playerPos, pos)) return "access";
        if (scanner.visibleAimPoint(pos) == null) return "aim";
        return "-";
    }

    private boolean inWalkPath(BlockPos pos, BlockPos playerPos) {
        if (mc.player == null) return false;
        if (playerPos.getY() - pos.getY() != 1) return false;
        double dx = pos.getX() + 0.5 - mc.player.getX();
        double dz = pos.getZ() + 0.5 - mc.player.getZ();
        double yawRad = Math.toRadians(ServerAim.yaw(mc.player.getYRot()));
        double forward = dx * -Math.sin(yawRad) + dz * Math.cos(yawRad);
        return StepDownPolicy.inPath(forward, Math.sqrt(dx * dx + dz * dz));
    }

    public String reachableVeto(BlockPos pos) {
        if (pos == null) return "nopos";
        if (mc.player == null || mc.level == null) return "noworld";

        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        double distSq = mc.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos));
        boolean upper = pos.getY() >= playerPos.getY();
        boolean descend = descent.descendNow();
        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();
        boolean airborne = !LadderSlidePolicy.minesAtFullSpeed(mc.player.onClimbable(),
            mc.player.onGround(), mc.player.getDeltaMovement().y);

        BlockEval e = scanner.evalAt(playerPos, pos);
        return ReachVetoPolicy.veto(
            isStuckSkipped(pos),
            distSq > rangeSq,
            descend && upper && distSq > nearGateSq,
            e.state.isAir(),
            e.hardness < 0,
            airborne && e.breakDelta < 1.0F,
            !e.accessible,
            !scanner.reachableFromEye(pos));
    }

    public BlockPos findBestReachableBlock() {
        return findBestReachableBlock(true);
    }
    public BlockPos findBestReachableBlock(boolean gateAirborne) {
        if (mc.player == null || mc.level == null || scanner.blocks.isEmpty()) return null;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        boolean airborne = gateAirborne && !LadderSlidePolicy.minesAtFullSpeed(
            mc.player.onClimbable(), mc.player.onGround(), mc.player.getDeltaMovement().y);

        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        boolean bestIsUpper = false;
        boolean descend = descent.descendNow();
        double nearGateSq = descend ? cfg.nearMassGate() * cfg.nearMassGate() : 0.0;

        for (BlockPos pos : scanner.blocks) {
            if (isStuckSkipped(pos)) continue;
            boolean upper = pos.getY() >= playerPos.getY();
            if (bestIsUpper && !upper) continue;

            Vec3 blockCenter = Vec3.atCenterOf(pos);
            double distSq = eyePos.distanceToSqr(blockCenter);
            if (distSq > rangeSq) continue;
            if (descend && upper && distSq > nearGateSq) continue;
            if (upper == bestIsUpper && distSq >= bestDistSq) continue;

            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir()) continue;
            if (e.hardness < 0) continue;

            if (airborne && e.breakDelta < 1.0F) continue;

            if (!e.accessible) continue;
            if (!scanner.reachableFromEye(pos)) continue;

            best = pos;
            bestDistSq = distSq;
            bestIsUpper = upper;
        }

        return best;
    }
    public BlockPos findWalkTarget() {
        if (walkTargetTickValid) return walkTargetTick;
        walkTargetTick = computeWalkTarget();
        walkTargetTickValid = true;
        return walkTargetTick;
    }
    private BlockPos computeWalkTarget() {
        if (mc.player == null || scanner.blocks.isEmpty()) return null;

        boolean movedSinceCache = walkTargetCachedAtX != Double.MAX_VALUE
            && mc.player.distanceToSqr(walkTargetCachedAtX, mc.player.getY(), walkTargetCachedAtZ)
               > WALK_TARGET_RESCAN_DISTSQ;
        if (walkTargetCached != null
            && ++walkTargetCacheAge <= WALK_TARGET_CACHE_TICKS
            && !movedSinceCache
            && scanner.contains(walkTargetCached)
            && !exclusions.walkExcluded(walkTargetCached.asLong())) {
            walkTargetViable = walkTargetCachedViable;
            return walkTargetCached;
        }
        walkTargetCacheAge = 0;
        walkTargetCached = null;
        walkTargetCachedAtX = mc.player.getX();
        walkTargetCachedAtZ = mc.player.getZ();

        BlockPos best = scanWalkTarget();

        if (exclusions.tryStarvationClear(best == null)) {
            best = scanWalkTarget();
        }

        walkTargetCached = best;
        walkTargetCachedViable = walkTargetViable;
        return best;
    }
    private BlockPos scanWalkTarget() {
        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        BlockPos bestNoJump = null;
        double bestNoJumpScore = -Double.MAX_VALUE;
        BlockPos fallback = null;
        double fallbackScore = -Double.MAX_VALUE;
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        BlockPos[] topPos = new BlockPos[TOP_N];
        double[] topScore = new double[TOP_N];
        java.util.Arrays.fill(topScore, -Double.MAX_VALUE);

        int seen = 0, buried = 0, walkExcl = 0, stuckExcl = 0, viable = 0;

        for (BlockPos pos : scanner.blocks) {
            seen++;
            if (exclusions.walkExcluded(pos.asLong())) { walkExcl++; continue; }
            if (exclusions.stuckExcluded(pos.asLong())) { stuckExcl++; continue; }
            if (!hasAirNeighbor(pos)) { buried++; continue; }

            int cluster = 0;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        probe.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                        if (scanner.contains(probe)) cluster++;
                    }
                }
            }
            double dist = Math.sqrt(eyePos.distanceToSqr(Vec3.atCenterOf(pos)));
            double score = WalkTargetPolicy.score(cluster, dist);
            if (pos.getY() < playerPos.getY()) {
                score -= (playerPos.getY() - pos.getY()) * 1.5;
            } else if (pos.getY() > playerPos.getY() + 2) {
                score -= (pos.getY() - playerPos.getY() - 2) * 2.0;
            }

            if (score > fallbackScore) {
                fallbackScore = score;
                fallback = pos;
            }
            if (WalkTargetPolicy.viable(cluster)) {
                viable++;
                if (score > topScore[TOP_N - 1]) {
                    int at = TOP_N - 1;
                    while (at > 0 && score > topScore[at - 1]) {
                        topScore[at] = topScore[at - 1];
                        topPos[at] = topPos[at - 1];
                        at--;
                    }
                    topScore[at] = score;
                    topPos[at] = pos.immutable();
                }
                if (score > bestScore) {
                    bestScore = score;
                    best = pos;
                }
                if (pos.getY() <= playerPos.getY() && score > bestNoJumpScore) {
                    bestNoJumpScore = score;
                    bestNoJump = pos;
                }
            }
        }

        if (cfg.diagnostics.get()) {
            diag.wtScanned = seen;
            diag.wtBuried = buried;
            diag.wtWalkExcluded = walkExcl;
            diag.wtStuckExcluded = stuckExcl;
            diag.wtViable = viable;
        }

        int reachProbed = 0, reachFailed = 0, holeyTargets = 0;
        double bestAdjusted = -Double.MAX_VALUE;
        BlockPos bestByReach = null;
        for (int i = 0; i < TOP_N; i++) {
            if (topPos[i] == null) continue;
            reachProbed++;
            BlockPos spot = standSpotBeside(topPos[i]);
            boolean stands = spot != null;
            if (!stands) reachFailed++;
            int holes = holesAround(spot);
            if (holes > 0) holeyTargets++;
            double adjusted = WalkReachPolicy.adjust(topScore[i], stands)
                - WalkDropPolicy.penalty(holes, HOLE_PROBE_COLUMNS);
            if (adjusted > bestAdjusted) {
                bestAdjusted = adjusted;
                bestByReach = topPos[i];
            }
        }
        if (bestByReach != null) {
            best = bestByReach;
            bestScore = bestAdjusted;
        }
        if (cfg.diagnostics.get()) {
            diag.wtReachProbed = reachProbed;
            diag.wtReachFailed = reachFailed;
            diag.wtHoley = holeyTargets;
        }

        walkTargetViable = best != null;
        if (best == null) return fallback;

        if (!cfg.allowJump.get() && bestNoJump != null && bestNoJumpScore >= bestScore - 4.0) {
            best = bestNoJump;
        }
        return best;
    }
    private int clusterAround(BlockPos pos) {
        if (pos == null) return 0;
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        int n = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    probe.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                    if (scanner.contains(probe)) n++;
                }
            }
        }
        return n;
    }
    private static final int TOP_N = 6;

    private static final int HOLE_PROBE_COLUMNS = 8;

    private BlockPos standSpotBeside(BlockPos pos) {
        if (mc.level == null) return pos;
        BlockPos.MutableBlockPos feet = new BlockPos.MutableBlockPos();
        for (Direction d : Direction.Plane.HORIZONTAL) {
            for (int dy = 0; dy <= 1; dy++) {
                feet.set(pos.getX() + d.getStepX(), pos.getY() + dy, pos.getZ() + d.getStepZ());
                boolean feetFree = mc.level.getBlockState(feet).isAir();
                boolean headFree = mc.level.getBlockState(feet.above()).isAir();
                boolean floor = !mc.level.getBlockState(feet.below()).isAir();
                if (WalkReachPolicy.standable(feetFree, headFree, floor)) return feet.immutable();
            }
        }
        return null;
    }

    private int holesAround(BlockPos standSpot) {
        if (mc.level == null || standSpot == null) return 0;
        int holes = 0;
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                probe.set(standSpot.getX() + dx, standSpot.getY(), standSpot.getZ() + dz);
                if (!mc.level.getBlockState(probe).isAir()) continue;
                int drop = 0;
                for (int d = 1; d <= WalkDropPolicy.PROBE_DEPTH; d++) {
                    probe.set(standSpot.getX() + dx, standSpot.getY() - d, standSpot.getZ() + dz);
                    if (!mc.level.getBlockState(probe).isAir()) break;
                    drop = d;
                }
                if (!WalkDropPolicy.mayEnter(drop)) holes++;
            }
        }
        return holes;
    }

    /**
     * Whether NO path can break this block from where the body stands — the question the
     * candidate pool has to ask, and the one it was not asking. See
     * {@link BlockReachPolicy#breakable} for why there are two reaches and what the shell
     * between them costs when neither path can work it.
     *
     * <p>The aim distance is MEASURED off {@code visibleAimPoint} rather than modelled,
     * because that is the very point the ray will be cast at — and on a sub-cube shape the
     * scanner offers the shape's own centre, which the analytic face model does not know
     * about. Note that {@code findVisibleAimPoint} PREFERS an in-range point and falls back
     * to an out-of-range one rather than refusing (kept from 1656dd9), so a non-null point
     * is only proof the crosshair can hold the block once its distance is checked.
     */
    private boolean outOfBreakReach(Vec3 eye, BlockPos pos, BlockPos playerPos, double range) {
        double rangeSq = range * range;
        // Cheapest first, and it is also the gate that rejects most of a search-range sphere:
        // outside the box no path reaches, and neither the raycast nor the eval is paid for.
        double nearestSq = reachDistSq(eye, pos);
        if (nearestSq > rangeSq) return true;
        // Still cheap, and true for the overwhelming majority of blocks inside the box: the
        // modelled aim point is never nearer than the real one on a full cube, so clearing
        // range on the model settles it without touching the world.
        if (BlockReachPolicy.aimDistSq(eye.x, eye.y, eye.z,
                pos.getX(), pos.getY(), pos.getZ()) <= rangeSq) return false;
        // Only now, and only for the thin shell: ask the world for the point the ray will
        // really be cast at. On a sub-cube shape the scanner offers the shape's own centre,
        // which the face model above does not know about, so the model alone would refuse a
        // slab the crosshair can hold. findVisibleAimPoint PREFERS an in-range point and
        // falls back to an out-of-range one rather than refusing (kept from 1656dd9), so a
        // non-null point is proof of nothing until its distance is checked.
        Vec3 aimPoint = scanner.visibleAimPoint(pos);
        if (aimPoint != null && eye.distanceToSqr(aimPoint) <= rangeSq) return false;
        // The shell proper. The named break is the only path left, so ask it its own
        // question: breakDelta >= 1 is the same one-shot test PositionBreaker applies before
        // it will name anything.
        return !cfg.packetBreak.get() || scanner.evalAt(playerPos, pos).breakDelta < 1.0f;
    }

    /**
     * What one tick of the mining glide is worth, in degrees — the price of a tick.
     *
     * <p>Not {@code sweep-speed / 20}: {@code max-turn-speed} caps the cruise and a stroke
     * is a bell, so the head delivers a third of the setting. Pricing a tick at 45 degrees
     * when it buys 10 makes every candidate look equally close.
     */
    private double sweepDegPerTick() {
        return AimCostPolicy.headDegPerTick(cfg.sweepSpeed.get(), cfg.maxTurnSpeed.get());
    }

    private double reachDistSq(Vec3 eye, BlockPos pos) {
        return BlockReachPolicy.nearestDistSq(eye.x, eye.y, eye.z,
            pos.getX(), pos.getY(), pos.getZ());
    }

    private boolean hasAirNeighbor(BlockPos pos) {
        if (mc.level == null) return true;
        for (Direction d : Direction.values()) {
            if (mc.level.getBlockState(pos.relative(d)).isAir()) return true;
        }
        return false;
    }
    public BlockPos findNextTarget(BlockPos targetBlock) {
        BlockPos nextTarget = null;
        if (mc.player == null || mc.level == null || targetBlock == null) return null;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        double bestDistSq = Double.MAX_VALUE;

        for (BlockPos pos : scanner.blocks) {
            if (pos.equals(targetBlock)) continue;

            Vec3 blockCenter = Vec3.atCenterOf(pos);
            double distSq = eyePos.distanceToSqr(blockCenter);
            if (distSq > rangeSq || distSq >= bestDistSq) continue;

            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0) continue;
            if (!e.accessible) continue;
            if (!scanner.reachableFromEye(pos)) continue;

            nextTarget = pos;
            bestDistSq = distSq;
        }
        return nextTarget;
    }
    public void excludeStuckAim(BlockPos pos) {
        exclusions.excludeStuck(pos.asLong());
    }

    public void excludeWalkColumn(BlockPos target) {
        exclusions.excludeWalk(target.asLong());
        for (BlockPos pos : scanner.blocks) {
            if (pos.getX() == target.getX() && pos.getZ() == target.getZ() && pos.getY() > target.getY()) {
                exclusions.excludeWalk(pos.asLong());
            }
        }
        walkTargetTickValid = false;
    }
    public void excludeWalkCluster(BlockPos center) {
        exclusions.excludeWalk(center.asLong());
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    p.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (scanner.contains(p)) exclusions.excludeWalk(p.asLong());
                }
            }
        }
        walkTargetTickValid = false;
    }
}
