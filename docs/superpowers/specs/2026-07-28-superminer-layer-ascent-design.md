# SuperMiner — Layer Ascent (hop up instead of always digging down)

**Date:** 2026-07-28
**Status:** Design approved, pending implementation plan
**Scope:** free-Sweep only (`mineMode == Sweep && !useArea`), gated on `allow-jump`
**Relates to:** `2026-07-09-superminer-descent-depth-cap-design.md` (shares the `cycleTopY` anchor
and the same `Sweep && !useArea` perimeter)

## 1. Problem

SuperMiner's vertical movement is one-way: it descends, never climbs. `allow-jump` today only
affects *walking* — A\* emits ASCEND moves (`AStarPathfinder:130`), `PathExecutor` presses jump at
`dy > 0.5` (`PathExecutor:229`), and `moveToward` presses jump only when the body is already stuck
against a block (`SuperMiner.java:3772`). Nothing ever *decides* to gain a layer.

Two places actively push the other way:

- `descendNow()` / `computeDescendNow()` (`SuperMiner.java:2059`, `:2076`) is the only vertical
  decision in the module, and its only outcome is "dig the floor".
- `scanWalkTarget()` docks clusters more than 2 above the feet by `(dy - 2) × 2.0`
  (`SuperMiner.java:3641`), so an elevated mass is rarely chosen as a walk target.

The result reads as non-human: the bot works its way down layer after layer and never steps back
up onto a ledge the way a player does.

## 2. Goal

When jumping is enabled, the bot should **sometimes** take a layer *up* — hop onto an adjacent
ledge and keep mining from there — instead of always taking the layer down.

**Non-goals** (explicit, so scope stays tight):

- Area mode (`useArea`) is byte-for-byte untouched. That boundary has already produced one
  multi-hour regression; the ascent never runs there.
- The other mine modes (Hold / Click / Adaptive) are untouched.
- Regaining height when descent is blocked by `max-descent-depth` is **out of scope**. At the cap
  the bot keeps strip-mining the top band exactly as it does today.
- No ladder climbing, no multi-block vertical navigation, no new pathfinder move types.

### 2.1 Relationship to the removed ladder ascent

`docs/superpowers/specs/2026-07-08-superminer-ladder-ascent-design.md` was implemented and then
**removed** on 2026-07-09. That tombstone must not be read as a ban on this feature. What was cut,
and why, was specific:

- **Ladder climbing** — reasoning about locating, approaching, mounting and dismounting a mine-wall
  ladder. Judged non-human and, in practice, mechanically fragile.
- **A starvation trigger** — a decaying "poor area" counter that in-game never armed, because a
  thin far scatter kept `walkTargetViable = true`.
- **A `CLIMBING` state** plus three policy classes and a dedicated `tickAscent` driver.

None of that returns here. This design is a **single-block step onto an adjacent ledge**, decided
at an existing decision point that already fires reliably. It adds no state, no ladder logic and no
starvation counter.

## 3. Key insight

The module already has exactly one moment per layer where it asks "is this layer finished?" —
`descendNow()`. Today a `true` there means one thing: dig down. That is the natural place to fork,
and forking there gives three properties for free:

1. **No BPS cost.** The fork is only reachable once the current layer is spent
   (`upperReachable <= DESCEND_UPPER_THIN_MAX` and a solid floor below). A dense wall face is never
   interrupted to go climbing, which is what [[superminer-design-priority]] demands.
2. **No new trigger to tune.** The existing gate has already been debugged twice
   (`2026-07-09-superminer-descend-gate-area-wedge-fix`); reusing it inherits that work.
3. **"Sometimes" falls out naturally.** A dice roll at a binary fork *is* the requested behavior:
   sometimes up, sometimes down, no fixed pattern for an observer to lock onto.

