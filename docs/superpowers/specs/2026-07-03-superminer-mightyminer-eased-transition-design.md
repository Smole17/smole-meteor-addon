# SuperMiner: faithful port of MightyMiner's block-to-block eased transition

**Date:** 2026-07-03
**Status:** Approved, ready for implementation plan
**Supersedes:** the turn-ramp / aim-scatter approach in
`2026-07-03-superminer-turn-ramp-and-aim-scatter-design.md` (that work is
replaced by this one — see Removals).

## Problem

Between breaking one block and the next, the crosshair snaps to the next block
almost instantly (the mining sweep runs FOLLOW at `rotationSpeed * 20 *
MINE_TURN_MULTIPLIER` ≈ 1000 °/s; the `turn-ramp` only eases the first few
render frames, the peak rate is unchanged). A real player cannot flick perfectly
onto every block in ~30 ms, so the motion reads as robotic. The break pause
(`inter-block-pause`) already leaves a time gap with the attack key up, but the
head fills that gap at superhuman speed.

MightyMiner (JellyLabScripts/MightyMiner) solves this with a **discrete,
time-based eased rotation** to each next block. We already ported its
frame-driven rotation application (`RotationController`); now port the
block-to-block *transition* — the eased, randomized rotation itself — and the
next-block *selection cost*, faithfully.

## Goals

