package ru.smole.addon.pathfinder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * A* Pathfinder implementation based on reference code
 */
public class AStarPathfinder {
    private static final MinecraftClient mc = MinecraftClient.getInstance();

    // Movement costs
    private static final double WALK_COST = 1.0;
    private static final double DIAGONAL_COST = 1.414;
    private static final double JUMP_COST = 2.0;
    private static final double FALL_COST = 0.5;
    private static final double INF_COST = 1e6;

    // Pathfinder settings
    private final int maxIterations;
    private final int maxFallHeight;
    private final boolean allowDiagonal;
    private final boolean allowJump;

    private boolean calculating = false;

    public AStarPathfinder() {
        this(10000, 3, true, true);
    }

    public AStarPathfinder(int maxIterations, int maxFallHeight, boolean allowDiagonal, boolean allowJump) {
        this.maxIterations = maxIterations;
        this.maxFallHeight = maxFallHeight;
        this.allowDiagonal = allowDiagonal;
        this.allowJump = allowJump;
    }

    /**
     * Calculate path from start to goal
     *
     * @return List of BlockPos representing the path, or null if no path found
     */
    public List<BlockPos> findPath(BlockPos start, BlockPos goal) {
        if (mc.world == null) return null;
        return findPath(mc.world, start, goal);
    }

    public List<BlockPos> findPath(World world, BlockPos start, BlockPos goal) {
        calculating = true;

        // Open set (nodes to evaluate) - priority queue sorted by fCost
        PriorityQueue<PathNode> openSet = new PriorityQueue<>(
                Comparator.comparingDouble(n -> n.fCost)
        );

        // Closed set (already evaluated nodes)
        Map<Long, PathNode> allNodes = new HashMap<>();

        // Initialize start node
        PathNode startNode = new PathNode(start.getX(), start.getY(), start.getZ(), goal);
        startNode.gCost = 0;
        startNode.fCost = startNode.hCost;
        openSet.add(startNode);
        allNodes.put(PathNode.hash(start.getX(), start.getY(), start.getZ()), startNode);

        // Track closest node to goal (for partial path)
        PathNode closestNode = startNode;
        double closestDistance = startNode.hCost;

        int iterations = 0;

        while (!openSet.isEmpty() && calculating && iterations < maxIterations) {
            iterations++;

            PathNode current = openSet.poll();

            // Update closest node
            if (current.hCost < closestDistance) {
                closestNode = current;
                closestDistance = current.hCost;
            }

            // Check if we reached the goal
            if (current.x == goal.getX() && current.y == goal.getY() && current.z == goal.getZ()) {
                calculating = false;
                return reconstructPath(current);
            }

            // Evaluate neighbors
            for (int[] move : getMoves()) {
                int nx = current.x + move[0];
                int ny = current.y + move[1];
                int nz = current.z + move[2];

                // Calculate movement cost
                double moveCost = calculateMoveCost(world, current.x, current.y, current.z, nx, ny, nz, move);
                if (moveCost >= INF_COST) continue;

                long hash = PathNode.hash(nx, ny, nz);
                PathNode neighbor = allNodes.get(hash);

                if (neighbor == null) {
                    neighbor = new PathNode(nx, ny, nz, goal);
                    allNodes.put(hash, neighbor);
                }

                double tentativeG = current.gCost + moveCost;

                if (tentativeG < neighbor.gCost) {
                    neighbor.parent = current;
                    neighbor.gCost = tentativeG;
                    neighbor.fCost = tentativeG + neighbor.hCost;

                    if (!openSet.contains(neighbor)) {
                        openSet.add(neighbor);
                    }
                }
            }
        }

        calculating = false;

        // Return partial path to closest node if no complete path found
        if (closestNode != startNode && closestDistance < startNode.hCost) {
            return reconstructPath(closestNode);
        }

        return null;
    }