The mechanics of the hop already exist too: `DirectRepositionPolicy.isTrivial` accepts a stand spot
one block up (`|spotY - playerY| <= 1`), so a +1 reposition is already on the instant fast path.
Only the *decision* and a small dedicated movement driver are missing (see §4.4 for why
`moveToward` cannot be reused as-is).

## 4. Design

### 4.1 `AscentPolicy` — the decision (new, pure)

New class `ru.smole.addon.feature.superminer.AscentPolicy`, in the same style as
`DescentDepthPolicy` / `DigDownPolicy` / `MineVsWalkPolicy`: no Minecraft types, fully unit-testable.

```java
public static boolean shouldAscend(boolean layerDone,
                                   boolean ledgeFound,
                                   int upperMass, int minUpperMass,
                                   int ledgeY, int cycleTopY,
                                   boolean cooldownReady,
                                   int rollPct, int chancePct)
```

All of the following must hold:

| Condition | Meaning |
| --- | --- |
| `chancePct > 0` | feature enabled |
| `layerDone` | the existing `computeDescendNow()` said the layer is spent |
| `ledgeFound` | a standable +1 ledge was located (§4.2) |
| `upperMass >= minUpperMass` | the layer above is worth standing on |
| `ledgeY <= cycleTopY` | height ceiling (§4.3) |
| `cooldownReady` | not inside a post-attempt cooldown (§4.5) |
| `rollPct < chancePct` | the dice roll — this is the "sometimes" |

`cycleTopY == Integer.MIN_VALUE` (unanchored) is treated as "no ceiling known" and **blocks** the
ascent — fail closed, so a fresh activation never climbs before the anchor is established.

`rollPct` is drawn by the **caller** (`ThreadLocalRandom.current().nextInt(100)` in
`maybeArmAscent`, matching how the module already reaches for randomness at
`SuperMiner.java:5252`) and passed in, so `AscentPolicy` stays deterministic and testable. It is
drawn once per arming attempt, never per tick.

### 4.2 `findAscentLedge()` — the geometry (stays in `SuperMiner`)

World access is required, so this lives in `SuperMiner` next to `directCorridorClear`, mirroring how
the descent gate keeps its world probes in the module and its arithmetic in `DescentDepthPolicy`.

For each of the 8 horizontal neighbours `(nx, nz)` of the player, the candidate ledge feet position
is `(nx, feetY + 1, nz)`. A candidate is accepted when:

- `MovementHelper.isSafeToStandAt(world, ledge)` — 2 blocks of clearance plus solid ground below.
  Because the ledge is at `feetY + 1`, "solid ground below" *is* the step-up block, so no separate
  check is needed.
- `ledge.getY() <= cycleTopY` (the ceiling, checked here too so rejected candidates never reach the
  policy).

`upperMass` for a candidate = the number of `blocksToMine` entries with `Y >= ledgeY` whose centre
lies within `range` of the ledge's eye position (`ledgeY + 1.62`). `blocksToMine` is already bounded
by the free-mode scan sphere, so this is a short linear pass over an already-hot list — the same
cost class as `bandHasMass`.

Among accepted candidates, pick the one with the **highest `upperMass`**, ties broken by the lower
index (deterministic). Return that ledge and its mass; return `null` when none qualifies.

Diagonal neighbours are included because the mine face is rarely axis-aligned. They carry one extra
check: at least one of the two orthogonal cells between the player and the ledge must be passable at
the *ledge's* Y, which is where the body travels on a step-up. Without it a corner-blocked ledge can
rank highest, and the hop then wedges for the full deadline and re-arms 1.5 s later — a repeating
jump-into-a-corner. (`MovementHelper.canWalkTo` has the same corner test but probes the sides at
`from.getY()`, the wrong pair of cells for a +1 step, so it is not reused.)

### 4.3 Height ceiling

`cycleTopY` (`SuperMiner.java:1052`) already tracks the highest feet-Y seen this cycle, raised every
tick at `:1739` and re-anchored automatically by the mine's reset teleport. Reusing it as the ascent
ceiling means:

