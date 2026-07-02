# SuperMiner Render-Frame Rotation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make SuperMiner's aiming frame-rate smooth (drive rotation on the render event by wall-clock time, like MightyMiner) and make walking face its direction of travel before moving instead of crabbing sideways.

**Architecture:** Split "where to look" (tick) from "how far along the motion we are" (frame). A new pure `RotationController` owns the applied rotation and advances it by real time — a fixed-duration eased cubic-bezier `GLIDE` for mining, a rate-limited `FOLLOW` for walking. `SweepAimController` is slimmed to target selection + anti-stuck, returning a `TargetDecision`. `SuperMiner`'s tick schedules glides/follows; a per-frame handler samples the controller and applies it to the player. `PathExecutor` gains a look-ahead heading and a face-before-move gate.

**Tech Stack:** Java 17 (Fabric/Loom), Meteor Client API, JUnit 5. Pure controllers avoid all Minecraft classes so they unit-test without a client.

## Global Constraints

- **Build with JDK 21.** The machine default (JDK 25) breaks Lombok annotation processing. Run gradle with `JAVA_HOME="$(/usr/libexec/java_home -v 21)"`.
- **Target:** MC 1.21.11 / Meteor 1.21.11-SNAPSHOT (from `gradle.properties`). Java 17+ source level.
- **Pure controllers stay MC-free:** `RotationController`, `SweepAimController`, `WalkMath` must not import `net.minecraft.*` — time is passed in as a `long nowMs` (monotonic milliseconds) so tests are deterministic.
- **Tests:** JUnit 5 (`useJUnitPlatform()`), packages mirror `src/main/java` under `src/test/java`.
- **No new module registration or mixin** — this is internal to the existing `SuperMiner` module; do NOT touch `SmoleAddon.java` or `smole-addon.json`.
- **`rotation-speed` keeps its "degrees per tick" meaning** (converted to a glide duration in ms); no new user settings.

---

## File Structure

- **Create** `src/main/java/ru/smole/addon/feature/superminer/RotationController.java` — pure render-frame rotation driver (GLIDE/FOLLOW/REST). Owns bezier/ease/curve/yaw-continuity moved out of `SweepAimController`.
- **Create** `src/test/java/ru/smole/addon/feature/superminer/RotationControllerTest.java` — landing/continuity/follow/rest/sync/idempotence tests.
- **Modify** `src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java` — slim `tick(...)` to return `TargetDecision`; drop interpolation; keep selection + anti-stuck + the `wrapDegrees`/`angularDistance`/`stepAngle` statics (shared math home).
- **Rework** `src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java` — drop interpolation/landing/jitter assertions (they move to `RotationControllerTest`); keep selection/exclusion/dwell/travel/prune/wrap re-anchored to the new signature.
- **Modify** `src/main/java/ru/smole/addon/feature/SuperMiner.java` — add `RotationController`; move rotation apply + jitter to a per-frame handler in `onRender`; tick only decides; wire walking through `FOLLOW`.
- **Modify** `src/main/java/ru/smole/addon/pathfinder/WalkMath.java` — add pure `lookaheadYaw(...)` and `facingHeading(...)`.
- **Create** `src/test/java/ru/smole/addon/pathfinder/WalkMathTest.java` — tests for the two new pure helpers.
- **Modify** `src/main/java/ru/smole/addon/pathfinder/PathExecutor.java` — compute a look-ahead `predictedYaw`; gate forward/strafe on facing it; add `predictedYaw` to `MovementInput`.

---

## Task 1: `RotationController` — pure render-frame driver

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/RotationController.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/RotationControllerTest.java`

**Interfaces:**
- Consumes: `SweepAimController.wrapDegrees`, `SweepAimController.angularDistance`, `SweepAimController.stepAngle` (already public statics; unchanged by Task 2).
- Produces:
  - `RotationController(java.util.Random random)`
  - `enum Mode { GLIDE, FOLLOW, REST }`
  - `record Aim(float yaw, float pitch)`
  - `record Progress(float t, float eased, float remaining)`
  - `void sync(float yaw, float pitch)`
  - `void glideTo(float toYaw, float toPitch, long durationMs, long nowMs)`
  - `void follow(float degPerSec)`
  - `Aim sample(long nowMs, float toYaw, float toPitch)`
  - `Mode mode()`, `float curYaw()`, `float curPitch()`, `Progress progress()`

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/ru/smole/addon/feature/superminer/RotationControllerTest.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.Random;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.RotationController.Aim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RotationControllerTest {

    @Test
    void glide_lands_exactly_on_target_at_end_of_duration() {
        for (long seed = 0; seed < 8; seed++) {
            RotationController r = new RotationController(new Random(seed));
            r.sync(0f, 0f);
            r.glideTo(40f, 0f, 200L, 0L);
            // Sample early (t=0.1): an ease-out curve is already ~87% of the way
            // at the temporal midpoint, so "not landed" must be checked before
            // the schedule has all but arrived, not at t=0.5.
            Aim early = r.sample(20L, 40f, 0f);
            assertTrue(SweepAimController.angularDistance(early.yaw(), early.pitch(), 40f, 0f) > 2.5f,
                "seed " + seed + ": must not teleport onto the target early");
            Aim end = r.sample(200L, 40f, 0f);
            assertEquals(0f, SweepAimController.angularDistance(end.yaw(), end.pitch(), 40f, 0f), 1e-3,
                "seed " + seed + ": lands exactly at t=1");
            assertEquals(RotationController.Mode.REST, r.mode(), "seed " + seed + ": at end -> REST");
        }
    }

    @Test
    void glide_follows_moving_target_and_lands_on_live_angles() {
        RotationController r = new RotationController(new Random(1));
        r.sync(0f, 0f);
        r.glideTo(40f, 0f, 200L, 0L);
        r.sample(50L, 41f, 0f);
        r.sample(100L, 42f, 0f);
        r.sample(150L, 43f, 0f);
        Aim end = r.sample(200L, 44f, 0f); // target drifted to 44 by landing
        assertEquals(0f, SweepAimController.angularDistance(end.yaw(), end.pitch(), 44f, 0f), 1e-3);
    }

    @Test
    void drift_across_180_bends_instead_of_snapping() {
        for (long seed = 0; seed < 8; seed++) {
            RotationController r = new RotationController(new Random(seed));
            r.sync(0f, 0f);
            r.glideTo(179f, 0f, 400L, 0L);
            float yaw = 0f;
            boolean landed = false;
            for (long t = 40; t <= 800 && !landed; t += 40) {
                float live = t < 160 ? 179f : -179.5f; // drifts past the seam at t=160ms
                Aim a = r.sample(t, live, 0f);
                float delta = SweepAimController.wrapDegrees(a.yaw() - yaw);
                assertTrue(delta > -2f && delta < 90f,
                    "seed " + seed + " t " + t + ": tick moved " + delta);
                yaw = a.yaw();
                landed = Math.abs(SweepAimController.wrapDegrees(yaw + 179.5f)) < 0.5f;
            }
            assertTrue(landed, "seed " + seed + ": must land on the drifted target");
        }
    }

    @Test
    void follow_moves_at_deg_per_sec_and_clamps_to_target() {
        RotationController r = new RotationController(new Random(0));
        r.sync(0f, 0f);
        r.follow(90f);
        r.sample(0L, 100f, 0f);            // first sample: dt=0 -> no move
        Aim a = r.sample(1000L, 100f, 0f); // 1s at 90 deg/s -> 90 deg
        assertEquals(90f, a.yaw(), 1e-2);
        Aim b = r.sample(2000L, 100f, 0f); // reaches and clamps at 100
        assertEquals(100f, b.yaw(), 1e-2);
    }

    @Test
    void rest_tracks_a_moving_target_exactly() {
        RotationController r = new RotationController(new Random(0));
        r.sync(50f, 0f);
        r.glideTo(50f, 0f, 1L, 0L); // zero-distance -> REST at first sample
        r.sample(10L, 50f, 0f);
        assertEquals(RotationController.Mode.REST, r.mode());
        Aim a = r.sample(20L, 53f, 1f);
        assertEquals(53f, a.yaw(), 1e-4);
        assertEquals(1f, a.pitch(), 1e-4);
    }

    @Test
    void sync_cancels_in_flight_glide() {
        RotationController r = new RotationController(new Random(0));
        r.sync(0f, 0f);
        r.glideTo(90f, 0f, 500L, 0L);
        r.sample(100L, 90f, 0f);
        r.sync(10f, -5f);
        assertEquals(RotationController.Mode.REST, r.mode());
        assertEquals(10f, r.curYaw(), 1e-4);
        assertEquals(-5f, r.curPitch(), 1e-4);
    }

    @Test
    void subepsilon_retarget_does_not_restart_the_glide() {
        RotationController r = new RotationController(new Random(3));
        r.sync(0f, 0f);
        r.glideTo(40f, 0f, 200L, 0L);
        r.sample(100L, 40f, 0f);
        r.glideTo(40.5f, 0f, 200L, 100L); // 0.5 deg < 1 deg epsilon -> ignored
        Aim end = r.sample(200L, 40.5f, 0f);
        // If it had restarted at t=100ms it would be only halfway here; it must
        // instead honour the original schedule and be landed at t=200ms.
        assertEquals(0f, SweepAimController.angularDistance(end.yaw(), end.pitch(), 40.5f, 0f), 1e-2);
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew test --tests "*RotationControllerTest"`
Expected: FAIL — compile error, `RotationController` does not exist.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/RotationController.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.Random;

