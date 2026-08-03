# SuperMiner movement / aim overhaul — design

Date: 2026-08-03
Status: approved, in implementation
Config this targets: `mine-mode = Sweep`, `use-pathfinder = true`, `auto-walk = true`.

Seven field-reported defects. All root causes below were read from source or from the
Minecraft 1.21.11 mapped bytecode; none are inferred.

---

## 1. Camera shake at low frame rate (report #4)

### Root cause — confirmed from bytecode

`applyRotationFrame` (`SuperMiner.java:3163`) runs from `onRender(Render3DEvent)` and writes
`mc.player.setYaw/setPitch` (`:3279-3280`). It never advances `lastYaw` / `lastPitch`.

The camera renders `Camera.update → Entity.getYaw(float) → getLerpedYaw →
MathHelper.lerpAngleDegrees(tickProgress, lastYaw, getYaw())`, and `lastYaw` is
re-snapshotted **once per tick** in `LivingEntity.baseTick`. Vanilla's own per-frame look
path, `Entity.changeLookDirection`, advances `lastYaw` by the *same* delta it adds to `yaw`
(bytecode offsets 68/74) precisely so that mouse look is not lerped.

So the rendered angle is `lastYaw + tickProgress * wrap(yaw - lastYaw)` against a stale
anchor: inside every tick the rendered angular velocity ramps 0 → 2× the true rate and
resets at the tick boundary. Positional ripple amplitude is `v/80` ≈ **6.25°** at
`sweep-speed` 500. At 60 fps this is a dense, regular vibration; at low fps the sampling
phase inside each tick aliases, so consecutive frames render wildly unequal — sometimes
reversed — steps.

Second, independent mechanism below ~7 fps: `RotationSlew.MAX_FRAME_SEC = 0.1` sends
**every** frame into the stall branch, which zeroes the carried velocity while the command
keeps advancing at wall-clock rate. The critically damped tracker degenerates into an
acceleration-limited bang-bang seeker whose wrapped error periodically flips sign. Measured
(standalone simulation of `RotationSlew` at a 500 °/s command, tau 40 ms, ceiling 900 °/s):
60/30/20/12/10.1 fps track with zero lag; 9 fps → 3.3° lag; 8 fps → 6.6°; 6 fps → 420° lag
with two sign reversals and per-frame steps of −60 / +77.

### Fix

1. `mc.player.updateLastAngles()` immediately after the `setYaw/setPitch` pair in
   `applyRotationFrame`, and at the deactivate restore (`:1487-1488`). The method is
   `public` in 1.21.11 — no mixin or accessor needed.
2. Clamp the Sweep glide `dtSec` (`:3184-3186`) to `RotationSlew.MAX_FRAME_SEC` so the
   command cannot outrun the head the slew is permitted to integrate.
3. Reset `lastSweepFrameMs` and `lastJitterFrameMs` alongside `lastRotFrameMs` in all three
   not-driving branches (`:3170-3172`, `:3211-3213`, `:3273-3275`).
4. `RotationSlew.advance` separates "slow client" from "stall": clamp `dtSec` to
   `MAX_FRAME_SEC` as before, but only discard the carried velocity when the gap exceeds
   `STALL_FRAME_SEC` (0.3 s). Below that the tracker keeps its velocity state and stays a
   damped tracker instead of a bang-bang seeker.

Tests: `RotationSlewTest` gains cases at dt = 0.125 / 0.166 / 0.25 (today the highest is
0.0999 — one millisecond short of the regime that breaks).

---

## 2. Head turns the long way round (report #1)

### Root cause — confirmed

Not a wrap bug. Every yaw delta in the tree is correctly wrapped; `AimModulo360Test` pins
the invariant and passes.

