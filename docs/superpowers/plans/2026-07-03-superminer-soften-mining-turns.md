# SuperMiner Soften Mining Turns Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the SuperMiner mining head-turn stop snapping on large/off-course turns, and make `pause-mining-while-moving` pause only the breaking (keep the head smoothly aiming).

**Architecture:** Three additions. (1) A pure angular-speed floor `EaseRotation.capDuration` that stretches a hop's duration so its average speed stays under a cap; wired into `SuperMiner.scheduleTransition` at both hop sites, which also switch large turns to a gentle `EASE_IN_OUT_SINE` start. (2) A `boolean accrueStuck` overload on the pure `SweepAimController.tick` that suppresses the anti-stuck budget while paused. (3) A rewrite of the `pause-mining-while-moving` branch in `SuperMiner.tickMining` that keeps aiming and only gates the break. All gated by a new `max-turn-speed` setting that is an exact no-op at 0.

**Tech Stack:** Java 17 source, Fabric/Meteor addon, JUnit 5 (`useJUnitPlatform()`), Gradle wrapper. `EaseRotation` and `SweepAimController` are pure (no Minecraft types) so they are unit-testable.

## Global Constraints

- Build/test must run under **JDK 21** — the default JDK 25 breaks Lombok annotation processing. Prefix every Gradle command: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew ...`.
- Pure logic classes (`EaseRotation`, `SweepAimController`) must contain **no Minecraft/Meteor imports** — this is what keeps them unit-testable.
- The new setting lives in the existing **Rotation** `SettingGroup` (`sgRotation`) and is `visible(rotate::get)`.
- Test packages mirror `src/main/java` under `src/test/java` (package `ru.smole.addon.feature.superminer`).
- The feature is an exact no-op when `max-turn-speed` is 0 (no cap, no gentle-start override) and when `pause-mining-while-moving` is off.

---

## File Structure

- `src/main/java/ru/smole/addon/feature/superminer/EaseRotation.java` — **modify**: add pure `capDuration(long, double, double)` (leaves `scaleDurationByDistance` untouched).
- `src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java` — **modify**: add a `tick(float,float,List,boolean)` overload; the old 3-arg `tick` delegates with `true`; gate the anti-stuck block on the flag.
- `src/main/java/ru/smole/addon/feature/SuperMiner.java` — **modify**: `max-turn-speed` setting; `capDuration` + gentle-ease in `scheduleTransition` (both hops); rewrite the `pause-mining-while-moving` branch in `tickMining`.
- `src/test/java/ru/smole/addon/feature/superminer/EaseRotationTest.java` — **modify**: `capDuration` tests.
- `src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java` — **modify**: `accrueStuck` tests.

---

## Task 1: `EaseRotation.capDuration` (pure + tested)

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/EaseRotation.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/EaseRotationTest.java`

**Interfaces:**
- Consumes: nothing (pure).
- Produces: `static long EaseRotation.capDuration(long scaledMs, double pythDeg, double maxDegPerSec)` — returns `scaledMs` when `maxDegPerSec <= 0`; otherwise `max(scaledMs, max(1, ceil(pythDeg / maxDegPerSec * 1000)))`, i.e. the distance-scaled duration floored so the average angular speed never exceeds `maxDegPerSec`.

- [ ] **Step 1: Write the failing tests**

In `EaseRotationTest.java`, insert these four tests before the closing brace of the class (after `clear_deactivates`). The existing imports (`assertEquals`, `assertTrue`) cover them.

