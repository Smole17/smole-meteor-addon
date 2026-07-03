# SuperMiner Pathfinding & Target-Selection Performance — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make SuperMiner's route computation and target-block selection multi-fold faster (and freeze-free) by moving A\* off the client thread behind a cached block accessor, upgrading the A\* data structures, and consolidating + caching the per-tick target-selection work — without changing any tuned mining/aim/cadence/mine-vs-walk behavior.

**Architecture:** Introduce a predicate-level seam (`PathAccess`) so the whole A\* is unit-testable on an in-memory grid and provably path-equivalent before/after. Back the production `PathAccess` with a cached `BlockStateAccessor` reading from an immutable `ChunkSnapshot`, which lets the search run on a background thread. Replace the `PriorityQueue`+lazy-deletion machinery with a decrease-key `BinaryHeapOpenSet` + fastutil node map + reused neighbor struct. On the selection side, memoize per-block work in a `BlockEval` cache that persists across ticks with targeted invalidation, and reuse the active path until it is provably invalid.

**Tech Stack:** Java 17 source, Fabric/Meteor addon (MC 1.21.x per `gradle.properties`), JUnit 5, fastutil (already on classpath), Lombok (available).

## Global Constraints

- **Build/test with JDK 21.** Default JDK 25 breaks Lombok. Prefix gradle: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew …`.
- **Preserve behavior (invariants — never change):** chosen block & order; aim/rotation easing, scatter, Bezier (`EaseRotation`/`FaceScatter`/`SweepAimController`); break cadence/timing (`BreakCadenceController`/`BreakTiming`); mine-vs-walk / dig-down safety (`MineVsWalkPolicy`/`DigDownPolicy`); A\* heuristic, move set, movement costs, `maxIterations` cap, and closest-node partial-path fallback; `scanBlocks` `range*3` cube semantics.
- **Only accepted behavior delta:** among equal-`fCost` paths, tie-break order may differ (already non-deterministic); and cross-tick caches may be ≤1 tick stale on a missed invalidation (self-corrects).
- **Threading rule:** the worker thread touches ONLY the immutable `ChunkSnapshot` — never `mc.world`/`mc.player`. All live-world access and player movement stay on the client thread.
- **fastutil:** use `it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap` / `Long2BooleanOpenHashMap` (already used in `AutoInventoryClick`). No new dependencies.
- **Test packages mirror `src/main/java`** under `src/test/java`. Tests must run without bootstrapping Minecraft (follow `BlockVerdictCacheTest`/`MineVsWalkPolicyTest` — pure Java only).
- **Commits:** end messages with the repo's `Co-Authored-By: Claude Opus 4.8` + `Claude-Session:` trailers (copy from an existing commit). Work stays on branch `feat/superminer-pathfinding-perf`.
- **Spec:** `docs/superpowers/specs/2026-07-03-superminer-pathfinding-perf-design.md`.

---

## File Structure

```
src/main/java/ru/smole/addon/pathfinder/
  PathAccess.java          (new)  predicate seam the A* consumes (booleans/ints, no BlockState)
  MovementResult.java      (new)  reused {x,y,z,cost} for neighbor expansion
  BinaryHeapOpenSet.java   (new)  decrease-key open set (heapPosition on PathNode)
  PathNode.java            (edit) + heapPosition, mutable cost fields, static long hash
  AStarPathfinder.java     (edit) findPath(PathAccess,...) using heap + fastutil + MovementResult
  MovementHelper.java      (edit) int-coordinate overloads over a get(x,y,z) supplier
  ChunkSnapshot.java       (new)  immutable snapshot of loaded WorldChunk refs (main-thread capture)
  SnapshotBlockView.java   (new)  BlockView over the snapshot (off-thread getCollisionShape/raycast)
  BlockStateAccessor.java  (new)  fast get(x,y,z) with last-chunk cache; single verdict cache on top
  WorldPathAccess.java     (new)  production PathAccess = BlockStateAccessor + MovementHelper semantics
  PathfindingService.java  (new)  single background thread, generation counter, requestStop, apply hop
  PathReuse.java           (new)  pure predicate: may the active path be reused this tick?

src/main/java/ru/smole/addon/feature/superminer/
  BlockEval.java           (new)  per-block memo {state, hardness, breakDelta, breakTicks, accessible, aimPoint}
  EvalInvalidation.java    (new)  pure: which cache entries to drop on break / eye-move

src/main/java/ru/smole/addon/feature/
  SuperMiner.java          (edit) async calculatePath; BlockEval-backed selection; path reuse; gate findNextTarget

src/test/java/ru/smole/addon/pathfinder/
  GridPathAccess.java      (new)  in-memory PathAccess test double
  GridPathAccessTest.java  (new)
  AStarPathfinderTest.java (new)  path correctness + old-vs-new equivalence
  BinaryHeapOpenSetTest.java (new)
  PathReuseTest.java       (new)
src/test/java/ru/smole/addon/feature/superminer/
  EvalInvalidationTest.java (new)
```

---

# PHASE 1 — Predicate seam + cached accessor (synchronous, path-preserving)

## Task 1: `PathAccess` seam + grid test double

**Files:**
- Create: `src/main/java/ru/smole/addon/pathfinder/PathAccess.java`
- Create: `src/test/java/ru/smole/addon/pathfinder/GridPathAccess.java`
- Test: `src/test/java/ru/smole/addon/pathfinder/GridPathAccessTest.java`

**Interfaces:**
- Produces: `interface PathAccess` with `boolean isChunkLoaded(int cx,int cz)`, `boolean canWalkThrough(int x,int y,int z)`, `boolean canStandOn(int x,int y,int z)`, `boolean canFitAt(int x,int y,int z)`, `boolean isSafeToStandAt(int x,int y,int z)`, `int getFallDistance(int x,int y,int z)`. `GridPathAccess` implements it from a `String[]` layered grid for tests.

- [ ] **Step 1: Write the interface**

Create `PathAccess.java`:

```java
package ru.smole.addon.pathfinder;

/**
 * Everything {@link AStarPathfinder} needs to know about the world, as plain
 * predicates over integer coordinates. Decoupling the search from Minecraft
 * classes lets the whole A* run (and be unit-tested) on an in-memory grid, and
 * lets the production implementation read from an immutable off-thread snapshot.
 */
public interface PathAccess {
    boolean isChunkLoaded(int chunkX, int chunkZ);
    boolean canWalkThrough(int x, int y, int z);
    boolean canStandOn(int x, int y, int z);
    boolean canFitAt(int x, int y, int z);
    boolean isSafeToStandAt(int x, int y, int z);
    int getFallDistance(int x, int y, int z);
}
```

- [ ] **Step 2: Write the failing test for the grid double**

Create `GridPathAccessTest.java`:

```java
package ru.smole.addon.pathfinder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GridPathAccessTest {

    // y=1 layer on top of y=0 layer. '#'=solid, ' '=air. Grid is x (cols) by z (rows).
    private GridPathAccess flatFloor() {
        return new GridPathAccess(new String[][]{
                { "###", "###", "###" }, // y=0 floor
                { "   ", "   ", "   " }, // y=1 air
                { "   ", "   ", "   " }, // y=2 air
        });
    }

    @Test
    void solid_is_not_walkthrough_air_is() {
        GridPathAccess g = flatFloor();
        assertFalse(g.canWalkThrough(0, 0, 0));
        assertTrue(g.canWalkThrough(0, 1, 0));
    }

    @Test
    void stand_on_floor_is_safe() {
        GridPathAccess g = flatFloor();
        assertTrue(g.isSafeToStandAt(1, 1, 1)); // feet at y=1, floor at y=0, head at y=2 air
        assertTrue(g.canStandOn(1, 0, 1));
    }

    @Test
    void fall_distance_counts_air_below() {
        GridPathAccess g = new GridPathAccess(new String[][]{
                { "#" }, // y=0 solid
                { " " }, // y=1 air
                { " " }, // y=2 air (feet here)
        });
        assertEquals(1, g.getFallDistance(0, 2, 0)); // from y=2, one air (y=1) then floor y=0
    }

    @Test
    void unloaded_outside_grid() {
        GridPathAccess g = flatFloor();
        assertFalse(g.isChunkLoaded(10, 10));
        assertTrue(g.isChunkLoaded(0, 0));
    }
}
```

- [ ] **Step 3: Run it, verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*GridPathAccessTest"`
Expected: FAIL — `GridPathAccess` does not exist (compile error).

- [ ] **Step 4: Implement the grid double**

Create `GridPathAccess.java` in `src/test`:

