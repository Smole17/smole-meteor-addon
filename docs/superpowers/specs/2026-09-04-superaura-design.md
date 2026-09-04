# SuperAura — a Super Miner for living targets — 2026-09-04

## What we are building

A new module, `super-aura`, that grinds mobs inside a bounded area the way
`SuperMiner` mines blocks inside one: a state machine that walks to work with the
pathfinder, a head that is driven rather than snapped, an attack that is gated on
the rotation the server will actually see, and the same failsafe / notification /
session / diagnostics stack around it.

The addon already has three auras — `OneAura` (133 lines), `RightAura` (409),
`MeleeGiftAura` (255). All three are the same shape: pick a target with
`TargetUtils.get`, call `mc.gameMode.attack`, optionally `Rotations.rotate`. None
of them walks, none of them holds an area, and none of them cares whether the
head has arrived before the hit goes out. SuperAura is not a fourth one of those;
it is the miner's architecture with the block replaced by a moving hitbox.

**What changes because the target is alive.** `SuperMiner` aims at a `BlockPos`:
a fixed point, a path computed once stays valid, and `BreakGrantWatch` can watch a
block turn to air. An entity moves every tick. Three things follow, and they are
the whole difference:

1. The aim point is a point **on a moving AABB**, not a block centre — and it must
   be sticky to the body, or the head re-aims every tick and reads as a machine.
2. A path to a moving target cannot be recomputed on every change of the target,
   or A* never finishes a search. `PathReuse.targetChanged` returns `true` for any
   difference at all, which for a walking mob is every tick — it is the right rule
   for blocks and the wrong one here.
3. The hit is gated on an aim cone, because nothing else proves the head arrived.
   For a block, `mc.hitResult` is that proof; for an entity the existing auras
   simply do not check.

## Constraints

- **One driver of head and body at a time.** `ServerAim` is a static, unowned
  singleton (`publish`/`release`, no writer identity). Two modules publishing into
  it silently overwrite each other. SuperAura and SuperMiner are mutually
  exclusive, enforced at the module level, with an owner token in `ServerAim` as
  the backstop.
- **SuperMiner is not to be refactored.** `MinerStateMachine` is 2200 lines and
  `MinerSettings` 553, both tuned across sessions against logs. The only edits to
  existing code are the three named in *Changes to existing code* below. Nothing
  in `superminer/runtime` changes shape.
- **The hit ships after the rotation.** `SuperMiner:494` drains its queued break
  in `SendMovementPacketsEvent.Post` because `head.applyFrame()` publishes the aim
  on `Render3DEvent` (`SuperMiner:726`); a break sent on `TickEvent.Pre` is judged
  by the server against the previous tick's angle. That is the
  `named-break-ordering` bug, and the attack inherits its fix rather than
  rediscovering it.
- **Pure policy classes carry no Minecraft types**, matching every `*Policy` in
  `feature/superminer/`. They are the tested surface.
- **The KillAura setting panel is lifted, not reinvented.** `RightAura` already
  carries most of it; names and semantics match so the two modules read the same.

## Architecture

```
 SuperAura (module)
   │
   ├─ TickEvent.Pre
   │    failsafe / session / low-HP gate ──► standDown, return
   │    EntityScanner.tick()           candidates, filtered, every N ticks
   │    AuraTargetSelector.tick()      sticky pick, exclusions, leash
   │    AuraStateMachine.tick()        IDLE / HUNTING / FIGHTING / RETURNING
   │      ├─ AuraHead.track(target)    aim point → ease-hop or slew → GCD
   │      └─ AuraPathPilot / AuraWalker
   │
   ├─ Render3DEvent
   │    AuraHead.applyFrame()          ──► ServerAim.publish(owner, yaw, pitch)
   │
   └─ SendMovementPacketsEvent.Post
        AttackDriver.drain()           the hit, after this tick's rotation is on the wire

 Reused as-is:  pathfinder/*  ·  superminer/failsafe/*  ·  superminer/notify/*
                RotationController · EaseRotation · RotationSlew · RotationJitter
                GcdQuantizer · AimFrame · BreakAimConePolicy
                TravelGaitPolicy · WalkSteerPolicy · WalkDropPolicy
                compat/EntityAgeTest
```

`feature/superaura/` holds the pure policies; `feature/superaura/runtime/` holds
everything that touches Minecraft. Same split as the miner, same reason: the
policies are unit-tested without a client.

## States

| State | Meaning | Exit |
|---|---|---|
| `IDLE` | no target | a candidate appears → HUNTING or FIGHTING |
| `HUNTING` | target chosen, out of attack range | in range and visible → FIGHTING; target lost → IDLE |
| `FIGHTING` | in range, hitting | out of range → HUNTING; dead/excluded → IDLE |
| `RETURNING` | body is outside the hunt area | back inside → IDLE |