The bearing itself is ill-conditioned. `getYaw(Vec3d)` (`SuperMiner.java:5430`) is
`atan2(dz, dx) - 90` over the **horizontal** eye-to-aim-point offset. For an own-column or
underfoot target that offset is sub-block, so the yaw is numerical noise that sweeps the
full circle for a quarter block of body drift, at a pitch where the crosshair barely moves.

Worked example from the investigation: player at `(100.62, 200.44)` over block
`(100, 63, 200)`; aim point `(100.5, 63.95, 200.5)` → yaw **+63.4°**, pitch 85.4°. Creep the
body 0.24 blocks to `(100.38, 200.56)` → yaw **−116.6°**. A 180° swing of the commanded yaw
for a quarter block of drift.

`findVisibleAimPoint` deliberately produces these targets (`:5351-5352` returns
`blockCenter + (0, 0.45, 0)` for `dy < -1 && horizDist < 1.5`) and `pitchWithinLimits`
explicitly exempts them (`ownColumnDig`, `:5386`), so they are common: dig-down, layer
mining, descent depth cap.

Compounding: `SweepAimController.angularDistance` (`:250-254`) treats one degree of yaw at
pitch 85° as worth the same as one degree at pitch 0°, though it moves the crosshair ~1/11
as far. Every "is this a big turn" decision — the dead zone, `SWEEP_ENDPOINT_REACHED_DEG`,
`sweepStepSpeed`, `RotationSnapPolicy` — therefore mis-scores a meaningless swing as a
large turn and commands it at full speed.

### Fix — new pure `AimConditioningPolicy`

```java
public static final double DEGENERATE_HORIZ = 0.8;   // blocks
public static boolean degenerate(double horizDist);
public static float conditionYaw(float currentYaw, float rawYaw, double horizDist);
public static float screenAngle(float yaw1, float pitch1, float yaw2, float pitch2);
```

* `conditionYaw` returns `rawYaw` when well-conditioned and `currentYaw` otherwise — a
  near-vertical aim needs pitch only, so the head simply does not turn.
* `screenAngle` is `hypot(wrap(dYaw) * cos(meanPitch), dPitch)` with the mean pitch clamped
  to ±89.5°, i.e. how far the crosshair actually travels on screen.

Wiring: `SuperMiner.getYaw(Vec3d)` conditions against `serverYaw`; the endpoint-reached
check, the pass-speed decision and the sweep dead zone switch to `screenAngle`. The plain
`angularDistance` stays for the existing selection tests it pins.

---

## 3. Strange block order / walks to the far block (report #5)

### Root cause — confirmed

Three independent "far beats near" rules, all deliberate:

1. `SweepPassPolicy.farthestOnSide` (`SweepPassPolicy.java:94-107`) **maximises** angular
   distance on the committed side within a 50° stroke cap. Player distance is not in the
   comparator at all.
2. The winner is latched in `sweepEndpointId` and re-selected every tick until the head is
   within `SWEEP_ENDPOINT_REACHED_DEG` = 8° (`SuperMiner.java:2777-2785`).
3. `passage-first` (default on) narrows the pool to `feetY` / `feetY+1` **before** anything
   else is considered (`:2822-2826`), and the frozen cone `|yaw − sweepFaceYaw| ≤ sweep-arc`
   narrows it again — a near block one level up, or 50° off the frozen face, is invisible.

Concrete failure: one block 1.2 blocks away at 6° off the head, another 4.4 blocks away at
44°. `farthestOnSide` picks the 4.4-block one, glides 44° across air because the two are not
collinear, and — the direction being committed — then has to turn back across the whole arc.
This is also the visible half of report #1.

The intent is right for a solid wall (aim far, mow through everything on the line); it
degrades to the reported symptom whenever the mass is not contiguous along the glide line.

### Fix — value-based pass selection

`SweepPassPolicy.pick` scores every admissible endpoint by *blocks harvested per degree
turned*, with a fixed re-aim overhead so a long productive pass still beats a short one:

