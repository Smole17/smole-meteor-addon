package ru.smole.addon.pathfinder;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superminer.ClimbPolicy;
import ru.smole.addon.feature.superminer.HopArc;
import ru.smole.addon.feature.superminer.WalkSteerPolicy;
import ru.smole.addon.feature.superminer.runtime.ServerAim;

import java.util.List;

/**
 * Handles player movement along a calculated path
 */
public class PathExecutor {
    private static final Minecraft mc = Minecraft.getInstance();

    private List<BlockPos> path;
    // Path node centre coordinates, cached when the path is set. The path is
    // never mutated in place (only replaced via setPath), so these are constant
    // for the whole walk — building them once here instead of allocating two
    // double[] and refilling them over the entire path every tick.
    private double[] pathXs;
    private double[] pathZs;
    private int currentIndex = 0;
    private boolean active = false;

    // Settings
    private double reachDistance = 0.8;
    private boolean allowJump = true;

    // Committed step-up hop, and the waypoint its attempts were spent on (a new
    // waypoint is a new climb). The probes cannot see a mob, a shove or an entity
    // collision defeating a carry, so the attempt bound inside the arc is what
    // actually guarantees the body stops re-taking a hop that does not work —
    // before this the key was simply re-pressed every tick until the 40-tick stuck
    // clock noticed. See HopArc / ClimbPolicy.
    private final HopArc hop = new HopArc();
    private BlockPos hopWaypoint = null;

    // Stuck detection
    private Vec3 lastPosition = null;
    private int stuckTicks = 0;
    private static final int STUCK_THRESHOLD = 40; // 2 seconds (was 1 second)
    private static final double STUCK_DISTANCE = 0.1;
    private static final double LOOKAHEAD_BLOCKS = 2.5;

    public PathExecutor() {
    }

    public PathExecutor(double reachDistance, boolean allowJump) {
        this.reachDistance = reachDistance;
        this.allowJump = allowJump;
    }

    /**
     * Set a new path to follow
     */
    public void setPath(List<BlockPos> path) {
        this.path = path;
        this.currentIndex = 0;
        this.active = path != null && !path.isEmpty();
        this.stuckTicks = 0;
        this.lastPosition = null;
        resetHop();
        if (path != null && !path.isEmpty()) {
            int n = path.size();
            pathXs = new double[n];
            pathZs = new double[n];
            for (int i = 0; i < n; i++) {
                BlockPos p = path.get(i);
                pathXs[i] = p.getX() + 0.5;
                pathZs[i] = p.getZ() + 0.5;
            }
        } else {
            pathXs = null;
            pathZs = null;
        }
    }

    /**
     * Get current path
     */
    public List<BlockPos> getPath() {
        return path;
    }

    /**
     * Check if executor is active
     */
    public boolean isActive() {
        return active && path != null && currentIndex < path.size();
    }

    /**
     * Stop following path
     */
    public void stop() {
        active = false;
        path = null;
        currentIndex = 0;
        stuckTicks = 0;
        lastPosition = null;
        resetHop();
    }

    /** Forget the committed arc and everything spent on it. A new route is a new
     *  climb, and carrying a used-up attempt bound into it would refuse the first
     *  legitimate step-up of the next walk. */
    private void resetHop() {
        hop.reset();
        hopWaypoint = null;
    }

    /**
     * Get current target position
     */
    public BlockPos getCurrentTarget() {
        if (!isActive()) return null;
        return path.get(currentIndex);
    }

    /**
     * Get remaining path
     */
    public List<BlockPos> getRemainingPath() {
        if (!isActive()) return null;
        return path.subList(currentIndex, path.size());
    }

    /**
     * Check if player is stuck
     */
    public boolean isStuck() {
        return stuckTicks >= STUCK_THRESHOLD;
    }

