# SuperMiner: the five ticks vanilla owes itself after every break — design

Date: 2026-08-17
Status: implemented (census, the gate fix, and the tremor hold §4a); two findings left un-acted-on
Scope: one accessor mixin, two new pure policies (`BreakDelayPolicy`, `GrindHoldPolicy`), one
new `BreakBlocker` value, the `keyAttack` write and the tremor scale in
`MinerStateMachine`, and three counters on the diagnostics line. No change to any selector, to either turn veto, to the walk, or to
the non-Sweep modes.

Reported 2026-08-17: «SuperMiner копает с кам эфф4 киркой лазуритные угольные и алмазные
блоки. попробуй улучшить это, он копает с Sweep модом не моментальные блоки», with a 45-second
`[SM diag]` transcript at 1.0–2.0 BPS.

---

## 1. Where the second actually goes

Read out of 26.2 `MultiPlayerGameMode` and `Minecraft` bytecode, not guessed:

```
continueDestroyBlock(pos, dir):                     // once a tick, while the key is down
    ensureHasSentCarriedItem();
    if (destroyDelay > 0) { --destroyDelay; return true; }          // (A)
    ...
    if (sameDestroyTarget(pos)) {
        destroyProgress += ...;
        if (destroyProgress >= 1) { destroyBlock(pos); destroyProgress = 0; destroyDelay = 5; }
    } else return startDestroyBlock(pos, dir);                       // resets destroyProgress

Minecraft.continueAttack(leftClick):
    if (missTime > 0 || player.isUsingItem()) return;
    if (leftClick && hitResult is BLOCK) gameMode.continueDestroyBlock(...);
    else gameMode.stopDestroyBlock();                                // (B)

stopDestroyBlock():
    if (isDestroying) { send(ABORT_DESTROY_BLOCK, destroyBlockPos); destroyProgress = 0; ... }
```

**(A) Five dead ticks after every survival break.** Nothing can take damage during them,
wherever the crosshair points. **(B) One released tick throws the whole break away** — on
`destroyBlockPos`, the block being broken, not the one under the crosshair.

Both are structurally invisible on the mine Sweep was tuned on. An instant block never
reaches the accumulating branch: `continueDestroyBlock` sees a new position, delegates to
`startDestroyBlock`, and that breaks it outright without stamping `destroyDelay`. And a
break that never spans two ticks has no progress for (B) to destroy. **The ~20 BPS lawnmower
pays neither, which is exactly why nothing in the module ever looked at either.**

On a mine the tool grinds they are the dominant terms. A stone pickaxe with Efficiency IV is
speed 21:

| block | hardness | tier ok | break ticks | + window | ceiling |
|---|---|---|---|---|---|
| lapis | 3.0 | yes | 5 | 10 | 2.0 BPS |
| coal | 5.0 | yes | 8 | 13 | 1.54 BPS |
| diamond | 5.0 | **no** (needs iron) | 24 | 29 | 0.69 BPS |

The reported 1.0–2.0 BPS is that table, mix-weighted, to within the window mean's own noise.
**The miner is not stalling; it is paying a cost no token on its line named.** That is the
finding, and it reframes the report: the ordering economy is not where the time goes.

## 2. The one thing that was recoverable, and why

The window only runs down while the attack key is **held on a block** — `continueAttack`
reaches `continueDestroyBlock` on no other path. So a tick spent with the key up during the
window does not shorten it: the five ticks are still owed afterwards, and the cycle stretches
one for one.

And inside the window the key may be held on **anything**. (A) returns before the method
looks at the position: no progress, no packet, no `startDestroyBlock`. So the three releases
that exist to stop vanilla breaking the wrong block — the whitelist, the floor the vertical
brakes are sparing, the step a carve is sparing — are, for those five ticks, guarding against
something that cannot happen, and charging a tick a piece for it. They fire during travel by
construction (the crosshair crosses floor and protected rim on its way to the next endpoint),
and travel is precisely what the window is spent on, so the overlap is not incidental — it is
where the two coincide most.