```
turn    = screenAngle(head, c)                       // skip if > maxStrokeDeg
harvest = 1 + |{ other candidates within CORRIDOR_DEG of the segment head→c,
                 projecting into (0, 1] along it }|
value   = harvest / (turn + REAIM_COST_DEG)
value  *= DIRECTION_BONUS  when c lies on the committed side
```

`REAIM_COST_DEG = 15`, `CORRIDOR_DEG = 8`, `DIRECTION_BONUS = 1.25`.

Behaviour this produces:

* Solid face, five collinear blocks at 10…50°: endpoint 50 scores `5/65 = 0.077`, endpoint
  10 scores `1/25 = 0.040`. The far endpoint still wins — the lawnmower and its ~20 BPS are
  intact.
* Scatter, one block at 5° and one at 45°: `1/20 = 0.050` vs `1/60 = 0.017`. The near one
  wins.
* Face plus a stray behind: the face still wins; the stray is picked up when the face is
  spent.

Direction commitment becomes a 25 % bonus instead of a hard filter, so a 5° turn to the
"wrong" side is no longer refused in favour of a 45° turn to the committed side.
`passage-first` likewise becomes a score bonus rather than a pool filter, so body-level
blocks still open a corridor first without making a near block one level up unselectable.
The endpoint latch is kept (it is the anti-jitter) but is dropped when the pass has lost its
harvest — i.e. when the blocks along its corridor are gone.

---

## 4. Turn, then run (report #3)

### Root cause — confirmed

Two hard binary gates:

* `SuperMiner.moveToward:3951-3956` — `if (!facingHeading(yaw, targetYaw, 30f)) { forward =
  jump = sprint = false; return; }`
* `PathExecutor.tick:277-283` — same rule at `WALK_ALIGN_DEG = 30f`, additionally zeroing
  strafe.

The turn that must clear them is slow and restarts from rest on every WALKING entry:
`parkWalkTurn` (`:1578-1583`) puts `RotationController` into REST with `curSpeed = 0`, so
`followFrom` re-arms the 0.25 s ramp. At defaults (cruise 320 °/s, accel 1280 °/s²) a 180°
retarget stands still for ~0.59 s (≈12 ticks) and then switches forward+sprint on in a
single tick.

Secondary: `moveToward`'s arrived branch (`:3902-3906`) and facing gate (`:3952-3955`)
release forward/jump/sprint but **not** `left`/`right`/`back`, which the obstacle branch
(`:4012-4022`) may have left pressed — so after any sidestep the bot crab-walks sideways for
the whole turn.

There is also no partial concurrency anywhere: the simple walker presses `forwardKey` only
and actively clears the strafe keys, so once the gate opens the only available motion is
full speed straight along the crosshair — literally "pressed W and steered with the mouse",
which is what the report says must not happen.

### Fix — new pure `WalkSteerPolicy`

Vanilla movement is digital: `KeyboardInput.tick` builds `PlayerInput` from the raw key
states, so the only travel directions available are the eight WASD octants **relative to the
body yaw**. So quantise the desired travel bearing to those octants instead of gating on it:

```
e = wrap(headingYaw - bodyYaw)
|e| ≤ 22.5   → W
|e| ≤ 67.5   → W + (D if e>0 else A)
|e| ≤ 112.5  → (D if e>0 else A)
|e| ≤ 157.5  → S + (D if e>0 else A)
otherwise    → S
```

`sprintOk` only when W is held (`|e| ≤ 67.5`) — vanilla's `canStartSprinting` requires
`hasForwardMovement()`.

The body therefore travels toward the target from the first tick while the head turns at its
own human rate, and the key pattern is a real WASD combination rather than W-plus-mouse.
Both walkers use the one policy; the 30° constant disappears from both.

Also: hoist a strafe/back release before both early returns in `moveToward`, and do not
re-arm the ramp in `parkWalkTurn` when the held heading is already roughly right.

---

## 5. Spacebar unused on long approaches (report #2)