`RETURNING` outranks everything: a bot fighting its way further out of the area is
how a leash-less aura ends up across the map.

## Target selection

**Sticky, one target at a time.** The selection is held while the target is alive,
inside the area, within the leash radius, and not excluded. Only a broken
condition triggers re-selection.

KillAura's `max-targets` is deliberately **not** carried over. Stickiness is the
opposite rule — hold one target until it dies — and a slider that contradicts the
selector would either do nothing or quietly break it. Every other setting on the
KillAura panel comes across; this one is replaced, and its absence is the design,
not an omission.

**Filters**, lifted from `KillAura`/`RightAura`: the `entities` type set,
`SortPriority`, `range`, `walls-range`, `ignore-named`, `ignore-passive`,
`ignore-tamed`, and the passive/hostile age filters through the existing
`compat/EntityAgeTest`.

**Range test is against the hitbox, not the entity position** — the
`Mth.clamp(playerXYZ, hitbox.min, hitbox.max)` form already used at
`OneAura:122-127`. A tall mob's feet position understates how reachable it is.

**Exclusions** (`TargetExclusionPolicy`, the analogue of `MinerExclusions`): a
target is banned for `EXCLUDE_MS = 30_000` after either 3 consecutive pathfinding
failures (matching `PathPilot.MAX_PATH_FAILURES`) or 8 seconds in FIGHTING with no
drop in its health. Without this the bot latches onto a mob behind a wall or in
water forever — the miner closed exactly this hole with `excludeStuck`.

**Leash** (`LeashPolicy`): a target that has pulled the body more than
`LEASH_MARGIN = 8` blocks past the area boundary is dropped, and the state goes to
`RETURNING`.

These four numbers are starting values, not conclusions — they are the first
things the log-driven tuning pass will move, which is why each lives in a tested
policy rather than inline.

## The aim

**The aim point.** Stored as normalised hitbox coordinates `(u, v, w) ∈ [0,1]³`
and resolved against the target's current AABB every tick, so the point rides the
body as it moves — a human aims at a place on a mob, not at whatever its centroid
happens to be this tick. Default biased to the upper third (`v ≈ 0.6–0.8`): the
torso and head, not the feet. Re-picked on target change and, at random, every
0.8–2.0 s, from a slow noise source in the shape of `DriftField`.

If the chosen point falls outside attack range while the hitbox is still in range,
the point is pulled to the nearest reachable position on the AABB — the same idea
as `BlockReachPolicy.nearestDistSq`, over a box instead of a block.

`AimPointPolicy` is pure: it takes six AABB bounds, the eye position, the reach,
and `(u, v, w)`, and returns a point. No Minecraft types.

**Tracking.** Two branches:

- *Target change, or an angular jump past a threshold* → `EaseRotation.buildHop`:
  the same Bézier arc the miner uses between blocks, duration scaled by distance
  through `scaleDurationByDistance` and bounded by `capDuration`.
- *Following* → `RotationSlew.advance` under a speed and acceleration ceiling,
  plus `RotationJitter` on the tremor. This yields a human lag behind a moving
  mob rather than a rigid lock to the hitbox.

Both outputs pass through `GcdQuantizer.quantise` against the mouse sensitivity.
Angles that do not land on a real mouse's grid are visible in the packet stream,
and the miner already pays this cost.

**Publication.** `AuraHead.applyFrame()` on `Render3DEvent` publishes to
`ServerAim` in Silent mode, or writes the player in Client mode — the same two
modes and the same seam as `HeadDriver`.

## The attack

**Cone gate.** `BreakAimConePolicy.offAxisDeg(view, toAimPoint)` against a
configured cone; outside it, no hit this tick. This is the one gate none of the
three existing auras has, and it is what makes the rotation mean anything: without
it the module would send hits while the head is still travelling, which is both
the detectable pattern and a wasted swing.

**Pace**, three modes, using the gate already proven at `RightAura:354-368` so the
behaviour matches the rest of the addon:

- `FullCooldown` (default) — `mc.player.getAttackStrengthScale(0.5f) >= 1`.
- `CustomDelay` — `hit-delay` ticks on an own timer, with `tps-sync` dividing by
  `TickRate.INSTANCE.getTickRate() / 20`.
- `NoDelay` — every tick. Stated plainly in the setting description: the server
  runs its own ticker off the arriving packets and scales damage by that one (see
  the `NoAttackDelay` javadoc), so this mode buys throughput on one-shot mobs and
  not DPS on anything else.

