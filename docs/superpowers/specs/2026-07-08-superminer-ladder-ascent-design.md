# SuperMiner — Sweep ladder ascent (climb out of a mined-out bottom)

> **SUPERSEDED (2026-07-09):** the ladder-ascent feature was removed. See
> `docs/superpowers/specs/2026-07-09-superminer-descent-depth-cap-design.md`.

**Date:** 2026-07-08
**Status:** approved (design)

## Problem

In Sweep (free, non-area) mode the miner can end up at the **bottom of a server
mine** with the local candidate field mined out. Diag evidence (user log,
2026-07-08): long stretches of `0.0 BPS | state M0 W20-W30 | cand~0.0-4.9` —
the miner walks/idles among crumbs at the bottom while the workable ore sits on
higher levels, reachable only by the **ladder columns on the mine walls**.

Nothing in the current system can take the miner *up*:

- `scanWalkTarget()` (`SuperMiner.java:3021-3025`) docks candidates above
  `playerY + 2` by 2.0/block, and the candidate sort adds 1000/block for
  above-player blocks when `allow-jump` is off — upper masses always lose.
- The scan cube is `range*3` (~15 blocks): richer layers above that are
  invisible, so there is no signal that "up is better".
- Neither `AStarPathfinder` nor `PathExecutor` knows ladders exist.

User-confirmed facts and decisions:

- The way out of this mine's bottom is **ladder blocks on the walls** (not
  stepped terrain).
- Dismount rule: **"climb until you see ore"** — while climbing, keep the
  normal periodic rescan running; step off at the first height with a viable
  mass and a standable floor next to the ladder.
- No mining while climbing (a human doesn't mine from a ladder).
- Trigger must be conservative: fire only after ~2-3 s of confirmed starvation,
  with a ~15 s cooldown after a dismount so the miner commits to the new layer.
- Priority stays: ~20 BPS *and* human-like motion. The trigger only fires when
  BPS is already 0 (starved), so climbing is strictly better than the status
  quo (grinding crumbs / idling).

## Non-goals

- **No ladder support in A*/PathExecutor.** Climbing is a dedicated behavior
  layered on the state machine; the pathfinder is only used, unchanged, to walk
  to the ladder base (it already handles +1 step-ups).
- **No block placement / pillaring up.**
- **No ladder *descent*.** Going down is already covered by dig-down/layer
  descent; ladders are used upward only.
- **Area mode (`useArea`) unchanged.** Ascent is a free-sweep behavior; area
  mode has explicit bounds and layer logic.
- `RETURNING` unchanged.

## Component 1 — `LadderAscentPolicy` (pure, new file)

When to *start* an ascent. Mirrors `LayerDescentPolicy` / `WalkStarvationPolicy`
style: static pure predicate + named constants, unit-tested without Minecraft.

Inputs, evaluated once per tick in `onTick` after `findWalkTarget()`:

- `viableMassExists` — `walkTargetViable` after the walk-target scan (already
  includes the exclusion safety valve re-scan).
- `nearbyCandidates` — `nearbyMineableCount()` (existing helper used by the
  crumb-stop gate).
- `starvedTicks` — consecutive ticks with (`!viableMassExists` and
  `nearbyCandidates < CRUMB_STOP_MIN`); resets to 0 the moment either recovers.
- `cooldownTicks` — ticks left of the post-dismount/abort cooldown.

Decision: ascend when `starvedTicks >= ASCENT_STARVE_TICKS` (50 ticks = 2.5 s)
and `cooldownTicks <= 0`. Constants: `ASCENT_STARVE_TICKS = 50`,
`ASCENT_COOLDOWN_TICKS = 300` (15 s).

Gates applied by the caller (not in the policy): module setting
`climb-ladders` on, `!useArea`, state is IDLE or WALKING (never interrupts
active MINING — starvation implies there is nothing to mine anyway).

## Component 2 — Ladder column scan (pure core, new file `LadderColumnScan`)

Finds where to climb. Runs **only** when the ascent trigger fires (and on
re-search after an aborted column), never per-tick.

- Impure shell in `SuperMiner`: iterate blocks in a horizontal radius
  `LADDER_SEARCH_RADIUS = 24` (vertical: `-4..+8` around feet — the entry is
  what matters, columns extend upward on their own), collect positions whose
  `BlockState` is a ladder (`Blocks.LADDER`; climbable check
  `state.isIn(BlockTags.CLIMBABLE)` so vines/scaffolding in other mines work
  too).
- Pure core: group positions into **columns** (same X/Z, contiguous Y runs),
  compute each column's `base` (lowest cell) and `topY`, drop columns whose
  base is in the exclusion set, return the column with the nearest base
  (horizontal distance). Pure over a `long`-keyed set + position list, like
  `EvalInvalidation`.
- Failed columns are excluded via a new `WalkTargetExclusions` instance
  (`ladderExclusions`, TTL 600 ticks = 30 s — same as walk exclusions).
- No ladder found → nothing happens; the trigger may re-fire, but re-search is
  rate-limited by `ASCENT_RESEARCH_COOLDOWN = 100` ticks (5 s) so the starved
  miner doesn't re-scan a dead area every tick. Behavior then degrades to
  today's (crumbs/idle).

## Component 3 — State machine: approach + new `CLIMBING` state

`MinerState` gains `CLIMBING`. Flow:

1. **Trigger** (Component 1) → run ladder scan (Component 2). Found column →
   store `ascentColumn` (base + topY), set `nextTarget = base` (render), enter
   WALKING.
2. **Approach**: while `ascentColumn != null`, `tickWalking` drives toward the
   ladder base instead of `findWalkTarget()`'s pick, through the existing
   machinery (pathfinder or `moveToward` fast-path — both unchanged).
   - **Cancel-on-recovery**: each tick of the approach, if `walkTargetViable`
     becomes true (rescan found a real mass), drop `ascentColumn` and resume
     the normal flow — the whole point of climbing is finding ore, and ore
     appeared. Once CLIMBING starts, only the dismount policy exits (no
     flapping mid-ladder).
   - Approach stuck (`checkNoProgress`) → exclude column, clear
     `ascentColumn`, set re-search cooldown, back to IDLE.
3. **Mount**: player's block pos is the ladder cell (or `isClimbing()` while
   adjacent to it) → `setState(CLIMBING)`.
