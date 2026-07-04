package ru.smole.addon.pathfinder;

import java.util.List;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Handles player movement along a calculated path
 */
public class PathExecutor {
    private static final MinecraftClient mc = MinecraftClient.getInstance();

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
    private double sprintDistance = 3.0;
    private boolean allowSprint = true;
    private boolean allowJump = true;

    // Stuck detection
    private Vec3d lastPosition = null;
    private int stuckTicks = 0;
    private static final int STUCK_THRESHOLD = 40; // 2 seconds (was 1 second)
    private static final double STUCK_DISTANCE = 0.1;
    private static final double LOOKAHEAD_BLOCKS = 2.5;
    private static final float WALK_ALIGN_DEG = 30f;

    public PathExecutor() {
    }

    public PathExecutor(double reachDistance, double sprintDistance, boolean allowSprint, boolean allowJump) {
        this.reachDistance = reachDistance;
        this.sprintDistance = sprintDistance;
        this.allowSprint = allowSprint;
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

        Vec3d playerPos = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());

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

        Vec3d targetCenter = Vec3d.ofCenter(target);

        // Check if we reached current waypoint
        double horizontalDist = getHorizontalDistance(playerPos, targetCenter);
        double verticalDist = Math.abs(targetCenter.y - playerPos.y);

        BlockPos playerBlock = mc.player.getBlockPos();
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
            targetCenter = Vec3d.ofCenter(target);
            horizontalDist = getHorizontalDistance(playerPos, targetCenter);
        }

        // Calculate movement direction
        double dx = targetCenter.x - playerPos.x;
        double dz = targetCenter.z - playerPos.z;
        double dy = targetCenter.y - playerPos.y;

        // Calculate yaw to target
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        float playerYaw = mc.player.getYaw();
        float yawDiff = MathHelper.wrapDegrees(targetYaw - playerYaw);

        // Calculate forward/strafe based on yaw difference
        MovementInput input = new MovementInput();

        // Determine movement based on angle to target
        float absYawDiff = Math.abs(yawDiff);

        if (absYawDiff < 45) {
            // Facing roughly towards target - move forward
            input.forward = true;
            if (absYawDiff > 5) {
                input.strafe = yawDiff > 0 ? 0.3f : -0.3f;
            }
        } else if (absYawDiff < 135) {
            // Target is to the side - strafe
            input.strafe = yawDiff > 0 ? 1f : -1f;
            if (absYawDiff < 90) {
                input.forward = true;
            }
        } else {
            // Target is far off-angle: turn in place (the caller applies
            // input.targetYaw/targetPitch); walking now would leave the path.
        }

        // Jump if target is above us or if we need to cross a gap
        // ONLY if allowJump is true - otherwise NEVER jump
        if (allowJump) {
            boolean shouldJump = false;

            // Jump if target is above
            if (dy > 0.5 && mc.player.isOnGround()) {
                shouldJump = true;
            }

            // Jump if stuck and on ground (might be stuck on a block edge)
            // But only if we're stuck for a while and target requires height change
            if (stuckTicks > 15 && mc.player.isOnGround() && dy > 0.3) {
                shouldJump = true;
            }

            // Jump if there's a block in front AND we need to go up
            if (mc.player.horizontalCollision && mc.player.isOnGround() && dy > 0) {
                shouldJump = true;
            }

            // Jump if there's a gap toward the waypoint (probe the block in the
            // MOVEMENT direction — the look direction may briefly differ while
            // the turn catches up).
            if (mc.player.isOnGround() && horizontalDist > 1.0 && horizontalDist < 4.0) {
                BlockPos playerFeet = mc.player.getBlockPos();
                Direction moveDir = Math.abs(dx) > Math.abs(dz)
                        ? (dx > 0 ? Direction.EAST : Direction.WEST)
                        : (dz > 0 ? Direction.SOUTH : Direction.NORTH);
                BlockPos inFront = playerFeet.offset(moveDir);
                if (mc.world != null && !MovementHelper.isSafeToStandAt(mc.world, inFront)) {
                    shouldJump = true;
                }
            }

            input.jump = shouldJump;
        } else {
            // allowJump is false - NEVER jump, even when stuck
            input.jump = false;
        }

        // Sprint if far enough from target and moving forward
        if (allowSprint && horizontalDist > sprintDistance && input.forward && !input.jump) {
            input.sprint = true;
        }

        // Look-ahead heading: aim at a node a few blocks along the path so the
        // body faces the direction of travel through corners instead of crabbing.
        // Coordinate arrays are built once in setPath (constant for the walk).
        float predictedYaw = WalkMath.lookaheadYaw(
                playerPos.x, playerPos.z, pathXs, pathZs, currentIndex, LOOKAHEAD_BLOCKS);
        if (Float.isNaN(predictedYaw)) predictedYaw = targetYaw;

        // Face-before-move: until the body is roughly aligned with the heading,
        // turn in place rather than strafing sideways toward the waypoint.
        if (!WalkMath.facingHeading(playerYaw, predictedYaw, WALK_ALIGN_DEG)) {
            input.forward = false;
            input.strafe = 0f;
            input.sprint = false;
            input.jump = false; // don't hop in place while turning to face the heading
        }

        input.targetYaw = targetYaw;
        input.predictedYaw = predictedYaw;
        input.targetPitch = WalkMath.computeWalkPitch(mc.player.getEyeY(), target.getY() + 1.0, horizontalDist);

        return input;
    }

    /**
     * Apply movement input to player
     */
    public void applyMovement(MovementInput input) {
        if (mc.player == null) return;

        // Set movement keys
        mc.options.forwardKey.setPressed(input.forward);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(input.strafe < -0.1);
        mc.options.rightKey.setPressed(input.strafe > 0.1);
        mc.options.jumpKey.setPressed(input.jump);
        mc.options.sprintKey.setPressed(input.sprint);
    }

    /**
     * Release all movement keys
     */
    public void releaseAllKeys() {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
    }

    /**
     * Movement input data class
     */
    public static class MovementInput {
        public boolean forward = false;
        public float strafe = 0; // -1 = left, 1 = right
        public boolean jump = false;
        public boolean sprint = false;
        public float targetYaw = 0;
        public float targetPitch = 0;
        public float predictedYaw = 0; // look-ahead heading for pre-rotation
    }

    // Setters
    public void setReachDistance(double reachDistance) {
        this.reachDistance = reachDistance;
    }

    public void setSprintDistance(double sprintDistance) {
        this.sprintDistance = sprintDistance;
    }

    public void setAllowSprint(boolean allowSprint) {
        this.allowSprint = allowSprint;
    }

    public void setAllowJump(boolean allowJump) {
        this.allowJump = allowJump;
    }

    /**
     * Calculate horizontal distance between two positions (ignoring Y)
     */
    private double getHorizontalDistance(Vec3d from, Vec3d to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    /**
     * Check if a waypoint is valid (we can actually reach it)
     */
    private boolean isValidWaypoint(BlockPos pos) {
        if (mc.world == null) return true; // Assume valid if no world

        // First check if it's a valid standing position
        if (MovementHelper.isSafeToStandAt(mc.world, pos)) {
            return true;
        }

        // Also accept if the position below is valid (we might be going down stairs)
        if (MovementHelper.isSafeToStandAt(mc.world, pos.down())) {
            return true;
        }

        // Accept if position above is valid (might need to jump up)
        if (MovementHelper.isSafeToStandAt(mc.world, pos.up())) {
            return true;
        }

        // Check if player is already very close - then accept any passable position
        if (mc.player != null) {
            double dist = mc.player.getBlockPos().getSquaredDistance(pos);
            if (dist < 9) { // Within 3 blocks
                // Accept if we can walk through it
                if (MovementHelper.canWalkThrough(mc.world, pos)) {
                    return true;
                }
                // Accept if it's just air (we might be jumping over)
                return mc.world.getBlockState(pos).isAir();
            }
        }

        return false;
    }
}