    /**
     * Tick the path executor - returns movement inputs
     *
     * @return MovementInput with forward, strafe, jump, sprint values
     */
    public MovementInput tick() {
        if (mc.player == null || !isActive()) {
            return new MovementInput();
        }

        Vec3 playerPos = new Vec3(mc.player.getX(), mc.player.getY(), mc.player.getZ());

        // Stuck detection
        if (lastPosition != null) {
            double movedDist = playerPos.distanceTo(lastPosition);
            if (movedDist < STUCK_DISTANCE) {
                stuckTicks++;
            } else {
                stuckTicks = 0;
            }
        }
        lastPosition = playerPos;

        BlockPos target = getCurrentTarget();

        // Skip invalid waypoints but limit how many we skip to prevent lag
        int skipped = 0;
        int maxSkip = 5;
        while (target != null && !isValidWaypoint(target) && skipped < maxSkip) {
            currentIndex++;
            skipped++;
            if (currentIndex >= path.size()) {
                stop();
                return new MovementInput();
            }
            target = getCurrentTarget();
            stuckTicks = 0;
        }

        if (target == null) {
            stop();
            return new MovementInput();
        }

        Vec3 targetCenter = Vec3.atCenterOf(target);

        // Check if we reached current waypoint
        double horizontalDist = getHorizontalDistance(playerPos, targetCenter);
        double verticalDist = Math.abs(targetCenter.y - playerPos.y);

        BlockPos playerBlock = mc.player.blockPosition();
        boolean reachedWaypoint = WalkMath.isWaypointReached(
                playerBlock.equals(target), horizontalDist, verticalDist, reachDistance);

        if (reachedWaypoint) {
            currentIndex++;
            stuckTicks = 0;

            if (currentIndex >= path.size()) {
                stop();
                return new MovementInput();
            }
            target = getCurrentTarget();
            targetCenter = Vec3.atCenterOf(target);
            horizontalDist = getHorizontalDistance(playerPos, targetCenter);
        }

        // Calculate movement direction
        double dx = targetCenter.x - playerPos.x;
        double dz = targetCenter.z - playerPos.z;

        // Calculate yaw to target
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        // In Silent, LocalPlayerMixin.smoleMoveFix rotates the raw key input by
        // (aimYaw - bodyYaw) before it becomes a world-space movement vector, so the
        // body always ends up travelling in the AIM frame, not the camera's. The steer
        // error below has to be measured from that same frame — ServerAim.yaw, not the
        // real body yaw — or the walk heads toward aim + (bearing - body) instead of
        // toward the bearing. With ServerAim inactive (Client mode, or the miner off)
        // this is exactly mc.player.getYRot(), the identity.
        float playerYaw = ServerAim.yaw(mc.player.getYRot());
        float yawDiff = Mth.wrapDegrees(targetYaw - playerYaw);

        // Which keys carry the body toward the waypoint right now. Minecraft movement is
        // digital — KeyboardInput builds PlayerInput straight from the raw key states — so
        // the eight WASD octants are the only travel directions that exist, and
        // WalkSteerPolicy picks the octant nearest the frame the body actually travels in:
        // the aim frame in Silent, where LocalPlayerMixin.smoleMoveFix rotates the keys to
        // it, and the body's own yaw in Client, where that is the same frame because the
        // miner writes the player directly. yawDiff above is measured against that frame
        // for exactly that reason.
        //
        // This replaces a hand-rolled blend whose float magnitudes (0.3 / 1.0) applyMovement
        // discarded at a 0.1 threshold anyway, a dead branch that stood still past 135
        // degrees, and — below — a hard face-before-move gate that released every travel key
        // until the head had come within 30 degrees. That gate is the "turns first, only
        // then runs" report: the walk turn cruises behind a 0.25 s ramp that is re-armed on
        // every entry into WALKING, so a half-turn stood still for most of a second.
        MovementInput input = new MovementInput();
        WalkSteerPolicy.Steer steer = WalkSteerPolicy.steer(yawDiff);
        input.forward = steer.forward();
        input.back = steer.back();
        input.strafe = steer.strafe();
        input.steerErrorDeg = yawDiff;

        // Jump. This body has exactly ONE climbing move — a single-block step-up,
        // taken by carrying itself onto the step — so the only question worth asking
        // is whether the thing in the direction of TRAVEL is that. See ClimbPolicy.
        //
        // What stood here was four rules, none of which measured anything:
        //
        //   dy > 0.5                      "the waypoint is above us", unbounded, so a
        //                                 route node two layers up (planned off-thread
        //                                 from a feet position the body has since left)
        //                                 held the jump key down indefinitely;
        //   stuckTicks > 15 && dy > 0.3   fires BECAUSE we are stuck, which is precisely
        //                                 the bouncing state, and re-presses jump;
        //   horizontalCollision && dy > 0 dy is +0.5 for a LEVEL waypoint, so this read
        //                                 as "jump whenever pressed against anything",
        //                                 at any wall height;
        //   !isSafeToStandAt(inFront)     written as a gap hop, but isSafeToStandAt is
        //                                 false for a solid wall exactly as it is for a
        //                                 hole (canFitAt fails first), so it jumped at
        //                                 EVERY wall, of any height, from up to four
        //                                 blocks away.
        //
        // Together they are the "tries to jump onto 2 blocks" report. Note what is no
        // longer an input: dy. A jump is a reaction to the face in front of the body,
        // not to where the destination sits.
        //
        // The gap hop is dropped rather than repaired: AStarPathfinder never plans a
        // crossing that needs one — a flat move onto an unstandable cell is only ever
        // costed as a FALL, and diagonals require a fittable side cell — so no route it
        // can produce requires leaving the ground over a hole. A trench the miner dug
        // across its own path is walked into and climbed back out of by the step-up.
        if (allowJump && mc.level != null) {
            if (!target.equals(hopWaypoint)) {   // a different waypoint is a different climb
                hopWaypoint = target;
                hop.reset();
            }
            boolean onGround = mc.player.onGround();

            // An arc in flight owns the decision until it ends. Re-deciding mid-air
            // cannot help — a second jump input is a no-op — and re-taking the hop on
            // the tick after an early landing would burn through the attempt bound
            // without ever counting the failure it exists to count.
            boolean midArc = hop.advance(onGround, playerBlock.getY()) == HopArc.Phase.FLYING;

            ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.level, playerBlock,
                    Direction.fromYRot(targetYaw));
            boolean takeOff = !midArc && ClimbPolicy.climbHop(ahead.rise(), ahead.landingClear(),
                    ahead.headroomClear(), onGround, hop.attempts());
            if (takeOff) hop.takeOff(playerBlock.getY());

            input.jump = takeOff;
            input.hopTaken = takeOff;
            input.riseAhead = ahead.rise();
            // Refusal is only interesting where a jump was actually wanted: standing
            // on open ground with no face in front is not a refusal, it is a walk.
            input.hopRefused = !takeOff && onGround && ahead.tooTall();
        } else {
            // allowJump is false - NEVER jump, even when stuck
            input.jump = false;
        }