- The ascent only ever **recovers height lost to descending**; it can never climb above where the
  cycle started.
- `cycleTopY` itself cannot drift upward as a result of ascending, since an ascent by construction
  stays at or below it — so `max-descent-depth` semantics are unchanged.

### 4.4 `tickAscentHop()` — the movement

Four fields on `SuperMiner`, **no new `MinerState`**:

```java
private BlockPos ascentTarget = null;       // ledge feet position; non-null = ascent in progress
private int      ascentDeadline = 0;        // remaining ticks before abandoning
private long     ascentCooldownUntil = 0L;  // post-attempt cooldown, wall-clock (nowMs)
private long     ascentSettleUntil = 0L;    // post-landing descend-suppression window, wall-clock
```

`tickAscentHop()` is an early branch at the top of `tickWalking()` (taken whenever
`ascentTarget != null`). A defensive first check — `mc.player`/`mc.world`/`mc.options` null — ends
the ascent (failure cooldown) rather than merely clearing the fields, since a bare clear would leave
the fork immediately re-armable and re-enter this method in the same tick with no cooldown to break
the recursion. Past that:

1. **Done** — feet Y `>=` `ascentTarget.getY()`, horizontal distance to the ledge centre `< 0.6`,
   **and `mc.player.isOnGround()`**: clear `ascentTarget`, stamp `ascentSettleUntil`
   (`ASCENT_SETTLE_MS` ahead, §4.6) so `computeDescendNow()` gives the new layer a beat before the
   floor unlocks again, set the success cooldown, release the hop keys, and **fall through to the
   normal `tickWalking` body** for this tick. It is deliberately *not* a direct `setState(MINING)`:
   the existing `mineBeatsWalk` / `hasMineableCandidate` logic a few lines down already picks MINING
   vs WALKING vs IDLE correctly, and short-circuiting it could enter MINING with nothing to mine from
   the new elevation. `isOnGround()` matters because crossing the ledge's Y mid-jump is not a
   landing, and counting it would stamp the settle window and success cooldown for a hop that may
   still fall short.
2. **Abandon** — `--ascentDeadline <= 0`, or the horizontal distance from player centre to ledge
   centre, squared, exceeds `6.25` (a staleness bound, not a geometry bound — see §5 — that catches a
   target gone stale while the module was standing down mid-hop), or the ledge is no longer
   `isSafeToStandAt` (it got mined or the world changed): clear `ascentTarget`, set the failure
   cooldown, release the hop keys and fall through to normal walking this tick. `standDown()` also
   calls `endAscent(ASCENT_RETRY_MS)` directly whenever a hop is armed, so a committed hop never
   survives a failsafe pause / GUI / stand-down and resumes against a stale world.
3. **Drive** — `turnTowardWalk` at the ledge heading, then once `WalkMath.facingHeading(...)` passes:
   `forwardKey` held; `jumpKey` held only while the feet are still **below** the ledge's Y (not
   simply "while on ground") **and** `mc.player.isOnGround()`; `sneakKey` released for the duration.
   Left/right/back stay released. Jump is gated on feet-below-ledge because once the feet reach the
   ledge's own level the climb is done and only the walk to centre remains — a jump there is both
   useless (the hitbox lets the player stand ~0.8 from a block centre, outside the 0.6 arrival ring)
   and harmful: a vanilla jump apex floors to feet+1, which would raise `cycleTopY` by one for the
   rest of the cycle and permanently widen the max-descent-depth band.

**Why not reuse `moveToward`.** Its obstacle branch releases `forwardKey` and strafes sideways as
soon as `horizontalCollision` is true — which is exactly the moment the body touches the ledge. The
bot would slide along the face instead of climbing it. Its jump is also conditioned on
`!frontState.isAir()` at *feet* level, which is true for a ledge but the accompanying strafe defeats
it. A ~20-line dedicated driver is simpler than making `moveToward` conditional, and keeps the walk
path untouched.

