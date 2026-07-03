# SuperMiner: soften abrupt mining head-turns

**Date:** 2026-07-03
**Status:** Approved, ready for implementation plan

## Problem

Two behaviors make the SuperMiner head read as jerky, both worst when the next
block is far off the current heading or in the opposite direction:

1. **Big turns whip.** The mining head-turn is driven by `EaseRotation` (scheduled
   per block-to-block switch in `SuperMiner.scheduleTransition`), *not* by the
   `RotationController` S-curve (which is only the walking turn). The hop duration
   comes from `EaseRotation.scaleDurationByDistance`, which scales the base time
   only between **0.65x and 1.10x** regardless of angle:

   ```
   <25 deg -> 0.65x   <45 -> 0.77x   <80 -> 0.90x   >100 -> 1.10x
   ```

   So a ~180 deg "go the other way" turn takes almost the same wall-clock time as a
   small nudge, i.e. roughly 10x the angular velocity. With the default base
   (`transition-time` 250 + `transition-time-random` 0..250 = 250..500 ms) a 180 deg
   turn runs at ~450 deg/s average.

2. **Front-loaded easing.** `Ease.pick` chooses uniformly among 5 curves, 4 of
   which are ease-*out* (start at maximum speed, decelerate). `EASE_OUT_QUAD`
   starts at 2x average speed; `EASE_OUT_CIRC` starts at **infinite** speed (an
   instantaneous jump at t=0). On a large angle the sharpness is concentrated at
   the very start of the turn.

3. **Pause-while-moving stutter.** With `pause-mining-while-moving` on, `tickMining`
   fully freezes on any movement key (including — but here only relevant for —
   manual walking; the pathfinder's auto-walk runs in `tickWalking`/`tickReturning`,
   not MINING): it releases LMB, `rot.sync`es the head back to the camera,
   `miningRot.clear()`s the in-flight turn, and sets `prevSweepTargetId = NO_TARGET`
   so the next resume schedules a **fresh** turn from wherever the camera drifted.
   Intermittent movement therefore makes the head repeatedly drop its target and
   re-turn to it from scratch — extra abrupt turns on top of (1) and (2).

## Goals

- Bound the peak angular speed of a mining head-turn so large/opposite turns are
  stretched in time proportional to the angle, while small nudges stay as fast as
  today. Tunable via one new setting; `0` disables it (exact current behavior).
- Give large turns a gentle start (ease-in-out) instead of a front-loaded ease-out.
- When `pause-mining-while-moving` pauses mining, pause **only the breaking**
  (LMB): keep the head smoothly aiming at the target so there is no hand-back to
  manual control and no snap on resume.

## Non-goals

- No change to the walking / returning turn (`RotationController` S-curve) — it
  already eases in and out.
- No change to block selection, reachability, aim-point scatter, or the settle-hop
  concept — only the hop *duration* and *easing curve*, and the *pause* semantics.
- No change to what `pause-mining-while-moving` is *for* (not attacking while
  moving, anti-cheat): LMB still never fires while moving.
- No revival of the removed frame-counted ramp / `AimJitter` / `TurnWander`
  (superseded; see git `20abd56`).

## Design

### Part 1 - Angular-speed cap (`EaseRotation` + `SuperMiner`)

New pure, Minecraft-free, unit-testable helper in `EaseRotation`:

```java
/** Floor the distance-scaled duration so the average angular speed never
 *  exceeds maxDegPerSec. maxDegPerSec <= 0 disables the cap (old behavior).
 *  Pure; no Minecraft types. */
public static long capDuration(long scaledMs, double pythDeg, double maxDegPerSec) {
    if (maxDegPerSec <= 0) return scaledMs;
    long floor = (long) Math.ceil(pythDeg / maxDegPerSec * 1000.0);
    return Math.max(scaledMs, Math.max(1L, floor));
}
```

`scaleDurationByDistance` is left untouched (its tests stay green); the cap is a
wrapper applied on top of it.

In `SuperMiner.scheduleTransition`, at **both** hop sites (hop1 and the settle
hop2), replace the bare `scaleDurationByDistance(...)` call with:

```java
double angle = EaseRotation.pythagoras(dYaw, dPitch);
long scaled  = EaseRotation.scaleDurationByDistance(angle, base);
long dur     = EaseRotation.capDuration(scaled, angle, maxTurnSpeed.get());
boolean big  = dur > scaled;   // cap stretched it => a large/opposite turn
```

(hop2 uses `base * 2L` and its own delta, exactly as today, then the same
`capDuration`.)

At `maxTurnSpeed = 240 deg/s`: a 180 deg turn floors to 750 ms (was ~450 ms), a
90 deg turn to ~375 ms, and turns below ~60 deg are never capped — they keep their
current snappy timing.

**Interaction check:** the sweep's `TRAVEL_CAP_TICKS = 100` (5 s) bounds how long a
target may go un-landed. Even a 180 deg turn at the lowest useful cap (60 deg/s ->
3 s) lands well inside 5 s, so a slower turn will not make the sweep abandon the
target. The setting slider therefore starts at 60 (see below).

### Part 2 - Gentle start for large turns (`SuperMiner`)

The same `big` flag selects the easing curve for that hop:

```java
Ease ease = big ? Ease.EASE_IN_OUT_SINE : Ease.pick(rotRandom);
```

Large turns start from rest (ease-in-out); small nudges keep the current varied
ease-out curves. This retires `EASE_OUT_CIRC`'s infinite start exactly where it hurt
— on big angles. The Bezier bow (`curveMult` / `curve-amount`) is unchanged and
composes with either curve. One setting controls both Part 1 and Part 2.

### Part 3 - Pause only the breaking (`SweepAimController` + `SuperMiner`)

