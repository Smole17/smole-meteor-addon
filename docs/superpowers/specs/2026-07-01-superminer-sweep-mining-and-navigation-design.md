# SuperMiner — Sweep Mining and Navigation Fix

Date: 2026-07-01
Module: `ru.smole.addon.feature.SuperMiner`
Supersedes: `2026-03-31-superminer-rewrite-design.md` (the state-machine rewrite,
already implemented; this spec fixes the behavior on top of it).

## Problem

The intended usage loop is: define a cuboid of blocks with `pos-1`/`pos-2`, set a
block filter and a head-movement mining style, and let the module walk to blocks /
move around / jump when needed, mine, and repeat. Three things break it today:

1. **Walking is blind.** `PathExecutor.tick()` computes `targetYaw`/`targetPitch`
   toward the current waypoint (`PathExecutor.java:278-279`) but nothing ever
   applies them: `SuperMiner.applyPathfindingMovement` copies only the key states,
   and `updateWalkingRotation` aims the head at the *ore block*, not the path.
   Steering is bucketed relative to the current facing, and when the waypoint is
   behind (>135° off) the executor presses forward anyway ("player should turn",
   `PathExecutor.java:229-231`) — the player walks away from the path and sticks.
2. **The pathfinder rejects the terrain a miner creates and accepts hazards.**
   `AStarPathfinder.calculateMoveCost` demands 3 blocks of clearance
   (`canWalkThrough(to.y+1) && canWalkThrough(to.y+2)`), so ordinary 2-tall
   tunnels are impassable. Meanwhile `MovementHelper.canWalkThrough`'s
   empty-collision-shape shortcut (line 45) fires before the fire/cobweb/fluid
   rejections, so lava, water, fire, and cobwebs count as walkable air. Path
   smoothing merges two 1-block step-ups into an unclimbable 2-block rise, the
   waypoint reach check accepts standing a full block below an ascend waypoint
   (vertical < 2.0), and dist-2 gap jumps are planned but require a sprint-jump
   the executor never performs.
3. **Mining is an orbit, not a sweep.** The rotation base lerps toward one
   committed target at 3°/tick and the pattern oscillates ±width/2 around it,
   spending most ticks over air or off-filter blocks. A real player on an
   instant-break server holds LMB and drags the crosshair across the block
   field, reaching ~20 blocks/sec. Hold mode also keeps the attack key pressed
   regardless of what the crosshair is actually on, so it can break blacklisted
   blocks the pattern wanders across.

Verdict for the user's "code or config?" question: **code**. No configuration of
the current build applies rotation to path following or sweeps the crosshair.

## Decisions made with the user

- Cuboid semantics stay as today: `pos-1`/`pos-2` bound the **blocks to mine**;
  the player may step out but returns (`return-to-area`), which must no longer
  require the pathfinder.
- Mining stays **legit**: real client rotations plus the held attack key. No
  break packets (SuperNuker/BetterMine style is out of scope).
- Approach B: new sweep-aim mining controller + navigation fixes, keeping the
  existing state machine and all setting names/types/defaults.

## Design

### 1. Sweep-aim mining (state MINING)

New pure class `ru.smole.addon.feature.superminer.SweepAimController` owns the
crosshair trajectory. `SuperMiner` feeds it world facts; it returns the next
yaw/pitch. Contract (all angles in degrees, no Minecraft types except
`BlockPos`/`Vec3d` value math):

- **Target selection.** Given the eye position, current yaw/pitch, and the list
  of reachable filtered blocks (already computed by `SuperMiner`), pick the
  block minimizing angular distance from the current look direction —
  `sqrt(wrapDegrees(Δyaw)² + Δpitch²)`. Greedy nearest-angle-next ordering makes
  the crosshair flow across a wall or floor in a natural serpentine without
  cross-screen flicks.
- **Bounded turn.** Per tick, step yaw/pitch toward the target's aim point at
  most `rotation-speed` degrees (the existing setting, made always visible —
  see Settings). The aim point reuses the current `getTargetPoint` face-biasing
  logic (aim below center for blocks overhead, above center for blocks
  underfoot).
- **Advance condition.** The controller is re-fed the reachable list every
  tick; when its current target is gone from the list (broken → air, or now
  unreachable) it immediately selects the next one. No dwell timer: on an
  instant-break server the block dies the tick the crosshair lands and the
  sweep keeps flowing (~20 bps); on a normal server the crosshair naturally
  dwells until the block breaks.
