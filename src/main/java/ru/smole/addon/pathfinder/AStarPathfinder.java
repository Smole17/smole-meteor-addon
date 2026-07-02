package ru.smole.addon.pathfinder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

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
    private final int[][] moves;

    // Per-search memo of block verdicts: the same neighbour cell is evaluated
    // from many parent nodes, and the world does not change during one search.
    private final BlockVerdictCache walkThroughCache = new BlockVerdictCache();
    private final BlockVerdictCache safeToStandCache = new BlockVerdictCache();
    private final BlockVerdictCache canFitCache = new BlockVerdictCache();

    private boolean calculating = false;

    public AStarPathfinder() {
        this(10000, 3, true, true);
    }

    public AStarPathfinder(int maxIterations, int maxFallHeight, boolean allowDiagonal, boolean allowJump) {
        this.maxIterations = maxIterations;
        this.maxFallHeight = maxFallHeight;
        this.allowDiagonal = allowDiagonal;
        this.allowJump = allowJump;
        this.moves = buildMoves();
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

        // World state is constant for this call; verdicts from a previous call
        // are stale (mining changed the world) so start each search fresh.
        walkThroughCache.clear();
        safeToStandCache.clear();
        canFitCache.clear();

        PriorityQueue<PathNode> openSet = new PriorityQueue<>(
                Comparator.comparingDouble(n -> n.fCost)
        );
        Map<Long, PathNode> allNodes = new HashMap<>();
        Set<Long> closed = new HashSet<>();

        PathNode startNode = new PathNode(start.getX(), start.getY(), start.getZ(), goal);
        startNode.gCost = 0;
        startNode.fCost = startNode.hCost;
        openSet.add(startNode);
        allNodes.put(BlockPos.asLong(start.getX(), start.getY(), start.getZ()), startNode);

        PathNode closestNode = startNode;
        double closestDistance = startNode.hCost;

        int iterations = 0;

        while (!openSet.isEmpty() && calculating && iterations < maxIterations) {
            PathNode current = openSet.poll();

            // Lazy deletion: a node can sit in the queue multiple times with
            // stale priorities; only the first (best) poll is expanded.
            if (!closed.add(BlockPos.asLong(current.x, current.y, current.z))) continue;

            iterations++;

            if (current.hCost < closestDistance) {
                closestNode = current;
                closestDistance = current.hCost;
            }

            if (current.x == goal.getX() && current.y == goal.getY() && current.z == goal.getZ()) {
                calculating = false;
                return reconstructPath(current);
            }

            for (int[] move : moves) {
                int nx = current.x + move[0];
                int ny = current.y + move[1];
                int nz = current.z + move[2];

                long key = BlockPos.asLong(nx, ny, nz);
                if (closed.contains(key)) continue;

                double moveCost = calculateMoveCost(world, current.x, current.y, current.z, nx, ny, nz, move);
                if (moveCost >= INF_COST) continue;

                PathNode neighbor = allNodes.get(key);
                if (neighbor == null) {
                    neighbor = new PathNode(nx, ny, nz, goal);
                    allNodes.put(key, neighbor);
                }

                double tentativeG = current.gCost + moveCost;
                if (tentativeG < neighbor.gCost) {
                    neighbor.parent = current;
                    neighbor.gCost = tentativeG;
                    neighbor.fCost = tentativeG + neighbor.hCost;
                    openSet.add(neighbor); // re-insert; stale copies skipped via `closed`
                }
            }
        }

        calculating = false;

        if (closestNode != startNode && closestDistance < startNode.hCost) {
            return reconstructPath(closestNode);
        }

        return null;
    }

    /**
     * Get all possible movement directions
     * Based on reference pathfinder Moves enum
     */
    private int[][] buildMoves() {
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

        // Check if chunk is loaded
        if (!world.isChunkLoaded(toX >> 4, toZ >> 4)) {
            return INF_COST;
        }

        boolean isDiagonal = move[0] != 0 && move[2] != 0;
        boolean isAscending = move[1] > 0;
        boolean isDescending = move[1] < 0;

        // Jump arc needs headroom above the CURRENT position only; the
        // destination itself is validated by isSafeToStandAt (2 blocks tall).
        if (isAscending && !walkThrough(world, new BlockPos(fromX, fromY + 2, fromZ))) {
            return INF_COST;
        }

        // Check if destination is valid (can stand there)
        if (!safeToStand(world, to)) {
            // Maybe we can fall to a safe position (only for flat cardinal moves)
            if (move[1] == 0 && !isDiagonal) {
                if (!canFit(world, to)) return INF_COST;
                int fallDist = MovementHelper.getFallDistance(world, to);
                if (fallDist > 0 && fallDist <= maxFallHeight) {
                    BlockPos landingPos = to.down(fallDist);
                    if (safeToStand(world, landingPos)) {
                        boolean canFall = true;
                        for (int i = 1; i < fallDist; i++) {
                            if (!walkThrough(world, to.down(i))) {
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

        // Diagonal movement
        if (isDiagonal) {
            BlockPos side1 = new BlockPos(fromX + move[0], fromY, fromZ);
            BlockPos side2 = new BlockPos(fromX, fromY, fromZ + move[2]);

            boolean canPassSide1 = canFit(world, side1);
            boolean canPassSide2 = canFit(world, side2);

            if (!canPassSide1 && !canPassSide2) {
                return INF_COST;
            }
            cost = DIAGONAL_COST;

            if (isAscending) {
                cost += JUMP_COST;
            } else if (isDescending) {
                cost += FALL_COST * Math.abs(move[1]);
            }
        }
        // Ascending (jumping up 1 block)
        else if (isAscending) {
            cost = JUMP_COST;
        }
        // Descending (drop down 1+ blocks)
        else if (isDescending) {
            int fallHeight = Math.abs(move[1]);

            // Check that the path is clear for falling
            for (int i = 0; i < fallHeight; i++) {
                BlockPos fallPos = new BlockPos(toX, fromY - i, toZ);
                if (!walkThrough(world, fallPos)) {
                    return INF_COST;
                }
            }

            cost = WALK_COST + fallHeight * FALL_COST;
        }
        // Normal horizontal walk
        else {
            cost = WALK_COST;
        }

        return cost;
    }

    // Cached wrappers over the hot MovementHelper predicates. Same position is
    // asked about by many neighbouring expansions; the verdict is stable within
    // one search, so memoize it by packed BlockPos long.
    private boolean walkThrough(World world, BlockPos pos) {
        return walkThroughCache.compute(pos.asLong(), () -> MovementHelper.canWalkThrough(world, pos));
    }

    private boolean safeToStand(World world, BlockPos pos) {
        return safeToStandCache.compute(pos.asLong(), () -> MovementHelper.isSafeToStandAt(world, pos));
    }

    private boolean canFit(World world, BlockPos pos) {
        return canFitCache.compute(pos.asLong(), () -> MovementHelper.canFitAt(world, pos));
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
     * Smooth the path using line-of-sight checks. Only same-Y runs may be
     * merged: collapsing step-ups produced 2-block rises the executor cannot
     * climb.
     */
    public List<BlockPos> smoothPath(List<BlockPos> path) {
        if (path == null || path.size() <= 2) return path;

        List<BlockPos> smoothed = new ArrayList<>();
        smoothed.add(path.get(0));

        int current = 0;
        while (current < path.size() - 1) {
            int furthest = current + 1;

            for (int i = path.size() - 1; i > current + 1; i--) {
                if (isSameYRun(path, current, i) && hasLineOfSight(path.get(current), path.get(i))) {
                    furthest = i;
                    break;
                }
            }

            smoothed.add(path.get(furthest));
            current = furthest;
        }

        return smoothed;
    }

    private boolean isSameYRun(List<BlockPos> path, int from, int to) {
        int y = path.get(from).getY();
        for (int i = from + 1; i <= to; i++) {
            if (path.get(i).getY() != y) return false;
        }
        return true;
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
