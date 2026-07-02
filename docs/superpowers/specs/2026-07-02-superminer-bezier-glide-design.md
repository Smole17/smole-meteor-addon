# SuperMiner: bezier glide aiming (continuous sweep mining)

**Date:** 2026-07-02
**Status:** approved (user: "основная концепция в том что модуль ведет мышкой по
блокам пока зажата кнопка ломания блока, это должно быть плавно... Если нужно
будет из-за этого поменять модуль, то меняй")
**Reference:** MightyMiner `RotationHandler` (time-scheduled cubic bezier
easing) + `BreakingState` (LMB held through rotation, rest until broken).

## Problem

The current `SweepAimController` moves the crosshair with a per-tick capped
linear step (constant angular velocity, ease-out only inside 40°, dead-zone
rest). The result reads as "nuker with rotation": uniform robotic turns,
abrupt direction changes at each retarget. The intended concept is a single
continuous, humanlike mouse path flowing across the blocks while LMB stays
held; blocks under the crosshair break in passing (insta-mine) or the path
pauses on a block until it breaks (slow tools).

## Design

Replace the motion model inside `SweepAimController`; keep target selection,
exclusion TTLs, stale-exclusion pruning and the dwell/travel anti-stuck split
exactly as they are.

### Glide

Each retarget schedules a **glide**: a fixed-duration rotation from the
current look to the target aim point.

- `durationTicks = max(3, ceil(angularDistance / maxStepDeg))` —
  `rotation-speed` keeps its degrees-per-tick meaning as the *average* speed;
  the 3-tick floor stops vein-neighbour transitions from degenerating into
  the old single-tick snaps.
- Progress `t = elapsed / duration` is shaped by an ease function chosen
  per-glide from MightyMiner's set (`easeOutSine`, `easeInOutSine`,
  `easeOutQuad`, `easeOutCubic`; `easeOutCirc` excluded, as in the reference).
- The eased progress drives a cubic bezier **from the glide start** with
  MightyMiner's control points (`c1 = (0.05·dYaw·m, 0.1·dYaw·m)`,
  `c2 = end − c1`, `m = ±1` random per glide): the path arcs sideways
  proportionally to the horizontal swing and decelerates into the block.
- The end delta `d` is recomputed from the target's live angles each tick, so
  the glide lands exactly on the aim point even if it drifts (player
  movement). Yaw continuity is tracked explicitly (the new delta is unwrapped
  relative to the previous tick's), so a drift across ±180° bends the path
  instead of flipping the wrapped delta into a full-circle snap.
  `bezier(1) = d` — landing is exact.
- Output is **absolute** (`start + bezier(eased(t))`), not fed back from the
  previous tick's output: pattern jitter can no longer push the crosshair off
  target (the old feedback loop is gone by construction).
- A hard per-tick backstop caps every output at `3 × maxStepDeg` from the
  current look (the ease curves' natural peak slope): anchor anomalies —
  a stale anchor after toggling `rotate` mid-glide, a landing on a
  fast-drifting target — turn into a bounded fast turn, never a snap.

### Rest

Inside the 2.5° dead zone the controller *rests*: it follows the target's
live angles with a step capped at `maxStepDeg`, jitter fully suppressed, so
vanilla break progress accumulates until the block disappears from the
candidate set. Then the next glide starts immediately from the landing point.
A rested target that drifts back **out** of the dead zone gets a fresh eased
re-glide, not a raw stepped chase.

### Jitter

Pattern jitter (ellipse/sine/… settings) rides a bell over the glide:
`sin(π·t) · min(1, max(0, remaining − 2.5°) / 15°)` where
`remaining = (1 − eased) · initialDistance`. It is silent at takeoff
(continuous with the jitter-free rest the glide starts from), peaks
mid-swing, dies at the landing, and the remaining-distance factor guarantees
a jitter lobe can never graze the dead zone and finish the glide early.
Attenuation-by-angular-distance (the old `jitterFalloffDeg` constructor
parameter) is dropped.

### Randomness

`java.util.Random` is injected via the constructor
(`SweepAimController(failsafeTicks, exclusionTtl, Random)`) — the module
passes a fresh `Random`, tests pass a seeded one.

### Unchanged

- Selection: `angularDistance + costBias` (distance + break-time bias built by
  `SuperMiner.collectAimCandidates`). MightyMiner's chooser uses the same
  shape (hardness/angle/distance coefficients), so no ordering change.
- Anti-stuck: dwell budget `failsafe + breakTicks − 1` counts only while
  resting inside the dead zone; the 100-tick travel cap covers glides that
  never land.
- Module-side LMB logic: `mineBlockHold` already keeps LMB down whenever the
  crosshair is over an allowed block, so blocks under a passing glide break
  en route on insta-mine servers — this is the desired "ведёт мышкой по
  блокам" behaviour and needs no change.

## Testing

`SweepAimControllerTest` reworked: exact-landing invariant
(`ceil(dist/speed)` ticks, endpoint exact for any seed), no landing before the
final tick, moving-target landing, gap-free mid-glide retarget, jitter decay
to zero at rest (twin-run comparison with equal seeds), plus the existing
selection/exclusion/dwell/travel/prune/wrap suites re-anchored to the new
constructor.