        // Sprint and the travel hop are the caller's decision (SuperMiner#travelGait):
        // they need the settings and the distance to the END of the trip, not to this
        // waypoint. The old rule here compared sprintDistance against the CURRENT
        // waypoint, and consecutive A* nodes are ~1-1.4 blocks apart, so on any
        // unsmoothed route the executor could never sprint at all.

        // Look-ahead heading: aim at a node a few blocks along the path so the
        // body faces the direction of travel through corners instead of crabbing.
        // Coordinate arrays are built once in setPath (constant for the walk).
        float predictedYaw = WalkMath.lookaheadYaw(
                playerPos.x, playerPos.z, pathXs, pathZs, currentIndex, LOOKAHEAD_BLOCKS);
        if (Float.isNaN(predictedYaw)) predictedYaw = targetYaw;

        input.predictedYaw = predictedYaw;
        // Raw geometry, not a finished pitch: the walking gaze computes its own from a
        // LATCHED eye height (see SuperMiner#turnTowardWalk), which it cannot do from a
        // pitch already baked against the live one. That is why targetYaw/targetPitch are
        // gone rather than merely unused.
        input.targetTopY = target.getY() + 1.0;
        input.horizontalDist = horizontalDist;
        // Distance to the END of the path, not to this waypoint. The travel gait needs
        // "how far is this trip", and consecutive A* waypoints are ~1 block apart — which
        // is also why the old waypoint-measured sprint gate almost never opened.
        input.distToDestination = getHorizontalDistance(
                playerPos, new Vec3(pathXs[path.size() - 1], playerPos.y, pathZs[path.size() - 1]));