    /**
     * Get all possible movement directions
     * Based on reference pathfinder Moves enum
     */
    private int[][] getMoves() {
        List<int[]> moves = new ArrayList<>();

        // TRAVERSE - Cardinal directions (flat) - like TRAVERSE_NORTH/SOUTH/EAST/WEST
        moves.add(new int[]{1, 0, 0});
        moves.add(new int[]{-1, 0, 0});
        moves.add(new int[]{0, 0, 1});
        moves.add(new int[]{0, 0, -1});

        // DIAGONAL - like DIAGONAL_NORTHEAST etc
        if (allowDiagonal) {
            moves.add(new int[]{1, 0, 1});
            moves.add(new int[]{1, 0, -1});
            moves.add(new int[]{-1, 0, 1});
            moves.add(new int[]{-1, 0, -1});
        }

        if (allowJump) {
            // ASCEND - Jump up 1 block + move forward - like ASCEND_NORTH etc
            moves.add(new int[]{1, 1, 0});
            moves.add(new int[]{-1, 1, 0});
            moves.add(new int[]{0, 1, 1});
            moves.add(new int[]{0, 1, -1});

            // Gap jumps (jump over 1 block gap) - horizontal distance 2
            moves.add(new int[]{2, 0, 0});
            moves.add(new int[]{-2, 0, 0});
            moves.add(new int[]{0, 0, 2});
            moves.add(new int[]{0, 0, -2});

            // Gap jumps with elevation change (+1 or -1)
            moves.add(new int[]{2, 1, 0});
            moves.add(new int[]{-2, 1, 0});
            moves.add(new int[]{0, 1, 2});
            moves.add(new int[]{0, 1, -2});
            moves.add(new int[]{2, -1, 0});
            moves.add(new int[]{-2, -1, 0});
            moves.add(new int[]{0, -1, 2});
            moves.add(new int[]{0, -1, -2});

            // Diagonal ascend (jump up 1 while moving diagonally)
            if (allowDiagonal) {
                moves.add(new int[]{1, 1, 1});
                moves.add(new int[]{1, 1, -1});
                moves.add(new int[]{-1, 1, 1});
                moves.add(new int[]{-1, 1, -1});
            }
        }

        // DESCEND - Drop down 1 block - like DESCEND_NORTH etc
        moves.add(new int[]{1, -1, 0});
        moves.add(new int[]{-1, -1, 0});
        moves.add(new int[]{0, -1, 1});
        moves.add(new int[]{0, -1, -1});

        // Drop down 2 blocks (if maxFallHeight allows)
        if (maxFallHeight >= 2) {
            moves.add(new int[]{1, -2, 0});
            moves.add(new int[]{-1, -2, 0});
            moves.add(new int[]{0, -2, 1});
            moves.add(new int[]{0, -2, -1});
        }

        // Drop down 3 blocks (if maxFallHeight allows)
        if (maxFallHeight >= 3) {
            moves.add(new int[]{1, -3, 0});
            moves.add(new int[]{-1, -3, 0});
            moves.add(new int[]{0, -3, 1});
            moves.add(new int[]{0, -3, -1});
        }

        // Diagonal descend
        if (allowDiagonal) {
            moves.add(new int[]{1, -1, 1});
            moves.add(new int[]{1, -1, -1});
            moves.add(new int[]{-1, -1, 1});
            moves.add(new int[]{-1, -1, -1});
        }

        return moves.toArray(new int[0][]);
    }

