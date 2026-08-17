# SuperMiner: the sides outrank the floor — design

Date: 2026-08-16
Status: approved, implementing
Scope: free-Sweep descent only (`DescentGovernor`, `DigDownPolicy`, `DescentDepthPolicy`,
two new `MinerSettings` knobs). No change to the depth cap's arithmetic, the layer dwell's
arithmetic, the ascent, the failsafe layer, or the notify pipeline.

Reported 2026-08-16: «SuperMiner в приоритете выбирается спуститься вниз, а не копать блоки
вокруг. Между приоритетом пойти и вскопать блоки по бокам и копать вниз он должен выбирать
первое.» Both halves were reproduced in the code: the miner abandons blocks it can already
reach, and it abandons a mass it could walk to.

---

## 1. Where the floor actually wins today

Two independent mechanisms, one per reported symptom.

### Symptom A — "digs down with blocks in reach"

`DescentGovernor.DESCEND_UPPER_THIN_MAX = 3`. `LayerDescentPolicy.descendNow` fires as soon
as the *reachable* at-or-above-feet blocks in range have thinned to **three or fewer** while
a solid column sits underfoot. Three blocks in arm's reach is not "the layer is done" — it
is three blocks in arm's reach.

Once `descendNow()` holds, two things make it decisive rather than advisory:

- `TargetSelector` culls every at-or-above block farther than `nearMassGate()`
  (`max(2.5, range*0.6)` ≈ 2.7 blocks) from the aim pool, `hasOrdinaryCandidate`,
  `findBestReachableBlock` and the breakthrough door alike;
- `MinerStateMachine.tickSweepMining` puts **OWN-COLUMN DIG first in the aim chain**, above
  the carve, the pin, the aim commit, front-drill and the pass.

So the decision is not a preference the sweep can outvote — it is the top of the chain, and
it is armed for `DESCEND_COMMIT_TICKS = 30` once taken.

### Symptom B — "digs down instead of walking to the mass beside it"

`DigDownPolicy.allowed` releases the floor whenever the at-or-above walk target is farther
than `nearMassGate()`. That was deliberate (a distant dense terrace must not veto the
abundant floor underfoot and leave the miner trekking across a flat field), but the gate is
~2.7 blocks: **a real face five blocks to the side has never vetoed anything.** And when it
does not veto, `descendNow` is already true by symptom A, so `floorAllowed`'s
`descendNow || topDownAllows` is true twice over.

`hasLocalMass` counts the `feet-1` ring, so the floor the body stands on reads as "there is
work here" and `mineBeatsWalk`'s floor-only branch keeps the miner in MINING as well.

## 2. What changes

Two knobs, both in the **Pathfinder** group beside `max-descent-depth` and
`layer-dwell-ticks`, both free-Sweep only (`feetBandGoverns()`), and both able to reproduce
today's behaviour exactly.

| Name | Type | Default | Bounds | Restores old behaviour at |
|---|---|---|---|---|
| `descend-leftover-max` | `IntSetting` | `0` | 0–8 | `3` |
| `walk-before-descend` | `IntSetting` | `8` | 0–16 | `0` |

`descend-leftover-max` replaces the `DESCEND_UPPER_THIN_MAX` constant wherever it is read —
the descend trigger **and** the layer dwell's release, which the code deliberately keeps on
the same count so "the hold lifts precisely when the trigger wants to act". It also sizes
`upperReachable()`'s saturation cap, which exists only to avoid a reach check per block.

`walk-before-descend` is a new **veto**, not a trigger: while a genuine mass at or above the
feet sits within N blocks, the floor is shut and the miner goes and works it.

## 3. `DigDownPolicy.walkMassHolds` — the veto's arithmetic

```java
public static boolean walkMassHolds(boolean hasWalkTarget, boolean viable,
                                    int playerY, int walkTargetY,
                                    double walkTargetDistSq, double holdRadiusSq)
```

- `holdRadiusSq <= 0` → false. The knob is off; nothing about today's behaviour moves.
- `!hasWalkTarget` → false.
- `!viable` → false. Viability is `WalkTargetPolicy.viable` (a cluster ≥ 3 in 125 cells),
  the same straggler floor `SweepAbandonPolicy` was written for: abandoning the floor to
  chase one crumb is the slow, robotic behaviour, not the fix for it.
- `walkTargetY < playerY` → false. A mass **below** the feet is not a reason to refuse to
  descend into it; it is the reason to descend.
- otherwise `walkTargetDistSq <= holdRadiusSq`.

**Why this cannot become the 2026-07-09 lock.** That revert (`descend-nearby-radius`)
counted surface-exposed blocks over `range*2` with no reach or LOS gate, so in a solid box
the count was always over threshold and descent could never fire. This asks about the ONE
block the walker would actually go to — `findWalkTarget()`, which is already filtered by
`exclusions.walkExcluded`, by `hasAirNeighbor`, and by a starvation clear
(`tryStarvationClear`). A mass the body cannot get to is written off by
`excludeWalkColumn`/`excludeWalkCluster` on the normal path, the target changes, and the
veto lifts on its own. It is a veto whose input is self-clearing, which is exactly what the
reverted radius was not.

## 4. Where the veto is applied

One boolean, `DescentGovernor.walkHeld()`, bound from `SuperMiner`'s constructor the same
way `bindAscent` is (`descent.bindWalkHold(selector::walkMassHoldsFloor)` — the selector owns
the walk target and its viability, and the dependency only closes there).

It is read in exactly two places, and both are required:

1. **`descendNow()`**, in the same guard as `capped()` and `dwelling()` — so it also clears
   `commitTicks`. Refusing the decision is what keeps OWN-COLUMN DIG out of the aim chain.
2. **`DescentDepthPolicy.floorAllowed`**, as a third dominating brake beside the cap and the
   dwell. Refusing the decision alone has never bounded the floor — `topDownAllows` grants
   it independently, which is the mistake the cap made and paid for. One combination point,
   as the class already insists.

Refused floor does not delete the low ring: `FloorScopePolicy` keeps `feet-1` workable and
only shuts the sinking column, so the miner works around itself instead of boring a 1×2
corridor.

## 5. Diagnostics

The dwell token grows a third field: `wh<pct>%` — the share of the window the walk hold
refused the floor. Depth climbing with `wh0%` means the veto never engaged; a stalled miner
with `wh100%` means it is holding for a mass it cannot reach, and the walk exclusions are
the thing to look at.

## 6. Tests

- `DigDownPolicyTest` — the five rules above, plus "off at radius 0 reproduces `allowed`".
- `DescentDepthPolicyTest` — the walk hold dominates `descendNow` and `topDownAllows`, both
  singly and with the cap/dwell, and is inert when false.
- `LayerDescentPolicyTest` — a threshold of 0 refuses while one block is left and fires at
  zero (the default's own boundary).
