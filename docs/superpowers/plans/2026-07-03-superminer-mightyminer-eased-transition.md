# SuperMiner MightyMiner Eased Transition Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace SuperMiner's near-instant block-to-block head snap with a faithful port of MightyMiner's time-based, eased, randomized rotation to the next block (with a scattered aim point and an optional settle hop), and gate breaking on the crosshair's arrival.

**Architecture:** Three new pure classes — `Ease` (curves), `EaseRotation` (queued time-driven Bézier ease), `FaceScatter` (scattered face points) — drive mining rotation from `SuperMiner`, which schedules an eased transition on every block→block switch and only lets the break engage once the crosshair is on target. Walking rotation is untouched (keeps `RotationController.follow`). The old velocity-ramp / `AimJitter` / `TurnWander` approach is removed.

**Tech Stack:** Java 17 source, Fabric/Meteor addon, JUnit 5 (`useJUnitPlatform()`), Gradle wrapper. Pure logic classes carry no Minecraft types so they unit-test.

## Global Constraints

- Build/test under **JDK 21** — the default JDK breaks Lombok. Prefix every Gradle command: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew ...`.
- Pure logic classes (`Ease`, `EaseRotation`, `FaceScatter`) contain **no Minecraft/Meteor imports**.
- New settings live in the existing **Rotation** `SettingGroup` (`sgRotation`), `visible(rotate::get)` where that matches convention.
- Test packages mirror `src/main/java` under `src/test/java` (package `ru.smole.addon.feature.superminer`).
- Reuse the existing static helpers `SweepAimController.wrapDegrees` and `SweepAimController.angularDistance` rather than duplicating angle math.

---

## File Structure

- `feature/superminer/Ease.java` — **create**: pure easing-curve enum.
- `feature/superminer/EaseRotation.java` — **create**: pure queued time-driven eased rotation.
- `feature/superminer/FaceScatter.java` — **create**: pure scattered face-point generator.
- `feature/superminer/BreakCadenceController.java` — **modify**: add a `crosshairOnTarget` engage gate (+ back-compat overload).
- `feature/SuperMiner.java` — **modify**: settings swap, `miningRot` lifecycle, `scheduleTransition` + `scatteredAimPoints`, MINING branch of `applyRotationFrame`, selection-cost port, arrival gate; remove `scatterAimPoint`, `TurnWander`, ramp wiring.
- `feature/superminer/RotationController.java` — **modify**: remove the ramp (keep FOLLOW/REST for walking).
- Tests: **create** `EaseTest`, `EaseRotationTest`, `FaceScatterTest`; **modify** `BreakCadenceControllerTest`, `RotationControllerTest`; **delete** `AimJitterTest`, `TurnWanderTest`.
- **Delete**: `feature/superminer/AimJitter.java`, `feature/superminer/TurnWander.java`.

---

## Task 1: `Ease` easing curves (pure + tested)

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/Ease.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/EaseTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `enum Ease { EASE_OUT_SINE, EASE_OUT_QUAD, EASE_OUT_CUBIC, EASE_IN_OUT_SINE, EASE_OUT_CIRC }` with `float invoke(float x)` and `static Ease pick(java.util.Random)`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/EaseTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EaseTest {

    @Test
    void endpoints_are_zero_and_one() {
        for (Ease e : Ease.values()) {
            assertEquals(0f, e.invoke(0f), 1e-6, e + " f(0)");
            assertEquals(1f, e.invoke(1f), 1e-6, e + " f(1)");
        }
    }

    @Test
    void stays_in_unit_range_and_non_decreasing() {
        for (Ease e : Ease.values()) {
            float prev = e.invoke(0f);
            for (int i = 1; i <= 100; i++) {
                float x = i / 100f;
                float y = e.invoke(x);
                assertTrue(y >= -1e-4 && y <= 1f + 1e-4, e + " range@" + x + "=" + y);
                assertTrue(y >= prev - 1e-4, e + " monotonic@" + x);
                prev = y;
            }
        }
    }

    @Test
    void pick_returns_a_curve() {
        Random r = new Random(1);
        for (int i = 0; i < 50; i++) assertNotNull(Ease.pick(r));
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*EaseTest"`
Expected: FAIL — `cannot find symbol: class Ease`.

- [ ] **Step 3: Create the Ease enum**