`BreakDelayPolicy.gateMayHold` is that licence, and `driveBreakGate` withholds those three
releases while it holds. The key then stays down through the window exactly as it does for a
player who never lets go of the mouse — same packets, same swing, no new signature.

**What the window does not excuse**, and why:

- `pause-mining-while-moving` — the operator asked for the key up. Not ours to trade for
  throughput.
- The attack latch — with `missTime` stamped, `continueAttack` returns *before*
  `continueDestroyBlock`, so holding buys no decrement and risks leaving the 10000-tick stamp
  in place. See `AttackLatchPolicy`.
- The dead-aim feed. `deadAim.tick` keeps receiving the raw facts, so a head parked on
  protected mass is written off on the same schedule as before. The window is at most five
  ticks and `DEAD_RUN_TICKS` is three: feeding it the *effective* releases instead would let a
  real park hide behind a cooling window every cycle.

## 3. `BreakBlocker.DELAY`, and where it ranks

The window's ticks were censused as `NONE` — "nothing is stopping progress" — for five ticks
out of every ten. A line that accounts for a whole second and still cannot say where it went
is worse than one that admits the gap, so the window gets a name: `dly`.

Last in the enum, because that is where vanilla tests it — after every term `continueAttack`
evaluates on the way in. And a tick that is **both** cooling and released is named by the
**release**: the window does not run down with the key up, so such a tick costs the release
*and* still owes the five, and calling it `dly` would report a mandated tick where a
recoverable one stands. `releaseOutranksTheWindow` pins that.

`dly` is therefore not a fault reading. Five per break is health. Its value is that the rest
of the line can now be read against a known constant instead of against a mystery.

## 4. `lost n/blocks` and `airbrk n`

The two holes the fix does **not** close, instrumented so the next decision is made on
numbers:

- **`lost <breaks>/<blocks>`** — breaks abandoned part-done, and the work that went with
  them. In blocks, because `destroyProgress` is already a fraction of one and ticks would
  need each block's own break time. Detected in `sampleBreakProgress`, once per tick for the
  same reason `measureHeadStep` is: `driveBreakGate` is reachable twice in a tick. An abort
  and a finished break are indistinguishable in vanilla's state — the field is zeroed for
  both — so the test is "the block is still standing", which is the same question
  `BreakDriver` asks to notice a break.
- **`airbrk <ticks>`** — ticks a break accumulated off the ground, where vanilla divides the
  progress by five. `air %` already counts airborne ticks, and on a one-shot mine that is all
  it needs to: `BreakTier.INSTANT` exists precisely because a block with a ground delta ≥ 5
  still falls in one tick in the air. A hop taken over a half-broken block is the case to
  watch, and it is a movement decision — the number has to exist before it is worth changing
  one.

## 4a. What the census then said, and the second fix

Measured the same day over 448 windows (~450s, 568 blocks, 8171 ticks) on the reported mine,
read straight out of the instance log:

| item | ticks | share |
|---|---|---|
| grinding that produced a block | ~3215 | 39% |
| **`dly` — vanilla's mandated window** | **2840** | **35%** |
| **grinding thrown away (`lost`: 240 breaks, 100 blocks)** | **~570** | **7%** |
| first tick of each break (no accumulation) | ~780 | 9.5% |
| gated (`xtgt` 203, `flr` 30, `wl` 19, `step` 8) | 260 | 3.2% |
| walking | 129 | 1.6% |
| slack / estimate error | ~380 | 4.7% |

`dly` came to **2840 against the 2838 owed** — the window is now served to the tick, so §2
did its job and nothing is left there. What the new counter found instead is bigger: **100
blocks' worth of grinding thrown away, 13% of everything paid for.**

Attributing the 240 aborts:

| condition | windows | aborts | lost |
|---|---|---|---|
| quiet — no flip, no walk, no gate, grounded | 213 | 64 (27%) | 30.3 blk |
| airborne at all | 123 | 107 (45%) | 38.1 blk |
| a gate fired | 123 | 83 (35%) | 34.6 blk |
| MINING↔WALKING flip | 65 | 65 (27%) | 21.5 blk |

