package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.superminer.DirectRepositionPolicy;
import ru.smole.addon.feature.superminer.WalkDropPolicy;
import ru.smole.addon.feature.superminer.TravelGaitPolicy;
import ru.smole.addon.feature.superminer.WalkBranch;
import ru.smole.addon.pathfinder.*;

import java.util.List;
import java.util.function.BooleanSupplier;

public final class PathPilot {

    private static final int PATHFIND_MAX_ITERATIONS = 5000;
    private static final int MAX_FALL_HEIGHT = WalkDropPolicy.MAX_WALK_DROP;
    private static final int MAX_PATH_FAILURES = 3;
    private static final double MINING_DISTANCE = 1.0;
    private static final double DIRECT_REPOSITION_MAX = 3.0;
    private static final double DIRECT_REPOSITION_MAX_SQ =
        DIRECT_REPOSITION_MAX * DIRECT_REPOSITION_MAX;

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final Walker walker;
    private final HeadDriver head;
    private final MinerDiagnostics diag;
    private TargetSelector selector;
    private BooleanSupplier walking = () -> false;

    private AStarPathfinder pathfinder;
    public PathExecutor pathExecutor;
    public PathfindingService pathService;
    public int pathFailures = 0;
    public int pathCooldown = 0;
    public BlockPos lastRequestedTarget = null;
    private boolean brokeNearPath = false;

    private BlockPos standSpotTarget = null;
    private BlockPos standSpotCache = null;