- **Anti-stuck.** If the same target survives `MAX_TARGET_TICKS` (100) under
  the crosshair, put it into a temporary exclusion set with a 100-tick TTL and
  advance. Exclusions are cleared on scan when the block is gone.
- **Pattern jitter.** The existing `RotationPattern` implementations become a
  humanizing offset added on top of the sweep aim, with amplitude
  `pattern-width`/`pattern-height` and phase speed `pattern-speed`. The jitter
  is attenuated near the target — scaled by
  `min(1, angularDistanceToTarget / 15°)` — so the crosshair actually lands on
  the block instead of orbiting it. `PatternType.Direct` = no jitter. Pattern
  instances are cached per activation (one instance per type), which fixes
  `RandomPattern` (state currently reset by per-tick `new`) and lets
  `SpiralPattern` receive an unbounded phase (drop the `% 360` wrap; patterns
  that need periodicity wrap internally).

Attack key handling in MINING:

- Hold mode: attack key held while a valid sweep target exists, **except** on
  ticks when the crosshair block (raycast along the actual player rotation) is
  a non-air block that is *not* in `blocksToMine` — then release for that tick.
  This protects blacklisted blocks during sweep transit. `hold-reset` behavior
  is unchanged.
- Click mode: unchanged (`timesPressed` increment per tick), still gated on the
  crosshair being over a filtered block.

### 2. Navigation (states WALKING / RETURNING)

**Rotation ownership.** Exactly one system rotates the player per state:
MINING → SweepAimController; WALKING/RETURNING → waypoint rotation;
IDLE → nobody. Walking rotation applies even when `rotate` is off (movement
cannot work without turning the body); the `rotate` setting now governs mining
rotation only (description updated).

**Waypoint rotation.** `PathExecutor.tick()` keeps filling
`MovementInput.targetYaw`/`targetPitch`: yaw toward the current waypoint; pitch
toward the center of the waypoint's upper face (a mild downward look on flat
ground, slightly up on ascents), clamped to [-45°, 45°].
`SuperMiner.applyPathfindingMovement` now applies them with the
same bounded-speed turn used for mining (`rotation-speed`). With the body
facing the waypoint, the executor's forward/strafe bucketing and its
`horizontalFacing`-based jump checks become correct by construction. The
">135° → press forward anyway" branch is removed; when far off-angle the
executor turns without walking (same rule `moveToward` already uses).

**`moveToward` fallback** (pathfinder off, or after repeated path failures)
keeps its current turn-then-walk logic and remains the RETURNING fallback.

**A* / MovementHelper fixes** (`AStarPathfinder.java`, `MovementHelper.java`):

- *2-tall tunnels:* destination requires only `isSafeToStandAt(to)` (feet +
  head + floor). The extra `canWalkThrough(to.y+2)` requirement is dropped for
  flat and descending moves; ascending (+1) moves additionally require
  `canWalkThrough(from.up(2))` for the jump arc.
- *Hazards:* in `canWalkThrough`, move the fluid / fire / cobweb / sweet-berry
  / powder-snow rejections **before** the empty-collision-shape shortcut. In
  `getFallDistance`, abort (return > max) if the fall column contains a
  non-passable hazard, so paths cannot drop through or into lava/water/fire.
- *Gap jumps removed:* delete the dist-2 jump moves from `getMoves` (they
  require a sprint-jump the executor cannot perform and currently guarantee a
  stuck cycle). Remaining moves: 4 cardinals, flat diagonals, ±1 step-ups,
  falls up to `max-fall-height`.
- *Reach check:* waypoint reached ⇔ feet block equals the waypoint, or
  horizontal < 0.8 **and** |Δy| ≤ 1.1 (was < 2.0, which "reached" ascend
  waypoints from a block below and desynced the path).
- *Smoothing:* `smoothPath` may only merge runs of waypoints sharing the same
  Y (line-of-sight checked as today within the run). Mixed-Y segments are kept
  verbatim, so step-ups can never be collapsed into unclimbable rises.
- *Jump direction:* the executor's gap/obstacle jump probes use the direction
  toward the current waypoint (movement vector), not `getHorizontalFacing()` —
  redundant with the rotation fix but keeps jumping correct during the first
  turning ticks.
