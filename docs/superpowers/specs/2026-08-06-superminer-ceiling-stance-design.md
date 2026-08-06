# SuperMiner: stand under the ceiling you are mining

**Date:** 2026-08-06
**Status:** design approved, implementation pending
**Field report:** «SuperMiner когда хочет скопать выше своей головы зачастую
останавливается на месте. Так теряется стабильность в 20 бпс»

## The complaint, stated precisely

Asked what the stall looks like, the reporter answered «стоит и копает медленно»:
blocks *do* break, so neither the aim nor the break gate is failing. What stops is
the **body**. The miner closes on high mass, halts short of it, and then works the
overhang from wherever it happened to stop, at a fraction of the flat-mining rate.

That matters because of the module's own measured law, from the 2026-08-04
side-by-side against a human: `BPS ≈ 20 × fwd%`. A released forward key is not a
cosmetic problem — it *is* the missing throughput.

## Diagnosis

During MINING the body has exactly one driver. `tickSweepMining` ends in
`tickCreepIntoWall` (`MinerStateMachine:1504`), which presses W only when
`wallInFront()` (`:2187`) finds wanted mass. `wallInFront` walks a **single ray
along the live head yaw** and asks `CreepProbePolicy.counts` about each cell.

Two properties of that ray fail together the moment the work goes above head
height.

### 1. Overhead mass is refused within two blocks

```java
if (dyOffFeet < OVERHEAD_MIN) return true;
return probeDist > CeilingReachPolicy.OVERHEAD_HORIZ_MAX;   // 2.0
```

So mass at `feet+2`/`feet+3` counts only while it is more than two blocks ahead.
Once the body has closed to that distance the ray goes quiet, `wallInFront` returns
false, and `mc.options.forwardKey.setPressed(false)` runs. The body stops by
construction, exactly when the remaining work is the ceiling.

`CreepProbePolicy` states the intent plainly — "the overhead band counts only while
there is still ground to cover" — and ties the bound to `CeilingReachPolicy` on
purpose, so that "close enough to work" and "close enough to stop walking" cannot
drift apart. **That is the defect.** They are not the same question.
`OVERHEAD_HORIZ_MAX = 2.0` is sized, correctly, so the *aim* rule covers the 3×3
ring of columns a standing player can reach overhead — its own javadoc derives it
from the diagonal neighbour at `hypot(1.2, 1.2) = 1.70`. Used as a *body* rule it
answers "may I look at it", not "am I under it", and parks the body two full blocks
short.

### 2. The ray points wherever the aim points

`wallInFront` and `groundAhead` both probe along `mc.player.getYaw()` — the live
head, which in Sweep mode the aim controller drives. For a ceiling target that yaw
is the bearing of a sub-block horizontal offset.

`AimConditioningPolicy` does not protect this case, and says so explicitly: yaw is
held only when the aim is own-column **and** near-vertical, and the ceiling aim
point is deliberately excluded from the second half — "the block two levels up in
the same column is aimed at through its BOTTOM FACE, 0.43 above the eye and ~0.3
out, a ratio of 1.4 — nowhere near vertical, and the one this bound exists to
exclude". Correct for the head: that bearing is what lands the crosshair. Wrong for
the body, which inherits it.

The pairing is already on record. `AimConditioningPolicy.degenerate`'s javadoc,
describing the 2026-08-04 own-column freeze: "The break gate then held the attack
key up, `wallInFront` found no wanted block along that same frozen heading **so the
creep stood down too**". That was fixed on the head side only. The body side was
left as a consequence of it, and `CeilingReachPolicy` — which made upward mining a
routine event rather than a rarity — turned it into an every-overhang occurrence.

### Why this is the ascent asymmetry again

`AscentStepPolicy` opens by naming it: "Descent is a first-class mechanism in this
module — a trigger, a priority slot in the aim chain, two brakes and a commitment.
Ascent was nothing." The body has the same hole. Digging down has a dedicated body
driver, `tickDigDownStance`, whose entire purpose is that the creep drives nothing
useful in that geometry — "`wallInFront` probes the mine set at body height and
finds air over a pit, so the creep releases forward and drives nothing at all at
exactly the moment the stance matters". Mining up has no counterpart, and the
failure sentence is word-for-word the same.

