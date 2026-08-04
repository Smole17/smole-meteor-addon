# SuperMiner: a turn has to pay for itself

**Date:** 2026-08-04
**Status:** design approved, not yet implemented
**Mode:** free Sweep (no fixed area). Area mode is untouched.

## The report

> «Одержимость выкопать идеально все блоки. Если невыгодно поворачиваться условно
> на 60° за 2-3 блоками или вообще 1, то лучше не поворачиваться, а копать массив
> блоков дальше. Должен быть такой хаотик, который и отделяет настоящего игрока от
> модуля.»

Two things are being asked for, and they are one mechanism: stop paying a large head
turn for a small harvest, and do not let the rule that decides it have a measurable
boundary.

## Why it happens today

`SweepPassPolicy` already scores a pass exactly the right way:

```
value = harvest / (turn + REAIM_COST_DEG)      // blocks per degree
```

That metric is **comparative**. It ranks the options against each other and takes the
best one — including when the best one is worthless. There is no absolute floor
anywhere, so "one block, 55° away" wins whenever it is the only thing in the pool.

The pool empties like that constantly and by design: the sweep plus the creep bore
through the face in front, and the moment the front is gone the only candidates left
are the side mass. Worse, that case does not even reach the scoring — `pick` finds
nothing inside the stroke cap, falls through to `reAim`, and `reAim` is an
unconditional smallest-turn pick with no notion of worth at all. That fallback is
where most of the reported behaviour comes from.

## Design

### 1. A worth veto in `SweepPassPolicy`

#### Why the ranking metric cannot express the rule

The obvious move — an absolute floor on the existing `value` — does not work, and the
arithmetic says so plainly. With a linear turn cost, "blocks per degree" orders the
cases the opposite way round from the requirement:

| case | `harvest / (turn + 15)` | required |
|---|---|---|
| 1 block at 60° | 0.013 | refuse |
| 3 blocks at 60° | 0.040 | refuse |
| 1 block at 20° | 0.029 | mine it |

Any per-degree measure rates `3 @ 60°` **above** `1 @ 20°`, and by pure throughput it
is right to: 25 units of cost per block against 35. So no single floor on that metric
separates them — wherever `1 @ 20°` passes, `3 @ 60°` passes too.

The objection to the wide turn is not about throughput. It is that a big head swing
reads as a machine. That is a cost the ranking metric does not model, and should not:
the metric earns the ~20 BPS lawnmower and must not be disturbed.

#### The shape

**The ranking is untouched.** `pick` keeps scoring by `harvest / (turn +
REAIM_COST_DEG)` with the direction bonus and the weights, so the lawnmower behaves
exactly as it does today.

**The veto is a separate, superlinear test**, applied to the winner after it is chosen:

```java
worth = harvest / (turnDeg * turnDeg / TURN_COST_SCALE + REAIM_COST_DEG)
refuse when worth < minValue
```

`TURN_COST_SCALE = 50`. A squared turn cost is the modelling claim: a wide swing costs
more than proportionally, in ticks the crosshair breaks nothing and in how it looks.

**Base floor: `MIN_TURN_VALUE = 0.038`.** What that buys, exactly:

| case | worth | outcome |
|---|---|---|
| 1 block at 15° | 0.051 | mine it |
| 1 block at 20° | 0.044 | mine it |
| 1 block at 25° | 0.036 | refuse |
| 2 blocks at 45° | 0.036 | refuse |
| 3 blocks at 60° | 0.035 | refuse |
| 4 blocks at 45° | 0.072 | mine it |
| 4 blocks at 60° | 0.046 | mine it |

So a lone block is followed out to about 23°, a wide swing needs real mass behind it,
and the dense-face passes that earn the throughput are untouched.

Applied at both entry points, since a refusal must not simply fall through to the
other:

- `pick(...)` — veto the winner; return `null` rather than the best of a bad field.
- `reAim(...)` — veto the nearest. **This is the branch that produces the reported
  behaviour**: `pick` is already bounded by `SWEEP_MAX_STROKE_DEG = 50`, so a 60° turn
  can only ever come from `reAim`, which today has no cap and no worth test at all.

The veto measures the **unweighted** harvest, even in `pick`, where the ranking keeps
the caller's `Weigher`. The two are asking different questions. "Which of these passes
is better" is what the weight answers, and it stays there, so a corridor still opens
first. "Is this swing worth making at all" is not a question about which block: a swing
for one block is a swing for one block whatever level it sits at. Letting
`PREFERRED_WEIGHT` into the veto would double a single body-level block to 2.0 and
follow the head out to 43° rather than the 23° the floor is sized for, and fly a 50°
stroke for two of them every time — the exact complaint this feature exists to answer.
`reAim` uses `UNIFORM` throughout and so was never affected.

Existing overloads stay and delegate with `minValue = 0`, so every current
`SweepPassPolicyTest` case keeps asserting exactly what it asserts now.

The test is `worth < floor → refuse`, so a value sitting exactly on the floor is
flown.

Constants, not settings — per the 2026-08-03 decision that collapsed 39 knobs.