/**
 * Render-frame rotation driver: advances the applied crosshair rotation by real
 * wall-clock time so the motion is smooth at the render frame rate instead of
 * quantized to the 20 Hz tick. Ported from MightyMiner's RotationHandler — each
 * retarget schedules a fixed-duration eased cubic-bezier GLIDE that lands
 * exactly on the (possibly moving) target; walking uses a rate-limited FOLLOW
 * toward a live heading. Deliberately free of Minecraft classes so it is
 * unit-testable; time is passed in as {@code nowMs} (monotonic milliseconds).
 */
public final class RotationController {

    public enum Mode { GLIDE, FOLLOW, REST }

    public record Aim(float yaw, float pitch) {}

    /** Progress of the current glide at the last {@link #sample} call; drives
     *  the caller's jitter bell. {@code remaining} is angular degrees left. */
    public record Progress(float t, float eased, float remaining) {}

    /** MightyMiner's rotation eases (ease-out-circ excluded: its infinite
     *  initial slope reads as a snap). */
    private enum Ease {
        OUT_SINE { float apply(float t) { return (float) Math.sin(t * Math.PI / 2.0); } },
        IN_OUT_SINE { float apply(float t) { return (float) (-(Math.cos(t * Math.PI) - 1.0) / 2.0); } },
        OUT_QUAD { float apply(float t) { return 1f - (1f - t) * (1f - t); } },
        OUT_CUBIC { float apply(float t) { return 1f - (1f - t) * (1f - t) * (1f - t); } };

        abstract float apply(float t);

        private static final Ease[] VALUES = values();
    }

    /** A glide within this angular distance of its target rests (jitter dies,
     *  break progress accumulates). */
    private static final float DEAD_ZONE_DEG = 2.5f;
    /** A retarget whose endpoint moved less than this does not restart a live
     *  glide — avoids per-tick re-anchor stutter when the target barely moves. */
    private static final float RETARGET_EPSILON_DEG = 1.0f;

    private final Random random;

    private Mode mode = Mode.REST;
    private float curYaw, curPitch;

    // Glide state
    private float glideStartYaw, glideStartPitch;
    private float glideInitialDist;
    private float endYaw, endPitch;
    private long glideStartMs;
    private long glideDurationMs;
    private float prevDYaw;
    private float curveSign = 1f;
    private Ease ease = Ease.OUT_SINE;
    private Progress progress = new Progress(0f, 0f, 0f);

    // Follow state
    private float followDegPerSec;
    private long lastSampleMs = Long.MIN_VALUE;

    public RotationController(Random random) {
        this.random = random;
    }

    public Mode mode() { return mode; }
    public float curYaw() { return curYaw; }
    public float curPitch() { return curPitch; }
    public Progress progress() { return progress; }

    /** Snap internal state to the live camera; cancels any glide/follow. */
    public void sync(float yaw, float pitch) {
        curYaw = yaw;
        curPitch = pitch;
        mode = Mode.REST;
        lastSampleMs = Long.MIN_VALUE;
    }

    /** Start a timed mining glide from the current rotation to (toYaw,toPitch)
     *  over durationMs. A sub-epsilon change to an in-flight glide is ignored. */
    public void glideTo(float toYaw, float toPitch, long durationMs, long nowMs) {
        if (mode == Mode.GLIDE
            && SweepAimController.angularDistance(endYaw, endPitch, toYaw, toPitch) < RETARGET_EPSILON_DEG) {
            return;
        }
        glideStartYaw = curYaw;
        glideStartPitch = curPitch;
        glideInitialDist = SweepAimController.angularDistance(curYaw, curPitch, toYaw, toPitch);
        glideStartMs = nowMs;
        glideDurationMs = Math.max(1L, durationMs);
        prevDYaw = SweepAimController.wrapDegrees(toYaw - curYaw);
        curveSign = random.nextBoolean() ? 1f : -1f;
        ease = Ease.VALUES[random.nextInt(Ease.VALUES.length)];
        endYaw = toYaw;
        endPitch = toPitch;
        mode = Mode.GLIDE;
    }

    /** Switch to rate-limited follow at degPerSec; the target is supplied per
     *  frame to {@link #sample}. */
    public void follow(float degPerSec) {
        if (mode != Mode.FOLLOW) lastSampleMs = Long.MIN_VALUE;
        mode = Mode.FOLLOW;
        followDegPerSec = degPerSec;
    }

