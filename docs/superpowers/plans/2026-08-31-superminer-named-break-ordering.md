# SuperMiner Named-Break Ordering Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make SuperMiner's named break fire once per tick, judged in the aim frame, sent after the rotation packet it should be judged against — so a one-shot mine holds 20 BPS instead of standing down on two thirds of its mining ticks.

**Architecture:** Four independent changes to the Sweep break path. The two aim gates move from the player's camera to `ServerAim`'s published angle. The vanilla crosshair breaker and the named breaker are arbitrated before either fires, so exactly one runs per tick. The named break stops sending inside `TickEvent.Pre` and instead queues a single `(pos, face)` that drains on `SendMovementPacketsEvent.Post`, after `sendPosition` has put the rotation on the wire. The body holds still across a retarget stroke.

**Tech Stack:** Java 21, Fabric, Minecraft 26.2 (official mappings, no refmap), Meteor Client `1.21.11-SNAPSHOT`, JUnit 5 (`org.junit.jupiter:junit-jupiter:5.10.2`), Gradle.

**Spec:** `docs/superpowers/specs/2026-08-31-superminer-named-break-ordering-design.md`

## Global Constraints

- **Never two breaks in one movement tick.** Grim's `MultiBreak` keys on exactly that. One breaker per tick, always.
- **Blocks the tool does not one-shot stay on the crosshair.** The named path only ever takes `targetOneShot` blocks.
- **Nothing stops the body by zeroing velocity.** `ServerboundPlayerInputPacket` ships keys separately from position; a stop must be a released key so both packets agree.
- **No copied vanilla method bodies.** `LocalPlayer.sendPosition` stays `@Redirect`-ed. No new mixin is added by this plan.
- **Scope is `mineMode == Sweep && packetBreak`.** `Client` rotation mode, `Hold` mine mode and `packet-break` off must behave byte-identically to today.
- **Mixin `@Shadow`/`@At` targets use official 26.2 names.** This project builds without a refmap; a wrong name compiles fine and fails on world join.
- **Pure policy classes carry no Minecraft types** so they stay unit-testable, matching every existing `*Policy` in `feature/superminer/`.

---

## File Structure

**Created:**
- `src/main/java/ru/smole/addon/feature/superminer/AimFrame.java` — turns an angle pair into a view vector. Pure.
- `src/main/java/ru/smole/addon/feature/superminer/BreakerArbiterPolicy.java` — which breaker owns this tick. Pure.
- `src/main/java/ru/smole/addon/feature/superminer/BodyFreezePolicy.java` — whether the body is held this tick. Pure.
- `src/main/java/ru/smole/addon/feature/superminer/runtime/BodyFreeze.java` — applies the hold to keys and body angle.
- Three matching test files under `src/test/java/ru/smole/addon/feature/superminer/`.

**Modified:**
- `runtime/PositionBreaker.java` — aim frame, queue/drain split, `offer` returns `boolean`.
- `PositionBreakPolicy.java` — three facts removed.
- `runtime/MinerStateMachine.java:1064-1105` — arbitration in `driveBreakGate`.
- `runtime/MinerSettings.java` — `multi-break` removed.
- `runtime/HeadDriver.java` — `strokeActive(now)` accessor.
- `runtime/MinerDiagnostics.java` — counters removed and added.
- `feature/SuperMiner.java` — `SendMovementPacketsEvent.Post` handler, `BodyFreeze` wiring.
- `PositionBreakPolicyTest.java` — updated for the removed facts.

**Do not touch:** `src/test/java/ru/smole/addon/protocol/grim/GrimBreakingChecks.java`. Its `multiBreak(dig)` models *Grim's* check and is unrelated to the `multi-break` setting being removed.

---

### Task 1: The aim frame

`PositionBreaker` has three reads of "where is the head". `onScreen()` at `:191` uses `ServerAim` and is right. `offAxisDeg()` at `:206` and `headTravel()` at `:213` use `mc.player.getViewVector(1.0f)`, which in Silent mode is the human's camera — so the 28° cone gate and the 2°/tick settle gate refuse on the wrong head.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/AimFrame.java`
- Create: `src/test/java/ru/smole/addon/feature/superminer/AimFrameTest.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/PositionBreaker.java:200-221`

**Interfaces:**
- Consumes: `ServerAim.yaw(float)`, `ServerAim.pitch(float)` — both already exist and return the fallback argument when inactive.
- Produces: `AimFrame.View` (record of `double x, y, z`) and `AimFrame.viewVector(float yawDeg, float pitchDeg) -> View`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/AimFrameTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The view vector for an angle pair, so the break gates can measure the aim the SERVER was
 * given rather than the camera the human left behind.
 *
 * <p>Mirrors {@code Entity.calculateViewVector}: Minecraft's yaw grows clockwise from due
 * +Z, and its pitch grows DOWNWARD, which is why both x and y carry a minus sign.
 */
class AimFrameTest {

    private static final double EPS = 1e-9;

    @Test
    void zero_zero_looks_down_positive_z() {
        AimFrame.View v = AimFrame.viewVector(0f, 0f);
        assertEquals(0.0, v.x(), EPS);
        assertEquals(0.0, v.y(), EPS);
        assertEquals(1.0, v.z(), EPS);
    }

    @Test
    void minus_ninety_yaw_looks_down_positive_x() {
        AimFrame.View v = AimFrame.viewVector(-90f, 0f);
        assertEquals(1.0, v.x(), EPS);
        assertEquals(0.0, v.y(), EPS);
        assertEquals(0.0, v.z(), EPS);
    }

    @Test
    void negative_pitch_looks_up() {
        AimFrame.View v = AimFrame.viewVector(0f, -90f);
        assertEquals(0.0, v.x(), EPS);
        assertEquals(1.0, v.y(), EPS);
        assertEquals(0.0, v.z(), EPS);
    }

    @Test
    void positive_pitch_looks_down() {
        AimFrame.View v = AimFrame.viewVector(0f, 90f);
        assertEquals(0.0, v.x(), EPS);
        assertEquals(-1.0, v.y(), EPS);
        assertEquals(0.0, v.z(), EPS);
    }

    @Test
    void the_vector_is_always_unit_length() {
        float[][] pairs = {{0f, 0f}, {37f, -12f}, {-145f, 63f}, {179.9f, 89.9f}, {720f, -45f}};
        for (float[] p : pairs) {
            AimFrame.View v = AimFrame.viewVector(p[0], p[1]);
            double len = Math.sqrt(v.x() * v.x() + v.y() * v.y() + v.z() * v.z());
            assertEquals(1.0, len, 1e-9, "yaw " + p[0] + " pitch " + p[1]);
        }
    }

