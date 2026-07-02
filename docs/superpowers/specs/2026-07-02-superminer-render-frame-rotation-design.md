# SuperMiner: render-frame rotation driver (frame-rate-smooth aiming + predictive walk turns)

**Date:** 2026-07-02
**Status:** approved (user: "На rotation speed = 5 чувствуется небольшая
резкость... сделай его более smooth, оперируй реализацией MightyMiner"; approach
chosen: "Render-frame драйвер (как MightyMiner)"). Second request: "при ходьбе
пусть предиктом поворачивается, а то он идёт боком и потом разворачивается".
**Reference:** MightyMiner `RotationHandler` — drives rotation on the **render
event** from wall-clock elapsed time (`System.currentTimeMillis() - startTime`),
cubic-bezier easing, `CLIENT`/`SERVER` split.
**Supersedes** the tick-cadence application described in
`2026-07-02-superminer-bezier-glide-design.md`. That spec's motion model
(fixed-duration eased cubic bezier, per-glide random ease + arc, exact landing,
jitter bell, dead-zone rest) is **kept**; only *when* it is sampled and applied
changes — from once per tick to once per rendered frame.

## Problem

### Mining feels choppy even at `rotation-speed = 5`

The bezier glide is mathematically smooth, but the entire rotation is computed
and applied **only in `TickEvent.Pre`** (20 Hz) via `mc.player.setYaw/setPitch`.
Two consequences:

1. The ease curve is sampled 20 times per second — the acceleration profile is
   quantized to 50 ms steps.
2. More damaging: setting yaw in `TickEvent.Pre` (before the client tick copies
   `prevYaw = yaw`) leaves `prevYaw == yaw` by render time, so Minecraft's own
   inter-tick camera interpolation contributes nothing. The head visibly jumps
   20 times per second rather than sweeping continuously.

MightyMiner avoids both by applying rotation on the render event, sampling the
ease curve by **real elapsed time**, so at 60+ FPS the crosshair moves 60+ times
per second along the curve regardless of tick rate.

### Walking crabs sideways then turns

`PathExecutor.tick` computes `targetYaw` toward the **immediate** next waypoint
and, when the body is not yet facing it, moves via `strafe` (buckets at 45°/90°/
135°). The caller (`applyPathfindingMovement`) presses forward/strafe *and* turns
toward `targetYaw` at a bounded rate in the same tick — so the body lags the
heading and the player walks sideways until the turn catches up. The desired
behavior is to **predict** the heading and face it *before* committing forward
motion.

## Design

Introduce a render-frame rotation layer. Tick logic decides **where** to look
(block selection, glide scheduling, walk heading); the render frame decides
**how far along** the motion we are and applies it to the player.

### New component: `RotationController` (pure, MC-free, unit-testable)