- Turn the head to the next block over a **time-based, randomized, eased**
  trajectory (MightyMiner's model): duration in milliseconds scaled by the
  angular distance, a per-turn random easing curve, and a randomly-bowed cubic
  Bézier path.
- Aim at one of several **randomly scattered points on the block's visible
  face** (never guaranteed dead-center), with an optional ~50 % second
  "settle" hop to a farther point.
- Port MightyMiner's **next-block selection cost**
  (`breakTicks·mining + angle·angle + distSq·distance`, ÷ priority).
- The break (tap/hold) **waits until the crosshair arrives** on the block, so a
  slow, human transition never taps into air or the wrong block.
- Expose 4 settings mirroring MightyMiner. No-op / instant behavior at their
  zero values where meaningful.

## Non-goals

- **Walking / returning turns are untouched.** They keep using
  `RotationController.follow` (FOLLOW) via `turnTowardWalk`. Only mining's
  rotation is replaced.
- **The mining state machine, break cadence (reaction delay / inter-block
  pause), area/layer logic, pathfinder, and render are unchanged**, except the
  break-engage arrival gate and the selection-cost formula.
- **No per-block priority UI.** MightyMiner divides cost by a per-block-type
  priority; we have no such setting, so priority is a constant 1.

## What is removed

The previous session's organic-wander / velocity-ramp / static-jitter approach
is replaced by the faithful MightyMiner port, so it is deleted:

- `feature/superminer/AimJitter.java` + `test/.../AimJitterTest.java`
- `feature/superminer/TurnWander.java` + `test/.../TurnWanderTest.java`
- Settings `aim-randomness`, `turn-liveliness`, `turn-ramp`.
- `RotationController.rampTurn()` and its `rampFrames`/`rampFrame` fields, plus
  the ramp scaling in `sample()` and the ramp clear in `sync()`. FOLLOW/REST
  stay (walking uses them). The ramp wiring in `SuperMiner`
  (`prevSweepTargetId`, `rot.rampTurn(...)` calls, the `exitState` ramp clear)
  and `scatterAimPoint(...)` are removed.

## Design

### Part A — `Ease` (pure enum)

New `ru.smole.addon.feature.superminer.Ease`. Faithful port of MightyMiner's
`RotationConfiguration.Ease`, each mapping normalized progress `x ∈ [0,1]` to
eased progress `∈ [0,1]` with `f(0)=0`, `f(1)=1`:

```
EASE_OUT_SINE   : sin(x·π/2)
EASE_OUT_QUAD   : 1 − (1−x)²
EASE_OUT_CUBIC  : 1 − (1−x)³
EASE_IN_OUT_SINE: −(cos(π·x) − 1) / 2
EASE_OUT_CIRC   : sqrt(1 − (x−1)²)
```

`float invoke(float x)`. A pure `pick(Random)` (or the caller) chooses one
uniformly per turn.

**Quirk fix (documented):** MightyMiner picks `values()[rnd.nextInt(len-1)]`,
which never selects the last curve. We select uniformly across **all** curves.

### Part B — `EaseRotation` (pure, no Minecraft types, unit-tested)

New `ru.smole.addon.feature.superminer.EaseRotation`. Faithful port of the math
in MightyMiner's `RotationHandler` (`getBezierAngle`, `bezier`, `getTime`) and
`AngleUtil.getNeededChange`. Drives one or more queued eased steps; sampled per
render frame by wall-clock `nowMs`.

```java
public final class EaseRotation {
    public record Aim(float yaw, float pitch) {}

    /** One eased hop to an absolute (yaw,pitch) over durationMs, with a chosen
     *  easing curve and a signed Bézier bow magnitude (curveMult, 0 = straight). */
    public record Step(float targetYaw, float targetPitch, long durationMs,
                       Ease ease, float curveMult) {}

    public void queue(Step step);                 // append (2nd hop = 2nd queue)
    public void start(float curYaw, float curPitch, long nowMs); // begin step 0
    public Aim  sample(long nowMs);               // advance + return this frame's angle
    public boolean active();                      // a step is still in progress
    public void clear();                          // drop all steps -> inactive

    // pure static helpers (also directly unit-tested)
    public static float  bezier(float t, float c1, float c2, float end);
    public static long   scaleDurationByDistance(double pythDeg, long baseMs); // getTime port
    public static double pythagoras(float dYaw, float dPitch);
}
```

**Per-step setup (on step begin).** Anchor `startYaw/startPitch` = the angle at
which the step begins (step 0: the current camera; step *i>0*: step *i−1*'s
target). Shortest-path deltas (port of `AngleUtil.getNeededChange`):

```
deltaYaw   = wrapDegrees(targetYaw − startYaw)   // ∈ [−180,180]
deltaPitch = targetPitch − startPitch
startMs    = (step 0) nowMs   |  (step i>0) previous step's endMs
endMs      = startMs + durationMs
```

Bézier control points (port of MightyMiner, with the pitch quirk fixed — see
below). `m = curveMult` (a single signed value; MightyMiner uses `m1==m2`):

```
c1Yaw   = deltaYaw   · 0.05 · m
c2Yaw   = deltaYaw   − deltaYaw · 0.05 · m
c1Pitch = deltaPitch · 0.10 · m      // fixed: MightyMiner uses deltaYaw here
c2Pitch = deltaPitch − deltaPitch · 0.10 · m   // fixed: MightyMiner uses deltaYaw
```

**Per-frame sample.**

```
t  = clamp((nowMs − startMs) / durationMs, 0, 1)   // linear time progress
p  = ease.invoke(t)                                // reshaped progress ∈ [0,1]
yaw   = startYaw   + bezier(p, c1Yaw,   c2Yaw,   deltaYaw)
pitch = startPitch + bezier(p, c1Pitch, c2Pitch, deltaPitch)
```

with the standard cubic (P0 = 0 dropped):

```
bezier(t,c1,c2,end) = 3(1−t)²·t·c1 + 3(1−t)·t²·c2 + t³·end
```

At `t=1`, `bezier = end`, so the step lands **exactly** on
`(targetYaw, targetPitch)` (yaw modulo wrap). When `nowMs ≥ endMs`, pop to the
next queued step (anchoring it at this step's target and `endMs`); when none
remain, `active()` becomes false and `sample` returns the final target.

`scaleDurationByDistance` (port of `getTime`): buckets by the Euclidean
(yaw,pitch) angular distance in degrees — `<25 → ×0.65`, `<45 → ×0.77`,
`<80 → ×0.90`, `80–100 → ×1.0`, `>100 → ×1.10`; `baseMs ≤ 0 → 1`.

**Quirk fixes (documented, not blindly copied):**
1. MightyMiner computes both Bézier pitch control points from `deltaYaw`
   (apparent bug — a large yaw turn bows the pitch path). We use `deltaPitch`.
2. See Part A for the easing off-by-one.

### Part C — Scattered aim points (`FaceScatter` pure + `SuperMiner` glue)

Port of MightyMiner's `BlockUtil.pointsOnBlockSide` / `bestPointsOnBestSide`.

New pure `ru.smole.addon.feature.superminer.FaceScatter`:

```java
/** count scattered offsets in [0,1]³ on the face whose outward normal is
 *  (nx,ny,nz) ∈ {−1,0,1}³ (one axis ±1): the two in-plane axes get a random
 *  value in {0.2,0.3,0.4,0.5,0.6,0.7}; the face axis is pinned to 0.99 (normal
 *  +1) or 0.01 (normal −1). Pure; randomness supplied by the caller's Random. */
public static java.util.List<double[]> pointsOnFace(int nx, int ny, int nz,
                                                    int count, java.util.Random r);
```

(`randomVal = (r.nextInt(6) + 2) / 10.0` — MightyMiner's exact distribution.)

In `SuperMiner`, a new `List<Vec3d> scatteredAimPoints(BlockPos pos, Vec3d
eyePos)` reuses the existing face-selection + COLLIDER-raycast visibility test
from `findVisibleAimPoint`: for every exposed face turned toward the eye,
generate ~20 scattered world points, keep those whose eye→point ray reaches
`pos` (or flies clear) **and** pass `pitchWithinLimits`, then sort ascending by
angular change from the current camera (`SweepAimController.angularDistance`).
Returns the sorted visible points (nearest-angle first); empty if none.

This is computed **once when a transition to a new block is scheduled** (like
MightyMiner's `initializeRotation`), not per tick.

### Part D — Next-block selection cost (port into `SweepAimController` usage)

MightyMiner picks the lowest-cost block:
`cost = hardness/miningSpeed·mining + angleChange·angle + distSq·distance`,
divided by priority. Our `SweepAimController.selectBest` already computes
`score = angularDistance + costBias` and keeps the anti-stuck harness (dwell
budget, travel cap, exclusions). The angular term already matches MightyMiner's
`angle` (coefficient 1); only the **non-angular `costBias`** changes.

`SweepAimController` stays as-is (selection scaffolding + anti-stuck retained as
a safety net — MightyMiner's own look-away / stuck failsafes are equivalent).
In `SuperMiner.collectAimCandidates`, replace the current `costBias`
(`sqrt(dist) + breakTicks·0.5 + floorPenalty`) with the ported structure:

```
costBias = breakTicks · MINING_COEF          // hardness/miningSpeed proxy
         + distSq     · DISTANCE_COEF         // eye→block squared distance
         + floorPenalty                       // our dig-down safety (kept)
// selectBest adds: + angularDistance · 1  (ANGLE_COEF, MightyMiner = 1)
// priority = 1 (no per-block priority setting)
```

`floorPenalty` (unchanged intent): `+= (playerY − posY)·10` for blocks below the
feet, so the floor is mined last (prevents self-burial; MightyMiner has no
equivalent because it doesn't dig its own floor).

**Coefficients** are constants tuned to *our* units (`breakTicks` is a small
tick count, not MightyMiner's hardness/speed ratio; `distSq` is blocks²).
Starting values to validate in manual testing: `MINING_COEF = 3.0`,
`DISTANCE_COEF = 0.3`, `ANGLE_COEF = 1` (implicit). These preserve the
nearest-angle serpentine tendency while letting cheap/near blocks win ties,
matching MightyMiner's ordering in spirit. Documented as tunable.

### Part E — `SuperMiner` mining rotation wiring

New field `EaseRotation miningRot` (constructed in `onActivate`, `clear()`ed on
MINING entry/exit and when paused-for-movement). `prevSweepTargetId` is kept —
now it triggers the eased transition instead of the ramp.

`tickMining`, `rotate.get()` branch:

```
d = sweep.tick(serverYaw, serverPitch, candidates)   // selection unchanged in shape
rotTargetPitch/Yaw clamp handling as today (endpoint pitch clamp preserved)

long tid = d.targetId();
if (tid != NO_TARGET && tid != prevSweepTargetId) {
    // Block→block switch: schedule an eased transition to this block.
    scheduleTransition(BlockPos.fromLong(tid));
}
prevSweepTargetId = tid;
driveRotation = true;      // frame handler drives via miningRot
```

`scheduleTransition(BlockPos pos)`:

1. `pts = scatteredAimPoints(pos, eyePos)`; if empty, fall back to
   `visibleAimPoint(pos)` (single point) — never schedule to an unreachable
   point.
2. `hop1 = pts.get(0)` (nearest-angle). Compute its `(yaw,pitch)` via existing
   `getYaw/getPitch`, pitch-clamped as today.
3. Duration: `base = transitionTime + rnd(0, transitionTimeRandom)`;
   `dur = EaseRotation.scaleDurationByDistance(pyth(Δ to hop1), base)`.
4. `ease = Ease.pick(rnd)`; `curveMult = (rnd.nextBoolean()? +1 : −1) · curveAmount`.
5. `miningRot.clear(); miningRot.queue(Step(hop1yaw, hop1pitch, dur, ease, curveMult));`
6. If `settleDrift` and `rnd.nextBoolean()` and `pts.size() ≥ 2`: pick a farther
   point from the back half (`pts.get(rnd.nextInt(half) + half − 1)` guarded to
   bounds); queue a second `Step` to it with `2·base` (then distance-scaled) and
   a fresh random ease/curve. This is the "settle" hop.
7. `miningRot.start(serverYaw, serverPitch, nowMs())`.

`applyRotationFrame`, MINING branch: sample `miningRot` instead of `rot` +
TurnWander:

```
if (state == MINING && miningRot != null && miningRot.active()) {
    EaseRotation.Aim a = miningRot.sample(now);
    yaw = a.yaw();
    pitch = clamp(a.pitch(), minPitch, clampMaxPitch);   // endpoint pitch clamp kept
} else if (state == MINING) {
    // Arrived / idle: hold the last mining angle (do not re-sample a finished ease).
    yaw = serverYaw; pitch = serverPitch;
}
// WALKING/RETURNING branch: unchanged (rot.sample).
```

(Walking still routes through `rot`; `applyRotationFrame` branches on state.)

**Break waits for arrival.** The transition can take 250–600 ms, far longer than
the reaction delay, so a tap must not fire before the crosshair lands. Gate the
engage on the sweep's existing `onTarget` — which is computed from
`serverYaw/serverPitch` (updated each frame by `miningRot`) versus the target,
so it flips true exactly when the ease arrives:

- `tickAdaptiveBreak` receives `onTarget` (`rotate.get() ? d.onTarget() : true`
  — with mining rotation off the player aims manually, so never gate); pass it
  into `BreakCadenceController.tick`. Add a `boolean crosshairOnTarget`
  parameter: in the **engage decision** (a fresh TAP/HOLD start), if
  `!crosshairOnTarget` return `WAIT` (key up) and stay pre-engage. The block-just-broke handling,
  inter-block pause countdown, and reaction-delay countdown still run (so the
  pause/reaction overlap the travel instead of stacking after it). A HOLD
  already in progress (multi-tick, already on the block) is unaffected.
- `Click` mode already no-ops off-block (`getCrosshairBlock` returns air during
  travel), so it self-gates.
- `Hold` mode keeps its contract (LMB down for the whole state); during travel
  vanilla mines along the path, which is acceptable for that manual override.

### Part F — Settings (group Rotation)

Keep: `rotate`, `restore-rotation`, `min-pitch`, `max-pitch`, and
`rotation-speed` — whose description is updated to state it now sets only the
**walking/returning** turn rate (mining is time-based). Remove `turn-liveliness`,
`turn-ramp`, `aim-randomness`. Add:

| Setting | Type | Default | Range | Role |
|---|---|---|---|---|
| `transition-time` | Int (ms) | 250 | 50–1000 | base rotation duration to the next block |
| `transition-time-random` | Int (ms) | 250 | 0–1000 | random add-on `rnd(0..N)` on the base |
| `curve-amount` | Double | 1.0 | 0–5 | Bézier bow magnitude (`±` per turn); 0 = straight |
| `settle-drift` | Bool | true | — | enable the ~50 % second "settle" hop to a farther point |

All visible when `rotate.get()` where that mirrors existing conventions.

## Testing

Pure classes are unit-tested (JUnit 5); the `SuperMiner` glue is verified by
compilation + manual run (it carries Minecraft types).

- **`EaseTest`** (new): each curve maps `0→0`, `1→1`, stays within `[0,1]` on a
  sampled grid, and is monotonic non-decreasing (all chosen curves are).
- **`EaseRotationTest`** (new):
  - `sample` at `t=0` returns the start angle; at/after `endMs` returns the
    target **exactly** (yaw wrap-aware), for several eases and both curve signs.
  - `curveMult = 0` gives a straight (monotonic-in-progress) path.
  - Shortest-path yaw: start 170°, target −170° turns +20°, not −340°.
  - Second queued step anchors at the first step's target and its own `startMs`,
    and lands exactly on the second target.
  - `scaleDurationByDistance` bucket boundaries; `active()` false after the last
    step; `clear()` deactivates.
- **`FaceScatterTest`** (new): all offsets in `[0,1]³`; the face axis is pinned
  (`0.01`/`0.99`) per the normal sign; in-plane axes vary and are not all `0.5`;
  count honored; deterministic for a fixed-seed `Random`.
- **`BreakCadenceControllerTest`** (extend, if present): a fresh target with
  `crosshairOnTarget = false` returns `WAIT`; flipping it true then engages
  (TAP/HOLD); an in-progress HOLD is unaffected by the flag.
- Delete `AimJitterTest`, `TurnWanderTest`.

## Files touched

- **Create:** `feature/superminer/Ease.java`,
  `feature/superminer/EaseRotation.java`,
  `feature/superminer/FaceScatter.java`; tests `EaseTest`, `EaseRotationTest`,
  `FaceScatterTest`.
- **Delete:** `feature/superminer/AimJitter.java`,
  `feature/superminer/TurnWander.java`; tests `AimJitterTest`, `TurnWanderTest`.
- **Modify:**
  - `feature/superminer/RotationController.java` — remove the ramp
    (fields, `rampTurn`, `sample` scaling, `sync` clear); keep FOLLOW/REST.
  - `feature/superminer/BreakCadenceController.java` — add the
    `crosshairOnTarget` engage gate.
  - `feature/SuperMiner.java` — `miningRot` field + lifecycle; remove the three
    settings, `scatterAimPoint`, TurnWander/ramp wiring; add the four settings;
    `scheduleTransition` + `scatteredAimPoints`; MINING branch of
    `applyRotationFrame`; port the `costBias` formula; thread `onTarget` into the
    adaptive break.
- **Docs:** this spec.

## Manual verification (after implementation)

In a dev client (`./gradlew runClient`) on a mineable area with SuperMiner
active (Adaptive mode):

1. **Eased transition:** watch block→block switches — the head should glide over
   ~250–500 ms with a slight curve and a soft arrival, not snap. Raise
   `transition-time` to ~600 and it should visibly slow; drop both time settings
   to 50/0 and it should be near-instant again.
2. **Off-center + settle:** the crosshair should land at varied off-center spots
   per block; with `settle-drift` on, roughly half the blocks show a small
   secondary drift after the initial arrival. Blocks still break normally (no
   tap into air, no stuck-off-block).
3. **Curve:** `curve-amount = 0` → straight approaches; higher → visibly bowed.
4. **Selection:** the sweep still serpentines through nearby blocks; slow/far
   blocks are deprioritized; the floor is mined last; nothing gets stuck.
5. **Walking unaffected:** with pathfinder + auto-walk, the walking turn is
   unchanged.