On top of the pace, **0–3 ticks of jitter** (`AttackPacePolicy`). A constant
13/13/13 interval is the cheapest pattern in the world to detect and the spread
costs nothing.

**All gates that must agree** before a hit is queued: target alive, hitbox in
attack range, aim inside the cone, no screen open, failsafe not holding control,
no weapon swap in flight.

**Crits** (`CritWindowPolicy`). `crit-mode`: `Off` / `OnlyWhenStill` / `Always`,
default `OnlyWhenStill`. Permitted only in FIGHTING with the body stationary and
`onGround`; jump, then hold the hit until `fallDistance > 0 && !onGround`. While
the path executor is driving, crits are off — `PathExecutor` presses jump too, and
two writers on one key produce a bot that pogos instead of walking.

**Weapon swap** (`WeaponChoicePolicy`, the analogue of `ToolSwapPolicy`): score
each hotbar stack against *this* target with Meteor's own
`DamageUtils.getAttackDamage(attacker, target, weapon)` — it already folds in
Sharpness / Smite / Bane of Arthropods against the target's entity-type tags, the
1.9 charge and the target's armour, and a second hand-rolled copy of that would be
a worse model that drifts out of step with the game. The policy owns only the
selection rule: highest damage wins, a tie keeps the slot already held. Then
`auto-switch`, `swap-back` and `switch-delay` from KillAura. The swap consumes its
tick; no hit goes out in it.

## Movement

Three branches by increasing cost:

1. **Target in attack range** — do not walk at all. Stand and hit.
2. **Close (≲8 blocks) with a clear corridor** — `AuraWalker.moveToward(vec)`,
   direct steering, no A*. This is the common case for a mob grind, it is free,
   and it re-evaluates every tick at no cost.
3. **Far or blocked** — A* through `PathfindingService` off-thread, exactly as
   `PathPilot.calculatePath` does it, targeting the entity's `blockPosition()`.

**Repath throttling is the load-bearing part** (`RepathPolicy`). Recompute only
when the target has moved further than `REPATH_DIST = 3` blocks from the position
the current search was issued for, **or** the path has ended or broken, **or**
more than `REPATH_MIN_TICKS = 20` have passed since the last search was issued.
`PathReuse.targetChanged` must not be used here:
it returns `true` on any difference, which for a walking mob is every tick, and
its own javadoc explains that re-issuing every tick means a search longer than one
tick can never complete.

`PathExecutor.isStuck()` feeds the per-target failure counter that leads to
exclusion, rather than an unbounded retry.

**Gait** reuses `TravelGaitPolicy`, `WalkSteerPolicy` and `WalkDropPolicy`
untouched — all three are dependency-free, not one `import` between them.

`AuraWalker` is new rather than reused: `Walker` (182 lines) is constructed from
`MinerSettings`, `HeadDriver` and `MinerDiagnostics`, and steering toward a moving
`Vec3` is not the same problem as walking to a block centre.

## The hunt area

`HuntArea`: `pos1`/`pos2` corners behind a `use-area` toggle, the shape of
`MiningArea`. Two differences: `contains` takes a `Vec3` as well as a `BlockPos`
(a mob stands between blocks), and there is no `findMiningPosition` equivalent —
the stand spot is wherever the target can be reached from, which the walk branches
already produce. `return-to-area` walks to `findReturnTarget` as the miner does.
Targets outside the area are never selected.

## Failsafe, notifications, diagnostics

**Reused whole.** `superminer/failsafe/*` — `SuperMinerFailsafe` imports exactly
one thing from the miner's runtime, `ServerAim`, and takes its `Config` as a
record from the caller. `superminer/notify/*` — `NotifySettings` is constructed
from a `SettingGroup`, not from `MinerSettings`, and `AlertDispatcher`,
`AlertNotifier`, `ChatWatch`, `HealthWatch`, `SessionStats`, `NotifyEvent` all
take their arguments.

The name `SuperMinerFailsafe` reads wrong from an aura. Renaming it is a
mechanical change across a working module and belongs in its own commit, not this
one.

**Notifications get thin per-module glue, not a shared class.** `MinerNotifications`
reports breaks, blocked-since-break censuses and mining sessions; making it shared
through an interface would be pretending a kill and a break are the same event.
`AuraNotifications` (~150 lines) is written against the same neutral `notify/*`
primitives. What duplicates is glue; the machinery is shared — including the
`AlertNotifier` construction, which moves to `NotifierFactory` rather than being
copied (see *Changes to existing code*, item 4).