Create `src/main/java/ru/smole/addon/feature/superminer/Ease.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.Random;
import java.util.function.DoubleUnaryOperator;

/**
 * Pure easing curves for the mining head-turn, ported from MightyMiner's
 * RotationConfiguration.Ease. Each maps normalized progress x in [0,1] to eased
 * progress in [0,1] with f(0)=0 and f(1)=1. No Minecraft types.
 */
public enum Ease {
    EASE_OUT_SINE(x -> Math.sin((x * Math.PI) / 2.0)),
    EASE_OUT_QUAD(x -> 1.0 - (1.0 - x) * (1.0 - x)),
    EASE_OUT_CUBIC(x -> 1.0 - Math.pow(1.0 - x, 3)),
    EASE_IN_OUT_SINE(x -> -(Math.cos(Math.PI * x) - 1.0) / 2.0),
    EASE_OUT_CIRC(x -> Math.sqrt(1.0 - (x - 1.0) * (x - 1.0)));

    private final DoubleUnaryOperator fn;

    Ease(DoubleUnaryOperator fn) {
        this.fn = fn;
    }

    public float invoke(float x) {
        return (float) fn.applyAsDouble(x);
    }

    /** Uniformly pick a curve. Unlike MightyMiner (which excludes the last via
     *  nextInt(len-1)), every curve is eligible. */
    public static Ease pick(Random random) {
        Ease[] all = values();
        return all[random.nextInt(all.length)];
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*EaseTest"`
Expected: PASS (3 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/Ease.java \
        src/test/java/ru/smole/addon/feature/superminer/EaseTest.java
git commit -m "feat(superminer): pure Ease easing curves (MightyMiner port)"
```

---

## Task 2: `EaseRotation` queued time-driven ease (pure + tested)

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/EaseRotation.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/EaseRotationTest.java`

**Interfaces:**
- Consumes: `Ease` (Task 1); `SweepAimController.wrapDegrees(float)` (existing static).
- Produces: class `EaseRotation` with nested `record Aim(float yaw, float pitch)` and `record Step(float targetYaw, float targetPitch, long durationMs, Ease ease, float curveMult)`; instance methods `void queue(Step)`, `void start(float curYaw, float curPitch, long nowMs)`, `Aim sample(long nowMs)`, `boolean active()`, `void clear()`; statics `float bezier(float,float,float,float)`, `double pythagoras(float,float)`, `long scaleDurationByDistance(double,long)`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/EaseRotationTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EaseRotationTest {

    @Test
    void starts_at_anchor_and_lands_on_target() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(90f, 30f, 200L, Ease.EASE_OUT_QUAD, 0f));
        r.start(0f, 0f, 1000L);

        EaseRotation.Aim at0 = r.sample(1000L);
        assertEquals(0f, at0.yaw(), 1e-3);
        assertEquals(0f, at0.pitch(), 1e-3);
        assertTrue(r.active());

        EaseRotation.Aim atEnd = r.sample(1200L);
        assertEquals(90f, atEnd.yaw(), 1e-3);
        assertEquals(30f, atEnd.pitch(), 1e-3);
        assertFalse(r.active());
    }

    @Test
    void lands_exactly_for_all_eases_and_both_curve_signs() {
        for (Ease e : Ease.values()) {
            for (float m : new float[]{-2f, 0f, 2f}) {
                EaseRotation r = new EaseRotation();
                r.queue(new EaseRotation.Step(45f, -20f, 100L, e, m));
                r.start(10f, 5f, 0L);
                EaseRotation.Aim end = r.sample(100L);
                assertEquals(45f, end.yaw(), 1e-3, e + " m=" + m + " yaw");
                assertEquals(-20f, end.pitch(), 1e-3, e + " m=" + m + " pitch");
            }
        }
    }

    @Test
    void straight_path_is_monotonic_in_yaw() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(100f, 0f, 1000L, Ease.EASE_OUT_SINE, 0f));
        r.start(0f, 0f, 0L);
        float prev = -1f;
        for (long t = 0; t <= 1000; t += 50) {
            float yaw = r.sample(t).yaw();
            assertTrue(yaw >= prev - 1e-3, "monotonic@" + t + ": " + yaw + " < " + prev);
            prev = yaw;
        }
    }

    @Test
    void takes_shortest_yaw_path_across_wrap() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(-170f, 0f, 100L, Ease.EASE_OUT_QUAD, 0f));
        r.start(170f, 0f, 0L);
        float mid = r.sample(50L).yaw();
        assertTrue(mid > 170f, "should turn +20 the short way, got " + mid);
        float end = r.sample(100L).yaw();
        assertEquals(190f, end, 1e-3); // 170 + 20 == -170 (mod 360)
    }

    @Test
    void second_hop_anchors_at_first_target() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(30f, 0f, 100L, Ease.EASE_OUT_QUAD, 0f));
        r.queue(new EaseRotation.Step(50f, 10f, 100L, Ease.EASE_OUT_QUAD, 0f));
        r.start(0f, 0f, 0L);

        EaseRotation.Aim afterFirst = r.sample(100L);
        assertEquals(30f, afterFirst.yaw(), 1e-3);
        assertTrue(r.active());
        float mid = r.sample(150L).yaw();
        assertTrue(mid > 30f && mid < 50f, "second hop mid " + mid);
        EaseRotation.Aim end = r.sample(200L);
        assertEquals(50f, end.yaw(), 1e-3);
        assertEquals(10f, end.pitch(), 1e-3);
        assertFalse(r.active());
    }

    @Test
    void distance_scaling_buckets() {
        assertEquals((long) (1000 * 0.65), EaseRotation.scaleDurationByDistance(10, 1000));
        assertEquals((long) (1000 * 0.77), EaseRotation.scaleDurationByDistance(30, 1000));
        assertEquals((long) (1000 * 0.90), EaseRotation.scaleDurationByDistance(60, 1000));
        assertEquals(1000L, EaseRotation.scaleDurationByDistance(90, 1000));
        assertEquals((long) (1000 * 1.10), EaseRotation.scaleDurationByDistance(120, 1000));
        assertEquals(1L, EaseRotation.scaleDurationByDistance(50, 0));
    }

    @Test
    void clear_deactivates() {
        EaseRotation r = new EaseRotation();
        r.queue(new EaseRotation.Step(90f, 0f, 100L, Ease.EASE_OUT_QUAD, 0f));
        r.start(0f, 0f, 0L);
        assertTrue(r.active());
        r.clear();
        assertFalse(r.active());
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*EaseRotationTest"`
Expected: FAIL — `cannot find symbol: class EaseRotation`.

- [ ] **Step 3: Create the EaseRotation class**

Create `src/main/java/ru/smole/addon/feature/superminer/EaseRotation.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Pure, time-driven eased rotation, ported from MightyMiner's RotationHandler
 * (getBezierAngle / bezier / getTime) and AngleUtil.getNeededChange. Drives one
 * or more queued eased "hops" from a start angle to an absolute (yaw,pitch),
 * sampled per render frame by monotonic milliseconds. No Minecraft types; time
 * is passed in as nowMs.
 */
public final class EaseRotation {

    public record Aim(float yaw, float pitch) {}

    /** One eased hop to an absolute (yaw,pitch) over durationMs, with a chosen
     *  easing curve and a signed Bezier bow magnitude (curveMult; 0 = straight). */
    public record Step(float targetYaw, float targetPitch, long durationMs,
                       Ease ease, float curveMult) {}

    private final Deque<Step> queue = new ArrayDeque<>();

    private boolean active = false;
    private float startYaw, startPitch;
    private float deltaYaw, deltaPitch;
    private float c1Yaw, c2Yaw, c1Pitch, c2Pitch;
    private long startMs, endMs;
    private Ease ease = Ease.EASE_OUT_QUAD;
    private float curYaw, curPitch;

    /** Append a hop. The first queued hop starts from the angle passed to
     *  {@link #start}; each later hop starts from the previous hop's target. */
    public void queue(Step step) {
        queue.addLast(step);
    }

    /** Begin the queued hops from (curYaw,curPitch) at nowMs. With nothing
     *  queued it just records the anchor and stays inactive (sample() holds it). */
    public void start(float curYawIn, float curPitchIn, long nowMs) {
        this.curYaw = curYawIn;
        this.curPitch = curPitchIn;
        if (queue.isEmpty()) {
            active = false;
            return;
        }
        beginStep(queue.pollFirst(), curYawIn, curPitchIn, nowMs);
    }

    private void beginStep(Step s, float fromYaw, float fromPitch, long beginMs) {
        startYaw = fromYaw;
        startPitch = fromPitch;
        deltaYaw = SweepAimController.wrapDegrees(s.targetYaw() - fromYaw);
        deltaPitch = s.targetPitch() - fromPitch;
        ease = s.ease();
        float m = s.curveMult();
        c1Yaw = deltaYaw * 0.05f * m;
        c2Yaw = deltaYaw - deltaYaw * 0.05f * m;
        c1Pitch = deltaPitch * 0.10f * m;   // fixed: MightyMiner uses deltaYaw here
        c2Pitch = deltaPitch - deltaPitch * 0.10f * m;
        startMs = beginMs;
        endMs = beginMs + Math.max(1L, s.durationMs());
        active = true;
    }

    /** Advance to nowMs and return the current absolute angle. When a step's
     *  window elapses, roll to the next queued step (anchored at this step's
     *  target and endMs). When none remain, hold the final target and
     *  {@link #active} becomes false. */
    public Aim sample(long nowMs) {
        if (!active) {
            return new Aim(curYaw, curPitch);
        }
        while (nowMs >= endMs) {
            curYaw = startYaw + deltaYaw;
            curPitch = startPitch + deltaPitch;
            if (queue.isEmpty()) {
                active = false;
                return new Aim(curYaw, curPitch);
            }
            beginStep(queue.pollFirst(), curYaw, curPitch, endMs);
        }
        float total = endMs - startMs;
        float t = total <= 0f ? 1f : (nowMs - startMs) / total;
        if (t < 0f) t = 0f;
        float p = ease.invoke(t);
        curYaw = startYaw + bezier(p, c1Yaw, c2Yaw, deltaYaw);
        curPitch = startPitch + bezier(p, c1Pitch, c2Pitch, deltaPitch);
        return new Aim(curYaw, curPitch);
    }

    public boolean active() {
        return active;
    }

    public void clear() {
        queue.clear();
        active = false;
    }

    /** Cubic Bezier with P0 fixed at 0 (that term drops): maps t in [0,1] to the
     *  fraction of the total delta covered; bezier(1,...) == end exactly. */
    public static float bezier(float t, float c1, float c2, float end) {
        float u = 1f - t;
        return 3f * u * u * t * c1 + 3f * u * t * t * c2 + t * t * t * end;
    }

    /** Euclidean (yaw,pitch) angular distance in degrees. */
    public static double pythagoras(float dYaw, float dPitch) {
        return Math.sqrt((double) dYaw * dYaw + (double) dPitch * dPitch);
    }

    /** Port of MightyMiner getTime: scale a base duration by the angular
     *  distance so small turns finish quicker and large ones take longer. */
    public static long scaleDurationByDistance(double pythDeg, long baseMs) {
        if (baseMs <= 0) return 1L;
        if (pythDeg < 25) return (long) (baseMs * 0.65);
        if (pythDeg < 45) return (long) (baseMs * 0.77);
        if (pythDeg < 80) return (long) (baseMs * 0.90);
        if (pythDeg > 100) return (long) (baseMs * 1.10);
        return baseMs;
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*EaseRotationTest"`
Expected: PASS (7 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/EaseRotation.java \
        src/test/java/ru/smole/addon/feature/superminer/EaseRotationTest.java
git commit -m "feat(superminer): pure EaseRotation queued Bezier ease (MightyMiner port)"
```

---

## Task 3: `FaceScatter` scattered face points (pure + tested)

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/FaceScatter.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/FaceScatterTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `static java.util.List<double[]> FaceScatter.pointsOnFace(int nx, int ny, int nz, int count, java.util.Random r)` — `count` offsets in `[0,1]^3` on the face with outward normal `(nx,ny,nz)` (one axis ±1); in-plane axes random in `{0.2..0.7}`, face axis pinned `0.99`/`0.01`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/FaceScatterTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FaceScatterTest {

    @Test
    void count_and_bounds_honored() {
        List<double[]> pts = FaceScatter.pointsOnFace(0, 1, 0, 20, new Random(1));
        assertEquals(20, pts.size());
        for (double[] p : pts) {
            for (double c : p) assertTrue(c >= 0.0 && c <= 1.0, "in [0,1]: " + c);
        }
    }

    @Test
    void face_axis_is_pinned() {
        for (double[] p : FaceScatter.pointsOnFace(0, 1, 0, 20, new Random(2))) {
            assertEquals(0.99, p[1], 1e-9); // +Y face
        }
        for (double[] p : FaceScatter.pointsOnFace(-1, 0, 0, 20, new Random(3))) {
            assertEquals(0.01, p[0], 1e-9); // -X face
        }
    }

    @Test
    void in_plane_axes_vary_and_are_not_all_center() {
        List<double[]> pts = FaceScatter.pointsOnFace(0, 1, 0, 40, new Random(4));
        boolean anyNonCenter = false;
        Set<Double> xs = new HashSet<>();
        for (double[] p : pts) {
            xs.add(p[0]);
            if (Math.abs(p[0] - 0.5) > 1e-9) anyNonCenter = true;
        }
        assertTrue(anyNonCenter, "x should not always be 0.5");
        assertTrue(xs.size() > 1, "x should vary");
    }

    @Test
    void deterministic_for_fixed_seed() {
        List<double[]> a = FaceScatter.pointsOnFace(1, 0, 0, 10, new Random(42));
        List<double[]> b = FaceScatter.pointsOnFace(1, 0, 0, 10, new Random(42));
        for (int i = 0; i < a.size(); i++) assertArrayEquals(a.get(i), b.get(i), 1e-12);
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*FaceScatterTest"`
Expected: FAIL — `cannot find symbol: class FaceScatter`.

- [ ] **Step 3: Create the FaceScatter class**

Create `src/main/java/ru/smole/addon/feature/superminer/FaceScatter.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Pure per-face point scatter, ported from MightyMiner's BlockUtil
 * pointsOnBlockSide: points spread across one visible face of a unit block so
 * the crosshair is never guaranteed to land dead-center. The face is given by
 * its outward normal (one axis is +/-1, the others 0). The two in-plane axes get
 * a random value in {0.2,0.3,0.4,0.5,0.6,0.7}; the face axis is pinned to 0.99
 * (normal +1) or 0.01 (normal -1). Offsets are in [0,1]^3 relative to the
 * block's minimum corner. No Minecraft types.
 */
public final class FaceScatter {

    private FaceScatter() {}

    public static List<double[]> pointsOnFace(int nx, int ny, int nz, int count, Random r) {
        List<double[]> out = new ArrayList<>(Math.max(0, count));
        for (int i = 0; i < count; i++) {
            out.add(new double[]{axisValue(nx, r), axisValue(ny, r), axisValue(nz, r)});
        }
        return out;
    }

    private static double axisValue(int normal, Random r) {
        if (normal > 0) return 0.99;
        if (normal < 0) return 0.01;
        return (r.nextInt(6) + 2) / 10.0; // in-plane: one of {0.2..0.7}
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*FaceScatterTest"`
Expected: PASS (4 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/FaceScatter.java \
        src/test/java/ru/smole/addon/feature/superminer/FaceScatterTest.java
git commit -m "feat(superminer): pure FaceScatter scattered face points (MightyMiner port)"
```

---

## Task 4: Break-arrival gate in `BreakCadenceController` (pure + tested)

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/BreakCadenceController.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/BreakCadenceControllerTest.java`

**Interfaces:**
- Consumes: existing `Config`, `BreakTier`, `BreakAction`.
- Produces: new 7-arg `BreakAction tick(Config, long, BreakTier, boolean, boolean, boolean, boolean crosshairOnTarget)` that returns `WAIT` instead of starting a fresh TAP/HOLD while `!crosshairOnTarget`. The existing 6-arg `tick(...)` is kept as an overload delegating with `crosshairOnTarget = true`, so existing callers and tests are unchanged.

- [ ] **Step 1: Write the failing test**

Add these tests to `BreakCadenceControllerTest.java` (inside the class, before the closing brace). Keep the existing imports; add `import static org.junit.jupiter.api.Assertions.assertEquals;` if not already present.

```java
    @Test
    void off_target_never_starts_a_tap_or_hold() {
        BreakCadenceController c = new BreakCadenceController(new java.util.Random(0));
        // humanize off so there is no reaction delay masking the gate.
        BreakCadenceController.Config cfg = new BreakCadenceController.Config(
            false, 0, 0, 0, 0, 5, 0);
        // INSTANT tier would normally TAP at once; off-target must WAIT.
        BreakAction a = c.tick(cfg, 42L, BreakTier.INSTANT, true, false, false, false);
        assertEquals(BreakAction.WAIT, a);
    }

    @Test
    void engages_once_on_target() {
        BreakCadenceController c = new BreakCadenceController(new java.util.Random(0));
        BreakCadenceController.Config cfg = new BreakCadenceController.Config(
            false, 0, 0, 0, 0, 5, 0);
        assertEquals(BreakAction.WAIT,
            c.tick(cfg, 42L, BreakTier.INSTANT, true, false, false, false)); // traveling
        assertEquals(BreakAction.TAP,
            c.tick(cfg, 42L, BreakTier.INSTANT, true, false, false, true));  // arrived
    }

    @Test
    void six_arg_overload_behaves_as_on_target() {
        BreakCadenceController c = new BreakCadenceController(new java.util.Random(0));
        BreakCadenceController.Config cfg = new BreakCadenceController.Config(
            false, 0, 0, 0, 0, 5, 0);
        assertEquals(BreakAction.TAP,
            c.tick(cfg, 42L, BreakTier.INSTANT, true, false, false));
    }
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*BreakCadenceControllerTest"`
Expected: FAIL — `method tick(...) cannot be applied` (7-arg overload missing).

- [ ] **Step 3: Add the overload and the gate**

In `BreakCadenceController.java`, change the existing method signature line:

```java
    public BreakAction tick(Config cfg, long targetId, BreakTier tier,
                            boolean onGround, boolean allowAirborneBreak,
                            boolean blockJustBroke) {
```

to add the new parameter, and insert a back-compat overload directly above it:

```java
    /** Back-compat: treat the crosshair as already on target (no arrival gate). */
    public BreakAction tick(Config cfg, long targetId, BreakTier tier,
                            boolean onGround, boolean allowAirborneBreak,
                            boolean blockJustBroke) {
        return tick(cfg, targetId, tier, onGround, allowAirborneBreak, blockJustBroke, true);
    }

    public BreakAction tick(Config cfg, long targetId, BreakTier tier,
                            boolean onGround, boolean allowAirborneBreak,
                            boolean blockJustBroke, boolean crosshairOnTarget) {
```

Then, in the 7-arg method body, insert the gate immediately **before** the `// 9. Engage decision.` comment:

```java
        // Break-arrival gate: never start a fresh tap/hold until the crosshair
        // has actually reached the block — the eased transition can take longer
        // than the reaction delay. The block-broke, inter-block pause, and
        // reaction countdowns above still run, so they overlap the travel
        // instead of stacking after it. A HOLD already in progress (returned at
        // step 7) is unaffected.
        if (!crosshairOnTarget) {
            return BreakAction.WAIT;
        }

        // 9. Engage decision.
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*BreakCadenceControllerTest"`
Expected: PASS (existing tests + the 3 new ones).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/BreakCadenceController.java \
        src/test/java/ru/smole/addon/feature/superminer/BreakCadenceControllerTest.java
git commit -m "feat(superminer): break-arrival gate in BreakCadenceController"
```

---

## Task 5: Wire the eased transition + arrival gate into `SuperMiner`

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: `Ease` (T1), `EaseRotation` (T2), `FaceScatter` (T3), `BreakCadenceController.tick(...,crosshairOnTarget)` (T4); existing `SweepAimController`, `visibleAimPoint`, `pitchWithinLimits`, `getYaw`, `getPitch`, `nowMs`.
- Produces: field `EaseRotation miningRot`; settings `transition-time`, `transition-time-random`, `curve-amount`, `settle-drift`; methods `scheduleTransition(BlockPos)`, `List<Vec3d> scatteredAimPoints(BlockPos, Vec3d)`. Removes `scatterAimPoint`, `turnWander`, ramp calls, and the `turn-liveliness`/`turn-ramp`/`aim-randomness` settings. No new public API.

> After this task, `AimJitter`/`TurnWander`/`RotationController.rampTurn` still exist but are unreferenced (deleted in Task 7). Build with `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build` after the last step.

- [ ] **Step 1: Swap imports**

Remove:

```java
import ru.smole.addon.feature.superminer.AimJitter;
```
```java
import ru.smole.addon.feature.superminer.TurnWander;
```

Add (next to the other `superminer.*` imports):

```java
import ru.smole.addon.feature.superminer.Ease;
import ru.smole.addon.feature.superminer.EaseRotation;
import ru.smole.addon.feature.superminer.FaceScatter;
```

- [ ] **Step 2: Replace the three removed settings with the four new ones**

Delete the `turnLiveliness` setting block:

```java
    private final Setting<Double> turnLiveliness = sgRotation.add(new DoubleSetting.Builder()
        .name("turn-liveliness")
        .description("Degrees of organic wander added while turning the head to a block (0 = perfectly smooth).")
        .defaultValue(0.8)
        .min(0).max(3).sliderRange(0, 3)
        .build()
    );
```

Delete the `turnRamp` setting block:

```java
    private final Setting<Integer> turnRamp = sgRotation.add(new IntSetting.Builder()
        .name("turn-ramp")
        .description("Frames to ease the head-turn up to full speed when switching to the next block (0 = instant).")
        .defaultValue(6)
        .min(0).max(30).sliderRange(0, 30)
        .visible(rotate::get)
        .build()
    );
```

Delete the `aimRandomness` setting block:

```java
    private final Setting<Double> aimRandomness = sgRotation.add(new DoubleSetting.Builder()
        .name("aim-randomness")
        .description("Randomize the aim point off dead-center by up to this many blocks, per block (0 = always center).")
        .defaultValue(0.2)
        .min(0).max(0.4).sliderRange(0, 0.4)
        .visible(rotate::get)
        .build()
    );
```

In their place (same spot in the `--- Rotation ---` block), add:

```java
    private final Setting<Integer> transitionTime = sgRotation.add(new IntSetting.Builder()
        .name("transition-time")
        .description("Base milliseconds to ease the head to the next block (scaled by turn distance).")
        .defaultValue(250)
        .min(50).max(1000).sliderRange(50, 1000)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Integer> transitionTimeRandom = sgRotation.add(new IntSetting.Builder()
        .name("transition-time-random")
        .description("Extra random milliseconds added to the transition time, per block (0..N).")
        .defaultValue(250)
        .min(0).max(1000).sliderRange(0, 1000)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Double> curveAmount = sgRotation.add(new DoubleSetting.Builder()
        .name("curve-amount")
        .description("How much the head arcs into the block (Bezier bow); 0 = straight line.")
        .defaultValue(1.0)
        .min(0).max(5).sliderRange(0, 5)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Boolean> settleDrift = sgRotation.add(new BoolSetting.Builder()
        .name("settle-drift")
        .description("Sometimes add a second small drift to a farther point on the block, like a human settling the aim.")
        .defaultValue(true)
        .visible(rotate::get)
        .build()
    );
```

Also update the `rotation-speed` description (it now affects only walking):

```java
        .name("rotation-speed")
        .description("Base crosshair speed (degrees per tick). Sets the mining sweep and walking turn rate.")
```

change the description string to:

```java
        .description("Walking/returning turn speed (degrees per tick). Mining now uses the time-based transition below.")
```

- [ ] **Step 3: Swap the runtime fields**

Find:

```java
    private RotationController rot;
    private TurnWander turnWander;
    private boolean driveRotation = false;   // may the frame handler move the head?
```

Replace with:

```java
    private RotationController rot;          // walking/returning FOLLOW turn
    private EaseRotation miningRot;          // mining eased block-to-block transition
    private final java.util.Random rotRandom = new java.util.Random();
    private boolean driveRotation = false;   // may the frame handler move the head?
    private boolean crosshairOnTarget = true;// gates the break until the ease arrives
```

- [ ] **Step 4: Construct `miningRot`, drop `turnWander`, in `onActivate`**

Find:

```java
        sweep = new SweepAimController(SWEEP_FAILSAFE_TICKS, 100, new Random());
        rot = new RotationController();
        turnWander = new TurnWander(new Random());
        driveRotation = false;
```

Replace with:

```java
        sweep = new SweepAimController(SWEEP_FAILSAFE_TICKS, 100, new Random());
        rot = new RotationController();
        miningRot = new EaseRotation();
        driveRotation = false;
```

- [ ] **Step 5: Clear `miningRot` on MINING exit (drop the ramp clear)**

In `exitState`, `case MINING ->`, find:

```java
                if (sweep != null) sweep.reset();
                // Clear any armed head-turn ramp so it cannot ease the following
                // walking turn (this transition never routes through rot.sync()).
                if (rot != null) rot.rampTurn(0);
                targetBlock = null;
```

Replace with:

```java
                if (sweep != null) sweep.reset();
                if (miningRot != null) miningRot.clear();
                targetBlock = null;
```

- [ ] **Step 6: Clear `miningRot` on MINING entry**

In `enterState`, `case MINING ->`, find:

```java
                prevSweepTargetId = SweepAimController.NO_TARGET;
            }
```

Replace with:

```java
                prevSweepTargetId = SweepAimController.NO_TARGET;
                if (miningRot != null) miningRot.clear();
            }
```

- [ ] **Step 7: Clear the ease when paused for movement**

In `tickMining`, in the `pauseMiningWhileMoving.get() && isPlayerMoving()` block, find:

```java
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            rot.sync(serverYaw, serverPitch);
            driveRotation = false;
            return;
```

Replace with:

```java
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            rot.sync(serverYaw, serverPitch);
            if (miningRot != null) miningRot.clear();
            prevSweepTargetId = SweepAimController.NO_TARGET; // re-schedule on resume
            driveRotation = false;
            return;
```

- [ ] **Step 8: Rewrite the mining rotate branch (schedule the ease; drop ramp + wander)**

In `tickMining`, find the whole `if (rotate.get()) { ... } else { ... }` rotation block:

```java
        if (rotate.get()) {
            SweepAimController.TargetDecision d = sweep.tick(serverYaw, serverPitch, candidates);

            // Endpoint pitch clamp follows the target's needed pitch when it
            // legitimately exceeds max-pitch (own-column straight-down digs,
            // which the reachability filter exempts) so the crosshair can land.
            float clampMax = maxP;
            if (d.targetId() != SweepAimController.NO_TARGET && d.pitch() > clampMax) {
                clampMax = Math.min(90f, d.pitch());
            }
            clampMaxPitch = clampMax;
            rotTargetYaw = d.yaw();
            rotTargetPitch = MathHelper.clamp(d.pitch(), minP, clampMax);

            // Fresh wander seed per turn so each wide head-swing to a new block
            // wanders differently instead of repeating the same wobble.
            if (d.retargeted() && d.targetId() != SweepAimController.NO_TARGET) {
                turnWander.newTurn();
            }

            // Lead the crosshair across the field at a constant rate (FOLLOW)
            // instead of an eased point-to-point glide. The glide accelerated
            // through the middle (whipping the crosshair through the air gaps
            // between blocks -> vanilla ABORTs the break -> "clicks"). FOLLOW
            // moves at a steady rate so the crosshair sweeps smoothly and
            // vanilla breaks blocks on the pass; the organic wander is added on
            // the frame, scaled down to nothing in the block's dead zone. The
            // mining multiplier sweeps between blocks faster than a walk turn.
            rot.follow(rotationSpeed.get().floatValue() * 20f * MINE_TURN_MULTIPLIER);
            driveRotation = true;

            // Ease the head into each new block instead of snapping at full rate.
            // Fire only when the sweep target actually changes (a block->block
            // switch) — not on the resting-target drift re-glide, which reuses
            // the same id and must not re-ramp mid-approach.
            long sweepTid = d.targetId();
            if (sweepTid != SweepAimController.NO_TARGET && sweepTid != prevSweepTargetId) {
                rot.rampTurn(turnRamp.get());
            }
            prevSweepTargetId = sweepTid;
        } else {
            // No mining rotation: track the vanilla crosshair, still keep a
            // target for the attack-key logic and render.
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            rot.sync(serverYaw, serverPitch);
            driveRotation = false;
            sweep.tick(serverYaw, serverPitch, candidates);
        }
```

Replace with:

```java
        if (rotate.get()) {
            SweepAimController.TargetDecision d = sweep.tick(serverYaw, serverPitch, candidates);

            // Endpoint pitch clamp follows the target's needed pitch when it
            // legitimately exceeds max-pitch (own-column straight-down digs,
            // which the reachability filter exempts) so the crosshair can land.
            float clampMax = maxP;
            if (d.targetId() != SweepAimController.NO_TARGET && d.pitch() > clampMax) {
                clampMax = Math.min(90f, d.pitch());
            }
            clampMaxPitch = clampMax;
            rotTargetYaw = d.yaw();
            rotTargetPitch = MathHelper.clamp(d.pitch(), minP, clampMax);

            // Block->block switch: schedule a fresh MightyMiner-style eased
            // transition to the new block (timed ease + scattered aim point +
            // optional settle hop). Not on the resting-target drift re-glide
            // (same id) — the ease is already holding on that block.
            long sweepTid = d.targetId();
            if (sweepTid != SweepAimController.NO_TARGET && sweepTid != prevSweepTargetId) {
                scheduleTransition(BlockPos.fromLong(sweepTid));
            }
            prevSweepTargetId = sweepTid;

            driveRotation = true;
            crosshairOnTarget = d.onTarget();
        } else {
            // No mining rotation: track the vanilla crosshair, still keep a
            // target for the attack-key logic and render.
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            rot.sync(serverYaw, serverPitch);
            if (miningRot != null) miningRot.clear();
            driveRotation = false;
            crosshairOnTarget = true; // manual aim: never gate the break
            sweep.tick(serverYaw, serverPitch, candidates);
        }
```

- [ ] **Step 9: Add `scheduleTransition` and `scatteredAimPoints`**

Add these two methods directly **above** `private Vec3d visibleAimPoint(BlockPos pos)`:

```java
    // MightyMiner-style selection-cost weights (non-angular part; the sweep adds
    // the angular term with coefficient 1). priority == 1 (no per-block priority).
    private static final float MINING_COEF = 3.0f;
    private static final float DISTANCE_COEF = 0.3f;

    /**
     * Schedule an eased head-turn to {@code pos}: aim at a scattered point on
     * its visible face (nearest by angle), over a randomized, distance-scaled
     * duration with a random easing curve and Bezier bow; ~50% of the time add a
     * second "settle" hop to a farther point at double the duration. Faithful
     * port of MightyMiner's BreakingState.initializeRotation.
     */
    private void scheduleTransition(BlockPos pos) {
        if (mc.player == null || miningRot == null) return;
        Vec3d eyePos = mc.player.getEyePos();

        List<Vec3d> pts = scatteredAimPoints(pos, eyePos);
        Vec3d hop1;
        if (pts.isEmpty()) {
            Vec3d fallback = visibleAimPoint(pos);
            if (fallback == null) return;         // unreachable: leave the head put
            hop1 = fallback;
        } else {
            hop1 = pts.get(0);
        }

        float minP = minPitch.get().floatValue();
        float h1Yaw = getYaw(hop1);
        float h1Pitch = MathHelper.clamp(getPitch(hop1), minP, clampMaxPitch);

        long base = transitionTime.get() + (transitionTimeRandom.get() > 0
            ? rotRandom.nextInt(transitionTimeRandom.get() + 1) : 0);
        float dYaw = SweepAimController.wrapDegrees(h1Yaw - serverYaw);
        float dPitch = h1Pitch - serverPitch;
        long dur = EaseRotation.scaleDurationByDistance(EaseRotation.pythagoras(dYaw, dPitch), base);
        float curve = curveAmount.get().floatValue();

        miningRot.clear();
        miningRot.queue(new EaseRotation.Step(h1Yaw, h1Pitch, dur,
            Ease.pick(rotRandom), (rotRandom.nextBoolean() ? 1f : -1f) * curve));

        // Settle hop: a second drift to a farther point on the same block.
        if (settleDrift.get() && pts.size() >= 2 && rotRandom.nextBoolean()) {
            int half = pts.size() / 2;                                  // >= 1
            Vec3d hop2 = pts.get(half + rotRandom.nextInt(pts.size() - half)); // farther half
            float h2Yaw = getYaw(hop2);
            float h2Pitch = MathHelper.clamp(getPitch(hop2), minP, clampMaxPitch);
            long dur2 = EaseRotation.scaleDurationByDistance(
                EaseRotation.pythagoras(SweepAimController.wrapDegrees(h2Yaw - h1Yaw), h2Pitch - h1Pitch),
                base * 2L);
            miningRot.queue(new EaseRotation.Step(h2Yaw, h2Pitch, dur2,
                Ease.pick(rotRandom), (rotRandom.nextBoolean() ? 1f : -1f) * curve));
        }

        miningRot.start(serverYaw, serverPitch, nowMs());
    }

    /**
     * Scattered, eye-visible aim points on {@code pos}'s exposed faces, sorted
     * nearest-angle first from the current look. Reuses the same face-selection
     * and COLLIDER-raycast visibility test as {@link #findVisibleAimPoint}.
     */
    private List<Vec3d> scatteredAimPoints(BlockPos pos, Vec3d eyePos) {
        List<Vec3d> out = new ArrayList<>();
        if (mc.world == null || mc.player == null) return out;

        Vec3d blockCenter = Vec3d.ofCenter(pos);
        for (Direction dir : Direction.values()) {
            Vec3d normal = new Vec3d(dir.getOffsetX(), dir.getOffsetY(), dir.getOffsetZ());
            if (eyePos.subtract(blockCenter).dotProduct(normal) <= 0) continue; // face away
            if (!mc.world.getBlockState(pos.offset(dir)).isAir()) continue;      // occluded
            for (double[] off : FaceScatter.pointsOnFace(
                    dir.getOffsetX(), dir.getOffsetY(), dir.getOffsetZ(), 20, rotRandom)) {
                Vec3d point = new Vec3d(pos.getX() + off[0], pos.getY() + off[1], pos.getZ() + off[2]);
                if (!pitchWithinLimits(eyePos, point)) continue;
                BlockHitResult hit = mc.world.raycast(new RaycastContext(
                    eyePos, point,
                    RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE,
                    mc.player));
                if (hit == null || hit.getType() != HitResult.Type.BLOCK
                    || hit.getBlockPos().equals(pos)) {
                    out.add(point);
                }
            }
        }
        out.sort(Comparator.comparingDouble(p ->
            SweepAimController.angularDistance(serverYaw, serverPitch, getYaw(p), getPitch(p))));
        return out;
    }
```

- [ ] **Step 10: Delete the now-unused `scatterAimPoint` method**

Delete the entire `scatterAimPoint` method (its Javadoc through its closing brace):

```java
    /**
     * Nudge the aim point off dead-center by a small, stable-per-block amount
     * (AimJitter), keeping it on the block. Falls back to the canonical point if
     * the jittered point is occluded so the crosshair never lands off-block.
     */
    private Vec3d scatterAimPoint(BlockPos pos, Vec3d aimPoint, Vec3d eyePos) {
        double mag = aimRandomness.get();
        if (mag <= 0.0 || mc.world == null || mc.player == null) return aimPoint;

        double[] p = {aimPoint.x, aimPoint.y, aimPoint.z};
        double[] v = {aimPoint.x - eyePos.x, aimPoint.y - eyePos.y, aimPoint.z - eyePos.z};
        double[] min = {pos.getX() + 0.1, pos.getY() + 0.1, pos.getZ() + 0.1};
        double[] max = {pos.getX() + 0.9, pos.getY() + 0.9, pos.getZ() + 0.9};
        double[] j = AimJitter.scatter(p, v, pos.asLong(), mag, min, max);
        Vec3d jittered = new Vec3d(j[0], j[1], j[2]);

        // Keep the crosshair on this block: reject a jitter the eye can't reach.
        BlockHitResult hit = mc.world.raycast(new RaycastContext(
            eyePos, jittered,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            mc.player
        ));
        if (hit == null || hit.getType() != HitResult.Type.BLOCK
            || hit.getBlockPos().equals(pos)) {
            return jittered;
        }
        return aimPoint;
    }
```

- [ ] **Step 11: Stop applying the deleted jitter in `collectAimCandidates`**

Find:

```java
            Vec3d aimPoint = visibleAimPoint(pos);
            if (aimPoint == null) continue;
            aimPoint = scatterAimPoint(pos, aimPoint, eyePos);
```

Replace with:

```java
            Vec3d aimPoint = visibleAimPoint(pos);
            if (aimPoint == null) continue;
```

- [ ] **Step 12: Rewrite the MINING branch of `applyRotationFrame`**

Replace the whole body of `applyRotationFrame`:

```java
    private void applyRotationFrame() {
        if (mc.player == null || rot == null || !driveRotation) return;

        long now = nowMs();
        RotationController.Aim a = rot.sample(now, rotTargetYaw, rotTargetPitch);
        float yaw = a.yaw();
        float pitch = a.pitch();

        if (state == MinerState.MINING) {
            // Organic head-turn wander (mining only): lively while the head
            // swings widely toward the next block, faded to nothing in the
            // block's dead zone — the bell attenuates with the angular distance
            // still to cover — so the sweep looks human without disturbing the
            // break. Also apply the per-target endpoint pitch clamp here; the
            // walk turn sets its own pitch and must not be clamped to it.
            float remaining = SweepAimController.angularDistance(yaw, pitch, rotTargetYaw, rotTargetPitch);
            float[] w = turnWander.offset(now, remaining, turnLiveliness.get().floatValue());
            yaw += w[0];
            pitch = MathHelper.clamp(pitch + w[1], minPitch.get().floatValue(), clampMaxPitch);
        }

        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        serverYaw = yaw;
        serverPitch = pitch;
        // Record the applied mining look so restoreRotation on deactivate snaps
        // back to where the crosshair actually ended.
        lastMiningYaw = yaw;
        lastMiningPitch = pitch;
    }
```

with:

```java
    private void applyRotationFrame() {
        if (mc.player == null || !driveRotation) return;

        long now = nowMs();
        float yaw, pitch;

        if (state == MinerState.MINING) {
            // Mining uses the eased block-to-block transition. While a transition
            // is in flight, sample it; once it arrives (or before the first one
            // is scheduled) hold the last applied look so the head never snaps.
            if (miningRot != null && miningRot.active()) {
                EaseRotation.Aim a = miningRot.sample(now);
                yaw = a.yaw();
                pitch = MathHelper.clamp(a.pitch(), minPitch.get().floatValue(), clampMaxPitch);
            } else {
                yaw = serverYaw;
                pitch = serverPitch;
            }
        } else {
            // Walking/returning: the bounded-rate FOLLOW turn toward the path.
            if (rot == null) return;
            RotationController.Aim a = rot.sample(now, rotTargetYaw, rotTargetPitch);
            yaw = a.yaw();
            pitch = a.pitch();
        }

        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        serverYaw = yaw;
        serverPitch = pitch;
        // Record the applied mining look so restoreRotation on deactivate snaps
        // back to where the crosshair actually ended.
        lastMiningYaw = yaw;
        lastMiningPitch = pitch;
    }
```

- [ ] **Step 13: Feed the arrival gate into the adaptive break**

In `tickAdaptiveBreak`, find:

```java
        BreakAction action = cadence.tick(cfg, targetId, tier, onGround,
            allowAirborneBreak, blockJustBroke);
```

Replace with:

```java
        BreakAction action = cadence.tick(cfg, targetId, tier, onGround,
            allowAirborneBreak, blockJustBroke, crosshairOnTarget);
```

- [ ] **Step 14: Build and run the full test suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL. All existing unit tests pass (SuperMiner itself carries Minecraft types and is verified by compilation + the pure-class tests from Tasks 1–4).

- [ ] **Step 15: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): eased MightyMiner block-to-block transition + arrival gate"
```

---

## Task 6: Port the next-block selection cost

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: the `MINING_COEF` / `DISTANCE_COEF` constants added in Task 5.
- Produces: no new API — swaps the `costBias` formula in `collectAimCandidates` to MightyMiner's structure (the sweep still adds the angular term; the floor-last safety penalty is retained).

- [ ] **Step 1: Swap the cost formula**

In `collectAimCandidates`, find:

```java
            int breakTicks = BreakTiming.classify(breakDelta, mc.player.isOnGround()).breakTicks();
            // Selection bias (degrees, added to the angular distance): a
            // tiebreaker only — linear distance stays below ~range degrees so
            // the nearest-angle serpentine sweep keeps its order; slow blocks
            // are pushed back proportionally to their break time. Floor
            // blocks go last even when allowed: mine everything at eye level
            // first, then take the ground out from under yourself.
            float costBias = (float) (Math.sqrt(distSq) + breakTicks * 0.5);
            if (pos.getY() < playerPos.getY()) {
                costBias += (playerPos.getY() - pos.getY()) * 10f;
            }
```

Replace with:

```java
            int breakTicks = BreakTiming.classify(breakDelta, mc.player.isOnGround()).breakTicks();
            // MightyMiner-style selection cost (non-angular part; the sweep adds
            // the angular term with coefficient 1, and priority == 1). breakTicks
            // stands in for hardness/miningSpeed. Floor blocks still go last: mine
            // everything at eye level first, then take the ground out from under
            // yourself (our dig-down safety, absent from MightyMiner).
            float costBias = breakTicks * MINING_COEF + (float) distSq * DISTANCE_COEF;
            if (pos.getY() < playerPos.getY()) {
                costBias += (playerPos.getY() - pos.getY()) * 10f;
            }
```

- [ ] **Step 2: Build and run the full test suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): port MightyMiner next-block selection cost"
```

---

## Task 7: Remove the superseded ramp / AimJitter / TurnWander

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/RotationController.java`
- Modify: `src/test/java/ru/smole/addon/feature/superminer/RotationControllerTest.java`
- Delete: `src/main/java/ru/smole/addon/feature/superminer/AimJitter.java`
- Delete: `src/main/java/ru/smole/addon/feature/superminer/TurnWander.java`
- Delete: `src/test/java/ru/smole/addon/feature/superminer/AimJitterTest.java`
- Delete: `src/test/java/ru/smole/addon/feature/superminer/TurnWanderTest.java`

**Interfaces:**
- Consumes: nothing new.
- Produces: `RotationController` loses `rampTurn(int)` and its ramp fields/scaling; FOLLOW/REST behavior is unchanged for walking.

- [ ] **Step 1: Delete the ramp tests from `RotationControllerTest`**

Remove these four test methods in full: `ramp_eases_early_steps_below_full_rate`, `ramp_reaches_full_rate_after_rampFrames`, `ramp_zero_behaves_like_no_ramp`, `sync_cancels_active_ramp`.

- [ ] **Step 2: Remove the ramp from `RotationController`**

Delete the ramp fields:

```java
    // Turn ramp: ease the FOLLOW velocity from ~0 up to full over rampFrames
    // render frames after a new turn is scheduled, so a block-to-block switch
    // does not snap. rampFrames == 0 disables it; rampFrame counts consumed frames.
    private int rampFrames = 0;
    private int rampFrame = 0;
```

In `sync`, delete the two ramp-clear lines:

```java
        rampFrames = 0;
        rampFrame = 0;
```

Delete the entire `rampTurn` method:

```java
    /** Ease the next turn's velocity up to full over {@code frames} render
     *  frames (smoothstep). {@code frames <= 0} turns easing off. Call when the
     *  sweep commits to a new target block. Not touched by {@link #follow}, so a
     *  ramp survives the per-tick follow() re-arm until it completes or sync(). */
    public void rampTurn(int frames) {
        rampFrames = Math.max(0, frames);
        rampFrame = 0;
    }
```

In `sample`, replace the ramped FOLLOW branch:

```java
        if (mode == Mode.FOLLOW) {
            float dtSec = lastSampleMs == Long.MIN_VALUE ? 0f
                : Math.max(0f, (nowMs - lastSampleMs) / 1000f);
            lastSampleMs = nowMs;
            float scale = 1f;
            if (rampFrames > 0 && rampFrame < rampFrames) {
                rampFrame++;
                float p = (float) rampFrame / rampFrames;   // (0, 1]
                scale = p * p * (3f - 2f * p);              // smoothstep ease-in-out
            }
            float maxStep = followDegPerSec * dtSec * scale;
            curYaw = SweepAimController.stepAngle(curYaw, toYaw, maxStep);
            curPitch = SweepAimController.stepAngle(curPitch, toPitch, maxStep);
        } else {
```

with the plain FOLLOW branch:

```java
        if (mode == Mode.FOLLOW) {
            float dtSec = lastSampleMs == Long.MIN_VALUE ? 0f
                : Math.max(0f, (nowMs - lastSampleMs) / 1000f);
            lastSampleMs = nowMs;
            float maxStep = followDegPerSec * dtSec;
            curYaw = SweepAimController.stepAngle(curYaw, toYaw, maxStep);
            curPitch = SweepAimController.stepAngle(curPitch, toPitch, maxStep);
        } else {
```

- [ ] **Step 3: Delete the four dead files**

```bash
git rm src/main/java/ru/smole/addon/feature/superminer/AimJitter.java \
       src/main/java/ru/smole/addon/feature/superminer/TurnWander.java \
       src/test/java/ru/smole/addon/feature/superminer/AimJitterTest.java \
       src/test/java/ru/smole/addon/feature/superminer/TurnWanderTest.java
```

- [ ] **Step 4: Build and run the full test suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL. No references to `AimJitter`, `TurnWander`, or `rampTurn` remain.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/RotationController.java \
        src/test/java/ru/smole/addon/feature/superminer/RotationControllerTest.java
git commit -m "refactor(superminer): remove superseded ramp, AimJitter, TurnWander"
```

---

## Manual verification (after all tasks)

In a dev client (`JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew runClient`) with SuperMiner active (Adaptive mode) on a mineable area:

1. **Eased transition:** block→block switches glide over ~250–500 ms with a slight arc and soft arrival, not a snap. Raise `transition-time` to ~600 → visibly slower; set `transition-time`=50, `transition-time-random`=0 → near-instant.
2. **Off-center + settle:** the crosshair lands at varied off-center spots per block; with `settle-drift` on, ~half the blocks show a small secondary drift after arrival. Blocks still break (no tap into air, no stuck-off-block).
3. **Curve:** `curve-amount`=0 → straight approaches; higher → visibly bowed.
4. **Selection:** the sweep still serpentines through nearby blocks; slow/far blocks deprioritized; the floor is mined last; nothing gets stuck.
5. **Walking unaffected:** with pathfinder + auto-walk, the walking turn is unchanged.

---

## Self-Review

**Spec coverage:**
- `Ease` port → Task 1. ✅
- `EaseRotation` (queue, Bézier, ease, distance-scale, wrap) → Task 2. ✅
- `FaceScatter` 20-point face scatter → Task 3. ✅
- Break-arrival gate → Task 4 (pure) + Task 5 step 13 (wiring). ✅
- `scheduleTransition` + `scatteredAimPoints` + settle hop → Task 5. ✅
- `applyRotationFrame` MINING branch on `miningRot`; walking untouched → Task 5 step 12. ✅
- Four settings added, three removed, `rotation-speed` re-described → Task 5 step 2. ✅
- Selection-cost port with floor-last retained → Task 6. ✅
- Remove ramp / AimJitter / TurnWander + tests → Task 7. ✅

**Placeholder scan:** none — every step carries concrete code and exact commands. ✅

**Type consistency:** `EaseRotation.Step(float,float,long,Ease,float)` and `Aim(float,float)` match all call sites; `scaleDurationByDistance(double,long)` / `pythagoras(float,float)` / `bezier(...)` signatures match Tasks 2 and 5; `BreakCadenceController.tick(...,boolean)` (T4) matches the T5 call; `Ease.pick(Random)` matches T5; `FaceScatter.pointsOnFace(int,int,int,int,Random)` matches T5. `crosshairOnTarget` field (T5) feeds `tickAdaptiveBreak` (T5 step 13). ✅