```java
package ru.smole.addon.pathfinder;

/**
 * In-memory {@link PathAccess} for unit tests. Grid is indexed [y][z] as a
 * String whose characters are x. '#' = solid (stand-on + blocks), any other
 * char = passable air. Everything outside the grid is treated as air but its
 * chunk (16x16) reports unloaded only when fully outside the populated area.
 */
public final class GridPathAccess implements PathAccess {
    private final String[][] layers; // [y][z] -> row where char index is x
    private final int sizeY, sizeZ, sizeX;

    public GridPathAccess(String[][] layers) {
        this.layers = layers;
        this.sizeY = layers.length;
        this.sizeZ = layers[0].length;
        this.sizeX = layers[0][0].length();
    }

    private char cell(int x, int y, int z) {
        if (y < 0 || y >= sizeY || z < 0 || z >= sizeZ || x < 0 || x >= sizeX) return ' ';
        return layers[y][z].charAt(x);
    }

    private boolean solid(int x, int y, int z) {
        return cell(x, y, z) == '#';
    }

    @Override
    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        // Populated grid sits in chunk (0,0); anything else is "unloaded".
        return chunkX == 0 && chunkZ == 0;
    }

    @Override
    public boolean canWalkThrough(int x, int y, int z) {
        return !solid(x, y, z);
    }

    @Override
    public boolean canStandOn(int x, int y, int z) {
        return solid(x, y, z);
    }

    @Override
    public boolean canFitAt(int x, int y, int z) {
        return canWalkThrough(x, y, z) && canWalkThrough(x, y + 1, z);
    }

    @Override
    public boolean isSafeToStandAt(int x, int y, int z) {
        return canFitAt(x, y, z) && canStandOn(x, y - 1, z);
    }

    @Override
    public int getFallDistance(int x, int y, int z) {
        int fall = 0;
        int cy = y - 1;
        while (!canStandOn(x, cy, z) && fall < 256) {
            if (!canWalkThrough(x, cy, z)) return Integer.MAX_VALUE;
            fall++;
            cy--;
        }
        return fall;
    }
}
```

- [ ] **Step 5: Run tests, verify pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*GridPathAccessTest"`
Expected: PASS (4 tests).

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/pathfinder/PathAccess.java \
        src/test/java/ru/smole/addon/pathfinder/GridPathAccess.java \
        src/test/java/ru/smole/addon/pathfinder/GridPathAccessTest.java
git commit -m "feat(pathfinder): PathAccess seam + in-memory grid test double

<trailers>"
```

---

## Task 2: Refactor A\* onto `PathAccess` (keep PriorityQueue), lock behavior with tests

**Files:**
- Modify: `src/main/java/ru/smole/addon/pathfinder/AStarPathfinder.java` (add `findPath(PathAccess, BlockPos, BlockPos)`; make `calculateMoveCost` read from `PathAccess`)
- Test: `src/test/java/ru/smole/addon/pathfinder/AStarPathfinderTest.java`

**Interfaces:**
- Consumes: `PathAccess` (Task 1).
- Produces: `List<BlockPos> AStarPathfinder.findPath(PathAccess access, BlockPos start, BlockPos goal)` — same result as the current world-based search. The existing `findPath(World,...)` becomes a thin wrapper building a `WorldPathAccess` (Task 4).

- [ ] **Step 1: Write failing tests capturing current A\* behavior**

Create `AStarPathfinderTest.java`:

```java
package ru.smole.addon.pathfinder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

class AStarPathfinderTest {

    private static String[][] openField(int sx, int sz) {
        String floor = repeat('#', sx);
        String air = repeat(' ', sx);
        String[] y0 = new String[sz], y1 = new String[sz], y2 = new String[sz];
        for (int z = 0; z < sz; z++) { y0[z] = floor; y1[z] = air; y2[z] = air; }
        return new String[][]{ y0, y1, y2 };
    }

    private static String repeat(char c, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(c);
        return b.toString();
    }

    @Test
    void straight_line_on_open_floor() {
        GridPathAccess g = new GridPathAccess(openField(8, 3));
        AStarPathfinder pf = new AStarPathfinder(10000, 3, true, true);
        List<BlockPos> path = pf.findPath(g, new BlockPos(0, 1, 1), new BlockPos(6, 1, 1));
        assertNotNull(path);
        assertEquals(new BlockPos(0, 1, 1), path.get(0));
        assertEquals(new BlockPos(6, 1, 1), path.get(path.size() - 1));
    }

    @Test
    void routes_around_a_wall() {
        String[][] grid = openField(6, 5);
        // wall of solid at x=3 for z=0..3 in the walk layer (y=1), leaving a gap at z=4
        for (int z = 0; z <= 3; z++) {
            grid[1][z] = setChar(grid[1][z], 3, '#');
            grid[2][z] = setChar(grid[2][z], 3, '#');
        }
        GridPathAccess g = new GridPathAccess(grid);
        AStarPathfinder pf = new AStarPathfinder(10000, 3, true, true);
        List<BlockPos> path = pf.findPath(g, new BlockPos(0, 1, 1), new BlockPos(5, 1, 1));
        assertNotNull(path);
        // must detour through the z=4 gap (no cell with x==3 && z<=3)
        assertTrue(path.stream().noneMatch(p -> p.getX() == 3 && p.getZ() <= 3));
    }

    @Test
    void unreachable_goal_returns_closest_partial_or_null() {
        // Goal fully walled off; expect either null or a partial path that does
        // not reach the goal (closest-node fallback), never a path to the goal.
        String[][] grid = openField(6, 3);
        for (int z = 0; z < 3; z++) {
            grid[1][z] = setChar(grid[1][z], 4, '#');
            grid[2][z] = setChar(grid[2][z], 4, '#');
        }
        GridPathAccess g = new GridPathAccess(grid);
        AStarPathfinder pf = new AStarPathfinder(10000, 3, true, true);
        List<BlockPos> path = pf.findPath(g, new BlockPos(0, 1, 1), new BlockPos(5, 1, 1));
        if (path != null) {
            assertTrue(path.get(path.size() - 1).getX() < 4);
        }
    }

    private static String setChar(String s, int i, char c) {
        char[] a = s.toCharArray();
        a[i] = c;
        return new String(a);
    }
}
```

- [ ] **Step 2: Run, verify failure**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*AStarPathfinderTest"`
Expected: FAIL — no `findPath(PathAccess, …)` overload.

- [ ] **Step 3: Refactor `calculateMoveCost` + `findPath` onto `PathAccess`**

In `AStarPathfinder.java`: keep the current `PriorityQueue`/`closed`/`allNodes` structure for now. Replace the three cache wrappers and `calculateMoveCost(World,…)` with a `PathAccess`-based version. Add the new entry point and route the existing world entry point through it.

Replace the cache fields + `findPath(World,…)` body signature so the core loop takes `PathAccess access`:

```java
public List<BlockPos> findPath(PathAccess access, BlockPos start, BlockPos goal) {
    calculating = true;

    PriorityQueue<PathNode> openSet = new PriorityQueue<>(Comparator.comparingDouble(n -> n.fCost));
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
        if (!closed.add(BlockPos.asLong(current.x, current.y, current.z))) continue;
        iterations++;

        if (current.hCost < closestDistance) { closestNode = current; closestDistance = current.hCost; }
        if (current.x == goal.getX() && current.y == goal.getY() && current.z == goal.getZ()) {
            calculating = false;
            return reconstructPath(current);
        }

        for (int[] move : moves) {
            int nx = current.x + move[0], ny = current.y + move[1], nz = current.z + move[2];
            long key = BlockPos.asLong(nx, ny, nz);
            if (closed.contains(key)) continue;

            double moveCost = calculateMoveCost(access, current.x, current.y, current.z, nx, ny, nz, move);
            if (moveCost >= INF_COST) continue;

            PathNode neighbor = allNodes.get(key);
            if (neighbor == null) { neighbor = new PathNode(nx, ny, nz, goal); allNodes.put(key, neighbor); }

            double tentativeG = current.gCost + moveCost;
            if (tentativeG < neighbor.gCost) {
                neighbor.parent = current;
                neighbor.gCost = tentativeG;
                neighbor.fCost = tentativeG + neighbor.hCost;
                openSet.add(neighbor);
            }
        }
    }
    calculating = false;
    if (closestNode != startNode && closestDistance < startNode.hCost) return reconstructPath(closestNode);
    return null;
}
```

Rewrite `calculateMoveCost` to consume `PathAccess` (translate each `walkThrough(world,new BlockPos(...))` to `access.canWalkThrough(x,y,z)`, `safeToStand` → `access.isSafeToStandAt`, `canFit` → `access.canFitAt`, `getFallDistance` → `access.getFallDistance`, `isChunkLoaded` → `access.isChunkLoaded(toX>>4, toZ>>4)`). Preserve every branch and the cost constants exactly:

