# SuperMiner — long-horizon drift: chaos in the tiebreak, not in the cost — 2026-09-01

## What we are building

SuperMiner has no macro route planner. `MiningArea` is a box test, `SweepPattern`
is a two-valued enum, and `TargetSelector` sorts candidates by
`AimCostPolicy.costDeg` and takes the cheapest — every time. The consequence is
not that the miner looks slightly mechanical: it is that **the same geometry
produces the same block sequence**, so the excavation's shape over an hour is
fully determined by the cost function. `DESCEND_LEFTOVER_MAX = 0` sharpens it —
the miner descends only when zero reachable blocks remain above, so every layer
comes out perfectly clean.

This adds variation on the scale of **minutes**, not ticks, and it must not cost
throughput. Three things vary: the heading the face advances along, the order
layers are taken in, and how ragged the working face is left. What does not vary
is the cost ordering inside a stretch — that ordering is what delivers 20 BPS.

**The idea the whole design rests on.** `SweepAimController.selectBest` scores
every candidate as

```java
float score = angularDistance(yaw, pitch, c.yaw(), c.pitch()) + c.costBias();
```

— one sum, in degrees. So a bounded directional term added to `costBias` can only
reorder candidates whose scores already differ by less than the bound. On a dense
face that is many of them, and reordering near-equals costs nothing. The bound is
literally "degrees of extra head travel per block", which is the same unit the
throughput ceiling is computed in.

## Constraints

- **The ceiling is not to be crossed.** `AimCostPolicy.floorTicksPerBlock` is
  `max(breakTicks, hopDeg(dist) / degPerTick)`. For one-shot blocks the ceiling
  is 20 BPS exactly while `hopDeg / degPerTick <= 1`. Every knob here is bounded
  by that inequality, and the bound is checked, not asserted.
- **Chaos is macro, never micro.** Correlation time in minutes. Per-tick jitter
  already exists in `HeadDriver` (wobble, `RotationJitter`, stroke variation);
  adding more there is what would cost throughput and is out of scope.
- **The face stays contiguous.** No jumping to another region of the box. A
  connected front is what keeps blocks in reach, and it was excluded explicitly.
- **The body stays on the ground and its gait is untouched.** Measured 1.036
  breaks per mining tick grounded against 0.43 airborne; nothing here may put the
  body in the air.
- **Pure policy classes carry no Minecraft types**, matching every `*Policy` in
  `feature/superminer/`.

## Architecture

```
 DriftField (pure)                 Ornstein-Uhlenbeck, tau in MINUTES
   │                               bounded to a unit preference vector
   ├──► TargetSelector:369         costBias += -dot(pref, dirToBlock) * budgetDeg
   │      │                        reorders near-equals only; bound = the guarantee
   │      └──► SweepAimController.selectBest   score = turnDeg + costBias
   │
   └──► DescentGovernor.leftoverMax()          0  ->  a drifting small integer
                                               layers stop coming out perfectly clean
```

Two consumers, one noise source, and both consumers take their value in a unit
that already means something to the code around them.

## The drift field

`RotationJitter` is already an Ornstein-Uhlenbeck process — mean-reverting noise,
clamped to [-1, 1], with `TAU = 0.30` seconds. Its shape is right and it is
unit-tested (`RotationJitterTest`); what is wrong for this job is only the time
constant. `DriftField` is the same process with `TAU = 180` seconds — three minutes,
so the heading is recognisably the same for a stretch of mining and
recognisably different a quarter of an hour later — exposing a 2-D horizontal
preference direction and one scalar channel for the descent threshold.

Horizontal and not 3-D: the heading is a compass bearing across the face, and
letting the preference tilt vertically would fight the descent governor for
control of the Y axis — which the scalar channel already owns.

The field advances on the client tick and is seeded per activation, so two
sessions on the same geometry do not walk the same path.

## The budget, and what makes it a guarantee

`budgetDeg` is the setting: how many degrees of extra head travel per block the
operator will spend. Its price is exact.

