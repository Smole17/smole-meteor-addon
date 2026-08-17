package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.superminer.DirectRepositionPolicy;
import ru.smole.addon.feature.superminer.TravelGaitPolicy;
import ru.smole.addon.feature.superminer.WalkBranch;
import ru.smole.addon.pathfinder.*;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Getting the body from here to a block worth mining.
 *
 * <p>Four ways, in descending order of cost, and the cheap ones exist because
 * the expensive one felt sluggish:
 *
 * <ol>
 *   <li><b>Direct reposition</b> — a flat step or single block up/down within a
 *       few blocks, with a clear corridor: walk straight there this tick,
 *       skipping the worker round-trip entirely.
 *   <li><b>A* path</b> — computed OFF-THREAD, followed by {@link PathExecutor}.
 *   <li><b>Creep</b> — walk straight at the target while a search is in flight
 *       or a cooldown is running, so an approach never dead-times.
 *   <li><b>Give up</b> — exclude the cluster and let the selector pick another.
 * </ol>
 *
 * <p><b>The off-thread contract.</b> {@link #calculatePath} captures the world
 * (immutable chunk refs) and every scalar the worker needs ON THE MAIN THREAD;
 * the submitted job must never touch {@code mc.world} or {@code mc.player}. The
 * two search methods it calls are {@code static} for exactly that reason — the
 * compiler now enforces what used to be a comment. All mutation of the stand-spot
 * cache, the executor path and the failure counters happens back on the client
 * thread in {@link #applyPathResult}, behind a generation guard that drops the
 * result of a search whose target has since changed.
 */
public final class PathPilot {

    private static final int PATHFIND_MAX_ITERATIONS = 5000;
    private static final int MAX_FALL_HEIGHT = 3;
    private static final int MAX_PATH_FAILURES = 3;
    private static final double MINING_DISTANCE = 1.0;   // how close a walk gets to its target
    // Direct-reposition fast-path: when the stand spot is a flat step / single
    // block up-down and within this horizontal gate, walk straight there this
    // tick instead of the off-thread stand-spot search + A*.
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
    /** Off-thread route computation: the stand-spot search + A* run on a worker,
     *  the result is applied back on the client thread guarded by a generation
     *  counter. Created on activate, shut down on deactivate. */
    public PathfindingService pathService;
    public int pathFailures = 0;
    public int pathCooldown = 0;
    /** The walk target the most recently SUBMITTED off-thread search was issued
     *  for (in flight or done). The per-tick recompute/cancel decision keys on
     *  this, NOT on the last *successful* target: keying on success re-issued and
     *  cancelled the in-flight search every tick until it succeeded, so any search
     *  longer than one tick (cold-JVM first activation, or a long route) never
     *  survived to feed the executor. See PathReuse#targetChanged. */
    public BlockPos lastRequestedTarget = null;
    /** Set when a broken block sits within 1 block of a remaining path waypoint;
     *  consumed by the next recompute decision so a wall opening near the route
     *  forces a fresh search instead of waiting out pathCooldown on a stale path. */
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

    /** Wiring, done once the selector and the state machine exist. */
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
        // Cancel any in-flight off-thread search and stop accepting its result:
        // shutdown() sets the stop flag and kills the worker; nulling pathService
        // makes applyPathResult drop a late mc.execute callback.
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

    /** A block finished breaking: if it sits next to the route we are following,
     *  the route may now be stale or simply wrong, so force a fresh search. */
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

    /** Returns whether a break adjacent to the remaining path happened since the
     *  last check, clearing the flag so it is only consumed once per event. */
    private boolean consumeBrokeNearPathFlag() {
        boolean b = brokeNearPath;
        brokeNearPath = false;
        return b;
    }
    public void handlePathfinding(BlockPos target) {
        if (mc.player == null) return;

        // A min-blocks-to-move hold lived here until 2026-08-04, and it is gone on
        // purpose. It counted the mineable blocks within one block of the eye and,
        // while fewer than half of the mass it first saw had been cleared, released
        // the keys and returned — cancelling, from inside the walk layer, a walk the
        // state machine had already decided on.
        //
        // Both callers make that decision immediately before getting here: tickWalking
        // only reaches this line once `mineBeatsWalk && mayEnterMining` answered "walk",
        // and tickReturning only once `hasMineableCandidate` said there is nothing to
        // mine at all. So the hold could never do anything but contradict its caller.
        //
        // Worse, it contradicted it in exactly the state the caller most needed movement.
        // Every wedge escape the state machine has (the stall watchdogs, the body pin, the turn
        // refusal) works by barring MINING for a beat so the WALK gets ticks to move the
        // body with — and all three fire while mass is pressed right against the eye,
        // which is the hold's own trigger. Entering WALKING resets the baseline, nothing
        // gets mined while MINING is barred, so the remaining percent sits at 100 for the
        // whole episode and the body never moves. The escape then expires into the same
        // geometry that armed it, and re-arms. That is a hard 0 BPS livelock, and it is
        // what the field log of 2026-08-04 shows for a session at a time: `wlk hold 18`,
        // `froze 18`, `why wedge 18`, `turn 1/0` — nineteen walking ticks a second, none
        // of which moved, with ~66 mineable blocks in reach.
        //
        // Whether there is still mass worth staying for is mine-vs-walk's question, and
        // it is answered upstream. See MineVsWalkPolicy, WedgeEscapeLatch.

        // Trivial reposition on simple terrain: walk straight there this tick,
        // skipping the off-thread route round-trip + pathCooldown that make a
        // one-step hop feel sluggish. Far / obstructed / steep targets fall
        // through to the A* path below unchanged.
        if (tryDirectReposition(target)) {
            diag.walkBranch(WalkBranch.DIRECT);
            return;
        }

        // Cooldown between path calculations
        if (pathCooldown > 0) {
            pathCooldown--;
            diag.walkBranch(WalkBranch.COOLDOWN);
            if (pathExecutor != null && pathExecutor.isActive()) {
                PathExecutor.MovementInput input = pathExecutor.tick();
                applyPathfindingMovement(input);
            } else {
                // No path is executing during the cooldown (post-failure/stuck or
                // waiting on the next search) — creep straight toward the target
                // instead of standing frozen, so the approach never dead-times.
                walker.moveToward(target);
            }
            return;
        }

        // Fall back to simple movement after too many failures
        if (pathFailures >= MAX_PATH_FAILURES) {
            diag.walkBranch(WalkBranch.CREEP);
            walker.moveToward(target);
            // Exponential backoff: 10 * 2^failures ticks
            pathCooldown = Math.min(10 * (1 << pathFailures), 80);
            pathFailures = 0;
            return;
        }

        // Stuck detection
        boolean stuck = pathExecutor != null && pathExecutor.isActive() && pathExecutor.isStuck();
        if (stuck) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
            pathFailures++;
            pathCooldown = 10;
            diag.walkBranch(WalkBranch.GIVE_UP);
            return;
        }

        // Recompute only on a real trigger (target changed, obstacle broke near the
        // path, stuck, or no active path); otherwise reuse the path already in flight.
        boolean targetChanged = PathReuse.targetChanged(lastRequestedTarget, target);
        boolean noActivePath = pathExecutor == null || !pathExecutor.isActive();
        boolean brokeNearPath = consumeBrokeNearPathFlag();

        if (targetChanged) {
            pathFailures = 0;
            // A search still running for the previous target is now stale — cancel
            // it so the worker frees up for the new one instead of finishing a
            // route we will discard on the generation guard anyway.
            if (pathService != null) {
                pathService.bumpGeneration();
                pathService.requestStop();
            }
        }

        if (PathReuse.shouldRecompute(targetChanged, brokeNearPath, stuck, noActivePath)) {
            calculatePath(target);
        }

        // Execute path
        if (pathExecutor != null && pathExecutor.isActive()) {
            diag.walkBranch(WalkBranch.PATH);
            PathExecutor.MovementInput input = pathExecutor.tick();
            applyPathfindingMovement(input);
        } else {
            diag.walkBranch(WalkBranch.CREEP);
            // The async search just submitted above has not fed the executor yet
            // (initial start after IDLE, right after a path completed, or after a
            // stuck-stop): rather than stand frozen for the worker round-trip plus
            // an mc.execute hop, creep straight toward the target this tick. The
            // executor overrides this within a few ticks once applyPathResult sets
            // the path. Same degraded-mode call as the max-path-failures fallback.
            walker.moveToward(target);
        }
    }
    /**
     * The stand spot for {@code target} when the body is <em>already standing on it</em>
     * — i.e. this walk has nowhere left to go — else {@link Long#MIN_VALUE}.
     *
     * <p>Every route this class offers ends at {@code miningSpotFor(target)}, and all of
     * them drive the body through {@link Walker#moveToward}, which releases the travel
     * keys and returns inside {@link Walker#ARRIVED_HORIZ_DIST}. So a stand spot this
     * close makes the whole walk layer a no-op for as long as the target stands — the
     * {@code wlk dir 21 / froze 21} windows of 2026-08-06. The caller needs to know that
     * to make a different decision; see {@code ApproachArrivalWatch}.
     *
     * <p>Returns the packed spot rather than a boolean so the caller can key its run on
     * the spot and restart the audit when the approach changes.
     *
     * <p>Cheap: pre-gated on the TARGET exactly as {@link #tryDirectReposition} is, so a
     * far cluster never pays for the main-thread stand-spot search, and the search itself
     * is memoised per target by {@link #miningSpotFor}.
     */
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
        // Horizontal only, because moveToward's own early return is horizontal only: a
        // stand spot straight above or below the body is just as unwalkable-to.
        double arrived = Walker.ARRIVED_HORIZ_DIST;
        if (sdx * sdx + sdz * sdz >= arrived * arrived) return Long.MIN_VALUE;
        return spot.asLong();
    }

    /**
     * Instant reposition on trivial terrain. When the stand spot for
     * {@code target} is one flat step away or a single block up/down and the
     * straight corridor to it is clear, walk there this tick with simple
     * movement — skipping the off-thread stand-spot search, A*, and pathCooldown
     * that make a one-step hop feel sluggish. Only fires while WALKING (the
     * RETURNING target is a raw stand position, not a block to find a spot for).
     * Returns true when it drove movement this tick (caller returns); false to
     * fall through to the normal off-thread pathfinding.
     */
    private boolean tryDirectReposition(BlockPos target) {
        if (mc.player == null || mc.level == null) return false;
        if (!walking.getAsBoolean()) return false;

        // Cheap pre-gate on the TARGET so we never run the (main-thread)
        // stand-spot search for a far cluster just to reject it — that is the
        // cost the off-thread route computation exists to avoid.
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

        // Trivial hop: drop any A* follow and walk straight there this tick.
        if (pathExecutor != null && pathExecutor.isActive()) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }
        // Don't let a later genuine recompute be suppressed as "same target":
        // clear the last requested target so the next non-trivial tick issues a
        // fresh search for this block.
        lastRequestedTarget = null;
        walker.moveToward(spot);
        return true;
    }
    /**
     * Whether the straight horizontal line from {@code from} to {@code to} is
     * walkable: every sampled intermediate column has passable body space (feet
     * and head) at the higher of the two feet levels, where the body actually
     * passes before any single-block drop. Conservative — any blocked column
     * returns false so the caller falls back to A*.
     */
    private boolean directCorridorClear(BlockPos from, BlockPos to) {
        if (mc.level == null) return false;
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        if (steps == 0) return true; // same column
        int bodyY = Math.max(from.getY(), to.getY());
        for (int i = 1; i <= steps; i++) {
            int cx = from.getX() + Math.round((float) dx * i / steps);
            int cz = from.getZ() + Math.round((float) dz * i / steps);
            BlockPos feet = new BlockPos(cx, bodyY, cz);
            if (!MovementHelper.canWalkThrough(mc.level, feet)) return false;
            if (!MovementHelper.canWalkThrough(mc.level, feet.above())) return false;
        }
        return true;
    }
    private void calculatePath(BlockPos target) {
        if (mc.player == null || mc.level == null || pathfinder == null || pathService == null) return;
        // One search at a time: the PathExecutor keeps following the current path
        // while the next is computed, so we never block the tick waiting.
        if (pathService.isBusy()) return;

        BlockPos playerPos = mc.player.blockPosition();
        Vec3 eyePos = mc.player.getEyePosition();

        // Fast MAIN-THREAD accept: already standing at the cached mining spot and
        // the target is in reach — no search, no snapshot, no worker hop.
        BlockPos cachedSpot = standSpotTarget != null && standSpotTarget.equals(target) ? standSpotCache : null;
        if (cachedSpot != null && playerPos.distSqr(cachedSpot) < 2
                && eyePos.distanceToSqr(Vec3.atCenterOf(target)) <= cfg.range.get() * cfg.range.get()
                && scanner.reachableFromEye(target)) {
            pathFailures = 0;
            return;
        }

        // Capture the world (immutable chunk refs) + every scalar the worker needs
        // ON THE MAIN THREAD. The submitted job must never touch mc.world/mc.player.
        ChunkSnapshot snap = ChunkSnapshot.capture((ClientLevel) mc.level, playerPos, pathfindChunkRadius());
        double rangeVal = cfg.range.get();
        double miningDistanceVal = MINING_DISTANCE;
        int gen = pathService.bumpGeneration();
        final BlockPos fTarget = target, fPlayer = playerPos;
        final Vec3 fEye = eyePos;

        // Record the target this search is FOR: until it changes, the per-tick
        // recompute decision (PathReuse#targetChanged) must not cancel/re-issue
        // this in-flight search, so a multi-tick search can run to completion.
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
                // A swallowed worker exception would look like a silent path failure
                // forever — surface it instead.
                SmoleAddon.LOG.error("SuperMiner off-thread path computation failed", t);
            }
        });
    }
    /**
     * Apply an off-thread route result on the CLIENT THREAD. All mutations of the
     * stand-spot cache, executor path and failure/cooldown counters happen here —
     * never on the worker. Stale results (target changed / module toggled since
     * the search started) are dropped via the generation guard.
     */
    private void applyPathResult(int gen, BlockPos target, BlockPos spot, List<BlockPos> path) {
        if (pathService == null || !pathService.isCurrent(gen)) return; // stale: target changed or deactivated
        if (pathExecutor == null) return;

        if (spot == null) {
            // Nowhere to stand that this block is minable from - drop the whole
            // scored cluster, not just this column: a column-only exclusion lets
            // findWalkTarget immediately re-nominate an adjacent block of the same
            // unworkable mass, submit another doomed search, and fixate here for a
            // string of pathCooldown idles. Excluding the neighbourhood the scan
            // scores on moves selection to a different mass (matches giveUpWalk).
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
    /**
     * Chunk radius to snapshot around the player before pathfinding: covers the
     * {@code range * 3} search reach used elsewhere plus slack for the
     * stand-spot scan box, converted from blocks to chunks.
     */
    private int pathfindChunkRadius() {
        return Math.max(2, (int) Math.ceil((cfg.range.get() * 3 + 16) / 16.0));
    }
    private void applyPathfindingMovement(PathExecutor.MovementInput input) {
        if (mc.options == null || mc.player == null) return;

        PathExecutor.MovementInput adjusted = new PathExecutor.MovementInput();
        adjusted.forward = input.forward;
        adjusted.back = input.back;
        adjusted.strafe = input.strafe;
        // The executor owns the steering; the gait owns how fast we cover the distance.
        // allow-jump still governs the executor's CLIMBING hops only, so switching travel
        // hopping off cannot cost the walker its one way over a step, and vice versa.
        TravelGaitPolicy.Gait gait = walker.travelGait(input.distToDestination, input.steerErrorDeg);
        // Both kinds of jump answer to allow-jump — the executor's climbing hop here, the
        // travel hop inside the policy. sprint-jump-distance is only the distance knob.
        adjusted.jump = (cfg.allowJump.get() && input.jump) || gait.jump();
        adjusted.sprint = input.forward && gait.sprint();
        pathExecutor.applyMovement(adjusted);

        // Census the executor's climb decision. The executor reports it rather than
        // recording it so it keeps no dependency on the miner's diagnostics; this is
        // the only place that knows about both.
        if (diag.enabled()) {
            if (input.hopTaken) diag.hopTaken();
            if (input.hopRefused) diag.hopRefused(faceAhead(input.steerErrorDeg));
        }

        // The executor steers relative to the body; somebody has to actually
        // turn the body toward the waypoint — this was the missing piece that
        // made path following walk off course. Skip the turn on the tick the
        // path finishes: tick() then returns a default input (targetYaw 0).
        if (pathExecutor.isActive()) {
            head.turnTowardWalk(input.predictedYaw, input.targetTopY, input.horizontalDist,
                           input.distToDestination);
        }

        if (cfg.useSneak.get()) {
            // "releases when jumping", as the setting says — and it has to, not
            // just for looks: sneaking scales the movement input by SNEAKING_SPEED
            // (0.3) in the AIR as well (ClientPlayerEntity#applyMovementSpeedFactors
            // gates only on the crouch pose, never on onGround). A step-up hop
            // taken at 0.3 air-control cannot carry the body onto the block, so it
            // lands back where it started and the executor hops again — the same
            // bounce moveToward's committed hop exists to prevent.
            mc.options.keyShift.setDown(!adjusted.jump && mc.player.onGround());
        }
    }
    /** The cell the body is walking into, for the refused-hop offender tag. Same
     *  bearing the executor probed with: body yaw plus the steering error. */
    private BlockPos faceAhead(float steerErrorDeg) {
        if (mc.player == null) return null;
        return mc.player.blockPosition()
            .relative(Direction.fromYRot(mc.player.getYRot() + steerErrorDeg));
    }

    private BlockPos findMiningPosition(BlockPos target) {
        if (mc.level == null || mc.player == null) return null;

        double targetDistance = MINING_DISTANCE;
        double maxRange = cfg.range.get() - 0.3;         // range min is 1 -> maxRange >= 0.7 > 0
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
                if (hSq > maxRangeSq) continue;      // whole column out of reach
                // -4: blocks 3-4 above the feet are minable from below, so
                // stand spots that far down are legal. Every spot must pass
                // the same accessibility rule MINING uses, or we would walk
                // somewhere the block cannot actually be worked from.
                for (int dy = -4; dy <= 2; dy++) {
                    double distSq = hSq + (double) dy * dy;
                    if (distSq > maxRangeSq || distSq < 0.25) continue;
                    double distToTarget = Math.sqrt(distSq);

                    // Score is pure geometry; gate the reachability raycast (and
                    // the accessibility/stand checks) on it beating the incumbent.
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
    /**
     * Snapshot-based twin of {@link #findMiningPosition(BlockPos)}: the same
     * search box and scoring, but reachability is a single COLLIDER raycast from
     * the candidate eye to the target centre over the immutable snapshot view
     * (see {@link #rayReachesTarget}). {@code range}/{@code miningDistance} are
     * passed in as scalars snapshotted on the main thread.
     */
    private static BlockPos findMiningPosition(BlockStateAccessor a, WorldPathAccess access,
                                        BlockPos playerPos, Vec3 eyePos, BlockPos target,
                                        double range, double miningDistance) {
        double targetDistance = miningDistance;
        double maxRange = range - 0.3;               // range min is 1 -> maxRange >= 0.7 > 0
        double maxRangeSq = maxRange * maxRange;

        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        int searchRadius = Math.max((int) Math.ceil(targetDistance) + 2, (int) Math.ceil(maxRange));
        Vec3 targetCenter = Vec3.atCenterOf(target);
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();

        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                // Whole (dx,dz) column is out of reach when its horizontal offset
                // alone already exceeds maxRange (adding dy only grows distance).
                int hSq = dx * dx + dz * dz;
                if (hSq > maxRangeSq) continue;
                // -4: blocks 3-4 above the feet are minable from below, so stand
                // spots that far down are legal. Every spot must pass the same
                // accessibility rule MINING uses.
                for (int dy = -4; dy <= 2; dy++) {
                    // Squared-distance cull (exact vs the old sqrt compare since
                    // maxRange/0.5 are positive); no sqrt, no BlockPos yet.
                    double distSq = hSq + (double) dy * dy;
                    if (distSq > maxRangeSq || distSq < 0.25) continue;
                    double distToTarget = Math.sqrt(distSq);

                    // The score is pure geometry; the reachability raycast below
                    // is the expensive step. Compute the score first and skip the
                    // whole candidate (raycast + accessibility + stand checks +
                    // the BlockPos allocation) when it cannot beat the incumbent.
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
                    // Cheap arithmetic culls first — only cells nearer the target
                    // than the player, with a winning score, can be selected — so
                    // the ~half that are farther skip isSafeToStandAt entirely and
                    // no BlockPos is allocated for a culled candidate.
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
    /** findMiningPosition is expensive; cache its result per walk target. */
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
