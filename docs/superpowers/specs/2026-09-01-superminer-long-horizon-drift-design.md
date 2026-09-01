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

## The budget, and what makes it a guarantee — CORRECTED 2026-09-01

> **The arithmetic below was wrong, and the correction inverts its conclusion.** It is kept
> because the shape of the reasoning still holds and because a spec that quietly edits its own
> numbers teaches nobody anything. Read the correction first.

**What was claimed.** That the head travels `sweep-speed / 20` = 25 degrees per tick, that
`hopDeg(3.0)` of 16.3 degrees therefore leaves 8.7 degrees free, and that a 6.0-degree budget
sits inside that band and costs nothing.

**What is true.** `TargetSelector.sweepDegPerTick()` calls `AimCostPolicy.headDegPerTick`, which
is not `sweep-speed / 20`:

```java
headDegPerTick(sweep, maxTurn) = min(sweep, maxTurn) * (2 / PI) / 20
```

It caps the cruise at `max-turn-speed` — default 320, not 500 — and applies the `2/PI` factor a
bell-shaped stroke costs. At the shipped defaults that is **10.19 degrees per tick, not 25**.

Against `hopDeg(3.0)` of 16.26 degrees the headroom is therefore **negative — about −6.1
degrees**. The head is already the binding term before any drift is added, and the modelled
ceiling at those settings is 12.5 BPS rather than 20. The 6.0-degree budget this spec shipped
would have taken it to 9.2 BPS: a 27% cost, not zero.

**And the right number is not currently knowable from inside the repo.** `AimCostPolicy`'s own
javadoc worked example back-solves to `degPerTick = 45.3` — that is `900/20`, with neither the
cap nor the `2/PI` — while `headDegPerTick(900, 320)` returns 10.19 for the same inputs. The
model's calibration prose and its function disagree by 4.4x. Measured field data of 1.036 breaks
per mining tick is impossible under 10.19, which predicts 1.596 as the floor. So 25 is wrong,
and 10.19 and 45.3 are both unproven.

**What ships instead.** `drift-bias` defaults to **0.0**, and the mechanism is inert until an
operator turns it on. That is the only choice that honours this spec's binding constraint — the
ceiling is not to be crossed — when its own arithmetic cannot be trusted. The knob is in degrees
of extra head travel per block, its description states the real formula and the real numbers, and
raising it trades throughput for variation at a rate only a measured session can settle.

`AimCostPolicyTest` pins this: both tests derive the rate from `AimCostPolicy.headDegPerTick`
at the shipped defaults rather than any literal, and assert the surprising fact rather than the
comfortable one — that the hop already exceeds the head's per-tick reach.

Re-deriving the ceiling model is separate work and is deliberately not attempted here.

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
- **Two ceiling tests on `AimCostPolicy`** — they derive the rate from
  `AimCostPolicy.headDegPerTick(500.0, 320.0)`, never a literal, and assert that at
  the shipped defaults the hop ALREADY exceeds the head's per-tick reach, and that
  the shipped `DEFAULT_BIAS_DEG` of 0 leaves the ceiling untouched. Both go red if
  the rate formula is reverted or the default is raised.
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