```
floorTicksPerBlock = max(breakTicks, (hopDeg(dist) + budgetDeg) / degPerTick)
```

At the shipped `sweep-speed` of 500 deg/s — 25 degrees per tick — and a
three-block stand-off, `hopDeg(3.0)` is 16.3 degrees. So **8.7 degrees are free**:
the ceiling stays at one tick per block, which is 20 BPS. Past that each degree
costs `1/25` of a tick per block.

`budgetDeg` ships at **6.0 degrees** — inside the 8.7 free at a three-block
stand-off, and large enough that a drifting preference actually reorders
something rather than losing every contest to the turn term. The setting's
description states the free headroom and what a degree past it costs, so the
operator can see the trade rather than infer it.

A second-order fact worth recording because it surprised us and it is not about
chaos: `hopDeg` grows as the stand-off shrinks, so **standing closer costs
throughput**. At one block, `hopDeg` is 36.9 degrees against a 25-degree budget,
and the ceiling is already 13.6 BPS before any drift is added.

## The drifting descent threshold

`DescentGovernor.leftoverMax()` returns the constant `DESCEND_LEFTOVER_MAX = 0`
today, which is why layers come out clean. It becomes a small drifting integer
from the field's scalar channel: sometimes the miner goes down leaving a few
blocks above, sometimes it clears the layer completely.

The leftovers are collected later, and that costs travel — but the machinery is
already built and exercised: `AscentGovernor` exists precisely to go back up, and
`upperReachable()` is the count `leftoverMax()` is already compared against
(`DescentGovernor:210`, `:286`). Nothing new is introduced; a constant becomes a
variable in a comparison that already runs.

The drift is bounded to **0..3 blocks**. Three because a leftover the miner can
still see from the layer below is one it collects on the way past; a larger one
is not chaos but a second pass, and the walk back is the single cost in this
design that the free angular budget does not cover.

## Testing

- **`DriftFieldTest`** (pure) — the property that matters is boundedness: over a
  long run the output never exceeds its configured bound, so the budget cannot be
  breached by an unlucky draw. Plus mean reversion, that the correlation time is
  the one configured (successive samples correlate over minutes and decorrelate
  beyond), and that two seeds diverge.
- **A ceiling test on `AimCostPolicy`** — for a given stand-off, `degPerTick` and
  `budgetDeg` inside the free band, `floorTicksPerBlock` stays at 1. This is the
  test that pins the spec's central claim, and it fails if anyone widens the
  budget's default past the headroom.
- Regression: `RotationJitterTest`, `AimCostPolicyTest`, `LayerDwellPolicyTest`,
  `DescentDepthPolicyTest` and the sweep suites stay green.
- Measurement in the field: BPS against the computed cap must not move. If it
  does, the budget is mis-set and the ceiling test did not model the real
  stand-off — stratify on one-shot rate before believing any delta, since that
  rate has faked a 46% regression before.

## Risks

- **The free band is narrower than it looks at close range.** The 8.7 degrees
  assume a three-block stand-off. At two blocks the headroom is 2.4 degrees and a
  default tuned for three would cost throughput. The budget is a fixed degree
  count, not a fraction, so this is a real exposure; the mitigation is that the
  diagnostics already report BPS against the cap, which makes it visible in one
  session rather than inferred.
- **Near-equal candidates may be rarer than assumed.** The design's claim that
  reordering is free rests on a dense face offering several candidates within
  `budgetDeg` of each other. On a sparse or scattered field there may be only
  one, and the drift then changes nothing — no throughput cost, but no chaos
  either. This is measurable and is not a failure mode, only a limit.
- **Leftovers turn into travel.** The descent drift is the one part with a real
  price, paid in the walk back up. Keeping the bound small is what holds it, and
  the bound is a constant to be tuned against measurement, not a guess to be
  trusted.
- **This changes the shape of the hole, which is the point, and shapes are
  visible.** A drifting front is less mechanical than an axis-aligned one, but it
  is still a machine's drift. This design buys "not obviously a grid"; it does not
  buy "indistinguishable from a person", and nothing in it should be read as
  claiming that.