    /** Advance and return the rotation for this instant. */
    public Aim sample(long nowMs, float toYaw, float toPitch) {
        if (mode == Mode.FOLLOW) return sampleFollow(nowMs, toYaw, toPitch);

        endYaw = toYaw;
        endPitch = toPitch;

        if (mode == Mode.REST) {
            curYaw = toYaw;
            curPitch = toPitch;
            progress = new Progress(1f, 1f, 0f);
            return new Aim(curYaw, curPitch);
        }

        float t = glideDurationMs <= 0 ? 1f
            : clamp01((float) (nowMs - glideStartMs) / (float) glideDurationMs);
        float eased = ease.apply(t);

        float rawDYaw = SweepAimController.wrapDegrees(toYaw - glideStartYaw);
        float dYaw = prevDYaw + SweepAimController.wrapDegrees(rawDYaw - prevDYaw);
        prevDYaw = dYaw;
        float dPitch = toPitch - glideStartPitch;

        float c1Yaw = dYaw * 0.05f * curveSign;
        float c1Pitch = dYaw * 0.1f * curveSign;
        float yaw = glideStartYaw + bezier(eased, c1Yaw, dYaw);
        float pitch = glideStartPitch + bezier(eased, c1Pitch, dPitch);

        float remaining = (1f - eased) * glideInitialDist;
        progress = new Progress(t, eased, remaining);
        curYaw = yaw;
        curPitch = pitch;

        // Land: at t>=1, or once the eased schedule has all but arrived
        // (remaining is the schedule-progress estimate, not the instantaneous
        // arc position, so the sideways bow never rests the glide early), snap
        // onto the live target and rest so vanilla break progress accumulates.
        if (t >= 1f || remaining <= DEAD_ZONE_DEG) {
            mode = Mode.REST;
            curYaw = toYaw;
            curPitch = toPitch;
        }
        return new Aim(curYaw, curPitch);
    }

    private Aim sampleFollow(long nowMs, float toYaw, float toPitch) {
        float dtSec = lastSampleMs == Long.MIN_VALUE ? 0f
            : Math.max(0f, (nowMs - lastSampleMs) / 1000f);
        lastSampleMs = nowMs;
        float maxStep = followDegPerSec * dtSec;
        curYaw = SweepAimController.stepAngle(curYaw, toYaw, maxStep);
        curPitch = SweepAimController.stepAngle(curPitch, toPitch, maxStep);
        progress = new Progress(1f, 1f, 0f);
        return new Aim(curYaw, curPitch);
    }

