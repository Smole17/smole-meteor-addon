# SuperMiner pathfinding & target-selection performance — design

- **Date:** 2026-07-03
- **Status:** Approved (brainstorming), pending implementation plan
- **Scope:** Speed up the two synchronous hot paths in `SuperMiner` — route computation (A\* + stand-spot search) and target-block selection — by porting and then improving on MightyMiner's (Baritone-derived) techniques, **without changing any tuned mining/aim/cadence/mine-vs-walk behavior**.

## 1. Background / diagnosis

Both slow paths run synchronously on the client thread inside `SuperMiner.onTick` (`TickEvent.Pre`), so their cost surfaces as a tick freeze.

**Route computation** (`calculatePath` → `miningSpotFor`/`findMiningPosition` + `AStarPathfinder.findPath`):

- `findMiningPosition` scans an `11×11×7` (~847) box of candidate stand-spots, each doing `isSafeToStandAt` (several `getCollisionShape` calls) **plus a visibility raycast**. Cached per target (`standSpotCache`), recomputed on every target change.
- `AStarPathfinder.findPath` runs up to `maxIterations = 10000` node expansions × 32 moves. Three verdict caches (`walkThroughCache`/`safeToStandCache`/`canFitCache`) **do not share sub-results** — `isSafeToStandAt` recomputes `canWalkThrough` for cells the walk-through cache already knows, so each cell's collision shape is queried ~3× more than necessary. `PriorityQueue` + re-insert + `HashSet<Long> closed` (lazy deletion) + `HashMap<Long,PathNode>` autobox keys; `calculateMoveCost` allocates `new BlockPos` many times per neighbor.

**Target selection** (`collectAimCandidates` + friends, every MINING tick):

- Four independent full passes over `blocksToMine` per tick (`collectAimCandidates`, `findBestReachableBlock`, `hasLocalMass`, `findNextTarget`), each doing per-block `getBlockState`/`getHardness`/`calcBlockBreakingDelta`/`isBlockAccessible` + a raycast. `aimPointMemo` dedupes only the raycast, only within a tick, and is cleared every tick.
- `findNextTarget` raycasts every tick but its result (`nextTarget`) is used **only for a render box**.
- `scanBlocks` scans a `range*3` cube every 10 ticks.

## 2. Goals / non-goals

**Goals**

- Eliminate the per-tick freeze on route computation (multi-fold, ideally zero-hitch).
- Multi-fold cheaper target-block selection.
- Be *smarter* than MightyMiner where cheap and safe: reuse/repair paths instead of recomputing; keep candidate reachability across ticks instead of rebuilding every selection.

**Non-goals / invariants (must NOT change)**

- Which block is chosen and in what order (MightyMiner-style cost, dig-down last).
- Aim/rotation easing, scatter, Bezier (`EaseRotation`/`FaceScatter`/`SweepAimController`).
- Break cadence/timing (`BreakCadenceController`/`BreakTiming`/Adaptive).
- Mine-vs-walk / dig-down safety (`MineVsWalkPolicy`/`DigDownPolicy`).
- The A\* result itself: heuristic, move set, movement costs, `maxIterations` cap, and the "closest-node" partial-path fallback are all **preserved**.
- Scan volume (`range*3` cube) — tuning, explicitly out of scope.

The state machine (`IDLE`/`MINING`/`WALKING`/`RETURNING`) is untouched; only *how* two computations inside it are performed changes.

## 3. Reference: MightyMiner techniques adopted

From `JellyLabScripts/MightyMiner` (commit `28a67b8`, Baritone-derived):

- A\* runs on a background executor (`Pathfinder.onTick` → `MightyMiner.executor().execute { finder.calculatePath() }`), guarded by `volatile pathfinding`, cancellable via `requestStop()`; result applied on the main thread.
- `BlockStateAccessor`: indexes loaded chunks in a fastutil `Long2ObjectOpenHashMap`, caches the last chunk, reads `chunk.getBlockState` directly. `BlockStateInterfaceAccessWrapper implements IBlockAccess` lets shape queries run off-thread against the snapshot.
- `BinaryHeapOpenSet` with decrease-key (`heapPosition` on the node, `relocate`); `Long2ObjectOpenHashMap` closed set with long keys; reused `MovementResult`; `PathNode` with mutable cost fields and a once-computed heuristic.
- Target selection (`BlockUtil.findMineableBlocksFromAccessiblePositions`): O(1) whitelist-by-stateID filter first, shared `visitedPositions` dedup across origins, tight reach box (`±5` horizontal, `-3..+4` vertical, `distSq ≤ 16`), one raycast per candidate, `MinHeap` ranking.