```java
private double calculateMoveCost(PathAccess a, int fromX, int fromY, int fromZ,
                                 int toX, int toY, int toZ, int[] move) {
    if (!a.isChunkLoaded(toX >> 4, toZ >> 4)) return INF_COST;

    boolean isDiagonal = move[0] != 0 && move[2] != 0;
    boolean isAscending = move[1] > 0;
    boolean isDescending = move[1] < 0;

    if (isAscending && !a.canWalkThrough(fromX, fromY + 2, fromZ)) return INF_COST;

    if (!a.isSafeToStandAt(toX, toY, toZ)) {
        if (move[1] == 0 && !isDiagonal) {
            if (!a.canFitAt(toX, toY, toZ)) return INF_COST;
            int fallDist = a.getFallDistance(toX, toY, toZ);
            if (fallDist > 0 && fallDist <= maxFallHeight) {
                if (a.isSafeToStandAt(toX, toY - fallDist, toZ)) {
                    boolean canFall = true;
                    for (int i = 1; i < fallDist; i++) {
                        if (!a.canWalkThrough(toX, toY - i, toZ)) { canFall = false; break; }
                    }
                    if (canFall) return WALK_COST + fallDist * FALL_COST;
                }
            }
        }
        return INF_COST;
    }

    double cost;
    if (isDiagonal) {
        boolean canPassSide1 = a.canFitAt(fromX + move[0], fromY, fromZ);
        boolean canPassSide2 = a.canFitAt(fromX, fromY, fromZ + move[2]);
        if (!canPassSide1 && !canPassSide2) return INF_COST;
        cost = DIAGONAL_COST;
        if (isAscending) cost += JUMP_COST;
        else if (isDescending) cost += FALL_COST * Math.abs(move[1]);
    } else if (isAscending) {
        cost = JUMP_COST;
    } else if (isDescending) {
        int fallHeight = Math.abs(move[1]);
        for (int i = 0; i < fallHeight; i++) {
            if (!a.canWalkThrough(toX, fromY - i, toZ)) return INF_COST;
        }
        cost = WALK_COST + fallHeight * FALL_COST;
    } else {
        cost = WALK_COST;
    }
    return cost;
}
```

Keep `smoothPath` for now (Task 4 moves its reads onto `PathAccess`). Remove the now-unused `BlockVerdictCache` fields and the `walkThrough/safeToStand/canFit` wrappers from this class (they move into `WorldPathAccess` in Task 4). Keep `findPath(World,…)`/`findPath(BlockPos,BlockPos)` compiling by temporarily delegating through an inline anonymous `PathAccess` that calls the existing `MovementHelper` statics (this is replaced in Task 4):

```java
public List<BlockPos> findPath(World world, BlockPos start, BlockPos goal) {
    return findPath(worldAccess(world), start, goal);
}

private static PathAccess worldAccess(World world) {
    return new PathAccess() {
        public boolean isChunkLoaded(int cx, int cz) { return world.isChunkLoaded(cx, cz); }
        public boolean canWalkThrough(int x,int y,int z){ return MovementHelper.canWalkThrough(world,new BlockPos(x,y,z)); }
        public boolean canStandOn(int x,int y,int z){ return MovementHelper.canStandOn(world,new BlockPos(x,y,z)); }
        public boolean canFitAt(int x,int y,int z){ return MovementHelper.canFitAt(world,new BlockPos(x,y,z)); }
        public boolean isSafeToStandAt(int x,int y,int z){ return MovementHelper.isSafeToStandAt(world,new BlockPos(x,y,z)); }
        public int getFallDistance(int x,int y,int z){ return MovementHelper.getFallDistance(world,new BlockPos(x,y,z)); }
    };
}
```

- [ ] **Step 4: Run tests, verify pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*AStarPathfinderTest" --tests "*GridPathAccessTest"`
Expected: PASS.

- [ ] **Step 5: Full build to confirm nothing else broke**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/pathfinder/AStarPathfinder.java \
        src/test/java/ru/smole/addon/pathfinder/AStarPathfinderTest.java
git commit -m "refactor(pathfinder): run A* against a PathAccess seam, lock behavior with grid tests

<trailers>"
```

---

## Task 3: `ChunkSnapshot` + `SnapshotBlockView` + `BlockStateAccessor`

**Files:**
- Create: `src/main/java/ru/smole/addon/pathfinder/ChunkSnapshot.java`
- Create: `src/main/java/ru/smole/addon/pathfinder/SnapshotBlockView.java`
- Create: `src/main/java/ru/smole/addon/pathfinder/BlockStateAccessor.java`

**Interfaces:**
- Produces: `ChunkSnapshot.capture(ClientWorld world, BlockPos center, int chunkRadius)` → `ChunkSnapshot`; `BlockStateAccessor(ChunkSnapshot)` with `BlockState get(int x,int y,int z)` and `SnapshotBlockView view()`.

> **API binding note (confirm against the MC version in `gradle.properties`, Yarn mappings):** loaded client chunks via `mc.world.getChunkManager()` (`ClientChunkManager`); per-chunk fetch `getWorldChunk(int chunkX, int chunkZ, boolean create)` (or iterate `world.getChunk(cx,cz)` and null-check `WorldChunk#isEmpty`). `WorldChunk#getBlockState(BlockPos)`, `#getFluidState(BlockPos)`. `BlockView` requires `getBlockState`, `getFluidState`, `getBlockEntity`, `getHeight`, `getBottomY`. No unit test (MC-backed); verified by compile + Phase 3 in-game run.

- [ ] **Step 1: `ChunkSnapshot`**

```java
package ru.smole.addon.pathfinder;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Immutable index of loaded {@link WorldChunk} references around a point,
 * captured on the client thread. Holding references (not copies) is cheap; the
 * worker thread reads block states from these chunks and never touches the live
 * world. Reads reflect later main-thread mutations (mining) since the chunk is
 * live — acceptable, and paths are re-validated on apply.
 */
public final class ChunkSnapshot {
    private final Long2ObjectMap<WorldChunk> chunks;
    private final int bottomY, height;

    private ChunkSnapshot(Long2ObjectMap<WorldChunk> chunks, int bottomY, int height) {
        this.chunks = chunks;
        this.bottomY = bottomY;
        this.height = height;
    }

    public static ChunkSnapshot capture(ClientWorld world, BlockPos center, int chunkRadius) {
        Long2ObjectOpenHashMap<WorldChunk> map = new Long2ObjectOpenHashMap<>();
        int ccx = center.getX() >> 4, ccz = center.getZ() >> 4;
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int cx = ccx + dx, cz = ccz + dz;
                WorldChunk c = world.getChunkManager().getWorldChunk(cx, cz, false);
                if (c != null && !c.isEmpty()) map.put(ChunkPos.toLong(cx, cz), c);
            }
        }
        return new ChunkSnapshot(map, world.getBottomY(), world.getHeight());
    }

    public WorldChunk chunkAt(int chunkX, int chunkZ) {
        return chunks.get(ChunkPos.toLong(chunkX, chunkZ));
    }

    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        return chunks.containsKey(ChunkPos.toLong(chunkX, chunkZ));
    }

    public int getBottomY() { return bottomY; }
    public int getHeight() { return height; }
}
```

- [ ] **Step 2: `BlockStateAccessor` (last-chunk cache)**

```java
package ru.smole.addon.pathfinder;

import net.minecraft.block.Blocks;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Fast block-state reads over a {@link ChunkSnapshot}, caching the last chunk
 * touched so runs of queries inside one chunk skip the map lookup. Port of
 * MightyMiner's BlockStateAccessor. Outside the snapshot returns air.
 */
public final class BlockStateAccessor {
    private final ChunkSnapshot snapshot;
    private final SnapshotBlockView view;
    private WorldChunk cached;
    private int cachedX = Integer.MIN_VALUE, cachedZ = Integer.MIN_VALUE;
    private final BlockPos.Mutable mp = new BlockPos.Mutable();

    public BlockStateAccessor(ChunkSnapshot snapshot) {
        this.snapshot = snapshot;
        this.view = new SnapshotBlockView(this, snapshot);
    }

    public BlockState get(int x, int y, int z) {
        int cx = x >> 4, cz = z >> 4;
        WorldChunk c = cached;
        if (c == null || cx != cachedX || cz != cachedZ) {
            c = snapshot.chunkAt(cx, cz);
            cached = c; cachedX = cx; cachedZ = cz;
        }
        if (c == null) return Blocks.AIR.getDefaultState();
        return c.getBlockState(mp.set(x, y, z));
    }

    public boolean isChunkLoaded(int chunkX, int chunkZ) { return snapshot.isChunkLoaded(chunkX, chunkZ); }
    public SnapshotBlockView view() { return view; }
    public ChunkSnapshot snapshot() { return snapshot; }
}
```

- [ ] **Step 3: `SnapshotBlockView`**

