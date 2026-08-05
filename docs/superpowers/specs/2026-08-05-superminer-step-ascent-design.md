# SuperMiner: carve a step and take it

**Date:** 2026-08-05
**Status:** design approved, implementation pending
**Field report:** «Он спокойно может начать копать вниз чтобы спуститься на слои ниже, а
подняться по блокам не способен. Пусть пробует вскапывать дорожки наверх и взбираться на
них… упор на качество и максимальную хьюманизацию»

## The complaint, stated precisely

The miner's vertical control is one-way. Descent is a first-class mechanism with a trigger
(`DescentGovernor#descendNow`), a priority slot in the aim chain, two brakes and a
commitment. Ascent is nothing: the module has exactly one climbing move — a jump onto an
existing one-block step — and in a mine that step never exists.

The user's framing bounds the feature: ascent must happen **in the course of mining**, not
as something the miner goes off to do. That is the constraint both predecessors violated.

## Diagnosis

### The geometry

To gain a layer in horizontal direction `d` from feet cell `F`, with `A = F.offset(d)`:

| cell | required state | who touches it today |
|---|---|---|
| `A` (feetY) | **stays solid** — this *is* the step | `SweepPassPolicy#PREFERRED_WEIGHT` and `FrontDrillPolicy` both target it first |
| `A.up(1)` | cleared | already preferred (`isBodyLevel`) |
| `A.up(2)` | cleared | in the scan band, aimable only since ceiling-reach |
| `F.up(2)` | cleared — take-off headroom | own column overhead, aimable only since ceiling-reach |

This is exactly baritone's `MovementAscend`, which mines `src.up(2)`, `dest` and `dest.up(1)`
for the same three reasons. **Ascent is three ordinary breaks plus one jump.** No new
movement primitive is needed.

### Why it never happens by itself

Four independent reasons, and only the first is a real absence:

1. **The jump is unavailable where mining happens.** `ClimbProbe` → `ClimbPolicy#climbHop`
   → `HopArc` is wired into `Walker#moveToward` and `PathExecutor`, both of which run in
   `WALKING`. In `MINING` the body is driven by `MinerStateMachine#tickCreepIntoWall`, which
   presses `forwardKey` and nothing else. There is no jump in the mining tick at all.
2. **The refusal is correct, not broken.** In solid mass `A.up(1)`/`A.up(2)` are stone, so
   `landingClear` is false; in a 2-high corridor `F.up(2)` is stone, so `headroomClear` is
   false. `climbHop` refuses, and it is right to.
3. **The current target preference eats the step.** `PREFERRED_WEIGHT` and `FrontDrillPolicy`
   both prefer `{feetY, feetY+1}`, so the face advances as a 1x2 corridor at constant Y and
   what is left overhead is an *overhang*, not a step. Going up requires breaking the HIGH
   cells and sparing the LOW one — the exact inversion of the standing rule.
4. **Mass above is not a target.** `ClimbPolicy#chaseWorthwhile` (`MinerStateMachine:2028`)
   drops any cluster whose stand spot is more than `MAX_CLIMB` above the feet.

### What changed recently, and why this is now cheap

Two pieces landed in the last two days that this feature is built on and could not have been
built without:

- **Ceiling reach** (`CeilingReachPolicy`, spec 2026-08-04) removed the own-column overhead
  aim rejection and gave the up-look its `min-pitch` exemption. Before it, `F.up(2)` — the
  headroom cell — was unaimable by construction, so the carve was impossible however it was
  triggered.
- **`CreepProbePolicy`** widened the creep probe to `feet..feet+3`, so the body now closes on
  overhead mass instead of working it from the far edge of its reach. The position the creep
  now settles into — pressed against a face with mass at `+2/+3` — is exactly the position a
  step-up starts from.

## Design

### Principle: ascent is a target priority, not a state