`ascentDeadline` starts at **40 ticks** (2 s) — generous for a one-block hop over ≤1.5 blocks of
ground, tight enough that a wedge is abandoned quickly.

### 4.5 Arming, and the interaction with `descendNow()`

`maybeArmAscent()` is called from the Sweep branch of `tickMining()`, next to the existing
straggler-abandonment check:

```
if not (Sweep && !useArea && allowJump && ascendChance > 0)   -> return
if ascentTarget != null                                        -> return   // already climbing
if nowMs() < ascentCooldownUntil                               -> return
if !descendNow()                                               -> return   // not at the fork
ledge, upperMass = findAscentLedge()
if AscentPolicy.shouldAscend(...) -> arm:  ascentTarget = ledge
                                           ascentDeadline = ASCENT_DEADLINE_TICKS
                                           descendNowValid = false          // re-memo this tick
                                           releaseCreepForward()
                                           setState(WALKING); tickWalking()
else                              -> ascentCooldownUntil = nowMs() + ASCENT_RETRY_MS
```

`computeDescendNow()` gains two guards, placed **after** the depth-cap check so the cap keeps
absolute priority:

```java
if (ascentTarget != null) return false;         // committed to going up, stop eating the floor
if (nowMs() < ascentSettleUntil) return false;   // just landed — give the new layer a beat first
```

The second guard exists because "worth climbing to" and "layer spent" are not the same population:
`ascentUpperMass` counts raw scan entries (no accessibility, no LOS), while `computeDescendNow`'s own
upper count is reachability-gated. A ledge can pass the first test and still leave `descendNow()`
`true` the instant the hop lands, with the column under the ledge — starting with the block just
climbed onto — supplying the floor mass. Without the settle window the bot digs straight back down
through the block it just stepped on: visible up-down repetition at one spot, the worst kind of tell.
`ascentSettleUntil` is stamped only on a completed hop (§4.4), so this guard is inert in every
configuration where the ascent cannot arm.

The apparent circularity (`maybeArmAscent` reads `descendNow()`, which reads `ascentTarget`) is
resolved by ordering: `ascentTarget` is still `null` when `descendNow()` is consulted, and the
explicit `descendNowValid = false` immediately after arming discards the now-stale `true` memo so
every later reader in the same tick sees `false`.

A rejected roll sets a **short** cooldown (`ASCENT_RETRY_MS`), so `descendNow()` stays `true` and the
bot descends as it does today — which is the intended half of "sometimes".

### 4.6 Constants and the setting

Following the existing convention (`DESCEND_UPPER_THIN_MAX` and friends are constants, not
settings), only the probability is user-facing.

| Name | Value | Rationale |
| --- | --- | --- |
| `ASCENT_MIN_UPPER_MASS` | 8 | enough blocks above the ledge that standing there pays for the hop |
| `ASCENT_DEADLINE_TICKS` | 40 | 2 s budget for a one-block hop |
| `ASCENT_COOLDOWN_MS` | 4000 | after a **successful** climb — stops back-to-back staircase hops |
| `ASCENT_RETRY_MS` | 1500 | after a rejected roll / missing ledge / abandoned hop — stops per-tick re-evaluation |
| `ASCENT_SETTLE_MS` | 1500 | after **landing** on a ledge — suppresses `descendNow()` (§4.5) so the freshly-climbed layer gets worked before the floor unlocks again |

One new setting in `sgPathfinder`, placed directly after `max-descent-depth`:

```java
ascend-chance   IntSetting, default 35, 0..100, slider 0..100
  visible: mineMode == Sweep && !useArea && usePathfinder && autoWalk && allowJump
  description: "Chance, in percent, that a finished layer is left by climbing ONE layer UP onto an
  adjacent ledge instead of digging down — when a standable ledge is right next to you and there is
  still mass above it. This is the chance PER ROLL, and the roll repeats about every 1.5s for as
  long as the layer stays finished — so the realised rate over a several-second episode is much
  higher than the number (at 35 it is ~58% after 3s, ~82% after 6s). It is not a per-layer
  probability. 0 disables (always dig down, the old behaviour). Never climbs above the height the
  current mine cycle started at. Sweep mode, no fixed area."
```

