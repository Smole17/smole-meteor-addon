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
   ├──► TargetSelector:386         costBias += (1 - dot(pref, dirToBlock)) * 0.5 * budgetDeg
   │      │                        ONE-SIDED: a penalty in [0, budgetDeg], never a discount,
   │      │                        so two candidates differ by at most one budget and the
   │      │                        ceiling arithmetic holds. Two-sided would spread 2B.
   │      └──► SweepAimController.selectBest   score = turnDeg + costBias
   │
   └──► DescentGovernor.leftoverMax()          0  ->  a drifting 0..drift-leftover
                                               layers stop coming out perfectly clean
                                               (drift-leftover ships at 0: still clean)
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

## The budget, and what makes it a guarantee — CORRECTED TWICE, 2026-09-01

> **Two drafts of this section got the head's per-tick travel wrong, and the second was the
> "correction" of the first.** Both are recorded below, in order, because a spec that quietly
> edits its own numbers teaches nobody anything — and because the failure mode here is a third
> wrong version. Read all three parts.

**Draft 1 — what was claimed.** That the head travels `sweep-speed / 20` = 25 degrees per tick,
that `hopDeg(3.0)` of 16.26 degrees therefore leaves 8.7 degrees free, and that a 6.0-degree
budget sits inside that band and costs nothing. **This conclusion was right.** What was wrong
with it is that it stated no reason: no gate, no threshold, no code site. A number nobody can
check is a number the next reader will "correct", and that is exactly what happened.

**Draft 2 — the correction that inverted a right answer.** It found
`TargetSelector.sweepDegPerTick()` calling `AimCostPolicy.headDegPerTick`:

```java
headDegPerTick(sweep, maxTurn) = min(sweep, maxTurn) * (2 / PI) / 20
```

— the cruise capped at `max-turn-speed` (320, not 500) and the `2/PI` a bell-shaped stroke
costs, giving **10.19 deg/tick**. Against a 16.26-degree hop that makes the headroom **negative,
about −6.1 degrees**, so the draft concluded there was no free band at all and that the whole
mechanism trades throughput for variation. It also read the measured field data as
non-discriminating, which it is not: `AimCostPolicy`'s own record of a rose_bush mine at **19.7
BPS measured** is flatly impossible under 10.19 deg/tick, which caps that mine between 9 and 13
BPS depending on the stand-off taken. The operator's logged 1.036 breaks per mining tick says the
same thing — 10.19 puts the floor at 1.596 ticks per block.

**What is actually true.** `headDegPerTick` prices a RETARGET STROKE, and the budget is not spent
on retargets. It is spent on ordinary block-to-block hops across a mining face, and three gates
decide the head's rate at that size:

- `SweepRetargetPolicy.MIN_STROKE_DEG = 35f` (`SweepRetargetPolicy.java:43`).
  `HeadDriver.beginRetarget` (`HeadDriver.java:369`) returns early unless `retargets(strokeDeg)`
  — i.e. unless the stroke is 35 degrees or more. **Below 35 no bell profile is opened, so the
  `2/PI` factor never applies.**
- `MinerStateMachine.SWEEP_MAX_STROKE_DEG = 50f` (`MinerStateMachine.java:30`). `sweepStepSpeed`
  (`:944`) caps the cruise to `min(sweep-speed, max-turn-speed)` **only when `turn > 50`**. Below
  50 the cruise is `cfg.sweepSpeed.get()`, uncapped — which is what `sweep-speed`'s own
  description has always meant by "Not limited by max-turn-speed."
- `HeadDriver.retargetStep` (`HeadDriver.java:408-411`) with no stroke in flight returns
  `cruiseDegPerSec * dtSec` — the constant rate, nothing else.

`hopDeg(3.0)` = **16.26 degrees**, and 16.26 < 35 < 50. So for the motion this feature actually
spends against, **the head travels `sweep-speed / 20` = 25 degrees per tick**, and the free band
at a three-block stand-off is `25 − 16.26` = **8.7 degrees**. Draft 1's numbers, with the reason
it never gave.

