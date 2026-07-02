# SuperMiner: Head-Turn Liveliness (Organic Glide Wander)

> Status: approved design (approach A), pending implementation plan.
> Baseline: current working tree on `feat/superminer-render-frame-rotation`.
> The render-frame rotation refactor (`RotationController`) is committed.

## Goal

When SuperMiner turns its head to a new mining target, the motion is a clean
eased bezier — visibly too smooth/robotic. Add a small **organic wander** during
the head-turn so it reads as a live human micro-adjustment, without disturbing the
break (calm at the target and at the turn's endpoints).

## Background: where the turn happens today

- `RotationController.GLIDE` (committed, pure) produces a clean eased cubic-bezier
  from the current look to the target over `durationMs`, with only a fixed
  sideways bow (`curveSign`).
- `SuperMiner.applyRotationFrame` (every render frame) samples the glide and adds
  `frameJitter` on top — but that is the **sweep-pattern** jitter
  (`SuperMiner.java:1243-1262`), shaped by `bell = sin(π·t) · clamp((remaining-2.5)/15)`.
  It returns `{0,0}` when `rotationPattern == Direct`. So with `Direct` (or any
  time the pattern contributes nothing), the head-turn is a perfectly clean curve
  — the reported "too even" motion.

## Non-goals

- Do **not** touch the committed `RotationController` motion engine or its tests.
- Do **not** wander during walking (`FOLLOW` mode) — this is "when it rotates its
  head only." Only the mining glide/rest path.
- Do **not** wander at the target or at the turn endpoints — break progress
  (vanilla) must accumulate; the dead zone stays calm.
- No new dependencies. No new module.

## Design (approach A: new pure helper, applied where `frameJitter` already is)

### New class `feature/superminer/TurnWander.java` (pure, Minecraft-free, injected `Random`)

An organic wander: a sum of two incommensurate sines per axis, with per-glide
random phases so every turn differs, bell-shaped identically to `frameJitter` so
it fades in/out over the turn and dies near the block.

State:
- `Random random`
- phase accumulator `double phaseMs` and `long lastMs` (advances by real frame dt,
  same pattern as `frameJitter`'s `patternAngle`/`lastJitterMs`)
- per-glide random phase offsets `pYaw1, pYaw2, pPitch1, pPitch2` (radians)

API:
- `TurnWander(Random random)`
- `void newGlide()` — pick fresh random phase offsets and reset `lastMs` to the
  sentinel. Called when a fresh glide is scheduled.
- `float[] offset(long nowMs, float t, float remainingDeg, float amplitudeDeg)` —
  returns `{dYaw, dPitch}` in degrees:
  1. `dt = lastMs == Long.MIN_VALUE ? 16 : clamp(nowMs - lastMs, 0, 100)`; `lastMs = nowMs`; `phaseMs += dt`.
  2. `bell = sin(π·t) · clamp((remainingDeg - 2.5f) / 15f, 0, 1)` — identical to
     `frameJitter` (zero at `t=0`/`t=1`; zero when `remaining ≤ 2.5°` dead zone;
     full when `remaining ≥ 17.5°`).
  3. If `amplitudeDeg ≤ 0 || bell ≤ 0` → `{0, 0}`.
  4. `wYaw = amplitudeDeg · (0.6·sin(ωY1·phaseMs + pYaw1) + 0.4·sin(ωY2·phaseMs + pYaw2))`
     `wPitch = amplitudeDeg · (0.6·sin(ωP1·phaseMs + pPitch1) + 0.4·sin(ωP2·phaseMs + pPitch2))`
     with fixed periods (`ω = 2π/period_ms`): yaw 450 ms & 270 ms, pitch 520 ms &
     330 ms. Weights `0.6 + 0.4 = 1.0` guarantee `|w| ≤ amplitudeDeg`.
  5. Return `{wYaw · bell, wPitch · bell}`.

Because weights sum to 1 and `bell ∈ [0,1]`, `|dYaw|, |dPitch| ≤ amplitudeDeg`.

### Integration in `SuperMiner`

- New field `private TurnWander turnWander;`, instantiated in `onActivate`
  alongside `rot` (`SuperMiner.java:731`): `turnWander = new TurnWander(new Random());`.
- After scheduling a fresh glide (`SuperMiner.java:1109`, `rot.glideTo(...)` inside
  the `d.retargeted()` block), call `turnWander.newGlide();`.
- In `applyRotationFrame`, inside the non-`FOLLOW` (mining glide/rest) branch
  (`SuperMiner.java:1279-1287`), add the wander alongside the existing
  `frameJitter`:
  ```java
  float[] j = frameJitter(now);
  RotationController.Progress p = rot.progress();
  float[] w = turnWander.offset(now, p.t(), p.remaining(), turnLiveliness.get().floatValue());
  yaw += j[0] + w[0];
  pitch = MathHelper.clamp(pitch + j[1] + w[1], minPitch.get().floatValue(), clampMaxPitch);
  ```
  (`frameJitter` already fetches `rot.progress()` internally; fetching it again
  here is a cheap value read.)

### New setting (group `Rotation`)

`turn-liveliness` — `DoubleSetting`, degrees of head-turn wander amplitude.
Default **0.8**, min 0, max 3, slider 0–3. `0` disables it.

## Testing (`TurnWanderTest`, JUnit 5, no Minecraft)

- `amplitude 0 → {0,0}` at any `t`/`remaining`.
- `t = 0 → {0,0}` and `t = 1 → {0,0}` (bell endpoints), for a large `remaining`.
- `remaining ≤ 2.5 → {0,0}` (dead-zone safe), even mid-turn (`t = 0.5`).
- mid-turn (`t = 0.5`, `remaining = 20`, amplitude 0.8) → at least one axis nonzero
  across a short time sweep.
- `|dYaw| ≤ amplitude + 1e-4` and `|dPitch| ≤ amplitude + 1e-4` across a dense
  time+t sweep (bounded — never grazes the dead zone beyond its amplitude; the
  `1e-4` slack absorbs `0.6f + 0.4f` float rounding, which is ~3e-8·amplitude over 1).
- two controllers seeded differently, or `newGlide()` called between runs, produce
  different sequences at the same `(nowMs, t, remaining)` (per-glide variety).
- advancing `nowMs` at fixed `t`/`remaining` changes the output (it wanders, not
  static).

## Files

- **Add:** `src/main/java/ru/smole/addon/feature/superminer/TurnWander.java`
- **Add:** `src/test/java/ru/smole/addon/feature/superminer/TurnWanderTest.java`
- **Modify:** `src/main/java/ru/smole/addon/feature/SuperMiner.java` — `turnWander`
  field + init (`~:731`), `newGlide()` after the retarget glide (`~:1109`), wander
  applied in `applyRotationFrame` (`~:1282-1284`), and the `turn-liveliness`
  setting in the Rotation group.
- **Reuse unchanged:** `RotationController`, `SweepAimController`, `frameJitter`.

## Environment

MC 1.21.11 / Meteor 1.21.11-SNAPSHOT; build on JDK 21.