## Design

### `CeilingStancePolicy` (new)

A pure policy class in the established shape — no Minecraft types, its own unit
test. It answers three questions and holds no state.

```java
public static boolean engages(int targetDy)
public static boolean underneath(int blockX, int blockZ, int feetX, int feetZ)
public static String stateWord(boolean enabled, boolean aimOverhead,
                               boolean haveGoal, boolean under, boolean footed)
```

**`engages`** is `targetDy >= CreepProbePolicy.OVERHEAD_MIN`. Reused, not
redeclared: "which layers sit above the body's own 1×2 slot" is literally the same
question the creep probe asks, and the layer band `[OVERHEAD_MIN, PROBE_ABOVE]`
is likewise the scan band's own ceiling. This is the reuse that *is* justified —
unlike the `OVERHEAD_HORIZ_MAX` borrow this document exists to undo, where one
constant answered two different questions.

**`underneath`** is a column test — `blockX == feetX && blockZ == feetZ` — and not
a distance. "Am I standing under it" is exactly "is it my column", the same
correction `AimConditioningPolicy.degenerate` made when it replaced `horizDist <
0.8`: "Same column is therefore not an approximation of the old threshold: it is
the precise characterisation, and it needs no tuning."

**State words**, so no refusal is silent — the discipline `AscentStepPolicy`
enforces after a predecessor feature was proved dead only by elimination from an
unchanging `off`:

| word | meaning |
|---|---|
| `off:cfg` | `creep-into-wall` off, or `pause-mining-while-moving` on — the same two settings that stand the creep down, for the same reason |
| `off:aim` | the committed aim is not overhead; the creep owns this tick |
| `off:none` | nothing overhead in the sector has a column the body could stand under |
| `under` | already under the goal — standing still is the correct answer |
| `off:foot` | a goal exists, the body is not under it, and the step-down brake refuses the next cell |
| `walk` | steering toward the goal |

The order is the arbitration and the table is written in it: `under` outranks
`off:foot` because a body already under its goal has nowhere to step, so asking
about footing there would report a refusal that never fired. `stateWord`'s guard
order must match the driver's, swept by a test, for the reason
`VerticalChoicePolicy.refusalWord` carries the same requirement: a word naming a
guard that did not fire is worse than no word.

The word is computed on every MINING tick, including the ticks the driver never
runs — `off:cfg` and `off:aim` exist precisely to say "the creep owned this tick",
which is the difference between a stance that is idle and one that is broken.

### `MinerStateMachine.tickCeilingStance()`

The driver, hooked in beside the dig-down stance (`:1479`), which it deliberately
resembles line for line:

```java
BlockPos feetPos = mc.player.getBlockPos();
if (targetBlock.getY() < feetPos.getY() && ... ) { tickDigDownStance(); return; }
if (CeilingStancePolicy.engages(targetBlock.getY() - feetPos.getY())
        && tickCeilingStance(breakPaused)) return;
tickCreepIntoWall(breakPaused);
```

Returning `false` when it cannot engage is what bounds the blast radius: every tick
that does not have an overhead aim *and* a standable goal falls through to the
creep unchanged. Precisely, the driver returns `false` for `off:cfg` and
`off:none` — no goal, so nothing to own — and `true` for `under`, `off:foot` and
`walk`, each of which is a decision about the body that the creep must not then
overwrite. (`off:aim` is decided by the caller and the driver is never entered.)

Like `tickDigDownStance` it owns the movement keys for its tick, so it cancels
`stepHop` and drops jump and sprint first — a controlled walk, not a charge.

**Goal selection: the nearest overhead column the body can stand under.** Not the
per-tick aim target. The sweep retargets roughly every tick, and a bearing recomputed
from it would chatter the WASD octants tick after tick — a key trace no player
produces. The nearest qualifying column changes only when a block breaks. A column
qualifies when:

