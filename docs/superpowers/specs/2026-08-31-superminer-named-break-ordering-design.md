# SuperMiner — one breaker, aimed in the right frame, ordered after the rotation — 2026-08-31

## What we are building

The goal is a **stable 20 BPS while mining** — one block per tick, which is the
ceiling `AimCostPolicy.floorTicksPerBlock` computes as `20 / max(breakTicks,
hop/degPerTick)`. The named break (`packet-break`) already exists and already
sends `startDestroyBlock` at a block the sweep chose rather than waiting for the
crosshair to glide onto it (`PositionBreaker.java:227`). It does not reach the
ceiling, and this design fixes the three reasons it does not.

None of the three is the break rate itself. All three are about *which tick the
break lands in* and *what the server believes the head was doing when it did*:

| Reason | Today | After |
|---|---|---|
| the aim gates measure the wrong head | `offAxisDeg`/`headTravel` read `mc.player.getViewVector`, which in Silent is the human's camera | both read the aim frame via `ServerAim` |
| two breakers fight for one tick | the vanilla crosshair break and the named break both run; the named one stands down — 1091 refusals in 1604 mining ticks | one breaker per tick, arbitrated before either fires |
| the dig packet precedes the rotation | the break drives on `TickEvent.Pre`, `sendPosition` runs later in the same tick | the break drains on `SendMovementPacketsEvent.Post`, after the rotation is on the wire |

A fourth change was specified here and then dropped before implementation — the
body holding still across a retarget stroke. See *Body freeze on the retarget
stroke*, below, for what it was and why it is superseded.

## Constraints

- **No second block in a movement tick.** Grim's `MultiBreak` keys on exactly
  that. The 1091-refusal problem is solved by removing the *second breaker*, not
  by allowing the second break. `multi-break` — the setting that allowed it —
  becomes meaningless and is removed.
- **Blocks the tool grinds keep going through the crosshair.** Raising *that*
  cadence is what an anticheat's fast-break check is for. Only one-shot blocks
  take the named path, exactly as `packet-break` ships today.
- **Rotation, keys and position must still reconstruct into the same movement.**
  `ServerboundPlayerInputPacket` ships the raw key presses separately from the
  position. Anything that stops the body must stop it by releasing the key, never
  by zeroing velocity under a still-pressed key.
- **No copied vanilla method bodies.** `LocalPlayer.sendPosition` stays
  redirected, not reimplemented — see *The ordering hook* for why the
  `@Overwrite` that was originally asked for is not needed to get the ordering.
- **`Client` mode and non-Sweep modes do not change.** Everything here is scoped
  to `mineMode == Sweep && packetBreak`.

## Architecture

The tick, as it actually runs (verified against `Minecraft.tick` and Meteor's
`ClientPlayerEntityMixin:170-187`):

```
1. TickEvent.Pre
     MinerStateMachine.driveBreakGate
       ├─ PositionBreaker.offer()  -> eligibility -> queue slot (pos, face)
       └─ vanilla key  = keyDown && !namedQueued        <- the arbiter
2. Minecraft.handleBlockBreaking
     vanilla crosshair break, only if the key was left down
3. ClientLevel.tickEntities -> LocalPlayer.tick -> sendPosition
     rotation packet leaves, carrying ServerAim's angle
   SendMovementPacketsEvent.Post
     PositionBreaker.drain()  -> aim check against the sent angle -> startDestroyBlock
```

The decision at step 1 precedes both breakers, which is what makes the arbiter
honest. The send at step 3 follows the rotation, which is what makes the dig
packet legible to the server.

## The aim frame

`PositionBreaker` has three reads of "where is the head". One is right and two
are wrong:

```
:191  onScreen()     ServerAim.yaw(mc.player.getYRot()), ServerAim.pitch(...)   correct
:206  offAxisDeg()   mc.player.getViewVector(1.0f)                              wrong
:213  headTravel()   mc.player.getViewVector(1.0f)                              wrong
```

In Silent nothing writes the player, so `getViewVector` returns where the human
left the camera. The 28° cone gate and the 2°/tick settle gate — the two gates
that decide whether a named break is plausible — are therefore refusing on the
human's head, not the miner's aim. These are the last two reads in
`feature/superminer/runtime/` still in the player frame; the other twenty-five
already go through `ServerAim`. Same class of gap as `1f91ca5` closed in the
pathfinder.