### 2. What a refusal does

A refusal must NOT land on the existing `aim == null` branch of `tickSweepMining`
(MinerStateMachine.java:1223), which releases the camera and stands still. That is the
frozen-head behaviour, and routing a deliberate decision into it would read as the bot
locking up.

A refusal is the same event as straggler abandonment, and that path already exists and
is proven (MinerStateMachine.java:728-752):

1. `selector.excludeWalkCluster(refused)` — so the walk-target scan does not
   immediately nominate the cluster we just judged not worth it;
2. `wedgeEscape.arm(WEDGE_ESCAPE_TICKS)` — bars MINING for ~1 s;
3. `targetBlock = null; setState(WALKING); tickWalking();`

Step 2 is not optional. `mineBeatsWalk` reads the aim/reachability pools, which
`excludeWalkCluster` never touches, so without the latch the very next line hands
straight back to MINING and the state flaps. Every previous escape in this file failed
in exactly that way; see `WedgeEscapeLatch`.

**Out of scope of the refusal**, and deliberately so — these outrank the pass pick and
are near-zero-turn by construction, so they are never "turning 60° for one block":

- the own-column dig while `descendNow()` holds — the block under the feet;
- the pinned passage (`pinTargetId`) — the block the body is pressed against;
- front-drill — the block dead ahead the wide glide would skip over.

### 3. The jitter

A hard threshold creates a new signature: a bot that refuses at exactly 0.038 every
time is as measurable as one that cleans out every block. So the floor is drawn per
pass pick:

```
floor = MIN_TURN_VALUE * (1 + r),  r ∈ [-JITTER, +JITTER],  JITTER = 0.25
```

`JITTER = 0.25`, not more, and the reason is in the table above: the interesting cases
sit within about 15% of each other (`1 @ 20°` at 0.044 against `3 @ 60°` at 0.035), so
a wider spread would not add chaos — it would wash the rule out and leave the decision
to the die. At 0.25 the floor ranges 0.029–0.048.

State the consequence honestly: the extremes are decided and everything inside the
veto's discriminating range is genuinely probabilistic. `4 @ 45°` (0.072) is always
mined and `1 @ 60°` (0.0115) is always refused, but `1 @ 20°` (0.0435) is mined ~79% of
the time, `4 @ 60°` (0.0460) ~92%, `1 @ 25°` (0.0364) ~41%, `3 @ 60°` (0.0345) ~32%.
That band is not only "the genuinely marginal cases" — it is most of the range the veto
actually discriminates over, and a coin is being tossed across all of it. That is the
intended trade, not a side effect: a dense pass is still always flown and a far lone
straggler still always left, and between those two the same face is worked differently
on different visits, which is what a boundary nobody can measure costs.

Drawn **once per fresh pick**, not per tick — a per-tick draw would flip the decision
inside a single pass and produce a stutter, which is the opposite of the goal.

The draw happens at the call site, from a `Random` the state machine owns.
`SweepPassPolicy` stays pure and deterministic, so it remains testable by value; the
jitter arithmetic lives in a small pure `TurnWorthPolicy` so its bounds are testable
too.

### 4. Diagnostics

One counter in the per-second line, beside `front` and `reseed`:

```
turn <refusals>/<rescued>
```

How many passes were refused as not worth turning this window, and how many `pick`
vetoed that the wider fallback re-aim then rescued (so nothing was abandoned). Without
the first, "the bot now leaves blocks behind" and "the rule never fires" are the same
line; without the second, a floor too high for the `pick` path alone still reads
`turn 0`.

## Testing

`SweepPassPolicyTest` gains:

- a lone block at 60° is refused by `reAim` — the reported case, in the branch it
  actually comes from;
- a lone block at 20° is taken by `reAim` — the guard against the veto becoming "never
  finish anything";
- four collinear blocks out to 45° are still flown by `pick` — the regression guard
  for BPS, since a wide turn that genuinely pays must still happen;
- three blocks at 60° are refused — the case that separates this design from a plain
  ratio floor, and the one that would silently regress if anyone "simplified" the
  squared cost back to linear;
- a floor of `0` reproduces today's behaviour exactly, on both entry points.

Every case passes an explicit floor. The jitter is not in this class, so the tests
stay deterministic.

`TurnWorthPolicyTest` covers the jitter bounds: `r = 0` gives the base, the extremes
give base ± 25%, and the draw is clamped so no random source can produce a negative
floor.

`TurnWorthPolicyTest` covers the jitter bounds and that `r = 0` is the base value.

## The cost, stated plainly

On a sparse mine the miner will walk more and mine less. That is the requested
behaviour, not a side effect; how far it walks is already bounded by `mineBeatsWalk`
and the crumb-stop. If it proves too eager to walk, `MIN_PASS_VALUE` is the one number
to turn.

## Related

- `superminer-design-priority` — balance BPS and human behaviour; not mining out the
  whole mine; no spins, no crumb-grinding.
- `2026-08-03-superminer-movement-aim-overhaul-design.md` — established "score a sweep
  pass by harvest, not reach", which this completes with an absolute floor.
