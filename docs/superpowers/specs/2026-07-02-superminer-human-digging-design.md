# SuperMiner: Human-Realistic Adaptive Block-Breaking Design

> Status: approved design, pending implementation plan.
> Baseline: the current **working tree** (uncommitted changes to `SuperMiner.java`
> and `AStarPathfinder.java`, plus untracked `superminer/` and `pathfinder/`
> helpers), not `HEAD`. Implementation must reconcile with concurrent edits.
> Reference implementation studied: **MightyMiner v2**
> (`com.jelly.mightyminerv2`, MC 1.8.9 Forge Hypixel Skyblock bot).

## Goal

Make SuperMiner **emulate a normal player digging blocks**: honor real per-block
break timing (blocks that break instantly, instantly-on-the-ground-only, or over
several ticks — including the airborne ÷5 penalty), and layer human input cadence
on top (reaction delay before the first swing, a believable tap-vs-hold choice per
block, brief inter-block pauses). Aiming and movement are already MightyMiner-grade
and are kept.

## Background: what already works (do not rebuild)

SuperMiner **already delegates break timing to vanilla Minecraft**. It breaks by
holding the vanilla attack key (`mc.options.attackKey`); vanilla
`ClientPlayerInteractionManager.handleBlockBreaking` then accumulates
`BlockState.calcBlockBreakingDelta` per tick until progress ≥ 1.0. That formula
already bakes in tool multiplier, Efficiency, Haste, Mining Fatigue, submersion,
and the **÷5 airborne penalty**. SuperMiner also already computes the per-block
break estimate:

```java
// SuperMiner.java:1089 (collectAimCandidates)
float breakDelta = blockState.calcBlockBreakingDelta(mc.player, mc.world, pos);
// SuperMiner.java:1099
int breakTicks = breakDelta >= 1f ? 1 : Math.min(MAX_BREAK_TICKS, (int) Math.ceil(1f / breakDelta));
```

Today `breakTicks` only widens the sweep's anti-stuck dwell budget — it never
shapes input. So the physics is right; the **gaps** are:

1. **No human cadence** — no reaction delay, no inter-block pause, no variation.
2. **Not adaptive per block** — a global `Hold`/`Click` toggle instead of
   "tap an instant block, hold a slow one."
3. **`Click` mode fires every tick (~20/s)** — inhuman and can reset vanilla
   break progress on slow blocks (`SuperMiner.java:1049-1054`).

## Non-goals (explicitly out of scope)