**Change.** A new pure `AimFrame.viewVector(yaw, pitch)` returns the unit view
vector for an angle pair. `offAxisDeg` builds its view from
`ServerAim.yaw/pitch`; `headTravel` compares two consecutive *aim* vectors
rather than two camera vectors.

`AimFrame` is pure and unit-tested. `ServerAim.yaw(fallback)` already returns the
player's angle when inactive, so Client mode is byte-identical.

## One breaker per tick

`driveBreakGate` (`MinerStateMachine.java:1064`) computes `keyDown` at `:1085`
and only then calls `positionBreaker.offer(...)` at `:1103`. The two are
independent today, which is why both can fire and why `PositionBreakPolicy`
needs `vanillaBreaksThisTick` and `sameAsVanillaTarget` to stand the named break
down.

**Change.** `offer()` stops sending; its return type goes from `void` to
`boolean`, true when it queued. `keyDown` gains `&& !namedQueued`, which means
the `offer()` call moves from `:1103` to above the `keyDown` computation at
`:1085`. A new pure `BreakerArbiterPolicy` holds the decision so it is testable
away from `Minecraft`:

```
arbitrate(namedEligible, vanillaWouldBreak) -> NAMED | VANILLA | NEITHER
```

The named path gets first refusal; anything it declines still falls to the
crosshair, so no tick is lost to the arbitration itself.

`vanillaBreaksThisTick`, `sameAsVanillaTarget` and `multiBreak` leave
`PositionBreakPolicy.Facts` along with their `with*` builders. The `multi-break`
setting (`MinerSettings.java:192`) is removed: with one breaker there is never a
vanilla break to share a tick with.

Removing those three is what makes the reorder possible, and the dependency runs
only one way. `offer()`'s last parameter today is `vanillaTarget`, derived from
`keyDown` — so as long as the named path had to know what vanilla was about to
do, it could not run before `keyDown` existed. With the three facts gone the
parameter goes too, and `offer()` no longer depends on anything computed at
`:1085`.

## The ordering hook

`SendMovementPacketsEvent.Post` is posted from Meteor's
`ClientPlayerEntityMixin:180`, injected at `@At("TAIL")` of the method that
sends the movement packets. That is precisely "the rotation is on the wire", and
subscribing to it costs no new mixin, leaves the existing `@Redirect` and
Meteor's own injections untouched, and adds no vanilla body to keep in sync
across 26.x.

An `@Overwrite` of `sendPosition` would buy one thing this does not: a
*guarantee* that an angle leaves every tick even when the delta is below
vanilla's threshold. That guarantee is not needed here, because the angle being
sent is the glide's own angle and it changes every tick while the head moves.
If a future need for the guarantee appears, this design does not stand in its way.

**Change.** `PositionBreaker` gains a one-slot queue and a `drain()` called from
a new `@EventHandler onSendMovementPackets(SendMovementPacketsEvent.Post)` in
`SuperMiner`. The slot holds at most one `(pos, face)` and is cleared every
drain and on `reset()`/`shutdown()`.

**The aim check moves into `drain()`.** Cone, on-screen and settle are evaluated
against the angle that was just published, not against the angle from the start
of the tick — the check and the send become the same moment, and the thing being
checked is the thing the server will judge. Eligibility that does not depend on
the angle (wanted, reach, one-shot, paused, latched, grind in flight, grind
cooling, rate) stays in `offer()`, because the arbiter at step 1 needs it.

The cost is stated plainly: a target that passes eligibility but fails the aim
check at drain time leaves the tick empty, because vanilla has already stood
down. With the frame fixed this should be rare, and `pbSkipCone`/`pbSkipSettle`
measure exactly how rare.

## Body freeze on the retarget stroke — SUPERSEDED 2026-08-31

> **This section is no longer implemented.** After the spec was approved, the operator added a
> requirement it does not contain: movement must be chaotic and unpredictable. A body that stops
> on a fixed 35° threshold, every time, in the same way, is the most repeatable signature in the
> module — the opposite of that requirement. Task 4 of the plan was dropped before dispatch and
> nothing here was built. The section stands as written below so the reasoning survives; chaotic
> movement gets its own spec, scoped to the body's route and gait and to block selection.