## 4. Architecture overview & threading boundary

New / changed components:

```
pathfinder/
  ChunkSnapshot.java      (new)    immutable snapshot of loaded WorldChunk refs, captured on main thread
  SnapshotBlockView.java  (new)    BlockView over the snapshot (serves getCollisionShape/raycast off-thread)
  BlockStateAccessor.java (new)    fast get(x,y,z) with a last-chunk cache; single verdict cache lives on top
  BlockAccess.java        (new)    interface seam over get(x,y,z) so A* is unit-testable on an in-memory grid
  BinaryHeapOpenSet.java  (new)    decrease-key open set (heapPosition in node)
  PathNode.java           (edit)   mutable cost fields + heapPosition, static long hash
  MovementHelper.java      (edit)  int-coordinate overloads taking a BlockAccess instead of World
  MovementResult.java     (new)    reused {x,y,z,cost} to avoid per-neighbor allocation
  AStarPathfinder.java     (edit)  decrease-key heap + fastutil node map + reused neighbors; runs on BlockAccess
  PathfindingService.java (new)    owns the single background thread, generation counter, requestStop, apply hop
  PathExecutor.java       (unchanged logic)
feature/SuperMiner.java    (edit)  calculatePath → async request; per-tick BlockEval cache; path reuse; gate findNextTarget
```

**Threading boundary (safety-critical):**

- **Main thread** does everything touching live `mc.world`/`mc.player`: capture `ChunkSnapshot` at request time, apply finished paths, move the player, run target-selection raycasts (target selection stays main-thread).
- **Worker thread** touches **only** the immutable `ChunkSnapshot` passed to it — never `mc.world` directly. This is what makes off-thread safe.
- Results return to the main thread via `mc.execute(...)`; a **generation counter** drops a result whose target has since changed.

**Known accepted race:** reading `WorldChunk.getBlockState` from snapshot refs is a palette-container read the main thread could theoretically replace on a section reload. Baritone/MightyMiner accept this window; we additionally re-validate on apply (`PathExecutor.isValidWaypoint`, periodic recompute), so a rare stale path self-corrects rather than breaking.

## 5. Section 1 — ChunkSnapshot + BlockStateAccessor

- `ChunkSnapshot.capture(World, center)` (main thread): builds `long(chunkPos) → WorldChunk` index over loaded chunks around the player via `ClientChunkManager`, plus a `World` ref for registry/fluid access through the wrapper. Snapshot holds references, not copies — cheap.
- `BlockStateAccessor.get(x,y,z)`: caches the last chunk (`x>>4,z>>4`); on hit reads `chunk.getBlockState` directly, else looks up the index; outside the snapshot returns `air`. Removes the per-call chunk-provider re-resolution — the main per-node win.
- `SnapshotBlockView implements BlockView`: wrapper so `state.getCollisionShape(view, pos)` and `view.raycast(ctx)` run off-thread and return the **same verdict** as today (no type-table substitution → path cannot drift). `AbstractBlockState` caches its own collision shape, so repeated calls are cheap.
- **Single verdict cache** (`Long2BooleanOpenHashMap` over the accessor) replaces the three separate caches; `canWalkThrough` is computed once per cell and reused by `canFitAt`/`isSafeToStandAt`. Lifetime = one search (as today), to avoid cross-thread cache sharing.
- `BlockAccess` interface exposes `get(x,y,z)`; `BlockStateAccessor` implements it for production, an in-memory grid implements it for tests.

Honest scope: the accessor is rebuilt per search (as in MightyMiner); persistence would add cross-thread concurrency for little gain. The "better than MightyMiner" wins are Sections 8–9, not here.

## 6. Section 2 — Async route computation (PathfindingService)

The whole "route to target `T`" — `findMiningPosition` (stand spot) + A\* + smoothing — moves to the worker, since all three need only block reads / raycasts servable by `SnapshotBlockView`.

Lifecycle (replaces synchronous `calculatePath` in `tickWalking`):

