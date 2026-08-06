# SuperMiner: one vertical decision

**Date:** 2026-08-06
**Status:** design approved, not implemented
**Supersedes the trigger half of:** `2026-08-05-superminer-step-ascent-design.md` (the carve,
the hop and the `asc` token from that spec stand; only what decides *when* to climb changes)

## The report

> Всё равно плохо поднимается вверх. Он должен на уровне со спуском вниз определять что
> выгоднее: подняться выше (держаться вверха) или идти вниз в зависимости от доступного
> массива блоков.

Observed symptom, named by the operator: **the bot never even tries.** No carve, no hop — it
mines and keeps sinking.

## Root cause: the trigger cannot fire

`AscentGovernor#computeWorkHereReachable` (AscentGovernor.java:399) counts:

```java
int dy = pos.getY() - playerPos.getY();
if (dy != 0 && dy != 1) continue;                        // "the body slot"
if (eyePos.squaredDistanceTo(Vec3d.ofCenter(pos)) > rangeSq) continue;   // range = 4.5
...
if (++n > ASCEND_WORK_HERE_MAX) return n;                // threshold 3
```

That is not the body slot. It is **a cylinder of radius 4.5 and height 2 around the player —
about 120 cells.** `AscentStepPolicy.ascendNow` requires at most three qualifying blocks in it.
In a mine, the side walls of the tunnel the bot is standing in put more than three wanted,
reachable blocks there on every tick. The counter saturates on its fourth iteration, always.
`ascendNow` can never return true.

### The pattern, third occurrence

| | what was counted | outcome |
|---|---|---|
| `descend-nearby-radius/max` (2026-07-09, reverted) | sphere of `range * 2`, no reach gate | descent could never fire; ground the top of the box all session |
| ascent trigger, first build (2026-08-05) | everything at or below the feet | the floor is always there → dead |
| ascent trigger, shipped (2026-08-05) | 120-cell cylinder at body level | the walls are always there → dead |

The invariant behind all three: **a saturating count is safe as a VETO and fatal as a TRIGGER.**
`DescentGovernor#upperReachable` uses exactly this shape and is fine, because saturation there
means "do not descend" — conservative. `AscentGovernor` copied the shape into the trigger
position, where saturation means "never climb" — dead.

The corollary is the fix: **comparisons do not saturate.** Two counts taken the same way over
the same geometry saturate together, and the ubiquitous mass cancels out of the difference.

### Why the descent half kept working anyway

Worth stating, because it bounds the blast radius of this change. `descendNow` carries the same
saturating gate and is largely dormant too — but descent does not depend on it. The real path is
`DescentDepthPolicy#floorAllowed`:

```java
if (capped || dwelling) return false;
return descendNow || topDownAllows;
```

`DigDownPolicy#allowed` returns true whenever there is no walk target, or it is below the feet,
or it is far — the common case in free-Sweep MINING. So the floor is *permitted* by default and
descent happens through aim (own-column, `StepDownPolicy`, the crosshair), not through
`descendNow`. Ascent has no such fall-through: it happens only if something says UP.

**Therefore UP must not be gated behind the saturating count at all.** Gating it there is how
trap #4 would be built.

## Decision

Operator's calls, taken during design:

- **Approach C** — one decision node with three verdicts, both halves read it. Not "fix the
  ascent measure only" (no way back up out of a pit), not "depth only" (climbs into empty air).
- **The cap pushes up** — at the top of the mine, only down; between the top and the cap, mass
  decides alone; at the cap and below, ascent wins wherever there is anywhere to climb. No free
  weighting coefficient: the depth cap stops being a wall to grind against and becomes a
  trampoline.

## Design

### 1. The decision node

A new pure class beside `LayerDescentPolicy`:

```java
package ru.smole.addon.feature.superminer;

public final class VerticalChoicePolicy {
    public enum Choice { STAY, UP, DOWN }

    public static Choice choose(boolean dwelling, boolean capped, boolean descendNow,
                                int depth, int massUp, int massHere, int massDown);

    /** The `asc` word for a verdict that was not UP. Same guard order as choose. */
    public static String refusalWord(boolean dwelling, int depth);
}
```

**The order of the rules is the arbitration.**

| # | condition | verdict | why |
|---|---|---|---|
| 1 | `dwelling` | STAY | the shared pace. `LayerDwellPolicy#track` restarts on ANY feet-Y change, up included, so this is also the anti-elevator hysteresis and it is free. |
| 2 | `capped` | **UP** | the cap already refuses the floor and has nothing to escalate to; now it does. This is "держаться вверха". |
| 3 | `depth <= 0` | `descendNow ? DOWN : STAY` | at or above the tracked mine top there is nothing overhead to climb into. |
| 4 | `massUp > massHere && massUp > massDown` | **UP** | mass decides. |
| 5 | `descendNow` | DOWN | today's descent decision, unchanged. |
| 6 | — | STAY | the floor falls through to today's `topDownAllows` behaviour. |

`depth` is `cycleTopY - feetY`, already tracked by `DescentGovernor`.