...and by working distance:

| dist | aborts/window | BPS |
|---|---|---|
| **0–1.2** | **0.83** | **1.04** |
| 1.2–1.8 | 0.38 | 1.60 |
| 1.8–2.5 | 0.50 | 1.44 |
| 2.5+ | 0.49 | 1.53 |

The quiet windows are the diagnosis. Body still, target latched, `off` at 1–7 degrees, no gate
— and a half-done break gone anyway. The only thing that moves the crosshair there is the
humaniser, which is applied to the APPLIED head and deliberately kept out of
`serverYaw`/`serverPitch`, so no token on the line can see it. And point blank being the worst
band is its geometry: the scanner's aim points sit 0.05 inside a face, so at close range the ray
meets the target near-tangentially and two degrees decide which block it lands in — while
angular block WIDTH is largest there, which is why `SubCubeAimPolicy`'s half-width test sees
nothing wrong.

Hence `GrindHoldPolicy`: while vanilla holds progress on a committed target, the tremor drops to
`HELD_TREMOR_SCALE` (0.2, i.e. 0.72° of yaw). Gated on `AimCommitPolicy.commits` and on the
progress being non-zero, so a one-shot mine never satisfies either term and even a grind face
keeps the full tremor while travelling and through the whole post-break window — the ticks an
observer mostly sees and the ticks where an excursion is free. Not zero, because a perfectly
rigid head for the 24 ticks a wrong-tier diamond block takes is the tell the humaniser exists
to avoid.

Prediction to check on the next session, since this is the whole point of having the counter:
`lost` per window falls in the quiet windows and in the `dist < 1.2` band, `hd still` rises, and
BPS moves with it. The airborne (45%) and state-flip (27%) shares are the next two candidates
and are deliberately untouched until this one is measured alone.

## 4b. What the tremor hold measured, and the airborne gate it exposed

A/B on the same mine, 797 windows before (delay fix only) against 249 after:

| | before | after |
|---|---|---|
| mean BPS | 1.42 | 1.41 |
| aborts / window | 0.59 | 0.52 |
| `lost` as a share of blocks broken | 17.2% | 14.2% |
| `hd still` ticks / window | 4.4 | 5.8 |
| quiet windows: aborts / lost | 0.34 / 0.16 | 0.28 / 0.12 |
| `dist < 1.2`: aborts / lost | 0.87 / 0.39 | 0.75 / 0.30 |

The head is measurably steadier and the loss fell where §4a predicted it would — hardest in
the quiet windows and the near band. It is worth ~1.3% of throughput, which this comparison
cannot resolve against a mine pocket, and that is the honest reading: **the tremor was a real
but minority share of the aborts.**

Two things the pooled data then killed:

**The near band is a consequence, not a cause.** Aborts run 0.83/window below 1.2 blocks
against 0.38 in the 1.2–1.8 band, and BPS 1.04 against 1.60 — but `dist` is sampled at each
break, and the creep closes on the face for as long as the block takes. Diamond-block windows
(0.80 BPS, wrong tier, 24 ticks) hold `dist < 1.2` in 40% of cases against lapis's 26%. The
near band is mostly "the miner is grinding a slow block", and there is no separate defect there.

**The ascent hop is not futile — its verdict is.** 186 hops across three sessions reported
`up 1`, which reads as a mechanism that never works; the same windows ended a block HIGHER 72%
of the time, none lower, against 0.2% of windows without a hop. So the climb works and the
counter does not.

Tracing that gave the cause of a third of all aborts, in one boolean:

1. A hop puts the feet off the ground for ~8 ticks.
2. Inside active MINING, the straggler-abandonment check asks
   `selector.findBestReachableBlock()` — the airborne-gated overload, which counts nothing
   as reachable off the ground unless the tool one-shots it.
