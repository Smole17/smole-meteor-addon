# SuperMiner: an endpoint that has to be ground pays for the grinding — design

Date: 2026-08-17
Status: approved, implementing
Scope: Sweep target selection only — one new pure policy (`LatchCostPolicy`), one new
parameter on the two widest `SweepPassPolicy` overloads, three call sites in
`MinerStateMachine.tickSweepMining`. No change to `harvest`/`crossed`, to either turn-worth
veto, to front-drill, to the walk target, or to the non-Sweep modes.

Reported 2026-08-16: «SuperMiner при выборе блоков для вскопки не выделяет приоритет для
блоков, которые он может моментально вскопать с инструментом в руках. Если у него в руках
лопата железная Эфф3, с которой он моментально ломает песок и землю, то он с одним
приоритетом выберет гравий, который не ломается моментально.»

Reproduced in the code. It is one omission, in one expression, and it has a name: the pass
endpoint is the only block in the metric whose break time is free.

---

## 1. Where break time is already priced, and where it is not

Sweep ranks passes by `value = harvest / (turn + REAIM_COST_DEG)` (`SweepPassPolicy.pick`).
Break time enters that expression exactly once, on the **corridor**:
`harvest` refuses to count a crossed block the tool cannot take down in the single tick a
crossing gives it (`AimCommitPolicy.crossable(breakTicks)`, i.e. `breakTicks <= 1`,
`SweepPassPolicy.java:415`). That was added deliberately and it works.

The **endpoint** is exempt from that test, also deliberately, and the javadoc says why
(`SweepPassPolicy.java:355-357`): the endpoint is the one block the pass does not merely
cross — `AimCommitPolicy.commits` latches the head onto it and holds until it breaks,
however long that takes.

Both halves of that sentence are true, and only the first half reached the arithmetic. The
endpoint is exempt from the *count*, and it is also, silently, exempt from any *cost*. A
gravel endpoint and a sand endpoint are worth the same 1 and cost the same `turn + 15`,
while one of them parks the head for an extra tick and the other does not.

With an iron shovel Efficiency III (speed 16):

| block | hardness | progress/tick | `breakTicks` | crossable | endpoint cost today |
|---|---|---|---|---|---|
| sand, dirt | 0.5 | `16/(0.5·30)` = 1.07 | 1 | yes | `turn + 15` |
| gravel | 0.6 | `16/(0.6·30)` = 0.89 | 2 | **no** | `turn + 15` |

So the nearer block wins, and in the reported mine that is the gravel. The same omission
runs through `reAim` (`:316`) in a starker form: it takes the smallest screen angle in the
pool and has never looked at `breakTicks` at all.

Note what is **not** wrong. `Adaptive`/`Hold`/`Click` already charge break time —
`costBias = breakTicks * MINING_COEF + distSq * DISTANCE_COEF`
(`TargetSelector.java:489`) — and `TargetSelector`'s own comment on that line says the bias
"is NOT read in Sweep mode". This is a Sweep-only gap, and Sweep is the default mode.

## 2. What a latched tick is worth, in the units the metric already uses

The denominator of `pick` is degrees of *equivalent travel*, and the head travels at
`sweep-speed`. That makes the conversion arithmetic rather than a tuning choice:

```
degPerTick = sweep-speed / 20        // 25° at the default 500 °/s
```

An endpoint the pass cannot take in passing costs `breakTicks - 1` extra ticks of head
time — the arrival tick is the one a crossing would have given it anyway — so:

```
value = harvest / (turn + REAIM_COST_DEG + (breakTicks - 1) * degPerTick)
```

Deriving the constant from the live setting rather than freezing it means the charge stays
honest when `sweep-speed` is tuned: at 250 °/s a tick of grinding really is worth only 12.5°
of travel, and the ranking should say so.

**No cap on the charge, on purpose.** Stone under that shovel is ~150 ticks and earns
+3725°, which is worth nothing against anything else in reach — correct, that is what the
complaint is about at the extreme. Between two slow blocks the charges still order properly,
so "grind the gravel, not the stone" comes out of the same expression with no special case.

## 3. `LatchCostPolicy`

New pure class in `ru.smole.addon.feature.superminer`, beside `AimCommitPolicy` — the two
are the same fact from opposite sides: that one decides *whether the head must latch*, this
one *what the latch costs*.

```java
/** Degrees of equivalent travel one tick of latched head time is worth. */
public static float degPerTick(double sweepSpeedDegPerSec)

/** What an endpoint with this break time adds to a pass's cost, in degrees. */
public static float extraDeg(int breakTicks, float degPerTick)
```

- `breakTicks <= AimCommitPolicy.ONE_SHOT_TICKS` → `0f`. The threshold is **read from**
  `AimCommitPolicy`, never re-stated: "how many ticks a pass gives a block" is one fact and
  belongs in one place, and a copy that drifts prices passes the corridor is not counting.