```java
    @Test
    void cap_disabled_returns_scaled_unchanged() {
        assertEquals(500L, EaseRotation.capDuration(500L, 180.0, 0.0));
        assertEquals(500L, EaseRotation.capDuration(500L, 180.0, -1.0));
    }

    @Test
    void small_turn_is_not_capped() {
        // 20 deg at 240 deg/s needs ~84 ms; scaled 300 ms already exceeds it -> unchanged.
        assertEquals(300L, EaseRotation.capDuration(300L, 20.0, 240.0));
    }

    @Test
    void large_turn_is_floored_to_the_speed_cap() {
        // 180 deg at 240 deg/s -> ceil(180/240*1000) = 750 ms > scaled 450 -> floored.
        long dur = EaseRotation.capDuration(450L, 180.0, 240.0);
        assertEquals(750L, dur);
        assertTrue(dur >= 450L);
    }

    @Test
    void cap_duration_is_monotonic_in_angle() {
        long small = EaseRotation.capDuration(1L, 45.0, 120.0);
        long large = EaseRotation.capDuration(1L, 170.0, 120.0);
        assertTrue(large >= small, "larger angle -> >= duration: " + large + " vs " + small);
    }
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*EaseRotationTest"`
Expected: FAIL — compilation error, `cannot find symbol: method capDuration(long,double,double)`.

- [ ] **Step 3: Add the `capDuration` method**

In `EaseRotation.java`, add this method directly **after** the existing `scaleDurationByDistance` method (and before the final class closing brace):

```java
    /** Floor the distance-scaled duration so the average angular speed never
     *  exceeds maxDegPerSec. maxDegPerSec &lt;= 0 disables the cap (returns
     *  scaledMs unchanged). Pure; no Minecraft types. */
    public static long capDuration(long scaledMs, double pythDeg, double maxDegPerSec) {
        if (maxDegPerSec <= 0) return scaledMs;
        long floor = (long) Math.ceil(pythDeg / maxDegPerSec * 1000.0);
        return Math.max(scaledMs, Math.max(1L, floor));
    }
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*EaseRotationTest"`
Expected: PASS (all tests, including the pre-existing `distance_scaling_buckets` etc.).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/EaseRotation.java \
        src/test/java/ru/smole/addon/feature/superminer/EaseRotationTest.java
git commit -m "feat(superminer): EaseRotation.capDuration angular-speed floor"
```

---

## Task 2: `SweepAimController.tick` accrueStuck overload (pure + tested)

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java`

**Interfaces:**
- Consumes: existing `SweepAimController` internals.
- Produces: `TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates, boolean accrueStuck)` — same selection/onTarget/decision as the 3-arg `tick`, but when `accrueStuck` is false the dwell/travel budgets do not advance and no target is excluded. The existing 3-arg `tick` now delegates with `accrueStuck = true` (behavior unchanged for all current callers/tests).

- [ ] **Step 1: Write the failing tests**

In `SweepAimControllerTest.java`, insert these two tests before the closing brace of the class (after `wrapDegrees_matches_convention`). Existing imports cover them.

```java
    @Test
    void paused_sweep_does_not_exclude_a_rested_target() {
        // Breaking paused (accrueStuck=false): a target rested on well past its
        // dwell budget must stay selected — the sweep must not burn it as stuck.
        SweepAimController c = new SweepAimController(3, 5, new Random(42));
        List<Candidate> one = List.of(new Candidate(7L, 1f, 0f));
        for (int i = 0; i < 20; i++) {
            TargetDecision d = c.tick(1f, 0f, one, false);
            assertEquals(7L, d.targetId(), "rested target survives paused tick " + i);
            assertEquals(7L, c.targetId());
        }
    }

    @Test
    void accrue_stuck_true_matches_the_three_arg_overload() {
        // The 4-arg tick with accrueStuck=true still excludes at tick 5
        // (failsafe=3, breakTicks=1 -> budget 3; counter 4 > 3), same as 3-arg.
        SweepAimController c = new SweepAimController(3, 5, new Random(42));
        List<Candidate> one = List.of(new Candidate(7L, 1f, 0f));
        for (int i = 0; i < 4; i++) {
            c.tick(1f, 0f, one, true);
            assertEquals(7L, c.targetId());
        }
        c.tick(1f, 0f, one, true); // dwell exceeds budget -> excluded
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*SweepAimControllerTest"`
Expected: FAIL — compilation error, `no suitable method found for tick(float,float,List,boolean)`.

- [ ] **Step 3: Add the overload and delegate the 3-arg tick**

In `SweepAimController.java`, replace the current method header:

```java
    public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates) {
        tickExclusions();
```