### Root cause — confirmed

Jump exists only as a one-block climbing primitive. `moveToward`'s only take-off
(`:3984-3996`) requires `blocked` plus `ClimbPolicy.mountable`; `PathExecutor`'s conditions
(`:225-256`) are all obstacle/terrain. No jump decision anywhere reads distance to the
destination. Sprint-jump is structurally impossible: `PathExecutor.java:265` requires
`&& !input.jump`, and `moveToward` drops sprint on both hop paths (`:3941`, `:3965`).

Separately, `PathExecutor.sprintDistance` (default 3.0) is compared against the **current
waypoint** (`:170`, `:187`, `:265`), and `setSprintDistance` is never called from
`SuperMiner`, so on any non-smoothed A* route — where waypoints are adjacent cells ~1.0–1.4
blocks apart — the executor can never sprint at all.

### Fix — new pure `TravelGaitPolicy` + one setting

New setting `sprint-jump-distance` (int, default **10**, 0 = off), separate from
`allow-jump` so turning travel-hopping off does not disable step-up climbing.

```java
public record Gait(boolean sprint, boolean jump) {}
public static Gait decide(double distToDestination, float yawErrorDeg, boolean onGround,
                          boolean headroomClear, boolean horizontalCollision,
                          boolean sprintAllowed, boolean jumpAllowed,
                          double sprintJumpDistance, int hopIndex);
```

* `sprint` = allowed ∧ ¬collision ∧ `|e| ≤ 67.5` (W held).
* `jump` = allowed ∧ `sprintJumpDistance > 0` ∧ `dist > sprintJumpDistance` ∧ onGround ∧
  headroom ∧ ¬collision ∧ `|e| ≤ 45` ∧ `hopIndex % 5 != 4` — one landing in five is skipped
  so the cadence is not a metronome.

Sprint is kept asserted across the jump (drop the `!input.jump` term). Distance is measured
to the **destination**, not the current waypoint; `setSprintDistance` gets wired.

Vanilla note read from bytecode: `canStartSprinting` fails while `horizontalCollision` is
true, so a travel hop must be taken *before* wall contact, never at it.

---

## 6. Locked gaze during the approach (report #7)

### Root cause — confirmed on every point

* The walk target is recomputed every tick (`turnTowardWalk` from `moveToward:3913` and
  `applyPathfindingMovement:4375-4377`) and re-applied every frame (`:3208-3219`).
* `WalkMath.computeWalkPitch` aims at the destination's **upper face from the live eye Y**.
  A jump raises the eye ~1.25 blocks against a distance padded to ≥ 4.0, so the head pitches
  down by up to ~17° during the ascent and back up on landing — an exact counter-rotation
  that pins the crosshair through the whole arc. That is the physically impossible part.
* Nothing gates the gaze on distance: the head tracks the destination from the first tick of
  the walk to the last.
* `RotationController` FOLLOW brakes to a dead stop exactly on target and REST then tracks a
  moving target with zero error, and the `wobble`/`jitter` humanisers are gated to
  `MINING && Sweep` — so the state where the bot is most visible to other players has the
  most rigid, noise-free head in the module.
* In Sweep the aim is exactly `getYaw/getPitch` of one memoised point with no scatter.

### Fix — new pure `WalkGazePolicy`

```java
public static final float DRIFT_DEG = 12f;
public static boolean shouldReAim(boolean holding, float heldYaw, float desiredYaw,
                                  double distToTarget, double miningRange);
```

Aim once on entering the approach, then hold the heading; re-aim only when the bearing has
drifted past `DRIFT_DEG`, or when the target comes inside `range` and a break is actually
possible. The eye height used for the walk pitch is latched at aim time, so vertical body
motion moves the view instead of being compensated away. The wobble/jitter block moves out
from under the `MINING && Sweep` guard and gets a slower, wider walking variant.

---