Lives at `ru.smole.addon.feature.superminer.RotationController`. Owns the live
rotation and advances it by wall-clock time. No Minecraft classes (mirrors
`SweepAimController`'s testability constraint). Time is passed in as `nowMs` so
tests are deterministic.

State: `curYaw`, `curPitch`; glide anchors `startYaw/startPitch`; `endYaw/
endPitch` (re-anchorable); `startMs`, `durationMs`; `ease`, `curveSign`,
`prevDYaw`; `mode ∈ {GLIDE, FOLLOW, REST}`.

API:

- `sync(yaw, pitch)` — set `cur*` to the live camera; used on activate, pause,
  manual takeover. Cancels any in-flight glide (mode → REST).
- `glideTo(toYaw, toPitch, durationMs, nowMs)` — start a timed mining glide.
  Picks a random `ease` (MightyMiner set: `easeOutSine`, `easeInOutSine`,
  `easeOutQuad`, `easeOutCubic`) and `curveSign = ±1`. **Idempotence guard:** if
  already gliding and the new endpoint is within a small epsilon of the current
  endpoint, do not restart (avoids per-tick re-anchor stutter when the target
  barely moves).
- `followTo(toYaw, toPitch, degPerSec)` — walking mode: rate-limited follow
  toward a heading, no fixed landing time.
- `sample(nowMs, liveToYaw, liveToPitch)` → `Aim(yaw, pitch)` — advance and
  return the rotation for this instant. Does **not** itself call Minecraft; the
  module applies the result.
  - GLIDE: `t = clamp01((nowMs - startMs) / durationMs)`, `eased = ease(t)`,
    cubic bezier from `startYaw/Pitch` with control points
    `c1 = (0.05·dYaw·sign, 0.1·dYaw·sign)`, `c2 = end − c1`, where the end delta
    `d` is recomputed from `liveTo*` each call (moving target lands exactly) and
    yaw continuity is preserved via `prevDYaw` (a drift across ±180° bends the
    path, never a full-circle snap). At `t ≥ 1`, mode → REST.
  - REST: track `liveTo*` directly (the block may drift under player movement),
    jitter suppressed by the caller.
  - FOLLOW: step `cur*` toward `liveTo*` by at most `degPerSec · (nowMs -
    lastSampleMs)/1000`, wrap-aware on yaw.
- Getters: `curYaw()`, `curPitch()`, `mode()`, and `glideProgress()` (the `t`
  and `eased`/`remaining` needed by the jitter bell).

The bezier / ease enum / `curveSign` / yaw-continuity / exact-landing logic
**moves here verbatim** from `SweepAimController`; only the clock changes from
tick count to `nowMs`.

### Slimmed `SweepAimController` — selection + anti-stuck only

`tick(curYaw, curPitch, candidates)` now returns a **decision**, not an
interpolated aim:

```java
record TargetDecision(long targetId, float yaw, float pitch,
                      boolean retargeted, boolean onTarget) {}
```

- Keeps: `selectBest` (`angularDistance + costBias`), dwell/travel anti-stuck
  split, exclusion TTLs, stale-exclusion pruning, the 2.5° dead-zone `onTarget`
  test.
- Drops (moved to `RotationController`): bezier, `Ease`, `curveSign`,
  `glideDuration/glideElapsed`, jitter application, `stepAngle` output,
  `TICK_SPEED_HEADROOM`, `MIN_GLIDE_TICKS`, `JITTER_FALLOFF_DEG`.
- `retargeted = true` when the target changed this tick, **or** a rested target
  drifted back out of the dead zone — i.e. exactly when a fresh `glideTo` must
  be scheduled. `onTarget` still drives the dwell budget (counts only while the
  live rotation rests in the dead zone) so anti-stuck timing is unchanged.

The dwell/travel budgets remain **tick-counted** (they are tick-cadence
bookkeeping); this is precisely why selection stays in the tick and only
interpolation moves to the frame.

### Jitter → render-frame

`computeJitter` advances `patternAngle` by `patternSpeed · (frameΔms / 50)` per
frame (preserves the "degrees per tick" meaning while updating smoothly). In the
render sampler, jitter rides the same bell as before, driven by the controller's
`glideProgress()`:

```
attenuation = sin(π·t) · clamp01((remaining − 2.5°) / 15°)
```

silent at takeoff, peaks mid-swing, zero at landing, and cannot graze the dead
zone to finish a glide early. Suppressed entirely in REST and FOLLOW.

### SuperMiner wiring

`serverYaw/serverPitch` are renamed conceptually to **`currentYaw/currentPitch`**
(the live applied rotation) and are written by the render sampler, read by the
tick. All existing readers (`getVectorForRotation(serverPitch, serverYaw)`,
`lastMiningYaw/Pitch`, the pitch-clamp block) switch to these.

**Tick (`tickMining`)** — unchanged in structure, minus the apply:
1. Collect candidates (unchanged).
2. `TargetDecision d = sweep.tick(currentYaw, currentPitch, candidates)`.
3. Compute the clamped endpoint pitch: `clamp(d.pitch, minPitch, clampMax)`
   where `clampMax` follows the target's needed pitch for own-column dig-down
   (the existing exemption).
4. If `d.retargeted`: `durationMs = max(MIN_GLIDE_MS,
   angularDistance / rotationSpeed · 50)` and
   `rot.glideTo(d.yaw, clampedPitch, durationMs, now)`.
   (`MIN_GLIDE_MS ≈ 150`, the old 3-tick floor.)
5. Attack-key / `mineBlockHold` / crosshair logic — unchanged, reading
   `currentYaw/Pitch`. **No `mc.player.setYaw` here anymore for mining.**

**Frame (`Render3DEvent`, every frame, `System.nanoTime()`)** — new apply path:
- If active + `rotate` + state uses mining rotation:
  `Aim a = rot.sample(now, liveTargetYaw, liveTargetPitch)`; add jitter; clamp
  pitch; `mc.player.setYaw/setPitch(a)`; store `currentYaw/Pitch` and
  `lastMiningYaw/Pitch`.
- If WALKING/RETURNING: sample the FOLLOW heading and apply likewise.
- The existing box-rendering in `onRender` stays; the rotation apply is added
  ahead of it (or in a dedicated frame handler — implementation detail).

Vanilla continuous breaking samples `mc.crosshairTarget` (recomputed per frame)
at tick time; because the crosshair now rests exactly on the block during REST,
break progress accrues the instant the glide lands — a correctness improvement,
not a regression.

**Freeze / handoff:** pause-while-moving, manual takeover, and deactivate all
call `rot.sync(mc.player.getYaw(), mc.player.getPitch())` so a resumed glide
starts from where the player actually looks; `restoreRotation` on deactivate is
unchanged.

### Walking with predictive turns

Goal: face the direction of travel *before* pressing forward, so the body never
crabs sideways.

- **Lookahead heading** in `PathExecutor`: alongside the immediate `targetYaw`,
  compute a predicted heading toward a point ~2–3 blocks ahead along the path
  (the first path node at least `LOOKAHEAD_BLOCKS` away, or the final node).
  This anticipates corners and yields a stable heading to pre-rotate to.
  Exposed on `MovementInput` (e.g. `predictedYaw`) or via a
  `getLookaheadYaw()`.
- **Face-before-move gate:** press `forward` only when the body is within
  `WALK_ALIGN_DEG` (≈30°) of the predicted heading; beyond that, turn in place
  and suppress the hard sideways `strafe`. Below the gate the executor walks
  essentially straight (small strafe correction only), because the body is
  already pointed down the path.
- **Turn drive:** route the walk turn through `rot.followTo(predictedYaw,
  walkPitch, walkDegPerSec)` sampled per frame, so the pre-rotation is smooth
  and can use a snappier `walkDegPerSec` (face the heading quickly) than the
  mining glide speed.
- **Simple mode (`moveToward`, no pathfinder):** same shape — pre-rotate toward
  the stand-spot heading via FOLLOW with a tighter forward gate, replacing the
  current 15°/tick `setYaw` + 60° gate.

`rotation-speed` still governs the mining glide; the walk turn rate is derived
from it (a multiple) so no new user setting is required. If tuning shows a
dedicated control is warranted it can be added later — out of scope here.

## Invariants & edge cases

- **Exact landing:** `bezier(1) == d` for any seed; the block is reachable at
  `t ≥ 1`. (Carried over from the previous spec, now verified in ms-time.)
- **Frame-rate independence:** total travel time equals `durationMs` at any FPS;
  low FPS only coarsens the sampling (same as MightyMiner). A single very long
  frame cannot overshoot — `t` is clamped to 1.
- **Tick/frame ordering:** the tick may run between frames; `sweep.tick` reads
  the latest `currentYaw/Pitch` written by the last frame, so selection and
  dwell see the true live rotation.
- **No feedback loop:** frame output is absolute (`start + bezier(eased)` /
  clamped follow), never fed from the previous frame's applied value, so jitter
  cannot accumulate off-target.
- **Pitch clamp on the endpoint**, not per-frame, so the glide never has to be
  re-clamped mid-flight and the dig-down exemption is honored.

## Testing

- **`RotationControllerTest` (new):** glide reaches the exact endpoint at
  `t ≥ 1` for any seed; progress is monotonic in `nowMs`; yaw continuity across
  a ±180° endpoint drift (no full-circle snap); FOLLOW respects `degPerSec` per
  elapsed ms; REST tracks a moving `liveTo`; `sync` cancels an in-flight glide;
  the idempotence guard suppresses a restart for a sub-epsilon endpoint change.
- **`SweepAimControllerTest` (reworked):** drop the interpolation/landing/jitter
  assertions (they move to `RotationControllerTest`); keep and re-anchor
  selection (`angularDistance + costBias`), exclusion TTL, stale-exclusion
  prune, dwell budget (`failsafe + breakTicks − 1`, counted only while
  `onTarget`), travel cap, and the `retargeted`/`onTarget` decision flags.
- **Walking:** unit-test the lookahead heading (given a path, the predicted yaw
  points at the ~2–3-blocks-ahead node) and the face-before-move gate (forward
  suppressed while `|Δ| > WALK_ALIGN_DEG`). Prefer extracting the heading/gate
  math into a small pure helper (à la `WalkMath`) so it is testable without MC.

## Unchanged

- Block scanning, candidate collection (`collectAimCandidates`, cost bias,
  dig-down veto), the state machine, pathfinding search itself, attack-key /
  `mineBlockHold` logic, render boxes, and all existing settings.
- Selection ordering and anti-stuck semantics (only their host class is
  slimmed).
- `rotation-speed` meaning (degrees per tick → converted to `durationMs`);
  muscle memory preserved, no new settings.