with (adds a delegating 3-arg method, a doc'd 4-arg method, then continues the existing body):

```java
    public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates) {
        return tick(curYaw, curPitch, candidates, true);
    }

    /**
     * As {@link #tick(float, float, List)}, but when {@code accrueStuck} is false
     * the dwell/travel budgets do not advance and no target is excluded — used
     * while breaking is paused (pause-mining-while-moving) so the head can keep
     * resting on a target during the walk without the sweep burning it as
     * "stuck". Selection, onTarget, and the returned decision are unchanged.
     */
    public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates,
                               boolean accrueStuck) {
        tickExclusions();
```

- [ ] **Step 4: Gate the anti-stuck block on the flag**

In the same method, replace:

```java
        // Anti-stuck: dwell (rest) budget scales with break time and counts only
        // while resting on the target; the travel cap abandons targets never
        // landed on. Unchanged from the interpolating predecessor.
        if (target != null) {
```

with:

```java
        // Anti-stuck: dwell (rest) budget scales with break time and counts only
        // while resting on the target; the travel cap abandons targets never
        // landed on. Suppressed while breaking is paused (accrueStuck == false).
        if (accrueStuck && target != null) {
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*SweepAimControllerTest"`
Expected: PASS (all tests, including the pre-existing stuck/travel/budget tests that use the 3-arg overload).

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java \
        src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java
git commit -m "feat(superminer): SweepAimController.tick accrueStuck flag for paused mining"
```

---

## Task 3: Speed cap + gentle ease in `scheduleTransition` + `max-turn-speed` setting

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: `EaseRotation.capDuration(long,double,double)` (Task 1); existing `EaseRotation.scaleDurationByDistance`, `EaseRotation.pythagoras`, `Ease.EASE_IN_OUT_SINE`, `Ease.pick`.
- Produces: new setting `max-turn-speed` (`Setting<Double>` field `maxTurnSpeed`). No new public API.

- [ ] **Step 1: Add the `max-turn-speed` setting**

In `SuperMiner.java`, find the `transitionTimeRandom` setting block (in the Rotation settings region). Immediately **after** its closing `);` (and before the `curveAmount` setting), insert:

```java
    private final Setting<Double> maxTurnSpeed = sgRotation.add(new DoubleSetting.Builder()
        .name("max-turn-speed")
        .description("Cap the mining head-turn speed (degrees/second). Large turns to off-course blocks are stretched to stay under it and start gently. 0 = no limit (old snap).")
        .defaultValue(240.0)
        .min(0).max(1000).sliderRange(60, 600)
        .visible(rotate::get)
        .build()
    );
```

(`DoubleSetting` and `Setting` are already imported.)

- [ ] **Step 2: Cap the first hop's duration and pick a gentle ease for big turns**

In `scheduleTransition(BlockPos pos)`, replace:

```java
        long base = transitionTime.get() + (transitionTimeRandom.get() > 0
            ? rotRandom.nextInt(transitionTimeRandom.get() + 1) : 0);
        float dYaw = SweepAimController.wrapDegrees(h1Yaw - serverYaw);
        float dPitch = h1Pitch - serverPitch;
        long dur = EaseRotation.scaleDurationByDistance(EaseRotation.pythagoras(dYaw, dPitch), base);
        float curve = curveAmount.get().floatValue();

        miningRot.clear();
        miningRot.queue(new EaseRotation.Step(h1Yaw, h1Pitch, dur,
            Ease.pick(rotRandom), (rotRandom.nextBoolean() ? 1f : -1f) * curve));
```

with:

```java
        long base = transitionTime.get() + (transitionTimeRandom.get() > 0
            ? rotRandom.nextInt(transitionTimeRandom.get() + 1) : 0);
        float dYaw = SweepAimController.wrapDegrees(h1Yaw - serverYaw);
        float dPitch = h1Pitch - serverPitch;
        double cap = maxTurnSpeed.get();
        double angle1 = EaseRotation.pythagoras(dYaw, dPitch);
        long scaled1 = EaseRotation.scaleDurationByDistance(angle1, base);
        long dur = EaseRotation.capDuration(scaled1, angle1, cap);
        // The cap stretching the duration marks a large/opposite turn: start it
        // from rest (ease-in-out) instead of a front-loaded ease-out that snaps.
        boolean big1 = dur > scaled1;
        float curve = curveAmount.get().floatValue();

        miningRot.clear();
        miningRot.queue(new EaseRotation.Step(h1Yaw, h1Pitch, dur,
            big1 ? Ease.EASE_IN_OUT_SINE : Ease.pick(rotRandom),
            (rotRandom.nextBoolean() ? 1f : -1f) * curve));