        return input;
    }

    /**
     * Apply movement input to player
     */
    public void applyMovement(MovementInput input) {
        if (mc.player == null) return;

        // Set movement keys
        mc.options.keyUp.setDown(input.forward);
        mc.options.keyDown.setDown(input.back);
        mc.options.keyLeft.setDown(input.strafe < 0);
        mc.options.keyRight.setDown(input.strafe > 0);
        mc.options.keyJump.setDown(input.jump);
        mc.options.keySprint.setDown(input.sprint);
    }

    /**
     * Release all movement keys
     */
    public void releaseAllKeys() {
        if (mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);
    }

    /**
     * Movement input data class
     */
    public static class MovementInput {
        public boolean forward = false;
        public boolean back = false;
        public int strafe = 0; // -1 = left (A), 0 = none, +1 = right (D)
        public boolean jump = false;
        public boolean sprint = false;
        public float steerErrorDeg = 0; // signed waypoint-bearing minus aim yaw (the frame the body travels in, in Silent)
        public float predictedYaw = 0; // look-ahead heading the caller turns the head to
        public double targetTopY = 0;      // walkable surface Y of the current waypoint
        public double horizontalDist = 0;  // horizontal blocks to the current waypoint
        public double distToDestination = 0; // horizontal blocks to the LAST path node
        // Climb readout for the diagnostics line. Reported rather than recorded so the
        // executor keeps no dependency on the miner's diagnostics; PathPilot censuses it.
        public int riseAhead = 0;          // measured face height in the travel column
        public boolean hopTaken = false;   // this tick's input took off onto a step
        public boolean hopRefused = false; // a hop was wanted and the face was too tall
    }

    // Setters
    public void setReachDistance(double reachDistance) {
        this.reachDistance = reachDistance;
    }

    public void setAllowJump(boolean allowJump) {
        this.allowJump = allowJump;
    }

    /**
     * Calculate horizontal distance between two positions (ignoring Y)
     */
    private double getHorizontalDistance(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    /**
     * Check if a waypoint is valid (we can actually reach it)
     */
    private boolean isValidWaypoint(BlockPos pos) {
        if (mc.level == null) return true; // Assume valid if no level

        // First check if it's a valid standing position
        if (MovementHelper.isSafeToStandAt(mc.level, pos)) {
            return true;
        }

        // Also accept if the position below is valid (we might be going down stairs)
        if (MovementHelper.isSafeToStandAt(mc.level, pos.below())) {
            return true;
        }

        // Accept if position above is valid (might need to jump up)
        if (MovementHelper.isSafeToStandAt(mc.level, pos.above())) {
            return true;
        }

        // Check if player is already very close - then accept any passable position
        if (mc.player != null) {
            double dist = mc.player.blockPosition().distSqr(pos);
            if (dist < 9) { // Within 3 blocks
                // Accept if we can walk through it
                if (MovementHelper.canWalkThrough(mc.level, pos)) {
                    return true;
                }
                // Accept if it's just air (we might be jumping over)
                return mc.level.getBlockState(pos).isAir();
            }
        }

        return false;
    }
}