**No new state in the machine.** Everything happens inside `MINING`. This is the single most
important property of the design, and it is a direct response to the
[layer-ascent tombstone](#relation-to-the-two-tombstones): that feature's `tickAscentHop`
seized the whole tick from the first line of `tickWalking`, so mining was suspended for the
entire committed arc *including the head-turn phase* — 32 of 80 ticks in the measured
session, throughput 12.0 BPS → 7.0.

Here, a committed carve costs nothing: the three cells being cleared are ordinary wanted
blocks, broken by the ordinary break gate, counted in the ordinary BPS. The only tick the
feature spends that mining would not have spent anyway is the jump, and the body is already
pressed forward when it happens.

### `AscentStepPolicy` — pure

New class in `feature/superminer/`, in the established shape of `FloorScopePolicy` /
`ClimbPolicy` / `CeilingReachPolicy`: no Minecraft types, heavy javadoc, its own unit test.

```java
/** What stands in a cell the carve needs cleared. */
public enum Cell { CLEAR, WANTED, BLOCKED }

/** Whether a step can be carved here at all. */
public static boolean carvable(boolean stepSolid, Cell landingLow, Cell landingHigh, Cell headroom);

/** How many of the three cells still need breaking — feeds the `asc` diag token. */
public static int remaining(Cell landingLow, Cell landingHigh, Cell headroom);

/** The trigger arithmetic, the exact mirror of {@code LayerDescentPolicy#descendNow}. */
public static boolean ascendNow(int lowerReachableCount, int lowerThinMax, boolean carvable);
```

All four questions live in one class for the same reason `ClimbPolicy` holds `mountable`,
`measureRise`, `climbHop` and `chaseWorthwhile`: they are one subject, and splitting them
would be decomposition for its own sake. The `dwelling` / `descendNow` gates are deliberately
*not* arguments — they sit in the governor, exactly as `capped()` and `dwelling()` sit in
`DescentGovernor#descendNow` above the call to `LayerDescentPolicy`.

`carvable` is `stepSolid && no cell is BLOCKED`. `CLEAR` cells cost nothing (a natural step
is the cheapest ascent there is); `WANTED` cells are work; one `BLOCKED` cell — bedrock, a
WorldGuard-held rim block, anything outside the mine list that stops the body — makes the
column unusable and the tick has lost nothing.

Deliberately **not** in this class: whether to jump. That question already has an owner.

### `AscentGovernor` — runtime

New class in `feature/superminer/runtime/`, roughly 120 lines. It holds the trigger and the
commitment; `DescentGovernor` is asked as a collaborator and is **not renamed** — the carve
state has no business living in a class whose subject is the floor.

**The trigger:**

```
ascendNow = mineMode == Sweep
         && !dwelling()            // the same pace brake, the same knob
         && !descendNow()          // descent outranks; no conflict by construction
         && creepRunning()         // no run-up, no climb — see below
         && workHereReachable() <= ASCEND_WORK_HERE_MAX
         && carvable(frozen column)
```

> **Amended 2026-08-05, after the final whole-branch review.** This section originally
> specified `lowerReachable()` — `DescentGovernor#computeUpperReachable` with the Y
> comparison inverted, counting everything at or below the feet — on the grounds that it
> was the exact mirror. **It is not a valid mirror, and as written the trigger could never
> arm.** Everything at or above the feet is work the selectors will take; below the feet is
> dominated by the ground the miner is standing on, which is not unfinished work. The floor
> surface ring at `feet - 1` is in the scan band, passes `BlockScanner#isBlockAccessible`
> unconditionally (`heightDiff <= 2` is true of every below-feet block) and is plainly
> visible from the eye — past sessions read `shape dy 8/2/1/0`, three quarters of the
> harvest below the feet. So the count saturated over the threshold on the first few
> iterations of its own loop, every tick, forever. That is the dead-trigger outcome both
> removed predecessors died of, caught in review rather than in game.

`workHereReachable()` counts reachable, still-mineable, in-list blocks in the **body slot**
— `feet` and `feet + 1` — and nothing else. The question it asks is "is the face at my own
working level worked out", which is what actually justifies climbing. In a dense wall the
slot is full and no ascent arms, which is correct: mine the wall. When the slot has been
eaten through while mass remains at `+2`/`+3` — the `shape dy 0/0/0/N` shape that
`CreepProbePolicy` was written for — it arms. That is the right moment.

Everything else about the count is unchanged and still a deliberate copy of
`computeUpperReachable`: the range gate, `evalAt`, the air/hardness/breakDelta drops, the
accessibility and eye-reach tests, and the saturation at `threshold + 1`, so neither count
can cost more than a handful of reach checks.

`creepRunning()` is `creep-into-wall` on and `pause-mining-while-moving` off. The
take-off-correctness argument below rests on the creep having pressed the body into the
face; with the creep disabled, `driveHopKeys`' air control alone cannot close the gap and
the hop fails deterministically, so the carve is refused rather than attempted.

`ASCEND_WORK_HERE_MAX = DESCEND_UPPER_THIN_MAX = 3`. Written as a reference to the descent
constant, not as a literal, so the two cannot drift — which means `DESCEND_UPPER_THIN_MAX`
goes from `private` to package-visible, exactly as `DESCEND_FLOOR_SOLID_MIN` already did for
`BlockScanner` and for the same reason. Both still mean "thinned to a scatter"; what each
side measures differs, and the constant's javadoc says so.
`computeUpperReachable` itself stays private: the ascent count is a separate memo on separate
state, and `AscentGovernor` takes the same `cfg` / `scanner` collaborators to compute it.

**What the mirror buys for free.** When `capped()` holds — the body is below the allowed
band while mass remains above the cap — `descendNow()` is false, so ascent is *open*. That
closes the hole the ladder-ascent tombstone left explicitly open: "its own starvation valve
can drop the miner under the band, mass then exists above the cap again, and the floor stays
locked at a worked-out bottom **with no ascent to climb back**".

**Asking `descendNow()` from here is safe and must stay inside `MINING`.** It is a memoized
getter with a side effect — it arms `DESCEND_COMMIT_TICKS` only while `mining` is true — and
`ascendNow()` is only ever evaluated from the mining tick, which is that context exactly.

**The commitment.** Once armed, the governor freezes:

- the **column** — `A`'s packed X/Z, taken from `Direction.fromHorizontalDegrees(player.getYaw())`
  at commit time. Frozen for the same reason `sweepEndpointId` and `frontDrillId` are: the
  head roams the sweep sector, so a live-yaw column would jitter between neighbours and no
  carve would ever finish.
- the **deadline** — `CARVE_COMMIT_TICKS = 60`, the mirror of `DESCEND_COMMIT_TICKS = 30`,
  doubled because a carve is three breaks and a descent is one.

On expiry: drop the protection, remember the column, and refuse to re-commit to *that*
column for `CARVE_COOLDOWN_TICKS = 100`. One `long` and one `int` of state; other columns
stay available immediately.

Dropped on `reset()` and `onRelocated()` — a teleport invalidates the frozen column
completely. (The spec originally also named `shutdown()`; it was never needed, since
`SuperMiner#onActivate` resets, and no such method exists.)

One case the governor cannot see for itself: the carve is complete and correct and the
**body** is what failed to make the climb — `ClimbPolicy#MAX_HOP_ATTEMPTS` reached. Left
alone, the carve would hold for its whole deadline with the body-pin watchdog suspended, in
the one situation that guarantees a wedge. So `tickStepHop` calls `hopWrittenOff()`, which
charges the abandon and the cooldown, when `!ClimbPolicy.hopAllowed(...)`.

### The `STEP CARVE` slot in `tickSweepMining`

A new branch beside the own-column dig (`MinerStateMachine:1044`), same shape, one rung
below it:

```
OWN-COLUMN DIG   (descendNow)      ← down
STEP CARVE       (ascendNow)       ← up      [new]
PINNED PASSAGE
FRONT-DRILL
dense pass / reAim
```

While a carve is committed the aim is drawn from the three carve cells — nearest first,
which is the order that also reads as human (clear what is in your face, then the ceiling).
If none of them is in the candidate pool this tick, the branch yields to the ones below it
rather than parking the head; a carve is a preference, never a pool restriction.

### `BreakBlocker.STEP` and `stepRefuses`

The protected step needs a gate entry, not only a selector rule. The attack key is held
**continuously** and vanilla breaks whatever the crosshair crosses, so a pass between two
legal endpoints would take the step out from under the climb in passing. That is precisely
the failure `BreakBlocker.FLOOR` was added for, and the same fix applies:

```java
STEP("step"),   // the crosshair rests on the step block a committed carve is sparing
```

`MinerStateMachine#driveBreakGate` gains `releaseForStep`, computed like `releaseForFloor`
and folded into the same three places:

- the `attackKey` write,
- `recordBreakGate` (so the census can name it),
- **`deadAim.tick(...)`** — holding an aim on a block we refuse to break breaks nothing now
  and nothing later, so the turn away from it is free. Omitting it here would manufacture
  dead-aim runs, which is the defect `DeadAimPolicy` exists to measure.

`stepRefuses(cross)` is the mirror of `floorRefuses(cross)`: true when `cross` is the frozen
column's cell at feet level and either a carve is committed **or the hop arc is still in
flight**.

That second clause is not belt-and-braces. The dwell clears the carve about tick 3 of a
12-tick arc — `LayerDwellPolicy#BURST_GAP_TICKS` and `ClimbPolicy#HOP_TICKS` are both 12,
and `track` restarts on any change of feet Y, which the hop itself causes. Without it the
step loses its protection for most of the flight it exists for, `floorRefuses` does not
cover the gap (`FloorScopePolicy.mineable(false, ownColumn=false, depth=1)` is true), and a
sweep pass grazing the step breaks it out from under the landing. The arc carries the
protection for the rest of the flight because `stepHop.flying()` and `stepHopStep` already
hold exactly the right values for exactly that window.

### The hop, in `tickCreepIntoWall`

```java
ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.world, feet, travelDir);
if (ClimbPolicy.climbHop(ahead.rise(), ahead.landingClear(), ahead.headroomClear(),
                         player.isOnGround(), stepHop.attempts())) { ... }
```

Nothing new is decided. The carve does not *authorise* the jump — it only changes the world
until the existing model says yes. `ClimbProbe` / `ClimbPolicy` / `HopArc` are used
unchanged, in the same order and with the same four inputs `Walker` uses, and the state
machine gets its own `HopArc` instance for the arc bookkeeping. The two-block-jump memory's
rule is honoured literally: *"before adding any new jump driver, check it against
`ClimbPolicy.mountable`'s four inputs"* — this adds no new driver, it adds a second caller
of the existing one.

The take-off condition is met naturally and correctly: the creep already presses the body
into the face, so the jump is taken **on contact, with real horizontal velocity**, never
from a standstill. That was the second of the two structural defects that killed the layer
ascent.

Mining is not suspended through the arc. The head is already up at the carve cells; the
break gate keeps its own rules.

## Brakes and hysteresis

- **Pace:** `layer-dwell-ticks` (default 60), the same knob descent uses. One layer, one
  climb, then work the layer.
- **No elevator, at no cost.** `LayerDwellPolicy#track` restarts the layer clock on *any*
  change of feet Y — upward included. So a completed climb shuts the floor for 60 ticks
  (`dwelling()` → `DescentDepthPolicy#floorAllowed` refuses) and shuts ascent for the same 60
  (`ascendNow` reads `!dwelling()`). The symmetry supplies the hysteresis; no new state.
- **No ceiling, deliberately.** The trigger requires a carvable step, and near the roof of a
  mine there is none, so it dries up on its own. `cycleTopY` rises with the body
  (`DescentDepthPolicy#trackTop` takes the maximum), which means the depth band travels up
  with the climb — correct, not a side effect: the deepest allowed layer is measured from
  where the miner has actually been highest.
- **Failed hop:** `ClimbPolicy#MAX_HOP_ATTEMPTS = 2` already bounds it, measured in feet Y by
  `HopArc`.

## Interactions that must be handled

**`bodyPin` must be suspended while a carve is committed.** `PIN_WINDOW_TICKS = 30`, and the
creep is deliberately pressed into a block that is deliberately not being broken — so the
pin fires by construction, `onBodyPinned` finds the step in `scanner.blockSet`, latches it as
`pinTargetId` and breaks the very block the climb needs. The suspension is safe only because
the carve carries its own deadline: after `CARVE_COMMIT_TICKS` the commitment is gone and the
pin resumes with nothing changed.

**`StepDownPolicy#mayAdvance` is unaffected** — the cell ahead is solid, so `groundAhead()`
returns true and the creep is never charged a ledge hold for pressing into the step.

**`ClimbPolicy#chaseWorthwhile` is untouched.** Walk targets above the feet stay refused;
that gate is the protection against the 0-BPS fixation on an unclimbable cluster, and this
feature does not need it relaxed. The miner climbs where it is already mining.

## Setting

One boolean, `climb-steps`, default ON, in the movement group.

This is against the standing rule that settings became constants (39 knobs → 0 on
2026-08-03, and passage-first / front-first are unconditional behaviour rather than options).
The exception is bought by verification, not by taste: the working method for this module is
a side-by-side of two jars, and this feature has two dead predecessors. A toggle costs one
line and pays for itself on the first in-game session.

## Diagnostics

New token, in the per-second line:

```
asc <word> up<climbs> x<abandons>
```

Eleven words, because a silent refusal is the failure this token exists to make impossible.
No two live paths may share one:

- `off` — no player or world yet; the only genuinely uninformative case
- `off:cfg` — `climb-steps` off, or the feet band does not govern this mode
- `off:state` — not MINING
- `off:dwell` — the pace brake or a descent decision holds
- `off:creep` — the forward creep is not running, so no hop could get a run-up
- `off:work` — the body slot still has work in it
- `off:drift` — the committed column is no longer dead ahead; dropped without charge
- `cool` — the column ahead is inside its abandon cooldown
- `arm` — the trigger held and the column is not carvable
- `c n/3` — committed, `n` cells still to clear
- `hop` — carve complete, arc in flight
- `up` — completed climbs, counted on `HopArc.Phase.LANDED`
- `x` — abandons: the deadline, a committed column going uncarvable, or a hop written off

`up` is counted where the landing is actually known — in `tickStepHop`, off the arc's own
`LANDED` phase — and not in the governor, whose `step` is null by then for the reasons above.

The state word matters more than the counters, and the reason is a lesson paid for once
already: round 1 of the layer ascent was diagnosed as a dead trigger only because *every*
rejection past the gate stamped an observable, so 45 consecutive windows of `asc 0/-` proved
by elimination that the roll was never reached. Every refusal after `ascendNow` must leave a
mark, or the next session cannot tell "did not fire" from "fired and lost".

Reading the token:

- `asc off` in every window → the trigger is dead. Check `lowerReachable` first; that is
  round 1's exact failure mode.
- `arm` with no `c` → columns are never carvable. Check whether `BLOCKED` is coming from the
  whitelist rather than from geometry.
- `c` climbing with `up 0` and `x` rising → the carve works and the hop does not. Read
  `ClimbProbe`'s three outputs at the moment of the deadline.
- `up` rising → the feature works.

## Tests

Following the policy-test convention (`CeilingReachPolicyTest`, `FloorScopePolicyTest`):

**`AscentStepPolicyTest`**
- all three cells `WANTED` on a solid step → carvable, `remaining == 3`
- all three `CLEAR` → carvable, `remaining == 0` (the free natural step)
- any one cell `BLOCKED` → not carvable, whichever one it is
- `stepSolid == false` → not carvable regardless of the cells (nothing to stand on)
- mixed `CLEAR`/`WANTED` → carvable, `remaining` counts only the `WANTED` ones
- `ascendNow`: `lowerReachable` at the threshold arms, one above refuses, `carvable == false`
  refuses at any count

`AscentGovernor` gets no test of its own, for the same reason `DescentGovernor` has none:
every decision it makes is delegated to a pure policy, and what is left is `MinecraftClient`
probes and memoisation. The parts worth testing were moved out on purpose.

**`BreakGatePolicyTest`** — `STEP` renders in the census, sorted with the others.

**Symmetry check** — `lowerReachable` saturates exactly as `upperReachable` does, at
`threshold + 1`, so neither can walk the whole scan set.

## Risks

- **Gravity blocks overhead.** Carving `F.up(2)` under sand or gravel drops it on the
  player's head. Irrelevant in the wool/TNT mines this runs on, but the rule is general and
  it is the same exposure ceiling-reach already took.
- **First jump taken while the attack key is held.** Ordinary human behaviour, and per the
  Grim threat model the break checks are experimental and off by default — but it is new
  traffic and only in-game observation can price it.
- **Frequency is unobservable until it runs.** The trigger is designed to be reachable
  (round 1 died of the opposite), so the first session may show it firing more than intended.
  `asc up` per window is the number to read; the pace knob to turn is `layer-dwell-ticks`,
  which already governs both directions.
- **One more scan-set walk per tick.** `lowerReachable` is memoized and saturating, so the
  cost is bounded at four reach checks, but it is not free.

## Relation to the two tombstones

Both predecessors were cut, and this design is shaped by exactly why.

**Ladder ascent** (removed 2026-07-09) was cut for being non-human — the bot reasoning about
reaching and approaching a ladder — and for a trigger that never armed. This carves what is
in front of it and never navigates to anything; the trigger is a mirror of one that fires
routinely.

**Layer ascent** (removed 2026-08-02, after four repair rounds) died of two structural
defects: a driver that seized the tick, and a jump taken from a standstill with no run-up.
Neither is possible here — there is no driver and no new state, and the jump is taken on
contact by the existing walker model.

The tombstone's closing line — *"the descent depth cap is the only vertical control this
module needs"* — was written when there was no way to build ascent cheaply. Ceiling reach and
the widened creep probe changed that arithmetic, and the cap's own documented one-way ratchet
is the hole this fills.

## What is deliberately not done

- No relaxation of `chaseWorthwhile`; no walk targets above the feet.
- No placing blocks from the inventory; no pillaring.
- No new machine state, no second aim controller, no third jump driver.
- No ascent ceiling setting and no ascent-specific pace setting — the descent brakes govern
  both directions or the symmetry is a lie.
- No multi-column search: one column, the one the body is already facing.