## 7. Abandon a thinned layer and dig down (report #6)

### Root cause — confirmed

Dig-down is emergent, not a state: `descendNow` only removes competitors from the candidate
pool. Its trigger requires `upperReachable ≤ 3` counted over the **whole range sphere** and
`floorMass ≥ 5` vertically contiguous own-column blocks, so "a few blocks left on this
layer" in the user's sense typically still measures 5–15 and the trigger stays off.

More importantly there is **no horizontal stance code anywhere in the module** — verified by
enumerating every key press in `SuperMiner.java`. The hitbox is 0.6 wide and the hole is
1×1, so the body falls only when its centre is inside `[0.3, 0.7]` on both axes: ~16 % of
uniformly distributed stopping positions. Every stopping rule leaves it outside that window
most of the time (`moveToward` returns at 0.5 from the centre, `PathExecutor` at
`reachDistance` 0.8, and the creep pins the body ~0.2 off-centre against a wall).

That makes the descent self-cancelling after exactly one block: `computeDescendNow`
re-evaluates the column at the live feet position each tick, so once the first floor block
breaks and the player has *not* fallen, depth 1 is air, `floorMass` = 0, the far upper crumbs
are re-admitted to the pool and the miner goes back to trekking after them — precisely the
reported behaviour.

`tickCreepIntoWall` is deliberately disabled over a pit (`wallInFront` probes the mine set at
body height and returns false), so at the moment the stance matters there is nothing driving
the body at all.

Finally, a straight-down block is structurally unselectable by the dense branch: the frozen
cone and the `passage-first` body-level filter exclude it, and its aim yaw is the degenerate
bearing of report #1.

### Fix

1. **Trigger** — compare the upper work *within stepping distance* against the mass below,
   instead of a fixed `≤ 3` over the whole sphere. Column contiguity stays: it is the safety
   guarantee that every block mined drops the player onto the next solid one, so a descent
   can never breach a thin crust over a cave, void or lava.
2. **Stance** — new pure `DigDownStancePolicy`:

   ```java
   public static final double HALF_WIDTH = 0.3;
   public static final double MARGIN     = 0.08;
   public static final double LOW        = 0.38;   // HALF_WIDTH + MARGIN
   public static final double HIGH       = 0.62;   // 1 - LOW
   public static boolean centred(double fracX, double fracZ);
   public record Nudge(double dx, double dz) {}
   public static Nudge nudge(double fracX, double fracZ);
   ```

   The caller converts the world-space nudge to a bearing and feeds it through
   `WalkSteerPolicy`, so the same octant quantiser drives the stance keys. Not perfectly
   centred — a window with margin, as specified.
3. **Selection** — an own-column dig tier alongside the front-drill tier, active while
   `descendNow()` holds, so the sweep can actually pick the block underfoot.

---

## Cross-cutting

* Every decision lives in a pure, Minecraft-free `*Policy` class under
  `feature/superminer/` with a mirroring JUnit 5 test — the established pattern for all 30
  existing policy classes. World probes stay in `SuperMiner`.
* Build on **JDK 21** (`JAVA_HOME=$(/usr/libexec/java_home -v 21)`); JDK 25 breaks Lombok
  1.18.30 with a bare `ExceptionInInitializerError`.
* The 548 existing tests must stay green; comparator changes update their pinning tests
  deliberately, never by deletion.
* Implementation order: #1 (camera) and #2 (aim conditioning) first — without conditioned
  yaw, any dig-down from #7 spins the head. Then gaze → pass selection → steering → gait →
  dig-down.

### Field verification

The change set cannot be fully verified offline. Turn `diagnostics` on and read:
`BPS` / `down` / `flat` (pass selection did not cost throughput; a dig-down that never falls
shows `down~1` then `flat` again), `cand~` (which sweep branch is running), `wpr` (walking
past reachable blocks), `wlk` (per-branch walking census), `depth d/cap`.