- `breakTicks == 0` therefore also gives `0f`, and this one is safe rather than right. Zero
  does **not** mean "the scanner had no estimate": `BlockScanner` writes it when
  `breakDelta <= 0`, i.e. the held tool makes no progress at all, and `BreakTiming.classify`
  never returns it (its unbreakable answer is `MAX_BREAK_TICKS`). Charging zero therefore
  makes the one block the tool certainly cannot break the *cheapest endpoint in the pool*.
  It never gets the chance, because `TargetSelector` drops `breakDelta <= 0` from the aim
  pool before any of this is asked — a coupling this class depends on and must name. If that
  filter relaxes, zero becomes the maximum charge here, not the minimum. Agreeing with
  `crossable(0)` still matters for its own reason: disagree, and a block is dropped from the
  corridor count but charged for at the endpoint.
- otherwise `(breakTicks - ONE_SHOT_TICKS) * degPerTick`.

## 4. `SweepPassPolicy`

Two methods gain a trailing `float latchDegPerTick` — the seven-argument
`pick(pool, headYaw, headPitch, direction, maxStrokeDeg, weigher, minValue)` and the
five-argument `reAim(pool, headYaw, headPitch, direction, minValue)`. The narrower overloads
delegate with `0f`, which carries no charge, so every current call site and every existing
test stands unchanged. Note the limit of that claim: `0f` reproduces the previous *charge*
behaviour, not the previous behaviour outright — the `VALUE_EPS` repair below applies to
charged and uncharged callers alike.

**`pick`** — the charge goes into the ranking denominator and nowhere else:

```java
float latch = LatchCostPolicy.extraDeg(c.breakTicks(), latchDegPerTick);
float value  = h / (turn + REAIM_COST_DEG + latch);
```

- The stroke cap (`turn > maxStrokeDeg`) keeps testing the **raw** turn. That bound is how
  far the head may physically swing in one pass; a virtual cost has no business shortening
  it.
- The direction bonus and the tie-break tiers are untouched. An exact tie between a 1-tick
  and a 2-tick endpoint cannot occur while `latchDegPerTick > 0`.
- `VALUE_EPS` becomes **relative** rather than absolute. This is the one pre-existing line of
  `pick` the change touches, and §7 gives the measurement that forced it.
- The worth veto keeps measuring `turnWorth(crossed(...), bestTurn)` on the raw turn — see
  §5.

**`reAim`** — the winner becomes the cheapest, not the nearest:

```java
float cost = screenAngle(...) + LatchCostPolicy.extraDeg(c.breakTicks(), latchDegPerTick);
```

The chosen candidate's **raw** angle is what goes on to the veto, not its cost. This is the
one place the distinction is easy to get wrong and expensive to get wrong: see §5.

## 5. What deliberately does not learn about break time

**Neither turn-worth veto.** `MIN_TURN_VALUE` answers "is there anything over there worth
turning the head for at all", and its input is the unweighted `crossed()` count precisely
because that question is about mass *being there*, not about how long it takes. Feeding the
latch charge into it would make a solid face of gravel read as not worth turning for, and
the escape from a refused face is dear — a MINING ban plus a cluster exclusion — so the
miner would walk away from mass it can work perfectly well. This is the same exemption, for
the same reason, that keeps `PREFERRED_WEIGHT` out of the veto, and the class javadoc
already argues it for the crossability test.

The corollary in `reAim`: charging the veto the *cost* rather than the *angle* would move
the "follow a straggler out to about 23 degrees" boundary inward for slow blocks only —
a throughput charge silently deciding an abandonment question.

**And keeping the charge out of the veto's arithmetic is not enough**, which the whole-branch
review caught. The veto judges **the winner**, and the charge picks the winner. Take
`[slow(-5°), slow(-10°), slow(-15°), fast(+45°)]`: uncharged the winner is the slow block 5°
off and `turnWorth(1, 5°) = 0.0645` clears the floor, so the pass is flown. Charged, the slow
three collapse and the one-shot block at 45° wins the ranking — where `turnWorth(1, 45°) =
0.0180` refuses it, `reAim` picks the same block and refuses it again, and `onTurnRefused`
bans MINING and excludes the cluster. The miner walks off a face with three minable blocks in
front of it: exactly this section's stated failure, reached by the one route this section did
not consider. `grindFace` cannot intervene — the fast block is crossable.

So the exemption is restated as an invariant the code enforces rather than a rule it merely
obeys: **the charge may reorder passes; it may never turn an accepted swing into a refusal.**
On refusal the selector re-asks itself once with a zero charge, guarded on the charge being
non-zero so the recursion is one level deep, and refuses only if the pass the miner would
have flown anyway is also not worth flying. A second pool walk, on refusal ticks only.

**Both selectors need it, and `reAim` needs it more.** `reAim` selects by charged cost and
vetoes on the winner's raw angle, which is the same divergence in a smaller space — and it is
the branch a THIN face takes, where `pick` never runs at all (`MinerStateMachine` calls
`reAim` directly below `LOCAL_MASS_MIN` candidates). Two slow blocks at 5–10° with one
one-shot at 45° is enough: charged, the 45° is cheapest and refused; uncharged, the 5° wins
and clears the floor. Since a thin face is the endgame of every face the miner works, the
invariant is enforced in both methods or it is not enforced.