- *Search internals:* proper closed set (`HashSet<Long>` keyed by
  `BlockPos.asLong()`), nodes re-inserted into the priority queue on
  improvement instead of mutated in place, move templates precomputed once per
  configuration instead of ~40 allocations per expansion. The weighted
  (inadmissible) heuristic stays — speed over optimality is fine here — but is
  documented as such. Partial-path fallback stays.
- *Dead code out:* `PathNode.heapIndex`, `PathExecutor.needsRecalculation`/
  `recalcAttempts`/`MAX_TICKS_PER_WAYPOINT`, `MovementInput.backward`.

### 3. Area / return logic

- `shouldReturn()` no longer requires `use-pathfinder` — it needs only
  `use-area` + `return-to-area`. RETURNING moves via the pathfinder when
  enabled, else `moveToward`. (`return-to-area` and `max-return-distance`
  visibility conditions drop the `usePathfinder` term.)
- `scanBlocks()` includes **all** blocks of the area whenever `use-area` is on
  (currently gated on `use-area && use-pathfinder`), because WALKING needs
  out-of-range blocks in the list regardless of how movement is executed.
  Without an area, the extended-range scan is unchanged.
- Layer mining, layer progression, and stuck counters are unchanged.

### 4. Settings

No settings added, removed, or renamed. Semantics adjusted:

- `rotation-speed`: always visible; description becomes "How fast the crosshair
  moves (degrees per tick)". Governs the sweep in MINING and the turn rate in
  WALKING/RETURNING. Default stays 25.
- `rotation-pattern` + `pattern-width/height/speed`: jitter shape/amplitude/
  phase-speed on top of the sweep; `Direct` = no jitter.
- `rotate`: mining-rotation toggle only (walking always rotates).
- `return-to-area` / `max-return-distance`: no longer gated on
  `use-pathfinder`.

Recommended config after the fix: `mine-mode: Hold`, `rotate: on`,
`use-pathfinder: on`, `allow-jump: on`, defaults elsewhere.

## Files

New:
- `src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java`
- `src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java`

Modified:
- `feature/SuperMiner.java` — MINING tick uses SweepAimController; attack-key
  guard; walking/returning rotation from MovementInput; shouldReturn/scan/
  visibility changes; cached pattern instances.
- `pathfinder/PathExecutor.java` — reach check, jump direction, remove the
  press-forward-when-behind branch and dead members.
- `pathfinder/AStarPathfinder.java` — clearance rules, move set, closed set,
  reinsertion, precomputed moves, Y-safe smoothing.
- `pathfinder/MovementHelper.java` — hazard ordering, hazard-aware
  `getFallDistance`.
- `pathfinder/PathNode.java` — drop `heapIndex` and the ad-hoc `hash()`
  (`AStarPathfinder` keys its node map by `BlockPos.asLong()` instead).

Deleted:
- `mixin/IClientPlayerInteractionManagerAccessor.java` (0-byte placeholder,
  unregistered).

Restored (housekeeping, referenced by CLAUDE.md and at git-gc risk in orphaned
commit `2ff6a70`):
- `docs/superpowers/specs/2026-03-31-superminer-rewrite-design.md` with a
  "Superseded by" note pointing here.

Unchanged: all `RotationPattern` implementations (they are consumed
differently — cached instances, unbounded phase — but their code needs no
edits: every pattern already wraps internally or is naturally periodic),
`PatternType`/`MineMode`/`ListMode`, all mixins, `SmoleAddon.java`,
`smole-addon.json`.

## Testing

JUnit (no Minecraft classes):
- `SweepAimControllerTest`: greedy nearest-angle ordering produces a serpentine
  over a grid of aim points; bounded turn respects the per-tick cap and wraps
  correctly across ±180°; target advance on removal from the reachable list;
  exclusion TTL after the stuck timeout; jitter attenuation reaches zero at the
  target.
- Reach-check predicate extracted as a static pure method and tested (feet
  match, horizontal+|Δy| bounds).

Manual via `./gradlew runClient` (JDK 21 per project note): 2-tall tunnel
traversal, refusal to path into lava, return-to-area with pathfinder off,
sustained sweep BPS on an instant-break world, blacklist protection during
sweep transit.

## Out of scope (YAGNI)

- Packet mining / silent (server-only) rotations.
- Sprint-jump execution for 2-block gaps.
- Mining while walking; door opening; ladder climbing; block placing.
- Multi-cuboid selections (SuperNuker-style) for SuperMiner.
- Any change to `ClientPlayerInteractionManagerMixin` / BetterMine coupling.