`AimCostPolicy`'s own javadoc worked example agrees and always did: it back-solves to
`degPerTick = 45.3`, which is `900/20` at the sweep speed that session ran — the flat rate, with
neither the cap nor the `2/PI`. The calibration prose and `headDegPerTick` disagree by 4.4x
because they describe two different motions. Reconciling them is separate work and is
deliberately not attempted here.

### The constraint to state

```
budgetDeg <= min( SweepRetargetPolicy.MIN_STROKE_DEG - hopDeg(dist),   // 35 - 16.26 = 18.7
                  sweepSpeed / 20                    - hopDeg(dist) )  // 25 - 16.26 =  8.7
```

The first term keeps the turn under the threshold that would open a bell — a bell SLOWS the head
by `2/PI`, so crossing it is what would actually cost throughput. The second keeps the turn
inside one tick of travel, so `floorTicksPerBlock` stays at 1 and a one-shot block still costs one
tick. At a three-block stand-off the second binds, at **8.7 degrees**.

**What ships.** `drift-bias` defaults to **0.0** all the same. The band is real; it has simply
never been MEASURED in the field, and this spec's arithmetic for it has now been wrong on paper
twice. Shipping a computed default off a third derivation nobody has checked against a session is
the mistake this section exists to stop repeating. The knob is in degrees of extra head travel per
block, its description states the real mechanism and the real thresholds, and an operator opts in
with BPS-against-ceiling in front of them.

`AimCostPolicyTest` pins the inequalities rather than the rate: that `hopDeg(3.0)` stays under
`MIN_STROKE_DEG`, that `sweepSpeed/20 - hopDeg(3.0)` is 8.7, and that the shipped
`DEFAULT_BIAS_DEG` is inside that band. Move the threshold or the `sweep-speed` default and they
go red.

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

The drift is bounded to **0..`drift-leftover`**, and `drift-leftover` is a setting
with a hard ceiling of 3 and a **default of 0**. Three, because a leftover the
miner can still see from the layer below is one it collects on the way past; a
larger one is not chaos but a second pass. Zero by default, because that walk back
is the single cost in this design the free angular budget does not cover — and an
unbounded cost has no business shipping on while the bounded one ships inert.
`DriftFieldTest.a_leftover_bound_of_zero_is_the_old_behaviour` proves 0 reproduces
the planed-flat layers exactly, so the off state costs no second branch.

## Testing

- **`DriftFieldTest`** (pure) — the property that matters is boundedness: over a
  long run the output never exceeds its configured bound, so the budget cannot be
  breached by an unlucky draw. Plus mean reversion, that the correlation time is
  the one configured (successive samples correlate over minutes and decorrelate
  beyond), and that two seeds diverge.
- **Three budget tests on `AimCostPolicy`** — they assert the INEQUALITIES the free
  band rests on rather than a rate, since a rate is what has been mis-derived twice:
  that `hopDeg(3.0)` stays under `SweepRetargetPolicy.MIN_STROKE_DEG`, so a face hop
  never opens a bell; that `sweepSpeed/20 - hopDeg(3.0)` is 8.7 degrees, so a change
  to the `sweep-speed` default fails loudly; and that the shipped `DEFAULT_BIAS_DEG`
  sits inside that band. Their group javadoc records that `headDegPerTick` is the
  wrong function here and why, so the next reader repeats neither mistake.
- Regression: `RotationJitterTest`, `AimCostPolicyTest`, `LayerDwellPolicyTest`,
  `DescentDepthPolicyTest` and the sweep suites stay green.
- Measurement in the field: BPS against the computed cap must not move. If it
  does, the budget is mis-set and the ceiling test did not model the real
  stand-off — stratify on one-shot rate before believing any delta, since that
  rate has faked a 46% regression before.

## Risks

- **The free band is narrower than it looks at close range.** The 8.7 degrees of
  the corrected budget section assume a three-block stand-off. At two blocks
  `hopDeg` is 22.6 and the headroom is 2.4 degrees; at one block the hop alone is
  36.9 and there is no headroom at all. The budget is a fixed degree count, not a
  fraction of the band, so this is a real exposure and the reason the shipped
  default is 0 rather than something tuned for three blocks. The mitigation is that
  the diagnostics already report BPS against the cap, which makes it visible in one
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