    @Test
    void yaw_wraps_a_full_turn() {
        AimFrame.View a = AimFrame.viewVector(30f, 10f);
        AimFrame.View b = AimFrame.viewVector(30f + 360f, 10f);
        assertEquals(a.x(), b.x(), 1e-6);
        assertEquals(a.y(), b.y(), 1e-6);
        assertEquals(a.z(), b.z(), 1e-6);
    }

    @Test
    void it_feeds_the_cone_gate_the_same_answer_a_hand_computed_bearing_gives() {
        // Looking due +Z, level. A block straight ahead is 0 degrees off; one square to the
        // right is 90. This is the composition the break gate actually performs.
        AimFrame.View v = AimFrame.viewVector(0f, 0f);
        assertEquals(0.0,
            BreakAimConePolicy.offAxisDeg(v.x(), v.y(), v.z(), 0, 0, 5), 1e-6);
        assertEquals(90.0,
            BreakAimConePolicy.offAxisDeg(v.x(), v.y(), v.z(), 5, 0, 0), 1e-6);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests 'ru.smole.addon.feature.superminer.AimFrameTest'`
Expected: FAIL — compilation error, `cannot find symbol: class AimFrame`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/AimFrame.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * The unit view vector for an angle pair.
 *
 * <p>Exists so a caller can ask "where is the head pointing" about an angle it names, rather
 * than about {@code mc.player}. In Silent mode the player is never rotated, so
 * {@code Entity.getViewVector} answers for the human's camera and every gate built on it
 * measures the wrong head. Callers pass {@link ru.smole.addon.feature.superminer.runtime.ServerAim}'s
 * published angle instead, which is the angle the server was actually given.
 *
 * <p>The formula is {@code Entity.calculateViewVector}'s: Minecraft's yaw grows clockwise
 * from due +Z and its pitch grows downward, hence the sign on x and y.
 *
 * <p>Pure; no Minecraft types, so it is unit-tested.
 */
public final class AimFrame {

    private AimFrame() {}

    public record View(double x, double y, double z) {}

    public static View viewVector(float yawDeg, float pitchDeg) {
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double cosPitch = Math.cos(pitch);
        return new View(
            -Math.sin(yaw) * cosPitch,
            -Math.sin(pitch),
            Math.cos(yaw) * cosPitch);
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests 'ru.smole.addon.feature.superminer.AimFrameTest'`
Expected: PASS, 7 tests.

- [ ] **Step 5: Wire it into the two wrong reads**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/PositionBreaker.java`, add the import beside the other policy imports:

```java
import ru.smole.addon.feature.superminer.AimFrame;
```

Replace `offAxisDeg` and `headTravel` (currently at `:200-221`) with:

```java
    /**
     * Where the head points as the SERVER has been told, not as the camera sits.
     *
     * <p>{@code mc.player.getViewVector} is the camera, and in Silent nothing writes the
     * player — so it answers for the human. Both gates below decide whether a named break
     * is plausible, which is a question about the published aim and nothing else.
     */
    private AimFrame.View aimView() {
        return AimFrame.viewVector(
            ServerAim.yaw(mc.player.getYRot()), ServerAim.pitch(mc.player.getXRot()));
    }

    private double offAxisDeg(BlockPos pos) {
        if (pos == null || mc.player == null) return 180.0;
        Vec3 aim = scanner.visibleAimPoint(pos);
        if (aim == null) return 180.0;
        Vec3 eye = mc.player.getEyePosition();
        AimFrame.View view = aimView();
        return BreakAimConePolicy.offAxisDeg(view.x(), view.y(), view.z(),
            aim.x - eye.x, aim.y - eye.y, aim.z - eye.z);
    }

    private double headTravel() {
        if (mc.player == null) return 0;
        AimFrame.View view = aimView();
        double moved = prevViewValid
            ? BreakAimConePolicy.offAxisDeg(prevViewX, prevViewY, prevViewZ,
                                            view.x(), view.y(), view.z())
            : 0;
        prevViewX = view.x(); prevViewY = view.y(); prevViewZ = view.z();
        prevViewValid = true;
        return moved;
    }
```

- [ ] **Step 6: Verify the whole suite still passes and the mod compiles**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. If `Vec3` now reports as unused it is not — `offAxisDeg` still uses it for `eye` and `aim`.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/AimFrame.java \
        src/test/java/ru/smole/addon/feature/superminer/AimFrameTest.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/PositionBreaker.java
git commit -m "fix(superminer): the named break's aim gates were measuring the human's camera"
```

---

### Task 2: One breaker per tick

`driveBreakGate` computes `keyDown` at `MinerStateMachine.java:1085` and calls `positionBreaker.offer(...)` at `:1103`. The two are independent, so both breakers can fire — and the named one is the one that stands down, on 1091 of 1604 mining ticks. Removing the second breaker removes the refusal without ever putting two breaks in a tick.

The dependency runs one way only. `offer()`'s last parameter is `vanillaTarget`, derived from `keyDown`, which is why the named path cannot currently run first. Removing the three vanilla-aware facts removes the parameter, and with it the cycle.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/BreakerArbiterPolicy.java`
- Create: `src/test/java/ru/smole/addon/feature/superminer/BreakerArbiterPolicyTest.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/PositionBreakPolicy.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/PositionBreaker.java:76-137`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java:1064-1105`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java:50,192-199`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java:102-103,601-605,718-719`
- Modify: `src/test/java/ru/smole/addon/feature/superminer/PositionBreakPolicyTest.java`

**Interfaces:**
- Consumes: `PositionBreakPolicy.Facts`, `PositionBreakPolicy.breakAt(Facts) -> long`, `PositionBreakPolicy.NO_POS`.
- Produces:
  - `BreakerArbiterPolicy.Breaker` enum `{ NAMED, VANILLA, NEITHER }`
  - `BreakerArbiterPolicy.arbitrate(boolean namedQueued, boolean vanillaWouldBreak) -> Breaker`
  - `BreakerArbiterPolicy.vanillaKeyDown(boolean namedQueued, boolean vanillaWouldBreak) -> boolean`
  - `PositionBreaker.offer(BlockPos target, boolean targetWanted, boolean breakPaused, boolean attackLatched) -> boolean` (was `void`, was five parameters)
  - `PositionBreakPolicy.Facts` with nine components, in this order: `targetId, targetWanted, targetInReach, targetOneShot, breakPaused, attackLatched, grindInFlight, grindCooling, withinAimCone`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/BreakerArbiterPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which breaker owns this tick.
 *
 * <p>Two breakers ran side by side: vanilla's, driven by the attack key against whatever the
 * crosshair rests on, and the named one, driven by position. The named one stood down
 * whenever vanilla was going to take a block — 1091 refusals in 1604 mining ticks — because
 * two breaks in one movement tick is what Grim's MultiBreak keys on.
 *
 * <p>The fix is not to allow the second break. It is to stop running the second breaker: the
 * named path gets first refusal, and anything it declines still falls through to the
 * crosshair, so the arbitration itself costs no ticks.
 */
class BreakerArbiterPolicyTest {

    @Test
    void the_named_break_gets_the_tick_when_it_queued() {
        assertEquals(BreakerArbiterPolicy.Breaker.NAMED,
            BreakerArbiterPolicy.arbitrate(true, true));
    }

    @Test
    void vanilla_takes_what_the_named_path_declined() {
        assertEquals(BreakerArbiterPolicy.Breaker.VANILLA,
            BreakerArbiterPolicy.arbitrate(false, true));
    }

    @Test
    void neither_runs_when_neither_is_eligible() {
        assertEquals(BreakerArbiterPolicy.Breaker.NEITHER,
            BreakerArbiterPolicy.arbitrate(false, false));
    }

    @Test
    void a_queued_named_break_wins_even_where_vanilla_would_not_have_run() {
        // The named path does not need vanilla's permission; it needs vanilla's silence.
        assertEquals(BreakerArbiterPolicy.Breaker.NAMED,
            BreakerArbiterPolicy.arbitrate(true, false));
    }

    @Test
    void the_vanilla_key_is_down_only_when_vanilla_owns_the_tick() {
        assertTrue(BreakerArbiterPolicy.vanillaKeyDown(false, true));
        assertFalse(BreakerArbiterPolicy.vanillaKeyDown(true, true));
        assertFalse(BreakerArbiterPolicy.vanillaKeyDown(true, false));
        assertFalse(BreakerArbiterPolicy.vanillaKeyDown(false, false));
    }

    @Test
    void the_two_breakers_are_never_both_live() {
        for (boolean named : new boolean[] {false, true}) {
            for (boolean vanilla : new boolean[] {false, true}) {
                BreakerArbiterPolicy.Breaker who =
                    BreakerArbiterPolicy.arbitrate(named, vanilla);
                boolean vanillaLive = BreakerArbiterPolicy.vanillaKeyDown(named, vanilla);
                boolean namedLive = who == BreakerArbiterPolicy.Breaker.NAMED;
                assertFalse(vanillaLive && namedLive,
                    "both breakers live for named=" + named + " vanilla=" + vanilla);
            }
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests 'ru.smole.addon.feature.superminer.BreakerArbiterPolicyTest'`
Expected: FAIL — compilation error, `cannot find symbol: class BreakerArbiterPolicy`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/BreakerArbiterPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Which of the two breakers owns this tick.
 *
 * <p>Vanilla breaks {@code mc.hitResult} while the attack key is down; the named path breaks
 * a position the sweep chose. Both used to run, and {@code PositionBreakPolicy} carried three
 * facts — {@code vanillaBreaksThisTick}, {@code sameAsVanillaTarget}, {@code multiBreak} —
 * whose whole job was standing the named path down so the pair never landed two blocks in one
 * movement tick. That stand-down was the largest single refusal in the census.
 *
 * <p>One breaker per tick removes the refusal without allowing the second break. The named
 * path is asked first because it is the one with the aperture worth protecting; whatever it
 * declines still reaches the crosshair, so no tick is spent on the arbitration.
 *
 * <p>Pure; no Minecraft types.
 */
public final class BreakerArbiterPolicy {

    private BreakerArbiterPolicy() {}

    public enum Breaker { NAMED, VANILLA, NEITHER }

    public static Breaker arbitrate(boolean namedQueued, boolean vanillaWouldBreak) {
        if (namedQueued) return Breaker.NAMED;
        return vanillaWouldBreak ? Breaker.VANILLA : Breaker.NEITHER;
    }

    /** Whether the attack key may be held this tick. */
    public static boolean vanillaKeyDown(boolean namedQueued, boolean vanillaWouldBreak) {
        return arbitrate(namedQueued, vanillaWouldBreak) == Breaker.VANILLA;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests 'ru.smole.addon.feature.superminer.BreakerArbiterPolicyTest'`
Expected: PASS, 6 tests.

- [ ] **Step 5: Commit the policy before the surgery**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/BreakerArbiterPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/BreakerArbiterPolicyTest.java
git commit -m "feat(superminer): add the breaker arbiter — one breaker owns a tick"
```

- [ ] **Step 6: Strip the three vanilla-aware facts from `PositionBreakPolicy`**

Replace the whole body of `src/main/java/ru/smole/addon/feature/superminer/PositionBreakPolicy.java` with:

```java
package ru.smole.addon.feature.superminer;

public final class PositionBreakPolicy {

    private PositionBreakPolicy() {}

    public static final long NO_POS = Long.MIN_VALUE;

    /**
     * Whether the committed target may be broken by NAMING it this tick.
     *
     * <p>Three facts used to live here and no longer do — {@code vanillaBreaksThisTick},
     * {@code sameAsVanillaTarget} and {@code multiBreak}. All three asked "is vanilla also
     * going to break something", which stopped being a question once
     * {@link BreakerArbiterPolicy} started running exactly one breaker per tick. Their
     * removal is also what lets this decision be taken BEFORE the vanilla key is set, which
     * is what the arbiter needs.
     */
    public record Facts(long targetId,
                        boolean targetWanted,
                        boolean targetInReach,
                        boolean targetOneShot,
                        boolean breakPaused,
                        boolean attackLatched,
                        boolean grindInFlight,
                        boolean grindCooling,
                        boolean withinAimCone) {

        public Facts withTargetId(long v) {
            return new Facts(v, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withTargetWanted(boolean v) {
            return new Facts(targetId, v, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withTargetInReach(boolean v) {
            return new Facts(targetId, targetWanted, v, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withTargetOneShot(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, v, breakPaused,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withBreakPaused(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, v,
                attackLatched, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withAttackLatched(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                v, grindInFlight, grindCooling, withinAimCone);
        }

        public Facts withGrindInFlight(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, v, grindCooling, withinAimCone);
        }

        public Facts withGrindCooling(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, v, withinAimCone);
        }

        public Facts withWithinAimCone(boolean v) {
            return new Facts(targetId, targetWanted, targetInReach, targetOneShot, breakPaused,
                attackLatched, grindInFlight, grindCooling, v);
        }
    }

    public static long breakAt(Facts f) {
        if (f.targetId() == NO_POS) return NO_POS;
        if (f.breakPaused()) return NO_POS;
        if (f.attackLatched()) return NO_POS;
        if (!f.targetWanted()) return NO_POS;
        if (!f.targetInReach()) return NO_POS;
        if (!f.targetOneShot()) return NO_POS;
        if (!f.withinAimCone()) return NO_POS;
        if (f.grindInFlight()) return NO_POS;
        if (f.grindCooling()) return NO_POS;
        return f.targetId();
    }
}
```

- [ ] **Step 7: Update `PositionBreakPolicyTest` for the nine-field record**

In `src/test/java/ru/smole/addon/feature/superminer/PositionBreakPolicyTest.java`:

Replace the `clear()` helper with the nine-argument form:

```java
    /** Everything permitting: a wanted, reachable, one-shot target and a quiet vanilla. */
    private static PositionBreakPolicy.Facts clear() {
        return new PositionBreakPolicy.Facts(
            TARGET, true, true, true, false, false, false, false, true);
    }
```

Delete these six tests outright — each exists only to exercise a removed fact. Delete by **name**, not by line number; the line numbers shift as you go:

- `the_aim_cone_is_not_answerable_by_multi_break` — the surviving `a_target_outside_the_aim_cone_is_not_named` already covers the cone refusal.
- `the_tick_vanilla_will_break_on_is_left_alone`
- `multi_break_lets_the_named_break_share_a_tick_with_vanilla`
- `without_the_setting_it_still_stands_down`
- `the_block_vanilla_is_taking_is_refused_however_the_setting_stands`
- `multi_break_overrides_nothing_else`

Delete the `// --- sharing a tick with vanilla ---` section comment that heads the last four, and the `<li><b>A tick vanilla will break on anyway.</b> ...</li>` bullet from the class javadoc.

One test is edited rather than deleted. `a_refusal_anywhere_is_enough` uses a removed fact in its second assertion; keep the test and swap that fact for a live one:

```java
    @Test
    void a_refusal_anywhere_is_enough() {
        // No input rescues another. Order between them is unobservable by construction:
        // every one of them alone yields NO_POS, so the policy cannot be made to depend on
        // which was checked first.
        assertEquals(PositionBreakPolicy.NO_POS, PositionBreakPolicy.breakAt(
            clear().withBreakPaused(true).withTargetOneShot(false).withGrindInFlight(true)));
        assertEquals(PositionBreakPolicy.NO_POS, PositionBreakPolicy.breakAt(
            clear().withTargetWanted(false).withGrindCooling(true)));
    }
```

Add one test recording why the facts left, so the removal is not silently re-introduced:

```java
    @Test
    void nothing_here_asks_what_vanilla_is_doing() {
        // The three facts that did - vanillaBreaksThisTick, sameAsVanillaTarget, multiBreak -
        // are BreakerArbiterPolicy's business now, and their absence is what lets this
        // decision be taken before the vanilla attack key is set.
        assertEquals(9, PositionBreakPolicy.Facts.class.getRecordComponents().length);
    }
```

- [ ] **Step 8: Make `offer` decide-and-report instead of decide-and-send**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/PositionBreaker.java`, replace the `offer` method (currently `:76-137`) with:

```java
    /**
     * Whether the named break takes this tick.
     *
     * <p>Returns rather than sends, and takes no vanilla facts, because the caller needs this
     * answer BEFORE it sets the vanilla attack key — see {@code BreakerArbiterPolicy}.
     */
    public boolean offer(BlockPos target, boolean targetWanted, boolean breakPaused,
                         boolean attackLatched) {
        if (!cfg.packetBreak.get()) return false;
        if (mc.player == null || mc.level == null || mc.gameMode == null) return false;

        int destroyDelay = ((IMultiPlayerGameModeAccessor) mc.gameMode).getDestroyDelay();
        if (FastBreakCooldownPolicy.grindFinished(prevDestroyDelay, destroyDelay)) {
            lastGrindFinishMs = MinerClock.nowMs();
        }
        prevDestroyDelay = destroyDelay;
        boolean grindCooling =
            FastBreakCooldownPolicy.cooling(MinerClock.nowMs(), lastGrindFinishMs,
                FAST_BREAK_STANDOFF_MS);

        boolean wanted = targetWanted
            && (target == null || !exclusions.stuckExcluded(target.asLong()));
        boolean inReach = target != null && scanner.visibleAimPoint(target) != null;
        boolean oneShot = oneShot(target);
        boolean grinding = mc.gameMode.isDestroying();
        boolean rateSpent = !rate.allowed(BreakRateLimiter.tickOf(MinerClock.nowMs()));

        PositionBreakPolicy.Facts facts = new PositionBreakPolicy.Facts(
            target == null ? PositionBreakPolicy.NO_POS : target.asLong(),
            wanted, inReach, oneShot, breakPaused, attackLatched, grinding, grindCooling,
            true);

        if (cfg.diagnostics.get() && target == null) diag.pbNoTarget++;

        if (cfg.diagnostics.get() && target != null) {
            if (!wanted) diag.pbSkipWanted++;
            if (!inReach) diag.pbSkipReach++;
            if (!oneShot) {
                diag.pbSkipGrindBlock++;
                diag.gbTypes.merge(shortId(mc.level.getBlockState(target).getBlock()
                        .asItem().toString()) + "/" + heldShortId(), 1, Integer::sum);
            }
            if (grinding) diag.pbSkipGrindInFlight++;
            if (grindCooling) diag.pbSkipCooling++;
            if (rateSpent) diag.pbSkipRate++;
        }

        if (PositionBreakPolicy.breakAt(facts) == PositionBreakPolicy.NO_POS) return false;
        if (rateSpent) return false;

        return true;
    }
```

Note `withinAimCone` is passed as `true` here: the aim gates move to send time in Task 3, and until then this method still sends. Add, immediately after the `return true;` above — replacing it — the send that used to end the method:

```java
        if (scanner.visibleAimPoint(target) == null) return false;

        double offAxis = offAxisDeg(target);
        double headDegPerTick = headTravel();
        boolean inCone = BreakAimConePolicy.withinCone(offAxis, BREAK_AIM_CONE_DEG)
            && onScreen(target);
        boolean outruns = BreakSettlePolicy.outrunsHead(
            offAxis, headDegPerTick, BREAK_AIM_SETTLE_DEG_PER_TICK);
        if (cfg.diagnostics.get()) {
            bucketOffAxis(offAxis);
            if (!inCone) diag.pbSkipCone++;
            else if (outruns) diag.pbSkipSettle++;
        }
        if (!inCone || outruns) return false;

        Direction face = faceOf(target);
        if (cfg.diagnostics.get()) diag.pbFired++;
        send(target, face);
        return true;
    }
```

- [ ] **Step 9: Arbitrate in `driveBreakGate`**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java`, add the import beside the other policy imports:

```java
import ru.smole.addon.feature.superminer.BreakerArbiterPolicy;
```

Replace lines `:1085-1105` — from `boolean keyDown = ...` through the `positionBreaker.offer(...)` call — with:

```java
        // The named break is asked FIRST, because the answer decides whether vanilla's key
        // goes down at all. One breaker owns a tick; two is what Grim's MultiBreak reads.
        boolean targetWanted = posTarget != null && scanner.wantedAt(posTarget)
            && !floorRefuses(posTarget) && !stepRefuses(posTarget);
        boolean namedQueued = positionBreaker.offer(
            posTarget, targetWanted, breakPaused, breaker.attackLatched);

        boolean vanillaWouldBreak = !breakPaused && !keyUpForWhitelist && !keyUpForFloor
            && !keyUpForStep && !breaker.attackLatched && !rateSpent && !airborneGrind;
        boolean keyDown = BreakerArbiterPolicy.vanillaKeyDown(namedQueued, vanillaWouldBreak);
        // Everything above this line — whitelist, floor, step, rate limiter, airborne
        // grind, latch, cooling — decides WHETHER to break, and that
        // decision is mode-independent: Silent must see exactly the same refusals a Client-mode
        // key press would. Only HOW the decision is actuated differs below. Any new
        // break-driving path added here must branch the same way — see BreakDriver's
        // hold() Silent branch and driveSilent() for the sibling actuation in Hold mode.
        if (cfg.silent()) {
            breaker.driveSilent(keyDown);
        } else if (mc.options != null) {
            mc.options.keyAttack.setDown(keyDown);
        }
        recordBreakGate(breakPaused, keyUpForWhitelist, keyUpForFloor, keyUpForStep, cooling);
    }
```

The old `BlockPos cross = ...` at the top of the method stays — `releaseForWhitelist` and friends still use it. `holdThrough` and `cooling` also stay; `cooling` still feeds `recordBreakGate`.

- [ ] **Step 10: Remove the `multi-break` setting**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java`, delete the field declaration at `:50`:

```java
    public final Setting<Boolean> multiBreak;
```

and the whole builder block at `:192-199` that starts `multiBreak = sgGeneral.add(new BoolSetting.Builder()` and ends with `);`.

- [ ] **Step 11: Remove the two dead diagnostic counters**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`:

At `:101-103`, drop `pbSkipVanilla` and `pbSkipSame`:

```java
    public int pbSkipWanted = 0, pbSkipReach = 0, pbSkipGrindBlock = 0,
        pbSkipGrindInFlight = 0, pbSkipCooling = 0, pbSkipRate = 0,
        pbNoTarget = 0;
```

At `:600-605`, drop ` v%d` and ` same%d` from the format and their two arguments:

```java
        String pbStr = !cfg.packetBreak.get() ? ""
            : String.format(" | pb %d/%d skip w%d r%d gb%d gf%d cd%d rt%d none%d mis%d key%d cone%d[%d/%d/%d/%d] set%d agr%d",
                pbFired, pbLanded, pbSkipWanted, pbSkipReach, pbSkipGrindBlock,
                pbSkipGrindInFlight, pbSkipCooling, pbSkipRate,
                pbNoTarget, pbMisjudged, rateHeldTicks, pbSkipCone,
                coneBuckets[0], coneBuckets[1], coneBuckets[2], coneBuckets[3],
                pbSkipSettle, airGrindHeldTicks)
                + BreakGatePolicy.typeTally(gbTypes)
                + fastBreakTag();
```

At `:717-719`, drop them from the reset:

```java
        pbSkipWanted = pbSkipReach = pbSkipGrindBlock = 0;
        pbSkipGrindInFlight = pbSkipCooling = pbSkipRate = 0;
        pbNoTarget = 0;
```

- [ ] **Step 12: Run the full suite and build**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. If `PositionBreaker` reports unused imports for `BreakAimConePolicy`/`BreakSettlePolicy`, they are still used by the send block added in Step 8 — do not remove them.

- [ ] **Step 13: Commit**

```bash
git add -A src/main/java/ru/smole/addon/feature/superminer/ \
           src/test/java/ru/smole/addon/feature/superminer/
git commit -m "fix(superminer): run one breaker per tick, not two arguing over one"
```

---

### Task 3: Rotation before the attack

The break drives on `TickEvent.Pre`, at the head of `Minecraft.tick()`. `sendPosition` runs later in the same tick, inside `LocalPlayer.tick()`. So the dig packet reaches the server ahead of the rotation it should be judged against, and the server evaluates the break against last tick's angle.

Meteor posts `SendMovementPacketsEvent.Post` at `@At("TAIL")` of that method (`ClientPlayerEntityMixin:180`), which is exactly "the rotation is on the wire". Draining there costs no new mixin and no copied vanilla body.

The aim gates move with the send, so the angle they check is the angle the server was just given.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/PositionBreaker.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: `BreakerArbiterPolicy` and the nine-field `PositionBreakPolicy.Facts` from Task 2; `AimFrame` from Task 1.
- Produces: `PositionBreaker.drain()` — sends the queued break if the aim still holds; safe to call with an empty queue, with the module off, and more than once a tick.

- [ ] **Step 1: Add the queue and the drain**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/PositionBreaker.java`, add two fields beside `private boolean live = false;`:

```java
    /**
     * The break this tick decided on, held until the rotation packet has gone out.
     *
     * <p>A single slot, not a list: one breaker per tick means at most one named break per
     * tick, and a queue that could hold two would be a queue that could send two.
     */
    private BlockPos queuedPos = null;
```

Change the tail of `offer` — everything from `if (scanner.visibleAimPoint(target) == null)` that Step 8 of Task 2 added — to queue instead of send:

```java
        if (scanner.visibleAimPoint(target) == null) return false;

        queuedPos = target;
        if (cfg.diagnostics.get()) diag.pbQueued++;
        return true;
    }

    /**
     * Send the break this tick queued, now that the rotation packet has left.
     *
     * <p>Called from {@code SendMovementPacketsEvent.Post}, which Meteor posts at the TAIL of
     * the method that ships {@code ServerboundMovePlayerPacket}. Before this split the dig
     * packet went out on {@code TickEvent.Pre} — ahead of the rotation — so the server judged
     * every named break against the previous tick's angle.
     *
     * <p>The aim gates live here rather than in {@code offer} for the same reason: the angle
     * they measure is now the angle that was actually sent, so the check and the thing being
     * checked are the same. A target that clears eligibility but fails the aim leaves the tick
     * empty, because vanilla has already stood down — {@code pbQueued} against {@code pbFired}
     * is what that costs.
     */
    public void drain() {
        BlockPos target = queuedPos;
        queuedPos = null;
        if (target == null) return;
        if (!live) return;
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;
        if (scanner.visibleAimPoint(target) == null) return;

        double offAxis = offAxisDeg(target);
        double headDegPerTick = headTravel();
        boolean inCone = BreakAimConePolicy.withinCone(offAxis, BREAK_AIM_CONE_DEG)
            && onScreen(target);
        boolean outruns = BreakSettlePolicy.outrunsHead(
            offAxis, headDegPerTick, BREAK_AIM_SETTLE_DEG_PER_TICK);
        if (cfg.diagnostics.get()) {
            bucketOffAxis(offAxis);
            if (!inCone) diag.pbSkipCone++;
            else if (outruns) diag.pbSkipSettle++;
        }
        if (!inCone || outruns) return;

        Direction face = faceOf(target);
        if (cfg.diagnostics.get()) diag.pbFired++;
        send(target, face);
    }
```

Clear the slot in both lifecycle methods:

```java
    public void reset() {
        live = true;
        prevDestroyDelay = 0;
        prevViewValid = false;
        queuedPos = null;
        lastGrindFinishMs = MinerClock.nowMs();
    }

    public void shutdown() {
        live = false;
        queuedPos = null;
    }
```

- [ ] **Step 2: Add the `pbQueued` counter it now writes**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`, at `:79`, extend the existing declaration:

```java
    public int pbQueued = 0, pbFired = 0, pbLanded = 0, pbMisjudged = 0;
```

and at `:706` extend the reset:

```java
        pbQueued = pbFired = pbLanded = pbMisjudged = 0;
```

The format string picks it up in Task 5.

- [ ] **Step 3: Subscribe to the event**

In `src/main/java/ru/smole/addon/feature/SuperMiner.java`, add the import beside the other Meteor event imports:

```java
import meteordevelopment.meteorclient.events.entity.player.SendMovementPacketsEvent;
```

Add the handler beside the other `@EventHandler` methods, after `onTick`:

```java
    /**
     * Send the named break, now that this tick's rotation is on the wire.
     *
     * <p>Meteor posts this at the TAIL of the method that ships the movement packets, which
     * is the only point in the tick after the rotation and before the next one. The break
     * used to go out on {@code TickEvent.Pre}, ahead of the rotation, so the server judged it
     * against the previous tick's angle.
     */
    @EventHandler
    private void onSendMovementPackets(SendMovementPacketsEvent.Post event) {
        positionBreaker.drain();
    }
```

- [ ] **Step 4: Confirm the break callback tolerates its new slot in the tick**

`send()` calls `onBroke.accept(pos)`, which is `SuperMiner.onPositionBreak` at `:670`. That used to run inside `stateMachine.tick()`; it now runs after it, on `Post`.

Read `MinerStateMachine.onBlockBroke()` (`:211-218`) and confirm it only zeroes counters — `mineStallTicks`, `noBreakMiningTicks`, `ticksSinceBreak`, `futilityEscapeTicks`, `sweepReaimNearest`, `wedgeEscape.clear()`. Nothing there reads state that `tick()` writes afterwards, so zeroing at the end of the tick rather than the middle is the same zero. No change needed; this step is the check, not an edit.

If a future change gives `onBlockBroke()` a dependency on the rest of the tick, this is the step that has to be revisited.

- [ ] **Step 5: Verify the ordering by inspection**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL.

Then confirm the three call sites of `driveBreakGate` (`MinerStateMachine.java:979`, `:1167`, `:1278`) all still compile against the four-argument `offer` — the two that pass `null` for `posTarget` queue nothing, which `drain()` handles by returning on `target == null`.

Run: `grep -n "driveBreakGate(" src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java`
Expected: four lines — one declaration, three calls.

- [ ] **Step 6: Run the full suite**

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL, all existing suites green including `PositionBreakPolicyTest`, `BreakAimConePolicyTest`, `BreakSettlePolicyTest`, `FastBreakCooldownPolicyTest`, `BreakRateLimiterTest` and `GrimBreakingChecksTest`.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/PositionBreaker.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "fix(superminer): send the named break after the rotation it is judged against"
```

---

### Task 4: The body holds still across a retarget stroke

`HeadDriver` already distinguishes a stroke to a *new* target from following a chain of adjacent ones: `beginRetarget` opens `strokeStartMs`/`strokeEndMs` only when `SweepRetargetPolicy.retargets(strokeDeg)`, i.e. at 35° or more. Chains of neighbouring blocks never open one, so the body keeps moving through ordinary sweeping and stops only for the long crossings — the ones where the eye's own travel moves the aim point out from under the head.

The hold is applied once, at the end of `SuperMiner.onTick`, after all twelve of the movement-key writes in `Walker` and `MinerStateMachine`.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/BodyFreezePolicy.java`
- Create: `src/test/java/ru/smole/addon/feature/superminer/BodyFreezePolicyTest.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/runtime/BodyFreeze.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/HeadDriver.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java:465`, `:236`

**Interfaces:**
- Consumes: `MinerState`, `MineMode`, `HeadDriver.strokeActive(long)`.
- Produces:
  - `BodyFreezePolicy.holdsBody(boolean strokeActive, MinerState state, MineMode mode) -> boolean`
  - `HeadDriver.strokeActive(long nowMs) -> boolean`
  - `BodyFreeze.apply(boolean hold)`, `BodyFreeze.reset()`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/BodyFreezePolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether the body holds still this tick.
 *
 * <p>The aim point MOVES while a stroke runs — the eye travels with the body, so the block's
 * yaw and pitch are re-derived every tick and a long crossing chases a target that is
 * sliding. Holding the body for the crossing makes the angle deterministic.
 *
 * <p>The window is the RETARGET stroke and nothing wider. A hold on every breaking tick
 * would be a permanent hold, because a mine at 20 BPS breaks every tick — and a miner that
 * never moves runs out of blocks in reach. Chains of adjacent blocks never open a stroke
 * ({@code SweepRetargetPolicy.MIN_STROKE_DEG} is 35 degrees), so ordinary sweeping still
 * walks.
 */
class BodyFreezePolicyTest {

    @Test
    void a_stroke_while_sweep_mining_holds_the_body() {
        assertTrue(BodyFreezePolicy.holdsBody(true, MinerState.MINING, MineMode.Sweep));
    }

    @Test
    void no_stroke_means_no_hold() {
        assertFalse(BodyFreezePolicy.holdsBody(false, MinerState.MINING, MineMode.Sweep));
    }

    @Test
    void walking_is_never_held_even_mid_stroke() {
        // Holding here would stall the walk to the next area, which no stroke should do.
        assertFalse(BodyFreezePolicy.holdsBody(true, MinerState.WALKING, MineMode.Sweep));
        assertFalse(BodyFreezePolicy.holdsBody(true, MinerState.RETURNING, MineMode.Sweep));
        assertFalse(BodyFreezePolicy.holdsBody(true, MinerState.IDLE, MineMode.Sweep));
    }

    @Test
    void hold_mode_is_never_held() {
        // Hold mode has no sweep and no retarget strokes; the window would be meaningless.
        assertFalse(BodyFreezePolicy.holdsBody(true, MinerState.MINING, MineMode.Hold));
    }

    @Test
    void every_state_and_mode_is_free_when_no_stroke_is_running() {
        for (MinerState s : MinerState.values()) {
            for (MineMode m : MineMode.values()) {
                assertFalse(BodyFreezePolicy.holdsBody(false, s, m), s + "/" + m);
            }
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests 'ru.smole.addon.feature.superminer.BodyFreezePolicyTest'`
Expected: FAIL — compilation error, `cannot find symbol: class BodyFreezePolicy`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/BodyFreezePolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Whether the body holds still this tick so a long head stroke lands where it aimed.
 *
 * <p>The window is deliberately narrow. {@code SweepRetargetPolicy} opens a stroke only at
 * {@link SweepRetargetPolicy#MIN_STROKE_DEG} or more, which is the head LEAVING a face rather
 * than working across one, so a dense sweep never triggers this and keeps walking. A hold
 * keyed on "is a break happening" instead would be permanent at 20 BPS, and a miner that
 * never moves exhausts its reach.
 *
 * <p>Pure; no Minecraft types.
 */
public final class BodyFreezePolicy {

    private BodyFreezePolicy() {}

    public static boolean holdsBody(boolean strokeActive, MinerState state, MineMode mode) {
        if (state != MinerState.MINING) return false;
        if (mode != MineMode.Sweep) return false;
        return strokeActive;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests 'ru.smole.addon.feature.superminer.BodyFreezePolicyTest'`
Expected: PASS, 5 tests.

- [ ] **Step 5: Expose the stroke window from `HeadDriver`**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/HeadDriver.java`, add beside `livePhase` (around `:397`):

```java
    /**
     * Whether a retarget stroke is in flight.
     *
     * <p>Read on the client tick thread while {@code applyFrame} writes the window on the
     * render thread. A stale read costs at most one tick of hold either way, which is why
     * this is a plain read rather than a lock — the stroke is 90 ms at its shortest.
     */
    public boolean strokeActive(long now) {
        return strokeStartMs != Long.MIN_VALUE && now < strokeEndMs;
    }
```

- [ ] **Step 6: Add the actuator**

Create `src/main/java/ru/smole/addon/feature/superminer/runtime/BodyFreeze.java`:

```java
package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;

/**
 * Holds the body still while the head crosses to a new target.
 *
 * <p><b>Position: by releasing the keys, never by zeroing velocity.</b>
 * {@code ServerboundPlayerInputPacket} ships the raw key presses separately from the
 * positions, so a client that zeroed {@code deltaMovement} under a still-pressed key would
 * tell the server "walking forward" while sending positions that do not move — which is
 * exactly the reconstruction mismatch {@code LocalPlayerMixin}'s MoveFix exists to avoid. A
 * released key is honest in both packets; the body coasts down on friction in two or three
 * ticks.
 *
 * <p><b>Body angle: cosmetic, and said so plainly.</b> {@code yBodyRot} is set in
 * {@code LivingEntity.tickHeadTurn} for rendering and never reaches the server, which
 * receives head yaw and pitch in {@code ServerboundMovePlayerPacket} and keys in
 * {@code ServerboundPlayerInputPacket}. The decoupling that IS on the wire is MoveFix. This
 * is here because it is nearly free and a body that snaps with the head is worth not having
 * in third person.
 *
 * <p>Applied at the END of the miner's tick, after every one of the twelve movement-key
 * writes in {@code Walker} and {@code MinerStateMachine} — one choke point rather than
 * twelve conditions.
 */
public final class BodyFreeze {

    private final Minecraft mc = Minecraft.getInstance();

    private boolean held = false;
    private float bodyYaw;

    public void apply(boolean hold) {
        if (mc.player == null || mc.options == null || !hold) {
            held = false;
            return;
        }

        if (!held) {
            bodyYaw = mc.player.yBodyRot;
            held = true;
        }

        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);

        mc.player.yBodyRot = bodyYaw;
        mc.player.yBodyRotO = bodyYaw;
    }

    /** Forget the held angle — module off, or stood down. */
    public void reset() {
        held = false;
    }
}
```

- [ ] **Step 7: Wire it into the tick**

In `src/main/java/ru/smole/addon/feature/SuperMiner.java`, add the imports beside the other superminer imports:

```java
import ru.smole.addon.feature.superminer.BodyFreezePolicy;
import ru.smole.addon.feature.superminer.runtime.BodyFreeze;
```

Add the field beside `final BreakRateLimiter breakRate = new BreakRateLimiter();` (around `:135`):

```java
    private final BodyFreeze bodyFreeze = new BodyFreeze();
```

Replace the last statement of `onTick` at `:465`:

```java
        stateMachine.tick();
        // After every movement-key write of the tick, never before one.
        bodyFreeze.apply(BodyFreezePolicy.holdsBody(
            head.strokeActive(nowMs()), stateMachine.state(), cfg.mineMode.get()));
    }
```

Add the release in `onDeactivate()`, beside `walker.releaseAllKeys();` (around `:249`):

```java
        bodyFreeze.reset();
```

- [ ] **Step 8: Run the full suite and build**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL, 5 new tests green.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/BodyFreezePolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/BodyFreezePolicyTest.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/BodyFreeze.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/HeadDriver.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): hold the body still while the head crosses to a new target"
```

---

### Task 5: Measure what the split cost

Two numbers decide whether this worked. `pbQueued` against `pbFired` is what moving the aim check to send time costs — a target that cleared eligibility but failed the aim leaves the tick empty, because vanilla stood down. `vanillaStoodDown` is how often the arbiter actually took a tick away from the crosshair, counted only where the crosshair had something to break.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java`

**Interfaces:**
- Consumes: `MinerDiagnostics.pbQueued` (added in Task 3), `BreakerArbiterPolicy.arbitrate`.
- Produces: `MinerDiagnostics.vanillaStoodDown` counter; the `pb` census line reads `pb <queued>/<fired>/<landed> ... vsd<n>`.

- [ ] **Step 1: Add the counter**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`, beside the other pb counters (around `:101`):

```java
    /**
     * Ticks the arbiter handed to the named path while the crosshair had a breakable block.
     *
     * <p>Not simply {@code pbQueued}: on the ticks where vanilla had nothing to break there
     * was no stand-down to count, and counting them would make the arbiter look like it was
     * taking work away that never existed.
     */
    public int vanillaStoodDown = 0;
```

- [ ] **Step 2: Put both numbers in the census line**

Replace the `pbStr` block (Task 2 left it at `:600-605`) with:

```java
        String pbStr = !cfg.packetBreak.get() ? ""
            : String.format(" | pb %d/%d/%d vsd%d skip w%d r%d gb%d gf%d cd%d rt%d none%d mis%d key%d cone%d[%d/%d/%d/%d] set%d agr%d",
                pbQueued, pbFired, pbLanded, vanillaStoodDown,
                pbSkipWanted, pbSkipReach, pbSkipGrindBlock,
                pbSkipGrindInFlight, pbSkipCooling, pbSkipRate,
                pbNoTarget, pbMisjudged, rateHeldTicks, pbSkipCone,
                coneBuckets[0], coneBuckets[1], coneBuckets[2], coneBuckets[3],
                pbSkipSettle, airGrindHeldTicks)
                + BreakGatePolicy.typeTally(gbTypes)
                + fastBreakTag();
```

Add it to the reset beside the other pb counters (Task 3 left that at `:706`):

```java
        pbQueued = pbFired = pbLanded = pbMisjudged = 0;
        vanillaStoodDown = 0;
```

- [ ] **Step 3: Count the stand-down where it happens**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java`, in `driveBreakGate`, immediately after the `keyDown` line Task 2 wrote:

```java
        boolean keyDown = BreakerArbiterPolicy.vanillaKeyDown(namedQueued, vanillaWouldBreak);
        if (cfg.diagnostics.get() && vanillaWouldBreak && !keyDown
                && cross != null && scanner.wantedAt(cross)) {
            diag.vanillaStoodDown++;
        }
```

- [ ] **Step 4: Build and run the suite**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java
git commit -m "feat(superminer): report what the queue split and the arbiter cost"
```

- [ ] **Step 6: Read the result in the field**

Enable `diagnostics` and mine a Sweep session with `packet-break` on. In the `[SM diag]` line:

- `pb q/f/l` — `f` should sit close to `q`. A wide gap is the aim check failing at drain time; the fallback named in the spec's Risks is to run the aim check in `offer()` as a predictor too, and stand vanilla down only when both agree.
- `vsd` — should be non-trivial. Zero means the arbiter is never firing and `packet-break` is not actually queueing.
- The BPS line against its computed cap is the goal: 20 BPS is 1.0 blocks per mining tick.
- `rt` (`pbSkipRate`) — should stay 0. `BreakRateLimiter` allows 50 per 40-tick window; sustained 20 BPS is 40, so any `rt` at all means the budget is being approached.

Per `docs/` house practice, record the session's numbers before and after in the commit message or a follow-up note; the one-shot rate swings enough between sessions to fake a regression, so compare like with like.

---

## Self-Review

**Spec coverage.** Every section of the spec maps to a task: *The aim frame* → Task 1; *One breaker per tick* → Task 2; *The ordering hook* → Task 3; *Body freeze on the retarget stroke* → Task 4; *Testing* → the TDD cycle in Tasks 1, 2 and 4 plus the suite runs in 3 and 5; *Risks* → Task 5 Step 6, which names the empty-tick fallback and the rate-limiter watch. The spec's constraint that `multi-break` be removed is Task 2 Step 10.

**Placeholder scan.** No TBD/TODO. Every code step carries the actual code. Every test step carries the actual assertions.

**Type consistency.** `AimFrame.View` is used with accessor calls (`v.x()`) everywhere, matching the record. `PositionBreakPolicy.Facts` is nine components in Task 2 and is constructed with nine arguments in both `PositionBreaker.offer` and the test's `clear()`. `offer` is four parameters returning `boolean` in its definition (Task 2 Step 8), its call site (Task 2 Step 9) and its interface block. `diag.pbQueued` is declared in Task 3 Step 2 before Task 5 Step 2 formats it. `head.strokeActive(long)` is declared in Task 4 Step 5 and called in Step 7.

One ordering note carried into Task 3 deliberately: Task 2 Step 8 passes `withinAimCone = true` into `Facts` and keeps the aim check in `offer`, so the tree is green at the end of Task 2; Task 3 Step 1 then moves that block into `drain`. Reviewers gating Task 2 alone should expect the aim check still to be in `offer` at that point.

**Two claims checked against the source rather than assumed.**

*The break callback survives moving to the end of the tick.* `send()` calls `onBroke` → `SuperMiner.onPositionBreak` → `MinerStateMachine.onBlockBroke()`, which used to run inside `stateMachine.tick()` and now runs after it. `onBlockBroke()` (`:211-218`) only zeroes six counters and clears `wedgeEscape`; nothing in it reads state the rest of `tick()` writes. Safe, and Task 3 Step 4 makes an executor confirm it rather than take it on faith.

*The test deletions are by name, not by line.* An earlier draft of Task 2 Step 7 pointed at line numbers and conflated `the_aim_cone_is_not_answerable_by_multi_break` with the separate, surviving `a_target_outside_the_aim_cone_is_not_named`. Six tests are named for deletion, one (`a_refusal_anywhere_is_enough`) is named for edit with its replacement written out, and the surviving cone test is named so it is not deleted with them.
