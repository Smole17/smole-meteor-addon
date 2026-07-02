# SuperMiner Head-Turn Liveliness Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a small organic wander to SuperMiner's mining head-turn glide so it reads as a live human micro-adjustment instead of a perfectly clean bezier — calm at the turn endpoints and near the block so vanilla break progress is undisturbed.

**Architecture:** A new pure, Minecraft-free `TurnWander` (sum of two incommensurate sines per axis, per-glide random phases, bell-shaped by `sin(π·t)` × the same near-block attenuation `frameJitter` uses). Applied in `SuperMiner.applyRotationFrame` alongside the existing `frameJitter`, only on the mining (non-FOLLOW) rotation path. Independent of the sweep `rotationPattern`, so it works even in `Direct`. The committed `RotationController` motion engine is untouched.

**Tech Stack:** Java 17 source, Fabric + Meteor Client 1.21.11, JUnit 5. Build on JDK 21.

## Global Constraints

- Target **MC 1.21.11 / Meteor 1.21.11-SNAPSHOT**; Java 17+ source.
- **Build and test on JDK 21.** Prefix every gradle command: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew ...`
- **`TurnWander` MUST NOT import any `net.minecraft.*` type** — pure and unit-tested. `java.util.Random` is allowed.
- Do **not** modify `RotationController` or its tests.
- Wander applies **only on the mining (non-FOLLOW) path** — not while walking.
- The wander's bell must be **identical** to `frameJitter`'s: `sin(π·t) · clamp((remaining − 2.5f)/15f, 0, 1)` — zero at `t=0`/`t=1` and when `remaining ≤ 2.5°` (dead zone).
- No new dependencies. Not a new module.
- **Staging discipline:** the working tree has unrelated untracked in-flight files (`MineVsWalkPolicy`, `DigDownPolicy`, etc.). Stage only each task's explicit paths — never `git add -A`.

---

### Task 1: `TurnWander` pure wander helper

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/TurnWander.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/TurnWanderTest.java`

**Interfaces:**
- Produces: `TurnWander(java.util.Random random)`; `void newGlide()`; `float[] offset(long nowMs, float t, float remainingDeg, float amplitudeDeg)` returning `{dYaw, dPitch}` in degrees, each bounded by `amplitudeDeg`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/TurnWanderTest.java`:

```java
package ru.smole.addon.feature.superminer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

class TurnWanderTest {

    private static TurnWander wander(long seed) {
        return new TurnWander(new Random(seed));
    }

    @Test
    void zeroAmplitude_isSilent() {
        TurnWander w = wander(1);
        for (long t = 0; t < 2000; t += 50) {
            float[] o = w.offset(t, 0.5f, 20f, 0f);
            assertEquals(0f, o[0], 0f);
            assertEquals(0f, o[1], 0f);
        }
    }

    @Test
    void endpointsAreSilent() {
        TurnWander w = wander(2);
        float[] atStart = w.offset(0L, 0f, 20f, 0.8f);
        float[] atEnd = w.offset(100L, 1f, 20f, 0.8f);
        // t=0: sin(0)=0 exactly; t=1: sin(pi)~1.2e-16, so allow tiny slack.
        assertTrue(Math.abs(atStart[0]) <= 1e-4f && Math.abs(atStart[1]) <= 1e-4f);
        assertTrue(Math.abs(atEnd[0]) <= 1e-4f && Math.abs(atEnd[1]) <= 1e-4f);
    }

    @Test
    void deadZoneIsSilent() {
        TurnWander w = wander(3);
        // remaining <= 2.5 -> attenuation 0, even mid-turn.
        for (long t = 0; t < 1000; t += 50) {
            float[] o = w.offset(t, 0.5f, 2.5f, 0.8f);
            assertEquals(0f, o[0], 0f);
            assertEquals(0f, o[1], 0f);
        }
    }

    @Test
    void midTurn_isNonzero() {
        TurnWander w = wander(4);
        boolean anyNonzero = false;
        for (long t = 20; t <= 600; t += 20) {
            float[] o = w.offset(t, 0.5f, 20f, 0.8f);
            if (Math.abs(o[0]) > 1e-4f || Math.abs(o[1]) > 1e-4f) { anyNonzero = true; break; }
        }
        assertTrue(anyNonzero, "wander should move mid-turn");
    }

    @Test
    void boundedByAmplitude() {
        TurnWander w = wander(5);
        float amp = 0.8f;
        for (long t = 0; t <= 3000; t += 7) {
            float tt = (t % 1000) / 1000f; // sweep t across 0..1
            float[] o = w.offset(t, tt, 20f, amp);
            assertTrue(Math.abs(o[0]) <= amp + 1e-4f, "dYaw within amplitude");
            assertTrue(Math.abs(o[1]) <= amp + 1e-4f, "dPitch within amplitude");
        }
    }