`HeadDriver` already knows when the head is crossing to a *new* target rather
than following a chain of adjacent ones: `strokeStartMs`/`strokeEndMs`
(`HeadDriver.java:98`), opened by `beginRetarget` when
`SweepRetargetPolicy.retargets(strokeDeg)`. Chains of neighbouring blocks never
open a stroke, so the body keeps moving through ordinary sweeping and only stops
for the long crossings — which are the ones where the aim point travels far
enough for the eye's own motion to matter.

`HeadDriver` gains `strokeActive(now)`. A new pure `BodyFreezePolicy` decides
from `(strokeActive, state, mineMode)` whether the body is held this tick.

**Position.** Movement keys are written from twelve sites across `Walker` and
`MinerStateMachine`, so the hold is applied once at the end of
`SuperMiner.onTick` — after every one of those writes — by releasing
`keyUp`/`keyDown`/`keyLeft`/`keyRight`/`keySprint`.

Not `setDeltaMovement(0, dy, 0)`: the input packet ships the key presses
separately from the position, so a zeroed velocity under a pressed key makes the
server's reconstruction disagree with the positions it receives — the exact
failure `LocalPlayerMixin`'s MoveFix javadoc exists to avoid. A released key is
honest in both packets; the body coasts to a stop on friction in two or three
ticks.

**Body angle.** `yBodyRot`/`yBodyRotO` are held at their stroke-start value.
This is cosmetic and is documented as such: `yBodyRot` is set in
`LivingEntity.tickHeadTurn` for rendering and never reaches the server, which
receives only head yaw/pitch in `ServerboundMovePlayerPacket` and keys in
`ServerboundPlayerInputPacket`. The decoupling that *is* on the wire is MoveFix,
which already ships. It is included because it is nearly free and because a body
that visibly snaps with the head is worth not having in third person.

## Testing

New pure classes, each unit-tested in `src/test/java/ru/smole/addon/feature/superminer/`:

- **`AimFrameTest`** — `viewVector` against known angles; and the property the bug
  turned on: with `ServerAim` active and the player's own rotation elsewhere, the
  vector follows the published aim, not the player.
- **`BreakerArbiterPolicyTest`** — named wins when eligible; vanilla takes what
  the named path declines; never both; neither when neither is eligible.

Regression on existing suites, which must stay green with the removed fields
gone: `PositionBreakPolicyTest`, `BreakAimConePolicyTest`, `BreakSettlePolicyTest`,
`FastBreakCooldownPolicyTest`, `BreakRateLimiterTest`, `SweepRetargetPolicy` and
`RotationController` tests.

Measurement, from the existing diagnostics line: BPS against the computed cap,
plus the pb census. Two counters are added — `pbQueued` (step 1) against
`pbFired` (step 3), whose gap is the cost of moving the aim check to drain time;
and `vanillaStoodDown`, counted only on the ticks where the crosshair had a
breakable block and the arbiter handed the tick to the named path — so it is
`pbQueued` minus the ticks vanilla had nothing to break anyway.

## Risks

- **The empty tick.** Eligibility passes at step 1, the aim check fails at step 3,
  vanilla has already stood down. Bounded by the frame fix and measured by
  `pbQueued − pbFired`. If the gap is material, the fallback is to run the aim
  check in `offer()` as a predictor as well, and only stand vanilla down when both
  agree.
- **Rate limiter headroom.** `BreakRateLimiter` allows 50 breaks per 40-tick
  window — 25 BPS. Sustained 20 BPS is 40 per window, 80% of budget. It will not
  cap the target, but it leaves little room, and `pbSkipRate` should be watched.
- **Subscriber order on `Post`.** Other Meteor modules subscribe to the same
  event. The dig packet needs only to follow the rotation packet, which it does
  regardless of order among subscribers, so this is a nuisance rather than a
  correctness risk. If it ever matters, approach C from the design discussion —
  our own `@Inject(at = TAIL)` with our own priority — is the escape hatch.
- **This does not touch the airborne penalty.** Measured 1.036 breaks per mining
  tick on the ground against 0.43 airborne; the split is vanilla
  (`BreakTiming.classify` divides progress by five off the ground). Everything
  here raises the share of ticks that mine at all. If 20 BPS is still not stable
  afterwards, the next lever is time spent grounded, not the rate of hits.