    public PathPilot(MinerSettings cfg, BlockScanner scanner, Walker walker,
                     HeadDriver head, MinerDiagnostics diag) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.walker = walker;
        this.head = head;
        this.diag = diag;
    }

    public void wire(TargetSelector selector, BooleanSupplier walking) {
        this.selector = selector;
        this.walking = walking;
    }

    public void reset() {
        pathfinder = new AStarPathfinder(
            PATHFIND_MAX_ITERATIONS,
            MAX_FALL_HEIGHT,
            true,
            cfg.allowJump.get()
        );
        pathExecutor = new PathExecutor();
        pathExecutor.setAllowJump(cfg.allowJump.get());
        pathService = new PathfindingService();
        pathFailures = 0;
        pathCooldown = 0;
        lastRequestedTarget = null;
        brokeNearPath = false;
        standSpotTarget = null;
        standSpotCache = null;
    }

    public void shutdown() {
        if (pathfinder != null) pathfinder.stop();
        if (pathService != null) {
            pathService.requestStop();
            pathService.shutdown();
            pathService = null;
        }
        if (pathExecutor != null) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }
    }

    public boolean pathActive() {
        return pathExecutor != null && pathExecutor.isActive();
    }

    public void onBlockBrokeNear(BlockPos broke) {
        if (!pathActive()) return;
        List<BlockPos> rem = pathExecutor.getRemainingPath();
        if (rem == null) return;
        for (BlockPos wp : rem) {
            if (Math.abs(wp.getX() - broke.getX()) <= 1
                    && Math.abs(wp.getY() - broke.getY()) <= 1
                    && Math.abs(wp.getZ() - broke.getZ()) <= 1) {
                brokeNearPath = true;
                return;
            }
        }
    }

    private boolean consumeBrokeNearPathFlag() {
        boolean b = brokeNearPath;
        brokeNearPath = false;
        return b;
    }
    public void handlePathfinding(BlockPos target) {
        if (mc.player == null) return;

        if (tryDirectReposition(target)) {
            diag.walkBranch(WalkBranch.DIRECT);
            return;
        }

        if (pathCooldown > 0) {
            pathCooldown--;
            diag.walkBranch(WalkBranch.COOLDOWN);
            if (pathExecutor != null && pathExecutor.isActive()) {
                PathExecutor.MovementInput input = pathExecutor.tick();
                applyPathfindingMovement(input);
            } else {
                walker.moveToward(target);
            }
            return;
        }

        if (pathFailures >= MAX_PATH_FAILURES) {
            diag.walkBranch(WalkBranch.CREEP);
            walker.moveToward(target);
            pathCooldown = Math.min(10 * (1 << pathFailures), 80);
            pathFailures = 0;
            return;
        }

        boolean stuck = pathExecutor != null && pathExecutor.isActive() && pathExecutor.isStuck();
        if (stuck) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
            pathFailures++;
            pathCooldown = 10;
            diag.walkBranch(WalkBranch.GIVE_UP);
            return;
        }

        boolean targetChanged = PathReuse.targetChanged(lastRequestedTarget, target);
        boolean noActivePath = pathExecutor == null || !pathExecutor.isActive();
        boolean brokeNearPath = consumeBrokeNearPathFlag();

        if (targetChanged) {
            pathFailures = 0;
            if (pathService != null) {
                pathService.bumpGeneration();
                pathService.requestStop();
            }
        }

        if (PathReuse.shouldRecompute(targetChanged, brokeNearPath, stuck, noActivePath)) {
            calculatePath(target);
        }

        if (pathExecutor != null && pathExecutor.isActive()) {
            diag.walkBranch(WalkBranch.PATH);
            PathExecutor.MovementInput input = pathExecutor.tick();
            applyPathfindingMovement(input);
        } else {
            diag.walkBranch(WalkBranch.CREEP);
            walker.moveToward(target);
        }
    }
    public long arrivedStandSpot(BlockPos target) {
        if (mc.player == null || mc.level == null || target == null) return Long.MIN_VALUE;

        double tdx = target.getX() + 0.5 - mc.player.getX();
        double tdz = target.getZ() + 0.5 - mc.player.getZ();
        double preGate = cfg.range.get() + 2.0;
        if (tdx * tdx + tdz * tdz > preGate * preGate) return Long.MIN_VALUE;

        BlockPos spot = miningSpotFor(target);
        if (spot == null) return Long.MIN_VALUE;

        double sdx = spot.getX() + 0.5 - mc.player.getX();
        double sdz = spot.getZ() + 0.5 - mc.player.getZ();
        double arrived = Walker.ARRIVED_HORIZ_DIST;
        if (sdx * sdx + sdz * sdz >= arrived * arrived) return Long.MIN_VALUE;
        return spot.asLong();
    }

    private boolean tryDirectReposition(BlockPos target) {
        if (mc.player == null || mc.level == null) return false;
        if (!walking.getAsBoolean()) return false;

        double tdx = target.getX() + 0.5 - mc.player.getX();
        double tdz = target.getZ() + 0.5 - mc.player.getZ();
        double preGate = cfg.range.get() + 2.0;
        if (tdx * tdx + tdz * tdz > preGate * preGate) return false;

        BlockPos spot = miningSpotFor(target);
        if (spot == null) return false;

        BlockPos playerPos = mc.player.blockPosition();
        double sdx = spot.getX() + 0.5 - mc.player.getX();
        double sdz = spot.getZ() + 0.5 - mc.player.getZ();
        double spotHorizSq = sdx * sdx + sdz * sdz;
        if (!DirectRepositionPolicy.isTrivial(playerPos.getY(), spot.getY(),
                spotHorizSq, DIRECT_REPOSITION_MAX_SQ)) {
            return false;
        }

        if (!directCorridorClear(playerPos, spot)) return false;

        if (pathExecutor != null && pathExecutor.isActive()) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }
        lastRequestedTarget = null;
        walker.moveToward(spot);
        return true;
    }
    private boolean directCorridorClear(BlockPos from, BlockPos to) {
        if (mc.level == null) return false;
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        if (steps == 0) return true;
        int bodyY = Math.max(from.getY(), to.getY());
        for (int i = 1; i <= steps; i++) {
            int cx = from.getX() + Math.round((float) dx * i / steps);
            int cz = from.getZ() + Math.round((float) dz * i / steps);
            BlockPos feet = new BlockPos(cx, bodyY, cz);
            if (!MovementHelper.canWalkThrough(mc.level, feet)) return false;
            if (!MovementHelper.canWalkThrough(mc.level, feet.above())) return false;
            if (!WalkDropPolicy.mayEnter(dropBelow(feet))) return false;
        }
        return true;
    }

    private int dropBelow(BlockPos cell) {
        for (int d = 1; d <= WalkDropPolicy.PROBE_DEPTH; d++) {
            if (!MovementHelper.canWalkThrough(mc.level, cell.below(d))) return d - 1;
        }
        return WalkDropPolicy.PROBE_DEPTH;
    }
    private void calculatePath(BlockPos target) {
        if (mc.player == null || mc.level == null || pathfinder == null || pathService == null) return;
        if (pathService.isBusy()) return;

        BlockPos playerPos = mc.player.blockPosition();
        Vec3 eyePos = mc.player.getEyePosition();

        BlockPos cachedSpot = standSpotTarget != null && standSpotTarget.equals(target) ? standSpotCache : null;
        if (cachedSpot != null && playerPos.distSqr(cachedSpot) < 2
                && eyePos.distanceToSqr(Vec3.atCenterOf(target)) <= cfg.range.get() * cfg.range.get()
                && scanner.reachableFromEye(target)) {
            pathFailures = 0;
            return;
        }

        ChunkSnapshot snap = ChunkSnapshot.capture((ClientLevel) mc.level, playerPos, pathfindChunkRadius());
        double rangeVal = cfg.range.get();
        double miningDistanceVal = MINING_DISTANCE;
        int gen = pathService.bumpGeneration();
        final BlockPos fTarget = target, fPlayer = playerPos;
        final Vec3 fEye = eyePos;

        lastRequestedTarget = target;

        pathService.submit(() -> {
            try {
                BlockStateAccessor a = new BlockStateAccessor(snap);
                WorldPathAccess access = new WorldPathAccess(a);
                BlockPos spot = findMiningPosition(a, access, fPlayer, fEye, fTarget, rangeVal, miningDistanceVal);
                if (spot == null) spot = findNearestSafePosition(access, fPlayer, fTarget);
                final BlockPos fSpot = spot;
                List<BlockPos> path = (spot == null) ? null
                    : pathfinder.findPath(access, fPlayer, spot, pathService::isStopRequested);
                final List<BlockPos> fPath = path != null ? pathfinder.smoothPath(access, path) : path;
                mc.execute(() -> applyPathResult(gen, fTarget, fSpot, fPath));
            } catch (Throwable t) {
                SmoleAddon.LOG.error("SuperMiner off-thread path computation failed", t);
            }
        });
    }
    private void applyPathResult(int gen, BlockPos target, BlockPos spot, List<BlockPos> path) {
        if (pathService == null || !pathService.isCurrent(gen)) return;
        if (pathExecutor == null) return;

        if (spot == null) {
            selector.excludeWalkCluster(target);
            pathCooldown = 10;
            return;
        }

        if (path != null && !path.isEmpty()) {
            standSpotTarget = target;
            standSpotCache = spot;
            pathExecutor.setPath(path);
            pathFailures = 0;
            pathCooldown = 3;
        } else {
            pathFailures++;
            pathCooldown = 10;
        }
    }
    private int pathfindChunkRadius() {
        return Math.max(2, (int) Math.ceil((cfg.searchRange.get() + 16) / 16.0));
    }
    private void applyPathfindingMovement(PathExecutor.MovementInput input) {
        if (mc.options == null || mc.player == null) return;

        PathExecutor.MovementInput adjusted = new PathExecutor.MovementInput();
        adjusted.forward = input.forward;
        adjusted.back = input.back;
        adjusted.strafe = input.strafe;
        TravelGaitPolicy.Gait gait = walker.travelGait(input.distToDestination, input.steerErrorDeg);
        adjusted.jump = (cfg.allowJump.get() && input.jump) || gait.jump();
        adjusted.sprint = input.forward && gait.sprint();
        pathExecutor.applyMovement(adjusted);

        if (diag.enabled()) {
            if (input.hopTaken) diag.hopTaken();
            if (input.hopRefused) diag.hopRefused(faceAhead(input.steerErrorDeg));
        }

        if (pathExecutor.isActive()) {
            head.turnTowardWalk(input.predictedYaw, input.targetTopY, input.horizontalDist,
                           input.distToDestination);
        }

        if (cfg.useSneak.get()) {
            mc.options.keyShift.setDown(!adjusted.jump && mc.player.onGround());
        }
    }
    private BlockPos faceAhead(float steerErrorDeg) {
        if (mc.player == null) return null;
        return mc.player.blockPosition()
            .relative(Direction.fromYRot(ServerAim.yaw(mc.player.getYRot()) + steerErrorDeg));
    }

    private BlockPos findMiningPosition(BlockPos target) {
        if (mc.level == null || mc.player == null) return null;

        double targetDistance = MINING_DISTANCE;
        double maxRange = cfg.range.get() - 0.3;
        double maxRangeSq = maxRange * maxRange;
        BlockPos playerPos = mc.player.blockPosition();

        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        int searchRadius = Math.max((int) Math.ceil(targetDistance) + 2, (int) Math.ceil(maxRange));
        Vec3 targetCenter = Vec3.atCenterOf(target);
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();

        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                int hSq = dx * dx + dz * dz;
                if (hSq > maxRangeSq) continue;
                for (int dy = -4; dy <= 2; dy++) {
                    double distSq = hSq + (double) dy * dy;
                    if (distSq > maxRangeSq || distSq < 0.25) continue;
                    double distToTarget = Math.sqrt(distSq);

                    int ddx = tx + dx - px, ddy = ty + dy - py, ddz = tz + dz - pz;
                    double playerDistSq = (double) ddx * ddx + (double) ddy * ddy + (double) ddz * ddz;
                    double distanceDiff = Math.abs(distToTarget - targetDistance);
                    double score = distanceDiff * 10.0 + Math.sqrt(playerDistSq) * 0.5 + Math.abs(ddy) * 3.0;
                    if (score >= bestScore) continue;

                    BlockPos pos = target.offset(dx, dy, dz);
                    if (!BlockScanner.isBlockAccessible(pos, target)) continue;
                    if (!MovementHelper.isSafeToStandAt(mc.level, pos)) continue;

                    Vec3 potentialEyePos = new Vec3(pos.getX() + 0.5, pos.getY() + 1.62, pos.getZ() + 0.5);
                    if (!scanner.isBlockReachable(potentialEyePos, targetCenter)) continue;

                    bestScore = score;
                    bestPos = pos;
                    if (distanceDiff < 0.3 && playerDistSq < 4) return bestPos;
                }
            }
        }
        return bestPos;
    }
    private static BlockPos findMiningPosition(BlockStateAccessor a, WorldPathAccess access,
                                        BlockPos playerPos, Vec3 eyePos, BlockPos target,
                                        double range, double miningDistance) {
        double targetDistance = miningDistance;
        double maxRange = range - 0.3;
        double maxRangeSq = maxRange * maxRange;

        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        int searchRadius = Math.max((int) Math.ceil(targetDistance) + 2, (int) Math.ceil(maxRange));
        Vec3 targetCenter = Vec3.atCenterOf(target);
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();

        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                int hSq = dx * dx + dz * dz;
                if (hSq > maxRangeSq) continue;
                for (int dy = -4; dy <= 2; dy++) {
                    double distSq = hSq + (double) dy * dy;
                    if (distSq > maxRangeSq || distSq < 0.25) continue;
                    double distToTarget = Math.sqrt(distSq);

                    int ddx = tx + dx - px, ddy = ty + dy - py, ddz = tz + dz - pz;
                    double playerDistSq = (double) ddx * ddx + (double) ddy * ddy + (double) ddz * ddz;
                    double distanceDiff = Math.abs(distToTarget - targetDistance);
                    double score = distanceDiff * 10.0 + Math.sqrt(playerDistSq) * 0.5 + Math.abs(ddy) * 3.0;
                    if (score >= bestScore) continue;

                    BlockPos pos = target.offset(dx, dy, dz);
                    if (!BlockScanner.isBlockAccessible(pos, target)) continue;
                    if (!access.isSafeToStandAt(pos.getX(), pos.getY(), pos.getZ())) continue;

                    Vec3 potentialEyePos = new Vec3(pos.getX() + 0.5, pos.getY() + 1.62, pos.getZ() + 0.5);
                    if (!BlockScanner.rayReachesTarget(a.view(), potentialEyePos, targetCenter, target, CollisionContext.empty())) continue;

                    bestScore = score;
                    bestPos = pos;
                    if (distanceDiff < 0.3 && playerDistSq < 4) return bestPos;
                }
            }
        }
        return bestPos;
    }
    private static BlockPos findNearestSafePosition(WorldPathAccess access, BlockPos playerPos, BlockPos target) {
        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        double playerDistToTarget = playerPos.distSqr(target);
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();

        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    int ex = px + dx - tx, ey = py + dy - ty, ez = pz + dz - tz;
                    double distToTarget = (double) ex * ex + (double) ey * ey + (double) ez * ez;
                    if (distToTarget >= playerDistToTarget) continue;

                    double distToPlayer = (double) dx * dx + (double) dy * dy + (double) dz * dz;
                    double score = distToTarget + distToPlayer * 0.5;
                    if (score >= bestScore) continue;

                    int wx = px + dx, wy = py + dy, wz = pz + dz;
                    if (!access.isSafeToStandAt(wx, wy, wz)) continue;

                    bestScore = score;
                    bestPos = new BlockPos(wx, wy, wz);
                    if (distToPlayer < 4 && distToTarget < playerDistToTarget * 0.5) return bestPos;
                }
            }
        }
        return bestPos;
    }
    public BlockPos miningSpotFor(BlockPos target) {
        if (target.equals(standSpotTarget) && standSpotCache != null
            && MovementHelper.isSafeToStandAt(mc.level, standSpotCache)) {
            return standSpotCache;
        }
        standSpotTarget = target;
        standSpotCache = findMiningPosition(target);
        return standSpotCache;
    }
}