    /** Cubic bezier from 0 to end; the far control point mirrors the near one
     *  (c2 = end - c1), guaranteeing bezier(1) == end exactly. */
    private static float bezier(float t, float c1, float end) {
        float u = 1f - t;
        float c2 = end - c1;
        return 3f * u * u * t * c1 + 3f * u * t * t * c2 + t * t * t * end;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew test --tests "*RotationControllerTest"`
Expected: PASS (7 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/RotationController.java \
        src/test/java/ru/smole/addon/feature/superminer/RotationControllerTest.java
git commit -m "$(cat <<'EOF'
feat(superminer): add RotationController render-frame rotation driver

Time-based eased cubic-bezier GLIDE (lands exactly on a moving target,
yaw-continuous across ±180) and rate-limited FOLLOW, sampled by wall-clock
ms. Pure/MC-free and unit-tested. Not wired in yet.

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014J4MHU5nB3tUwuSF1KdKqH
EOF
)"
```

---

## Task 2: Slim `SweepAimController` to selection + anti-stuck

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java`
- Rework: `src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java`

**Interfaces:**
- Consumes: nothing new.
- Produces:
  - `record TargetDecision(long targetId, float yaw, float pitch, boolean retargeted, boolean onTarget)`
  - `TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates)` (signature changed: `maxStepDeg`, `jitterYaw`, `jitterPitch` removed; return type changed from `Aim` to `TargetDecision`)
  - Unchanged public surface: `Candidate`, `NO_TARGET`, `targetId()`, `reset()`, and the static helpers `wrapDegrees`, `angularDistance`, `stepAngle`.
  - Removed: the `Aim` record (moves to `RotationController`).

- [ ] **Step 1: Rewrite the test to the new API (failing)**

Replace the entire contents of `src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java` with:

```java
package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.SweepAimController.Candidate;
import ru.smole.addon.feature.superminer.SweepAimController.TargetDecision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SweepAimControllerTest {

    private static SweepAimController controller() {
        return new SweepAimController(100, 100, new Random(42));
    }

    @Test
    void selects_nearest_candidate_by_angle() {
        SweepAimController c = controller();
        List<Candidate> candidates = List.of(
            new Candidate(1L, 60f, 0f),
            new Candidate(2L, 10f, 5f),
            new Candidate(3L, -40f, 0f)
        );
        TargetDecision d = c.tick(0f, 0f, candidates);
        assertEquals(2L, d.targetId());
        assertEquals(2L, c.targetId());
        assertTrue(d.retargeted(), "first selection is a retarget");
    }

    @Test
    void decision_carries_the_target_aim_point() {
        SweepAimController c = controller();
        TargetDecision d = c.tick(0f, 0f, List.of(new Candidate(7L, 40f, -12f)));
        assertEquals(40f, d.yaw(), 1e-4);
        assertEquals(-12f, d.pitch(), 1e-4);
    }

    @Test
    void selection_is_wrap_aware_across_180() {
        // From yaw 170: candidate at -170 is 20 deg away (short way through 180),
        // candidate at 140 is 30 deg away.
        SweepAimController c = controller();
        TargetDecision d = c.tick(170f, 0f, List.of(
            new Candidate(1L, 140f, 0f),
            new Candidate(2L, -170f, 0f)
        ));
        assertEquals(2L, d.targetId());
    }

    @Test
    void retargets_immediately_when_target_breaks() {
        SweepAimController c = controller();
        List<Candidate> both = List.of(new Candidate(1L, 40f, 0f), new Candidate(2L, -60f, 0f));
        c.tick(0f, 0f, both);
        assertEquals(1L, c.targetId());
        // Target 1 gone: the very next tick must already point at 2, no NO_TARGET gap.
        TargetDecision d = c.tick(0f, 0f, List.of(new Candidate(2L, -60f, 0f)));
        assertEquals(2L, d.targetId());
        assertTrue(d.retargeted());
    }

    @Test
    void on_target_flag_tracks_the_dead_zone() {
        SweepAimController c = controller();
        // 1.5 deg away -> inside the 2.5 deg dead zone.
        TargetDecision near = c.tick(0f, 0f, List.of(new Candidate(1L, 1.5f, 0f)));
        assertTrue(near.onTarget());
        // 30 deg away -> outside.
        SweepAimController c2 = controller();
        TargetDecision far = c2.tick(0f, 0f, List.of(new Candidate(1L, 30f, 0f)));
        assertFalse(far.onTarget());
    }

    @Test
    void rested_target_that_drifts_out_of_dead_zone_requests_a_new_glide() {
        SweepAimController c = controller();
        // Land on it (dead zone) first.
        c.tick(0f, 0f, List.of(new Candidate(7L, 1f, 0f)));
        TargetDecision rested = c.tick(1f, 0f, List.of(new Candidate(7L, 1f, 0f)));
        assertTrue(rested.onTarget());
        assertFalse(rested.retargeted(), "no new glide while resting on it");
        // Aim point jumps 40 deg away (player moved) while we were resting.
        TargetDecision drifted = c.tick(1f, 0f, List.of(new Candidate(7L, 41f, 0f)));
        assertEquals(7L, drifted.targetId());
        assertTrue(drifted.retargeted(), "drift out of the dead zone must trigger a fresh glide");
    }

    @Test
    void serpentine_visits_grid_in_nearest_angle_order() {
        SweepAimController c = controller();
        List<Candidate> candidates = new ArrayList<>(List.of(
            new Candidate(1L, -20f, 0f),
            new Candidate(2L, 0f, 0f),
            new Candidate(3L, 20f, 0f),
            new Candidate(4L, 20f, 10f),
            new Candidate(5L, 0f, 10f),
            new Candidate(6L, -20f, 10f)
        ));
        List<Long> visitOrder = new ArrayList<>();
        float yaw = 0f, pitch = 0f;
        for (int i = 0; i < 500 && !candidates.isEmpty(); i++) {
            TargetDecision d = c.tick(yaw, pitch, candidates);
            long id = d.targetId();
            // Simulate the crosshair arriving on the chosen target, then it breaks.
            Candidate t = candidates.stream().filter(x -> x.id() == id).findFirst().orElse(null);
            if (t != null) {
                yaw = t.yaw();
                pitch = t.pitch();
                if (d.onTarget()) {
                    visitOrder.add(id);
                    candidates.remove(t);
                }
            }
        }
        assertEquals(List.of(2L, 5L, 4L, 3L, 1L, 6L), visitOrder);
    }

    @Test
    void stuck_target_is_excluded_then_becomes_eligible_after_ttl() {
        // Candidate at 1 deg is inside the dead zone: every tick counts as dwell.
        // failsafe=3 (breakTicks=1 -> budget 3): selection tick 1 doesn't count,
        // ticks 2-4 dwell (counter 1-3), tick 5 exceeds (counter 4 > 3) -> excluded.
        SweepAimController c = new SweepAimController(3, 5, new Random(42));
        List<Candidate> one = List.of(new Candidate(7L, 1f, 0f));
        for (int i = 0; i < 4; i++) {
            c.tick(1f, 0f, one);
            assertEquals(7L, c.targetId());
        }
        c.tick(1f, 0f, one); // dwell exceeds budget -> excluded
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        for (int i = 0; i < 4; i++) {
            c.tick(1f, 0f, one);
            assertEquals(SweepAimController.NO_TARGET, c.targetId());
        }
        c.tick(1f, 0f, one); // TTL expired -> selectable again
        assertEquals(7L, c.targetId());
    }

    @Test
    void long_glide_is_not_excluded_by_dwell_budget_but_travel_cap_fires() {
        // Crosshair pinned 150 deg away (never lands): dwell must NOT exclude it;
        // the 100-tick travel cap eventually does.
        SweepAimController c = new SweepAimController(3, 100, new Random(42));
        List<Candidate> one = List.of(new Candidate(7L, 150f, 0f));
        c.tick(0f, 0f, one); // selection
        for (int i = 0; i < 100; i++) {
            c.tick(0f, 0f, one);
            assertEquals(7L, c.targetId(), "still travelling at tick " + (i + 1));
        }
        c.tick(0f, 0f, one); // travel counter exceeds cap
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }

    @Test
    void break_ticks_extend_the_stuck_budget() {
        // failsafe=2, breakTicks=4 -> budget = 2 + (4-1) = 5 dwell ticks.
        SweepAimController c = new SweepAimController(2, 100, new Random(42));
        List<Candidate> slow = List.of(new Candidate(7L, 1f, 0f, 0f, 4));
        c.tick(1f, 0f, slow); // selection, counter 0
        for (int i = 0; i < 5; i++) {
            c.tick(1f, 0f, slow);
            assertEquals(7L, c.targetId(), "should survive dwell tick " + (i + 1));
        }
        c.tick(1f, 0f, slow); // counter 6 > 5 -> excluded
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }

    @Test
    void cost_bias_makes_quick_block_win_over_closer_slow_block() {
        SweepAimController c = controller();
        List<Candidate> candidates = List.of(
            new Candidate(1L, 10f, 0f, 30f, 60),
            new Candidate(2L, 25f, 0f, 0f, 1)
        );
        c.tick(0f, 0f, candidates);
        assertEquals(2L, c.targetId());
    }

    @Test
    void no_candidates_returns_no_target() {
        SweepAimController c = controller();
        TargetDecision d = c.tick(12f, -3f, List.of());
        assertEquals(SweepAimController.NO_TARGET, d.targetId());
        assertFalse(d.retargeted());
        assertEquals(12f, d.yaw(), 1e-4);
        assertEquals(-3f, d.pitch(), 1e-4);
    }

    @Test
    void reset_clears_target_and_exclusions() {
        SweepAimController c = new SweepAimController(0, 100, new Random(42));
        List<Candidate> one = List.of(new Candidate(9L, 1f, 0f));
        c.tick(1f, 0f, one); // selected
        c.tick(1f, 0f, one); // excluded now (TTL 100)
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        c.reset();
        c.tick(1f, 0f, one);
        assertEquals(9L, c.targetId());
    }

    @Test
    void exclusion_clears_when_block_leaves_candidates() {
        SweepAimController c = new SweepAimController(0, 100, new Random(42));
        List<Candidate> one = List.of(new Candidate(9L, 1f, 0f));
        c.tick(1f, 0f, one); // selected
        c.tick(1f, 0f, one); // excluded (TTL 100)
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        c.tick(1f, 0f, List.of()); // block broken -> exclusion pruned
        c.tick(1f, 0f, one);       // regenerated -> selectable immediately
        assertEquals(9L, c.targetId());
    }

    @Test
    void step_is_bounded_and_exact_when_close() {
        assertEquals(25f, SweepAimController.stepAngle(0f, 90f, 25f), 1e-4);
        assertEquals(90f, SweepAimController.stepAngle(80f, 90f, 25f), 1e-4);
        assertEquals(-10f, SweepAimController.stepAngle(0f, -10f, 25f), 1e-4);
    }

    @Test
    void wrapDegrees_matches_convention() {
        assertEquals(-160f, SweepAimController.wrapDegrees(200f), 1e-4);
        assertEquals(160f, SweepAimController.wrapDegrees(-200f), 1e-4);
        assertEquals(-180f, SweepAimController.wrapDegrees(180f), 1e-4);
        assertNotEquals(0f, SweepAimController.angularDistance(170f, 0f, -170f, 0f));
        assertTrue(SweepAimController.angularDistance(170f, 0f, -170f, 0f) < 21f);
    }
}
```

- [ ] **Step 2: Run to verify it fails**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew test --tests "*SweepAimControllerTest"`
Expected: FAIL — compile error, `TargetDecision` does not exist / `tick` signature mismatch.

- [ ] **Step 3: Slim the controller**

In `src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java`:

**3a.** Delete the `Aim` record (the line `public record Aim(float yaw, float pitch) {}`) and add a `TargetDecision` record next to `Candidate`:

```java
    /** One tick's outcome: which block to aim at and where its aim point is.
     *  retargeted = a fresh glide must be scheduled this tick (new selection,
     *  or a rested target drifted back out of the dead zone). onTarget = the
     *  crosshair currently rests within the dead zone of the target. */
    public record TargetDecision(long targetId, float yaw, float pitch,
                                 boolean retargeted, boolean onTarget) {}
```

**3b.** Delete the interpolation-only constants and fields that no longer have a
home: `DEAD_ZONE_DEG` **stays** (used by `onTarget`); delete `TRAVEL_CAP_TICKS`?
**No** — keep it (travel cap). Delete these: `MIN_GLIDE_TICKS`,
`JITTER_FALLOFF_DEG`, `TICK_SPEED_HEADROOM`, the entire `Ease` enum, and the
glide fields `glideStartYaw`, `glideStartPitch`, `glideInitialDist`,
`glideDuration`, `glideElapsed`, `prevDYaw`, `curveSign`, `ease`. Add one field:

```java
    private boolean resting = false;
```

**3c.** Replace the whole `tick(...)` method (currently the block from
`public Aim tick(float curYaw, float curPitch, float maxStepDeg, ...)` through
its closing brace, roughly lines 124-199) with:

```java
    /**
     * One tick of selection + anti-stuck. Returns which block to aim at (the
     * caller drives the actual rotation via RotationController). Candidates are
     * the currently reachable filtered blocks; a candidate disappearing means it
     * broke and the sweep flows on to the best remaining one.
     */
    public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates) {
        tickExclusions();
        pruneStaleExclusions(candidates);

        Candidate target = find(candidates, targetId);
        boolean retargeted = false;

        // Anti-stuck: dwell (rest) budget scales with break time and counts only
        // while resting on the target; the travel cap abandons targets never
        // landed on. Unchanged from the interpolating predecessor.
        if (target != null) {
            boolean onTarget = angularDistance(curYaw, curPitch, target.yaw(), target.pitch()) <= DEAD_ZONE_DEG;
            if (onTarget ? ++dwellTicks > targetBudget(target) : ++travelTicks > TRAVEL_CAP_TICKS) {
                excluded.put(targetId, exclusionTtl);
                target = null;
            }
        }

        if (target == null) {
            target = selectBest(curYaw, curPitch, candidates);
            targetId = target == null ? NO_TARGET : target.id();
            dwellTicks = 0;
            travelTicks = 0;
            resting = false;
            retargeted = target != null;
        }

        if (target == null) {
            return new TargetDecision(NO_TARGET, curYaw, curPitch, false, false);
        }

        boolean onTarget = angularDistance(curYaw, curPitch, target.yaw(), target.pitch()) <= DEAD_ZONE_DEG;
        if (onTarget) {
            resting = true;
        } else if (resting) {
            // Rested target drifted back out of the dead zone -> fresh glide.
            resting = false;
            retargeted = true;
        }

        return new TargetDecision(target.id(), target.yaw(), target.pitch(), retargeted, onTarget);
    }
```

**3d.** Delete the now-unused private methods `startGlide(...)` and `bezier(...)`
(they moved to `RotationController`). Keep `targetBudget`, `tickExclusions`,
`pruneStaleExclusions`, `find`, `selectBest`, and the static
`wrapDegrees`/`angularDistance`/`stepAngle`. Delete the `resting` reset inside
`reset()`? Add it: in `reset()` add `resting = false;` alongside the existing
field resets.

- [ ] **Step 4: Run to verify the test passes**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew test --tests "*SweepAimControllerTest"`
Expected: PASS. (`SuperMiner.java` will NOT compile yet — that's Task 3. If the
gradle `test` task compiles main sources first and fails on `SuperMiner`, run the
targeted compile of tests is not possible; instead proceed to Task 3 and run
both controllers' tests at the end of Task 3. If so, note the expected failure is
only in `SuperMiner.java` referencing the old `sweep.tick(...)`/`Aim`.)

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java \
        src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java
git commit -m "$(cat <<'EOF'
refactor(superminer): slim SweepAimController to selection + anti-stuck

tick() now returns a TargetDecision (targetId, aim yaw/pitch, retargeted,
onTarget) instead of an interpolated Aim; all bezier/ease/jitter motion moved
to RotationController. Selection, exclusion TTLs and the dwell/travel anti-stuck
split are unchanged. Tests reworked to the decision API.

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014J4MHU5nB3tUwuSF1KdKqH
EOF
)"
```

> **Note for the implementer:** Steps 4 above may show a compile failure in
> `SuperMiner.java` only. That is expected and fixed in Task 3. Commit this task
> anyway (the two controller files are internally consistent); the tree compiles
> green at the end of Task 3.

---

## Task 3: Wire mining through the render-frame driver

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (fields ~566-573; `onActivate` ~689-694; `enterState` MINING ~758-761; pause block ~996-1004; mining rotation block ~1006-1037; `computeJitter` ~1151-1162; `onRender` ~2566)

**Interfaces:**
- Consumes: `RotationController`, `SweepAimController.TargetDecision` (Tasks 1-2).
- Produces: no external interface — internal wiring only.

- [ ] **Step 1: Add fields and constants**

In `SuperMiner.java`, in the `// Rotation` field group (around line 566-569), replace:

```java
    // Rotation
    private float serverYaw, serverPitch;
    private double patternAngle = 0;
    private float lastMiningYaw, lastMiningPitch;
```

with:

```java
    // Rotation
    private float serverYaw, serverPitch; // the applied rotation (frame-written)
    private double patternAngle = 0;
    private float lastMiningYaw, lastMiningPitch;

    // Render-frame rotation driver: the tick decides the target + schedules the
    // motion; onRender samples it by wall-clock time and applies it to the
    // player, so aiming is smooth at the frame rate, not quantized to 20 Hz.
    private RotationController rot;
    private boolean driveRotation = false;   // may the frame handler move the head?
    private float rotTargetYaw, rotTargetPitch;
    private float clampMaxPitch = 90f;       // per-target endpoint pitch clamp (dig-down exempt)
    private long lastJitterMs = Long.MIN_VALUE;
    private static final long MIN_GLIDE_MS = 150L;   // the old 3-tick floor
    private static final float WALK_TURN_MULTIPLIER = 1.5f; // face the path a bit faster than mining
```

- [ ] **Step 2: Construct and sync the controller on activate**

In `onActivate()`, where the sweep is created (line ~670) and the initial
rotation is set (lines ~689-694), add the controller. Replace:

```java
        sweep = new SweepAimController(SWEEP_FAILSAFE_TICKS, 100, new Random());
```

with:

```java
        sweep = new SweepAimController(SWEEP_FAILSAFE_TICKS, 100, new Random());
        rot = new RotationController(new Random());
        driveRotation = false;
        lastJitterMs = Long.MIN_VALUE;
```

and replace the block:

```java
        if (mc.player != null) {
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            lastMiningYaw = serverYaw;
            lastMiningPitch = serverPitch;
        }
```

with:

```java
        if (mc.player != null) {
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            lastMiningYaw = serverYaw;
            lastMiningPitch = serverPitch;
            rot.sync(serverYaw, serverPitch);
        }
```

- [ ] **Step 3: Reset `driveRotation` each tick — BEFORE the early-return guards**

In `onTick(TickEvent.Pre)`, make `driveRotation = false;` the **very first
statement**, ahead of the `mc.player == null` / `creativeMode` / `onlyPickaxe`
guards (which return early). If it sits after them, a tick that short-circuits
(pickaxe unequipped — `only-pickaxe` defaults true) leaves `driveRotation` true
and the render frame keeps pinning the camera to the last target:

```java
    private void onTick(TickEvent.Pre event) {
        // Each tick re-decides whether the frame handler may move the head; the
        // states that want rotation set it back to true below. This MUST precede
        // the early-return guards: a tick that short-circuits (no player, creative,
        // pickaxe unequipped) has to release the camera, otherwise the render
        // frame keeps pinning it to the last target from the previous mining tick.
        driveRotation = false;

        if (mc.player == null || mc.world == null) return;
        if (mc.player.getAbilities().creativeMode) return;
        if (onlyPickaxe.get() && !isHoldingPickaxe()) return;
        ...
```

- [ ] **Step 4: Sync on the freeze/handoff paths**

In `enterState(...)` MINING branch (lines ~758-761), after setting
`serverYaw/serverPitch` from the live camera, add `rot.sync(...)`:

```java
            case MINING -> {
                emptyCandidateTicks = 0;
                if (mc.player != null) {
                    serverYaw = mc.player.getYaw();
                    serverPitch = mc.player.getPitch();
                    if (rot != null) rot.sync(serverYaw, serverPitch);
                }
            }
```

In `tickMining()`'s pause-while-moving block (lines ~996-1004), replace:

```java
        if (pauseMiningWhileMoving.get() && isPlayerMoving()) {
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            return;
        }
```

with:

```java
        if (pauseMiningWhileMoving.get() && isPlayerMoving()) {
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            rot.sync(serverYaw, serverPitch);
            driveRotation = false;
            return;
        }
```

- [ ] **Step 5: Replace the tick's rotation apply with a decision + schedule**

In `tickMining()`, replace the whole `if (rotate.get()) { ... } else { ... }`
block (lines ~1009-1037, ending before `targetBlock = sweep.targetId() ...`) with:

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