```java
package ru.smole.addon.pathfinder;

import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockView;

/**
 * Minimal {@link BlockView} over a {@link BlockStateAccessor} so that
 * {@code state.getCollisionShape(view, pos)} and {@code view.raycast(ctx)} run
 * off-thread against the snapshot and return the exact same verdicts as the
 * live world (no block-type substitution). Block entities are not needed by the
 * pathfinder or the mining raycasts, so they return null.
 */
public final class SnapshotBlockView implements BlockView {
    private final BlockStateAccessor accessor;
    private final ChunkSnapshot snapshot;

    public SnapshotBlockView(BlockStateAccessor accessor, ChunkSnapshot snapshot) {
        this.accessor = accessor;
        this.snapshot = snapshot;
    }

    @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
    @Override public BlockState getBlockState(BlockPos pos) { return accessor.get(pos.getX(), pos.getY(), pos.getZ()); }
    @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
    @Override public int getHeight() { return snapshot.getHeight(); }
    @Override public int getBottomY() { return snapshot.getBottomY(); }
}
```

- [ ] **Step 4: Compile**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew compileJava`
Expected: BUILD SUCCESSFUL. If a Yarn signature differs (see API binding note), fix to the exact mapping and recompile.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/pathfinder/ChunkSnapshot.java \
        src/main/java/ru/smole/addon/pathfinder/SnapshotBlockView.java \
        src/main/java/ru/smole/addon/pathfinder/BlockStateAccessor.java
git commit -m "feat(pathfinder): immutable ChunkSnapshot + cached BlockStateAccessor + SnapshotBlockView

<trailers>"
```

---

## Task 4: `WorldPathAccess` (single verdict cache) + wire SuperMiner (still synchronous)

**Files:**
- Create: `src/main/java/ru/smole/addon/pathfinder/WorldPathAccess.java`
- Modify: `src/main/java/ru/smole/addon/pathfinder/MovementHelper.java` (add int-coord overloads taking a `BlockStateAccessor`)
- Modify: `src/main/java/ru/smole/addon/pathfinder/AStarPathfinder.java` (`smoothPath`/`hasLineOfSight` onto `PathAccess`; drop temp `worldAccess`)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java:1904-1943` (`calculatePath` builds a snapshot + `WorldPathAccess`)

**Interfaces:**
- Consumes: `PathAccess` (Task 1), `BlockStateAccessor` (Task 3).
- Produces: `WorldPathAccess implements PathAccess` built from a `BlockStateAccessor`; unifies verdicts through one `Long2BooleanOpenHashMap` `canWalkThrough` cache reused by `canFitAt`/`isSafeToStandAt`.

- [ ] **Step 1: Add `MovementHelper` int-coordinate overloads reading from `BlockStateAccessor`**

Add to `MovementHelper.java` (keep existing `World` methods untouched). These mirror the existing predicate logic but read `accessor.get(x,y,z)` and take `walkThrough`/`standOn` verdicts from a supplier so the single cache in `WorldPathAccess` is honored:

```java
public static boolean canWalkThrough(BlockStateAccessor a, int x, int y, int z) {
    BlockState state = a.get(x, y, z);
    Block block = state.getBlock();
    if (state.isAir()) return true;
    if (block == Blocks.FIRE || block == Blocks.SOUL_FIRE) return false;
    if (block == Blocks.COBWEB) return false;
    if (block == Blocks.END_PORTAL || block == Blocks.NETHER_PORTAL) return false;
    if (block == Blocks.SWEET_BERRY_BUSH) return false;
    if (block == Blocks.POWDER_SNOW) return false;
    if (!state.getFluidState().isEmpty()) return false;
    if (state.getCollisionShape(a.view(), new BlockPos(x, y, z)).isEmpty()) return true;
    if (block instanceof PlantBlock) return true;
    if (block instanceof TallPlantBlock) return true;
    if (block instanceof DoorBlock) return state.get(DoorBlock.OPEN);
    if (block instanceof FenceGateBlock) return state.get(FenceGateBlock.OPEN);
    if (block instanceof TrapdoorBlock) return false;
    if (block instanceof AbstractSignBlock) return true;
    if (block instanceof ButtonBlock) return true;
    if (block instanceof PressurePlateBlock) return true;
    return false;
}

public static boolean canStandOn(BlockStateAccessor a, int x, int y, int z) {
    BlockState state = a.get(x, y, z);
    Block block = state.getBlock();
    if (state.isAir()) return false;
    if (!state.getFluidState().isEmpty()) return false;
    if (state.getCollisionShape(a.view(), new BlockPos(x, y, z)).isEmpty()) return false;
    if (block instanceof FenceBlock) return true;
    if (block instanceof WallBlock) return true;
    if (block instanceof SlabBlock) return true;
    if (block instanceof StairsBlock) return true;
    return true;
}
```

- [ ] **Step 2: Implement `WorldPathAccess` with a single shared verdict cache**

```java
package ru.smole.addon.pathfinder;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import net.minecraft.util.math.BlockPos;

/**
 * Production {@link PathAccess} over a {@link BlockStateAccessor}. A single
 * {@code canWalkThrough} verdict cache is reused by {@code canFitAt} and
 * {@code isSafeToStandAt} (previously three separate caches recomputed the same
 * cells). Instances are per-search and single-threaded (owned by one worker).
 */
public final class WorldPathAccess implements PathAccess {
    private final BlockStateAccessor a;
    private final Long2BooleanOpenHashMap walkThrough = new Long2BooleanOpenHashMap();
    private final Long2BooleanOpenHashMap standOn = new Long2BooleanOpenHashMap();

    public WorldPathAccess(BlockStateAccessor accessor) { this.a = accessor; }

    private boolean wt(int x, int y, int z) {
        long k = BlockPos.asLong(x, y, z);
        if (walkThrough.containsKey(k)) return walkThrough.get(k);
        boolean v = MovementHelper.canWalkThrough(a, x, y, z);
        walkThrough.put(k, v);
        return v;
    }

    private boolean so(int x, int y, int z) {
        long k = BlockPos.asLong(x, y, z);
        if (standOn.containsKey(k)) return standOn.get(k);
        boolean v = MovementHelper.canStandOn(a, x, y, z);
        standOn.put(k, v);
        return v;
    }

    @Override public boolean isChunkLoaded(int cx, int cz) { return a.isChunkLoaded(cx, cz); }
    @Override public boolean canWalkThrough(int x, int y, int z) { return wt(x, y, z); }
    @Override public boolean canStandOn(int x, int y, int z) { return so(x, y, z); }
    @Override public boolean canFitAt(int x, int y, int z) { return wt(x, y, z) && wt(x, y + 1, z); }
    @Override public boolean isSafeToStandAt(int x, int y, int z) { return canFitAt(x, y, z) && so(x, y - 1, z); }

    @Override public int getFallDistance(int x, int y, int z) {
        int fall = 0, cy = y - 1;
        while (!so(x, cy, z) && fall < 256) {
            if (!wt(x, cy, z)) return Integer.MAX_VALUE;
            fall++; cy--;
        }
        return fall;
    }
}
```

- [ ] **Step 3: Move `smoothPath`/`hasLineOfSight` onto `PathAccess`; drop the temp `worldAccess`**

Change `AStarPathfinder.smoothPath` to `smoothPath(PathAccess access, List<BlockPos> path)` and `hasLineOfSight` to call `access.isSafeToStandAt(x,y,z)` instead of `MovementHelper.isSafeToStandAt(mc.world, pos)`. Delete the temporary `worldAccess(World)` and the `findPath(World,…)` overload (SuperMiner is the only caller and moves to `WorldPathAccess` next). Keep `findPath(PathAccess, …)` as the single entry point.

- [ ] **Step 4: Rewire `SuperMiner.calculatePath` to build a snapshot + `WorldPathAccess` (still synchronous this task)**

In `SuperMiner.calculatePath` replace the `pathfinder.findPath(playerPos, miningPos)` block:

```java
ChunkSnapshot snap = ChunkSnapshot.capture((ClientWorld) mc.world, playerPos, pathfindChunkRadius());
WorldPathAccess access = new WorldPathAccess(new BlockStateAccessor(snap));
List<BlockPos> path = pathfinder.findPath(access, playerPos, miningPos);
if (path != null && !path.isEmpty()) {
    if (smoothPath.get()) path = pathfinder.smoothPath(access, path);
    pathExecutor.setPath(path);
    lastPathTarget = target;
    pathFailures = 0;
    pathCooldown = 5;
} else {
    pathFailures++;
    pathCooldown = 10;
}
```

Add a helper `private int pathfindChunkRadius() { return Math.max(2, (int) Math.ceil((range.get() * 3 + 16) / 16.0)); }` (covers the `range*3` reach plus the stand-spot box). Add imports for `ClientWorld`, `ChunkSnapshot`, `BlockStateAccessor`, `WorldPathAccess`.

- [ ] **Step 5: Run the full test suite + build**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL; `AStarPathfinderTest`, `GridPathAccessTest`, and all existing tests pass.

- [ ] **Step 6: In-game smoke check (manual)**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew runClient`. Enable SuperMiner over a set area, confirm it walks and mines as before (no path/behavior change). This validates the MC-backed accessor path end-to-end.