`SweepAimController.tick` gains an `accrueStuck` flag so a rested target is not
counted toward the "stuck" exclusion while breaking is paused (the reason the old
code froze the whole sweep):

```java
public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates) {
    return tick(curYaw, curPitch, candidates, true);   // existing callers/tests unchanged
}

public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates,
                           boolean accrueStuck) {
    tickExclusions();
    pruneStaleExclusions(candidates);
    Candidate target = find(candidates, targetId);
    boolean retargeted = false;
    if (accrueStuck && target != null) {   // dwell/travel budget + exclusion only when breaking
        boolean onTarget = angularDistance(curYaw, curPitch, target.yaw(), target.pitch()) <= DEAD_ZONE_DEG;
        if (onTarget ? ++dwellTicks > targetBudget(target) : ++travelTicks > TRAVEL_CAP_TICKS) {
            excluded.put(targetId, exclusionTtl);
            target = null;
        }
    }
    // ...selection + onTarget/decision unchanged...
}
```

The selection, `onTarget`, and returned `TargetDecision` are unchanged, so the head
keeps aiming exactly as before — only the anti-stuck accrual is suppressed while
paused.

In `SuperMiner.tickMining`, remove the early-return freeze block. Compute once:

```java
boolean breakPaused = pauseMiningWhileMoving.get() && isPlayerMoving();
```

- Sweep call becomes `sweep.tick(serverYaw, serverPitch, candidates, !breakPaused)`
  (the `rotate.get()` branch). `scheduleTransition` on target change and
  `driveRotation = true` stay as-is, so the head glides to the block normally.
- Gate the break actions instead of freezing:

  ```java
  if (breakPaused) {
      mineBlockHold(false);          // LMB up, resets hold-reset bookkeeping; head still aims
  } else {
      switch (mineMode.get()) { case Hold -> ...; case Click -> ...; case Adaptive -> ...; }
  }
  if (!breakPaused && useSneak.get() && mc.options != null) mc.options.sneakKey.setPressed(true);
  ```

- The pause no longer resets `prevSweepTargetId` (no freeze/resume, so no fresh
  from-scratch turn). Resets on `onActivate` and on entering MINING are unchanged.
- The empty-candidate grace block already does `mineBlockHold(!(paused))`; it stays.

**Steering safety:** `auto-walk` presses movement keys only in `tickWalking` /
`tickReturning`, never in MINING, so keeping the head on the block during MINING
cannot steer the pathfinder off its path. If the user *manually* walks during
mining, the head still aims at the block (movement yaw follows the aim) — the
intended "keep aiming" behavior.

### Setting (Rotation group, next to `transition-time`)

```java
private final Setting<Double> maxTurnSpeed = sgRotation.add(new DoubleSetting.Builder()
    .name("max-turn-speed")
    .description("Cap the mining head-turn speed (deg/sec). Large turns to off-course blocks are stretched to stay under it and start gently. 0 = no limit (old snap).")
    .defaultValue(240)
    .min(0).max(1000).sliderRange(60, 600)
    .visible(rotate::get)
    .build()
);
```

(`DoubleSetting` and `Setting` are already imported.) `0` (typed) disables the cap
and the gentle-start override, restoring today's behavior exactly.

## Testing

- `EaseRotationTest` (extend):
  - `capDuration` with `maxDegPerSec <= 0` returns `scaledMs` unchanged.
  - Small angle where `scaledMs` already exceeds the floor -> returns `scaledMs`
    (not capped).
  - Large angle where the floor dominates -> returns the floor, ~`ceil(angle /
    maxDegPerSec * 1000)`, and `>= scaledMs`.
  - Monotonic: larger angle at a fixed cap yields a >= duration.
  - Existing `scaleDurationByDistance` tests stay unchanged/green.
- `SweepAimControllerTest` (extend):
  - `accrueStuck = false`: a target rested on well past its budget is **not**
    excluded and stays selected across many ticks.
  - `accrueStuck = true` (and the 3-arg overload): exclusion still fires exactly as
    today (guard against regression).

## Files touched

- `src/main/java/ru/smole/addon/feature/superminer/EaseRotation.java` — add
  `capDuration`.
- `src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java` — add
  the `accrueStuck` overload; gate the stuck-accrual block.
- `src/main/java/ru/smole/addon/feature/SuperMiner.java` — `max-turn-speed`
  setting; `capDuration` + gentle-ease in `scheduleTransition` (both hops); rewrite
  the `pause-mining-while-moving` branch in `tickMining` to pause only breaking.
- `src/test/java/ru/smole/addon/feature/superminer/EaseRotationTest.java` — cap tests.
- `src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java` —
  `accrueStuck` tests.

## Manual verification (dev client, `./gradlew runClient`)

1. **Big turns:** on a field with blocks behind you, watch a ~180 deg switch — the
   head should start gently and sweep at a bounded speed, not snap. Set
   `max-turn-speed` to 0 and confirm the old whip returns.
2. **Small nudges:** adjacent blocks should still retarget quickly (not sluggish).
3. **Pause only breaking:** enable `pause-mining-while-moving`, walk around the
   area — the head should keep smoothly tracking the next block with LMB up and no
   stutter; stop and confirm breaking resumes with the head already on target.

## Superseded docs to remove

`docs/superpowers/plans/2026-07-03-superminer-turn-ramp-and-aim-scatter.md` and
`docs/superpowers/specs/2026-07-03-superminer-turn-ramp-and-aim-scatter-design.md`
describe the frame-counted ramp + `AimJitter` approach that was implemented and
then removed (`git 353a264` then `20abd56`). They are untracked and stale; delete
them so they do not mislead.