    /**
     * Calculate the cost of moving from one position to another
     * Based on reference pathfinder logic with height difference handling
     */
    private double calculateMoveCost(World world, int fromX, int fromY, int fromZ, int toX, int toY, int toZ, int[] move) {
        BlockPos to = new BlockPos(toX, toY, toZ);
        BlockPos from = new BlockPos(fromX, fromY, fromZ);

        // Check if chunk is loaded
        if (!world.isChunkLoaded(toX >> 4, toZ >> 4)) {
            return INF_COST;
        }

        // Calculate horizontal distance
        int horizDist = Math.abs(move[0]) + Math.abs(move[2]);
        boolean isDiagonal = move[0] != 0 && move[2] != 0;
        boolean isAscending = move[1] > 0;
        boolean isDescending = move[1] < 0;

        // Check head clearance for any vertical movement or jump
        if (isAscending || horizDist >= 2) {
            BlockPos headSpace = new BlockPos(fromX, fromY + 2, fromZ);
            if (!MovementHelper.canWalkThrough(world, headSpace)) {
                return INF_COST;
            }
        }

        // Check destination walkability
        if (!MovementHelper.canWalkThrough(world, new BlockPos(toX, toY + 1, toZ)) ||
                !MovementHelper.canWalkThrough(world, new BlockPos(toX, toY + 2, toZ))) {
            return INF_COST;
        }

        // Check if destination is valid (can stand there)
        if (!MovementHelper.isSafeToStandAt(world, to)) {
            // Maybe we can fall to a safe position (only for horizontal moves without Y change)
            if (move[1] == 0 && horizDist <= 2) {
                int fallDist = MovementHelper.getFallDistance(world, to);
                if (fallDist > 0 && fallDist <= maxFallHeight) {
                    BlockPos landingPos = to.down(fallDist);
                    if (MovementHelper.isSafeToStandAt(world, landingPos)) {
                        // Check path through air is clear
                        boolean canFall = true;
                        for (int i = 1; i < fallDist; i++) {
                            if (!MovementHelper.canWalkThrough(world, to.down(i))) {
                                canFall = false;
                                break;
                            }
                        }
                        if (canFall) {
                            return WALK_COST + fallDist * FALL_COST;
                        }
                    }
                }
            }
            return INF_COST;
        }

        double cost;

        // Gap jump (2 blocks horizontal in one direction)
        if (horizDist == 2 && !isDiagonal) {
            // Check that we can pass through the air above the gap
            int midX = fromX + move[0] / 2;
            int midZ = fromZ + move[2] / 2;
            BlockPos midLow = new BlockPos(midX, fromY, midZ);
            BlockPos midHigh = new BlockPos(midX, fromY + 1, midZ);
            BlockPos midTop = new BlockPos(midX, fromY + 2, midZ);

            if (!MovementHelper.canWalkThrough(world, midLow) ||
                    !MovementHelper.canWalkThrough(world, midHigh) ||
                    !MovementHelper.canWalkThrough(world, midTop)) {
                return INF_COST;
            }

            // Gap jump with height change
            if (isAscending) {
                // Check extra head room at destination
                if (!MovementHelper.canWalkThrough(world, new BlockPos(toX, toY + 3, toZ))) {
                    return INF_COST;
                }
                cost = JUMP_COST * 2.0;
            } else if (isDescending) {
                cost = JUMP_COST * 1.2;
            } else {
                cost = JUMP_COST * 1.5;
            }
        }
        // Diagonal movement
        else if (isDiagonal) {
            // Check both adjacent blocks for diagonal movement
            BlockPos side1 = new BlockPos(fromX + move[0], fromY, fromZ);
            BlockPos side2 = new BlockPos(fromX, fromY, fromZ + move[2]);

            // Need to be able to fit through at least one side
            boolean canPassSide1 = MovementHelper.canWalkThrough(world, side1) &&
                    MovementHelper.canWalkThrough(world, side1.up());
            boolean canPassSide2 = MovementHelper.canWalkThrough(world, side2) &&
                    MovementHelper.canWalkThrough(world, side2.up());

            if (!canPassSide1 && !canPassSide2) {
                return INF_COST;
            }
            cost = DIAGONAL_COST;

            // If diagonal with ascend/descend
            if (isAscending) {
                cost += JUMP_COST;
            } else if (isDescending) {
                cost += FALL_COST * Math.abs(move[1]);
            }
        }
        // Ascending (jumping up 1 block)
        else if (isAscending) {
            // Extra check for head room above destination
            if (!MovementHelper.canWalkThrough(world, new BlockPos(toX, toY + 3, toZ))) {
                return INF_COST;
            }
            cost = JUMP_COST;
        }
        // Descending (drop down 1+ blocks)
        else if (isDescending) {
            int fallHeight = Math.abs(move[1]);

            // Check that the path is clear for falling
            for (int i = 0; i < fallHeight; i++) {
                BlockPos fallPos = new BlockPos(toX, fromY - i, toZ);
                if (!MovementHelper.canWalkThrough(world, fallPos)) {
                    return INF_COST;
                }
            }

            // Cost increases with fall height
            cost = WALK_COST + fallHeight * FALL_COST;
        }
        // Normal horizontal walk
        else {
            cost = WALK_COST;
        }

        return cost;
    }

    /**
     * Reconstruct path from goal node back to start
     */
    private List<BlockPos> reconstructPath(PathNode endNode) {
        List<BlockPos> path = new ArrayList<>();
        PathNode current = endNode;

        while (current != null) {
            path.add(0, current.getBlockPos());
            current = current.parent;
        }

        return path;
    }

    /**
     * Smooth the path using line-of-sight checks
     */
    public List<BlockPos> smoothPath(List<BlockPos> path) {
        if (path == null || path.size() <= 2) return path;

        List<BlockPos> smoothed = new ArrayList<>();
        smoothed.add(path.get(0));

        int current = 0;
        while (current < path.size() - 1) {
            int furthest = current + 1;

            // Find furthest visible point
            for (int i = path.size() - 1; i > current + 1; i--) {
                if (hasLineOfSight(path.get(current), path.get(i))) {
                    furthest = i;
                    break;
                }
            }

            smoothed.add(path.get(furthest));
            current = furthest;
        }

        return smoothed;
    }

    /**
     * Check if there's a clear line of sight between two positions
     */
    private boolean hasLineOfSight(BlockPos from, BlockPos to) {
        if (mc.world == null) return false;

        // Simple Bresenham-like check
        int dx = to.getX() - from.getX();
        int dy = to.getY() - from.getY();
        int dz = to.getZ() - from.getZ();

        int steps = Math.max(Math.max(Math.abs(dx), Math.abs(dy)), Math.abs(dz));
        if (steps == 0) return true;

        double stepX = (double) dx / steps;
        double stepY = (double) dy / steps;
        double stepZ = (double) dz / steps;

        for (int i = 1; i < steps; i++) {
            int x = from.getX() + (int) Math.round(stepX * i);
            int y = from.getY() + (int) Math.round(stepY * i);
            int z = from.getZ() + (int) Math.round(stepZ * i);

            BlockPos pos = new BlockPos(x, y, z);
            if (!MovementHelper.isSafeToStandAt(mc.world, pos)) {
                return false;
            }
        }

        return true;
    }

    /**
     * Stop pathfinding calculation
     */
    public void stop() {
        calculating = false;
    }

    public boolean isCalculating() {
        return calculating;
    }
}