- [ ] **Step 7: Commit**

```bash
git add -A
git commit -m "feat(pathfinder): WorldPathAccess with unified verdict cache; SuperMiner reads via snapshot accessor

<trailers>"
```

---

# PHASE 2 — A\* data structures (path-equivalent)

## Task 5: `BinaryHeapOpenSet` (decrease-key)

**Files:**
- Create: `src/main/java/ru/smole/addon/pathfinder/BinaryHeapOpenSet.java`
- Test: `src/test/java/ru/smole/addon/pathfinder/BinaryHeapOpenSetTest.java`

**Interfaces:**
- Consumes: `PathNode` (extended in Task 6) — needs a mutable `int heapPosition` and a `double fCost`. For this task, add a tiny local field to `PathNode` (`public int heapPosition = -1;`) as the only change.
- Produces: `BinaryHeapOpenSet` with `add(PathNode)`, `PathNode poll()`, `relocate(PathNode)`, `boolean isEmpty()`, comparing by `fCost`.

- [ ] **Step 1: Add `heapPosition` to `PathNode`**

In `PathNode.java` add `public int heapPosition = -1;` (leave everything else for Task 6).

- [ ] **Step 2: Write failing tests**

Create `BinaryHeapOpenSetTest.java`:

```java
package ru.smole.addon.pathfinder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

class BinaryHeapOpenSetTest {

    private static PathNode node(int x, double f) {
        PathNode n = new PathNode(x, 0, 0, new BlockPos(0, 0, 0));
        n.fCost = f;
        return n;
    }

    @Test
    void polls_in_ascending_fcost() {
        BinaryHeapOpenSet h = new BinaryHeapOpenSet();
        h.add(node(1, 5)); h.add(node(2, 1)); h.add(node(3, 3));
        assertEquals(1.0, h.poll().fCost);
        assertEquals(3.0, h.poll().fCost);
        assertEquals(5.0, h.poll().fCost);
        assertTrue(h.isEmpty());
    }

    @Test
    void relocate_after_decrease_reorders() {
        BinaryHeapOpenSet h = new BinaryHeapOpenSet();
        PathNode a = node(1, 5), b = node(2, 4);
        h.add(a); h.add(b);
        a.fCost = 1; // decrease key
        h.relocate(a);
        assertEquals(1, h.poll().x); // a now minimal
    }

    @Test
    void matches_priority_queue_on_random_input() {
        Random r = new Random(42);
        BinaryHeapOpenSet h = new BinaryHeapOpenSet();
        PriorityQueue<PathNode> pq = new PriorityQueue<>(Comparator.comparingDouble(n -> n.fCost));
        for (int i = 0; i < 2000; i++) {
            PathNode n = node(i, r.nextInt(1000));
            h.add(n);
            PathNode m = node(i, n.fCost);
            pq.add(m);
        }
        List<Double> fromHeap = new ArrayList<>();
        while (!h.isEmpty()) fromHeap.add(h.poll().fCost);
        List<Double> fromPq = new ArrayList<>();
        while (!pq.isEmpty()) fromPq.add(pq.poll().fCost);
        assertEquals(fromPq, fromHeap); // identical ascending sequence of costs
    }
}
```

- [ ] **Step 3: Run, verify failure**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*BinaryHeapOpenSetTest"`
Expected: FAIL — class missing.