- it holds mass in `scanner.blockSet` at `dy ∈ [OVERHEAD_MIN, PROBE_ABOVE]`;
- its bearing lies inside the working sector (`sweep-arc` about `sweepFaceYaw`) —
  the same anti-spin bound the aim pass is held to, so the body cannot be sent
  wandering behind itself to a stray block;
- the body could occupy it: both body cells passable, and solid footing under it.

`under` is the terminal state, not a failure: once the goal column is the player's
own column the stance releases the travel keys and stands, which is the whole point
of choosing a column test for the stop. It never presses on and walks out from
under the mass it is working.

**Steering** is `WalkSteerPolicy.steer(bearing - bodyYaw)`, exactly as
`tickDigDownStance` does it. This is the half of the fix that undoes the coupling:
Minecraft travel octants are measured relative to the body yaw, so the body leaves
on the correct heading on the first tick **while the head is looking straight up**.
No dependence on where the aim happens to point.

**`groundAhead()` gains a bearing parameter.** It currently probes along
`mc.player.getYaw()`, which is the right cell for the creep — the creep pushes the
body along the live head — and the wrong one for a stance that travels on a bearing
of its own. Same probe, same `StepDownPolicy.mayAdvance(groundAhead, dwelling)`
verdict, one definition; the creep passes the live yaw and keeps its present
behaviour exactly.

**`bodyPin`** is fed from the stance as it is from the creep, so a stance that
leans on something and gets nowhere is caught by the watchdog that already exists
rather than by a new one.

### `CreepProbePolicy`: the overhead band is removed

With the stance owning the approach to overhead mass, `counts` goes back to being
the wall rule it was before, and `CreepProbePolicy` loses its dependency on
`CeilingReachPolicy` altogether. Leaving both in place would keep the 2.0 stop
alive underneath the fix and give one question two answers — the failure mode
`c4d6556 refactor(superminer): one definition of the below-feet brakes` was written
to end, and the same one this document diagnoses.

The case the band was added for is not lost, only re-homed: the 2026-08-05 session
that produced `fwd 0%` for eighteen consecutive windows had its mass at `feet+2`
and `feet+3`, which is precisely what the stance now walks the body under — and it
walks all the way under instead of stopping at two blocks.

## Diagnostics

A `roof` token, read as a pair with `fwd`: `roof <pct> <word>` — the percentage of
MINING ticks the stance drove the body, and the live state word.

`fwd` alone cannot show this. It counts creep ticks, and on every tick the stance
owns, the creep does not run — so a working stance and a dead one both read
`fwd 0%`. `roof 0% off:none` beside a non-zero `ceil` in `shape` (breaks in the 3×3
overhead) is this bug's exact signature and the check that it has not come back.

## Tests

`CeilingStancePolicyTest`, matching the policy-test convention:

- engages at `dy` 2 and 3, not at 0, 1, or below the feet
- `underneath` is true only for the player's own column, at any height
- `underneath` is false for a neighbour column at the same tiny horizontal distance
  the old 2.0 bound would have accepted — the regression this fix is about
- `stateWord` returns each of the six words for its own guard, and its guard order
  matches the driver's over a swept input space

`CreepProbePolicyTest` loses the overhead-distance cases and keeps the band cases:
the floor never counts, the body slot always counts, above the band never counts.

## Risks

- **The body now moves during ceiling work.** That is the fix, but it is new
  on-screen behaviour, and the frequency is only observable in game.
- **Gravity blocks.** Walking under sand or gravel and then breaking it drops it on
  the player. Already true of `CeilingReachPolicy`; the stance makes it likelier.
- **A goal that never becomes reachable.** Bounded by `bodyPin`, which is fed from
  the stance for exactly this, and ultimately by the MINING stall watchdogs.
- **Sector-bounded goals can starve.** A ceiling entirely outside `sweep-arc`
  yields `off:none` and the miner mines what it can and moves on — deliberate, and
  the same answer the aim pass gives to the same geometry.