The re-roll cadence is `ASCENT_RETRY_MS` (1500 ms): a rejected roll's short cooldown is exactly what
makes the fork re-evaluate again a beat later, which is why the per-roll percentage compounds over a
sustained "layer done" episode instead of being spent once.

The visibility predicate mirrors `allow-jump`'s own (`usePathfinder && autoWalk`) so the knob never
appears in a configuration where jumping is off.

### 4.7 Diagnostics

`diagTick` (`SuperMiner.java:1855`) gains one token after `depth %s`:

```
asc <n>/<state>
```

where `n` is the number of successful ascents in the window and `state` is `on` when a climb is
currently armed, `cd` while cooling down, `-` otherwise. Zero cost when `diagnostics` is off, like
every other counter there.

## 5. Failure modes and how they are handled

| Failure | Handling |
| --- | --- |
| Ledge mined away mid-hop | `isSafeToStandAt` re-checked every tick → abandon + cooldown |
| Body wedges against the ledge and never rises | 40-tick deadline → abandon + cooldown |
| Bot climbs a staircase layer after layer | `ASCENT_COOLDOWN_MS` between successes, plus the `cycleTopY` ceiling |
| Reset teleports the player mid-hop, or the module stands down mid-hop | Cleared by the horizontal-distance bound in `tickAscentHop` (`horizSq > 6.25` — player-centre to ledge-centre, squared; this is a staleness bound, not a geometry bound, since a legitimate arm can already measure ~4.5 on a diagonal ledge), and by `standDown()` calling `endAscent(ASCENT_RETRY_MS)` so a hop never survives a failsafe pause / GUI / stand-down and resumes against a stale world. **Not** by `isSafeToStandAt`: it tests an absolute position and never looks at the player, so a teleport cannot invalidate a ledge that is still standable. This case is live in practice — `failsafe-teleport` ships OFF precisely so the mine's own reset teleport does not trip the failsafe |
| No ledge anywhere (open floor) | `findAscentLedge` returns `null` → short cooldown, descend as today |
| Player disabled `allow-jump` mid-session | `maybeArmAscent` returns early; an in-flight hop still finishes via its deadline (bounded, ≤2 s) |

## 6. Testing

`src/test/java/ru/smole/addon/feature/superminer/AscentPolicyTest.java` (JUnit 5), covering the
decision table:

- `chancePct == 0` → never ascends, whatever else is true
- `layerDone == false` → never ascends (the fork is unreachable)
- no ledge → false
- `upperMass < minUpperMass` → false
- `ledgeY > cycleTopY` → false (ceiling)
- `cycleTopY == Integer.MIN_VALUE` → false (fail closed, unanchored)
- cooldown not ready → false
- roll boundary at `chancePct = 35`: `rollPct = 34` → true, `rollPct = 35` → false
- all conditions met → true

Geometry (`findAscentLedge`) and the movement driver need a world and are verified in-game, matching
how `directCorridorClear` and the creep driver are handled.

## 7. Verification (in-game)

Free-Sweep, `use-pathfinder` on, `allow-jump` on, `ascend-chance = 35`, `diagnostics` on.

Expect: when a layer finishes, the bot sometimes steps up onto a neighbouring ledge and resumes
mining from there, and sometimes digs down as before — no fixed alternation. `asc n/-` increments
occasionally; `depth d/5` stays within the cap; BPS on dense faces is unchanged from the current
build (the fork cannot fire while a wall is being eaten). No hopping in place, no sliding along a
face, no staircase runs of back-to-back climbs.

Set `ascend-chance = 0` to confirm behaviour is identical to the current build.