**Feasibility is deliberately not a parameter.** The policy decides the *direction*; whether
there is anywhere to climb from where the body stands is a world probe and stays in
`AscentGovernor`. Keeping them apart is what preserves the `arm` word — "the trigger fired and
there was nowhere to go", the one readout that separates a dead trigger from a starved one — which
a `carvable` input would make unreachable by construction.

The veto `AscentGovernor.java:265` — `if (descent.dwelling() || descent.descendNow()) return null` —
is deleted. `dwelling` survives as rule 1; `descendNow` moves *below* the UP rules instead of
above them. That is the whole of "на уровне со спуском": UP and DOWN are two branches of one
ordered answer rather than a decision and its veto.

STAY is not a refusal to descend. It is "no vertical preference", and the floor permission is
left exactly as it is today.

### 2. The three measures

One pass over `scanner.blocks`, one radius, one set of filters, three bands of **equal
thickness**:

```
massUp   = dy +2, +3
massHere = dy  0, +1
massDown = dy -1, -2
```

All three sit inside the existing free-Sweep scan band (`feet-3 .. feet+3`;
`BlockScanner.BAND_ABOVE = CreepProbePolicy.PROBE_ABOVE = 3`,
`BAND_BELOW = DescentGovernor.DESCEND_FLOOR_SOLID_MIN = 3`), so nothing about the scan changes.

Equal thickness is what makes the comparison self-normalising: **a uniform wall contributes
equally to all three, ties, and the bot stays.** Only genuine asymmetry moves it. A tall face in
front feeds `massHere` and `massUp` alike — tie, mine the face. Mass only overhead — UP. Mass
only underfoot — DOWN.

Three properties are load-bearing and must not be "improved" later:

- **The radius is HORIZONTAL** — distance from the player's own column in X/Z only, bounded by
  `cfg.range`, with the Y offset excluded from it. Measuring 3D distance from the eye instead
  would give each band a different effective disc (the eye sits 1.62 above the feet, so the `+2`
  band would be sampled over a wider disc than the `-2` band), and the equal-volume argument the
  whole comparison rests on would be false.
- **No reach or accessibility gate.** These are *prospects*, not a work queue: they ask what the
  bot would gain by moving a layer, which is by definition mass it cannot reach yet. Buried floor
  rock is never eye-visible, so a reach-gated `massDown` would read ~0 everywhere and UP would win
  everywhere — the exact inverse of today's bug. `BlockScanner#collect` (BlockScanner.java:357)
  applies no visibility filter, so `scanner.blocks` already holds what is needed.
- **No saturation.** Saturation destroys a comparison's inputs exactly as a threshold destroys a
  count. Count all three to completion.

Memoized per tick like every other measure in these two classes; one pass, three counters.

### 3. Two routes up, and the cheap one is free

> необязательно вскапывать блок чтобы подняться. пусть ещё параллельно ищет способы без этого

Today the governor probes exactly one column — `feet.offset(fromHorizontalDegrees(yaw))` — and a
climb therefore always costs three breaks. Both halves of that are wrong.

**A ready-made step costs nothing.** `AscentStepPolicy.remaining` already returns 0 when all three
cells above an existing step are clear, and the governor already renders that as `hop` and jumps
without breaking anything. The mechanism exists; it is simply never found, because it is only ever
looked for in one cell.

**So probe the four orthogonal neighbours and take the cheapest route.** Candidate order is the
facing direction first, then the two sides, then behind; the winner is the strictly lowest
`remaining`, so ties keep the body facing where it already looks and a **zero-break step beats a
three-break carve automatically**. The search stops the moment a `remaining == 0` candidate is
found — nothing can beat free.

The commitment geometry already supports this: `AscentStepPolicy.stillAhead` accepts any
orthogonally adjacent cell at feet level (`dy == 0 && |dx| + |dz| == 1`), not only the facing one.
The per-column cooldown likewise improves — a written-off column is skipped and the next neighbour
is tried, instead of the feature going quiet for five seconds.

Word handling: when every candidate that would otherwise be viable is on cooldown, the word is
`cool` and the trigger is reported as not armed — a cooldown only exists after an abandon, so
`cool` already implies the trigger fired. When candidates were tried and none was viable, the word
is `arm`, unchanged.

Cost: four probes per tick instead of one, four world reads each, on a decision that is memoized
once per tick.

### 4. The one change to descent

`DescentGovernor#floorAllowed` gains an ascent term: **the floor is shut while a carve is
committed.** Without it the bot climbs a layer and immediately mines itself back down.

Delivered by injection, not by a parameter. `floorAllowed` has four call sites
(`TargetSelector.java:332`, `:422`, `:481`, `MinerStateMachine.java:1594`) and all four would pass
the identical value; a parameter every caller computes the same way is a parameter that gets
passed wrong eventually, and the class javadoc's standing instruction is that floor permissions
are combined in `floorAllowed` "and nowhere else. Do not re-scatter it." So:

```java
// DescentGovernor
private BooleanSupplier ascending = () -> false;   // default: behaves exactly as today
public void bindAscent(BooleanSupplier ascending) { ... }
```

`SuperMiner` calls `descent.bindAscent(ascent::ascendNow)` once, after both governors exist.