            if (d.retargeted() && d.targetId() != SweepAimController.NO_TARGET) {
                float dist = SweepAimController.angularDistance(serverYaw, serverPitch, rotTargetYaw, rotTargetPitch);
                float speed = Math.max(0.001f, rotationSpeed.get().floatValue());
                long durationMs = Math.max(MIN_GLIDE_MS, (long) Math.ceil(dist / speed * 50.0));
                rot.glideTo(rotTargetYaw, rotTargetPitch, durationMs, nowMs());
            }
            driveRotation = true;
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

- [ ] **Step 6: Replace `computeJitter()` (tick-cadence) with `frameJitter()` (frame-cadence)**

In `SuperMiner.java`, replace the whole `computeJitter()` method (lines ~1151-1162) with:

```java
    /** Pattern jitter for the render frame: the pattern phase advances by real
     *  frame time (preserving the degrees-per-tick meaning) and the offset rides
     *  a bell over the glide — silent at takeoff, peaking mid-swing, gone at the
     *  landing, and attenuated near the block so it cannot graze the dead zone. */
    private float[] frameJitter(long now) {
        PatternType type = rotationPattern.get();
        if (type == PatternType.Direct) return new float[]{0f, 0f};

        float dtMs = lastJitterMs == Long.MIN_VALUE ? 50f
            : Math.min(100f, Math.max(0f, now - lastJitterMs));
        lastJitterMs = now;

        RotationPattern pattern = patternCache.computeIfAbsent(type, this::createPattern);
        patternAngle += patternSpeed.get() * (dtMs / 50.0);
        float halfWidth = (float) (patternWidth.get() / 2.0);
        float halfHeight = (float) (patternHeight.get() / 2.0);
        float[] offsets = pattern.calculate(patternAngle, halfWidth, halfHeight);
        offsets[1] = MathHelper.clamp(offsets[1], -halfHeight, halfHeight);

        RotationController.Progress p = rot.progress();
        float bell = (float) Math.sin(Math.PI * p.t())
            * Math.min(1f, Math.max(0f, p.remaining() - 2.5f) / 15f);
        return new float[]{offsets[0] * bell, offsets[1] * bell};
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }
```

- [ ] **Step 7: Apply the rotation on the render frame**

In `onRender(Render3DEvent event)` (line ~2566), add the rotation apply as the
very first statements, **before** the `if (!render.get()) return;` guard (that
guard is only for the debug boxes; rotation must run regardless):

```java
    @EventHandler
    private void onRender(Render3DEvent event) {
        applyRotationFrame();

        if (!render.get()) return;
```

Then add the method (place it next to `frameJitter`):

```java
    /** Sample the rotation driver by wall-clock time and apply it to the player.
     *  Runs every rendered frame so aiming is smooth regardless of the tick
     *  rate; the tick only decides the target and schedules the motion. */
    private void applyRotationFrame() {
        if (mc.player == null || rot == null || !driveRotation) return;

        long now = nowMs();
        RotationController.Aim a = rot.sample(now, rotTargetYaw, rotTargetPitch);
        float yaw = a.yaw();
        float pitch = a.pitch();

        if (rot.mode() != RotationController.Mode.FOLLOW) {
            // Mining glide/rest: ride the jitter bell and clamp to the endpoint
            // pitch bounds; record it as the last mining look for restore.
            float[] j = frameJitter(now);
            yaw += j[0];
            pitch = MathHelper.clamp(pitch + j[1], minPitch.get().floatValue(), clampMaxPitch);
            lastMiningYaw = yaw;
            lastMiningPitch = pitch;
        }

        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        serverYaw = yaw;
        serverPitch = pitch;
    }
```

- [ ] **Step 8: Build and run the full test suite**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew test`
Expected: PASS — all tests including `RotationControllerTest` and
`SweepAimControllerTest` green; `SuperMiner.java` compiles.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "$(cat <<'EOF'
feat(superminer): apply mining rotation on the render frame

The tick now only selects the target and schedules a glide; onRender samples
RotationController by wall-clock time and moves the head every frame, so the
20 Hz stepping (and the prevYaw==yaw stall that defeated MC's own camera
interpolation) is gone. Pattern jitter advances by frame time and rides the
glide bell. Freeze paths (pause-while-moving, rotate off, MINING entry) sync
the driver to the live camera.

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014J4MHU5nB3tUwuSF1KdKqH
EOF
)"
```

---

## Task 4: Predictive walk turns

**Files:**
- Modify: `src/main/java/ru/smole/addon/pathfinder/WalkMath.java`
- Create: `src/test/java/ru/smole/addon/pathfinder/WalkMathTest.java`
- Modify: `src/main/java/ru/smole/addon/pathfinder/PathExecutor.java` (`MovementInput` ~287-294; `tick` heading/gate ~169-253)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (`applyPathfindingMovement`/`turnToward` ~1843-1873; `moveToward` ~1639-1656)

**Interfaces:**
- Consumes: `RotationController.follow`, `rot`, `driveRotation`, `rotTargetYaw/Pitch`, `WALK_TURN_MULTIPLIER` (Task 3).
- Produces:
  - `WalkMath.lookaheadYaw(double px, double pz, double[] xs, double[] zs, int fromIndex, double minAheadBlocks) -> float`
  - `WalkMath.facingHeading(float bodyYaw, float headingYaw, float alignDeg) -> boolean`
  - `PathExecutor.MovementInput.predictedYaw` (new public float field)

- [ ] **Step 1: Write the failing WalkMath tests**

Create `src/test/java/ru/smole/addon/pathfinder/WalkMathTest.java`:

```java
package ru.smole.addon.pathfinder;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalkMathTest {

    @Test
    void lookahead_picks_the_first_node_far_enough_ahead() {
        // Path runs east (+x) then turns north (+z). Player at origin. With a
        // 2.5-block look-ahead the heading should aim past the near nodes at the
        // node ~3 east, i.e. yaw for +x direction = atan2(0, +) - 90 = -90.
        double[] xs = {1, 2, 3, 3, 3};
        double[] zs = {0, 0, 0, 1, 2};
        float yaw = WalkMath.lookaheadYaw(0, 0, xs, zs, 0, 2.5);
        assertEquals(-90f, yaw, 1e-3);
    }

    @Test
    void lookahead_uses_last_node_when_none_far_enough() {
        // All nodes within 2.5 blocks: aim at the last one (north, +z) -> yaw 0.
        double[] xs = {0, 0, 0};
        double[] zs = {0.5, 1.0, 1.5};
        float yaw = WalkMath.lookaheadYaw(0, 0, xs, zs, 0, 2.5);
        assertEquals(0f, yaw, 1e-3);
    }

    @Test
    void lookahead_respects_the_from_index() {
        // Already consumed the eastward leg: from index 3 the heading is north.
        double[] xs = {1, 2, 3, 3, 3};
        double[] zs = {0, 0, 0, 4, 5};
        float yaw = WalkMath.lookaheadYaw(3, 0, xs, zs, 3, 2.5);
        assertEquals(0f, yaw, 1e-3); // direction from (3,0) toward (3,4) is +z -> yaw 0
    }

    @Test
    void facing_heading_is_true_within_the_alignment_window() {
        assertTrue(WalkMath.facingHeading(0f, 20f, 30f));
        assertTrue(WalkMath.facingHeading(0f, -20f, 30f));
        assertFalse(WalkMath.facingHeading(0f, 50f, 30f));
    }

    @Test
    void facing_heading_wraps_across_180() {
        assertTrue(WalkMath.facingHeading(170f, -175f, 30f));   // 15 deg apart across the seam
        assertFalse(WalkMath.facingHeading(170f, -100f, 30f));
    }
}
```

- [ ] **Step 2: Run to verify failure**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew test --tests "*WalkMathTest"`
Expected: FAIL — methods `lookaheadYaw`/`facingHeading` do not exist.

- [ ] **Step 3: Add the pure helpers to WalkMath**

In `src/main/java/ru/smole/addon/pathfinder/WalkMath.java`, add before the closing brace:

```java
    /**
     * Heading (Minecraft yaw) toward a look-ahead point on the path: the first
     * node at index >= fromIndex whose horizontal distance from the player is at
     * least minAheadBlocks, or the last node if none is that far. Anticipating a
     * node ahead (rather than the immediate waypoint) lets the body face the
     * direction of travel through a corner instead of crabbing sideways into it.
     * Returns Float.NaN if there is nothing to aim at.
     */
    public static float lookaheadYaw(double px, double pz, double[] xs, double[] zs,
                                     int fromIndex, double minAheadBlocks) {
        int n = Math.min(xs.length, zs.length);
        if (n == 0 || fromIndex >= n) return Float.NaN;
        int start = Math.max(0, fromIndex);
        int pick = n - 1;
        double minSq = minAheadBlocks * minAheadBlocks;
        for (int i = start; i < n; i++) {
            double dx = xs[i] - px;
            double dz = zs[i] - pz;
            if (dx * dx + dz * dz >= minSq) {
                pick = i;
                break;
            }
        }
        double dx = xs[pick] - px;
        double dz = zs[pick] - pz;
        if (dx == 0 && dz == 0) return Float.NaN;
        return (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
    }

    /** Whether the body yaw is within alignDeg of the heading (wrap-aware). */
    public static boolean facingHeading(float bodyYaw, float headingYaw, float alignDeg) {
        float diff = ((headingYaw - bodyYaw) % 360f + 540f) % 360f - 180f;
        return Math.abs(diff) <= alignDeg;
    }
```

- [ ] **Step 4: Run to verify the WalkMath tests pass**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew test --tests "*WalkMathTest"`
Expected: PASS (5 tests).

- [ ] **Step 5: Commit the pure helpers**

```bash
git add src/main/java/ru/smole/addon/pathfinder/WalkMath.java \
        src/test/java/ru/smole/addon/pathfinder/WalkMathTest.java
git commit -m "$(cat <<'EOF'
feat(pathfinder): pure look-ahead heading + facing gate for walk turns

WalkMath.lookaheadYaw aims at a node ~N blocks ahead so the body can face a
corner before entering it; facingHeading gates forward motion on alignment.
Unit-tested; wired into PathExecutor/SuperMiner next.

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014J4MHU5nB3tUwuSF1KdKqH
EOF
)"
```

- [ ] **Step 6: Compute the look-ahead heading and gate forward in PathExecutor**

In `src/main/java/ru/smole/addon/pathfinder/PathExecutor.java`:

**6a.** Add the field to `MovementInput` (in the class around line 287-294):

```java
    public static class MovementInput {
        public boolean forward = false;
        public float strafe = 0; // -1 = left, 1 = right
        public boolean jump = false;
        public boolean sprint = false;
        public float targetYaw = 0;
        public float targetPitch = 0;
        public float predictedYaw = 0; // look-ahead heading for pre-rotation
    }
```

**6b.** Add a constant near the other `private static final` fields (around line 30):

```java
    private static final double LOOKAHEAD_BLOCKS = 2.5;
    private static final float WALK_ALIGN_DEG = 30f;
```

**6c.** In `tick(...)`, just before `input.targetYaw = targetYaw;` (line ~250),
compute the predicted heading and apply the face-before-move gate. Replace the
tail of the method from the `// Walk rotation:` comment through
`return input;` with:

```java
        // Look-ahead heading: aim at a node a few blocks along the path so the
        // body faces the direction of travel through corners instead of crabbing.
        int n = path.size();
        double[] xs = new double[n];
        double[] zs = new double[n];
        for (int i = 0; i < n; i++) {
            BlockPos p = path.get(i);
            xs[i] = p.getX() + 0.5;
            zs[i] = p.getZ() + 0.5;
        }
        float predictedYaw = WalkMath.lookaheadYaw(
                playerPos.x, playerPos.z, xs, zs, currentIndex, LOOKAHEAD_BLOCKS);
        if (Float.isNaN(predictedYaw)) predictedYaw = targetYaw;

        // Face-before-move: until the body is roughly aligned with the heading,
        // turn in place rather than strafing sideways toward the waypoint.
        if (!WalkMath.facingHeading(playerYaw, predictedYaw, WALK_ALIGN_DEG)) {
            input.forward = false;
            input.strafe = 0f;
            input.sprint = false;
        }

        input.targetYaw = targetYaw;
        input.predictedYaw = predictedYaw;
        input.targetPitch = WalkMath.computeWalkPitch(mc.player.getEyeY(), target.getY() + 1.0, horizontalDist);

        return input;
    }
```

> Note: `playerPos` is the `Vec3d` already computed at the top of `tick`; `n`,
> `xs`, `zs` reuse the existing `path` list. `currentIndex` is the executor's
> waypoint cursor.

- [ ] **Step 7: Route the walk turn through the frame-driver in SuperMiner**

In `src/main/java/ru/smole/addon/feature/SuperMiner.java`:

**7a.** Replace `turnToward(...)` (lines ~1866-1873) with a driver-based version:

```java
    /** Bounded-speed body turn used while WALKING/RETURNING (independent of the
     *  `rotate` setting): the tick sets the follow target + rate, the frame
     *  handler applies it smoothly. */
    private void turnTowardWalk(float targetYaw, float targetPitch) {
        rot.follow(rotationSpeed.get().floatValue() * 20f * WALK_TURN_MULTIPLIER);
        rotTargetYaw = targetYaw;
        rotTargetPitch = targetPitch;
        driveRotation = true;
    }
```

**7b.** In `applyPathfindingMovement(...)` (line ~1857-1859), replace:

```java
        if (pathExecutor.isActive()) {
            turnToward(input.targetYaw, input.targetPitch);
        }
```

with:

```java
        if (pathExecutor.isActive()) {
            turnTowardWalk(input.predictedYaw, input.targetPitch);
        }
```

**7c.** In `moveToward(BlockPos target)` (lines ~1639-1656), replace the yaw
computation + direct-set + turn gate:

```java
        // Calculate and apply yaw
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        float currentYaw = mc.player.getYaw();
        float yawDiff = wrapDegrees(targetYaw - currentYaw);
        float turnSpeed = 15.0f;

        if (Math.abs(yawDiff) > turnSpeed) {
            mc.player.setYaw(currentYaw + Math.signum(yawDiff) * turnSpeed);
        } else {
            mc.player.setYaw(targetYaw);
        }

        // Not facing target yet - just turn
        if (Math.abs(yawDiff) > 60) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            return;
        }
```

with:

```java
        // Pre-rotate toward the target heading via the frame driver, and hold
        // forward until the body is roughly aligned so we never crab sideways.
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        float walkPitch = WalkMath.computeWalkPitch(mc.player.getEyeY(), target.getY() + 1.0, horizontalDist);
        turnTowardWalk(targetYaw, walkPitch);

        if (!WalkMath.facingHeading(mc.player.getYaw(), targetYaw, 30f)) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
            return;
        }
```

Add the import if not already present: `import ru.smole.addon.pathfinder.WalkMath;`
(check the existing import block; `PathExecutor`/`AStarPathfinder` from the same
package are already imported, so add `WalkMath` alongside them).

- [ ] **Step 8: Build and run the full suite**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew test`
Expected: PASS — all controller and WalkMath tests green; everything compiles.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/ru/smole/addon/pathfinder/PathExecutor.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "$(cat <<'EOF'
feat(superminer): predictive walk turns via the frame-driver

Walking now faces a look-ahead heading (node ~2.5 blocks along the path) before
committing forward motion, and turns through RotationController.follow on the
render frame. Forward/strafe are gated on facing the heading, so the player
turns first instead of crabbing sideways then rotating.

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014J4MHU5nB3tUwuSF1KdKqH
EOF
)"
```

---

## Task 5: Full build and in-client verification

**Files:** none (verification only).

- [ ] **Step 1: Full build**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew build`
Expected: `BUILD SUCCESSFUL`; a remapped jar in `build/libs/`.

- [ ] **Step 2: Launch the dev client**

Run: `JAVA_HOME="$(/usr/libexec/java_home -v 21)" ./gradlew runClient`
Then, in-game, enable SuperMiner over a wall/field and observe:

- **Mining smoothness:** at `rotation-speed = 5` the crosshair sweep is fluid
  (no 20 Hz stepping). Raise FPS and confirm it gets smoother (frame-rate
  bound), unlike before.
- **Landing/mining:** blocks break — the crosshair rests exactly on the target
  and vanilla break progress accrues (no perpetual gliding without breaking).
- **Pattern jitter:** with a non-`Direct` pattern the head still traces the
  pattern, silent at takeoff/landing.
- **Walking:** send the miner to a far mass so it pathfinds around a corner. It
  should turn to face the path direction *before* moving forward, not walk
  sideways and rotate afterward.
- **Deactivate:** with `restore-rotation` on, the head returns to the last
  mining look.

- [ ] **Step 3: Record the result**

Note any anomalies. If mining never breaks (crosshair not resting on target),
suspect the endpoint pitch clamp or the dead-zone REST in
`RotationController.sample`; if walking still crabs, suspect `LOOKAHEAD_BLOCKS`
or `WALK_ALIGN_DEG` tuning in `PathExecutor`. These are the two runtime-tunable
knobs; adjust and re-run `runClient`.

- [ ] **Step 4: Final commit (only if tuning changed anything)**

```bash
git add -A
git commit -m "$(cat <<'EOF'
chore(superminer): tune render-frame rotation after in-client verification

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014J4MHU5nB3tUwuSF1KdKqH
EOF
)"
```

---

## Self-Review

**Spec coverage:**
- Render-frame driver / wall-clock sampling → Task 1 (`RotationController`) + Task 3 (frame apply). ✓
- `glideTo`/`follow`/`sample`/`sync`, ease set, curve, yaw-continuity, exact landing, idempotence guard → Task 1. ✓
- Slim `SweepAimController` → `TargetDecision`, keep selection/anti-stuck, drop interpolation → Task 2. ✓
- Jitter advanced by frame time, riding the glide bell → Task 3 Step 6 (`frameJitter`). ✓
- `serverYaw/serverPitch` frame-written; readers (`getVectorForRotation`) unaffected (same fields) → Task 3. ✓ (Spec's "conceptual rename" honoured by keeping the field names to minimise churn — documented in Task 3 Step 1.)
- Endpoint pitch clamp incl. dig-down exemption → Task 3 Step 5. ✓
- Freeze/handoff (pause-while-moving, rotate off, MINING entry, activate) call `sync` → Task 3 Steps 2/4. ✓
- Walking look-ahead heading + face-before-move gate + follow drive → Task 4. ✓
- Tests: `RotationControllerTest`, reworked `SweepAimControllerTest`, `WalkMathTest` → Tasks 1/2/4. ✓
- `rotation-speed` semantics preserved (→ `durationMs`), no new settings → Task 3 Step 5. ✓
- Unchanged surfaces (scan, candidates, state machine, attack keys, render boxes) → untouched. ✓

**Placeholder scan:** No TBD/TODO; every code step shows complete code. The two
runtime knobs (`LOOKAHEAD_BLOCKS`, `WALK_ALIGN_DEG`) have concrete default values
and a documented tuning path (Task 5 Step 3). ✓

**Type consistency:** `TargetDecision(long, float, float, boolean, boolean)`,
`RotationController.Aim`, `RotationController.Progress`, `Mode`, and the method
signatures `glideTo(float,float,long,long)` / `follow(float)` /
`sample(long,float,float)` are used identically across Tasks 1-4. `predictedYaw`
is defined in Task 4 Step 6a and consumed in Step 7b. The shared statics
`wrapDegrees`/`angularDistance`/`stepAngle` remain on `SweepAimController` and are
called from `RotationController`. ✓

**Deviation from spec noted:** the spec sketched `followTo(toYaw,toPitch,degPerSec)`;
the plan uses `follow(degPerSec)` with the heading supplied per-frame via
`sample(...)` — cleaner (single source of the live target) and functionally
identical. Recorded here so a reviewer isn't surprised.