**`grindFace` needs no new exemption.** When nothing in the pool is crossable,
`MinerStateMachine` already zeroes the worth floor (`:1378`). The latch charge still applies
inside that pool and should: among gravel, stone and a slower thing, the ranking is now
right where before it was distance-only.

**Front-drill.** `FrontDrillPolicy` is a correctness rule — do not reach past the block
directly in front of the body — not a throughput rule. It claims the aim before the pass
logic and keeps taking the nearest low front block whatever its hardness.

**`harvest` / `crossed` / the spent-pass release / the walk target / the non-Sweep modes.**
Unchanged.

## 6. `MinerStateMachine.tickSweepMining`

One local, `float latchDeg = LatchCostPolicy.degPerTick(cfg.sweepSpeed.get())`, threaded to
three calls:

| line | call | why |
|---|---|---|
| `:1433` | `SweepPassPolicy.pick` | the dense-face pass |
| `:1455` | `SweepPassPolicy.reAim` | the thin-face / empty-sector turn |
| `:1611` | `SweepPassPolicy.reAim` in `onTurnRefused` | diagnostics must name the block the sweep would actually have taken, or the token points at the wrong one |

## 7. What this does to the reported case

Sand at 1 tick charges nothing; gravel at 2 ticks charges +25° at the default sweep speed.
For a pass that harvests only its own endpoint:

| gravel at | sand at | gravel cost | sand cost | picked |
|---|---|---|---|---|
| 2° | 10° | 42 | 25 | **sand** — today it picks the gravel |
| 2° | 25° | 42 | 40 | **sand**, barely |
| 2° | 40° | 42 | 55 | gravel |

The preference is economic, not absolute: sand wins while it is within ~25° of extra turn,
and past that eating the gravel under the crosshair really is the better trade. Once the
sand is gone, `anyCrossable` goes false, the worth floor zeroes, and the gravel is ground
out normally — nothing is stranded.

Two invariants worth stating because they are what makes this safe to ship:

- **A one-shot mine is untouched.** Every charge is identically zero, so the ranking is the
  one the ~20 BPS lawnmower was measured on — up to the `VALUE_EPS` repair below, which
  applies at every scale and is the only thing in this change that reaches an uncharged
  caller.
- **A uniformly slow mine is untouched.** Every charge is identically equal, so the ordering
  is unchanged; only the absolute values shrink.

The second invariant needed one repair to be true, found by the test written to assert it.
`VALUE_EPS` — the threshold under which `pick` calls two passes tied and falls to its
tie-breaks — was **absolute**, at `1e-4`, chosen when a pass value lived around `0.05`. A
uniform 36-tick face adds the same ~875° to every denominator, which leaves the ordering
intact but collapses the entire spread across the face to `4.4e-5`. Every pass then reads as
tied, and the last tie-break tier — *among equals take the longer pass* — sends the head to
the far end of a face it can only grind one block at a time. That is precisely the
nearest-first behaviour `a_slow_face_is_swept_nearest_first` exists to protect, undone by a
threshold that had stopped meaning what it was calibrated to mean.

So the threshold becomes **relative**: `VALUE_EPS * max(value, bestValue)` at `2e-3`, which
reproduces `1e-4` exactly at `0.05` and therefore moves nothing at the old scale. This is the
only pre-existing line of `pick` the change touches, and it is a repair the charge exposed
rather than one it required: an absolute epsilon on a quantity whose scale is now variable
was always going to read the wrong thing eventually.

The behaviour moves in exactly one situation: a mixed face. Which is the report.

## 8. Tests

New `LatchCostPolicyTest`:

- `degPerTick(500) == 25`, and it scales linearly with the setting.
- `extraDeg` is `0` at `breakTicks` 0 and 1, and `(n-1) * degPerTick` above that.
- The zero-tick case is asserted to agree with `AimCommitPolicy.crossable(0)`, so the two
  cannot drift apart silently.

`SweepPassPolicyTest` gains:

- **The report.** A 1-tick candidate at 10° beats a 2-tick candidate at 2° with the charge
  on — and the same pool with `latchDegPerTick = 0` picks the 2-tick one, pinning today's
  behaviour as the thing being changed rather than leaving the test to pass vacuously.
- **The 40° row of §7**: the near slow block wins once the fast one is far enough. The
  preference must be shown to be a trade, not a filter.
- **One-shot invariance**: a pool where every candidate is 1 tick ranks identically with the
  charge on and off.
- **Uniform-slow invariance**: same, with every candidate at 3 ticks.
- **`reAim` prefers the cheaper**: a 1-tick candidate slightly farther beats a 3-tick one
  nearer; with the charge at 0 the nearer one wins.
- **Both vetoes still measure the raw angle**: a lone slow straggler is refused at the same
  boundary as a lone fast one, in `pick` and in `reAim` alike.
- **The stroke cap still measures the raw turn**: a slow candidate inside `maxStrokeDeg`
  stays eligible however large its charge.

Verification: `./gradlew test`.