3. On a mine the tool grinds that is "nothing is reachable" for the whole flight;
   `mineBeatsWalk` says walk, and `STRAGGLER_ABANDON_TICKS` is 5 against 8 airborne ticks, so
   the face is abandoned mid-hop every time.
4. `exitState(MINING)` releases the attack key — `stopDestroyBlock` throws the part-done break
   away — and cancels the arc, so `HopArc` never reaches `LANDED`.
5. `attempts` therefore never resets, reaches `MAX_HOP_ATTEMPTS`, and
   `ascent.hopWrittenOff()` writes off a column the body had just climbed.

`shouldReturn` already passes `false` to that overload, with the comment "an already-active
MINING state must survive airborne blips, or every hop would release LMB and reset progress".
The straggler check and `onTurnRefused`'s mine-vs-walk were added later and did not. Both now
pass `false`; the MINING ENTRY paths keep `true`, which is where the gate belongs — it exists
to stop a jump-and-swing loop on entry, not to re-decide a state already running.

Note what the change does not relax: reachability itself. With no candidates at all,
`findBestReachableBlock(false)` still returns null and the gate fires exactly as before. Only
the tool-speed-while-airborne term is gone.

Predictions, to be read off the next session rather than argued: hop windows stop showing
`W`/`flips`, `asc up` starts counting climbs, and `lost` falls by roughly the hop share —
112 of 240 aborts and 43 of 259 blocks were in hop windows.

## 4c. The airborne gate, measured — and the take-off deferral it justified

2296 windows before against 3435 after, both pure grind (`dly` at 99% of owed in each). **A
one-shot stretch had to be excluded from the "before" side and naming it matters more than the
comparison does:** 359 windows at 15:10 ran 8.27 BPS with `dly` at 11% of owed and `cmt` 4.5 —
a mine, or a tool, that one-shots. Pooled in, it dragged the before-mean to 2.24 and made this
change look like a 40% regression. It is also the best evidence available that none of the
three changes here touches the lawnmower: on that stretch `commits` is false everywhere, so the
tremor hold and the take-off deferral never engage and `destroyDelay` is never stamped.

| | before | after |
|---|---|---|
| BPS | 1.40 | 1.43 |
| ticks/block | 14.57 | 14.24 |
| aborts / window | 0.517 | 0.495 |
| `lost` as a share of blocks | 14.3% | 12.7% |
| walking ticks | 2.72% | 0.85% |
| state flips / window | 0.32 | 0.04 |
| hops counted as climbs | 3 of 319 (1%) | 379 of 484 (78%) |
| hop windows: W / flips per window | 2.09 / 1.27 | 0.39 / 0.04 |

The targets are hit outright: the mid-flight abandonment is gone and the ascent can measure
itself again. Two numbers moved the wrong way, and they are the same fact — **the miner now
STAYS in MINING through the flight**, so it grinds while airborne instead of standing down:
`airbrk` per 1000 ticks 16.0 → 21.4, and hop-window aborts 0.80 → 0.90 against a session mean
of 0.495. Off the ground vanilla divides the progress by five, and the arc moves the eye 1.25
blocks in twelve ticks, which walks the crosshair off the target.

Hence the take-off deferral: `tickStepHop` refuses to leave the ground while
`vanillaProgressOn(targetBlock) > 0`. A deferral and not a refusal — attempts and the carve are
untouched, the carve's own deadline is 60 ticks, and the block is down within its break time —
so the climb still happens, one beat later, off a break that has already banked.

Where the remaining 2.6 ticks/block of waste sits after all three changes: `lost` 0.72,
gated 0.68 (mostly `xtgt`), airborne grinding 0.24, walking 0.12, and ~0.8 not yet attributed.

## 4d. Where the four changes landed

Same mine, all four sessions pure grind (`dly` 99% of owed in each):