```

- [ ] **Step 3: Cap the settle hop's duration and pick its ease the same way**

In the same method, replace the settle-hop block:

```java
            long dur2 = EaseRotation.scaleDurationByDistance(
                EaseRotation.pythagoras(SweepAimController.wrapDegrees(h2Yaw - h1Yaw), h2Pitch - h1Pitch),
                base * 2L);
            miningRot.queue(new EaseRotation.Step(h2Yaw, h2Pitch, dur2,
                Ease.pick(rotRandom), (rotRandom.nextBoolean() ? 1f : -1f) * curve));
```

with:

```java
            double angle2 = EaseRotation.pythagoras(
                SweepAimController.wrapDegrees(h2Yaw - h1Yaw), h2Pitch - h1Pitch);
            long scaled2 = EaseRotation.scaleDurationByDistance(angle2, base * 2L);
            long dur2 = EaseRotation.capDuration(scaled2, angle2, cap);
            boolean big2 = dur2 > scaled2;
            miningRot.queue(new EaseRotation.Step(h2Yaw, h2Pitch, dur2,
                big2 ? Ease.EASE_IN_OUT_SINE : Ease.pick(rotRandom),
                (rotRandom.nextBoolean() ? 1f : -1f) * curve));
```

- [ ] **Step 4: Build to verify it compiles and all tests pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL. (The cap math is unit-tested in Task 1; this wiring is verified by compilation. `SuperMiner` uses Minecraft types and is not unit-tested.)

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): cap mining turn speed and start big turns gently"
```

---

## Task 4: Pause only the breaking in `tickMining`

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: `SweepAimController.tick(float,float,List,boolean)` (Task 2); existing `pauseMiningWhileMoving`, `isPlayerMoving()`, `mineBlockHold(boolean)`, `useSneak`.
- Produces: no new API. Replaces the full-freeze pause branch with a break-only pause; the head keeps aiming.

- [ ] **Step 1: Replace the full-freeze pause block with a `breakPaused` flag**

In `tickMining()`, replace the entire freeze block:

```java
        if (pauseMiningWhileMoving.get() && isPlayerMoving()) {
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            rot.sync(serverYaw, serverPitch);
            if (miningRot != null) miningRot.clear();
            prevSweepTargetId = SweepAimController.NO_TARGET; // re-schedule on resume
            driveRotation = false;
            return;
        }
```

with:

```java
        // Pause-while-moving pauses only the breaking, not the aiming: the head
        // keeps smoothly tracking the target (no hand-back to manual, no snap on
        // resume). LMB still never fires while moving (the anti-cheat intent).
        // The sweep is told not to accrue its "stuck" budget while paused
        // (accrueStuck = !breakPaused) so a block the head rests on during the
        // walk is not burned as unmineable.
        boolean breakPaused = pauseMiningWhileMoving.get() && isPlayerMoving();
```

- [ ] **Step 2: Pass `!breakPaused` to both `sweep.tick` calls**

In `tickMining()`, in the `if (rotate.get())` branch, replace:

```java
            SweepAimController.TargetDecision d = sweep.tick(serverYaw, serverPitch, candidates);
```

with:

```java
            SweepAimController.TargetDecision d = sweep.tick(serverYaw, serverPitch, candidates, !breakPaused);
```

Then, in the `else` branch of that same `if (rotate.get())`, replace:

```java
            sweep.tick(serverYaw, serverPitch, candidates);
```

with:

```java
            sweep.tick(serverYaw, serverPitch, candidates, !breakPaused);
```

- [ ] **Step 3: Gate the break actions and sneak on `breakPaused`**