- **No force-break / packet block-breaking.** Timing stays vanilla-delegated
  ("observe, don't assume" — MightyMiner's core principle).
- **No tool auto-switching.** The player holds the correct pickaxe; the module
  reads whatever `calcBlockBreakingDelta` returns for the held item.
- **No rotation packet spoofing.** Target servers are vanilla / near-vanilla, so
  the existing client-side `SweepAimController` head-turn stays.
- **No new pathfinder / aim engine.** `AStarPathfinder`, `PathExecutor`,
  `SweepAimController`, `DigDownPolicy`, `BlockVerdictCache` are reused as-is.

## Design decisions (from requirements Q&A)

| Question | Decision |
|---|---|
| Core goal | Keep exact vanilla timing; add human cadence + per-block adaptivity |
| Servers | Vanilla / near-vanilla — trust `calcBlockBreakingDelta` fully |
| Break mode | New `Adaptive` (default); manual `Hold`/`Click` kept as overrides |
| Airborne blocks | Prefer to mine grounded; airborne mining is a **bounded last resort** (no path to reposition **or** wait expired) |
| Tool switching | Out of scope |
| Rotation | Keep client-side `SweepAimController` |
| Humanization | On by default, fully tunable down to zero (= fastest) |

## Architecture

Two **pure, Minecraft-free, unit-tested** classes (mirroring `DigDownPolicy`,
`SweepAimController`, `WalkMath`, `BlockVerdictCache`), wired into one choke point
in `tickMining`. No Minecraft types leak into either class, so both are fully
testable under JUnit with an injected `java.util.Random`.

### 1. `BreakTier` (enum) — `feature/superminer/BreakTier.java`

```java
public enum BreakTier {
    INSTANT,              // deltaGround >= 5  → 1 tick even while airborne
    INSTANT_GROUND_ONLY,  // 1 <= deltaGround < 5 → 1 tick grounded, several airborne
    MULTI_TICK            // deltaGround < 1  → never instant
}
```

### 2. `BreakTiming` (pure classifier) — `feature/superminer/BreakTiming.java`

Input is the **actual** `calcBlockBreakingDelta` value (already airborne-adjusted
by vanilla) plus whether the player is on the ground. It reconstructs the
ground-delta to pick the tier, and moves the `:1099` break-ticks math here.

```java
public final class BreakTiming {
    public static final int MAX_BREAK_TICKS = 1200;

    public record Result(BreakTier tier, int breakTicks) {}

    /**
     * @param actualDelta calcBlockBreakingDelta for the held tool at the target,
     *                    as returned by vanilla (already ÷5 if the player is airborne).
     * @param onGround    mc.player.isOnGround()
     */
    public static Result classify(float actualDelta, boolean onGround) {
        if (actualDelta <= 0f) return new Result(BreakTier.MULTI_TICK, MAX_BREAK_TICKS);

        float deltaGround = onGround ? actualDelta : actualDelta * 5f;
        BreakTier tier =
            deltaGround >= 5f ? BreakTier.INSTANT :
            deltaGround >= 1f ? BreakTier.INSTANT_GROUND_ONLY :
                                BreakTier.MULTI_TICK;

        int breakTicks = actualDelta >= 1f
            ? 1
            : Math.min(MAX_BREAK_TICKS, (int) Math.ceil(1f / actualDelta));
        return new Result(tier, breakTicks);
    }
}
```

Tier maps directly onto the user's three categories:

| Tier | `deltaGround` | On ground | Airborne (÷5) |
|---|---|---|---|
| `INSTANT` | ≥ 5 | 1 tick | 1 tick |
| `INSTANT_GROUND_ONLY` | 1–5 | 1 tick | `ceil(5/deltaGround)` ticks |
| `MULTI_TICK` | < 1 | `ceil(1/deltaGround)` ticks | `≈ ceil(5/deltaGround)` ticks |

### 3. `BreakAction` (enum) — `feature/superminer/BreakAction.java`

```java
public enum BreakAction {
    HOLD,  // keep the attack key down this tick (multi-tick break in progress)
    TAP,   // emit exactly one click this tick (instant break), then settle
    WAIT   // attack key up this tick (reaction delay / inter-block pause / airborne wait)
}
```

### 4. `BreakCadenceController` (pure state machine) — `feature/superminer/BreakCadenceController.java`

A per-tick state machine with an injected `Random`. It never inspects Minecraft;
SuperMiner feeds it booleans and a tier, and maps the returned `BreakAction` onto
existing key primitives.

**Config** (from settings; injected once):

```java
public record Config(
    boolean humanize,          // gates reaction delay + inter-block pause
    int reactionMinTicks,      // e.g. 0
    int reactionMaxTicks,      // e.g. 3
    int interBlockPauseMinTicks,// e.g. 0
    int interBlockPauseMaxTicks,// e.g. 4
    int tapSettleTicks,        // respect vanilla post-break cooldown, e.g. 5
    int maxAirborneWaitTicks   // e.g. 12; 0 = mine airborne immediately
) {}
```

**Per-tick input / output:**

```java
public BreakAction tick(
    BreakTier tier,
    boolean onGround,
    boolean allowAirborneBreak, // SuperMiner: true when repositioning is exhausted
    boolean targetChanged,      // committed sweep target id differs from last tick
    boolean blockJustBroke      // target BlockPos blockstate changed since last tick
);
```

**Internal phases** and transitions:

- `IDLE` — no work. Returns `WAIT`.
- On `targetChanged` (a genuinely new committed target, **not** a crosshair
  flicker — SuperMiner's `EMPTY_CANDIDATE_GRACE` already absorbs flicker) →
  enter `REACTION` with a fresh countdown `random[reactionMin..reactionMax]`
  (0 when `humanize` is false).
- `REACTION` — returns `WAIT` while counting down; at 0 → `ENGAGE`.
- `ENGAGE` (decides based on tier + ground):
  - `MULTI_TICK`, **or** any penalized tier when airborne mining is permitted →
    `HOLD` and stay in `BREAKING`.
  - `INSTANT` / `INSTANT_GROUND_ONLY` while grounded (and `INSTANT` while
    airborne) → emit one `TAP`, enter `TAP_SETTLE`.
  - `INSTANT_GROUND_ONLY` / `MULTI_TICK` while **airborne** and
    `!allowAirborneBreak` → enter `AIRBORNE_WAIT`.
- `BREAKING` — continuous `HOLD` (**"Hold means hold"**: never emit `WAIT`
  mid-break, or vanilla progress resets). Leaves only on `blockJustBroke`
  (→ `INTER_BLOCK_PAUSE`) or `targetChanged` (→ `REACTION`).
- `TAP_SETTLE` — `WAIT` for `tapSettleTicks` (respects vanilla's ~5-tick
  `blockBreakingCooldown` so we never out-click the engine). On `blockJustBroke`
  → `INTER_BLOCK_PAUSE`; else at 0 → `ENGAGE` (re-tap if the block somehow
  survived).
- `AIRBORNE_WAIT` — `WAIT`, counting down `maxAirborneWaitTicks`. If `onGround`
  becomes true → `ENGAGE` (full speed). If the counter hits 0 **or**
  `allowAirborneBreak` flips true → `ENGAGE` (last-resort slow airborne break).
- `INTER_BLOCK_PAUSE` — `WAIT` for `random[pauseMin..pauseMax]` (0 when
  `humanize` false); at 0 → `IDLE` (next `targetChanged` starts the next block).

**Degenerate behavior when `humanize` is false:** reaction delay and inter-block
pause are 0, so the controller reduces to "tap instant blocks once (respecting the
tap-settle cooldown), hold multi-tick blocks" — i.e. it still fixes the broken
20/s `Click` behavior and still classifies tiers, just with no added pauses.
Airborne policy is independent of `humanize` (it is correctness, not flavor) and
is disabled by setting `maxAirborneWaitTicks = 0`.

## Wiring into `SuperMiner.java`

### Break dispatch (`tickMining`, currently `:1043-1054`)

Replace the `mineMode` branch with:

```java
// After targetBlock is resolved (:1039) and findNextTarget() (:1041):
switch (mineMode.get()) {
    case Hold -> mineBlockHold(true);            // manual override, unchanged
    case Click -> tapOnce(getCrosshairBlock());  // FIX: single tap, not per-tick
    case Adaptive -> {
        BlockState ts = mc.world.getBlockState(targetBlock);
        float delta = ts.calcBlockBreakingDelta(mc.player, mc.world, targetBlock);
        boolean onGround = mc.player.isOnGround();
        BreakTiming.Result r = BreakTiming.classify(delta, onGround);
        boolean broke = /* targetBlock blockstate changed vs last tick */;
        boolean changed = /* committed target id changed vs last tick */;
        boolean allowAir = /* no grounded reposition available (see below) */;
        switch (cadence.tick(r.tier(), onGround, allowAir, changed, broke)) {
            case HOLD -> mineBlockHold(true);
            case WAIT -> mineBlockHold(false); // key up (safe: not mid multi-tick hold)
            case TAP  -> tapOnce(targetBlock);
        }
    }
}
```

- Preserve `EMPTY_CANDIDATE_GRACE` (`emptyCandidateTicks`) and the
  pause-while-moving freeze (`:996-1004`) exactly.
- `WAIT → mineBlockHold(false)` only ever happens outside a `BREAKING` hold, so it
  never chatters LMB mid multi-tick break.

### Block-broke detection (port MightyMiner's "observe")

Track `lastTargetBlock` + its `Block` type. Each MINING tick, `blockJustBroke =
targetBlock == lastTargetBlock && world block type changed` (à la
`BreakingState.java:125-128`). Gives snappy retarget the same tick a block breaks,
instead of waiting for the 10-tick rescan.

### `allowAirborneBreak` source

SuperMiner sets it `true` when the player is airborne **and** the grounded flow has
no move: no reachable grounded candidate (`hasMineableCandidate()` false for
grounded targets) and the pathfinder cannot reposition to a stand. This is exactly
the user's "algorithm can't find a path and there are no blocks nearby" last
resort. Default (`false`) makes the controller wait to land.

### `tapOnce(BlockPos)` helper

Extract from the current `mineBlockClick` (`:1923`): emit a single rising-edge
click (bump `IKeyBindingAccessor.setTimesPressed` + `setPressed(true)` for one
tick). It **self-guards with a cooldown** (a `lastTapTick` field + `tapSettleTicks`
gap): calling it every tick still yields at most one human-paced tap per settle
window. This makes manual `Click` mode safe to call unconditionally each tick
(fixing the 20/s spam), while the Adaptive `TAP` path additionally gates it via the
controller's `TAP_SETTLE` phase — the double guard is harmless.

### `MineMode` enum

```java
public enum MineMode { Adaptive, Hold, Click }  // Adaptive is the new default
```

`mineMode` setting default → `Adaptive`. Backward compatible: existing configs
saved as `Hold`/`Click` still resolve.

## Settings (new `sgHumanize` group, or appended to existing group)

| Setting | Type | Default | Visible when |
|---|---|---|---|
| `break-mode` | enum `MineMode` | `Adaptive` | always |
| `humanize` | bool | `true` | `break-mode == Adaptive` |
| `reaction-delay` | int range (ticks) | 0–3 | `humanize` |
| `inter-block-pause` | int range (ticks) | 0–4 | `humanize` |
| `max-airborne-wait` | int (ticks) | 12 | `break-mode == Adaptive` |

`tapSettleTicks` is a constant (5, matching vanilla `blockBreakingCooldown`), not a
setting. Defaults are confirmed at review and are all reducible to 0 for max speed.

## Part 2: `use-area` settings UI — ALREADY APPLIED (verify only)

The requested fix — show `pos-1`/`pos-2` only when `use-area` is on, and place them
**below** the toggle — is **already present in the working tree**
(`SuperMiner.java:151-173`): `useArea` is now declared first (`defaultValue(true)`),
and both `pos1`/`pos2` carry `.visible(useArea::get)`. Remaining work is
verification plus a cosmetic indentation cleanup of the manually inserted
`.visible(...)` lines. No behavioral change, no 3D-render change (the existing area
box render at `:2559-2579` stays).

## Testing (TDD, JUnit 5, no Minecraft)

### `BreakTimingTest`
Table-driven over `classify(actualDelta, onGround)`:
- `delta 6, ground` → `INSTANT`, 1 tick.
- `delta 6, air` → `INSTANT` (deltaGround 30), 1 tick.
- `delta 2, ground` → `INSTANT_GROUND_ONLY`, 1 tick.
- `delta 0.4, air` (same ore, ÷5 of ground 2) → `INSTANT_GROUND_ONLY`
  (deltaGround 2), `ceil(1/0.4)=3` ticks.
- `delta 0.1, ground` → `MULTI_TICK`, 10 ticks.
- `delta 0` → `MULTI_TICK`, `MAX_BREAK_TICKS`.

### `BreakCadenceControllerTest` (seeded `Random`)
- Instant grounded → exactly one `TAP`, then `WAIT`s (no repeat tap before settle).
- Multi-tick grounded → continuous `HOLD`, never a `WAIT` mid-break.
- Reaction delay → N `WAIT`s (N in `[reactionMin..reactionMax]`) then `HOLD`/`TAP`.
- Inter-block pause → after `blockJustBroke`, M `WAIT`s before next engagement.
- Airborne penalized, `!allowAirborneBreak` → `WAIT`; on landing → `HOLD`.
- Airborne penalized, wait expires → `HOLD` (last resort).
- `allowAirborneBreak == true` → immediate `HOLD` while airborne.
- Airborne `INSTANT` → `TAP` immediately (no wait).
- `humanize == false` → no reaction/pause `WAIT`s; still one `TAP` per instant block.

### Manual verification (`./gradlew runClient`, JDK 21)
Grass (instant), stone with a pickaxe (multi-tick), and jumping over a target
(airborne) — confirm tap vs hold vs wait-to-land behavior. Build on **JDK 21**
(default JDK breaks Lombok — project memory).

## Files

**Add:**
- `src/main/java/ru/smole/addon/feature/superminer/BreakTier.java`
- `src/main/java/ru/smole/addon/feature/superminer/BreakTiming.java`
- `src/main/java/ru/smole/addon/feature/superminer/BreakAction.java`
- `src/main/java/ru/smole/addon/feature/superminer/BreakCadenceController.java`
- `src/test/java/ru/smole/addon/feature/superminer/BreakTimingTest.java`
- `src/test/java/ru/smole/addon/feature/superminer/BreakCadenceControllerTest.java`

**Modify:**
- `src/main/java/ru/smole/addon/feature/superminer/MineMode.java` — add `Adaptive`.
- `src/main/java/ru/smole/addon/feature/SuperMiner.java` — break dispatch
  (`~:1043-1054`), `tapOnce` extraction from `mineBlockClick` (`~:1923`),
  block-broke poll, `allowAirborneBreak` wiring, cadence controller field +
  settings, `break-mode` default. Optionally source `Candidate.breakTicks`
  (`:1099`) from `BreakTiming` for DRY.
- `use-area` UI: verify + indentation cleanup only (already applied).

**Reuse unchanged:** `SweepAimController`, `DigDownPolicy`, `WalkTargetExclusions`,
`AStarPathfinder`, `PathExecutor`, `MovementHelper`, `PathNode`, `WalkMath`,
`BlockVerdictCache`, `IKeyBindingAccessor`.

## Open defaults to confirm at review

- Reaction delay 0–3 ticks, inter-block pause 0–4 ticks, `max-airborne-wait` 12
  ticks, `tapSettleTicks` 5.
- `humanize` on by default.
- Whether manual `Click` mode should also gain a small settle (recommended: yes,
  reuse `tapOnce` + a fixed cooldown to kill the 20/s spam even in manual mode).

## Environment (verified)

MC `1.21.11`, Yarn `1.21.11+build.5`, Meteor `1.21.11-SNAPSHOT`; build on JDK 21.