```
1. Need a path to T? (pathCooldown expired / T changed / no active path — see Section 9 reuse gate)
2. A search already in flight for T? → do nothing; PathExecutor keeps following the current path
3. Else (main thread):
     snapshot = ChunkSnapshot.capture(mc.world, around player)
     gen      = ++generation
     service.submit(job(snapshot, playerPos, eyePos, T, gen))   // single-thread daemon executor
4. Worker (snapshot only):
     spot = findMiningPosition(snapshot, playerPos, eyePos, T)   // pure; no field mutation
     if spot == null            → post(EXCLUDE, gen)
     else path = aStar(snapshot, playerPos, spot)
       if path == null          → post(FAIL, gen)
       else                     → post(OK(smooth(path)), gen)
5. Apply (mc.execute → main thread):
     if gen != generation       → drop (stale)
     EXCLUDE → excludeWalkColumn(T); pathCooldown=10
     FAIL    → pathFailures++;       pathCooldown=backoff
     OK      → pathExecutor.setPath(path); standSpotCache=spot; standSpotTarget=T; pathFailures=0
```

- `service.cancel()` (onDeactivate, WALKING exit, target change) calls `finder.requestStop()` (`volatile calculating=false`) and bumps `generation`.
- Single-thread daemon executor: at most one search in flight; created in `onActivate`, `shutdownNow()` in `onDeactivate`.
- No locks: the worker touches only its args + immutable snapshot; `generation` is compared only on the main thread; `requestStop` is one volatile flag.
- `findMiningPosition` is refactored to be **pure** (takes snapshot + positions, returns result); `standSpotCache`/`standSpotTarget` mutations happen on the main thread at apply time.

Behavior: same stand-spot, path, and exclude decisions as today — just computed in the background and applied a couple of ticks later. While computing, the player keeps following the previous path instead of standing still.

## 7. Section 3 — A\* data structures

Internals of `AStarPathfinder.findPath` are replaced while **preserving** move costs, heuristic, move set, the `maxIterations` cap, and the closest-node fallback — result is unchanged, only the machinery differs.

| Now | Becomes | Why |
|---|---|---|
| `PriorityQueue` + re-inserted stale copies + `HashSet<Long> closed` (lazy deletion) | `BinaryHeapOpenSet` with decrease-key (`heapPosition` in node, `relocate`) | no duplicate/garbage heap entries; relaxation relocates in place |
| `HashMap<Long,PathNode>` (autobox) | `Long2ObjectOpenHashMap<PathNode>` (fastutil, already on classpath) | no key boxing; "closed" becomes implicit via the `costSoFar` guard (MightyMiner style) |
| `new BlockPos(...)` per neighbor in `calculateMoveCost` | int-coordinate `MovementHelper` overloads + reused `MovementResult` | removes the hot-loop allocation storm |
| 3 separate verdict caches | 1 cache over `BlockStateAccessor` (Section 1) | `canWalkThrough` computed once per cell |
| `PathNode` with `gCost/hCost/fCost` | same + `heapPosition=-1`, `parent`; `hCost` computed once in ctor; static long hash | compatible with the decrease-key heap |

`smoothPath`/`hasLineOfSight` also switch from `mc.world` to the `BlockAccess` so they run in the worker.

**Only non-byte-exact aspect (accepted):** among paths of **equal fCost**, a binary heap may pop in a different order than `PriorityQueue`, so a different equal-cost / equal-length variant may be returned. Path cost and length are identical; the tie-break order among equal-cost cells was already non-deterministic with `PriorityQueue`, so there is no prior "exact" behavior to match.

## 8. Section 4 — Target-selection consolidation (per-tick)

Replace the four independent per-tick passes' redundant world queries with a per-tick `BlockEval` cache (extends today's `aimPointMemo`):

```
BlockEval (keyed by pos.asLong, lazy, per tick):
   state, hardness, breakDelta, breakTicks   // eye-independent
   accessible, aimPoint | AIM_MISS           // eye-dependent (partly present today)
```

- `collectAimCandidates`, `findBestReachableBlock`, `hasLocalMass`, `findNextTarget` keep their own filters, order, and outputs, but read `BlockEval` instead of re-querying the world — computed once per block per tick. No pass merging (that would risk behavior); only redundant compute is removed.
- `findNextTarget` is wrapped in `if (renderNextTarget.get())` — it only feeds a render box, yet currently raycasts every tick unconditionally.
- `scanBlocks` reads via `BlockStateAccessor` (cheaper `getBlockState`); its `range*3` cube semantics and sort are untouched.