Ordering requirement: `ascent.tick()` primes the carve memo, so by the time anything asks
`floorAllowed` the answer is a memo read and cannot recurse. The implementation must confirm
`ascent.tick()` runs before the first `floorAllowed` of the tick and state where.

Nothing else in descent changes. `descendNow`, `capped`, `dwelling`, `DescentDepthPolicy`,
`LayerDwellPolicy`, the starvation valve and `trackTop` are untouched.

### 5. Diagnostics

```
asc <word> m<up>/<here>/<down> up<climbs> x<abandons>
```

The three numbers are there because three triggers have now died in this exact position and every
one of them looked, in the log, identical to a healthy trigger that simply had nothing to do. With
the counts printed, "the signal is starving" and "the measure is broken" are distinguishable at a
glance.

Vocabulary changes, on top of the eleven words the step-ascent spec defines:

- **removed:** `off:work` — its measure no longer exists.
- **added:** `off:mass` (the comparison lost: `massHere` or `massDown` was at least `massUp`),
  `off:top` (`depth <= 0`, at or above the mine top).
- **unchanged:** `off`, `off:cfg`, `off:state`, `off:dwell`, `off:creep`, `off:drift`, `cool`,
  `arm`, `c n/3`, `hop`.

`off:dwell` keeps its meaning and remains what a correctly paced, working ascent looks like for
most of every layer.

### 6. Tests

`VerticalChoicePolicy` is pure, so the whole rule table is a unit test — including the two things
the design turns on and no in-game session can prove:

- **UP outranks DOWN.** With `descendNow` true, `carvable` true and `massUp` winning, the verdict
  is UP. This is the deleted veto, asserted.
- **A uniform wall ties into STAY.** `massUp == massHere == massDown` at any magnitude, `carvable`
  true, `capped` false, `depth > 0` → STAY. This is the self-normalisation claim, asserted.

Plus: rule 1 outranks everything; rule 2 fires only with `carvable`; rule 3 never returns UP;
rule 4's three-way comparison rejects ties on either side; rule 6 is the only STAY reachable with
`descendNow` false and nothing else holding.

The band arithmetic (which `dy` falls in which band) is tested wherever it lands as a pure helper.

## Not in scope

- **The carve, the hop, the step protection, `HopArc`, `ClimbProbe`, `ClimbPolicy`.** The
  2026-08-05 mechanism stands as built. This spec changes only what decides to use it.
- **New settings.** `climb-steps` is the on/off and there is no second knob; the module collapsed
  39 settings to constants on 2026-08-03 and this follows that.
- **Descent behaviour.** By construction: DOWN reproduces `descendNow` exactly, and STAY leaves
  the floor permission where it is. The only behavioural deltas are the new UP windows and the
  floor shut during a carve.

## Known risk: rule 4 is biased against firing, and the bias is structural

> Written before implementation: "if the bot climbs too eagerly, rule 4 is the term to tighten."
> **That was backwards.** Corrected 2026-08-06 after the whole-branch review, which found the bias
> runs the other way and named the reason.

The self-normalisation argument above says two counts taken the same way over the same geometry
saturate together. It has an unstated second half: they must also be **worked** the same way. They
are not.

- **The `-2` layer is structurally never mined.** Reaching it requires breaking `-1` under the
  body first, which drops the body a layer and re-bases every band. So within any one stance
  `massDown` has a hard floor of roughly one intact layer — at the default `range 4.5` the disc
  `dx² + dz² <= 20.25` is 69 columns, so `massDown >= ~69` essentially always, against a maximum
  of 138.
- **The `+2..+3` band is actively harvested.** Ceiling reach made overhead mining routine and the
  sweep works it, so `massUp` decays as a layer is mined.

The comparison therefore starts tied in fresh rock and drifts *against* UP as the miner does its
job — the opposite of when climbing is the right move. Rule 4 fires where the geometry itself is
unusual: an area-mode box floor, a natural ledge or cave, a bottom someone else excavated.

**The feature does not depend on it.** Rule 2 — the depth cap escalating to a climb — needs no mass
comparison and fires exactly where this module's history says it should: the bottomed-out cap that
previously had nowhere to escalate to. That is the real deliverable.

### Falsifying this in one look

Read `asc <word> m<up>/<here>/<down>` against the `depth` token:

- **Rule 4 healthy** — the third number visibly moves and sometimes drops below the first, and at
  least one climb window carries a `depth` **strictly below the cap**. Only rule 4 can produce
  that, since rule 2 requires `depth >= max-descent-depth`.
- **Rule 4 dead** — the third number never falls below ~69, the first is always at or under it,
  `off:mass` in every window, and every climb coincides with `depth N/5` at or past the cap. A
  readout of `m<any>/<any>/138` window after window is "the floor is always there" reappearing
  inside a comparison instead of inside a threshold — the same signal, one abstraction up.

**If every non-`off:mass` word in a session sits beside a capped `depth`, rule 4 contributed
nothing.** The honest fix then is to compare `massUp` against `massHere` alone — the band the body
can actually work — and keep `massDown` as instrumentation only.