- [ ] **Step 4: Implement the heap** (1-indexed, decrease-key via `heapPosition`; adapted from MightyMiner's `BinaryHeapOpenSet`)

```java
package ru.smole.addon.pathfinder;

import java.util.Arrays;

/** Min-heap open set keyed by {@link PathNode#fCost} with O(log n) decrease-key
 *  via {@link PathNode#heapPosition}. 1-indexed. */
public final class BinaryHeapOpenSet {
    private PathNode[] items;
    private int size = 0;

    public BinaryHeapOpenSet() { this(1024); }
    public BinaryHeapOpenSet(int initialSize) { items = new PathNode[initialSize]; }

    public boolean isEmpty() { return size == 0; }

    public void add(PathNode node) {
        if (size >= items.length - 1) items = Arrays.copyOf(items, items.length << 1);
        node.heapPosition = ++size;
        items[size] = node;
        relocate(node);
    }

    public void relocate(PathNode node) {
        int index = node.heapPosition;
        int parent = index >>> 1;
        while (index > 1 && node.fCost < items[parent].fCost) {
            PathNode p = items[parent];
            items[index] = p; p.heapPosition = index;
            items[parent] = node; node.heapPosition = parent;
            index = parent; parent = index >>> 1;
        }
    }

    public PathNode poll() {
        PathNode result = items[1];
        result.heapPosition = -1;
        PathNode moved = items[size];
        items[size] = null;
        size--;
        if (size == 0) return result;
        items[1] = moved; moved.heapPosition = 1;
        int index = 1;
        while (true) {
            int left = index << 1, right = left + 1, smallest = index;
            if (left <= size && items[left].fCost < items[smallest].fCost) smallest = left;
            if (right <= size && items[right].fCost < items[smallest].fCost) smallest = right;
            if (smallest == index) break;
            PathNode s = items[smallest];
            items[index] = s; s.heapPosition = index;
            items[smallest] = moved; moved.heapPosition = smallest;
            index = smallest;
        }
        return result;
    }
}
```

- [ ] **Step 5: Run tests, verify pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*BinaryHeapOpenSetTest"`
Expected: PASS (3 tests).

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/pathfinder/BinaryHeapOpenSet.java \
        src/main/java/ru/smole/addon/pathfinder/PathNode.java \
        src/test/java/ru/smole/addon/pathfinder/BinaryHeapOpenSetTest.java
git commit -m "feat(pathfinder): decrease-key BinaryHeapOpenSet

<trailers>"
```

---

## Task 6: `MovementResult` + swap A\* internals to heap + fastutil, prove equivalence

**Files:**
- Create: `src/main/java/ru/smole/addon/pathfinder/MovementResult.java`
- Modify: `src/main/java/ru/smole/addon/pathfinder/PathNode.java` (mutable cost fields already exist as `gCost/hCost/fCost`; ensure `heapPosition` present from Task 5)
- Modify: `src/main/java/ru/smole/addon/pathfinder/AStarPathfinder.java` (replace `PriorityQueue`+`closed`+`HashMap` with `BinaryHeapOpenSet`+`Long2ObjectOpenHashMap`; reuse `MovementResult`)
- Test: `src/test/java/ru/smole/addon/pathfinder/AStarPathfinderTest.java` (add equivalence test)

**Interfaces:**
- Consumes: `BinaryHeapOpenSet` (Task 5), `PathAccess` (Task 1).
- Produces: unchanged `findPath(PathAccess,…)` signature and result; internals swapped.

- [ ] **Step 1: Add an equivalence test (old snapshot vs new) on random grids**

Add to `AStarPathfinderTest.java`. Because the old implementation is being replaced in-place, capture equivalence against a brute-force BFS shortest-**cost** oracle instead: assert the new A\* path has the same total cost as a Dijkstra over the same `PathAccess`/moves. (This is stronger than old-vs-new and has no dependency on the pre-refactor code.)

```java
@Test
void astar_cost_equals_dijkstra_on_random_grids() {
    java.util.Random r = new java.util.Random(7);
    for (int trial = 0; trial < 20; trial++) {
        String[][] grid = randomWalkableField(r, 10, 10);
        GridPathAccess g = new GridPathAccess(grid);
        BlockPos start = new BlockPos(0, 1, 0), goal = new BlockPos(9, 1, 9);
        if (!g.isSafeToStandAt(0, 1, 0) || !g.isSafeToStandAt(9, 1, 9)) continue;
        AStarPathfinder pf = new AStarPathfinder(100000, 3, true, true);
        java.util.List<BlockPos> path = pf.findPath(g, start, goal);
        double dj = AStarOracle.dijkstraCost(g, pf.movesForTest(), start, goal,
                pf.maxFallHeightForTest());
        if (Double.isInfinite(dj)) continue; // unreachable trial: A* may return closest/null, skip
        assertNotNull(path);
        assertEquals(goal, path.get(path.size() - 1));
        assertEquals(dj, AStarOracle.pathCost(g, pf.movesForTest(), path,
                pf.maxFallHeightForTest()), 1e-6);
    }
}
```

Add small test-only accessors to `AStarPathfinder`: `int[][] movesForTest() { return moves; }` and `int maxFallHeightForTest() { return maxFallHeight; }`, and a test helper class `AStarOracle` (in `src/test`) implementing Dijkstra + path-cost using the **same** `calculateMoveCost` rules. (Full `AStarOracle` code: replicate the `calculateMoveCost` branch table from Task 2 against `PathAccess`, run a `PriorityQueue`-Dijkstra to compute `dijkstraCost`, and sum consecutive-step costs for `pathCost`.)

`randomWalkableField(Random, sx, sz)`: floor of `#` at y=0, air at y=1/y=2, then randomly set ~15% of y=1 (and matching y=2) cells to `#` as obstacles, keeping start/goal columns clear.

- [ ] **Step 2: Run, verify failure**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*AStarPathfinderTest"`
Expected: FAIL — `movesForTest`/`AStarOracle` missing.

- [ ] **Step 3: `MovementResult`**

```java
package ru.smole.addon.pathfinder;

/** Reused scratch for one neighbor evaluation — avoids per-neighbor allocation. */
public final class MovementResult {
    public int x, y, z;
    public double cost;
    public void set(int x, int y, int z, double cost) { this.x = x; this.y = y; this.z = z; this.cost = cost; }
}
```

- [ ] **Step 4: Swap A\* internals to heap + fastutil**

In `findPath(PathAccess,…)` replace the open/closed/all structures:

```java
BinaryHeapOpenSet openSet = new BinaryHeapOpenSet();
Long2ObjectOpenHashMap<PathNode> allNodes = new Long2ObjectOpenHashMap<>();

PathNode startNode = new PathNode(start.getX(), start.getY(), start.getZ(), goal);
startNode.gCost = 0; startNode.fCost = startNode.hCost;
openSet.add(startNode);
allNodes.put(PathNode.longHash(start.getX(), start.getY(), start.getZ()), startNode);

PathNode closestNode = startNode; double closestDistance = startNode.hCost;
int iterations = 0;

while (!openSet.isEmpty() && calculating && iterations < maxIterations) {
    PathNode current = openSet.poll();
    iterations++;
    if (current.hCost < closestDistance) { closestNode = current; closestDistance = current.hCost; }
    if (current.x == goal.getX() && current.y == goal.getY() && current.z == goal.getZ()) {
        calculating = false; return reconstructPath(current);
    }
    for (int[] move : moves) {
        int nx = current.x + move[0], ny = current.y + move[1], nz = current.z + move[2];
        double moveCost = calculateMoveCost(access, current.x, current.y, current.z, nx, ny, nz, move);
        if (moveCost >= INF_COST) continue;
        long key = PathNode.longHash(nx, ny, nz);
        PathNode neighbor = allNodes.get(key);
        if (neighbor == null) { neighbor = new PathNode(nx, ny, nz, goal); allNodes.put(key, neighbor); }
        double tentativeG = current.gCost + moveCost;
        if (tentativeG < neighbor.gCost) {
            neighbor.parent = current;
            neighbor.gCost = tentativeG;
            neighbor.fCost = tentativeG + neighbor.hCost;
            if (neighbor.heapPosition == -1) openSet.add(neighbor);
            else openSet.relocate(neighbor);
        }
    }
}
calculating = false;
if (closestNode != startNode && closestDistance < startNode.hCost) return reconstructPath(closestNode);
return null;
```

Note: the explicit `closed` set is gone — a popped node has `heapPosition == -1` and, with a consistent heuristic and the `tentativeG < neighbor.gCost` guard, is not re-added. Add `public static long longHash(int x,int y,int z){ return BlockPos.asLong(x,y,z); }` to `PathNode`. Add imports for `it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap`. Replace `new BlockPos` allocations remaining in `calculateMoveCost` — already coordinate-based from Task 2, so none remain. Wire the reused `MovementResult` if you factor neighbor coords through it (optional; the `int nx/ny/nz` locals already avoid allocation).

- [ ] **Step 5: Run tests, verify pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*AStarPathfinderTest" --tests "*BinaryHeapOpenSetTest"`
Expected: PASS, including `astar_cost_equals_dijkstra_on_random_grids`.

- [ ] **Step 6: Full build + commit**

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build
git add -A
git commit -m "perf(pathfinder): decrease-key heap + fastutil node map + reused neighbors; cost-equivalence test

<trailers>"
```

---

# PHASE 3 — Async route computation

## Task 7: `PathfindingService` (generation-guarded background search)

**Files:**
- Create: `src/main/java/ru/smole/addon/pathfinder/PathfindingService.java`
- Test: `src/test/java/ru/smole/addon/pathfinder/PathfindingServiceTest.java`

**Interfaces:**
- Produces: `PathfindingService` with `int submit(Runnable job)` returning a generation id; `boolean isCurrent(int gen)`; `int bumpGeneration()`; `void requestStop()`; `boolean isBusy()`; `void shutdown()`. The stale-drop decision (`isCurrent`) is a pure method unit-tested without threads.

- [ ] **Step 1: Write failing tests for the pure generation logic**

```java
package ru.smole.addon.pathfinder;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PathfindingServiceTest {
    @Test
    void only_latest_generation_is_current() {
        PathfindingService s = new PathfindingService();
        int g1 = s.bumpGeneration();
        int g2 = s.bumpGeneration();
        assertFalse(s.isCurrent(g1));
        assertTrue(s.isCurrent(g2));
        s.shutdown();
    }

    @Test
    void request_stop_sets_flag() {
        PathfindingService s = new PathfindingService();
        assertFalse(s.isStopRequested());
        s.requestStop();
        assertTrue(s.isStopRequested());
        s.shutdown();
    }
}
```

- [ ] **Step 2: Run, verify failure**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*PathfindingServiceTest"`
Expected: FAIL — class missing.

- [ ] **Step 3: Implement the service**

```java
package ru.smole.addon.pathfinder;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Owns a single daemon worker thread that runs one pathfinding job at a time.
 * The main thread bumps a generation before submitting; the worker posts its
 * result back (via mc.execute in SuperMiner) tagged with that generation, and
 * the main thread drops any result whose generation is stale. requestStop lets
 * the A* loop bail early (volatile flag polled via isStopRequested()).
 */
public final class PathfindingService {
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SmoleAddon-Pathfinder");
        t.setDaemon(true);
        return t;
    });
    private volatile int generation = 0;
    private volatile boolean stopRequested = false;
    private volatile boolean busy = false;

    public int bumpGeneration() { stopRequested = false; return ++generation; }
    public boolean isCurrent(int gen) { return gen == generation; }
    public void requestStop() { stopRequested = true; }
    public boolean isStopRequested() { return stopRequested; }
    public boolean isBusy() { return busy; }

    public void submit(Runnable job) {
        busy = true;
        executor.execute(() -> {
            try { job.run(); } finally { busy = false; }
        });
    }

    public void shutdown() { requestStop(); executor.shutdownNow(); }
}
```

- [ ] **Step 4: Run tests, verify pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*PathfindingServiceTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/pathfinder/PathfindingService.java \
        src/test/java/ru/smole/addon/pathfinder/PathfindingServiceTest.java
git commit -m "feat(pathfinder): PathfindingService (single worker, generation guard, requestStop)

<trailers>"
```

---

## Task 8: Make `findMiningPosition` pure + move `calculatePath` off-thread

**Files:**
- Modify: `src/main/java/ru/smole/addon/pathfinder/AStarPathfinder.java` (`findPath` polls `PathfindingService.isStopRequested` via a `BooleanSupplier` param, or expose `stop()` already present)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (`findMiningPosition`/`findNearestSafePosition`/`isBlockReachable` gain snapshot-based overloads; `calculatePath` submits a background job; apply on `mc.execute`)

**Interfaces:**
- Consumes: `PathfindingService` (Task 7), `WorldPathAccess`/`BlockStateAccessor`/`SnapshotBlockView` (Tasks 3-4).
- Produces: async `calculatePath(BlockPos target)` — same decisions (path / exclude / fail) applied on the main thread, computed on the worker.

- [ ] **Step 1: Add a pure, snapshot-based `findMiningPosition`**

Add an overload `findMiningPosition(BlockStateAccessor a, BlockPos playerPos, Vec3d eyePos, BlockPos target)` that mirrors the existing method but: reads via `a`; replaces `MovementHelper.isSafeToStandAt(mc.world, pos)` with `MovementHelper.isSafeToStandAt(a, x,y,z)` (add int overload analogous to Task 4 — `isSafeToStandAt(a) = canFitAt(a) && canStandOn(a, down)`); replaces the visibility check `isBlockReachable(potentialEyePos, targetCenter)` with a snapshot raycast using `a.view().raycast(new RaycastContext(eye, target, RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, ShapeContext.absent()))` and the same `hit.getBlockPos().equals(target)` acceptance rule as `findVisibleAimPoint`. It must NOT mutate `standSpotCache`/`standSpotTarget`. Keep the existing main-thread method delegating to this with a live-world accessor for any remaining synchronous callers, or remove those callers.

> Behavior note: `ShapeContext.absent()` is used off-thread instead of `ShapeContext.of(player)`. For the full-cube mined blocks this yields identical collision results; do not use it for entity-shaped blocks (not relevant here).

- [ ] **Step 2: Rewrite `calculatePath` to submit a background job**

```java
private void calculatePath(BlockPos target) {
    if (mc.player == null || pathfinder == null || pathService == null) return;
    if (pathService.isBusy()) return; // one search at a time; PathExecutor keeps following current path

    BlockPos playerPos = mc.player.getBlockPos();
    Vec3d eyePos = mc.player.getEyePos();

    // Fast main-thread accept: already at a good mining spot, no search needed.
    BlockPos cachedSpot = standSpotTarget != null && standSpotTarget.equals(target) ? standSpotCache : null;
    if (cachedSpot != null && playerPos.getSquaredDistance(cachedSpot) < 2
            && eyePos.squaredDistanceTo(Vec3d.ofCenter(target)) <= range.get() * range.get()
            && reachableFromEye(target)) {
        pathFailures = 0;
        return;
    }

    ChunkSnapshot snap = ChunkSnapshot.capture((ClientWorld) mc.world, playerPos, pathfindChunkRadius());
    int gen = pathService.bumpGeneration();
    final BlockPos fTarget = target, fPlayer = playerPos;
    final Vec3d fEye = eyePos;

    pathService.submit(() -> {
        BlockStateAccessor a = new BlockStateAccessor(snap);
        WorldPathAccess access = new WorldPathAccess(a);
        BlockPos spot = findMiningPosition(a, fPlayer, fEye, fTarget);
        if (spot == null) spot = findNearestSafePosition(a, fPlayer, fTarget);
        final BlockPos fSpot = spot;
        List<BlockPos> path = (spot == null) ? null : pathfinder.findPath(access, fPlayer, spot,
                pathService::isStopRequested);
        final List<BlockPos> fPath = (path != null && smoothPath.get()) ? pathfinder.smoothPath(access, path) : path;
        mc.execute(() -> applyPathResult(gen, fTarget, fSpot, fPath));
    });
}

private void applyPathResult(int gen, BlockPos target, BlockPos spot, List<BlockPos> path) {
    if (pathService == null || !pathService.isCurrent(gen)) return; // stale: target changed
    if (spot == null) { excludeWalkColumn(target); pathCooldown = 10; return; }
    if (path != null && !path.isEmpty()) {
        standSpotTarget = target; standSpotCache = spot;
        pathExecutor.setPath(path);
        lastPathTarget = target;
        pathFailures = 0;
        pathCooldown = 5;
    } else {
        pathFailures++;
        pathCooldown = 10;
    }
}
```

Add `findPath(PathAccess, BlockPos, BlockPos, BooleanSupplier stop)` — same loop, but replace the `calculating` flag checks with `!stop.getAsBoolean()` (the worker cancellation source), keeping the `maxIterations` cap. Add a pure `findNearestSafePosition(BlockStateAccessor, BlockPos, BlockPos)` overload analogous to Step 1. Add field `private PathfindingService pathService;`, create it in `onActivate` (`pathService = new PathfindingService();`), and `pathService.shutdown()` + null it in `onDeactivate`. On any target change / WALKING exit call `pathService.requestStop()` and `pathService.bumpGeneration()`.

- [ ] **Step 3: Build**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL (existing pure tests still pass; no new unit test — async path is validated in-game).

- [ ] **Step 4: In-game verification (manual, this is the payoff)**

Run `runClient`, enable SuperMiner on a large/awkward area (force a hard search, e.g. a partly-walled target). Confirm: (a) no client freeze/hitch when a route is computed (watch F3 TPS/ms), (b) the player still walks the correct route and mines, (c) toggling the module mid-search does not crash (generation guard + shutdown).

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "perf(superminer): compute route (stand-spot + A*) off-thread; apply on main via generation guard

<trailers>"
```

---

# PHASE 4 — Target-selection consolidation (per-tick)

## Task 9: `BlockEval` per-tick cache + route the four passes through it + gate render-only work

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/BlockEval.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (`collectAimCandidates`, `findBestReachableBlock`, `hasLocalMass`, `findNextTarget`, `onTick` memo clear)

**Interfaces:**
- Produces: `BlockEval` value type; `SuperMiner.evalAt(BlockPos)` returning a memoized `BlockEval` for the current tick.

- [ ] **Step 1: `BlockEval`**

```java
package ru.smole.addon.feature.superminer;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.Vec3d;

/** Per-block memo of the values the four MINING passes recompute today. */
public final class BlockEval {
    public final BlockState state;
    public final float hardness;      // < 0 means unbreakable
    public final float breakDelta;    // <= 0 means current tool makes no progress
    public final int breakTicks;
    public final boolean accessible;  // isBlockAccessible(playerPos, pos)
    public final Vec3d aimPoint;      // null when no visible aim point (unreachable)

    public BlockEval(BlockState state, float hardness, float breakDelta, int breakTicks,
                     boolean accessible, Vec3d aimPoint) {
        this.state = state; this.hardness = hardness; this.breakDelta = breakDelta;
        this.breakTicks = breakTicks; this.accessible = accessible; this.aimPoint = aimPoint;
    }
}
```

- [ ] **Step 2: Add `evalAt` memo to `SuperMiner`**

Replace the `aimPointMemo` map with `private final Map<Long, BlockEval> evalMemo = new HashMap<>();` (keep `AIM_MISS`/null-aim semantics inside `BlockEval.aimPoint`). Implement:

```java
private BlockEval evalAt(BlockPos playerPos, BlockPos pos) {
    long key = pos.asLong();
    BlockEval e = evalMemo.get(key);
    if (e != null) return e;
    BlockState state = mc.world.getBlockState(pos);
    float hardness = state.getHardness(mc.world, pos);
    float breakDelta = state.isAir() ? 0f : state.calcBlockBreakingDelta(mc.player, mc.world, pos);
    int breakTicks = breakDelta > 0f
            ? BreakTiming.classify(breakDelta, mc.player.isOnGround()).breakTicks() : 0;
    boolean accessible = isBlockAccessible(playerPos, pos);
    Vec3d aim = (accessible && !state.isAir() && breakDelta > 0f) ? findVisibleAimPoint(mc.player.getEyePos(), pos) : null;
    e = new BlockEval(state, hardness, breakDelta, breakTicks, accessible, aim);
    evalMemo.put(key, e);
    return e;
}
```

Keep `visibleAimPoint(pos)`/`reachableFromEye(pos)` working by delegating to `evalAt(mc.player.getBlockPos(), pos).aimPoint`.

- [ ] **Step 3: Route the four passes through `evalAt`**

Rewrite the bodies of `collectAimCandidates`, `findBestReachableBlock`, `hasLocalMass`, `findNextTarget` so their per-block work reads `BlockEval e = evalAt(playerPos, pos);` and uses `e.state`/`e.hardness`/`e.breakDelta`/`e.breakTicks`/`e.accessible`/`e.aimPoint` instead of calling `getBlockState`/`getHardness`/`calcBlockBreakingDelta`/`isBlockAccessible`/`visibleAimPoint` directly. Preserve each pass's own filters and ordering exactly (dig-down veto in `collectAimCandidates`, upper-preference + airborne insta gate in `findBestReachableBlock`, gate/`minCountedY` in `hasLocalMass`, nearest≠target in `findNextTarget`). The `costBias` formula in `collectAimCandidates` is unchanged.

- [ ] **Step 4: Gate render-only `findNextTarget`**

In `tickMining`, wrap the call: `if (renderNextTarget.get()) findNextTarget(); else nextTarget = null;`.

- [ ] **Step 5: Clear the memo each tick (unchanged cadence)**

In `onTick`, replace `aimPointMemo.clear();` with `evalMemo.clear();` (Phase 5 changes this to selective invalidation).

- [ ] **Step 6: Build + in-game verify target choice unchanged**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build` then `runClient`. Mine an area; confirm the same blocks are targeted in the same order (compare against `master` behavior), no extra idle.

- [ ] **Step 7: Commit**

```bash
git add -A
git commit -m "perf(superminer): per-tick BlockEval memo shared by all selection passes; gate render-only findNextTarget

<trailers>"
```

---

# PHASE 5 — Cross-tick cache + path reuse

## Task 10: Selective `BlockEval` invalidation (pure logic + wiring)

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/EvalInvalidation.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/EvalInvalidationTest.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (stop clearing `evalMemo` every tick; invalidate selectively)

**Interfaces:**
- Produces: `EvalInvalidation.eyeMoved(Vec3d prev, Vec3d now, double eps)` → boolean; `EvalInvalidation.neighborhoodKeys(BlockPos broken, int radius)` → `long[]` of `BlockPos.asLong` in a `(2r+1)³` cube.

- [ ] **Step 1: Failing tests for the pure helpers**

```java
package ru.smole.addon.feature.superminer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

class EvalInvalidationTest {
    @Test
    void eye_move_threshold() {
        assertFalse(EvalInvalidation.eyeMoved(new Vec3d(0,0,0), new Vec3d(0.1,0,0), 0.25));
        assertTrue(EvalInvalidation.eyeMoved(new Vec3d(0,0,0), new Vec3d(0.3,0,0), 0.25));
    }

    @Test
    void neighborhood_is_full_cube() {
        long[] keys = EvalInvalidation.neighborhoodKeys(new BlockPos(0,0,0), 1);
        assertEquals(27, keys.length);
        boolean hasSelf = false;
        for (long k : keys) if (k == BlockPos.asLong(0,0,0)) hasSelf = true;
        assertTrue(hasSelf);
    }
}
```

- [ ] **Step 2: Run, verify failure**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*EvalInvalidationTest"`
Expected: FAIL — class missing.

- [ ] **Step 3: Implement**

```java
package ru.smole.addon.feature.superminer;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

public final class EvalInvalidation {
    private EvalInvalidation() {}

    public static boolean eyeMoved(Vec3d prev, Vec3d now, double eps) {
        return prev == null || now.squaredDistanceTo(prev) >= eps * eps;
    }

    public static long[] neighborhoodKeys(BlockPos center, int radius) {
        int side = 2 * radius + 1;
        long[] out = new long[side * side * side];
        int i = 0;
        for (int dx = -radius; dx <= radius; dx++)
            for (int dy = -radius; dy <= radius; dy++)
                for (int dz = -radius; dz <= radius; dz++)
                    out[i++] = BlockPos.asLong(center.getX()+dx, center.getY()+dy, center.getZ()+dz);
        return out;
    }
}
```

- [ ] **Step 4: Wire selective invalidation into `SuperMiner`**

Remove `evalMemo.clear()` from `onTick`. Add fields `private Vec3d lastEvalEyePos;`. In `onTick`, after computing eye pos: if `EvalInvalidation.eyeMoved(lastEvalEyePos, eyePos, 0.25)` → clear only the **eye-dependent** part. Since `BlockEval` bundles both parts, model this as two maps: keep `evalMemo` for eye-independent facts (state/hardness/breakDelta/breakTicks) invalidated on break/tool-change, and a second `Long2ObjectOpenHashMap<Vec3d> aimMemo` + `LongOpenHashSet accessibleMemo`/miss set for eye-dependent facts cleared on eye-move and on break-neighborhood. Update `evalAt` to assemble a `BlockEval` from the two caches, recomputing only the missing half. On a confirmed block break (where `BreakCadenceController`/`tickAdaptiveBreak` registers a completed break, and on `scanBlocks`), call `invalidateAround(brokenPos)` = drop both caches for `EvalInvalidation.neighborhoodKeys(brokenPos, 1)` plus the eye-independent entry for `brokenPos`. On held-tool change (compare `mc.player.getMainHandStack().getItem()` to a stored ref), clear the eye-independent cache entirely.

- [ ] **Step 5: Build + tests**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL; `EvalInvalidationTest` passes.

- [ ] **Step 6: In-game verify**

`runClient`: during a stable sweep the miner should behave identically but with far fewer raycasts (verify via a temporary debug counter logged with `SmoleAddon.LOG` if desired, then remove). Break a block and confirm a just-exposed neighbor becomes targetable within ≤1 tick.

- [ ] **Step 7: Commit**

```bash
git add -A
git commit -m "perf(superminer): cross-tick BlockEval cache with selective invalidation (eye-move + break neighborhood)

<trailers>"
```

---

## Task 11: Path reuse gate

**Files:**
- Create: `src/main/java/ru/smole/addon/pathfinder/PathReuse.java`
- Test: `src/test/java/ru/smole/addon/pathfinder/PathReuseTest.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (`tickWalking` gate before `calculatePath`; register block-break invalidation)

**Interfaces:**
- Produces: `PathReuse.shouldRecompute(boolean targetChanged, boolean brokeNearPath, boolean stuck, boolean noActivePath)` → boolean (pure).

- [ ] **Step 1: Failing test**

```java
package ru.smole.addon.pathfinder;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PathReuseTest {
    @Test
    void reuse_when_nothing_changed() {
        assertFalse(PathReuse.shouldRecompute(false, false, false, false));
    }
    @Test
    void recompute_on_any_trigger() {
        assertTrue(PathReuse.shouldRecompute(true, false, false, false));
        assertTrue(PathReuse.shouldRecompute(false, true, false, false));
        assertTrue(PathReuse.shouldRecompute(false, false, true, false));
        assertTrue(PathReuse.shouldRecompute(false, false, false, true));
    }
}
```

- [ ] **Step 2: Run, verify failure**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*PathReuseTest"`
Expected: FAIL.

- [ ] **Step 3: Implement**

```java
package ru.smole.addon.pathfinder;

/** Pure decision: may the active path keep being followed, or must a new
 *  search be launched this tick? Recompute only on a real trigger. */
public final class PathReuse {
    private PathReuse() {}
    public static boolean shouldRecompute(boolean targetChanged, boolean brokeNearPath,
                                          boolean stuck, boolean noActivePath) {
        return targetChanged || brokeNearPath || stuck || noActivePath;
    }
}
```

- [ ] **Step 4: Wire into `tickWalking`**

Before invoking `calculatePath(target)`, gate it:

```java
boolean targetChanged = !target.equals(lastPathTarget);
boolean noActivePath = !pathExecutor.isActive();
boolean stuck = pathExecutor.isStuck();
boolean brokeNearPath = consumeBrokeNearPathFlag(); // set when a break happens adjacent to a remaining waypoint
if (pathCooldown <= 0 && PathReuse.shouldRecompute(targetChanged, brokeNearPath, stuck, noActivePath)) {
    calculatePath(target);
}
```

Maintain `brokeNearPath`: when a block break completes, set the flag if the broken pos is within 1 block of any `pathExecutor.getRemainingPath()` waypoint (reuse `EvalInvalidation.neighborhoodKeys` membership against the remaining waypoints' `asLong`). `consumeBrokeNearPathFlag()` returns and clears it. Keep the existing `pathCooldown` decrement so a reused path is still periodically re-validated at the old cadence when a trigger fires — but a stable, on-path, unchanged target now skips the search entirely.

- [ ] **Step 5: Build + tests + in-game**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`, then `runClient`. Walk a long route to a mass; confirm the path is computed once and reused (no per-5-tick recompute), and that breaking a wall along the route triggers a fresh search.

- [ ] **Step 6: Commit**

```bash
git add -A
git commit -m "perf(superminer): reuse active path until target/obstacle/stuck invalidates it

<trailers>"
```

---

## Self-Review

**Spec coverage:**
- §5 cached accessor → Tasks 3, 4. §6 async → Tasks 7, 8. §7 data structures → Tasks 5, 6. §8 per-tick consolidation → Task 9. §9a cross-tick cache → Task 10; §9b path reuse → Task 11. §10 testing/phasing → each task's tests + the 5 phases; equivalence property test in Task 6. §11 behavior-preservation → enforced by Task 2/6 tests (path cost) and Task 9 in-game check (target unchanged). PathAccess seam (spec §4's `BlockAccess`, refined to predicate level for grid-testability) → Task 1.
- Gap intentionally deferred: persistent cross-search accessor (spec §5 "honest scope") — not built; accessor is per-search.

**Placeholder scan:** `AStarOracle` in Task 6 is described, not fully coded — it is a test-only Dijkstra mirroring the Task 2 cost table; the implementer has the exact `calculateMoveCost` rules to replicate. All production code is complete. `<trailers>` in commit messages = the repo's `Co-Authored-By`/`Claude-Session` lines (Global Constraints).

**Type consistency:** `PathAccess` predicate names identical across Tasks 1/2/4. `findPath(PathAccess, BlockPos, BlockPos[, BooleanSupplier])` consistent Tasks 2/6/8. `PathNode.heapPosition`/`fCost`/`longHash` consistent Tasks 5/6. `BlockEval` field names consistent Tasks 9/10. `PathfindingService` methods (`bumpGeneration`/`isCurrent`/`isStopRequested`/`isBusy`/`submit`/`shutdown`) consistent Tasks 7/8.

**API bindings to confirm at implementation (MC version in `gradle.properties`):** `ClientChunkManager#getWorldChunk`, `WorldChunk#isEmpty`, `BlockView` required methods, `ShapeContext.absent()`, `RaycastContext` constructor — noted inline in Tasks 3 and 8.
