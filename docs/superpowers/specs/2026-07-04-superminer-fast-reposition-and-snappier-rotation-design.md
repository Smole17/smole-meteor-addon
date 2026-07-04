# SuperMiner: fast reposition on simple terrain + snappier block rotation

**Date:** 2026-07-04
**Status:** Design approved, pending spec review

## Problem

With the pathfinder ON (`use-pathfinder`), the miner is sluggish to reposition on
trivial terrain — a step forward on flat ground or a single-block descent to the
next spot. Instead of orienting almost instantly, it stalls for several ticks
"figuring out how to dig". Separately, the block-to-block head rotation, while
smooth, feels too slow.

Two independent asks, addressed by two independent changes.

## Part A — Instant repositioning on simple terrain

### Root cause

`handlePathfinding(target)` routes *every* reposition through the heavy path:

1. `calculatePath` captures a `ChunkSnapshot`, hops to the worker thread,
2. worker runs the stand-spot search (`findMiningPosition`, O(~850 cells) with
   per-cell raycasts) **plus** A*,
3. result hops back via `mc.execute` → `applyPathResult` (applies *next* tick),
4. `pathCooldown` (5 on success / 10 on failure) throttles the next recompute.

For a target that is one flat step away or a single block down, this adds several
ticks of pure latency for an answer that is trivially "walk straight there". The
off-thread machinery is correct and necessary for real navigation, but it is
overkill for the trivial case and is the source of the perceived lag.

### Fix — synchronous direct-reposition fast-path

Add an early branch in `handlePathfinding`, **after** the existing
`blocksWithinMiningDist` "still mining, stay put" gate and **before** the
`pathCooldown` gate:

```java
if (tryDirectReposition(target)) return;
```

`tryDirectReposition(target)` logic:

1. **Cheap pre-gate on the target** (avoids paying for the stand-spot search on
   far targets): if the walk target is farther than `range + 2` horizontally
   from the player, return `false` immediately — leave it to A*. This keeps the
   expensive `findMiningPosition` from running on the main thread for distant
   targets (the exact regression the off-thread work removed).
2. Resolve the stand spot via `miningSpotFor(target)` — already cached per
   target, so at most one main-thread `findMiningPosition` per distinct target,
   then cache hits. For a *close* target the raycasts are short.
3. **Triviality gates** (pure, unit-testable — see `DirectRepositionPolicy`):
   - `|spot.y - player.y| <= 1` (flat, or a single step up/down), and
   - horizontal distance player→spot `<= DIRECT_REPOSITION_MAX` (≈ 3 blocks).
4. **Clear-corridor check** (needs the world, stays in `SuperMiner`):
   sample the `ceil(dist)` intermediate columns along the straight player→spot
   line; require the body space (feet Y and feet+1) passable via
   `MovementHelper.canWalkThrough`. On a descent (`spot.y < player.y`) the
   destination floor may be air (we fall the one block) — the drop is bounded to
   1 by gate (3). If any column is blocked, return `false` → fall through to A*.
5. On success: stop any active `pathExecutor` follow (`stop()` +
   `releaseAllKeys()`), clear `lastPathTarget` (so a later genuine A* recompute
   is not suppressed as "same target"), call `moveToward(spot)` — the proven
   simple-movement mover that turns the body and walks this same tick — and
   `return true`.

`moveToward` already handles minor obstacles (strafe/jump) and small headings,
and `tickWalking`'s `checkNoProgress(walkTarget)` remains as the 3 s stuck
backstop, so a corridor check that is slightly too permissive degrades to "A*
takes over" rather than "walk into a wall forever".

### Secondary tweak

`pathCooldown` after a successful path: **5 → 3** ticks, so even non-trivial
recomputes react a bit faster. Failure cooldown (10) unchanged — it exists to
avoid hammering A* against an impossible target.

### New pure helper: `DirectRepositionPolicy`

Mirrors `MineVsWalkPolicy` / `DigDownPolicy` — a pure, Minecraft-free predicate
so the gate logic is unit-tested without a world:

```java
public static boolean isTrivial(int playerY, int spotY,
                                double horizontalDistSq, double maxHorizontalSq)
```

Returns `true` when `Math.abs(spotY - playerY) <= 1 && horizontalDistSq <= maxHorizontalSq`.
The corridor/world check stays in `SuperMiner` (it needs `mc.world`).

## Part B — Snappier block-to-block rotation

The mining transition is built in `scheduleTransition` from three settings
(`transition-time`, `transition-time-random`, `max-turn-speed`) via
`EaseRotation.buildHop`, which keeps the `EASE_IN_OUT_SINE` curve and the
distance-scaled duration table. "Noticeably faster but still smooth" is achieved
purely by changing default values — no curve or algorithm change:

| Setting                   | Old | New | Effect |
|---------------------------|-----|-----|--------|
| `transition-time`         | 250 | 150 | base ease shortened |
| `transition-time-random`  | 250 | 120 | less per-block jitter, still human |
| `max-turn-speed`          | 240 | 320 | raises the angular-speed floor so large turns finish sooner (cap floors duration in `capDuration`) |

Small turns stay soft: `scaleDurationByDistance` still applies ×0.65 for <25°,
so a tiny turn is ≈ `150 × 0.65 ≈ 98 ms` with ease-in-out — snappy, not robotic.
`max-turn-speed` is the shared cap for mining **and** walking/returning turns, so
walk turns speed up consistently. `curve-amount` and the ease curve are untouched.

## Testing

- **Unit** — new `DirectRepositionPolicyTest`: Δy of -1/0/+1 within range → true;
  Δy of ±2 → false; horizontal beyond gate → false; boundary cases.
- **Unit** — re-run `EaseRotationTest` / `RotationControllerTest`: the changes are
  default-value only, so existing invariants (monotonic progress, exact arrival,
  angular-speed cap honored) must still hold. Add a case pinning
  `capDuration` behavior at the new 320 °/s cap if not already covered.
- **In-game** — pathfinder ON, flat corridor and a layer descent: the miner must
  start the reposition step in the same tick it decides to move (no multi-tick
  stall), and block-to-block aiming is visibly quicker without a start jerk.
  Confirm far/obstructed targets still route through A* (fast-path declines).

## Risks & mitigations

- **Fast-path shoves player into a wall** → clear-corridor check + A* fallback +
  existing `checkNoProgress` 3 s backstop.
- **Main-thread `findMiningPosition` frame hitch** → cheap target pre-gate skips
  it for far targets; `miningSpotFor` caches per target so a stable reposition
  runs it once, not per tick.
- **Rotation too fast / reads as aimbot** → values are conservative (150 ms base,
  320 °/s) and remain user-tunable; the ease-in-out start is preserved.

## Out of scope

- Walk-target selection cache (`WALK_TARGET_CACHE_TICKS = 40`) is left as-is;
  the user identified movement/decision-to-a-spot latency, not target churn, and
  shortening it trades the O(n·125) scoring perf. Revisit only if re-orientation
  still lags after the fast-path.
- Mining reaction cadence (reaction delay, airborne wait) — the user confirmed
  the lag is repositioning, not the pre-swing delay.