4. **`tickCLIMBING`**:
   - Face the ladder wall through the existing eased-rotation driver
     (`EaseRotation`), pitch ~-35° (looking up the ladder, the human posture);
     hold `forwardKey`. Vanilla climbing does the rest. No attack, no mining.
   - The periodic `scanBlocks()` in `onTick` keeps running (SCAN_INTERVAL
     cadence unchanged) — candidates refresh as the player rises.
   - Exit checks via Component 4 every tick.
5. **Dismount**: ease-rotate toward the chosen floor cell, hold forward until
   off the ladder and on ground → release keys, set
   `ascentCooldown = ASCENT_COOLDOWN_TICKS`, back to IDLE (which decides
   MINING/WALKING normally).
6. **Abort** (no-progress, see Component 4): release keys, exclude the column,
   set re-search cooldown, back to IDLE. If the player is knocked off the
   ladder (on ground, not climbing, below topY): same as abort but **without**
   excluding the column (it wasn't the ladder's fault); the trigger may retry.

`setState` gets a `CLIMBING` case in both switch blocks (enter: release attack
+ sneak, keep forward for the mount; exit: release all movement keys) —
mirroring the existing WALKING/MINING key hygiene that commit 87cb406 fixed.

## Component 4 — `LadderDismountPolicy` (pure, new file)

Per-tick exit decision while CLIMBING. Returns one of `CONTINUE / DISMOUNT /
ABORT` from:

- `viableMassNearby` — a candidate cluster `>= WalkTargetPolicy.MIN_VIABLE_CLUSTER`
  within horizontal reach whose Y is within `[feetY - 1, feetY + 2]` (computed
  by the caller from `blocksToMine`, same 5x5x5 cluster counting as
  `scanWalkTarget`).
- `standableExit` — some horizontal neighbor of the ladder cell at current feet
  Y is standable (`MovementHelper.isSafeToStandAt`).
- `atTop` — feet Y >= column `topY` (ran out of ladder).
- `noProgressTicks` — ticks without Y increase (reset on each new max Y).

Rules, in order:

1. `viableMassNearby && standableExit` → **DISMOUNT** ("saw ore, can step off").
2. `atTop` → **DISMOUNT** if `standableExit`, else **ABORT** (top leads
   nowhere — exclude column).
3. `noProgressTicks >= CLIMB_STUCK_TICKS` (40 ticks = 2 s) → **ABORT**.
4. Otherwise **CONTINUE**.

The dismount direction (which neighbor cell to walk onto) is chosen by the
caller: prefer the standable neighbor nearest the viable mass; ties broken by
distance to mass centroid.

## Settings & diagnostics

- One new setting: `climb-ladders` (BoolSetting, default **true**, in the
  pathfinder group) — "When the area is mined out, find the nearest ladder and
  climb up until minable blocks appear." Radii/timeouts stay constants.
- Diag line: state counters become `state M%d W%d C%d I%d` (C = climbing
  ticks), plus an `asc %d` counter (ascents triggered this window) so mine-
  bottom sessions show what the miner decided. CLIMBING counts as its own
  bucket, not WALKING.

## Testing

JUnit 5, mirroring the existing pure-policy test pattern
(`src/test/java/ru/smole/addon/feature/superminer/`):

- `LadderAscentPolicyTest` — fires only after the starve threshold; resets on
  recovery (viable mass appears / candidates recover); respects cooldown.
- `LadderDismountPolicyTest` — rule order (ore+exit beats atTop; atTop without
  exit aborts; stuck aborts; otherwise continues); no-progress counter
  semantics.
- `LadderColumnScanTest` — column grouping (contiguous Y runs, split columns
  count twice), nearest-base selection, exclusion filtering, empty input.
- Existing suite stays green (`./gradlew test`, JDK 21 per project memory).

In-game verification (manual): reproduce the mine-bottom scenario; expect the
diag line to show an `asc` event within ~3 s of starvation, C-ticks while
climbing, and mining resuming at a higher level without toggle intervention.