Behavior: byte-for-byte identical (same filters over the same data), minus duplicate raycasts/queries.

## 9. Section 5 — Cross-tick cache & path reuse (better than MightyMiner)

MightyMiner rebuilds candidates every `ChoosingBlockState` and paths every queue. We cache across ticks with targeted invalidation.

**9a. Cross-tick `BlockEval` with split invalidation.** `BlockEval` is not cleared every tick; it lives while valid:

- **eye-independent** part (state/hardness/breakDelta) invalidated on *block break* and *tool change*.
- **eye-dependent** part (accessible/aimPoint/reachable) invalidated on *a break nearby* (occlusion shift — clear a 3×3×3 cube around the broken block) and on *player eye move > ε* (≈0.25 block).
- During a stable sweep (player ~stationary, breaking one block) most evals survive the tick → ≈zero raycasts/tick, whereas MightyMiner would rebuild the whole set.

**9b. Path reuse.** `calculatePath` currently re-runs every ~5 ticks even to the same target. Instead reuse the active path while valid, submitting a background search (Section 2) only on invalidation:

- target `T` changed;
- a block broke adjacent to a remaining waypoint (path may have opened/closed);
- `PathExecutor.isStuck()` or the player left the path.
- Otherwise keep walking the existing path; no search.

**Accepted behavior trade-off:** 9a/9b are heuristic caches; with conservative invalidation the decision equals recomputation. A missed invalidation can, for **≤1 tick**, pick a different block or miss a just-opened one, after which the periodic `scanBlocks` + `EMPTY_CANDIDATE_GRACE` self-correct. Invalidation is deliberately generous (3×3×3 on break, small ε on movement), so the window is tiny and self-closing. (User chose 4+5: smarter reuse over strict per-tick rebuild.)

## 10. Section 6 — Testing, phasing, risks

**Unit tests (JUnit 5, no Minecraft — like `BlockVerdictCacheTest`/`MineVsWalkPolicy`):**

- `BlockAccess` seam lets A\* run on an in-memory grid. Key regression test: decrease-key A\* returns the **same cost/length** path as the old `PriorityQueue` A\* on random grids (equivalence property test).
- `BinaryHeapOpenSet`: heap invariants + `relocate` correctness vs a reference `PriorityQueue`.
- Invalidation logic (ε eye-move, 3×3×3 break cube) and the path-reuse predicate (target changed / break near waypoint / stuck) extracted as pure helpers and unit-tested.
- All existing tests stay green.
- Manual in-game verification in the dev client: mine an area, watch for no freeze / stable TPS, unchanged target choice, no stuck.

**Phasing (each phase independently shippable & testable):**

1. `BlockStateAccessor` + `SnapshotBlockView` + `MovementHelper` int-overloads + accessor-backed predicates (still synchronous) — verify paths unchanged.
2. A\* data structures (`BinaryHeapOpenSet` + fastutil + reused neighbors) — verify path equivalence on the grid.
3. `PathfindingService` async + generation + apply-on-main — verify no freeze, correct apply.
4. Section 4 per-tick `BlockEval` — verify target choice unchanged.
5. Section 5 cross-tick cache + path reuse — verify reuse and self-correction.

**Risks → mitigations:**

- Off-thread chunk-read race → snapshot refs + path re-validation on apply (`isValidWaypoint`) + `generation` guard.
- `getCollisionShape` off-thread → via `SnapshotBlockView`, using `AbstractBlockState`'s cached shape.
- Missed invalidation → generous invalidation + periodic `scanBlocks` self-heals within ≤1 tick.
- No new dependency (fastutil already on classpath).
- Behavior: heuristic / costs / `maxIterations` / closest-node fallback preserved; only equal-cost path tie-break may differ.

## 11. Behavior-preservation summary

| Aspect | Guarantee |
|---|---|
| Chosen block & order | Unchanged (Section 4 keeps filters/order; Section 5 may differ ≤1 tick on missed invalidation, self-corrects) |
| Path cost & length | Identical |
| Path exact cells | Identical except tie-break among equal-cost variants (already non-deterministic) |
| Aim / cadence / mine-vs-walk / dig-down | Untouched |
| Stand-spot decision & walk-column exclusion | Same result, computed off-thread |
| Timing | Path available a couple of ticks later; player keeps moving meanwhile |