**Low HP** is the only survival behaviour in this version, and it is a gate in the
aura, not a new failsafe probe. `FailsafeType` is deliberately left alone: adding
a `LOW_HEALTH` constant would put a trip type into `SuperMiner`'s reaction map
that the miner never fires. Instead `AuraStateMachine` polls the existing
`HealthWatch` (which already carries the armed/disarmed hysteresis) and, on
`LOW_HEALTH`, applies a `FailsafeReaction` — `Pause`, `Disable` or `AlertOnly` —
through its own `FailsafeCommandRunner` instance, which is constructed from
suppliers and needs nothing from the miner. Same reaction vocabulary, same command
runner, no edit to shared code. No auto-eat, no loot pickup.

**Diagnostics.** `AuraDiagnostics` in the shape of `MinerDiagnostics`: kills per
minute, mean time-to-kill, share of ticks with the aim outside the cone, walk
branch histogram, target exclusions, idle time. Periodic dump to the log — that
log is how this gets tuned afterwards.

## Changes to existing code

Four. The first three were the design; the fourth came out of writing the plan and
is recorded here rather than smuggled in.

1. **`ServerAim` gains an owner.** `claim(Object owner)`, `publish(owner, yaw,
   pitch)`, `release(owner)`; a publish from a non-owner is ignored, as a
   non-finite pair already is. The class stays free of Minecraft and stays
   unit-tested. Callers in `SuperMiner`/`HeadDriver` pass their module instance.
2. **Module-level mutual exclusion.** `SuperAura.onActivate()` finds an enabled
   `SuperMiner` through `Modules.get()`, warns, and toggles itself off; the miner
   does the same against the aura. The owner token is the packet-level backstop;
   this is the user-visible rule.
3. **`SessionLimiter` takes a `Limits` interface** of two getters
   (`sessionLimitHours`, `sessionEndCommands`) instead of `MinerSettings` — the
   only two fields it reads, at `SessionLimiter:55` and `:58`. `MinerSettings` and
   `AuraSettings` both implement it. 69 lines, already neutral in substance.
4. **`NotifierFactory` is extracted from `MinerNotifications`.** `MinerNotifications:214-250`
   is forty lines of `AlertNotifier` construction — dispatcher, off-thread transport,
   footer, timestamp, attachment id — with nothing miner-specific in it but the chat
   ring it reads. Copying that into `AuraNotifications` would put the same plumbing
   in two files, which is precisely what this design's own reasoning says to avoid;
   what kept notifications per-module was the EVENTS (a kill is not a break), never
   the transport. So the transport moves to `superminer/notify/NotifierFactory` and
   both modules call it. Purely additive: `MinerNotifications` keeps every method and
   every event it has.

## Testing

Pure policies, each with unit tests, written test-first:

| Policy | What the tests pin |
|---|---|
| `AimPointPolicy` | point rides the AABB as it moves; clamp to reach; degenerate boxes |
| `RepathPolicy` | no recompute inside the distance band; recompute past it, on break, on timeout |
| `AttackPacePolicy` | the three modes; jitter bounded and never negative; tps-sync scaling |
| `CritWindowPolicy` | jump/hit ordering; suppressed while pathing; suppressed off-ground |
| `TargetStickinessPolicy` | held while conditions hold; released on each broken condition |
| `TargetExclusionPolicy` | ban after N failures / K seconds of no damage; expiry |
| `LeashPolicy` | drop past the margin, keep inside it |
| `WeaponChoicePolicy` | highest damage wins; ties hold the current slot; empty hotbar; NaN |

Runtime classes are covered through their policies plus the existing patterns —
`MixinTargetNamesTest` style checks where a name is load-bearing.

Live verification is by log, as with the miner: enable diagnostics, run a grind
session, read kills/min and the cone-miss share out of the log rather than
guessing from feel.

## Risks

- **Two writers on the jump key.** Crits and `PathExecutor` both press it. Handled
  by `crit-mode` defaulting to `OnlyWhenStill`, but this is the first thing to
  check if the body starts hopping.
- **Repath cost under a crowd.** Many moving candidates plus a short
  `REPATH_MIN_TICKS` could keep `PathfindingService` permanently busy. The
  throttle is a tested policy for exactly this reason; the diagnostics count
  searches per minute so the failure is visible rather than felt.
- **Sticky targeting versus a fleeing mob.** A target that outruns the bot will
  hold the selection until the leash or the exclusion timer fires. Both are
  configured in seconds, and both are policies with tests, but the first tuning
  pass will be on those two numbers.
- **`getAttackStrengthScale` is client-side.** `FullCooldown` matches the client's
  view of the cooldown, and the server's own ticker is what scales damage. The
  miner's log-driven tuning applies here too: measured kills/min decides, not the
  setting's name.