    @Test
    void advancingTime_wanders() {
        TurnWander w = wander(6);
        float[] a = w.offset(100L, 0.5f, 20f, 0.8f);
        float[] b = w.offset(400L, 0.5f, 20f, 0.8f);
        assertTrue(Math.abs(a[0] - b[0]) > 1e-4f || Math.abs(a[1] - b[1]) > 1e-4f,
            "same t/remaining, later time -> different offset");
    }

    @Test
    void newGlide_changesSequence() {
        TurnWander w = wander(7);
        float[] first = w.offset(100L, 0.5f, 20f, 0.8f);
        w.newGlide();
        float[] second = w.offset(100L, 0.5f, 20f, 0.8f);
        assertTrue(Math.abs(first[0] - second[0]) > 1e-4f || Math.abs(first[1] - second[1]) > 1e-4f,
            "new glide reseeds phases -> different wander");
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "ru.smole.addon.feature.superminer.TurnWanderTest"`
Expected: FAIL — `TurnWander` does not exist (compilation error).

- [ ] **Step 3: Create `TurnWander`**

Create `src/main/java/ru/smole/addon/feature/superminer/TurnWander.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.Random;

/**
 * Pure organic head-turn wander. During a mining glide the crosshair otherwise
 * follows a perfectly clean bezier, which looks robotic; this adds a small,
 * live-looking wander — a sum of two incommensurate sines per axis with per-glide
 * random phases — shaped by the same bell {@code SuperMiner.frameJitter} uses so
 * it fades in over the turn, dies at both endpoints, and is silent in the block's
 * dead zone (so vanilla break progress is undisturbed). No Minecraft types.
 */
public final class TurnWander {

    // Angular frequencies (rad/ms): two incommensurate sines per axis for an
    // organic, non-repeating wobble at a few-hundred-ms period.
    private static final double WY1 = 2.0 * Math.PI / 450.0;
    private static final double WY2 = 2.0 * Math.PI / 270.0;
    private static final double WP1 = 2.0 * Math.PI / 520.0;
    private static final double WP2 = 2.0 * Math.PI / 330.0;

    private final Random random;

    private double phaseMs = 0.0;
    private long lastMs = Long.MIN_VALUE;
    private float pYaw1, pYaw2, pPitch1, pPitch2;

    public TurnWander(Random random) {
        this.random = random;
        newGlide();
    }

    /** Fresh per-glide random phase offsets so every turn wanders differently;
     *  resets the phase clock and the frame-dt seed. Call when a new glide starts. */
    public void newGlide() {
        pYaw1 = (float) (random.nextDouble() * 2.0 * Math.PI);
        pYaw2 = (float) (random.nextDouble() * 2.0 * Math.PI);
        pPitch1 = (float) (random.nextDouble() * 2.0 * Math.PI);
        pPitch2 = (float) (random.nextDouble() * 2.0 * Math.PI);
        phaseMs = 0.0;
        lastMs = Long.MIN_VALUE;
    }

    /**
     * Wander offset for this render frame, in degrees.
     *
     * @param nowMs        monotonic milliseconds (advances the wander phase)
     * @param t            glide progress 0..1 (drives the sin(pi*t) bell)
     * @param remainingDeg schedule-remaining distance in degrees (near-block attenuation)
     * @param amplitudeDeg max wander amplitude in degrees; <= 0 disables it
     * @return {dYaw, dPitch}, each with |value| <= amplitudeDeg
     */
    public float[] offset(long nowMs, float t, float remainingDeg, float amplitudeDeg) {
        float dt = lastMs == Long.MIN_VALUE ? 16f : Math.min(100f, Math.max(0f, nowMs - lastMs));
        lastMs = nowMs;
        phaseMs += dt;

        float bell = (float) Math.sin(Math.PI * t)
            * Math.min(1f, Math.max(0f, (remainingDeg - 2.5f) / 15f));
        if (amplitudeDeg <= 0f || bell <= 0f) {
            return new float[]{0f, 0f};
        }

        // Weights sum to 1 so |sine sum| <= 1, hence |offset| <= amplitudeDeg.
        float wYaw = amplitudeDeg * (0.6f * (float) Math.sin(WY1 * phaseMs + pYaw1)
            + 0.4f * (float) Math.sin(WY2 * phaseMs + pYaw2));
        float wPitch = amplitudeDeg * (0.6f * (float) Math.sin(WP1 * phaseMs + pPitch1)
            + 0.4f * (float) Math.sin(WP2 * phaseMs + pPitch2));
        return new float[]{wYaw * bell, wPitch * bell};
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "ru.smole.addon.feature.superminer.TurnWanderTest"`
Expected: PASS (7 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/TurnWander.java \
        src/test/java/ru/smole/addon/feature/superminer/TurnWanderTest.java
git commit -m "feat(superminer): pure TurnWander organic head-turn wander

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01ER2g4KSctBTKDRBCQ9CtzM"
```

---

### Task 2: Wire `TurnWander` into SuperMiner

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: `TurnWander(Random)`, `TurnWander.newGlide()`, `TurnWander.offset(long, float, float, float)` (Task 1); the existing `RotationController.Progress` (`.t()`, `.remaining()`).
- Produces: no new API; a new `turn-liveliness` setting and the wander applied to the mining rotation. Verified by a clean build.

> No unit test (Minecraft-bound); verified by `./gradlew build`. Apply all edits, build, commit.

- [ ] **Step 1: Add the `TurnWander` import**

Find:
```java
import ru.smole.addon.feature.superminer.RotationController;
```
Insert immediately below it:
```java
import ru.smole.addon.feature.superminer.TurnWander;
```

- [ ] **Step 2: Add the `turn-liveliness` setting (Rotation group)**

Find (the end of the `rotation-speed` setting block):
```java
        .min(5).max(180).sliderRange(5, 180)
        .build()
    );
```
Replace with (same block, then the new setting in the same group):
```java
        .min(5).max(180).sliderRange(5, 180)
        .build()
    );

    private final Setting<Double> turnLiveliness = sgRotation.add(new DoubleSetting.Builder()
        .name("turn-liveliness")
        .description("Degrees of organic wander added while turning the head to a block (0 = perfectly smooth).")
        .defaultValue(0.8)
        .min(0).max(3).sliderRange(0, 3)
        .build()
    );
```

- [ ] **Step 3: Add the `turnWander` field**

Find:
```java
    private RotationController rot;
```
Insert immediately below it:
```java
    private TurnWander turnWander;
```

- [ ] **Step 4: Instantiate `turnWander` in `onActivate`**

Find:
```java
        rot = new RotationController(new Random());
```
Replace with:
```java
        rot = new RotationController(new Random());
        turnWander = new TurnWander(new Random());
```

- [ ] **Step 5: Reseed the wander when a fresh glide is scheduled**

Find:
```java
                rot.glideTo(rotTargetYaw, rotTargetPitch, durationMs, nowMs());
```
Replace with:
```java
                rot.glideTo(rotTargetYaw, rotTargetPitch, durationMs, nowMs());
                turnWander.newGlide();
```

- [ ] **Step 6: Apply the wander in `applyRotationFrame`**

Find:
```java
        if (rot.mode() != RotationController.Mode.FOLLOW) {
            // Mining glide/rest: ride the jitter bell and clamp to the endpoint
            // pitch bounds; record it as the last mining look for restore.
            float[] j = frameJitter(now);
            yaw += j[0];
            pitch = MathHelper.clamp(pitch + j[1], minPitch.get().floatValue(), clampMaxPitch);
            lastMiningYaw = yaw;
            lastMiningPitch = pitch;
        }
```
Replace with:
```java
        if (rot.mode() != RotationController.Mode.FOLLOW) {
            // Mining glide/rest: ride the sweep-pattern jitter bell plus the organic
            // turn wander, then clamp to the endpoint pitch bounds; record it as the
            // last mining look for restore.
            float[] j = frameJitter(now);
            RotationController.Progress p = rot.progress();
            float[] w = turnWander.offset(now, p.t(), p.remaining(), turnLiveliness.get().floatValue());
            yaw += j[0] + w[0];
            pitch = MathHelper.clamp(pitch + j[1] + w[1], minPitch.get().floatValue(), clampMaxPitch);
            lastMiningYaw = yaw;
            lastMiningPitch = pitch;
        }
```

- [ ] **Step 7: Build**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: `BUILD SUCCESSFUL`; all tests pass (including Task 1's `TurnWanderTest`).

- [ ] **Step 8: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): apply organic turn wander to the mining head-turn

Adds a turn-liveliness setting (default 0.8deg) and applies TurnWander in
applyRotationFrame alongside frameJitter on the non-FOLLOW rotation path, so the
head-turn glide looks live instead of perfectly smooth. Calm at endpoints and in
the block dead zone. RotationController untouched.

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01ER2g4KSctBTKDRBCQ9CtzM"
```

---

## Self-Review

**1. Spec coverage:**
- Pure `TurnWander` (2 sines/axis, per-glide random phases, bell = `sin(π·t)`×`clamp((remaining−2.5)/15)`) → Task 1. ✓
- `|offset| ≤ amplitude`, silent at endpoints, silent in dead zone, silent when amplitude 0 → Task 1 tests. ✓
- Applied in `applyRotationFrame` alongside `frameJitter`, non-FOLLOW only → Task 2 Step 6. ✓
- `newGlide()` on fresh glide → Task 2 Step 5. ✓
- `turn-liveliness` setting, Rotation group, default 0.8, range 0–3 → Task 2 Step 2. ✓
- `RotationController` untouched → no task modifies it. ✓
- Field + init → Task 2 Steps 3–4; import → Step 1. ✓

**2. Placeholder scan:** No TBD/TODO; every code step has complete code; every command has expected output. ✓

**3. Type consistency:** `TurnWander(Random)`, `newGlide()`, `offset(long, float, float, float)→float[]` defined in Task 1, consumed identically in Task 2 Steps 4–6. `turnLiveliness` is `Setting<Double>` → `.get().floatValue()` at the call site. `RotationController.Progress` accessors `.t()`/`.remaining()` match the committed class. ✓

No issues found.