| | baseline | +delay hold | +tremor hold | +airborne gate | +take-off deferral |
|---|---|---|---|---|---|
| BPS | — | 1.42 | 1.40 | 1.43 | **1.48** |
| ticks / block | — | — | 14.57 | 14.24 | **13.81** |
| `lost` share of blocks | — | 17.2% | 14.3% | 12.7% | **11.7%** |
| aborts / window | — | 0.59 | 0.517 | 0.495 | **0.480** |
| walking ticks | — | — | 2.72% | 0.85% | **0.40%** |
| state flips / window | — | — | 0.32 | 0.04 | **0.01** |
| hops counted as climbs | — | — | 1% | 78% | **82%** |
| hop-window `lost` / window | — | — | 0.27 | 0.31 | **0.17** |

Note the last session is nine minutes (452 windows, 671 blocks): the BPS difference alone is
~1.8 sigma and not worth defending on its own. What carries it is that every mechanism-level
number moved with it, and each in the place its fix predicted.

**The remaining 2.1 ticks/block, ranked:** `lost` 0.66, gated 0.52 (`xtgt` first, then `flr`),
unattributed ~0.66, airborne grinding 0.24, walking 0.06.

Attributing the 226 aborts that are left: airborne 44% (hop 18%, an unrequested fall 19%),
a fired gate 38%, quiet 21%, and `reseed` 32% — that last one is the most concentrated bucket
(68 windows, 72 aborts, BPS 1.20) and **it is a symptom marker, not a cause**: the re-seed
clears `sweepFaceValid`, the endpoint, the step speed and the front-drill latch, but never
`aimCommitId`, so it cannot drop a committed grind. It fires after eight break-less ticks, which
is what a window that lost its break looks like from the outside. Do not "fix the re-seed".

Two candidates left, both smaller and both about the body rather than the head: an unrequested
fall (19% of aborts) puts the eye through 1.25 blocks the same way the hop did, and the gate's
`xtgt` share is the crosshair crossing open air. And the largest lever on this mine is still not
in the code: the pickaxe is the wrong tier for diamond blocks, 24 ticks against the 7 an iron
one would take.

## 5. Two findings left alone, on purpose

**Passage-first outranks break time on a grind face.** `pick` ranks
`weight / (turn + REAIM + latch)` and the weigher is always
`isBodyLevel ? PREFERRED_WEIGHT : 1f`. On a grind face every pass harvests exactly its
endpoint — `harvest` refuses to count a block the tool cannot take in passing — so the ×2 is
no longer measuring a harvest that exists; it is a thumb on the scale. A body-level 8-tick
coal block beats a 5-tick lapis one at the same angle, `2/190 > 1/125`. Real mis-pricing, and
**not acted on**: with the operator's answer that everything gets mined, `Σ(bt + 5)` is
invariant under ordering, so the change would buy nothing measurable while risking the
corridor discipline the weight exists for. Recorded here so it is not re-derived a third time.

**The abort loss (B).** Its fix is upstream of the gate — do not let the crosshair leave a
half-broken block — and the candidate causes (the ±3.6° humaniser excursion, the creep
re-angling the body, a preemption by the own-column dig or the pin) want different answers.
`lost` is the measurement that picks between them. One fix at a time.

## 6. What this does not change

`Adaptive`/`Hold`/`Click`, every selector, both turn vetoes, `harvest`/`crossed`, the walk,
the ascent and descent governors, and the one-shot mine: with `destroyDelay` never stamped,
`cooling` is false on every tick and every branch here is the one that ran before.

## 7. Tests

`BreakDelayPolicyTest` — the five-tick constant; `cooling` is exactly `destroyDelay > 0`; the
licence never outlives the observation (a drift would hold the key into protected mass on a
tick vanilla acts on); `abandoned` needs the block to survive; lost work is the progress
fraction and never negative.

`BreakGatePolicyTest` — `postBreakWindowReportsDelay`, `releaseOutranksTheWindow`.

`MixinTargetNamesTest` — reflects the three accessor names against the real 26.2
`MultiPlayerGameMode`, verified to fail on a deliberately corrupted name before being trusted.

Verification: `./gradlew build`.