In `tickMining()`, replace the break switch and the sneak block:

```java
        switch (mineMode.get()) {
            case Hold ->
                // Hold means hold: LMB stays down for the entire MINING state.
                // Releasing it even for one tick — a crosshair raycast flicker, a
                // retarget gap — reads as a separate click and resets vanilla
                // break progress, so blocks never finish and get cycled through.
                mineBlockHold(true);
            case Click -> {
                BlockPos crosshair = getCrosshairBlock();
                if (crosshair != null && blocksToMineSet.contains(crosshair)) {
                    tapOnce(crosshair);
                }
            }
            case Adaptive -> tickAdaptiveBreak();
        }

        if (useSneak.get() && mc.options != null) {
            mc.options.sneakKey.setPressed(true);
        }
```

with:

```java
        if (breakPaused) {
            // Walking: keep aiming (above) but hold LMB up — do not break, and
            // do not force sneak (it would fight the walk).
            mineBlockHold(false);
        } else {
            switch (mineMode.get()) {
                case Hold ->
                    // Hold means hold: LMB stays down for the entire MINING state.
                    // Releasing it even for one tick — a crosshair raycast flicker, a
                    // retarget gap — reads as a separate click and resets vanilla
                    // break progress, so blocks never finish and get cycled through.
                    mineBlockHold(true);
                case Click -> {
                    BlockPos crosshair = getCrosshairBlock();
                    if (crosshair != null && blocksToMineSet.contains(crosshair)) {
                        tapOnce(crosshair);
                    }
                }
                case Adaptive -> tickAdaptiveBreak();
            }

            if (useSneak.get() && mc.options != null) {
                mc.options.sneakKey.setPressed(true);
            }
        }
```

- [ ] **Step 4: Build to verify it compiles and all tests pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL. (The `accrueStuck` behavior is unit-tested in Task 2; this wiring is verified by compilation and manual verification below.)

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): pause-while-moving pauses only breaking, keeps aiming"
```

---

## Manual verification (dev client, `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew runClient`)

With SuperMiner active on a mineable area:

1. **Big turns:** place mineable blocks behind you so a switch needs a ~180 deg turn — the head should start gently and sweep at a bounded speed, not snap. Set `max-turn-speed` to 0 and confirm the old whip returns.
2. **Small nudges:** adjacent blocks should still retarget quickly (not sluggish) at the default 240.
3. **Pause only breaking:** enable `use-pathfinder` then `pause-mining-while-moving`; walk around the area (WASD) while mining — the head should keep smoothly tracking the next block with LMB up and no stutter; stop moving and confirm breaking resumes with the head already on target.

---

## Self-Review

**Spec coverage:**
- Part 1 angular-speed cap (`EaseRotation.capDuration`, wired at both hops) → Task 1 + Task 3 Steps 2-3. ✅
- Part 2 gentle start for large turns (`EASE_IN_OUT_SINE` when `big`) → Task 3 Steps 2-3. ✅
- Part 3 pause only breaking (`accrueStuck` flag + `tickMining` rewrite) → Task 2 + Task 4. ✅
- `max-turn-speed` setting (default 240, 0 = off, slider 60-600, `visible(rotate::get)`) → Task 3 Step 1. ✅
- Tests: `capDuration` (Task 1), `accrueStuck` (Task 2). ✅
- Interaction check (`TRAVEL_CAP_TICKS` 5 s vs slowest capped turn) covered by the slider floor of 60 → 180 deg in 3 s. ✅

**Placeholder scan:** No TBD/TODO; every code step carries concrete code and exact JDK-21-prefixed commands. ✅

**Type consistency:** `capDuration(long,double,double)` (Task 1) matches the calls in Task 3 (`scaled1`/`angle1`/`cap` and `scaled2`/`angle2`). `tick(float,float,List,boolean)` (Task 2) matches both call sites in Task 4 (`!breakPaused`). `maxTurnSpeed` is `Setting<Double>`; `maxTurnSpeed.get()` unboxes to the `double cap` / `double maxDegPerSec` params. `Ease.EASE_IN_OUT_SINE` is an existing enum constant. ✅
