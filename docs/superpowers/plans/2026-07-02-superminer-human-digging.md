# SuperMiner Human-Realistic Adaptive Block-Breaking — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make SuperMiner emulate a human digging blocks — keep vanilla per-block break timing (instant / instant-on-ground-only / multi-tick, with the airborne ÷5 penalty) and add human input cadence (reaction delay, adaptive tap-vs-hold, inter-block pause).

**Architecture:** Two pure, Minecraft-free, unit-tested classes — `BreakTiming` (classifies a block's `calcBlockBreakingDelta` into a tier + tick estimate) and `BreakCadenceController` (a per-tick state machine returning HOLD/TAP/WAIT with an injected `Random`) — wired into one choke point in `SuperMiner.tickMining`. Timing stays delegated to vanilla (hold the attack key); the new code only chooses *how* to press and *when* to pause. A new `Adaptive` `MineMode` is the default; `Hold`/`Click` remain manual overrides.

**Tech Stack:** Java 17 source, Fabric + Meteor Client 1.21.11, JUnit 5 (`useJUnitPlatform`), Lombok (unused here). Build on **JDK 21**.

## Global Constraints

- Target **MC 1.21.11 / Meteor 1.21.11-SNAPSHOT / Yarn 1.21.11+build.5**; source level **Java 17+**.
- **Build and test on JDK 21** — the default JDK breaks Lombok (project memory). Use `JAVA_HOME=$(/usr/libexec/java_home -v 21)` prefix on every gradle command.
- **No new dependencies.**
- **`BreakTiming` and `BreakCadenceController` must not import any `net.minecraft.*` type** — they are pure and unit-tested. All Minecraft access stays in `SuperMiner`.
- **Do not force-break** (no `interactionManager.attackBlock`/`updateBlockBreakingProgress`/`setBlockBreakingProgress` calls, no packets). Timing stays vanilla-delegated via the attack key.
- This is **not a new Meteor module** — no `SmoleAddon.java` or `fabric.mod.json` change.
- Tests use JUnit 5: `import org.junit.jupiter.api.Test;` and `org.junit.jupiter.api.Assertions.*`.

## File Structure

**Create:**
- `src/main/java/ru/smole/addon/feature/superminer/BreakTier.java` — 3-value tier enum. One responsibility: name the three break categories.
- `src/main/java/ru/smole/addon/feature/superminer/BreakTiming.java` — pure classifier: `(actualDelta, onGround) → (tier, breakTicks)`.
- `src/main/java/ru/smole/addon/feature/superminer/BreakAction.java` — HOLD/TAP/WAIT enum.
- `src/main/java/ru/smole/addon/feature/superminer/BreakCadenceController.java` — pure per-tick cadence state machine.
- `src/test/java/ru/smole/addon/feature/superminer/BreakTimingTest.java`
- `src/test/java/ru/smole/addon/feature/superminer/BreakCadenceControllerTest.java`

**Modify:**
- `src/main/java/ru/smole/addon/feature/superminer/MineMode.java` — add `Adaptive`.
- `src/main/java/ru/smole/addon/feature/SuperMiner.java` — imports, `sgHumanize` group + settings, state fields, `enterState`/`exitState` resets, grace-branch mode check, break dispatch, `tickAdaptiveBreak`, `tapOnce`, remove `mineBlockClick`, DRY `breakTicks`.

**Reuse unchanged:** `SweepAimController`, `DigDownPolicy`, `MineVsWalkPolicy`, `WalkTargetExclusions`, `AStarPathfinder`, `PathExecutor`, `MovementHelper`, `PathNode`, `WalkMath`, `BlockVerdictCache`, `IKeyBindingAccessor`.

---

### Task 1: `BreakTiming` classifier + `BreakTier` enum

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/BreakTier.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/BreakTiming.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/BreakTimingTest.java`

**Interfaces:**
- Produces: `enum BreakTier { INSTANT, INSTANT_GROUND_ONLY, MULTI_TICK }`
- Produces: `BreakTiming.classify(float actualDelta, boolean onGround) → BreakTiming.Result`, where `record Result(BreakTier tier, int breakTicks)` and `BreakTiming.MAX_BREAK_TICKS == 1200`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/BreakTimingTest.java`:

```java
package ru.smole.addon.feature.superminer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class BreakTimingTest {

    @Test
    void instantEvenInAir_whenGroundDeltaAtLeast5() {
        BreakTiming.Result r = BreakTiming.classify(6f, true);
        assertEquals(BreakTier.INSTANT, r.tier());
        assertEquals(1, r.breakTicks());
    }

    @Test
    void instantEvenInAir_airborneScaledBackToGround() {
        // Airborne actualDelta 6 → deltaGround 30 ≥ 5 → INSTANT; 6 ≥ 1 → 1 tick.
        BreakTiming.Result r = BreakTiming.classify(6f, false);
        assertEquals(BreakTier.INSTANT, r.tier());
        assertEquals(1, r.breakTicks());
    }

    @Test
    void instantGroundOnly_whenGrounded() {
        BreakTiming.Result r = BreakTiming.classify(2f, true);
        assertEquals(BreakTier.INSTANT_GROUND_ONLY, r.tier());
        assertEquals(1, r.breakTicks());
    }

    @Test
    void instantGroundOnly_airborneTakesSeveralTicks() {
        // Same ore airborne: actualDelta 0.4 (ground 2 ÷ 5). deltaGround 2 → INSTANT_GROUND_ONLY.
        // breakTicks = ceil(1 / 0.4) = 3.
        BreakTiming.Result r = BreakTiming.classify(0.4f, false);
        assertEquals(BreakTier.INSTANT_GROUND_ONLY, r.tier());
        assertEquals(3, r.breakTicks());
    }

    @Test
    void multiTick_whenGroundDeltaBelow1() {
        BreakTiming.Result r = BreakTiming.classify(0.1f, true);
        assertEquals(BreakTier.MULTI_TICK, r.tier());
        assertEquals(10, r.breakTicks());
    }

    @Test
    void unbreakableOrNoProgress_isMultiTickMax() {
        BreakTiming.Result r = BreakTiming.classify(0f, true);
        assertEquals(BreakTier.MULTI_TICK, r.tier());
        assertEquals(BreakTiming.MAX_BREAK_TICKS, r.breakTicks());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "ru.smole.addon.feature.superminer.BreakTimingTest"`
Expected: FAIL — compilation error, `BreakTiming` / `BreakTier` do not exist.

- [ ] **Step 3: Create `BreakTier`**

Create `src/main/java/ru/smole/addon/feature/superminer/BreakTier.java`:

```java
package ru.smole.addon.feature.superminer;

/** How a block breaks for the player, per vanilla mining physics. */
public enum BreakTier {
    /** deltaGround ≥ 5 — one tick even while airborne. */
    INSTANT,
    /** 1 ≤ deltaGround < 5 — one tick on the ground, several ticks airborne. */
    INSTANT_GROUND_ONLY,
    /** deltaGround < 1 — never instant. */
    MULTI_TICK
}
```

- [ ] **Step 4: Create `BreakTiming`**

Create `src/main/java/ru/smole/addon/feature/superminer/BreakTiming.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Pure classifier for vanilla block-breaking. Given the actual per-tick break
 * delta (as returned by {@code BlockState.calcBlockBreakingDelta}, which vanilla
 * has already divided by 5 when the player is airborne) and whether the player is
 * on the ground, it reconstructs the on-ground delta to pick a {@link BreakTier}
 * and estimates how many ticks the break takes. No Minecraft types.
 */
public final class BreakTiming {

    public static final int MAX_BREAK_TICKS = 1200;

    public record Result(BreakTier tier, int breakTicks) {}

    private BreakTiming() {}

    /**
     * @param actualDelta calcBlockBreakingDelta for the held tool at the target
     *                    (already ÷5 if the player is airborne); ≤ 0 means the
     *                    current tool makes no progress / the block is unbreakable.
     * @param onGround    whether the player is on the ground this tick.
     */
    public static Result classify(float actualDelta, boolean onGround) {
        if (actualDelta <= 0f) {
            return new Result(BreakTier.MULTI_TICK, MAX_BREAK_TICKS);
        }

        float deltaGround = onGround ? actualDelta : actualDelta * 5f;
        BreakTier tier =
            deltaGround >= 5f ? BreakTier.INSTANT :
            deltaGround >= 1f ? BreakTier.INSTANT_GROUND_ONLY :
                                BreakTier.MULTI_TICK;

        int breakTicks = actualDelta >= 1f
            ? 1
            : Math.min(MAX_BREAK_TICKS, (int) Math.ceil(1f / actualDelta));

        return new Result(tier, breakTicks);
    }
}
```

- [ ] **Step 5: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "ru.smole.addon.feature.superminer.BreakTimingTest"`
Expected: PASS (6 tests).

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/BreakTier.java \
        src/main/java/ru/smole/addon/feature/superminer/BreakTiming.java \
        src/test/java/ru/smole/addon/feature/superminer/BreakTimingTest.java
git commit -m "feat(superminer): pure BreakTiming classifier (tier + break ticks)

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01ER2g4KSctBTKDRBCQ9CtzM"
```

---

### Task 2: `BreakCadenceController` + `BreakAction` enum

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/BreakAction.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/BreakCadenceController.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/BreakCadenceControllerTest.java`

**Interfaces:**
- Consumes: `BreakTier` (Task 1).
- Produces: `enum BreakAction { HOLD, TAP, WAIT }`.
- Produces: `BreakCadenceController(java.util.Random random)` with:
  - `static final long NO_TARGET` sentinel.
  - `record Config(boolean humanize, int reactionMinTicks, int reactionMaxTicks, int interBlockPauseMinTicks, int interBlockPauseMaxTicks, int tapSettleTicks, int maxAirborneWaitTicks)`.
  - `void reset()`.
  - `BreakAction tick(Config cfg, long targetId, BreakTier tier, boolean onGround, boolean allowAirborneBreak, boolean blockJustBroke)`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/BreakCadenceControllerTest.java`:

```java
package ru.smole.addon.feature.superminer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.Test;

class BreakCadenceControllerTest {

    private static final long A = 100L;
    private static final long B = 200L;

    /** Fixed delays (min == max) so tests are deterministic regardless of Random. */
    private static BreakCadenceController.Config cfg(boolean humanize, int reaction, int pause, int airWait) {
        return new BreakCadenceController.Config(humanize, reaction, reaction, pause, pause, 5, airWait);
    }

    private static BreakCadenceController controller() {
        return new BreakCadenceController(new Random(1));
    }

    @Test
    void multiTickGrounded_holdsContinuously() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        for (int i = 0; i < 20; i++) {
            assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
        }
    }

    @Test
    void instantGrounded_tapsOnceThenSettles() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.TAP, c.tick(cfg, A, BreakTier.INSTANT_GROUND_ONLY, true, false, false));
        for (int i = 0; i < 4; i++) {
            assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.INSTANT_GROUND_ONLY, true, false, false));
        }
        // settle window elapsed → re-taps if the block somehow survived
        assertEquals(BreakAction.TAP, c.tick(cfg, A, BreakTier.INSTANT_GROUND_ONLY, true, false, false));
    }

    @Test
    void reactionDelay_waitsThenEngages() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(true, 2, 0, 12); // reaction fixed 2
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
    }

    @Test
    void interBlockPause_afterBreak() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(true, 0, 3, 12); // pause fixed 3
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false)); // engage A
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, true));  // A breaks → pause
        assertEquals(BreakAction.WAIT, c.tick(cfg, BreakCadenceController.NO_TARGET, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, BreakCadenceController.NO_TARGET, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.HOLD, c.tick(cfg, B, BreakTier.MULTI_TICK, true, false, false)); // pause done → engage B
    }

    @Test
    void airbornePenalized_waitsThenHoldsOnTimeout() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 3); // airborne wait 3
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false));
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false)); // last resort
    }

    @Test
    void airborneLands_resumesFullSpeed() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false)); // airborne wait
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));  // landed
    }

    @Test
    void allowAirborneBreak_holdsImmediately() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, false, true, false));
    }

    @Test
    void airborneInstant_tapsImmediately() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.TAP, c.tick(cfg, A, BreakTier.INSTANT, false, false, false));
    }

    @Test
    void noTarget_waits() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.WAIT,
            c.tick(cfg, BreakCadenceController.NO_TARGET, BreakTier.MULTI_TICK, true, false, false));
    }

    @Test
    void humanizeFalse_noPauseAfterBreak() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, true)); // broke, no pause
        assertEquals(BreakAction.HOLD, c.tick(cfg, B, BreakTier.MULTI_TICK, true, false, false)); // next block now
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "ru.smole.addon.feature.superminer.BreakCadenceControllerTest"`
Expected: FAIL — `BreakCadenceController` / `BreakAction` do not exist.

- [ ] **Step 3: Create `BreakAction`**

Create `src/main/java/ru/smole/addon/feature/superminer/BreakAction.java`:

```java
package ru.smole.addon.feature.superminer;

/** What to do with the attack key this tick. */
public enum BreakAction {
    /** Keep the attack key down (a multi-tick break is in progress). */
    HOLD,
    /** Register exactly one click (an instant break), then settle. */
    TAP,
    /** Attack key up — reaction delay, inter-block pause, or waiting to land. */
    WAIT
}
```

- [ ] **Step 4: Create `BreakCadenceController`**

Create `src/main/java/ru/smole/addon/feature/superminer/BreakCadenceController.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.Random;

/**
 * Pure per-tick state machine that turns a block's {@link BreakTier} into a
 * human-paced {@link BreakAction}. Timing of the break itself is left to vanilla
 * (holding the attack key); this only decides tap-vs-hold, adds a reaction delay
 * before the first swing on a new block, an inter-block pause after a break, and a
 * bounded "wait to land" before mining a penalized block in the air. No Minecraft
 * types; the caller supplies the tier, ground state, and break signal.
 */
public final class BreakCadenceController {

    /** Sentinel for "no committed target this tick". */
    public static final long NO_TARGET = Long.MIN_VALUE;

    public record Config(
        boolean humanize,
        int reactionMinTicks,
        int reactionMaxTicks,
        int interBlockPauseMinTicks,
        int interBlockPauseMaxTicks,
        int tapSettleTicks,
        int maxAirborneWaitTicks
    ) {}

    private enum Phase { IDLE, REACTION, BREAKING, TAP_SETTLE, AIRBORNE_WAIT, PAUSE }

    private final Random random;
    private Phase phase = Phase.IDLE;
    private int counter = 0;
    private long engagedTargetId = NO_TARGET;

    public BreakCadenceController(Random random) {
        this.random = random;
    }

    /** Clear all state — call on MINING entry/exit. */
    public void reset() {
        phase = Phase.IDLE;
        counter = 0;
        engagedTargetId = NO_TARGET;
    }

    private int randRange(int min, int max) {
        if (max <= min) return Math.max(0, min);
        return min + random.nextInt(max - min + 1);
    }

    /**
     * @param targetId          committed target block id (BlockPos.asLong()), or {@link #NO_TARGET}.
     * @param tier              tier of the committed target (ignored when NO_TARGET).
     * @param onGround          whether the player is on the ground this tick.
     * @param allowAirborneBreak caller override: break in the air now even if penalized.
     * @param blockJustBroke    the block we were breaking last tick is gone this tick.
     */
    public BreakAction tick(Config cfg, long targetId, BreakTier tier,
                            boolean onGround, boolean allowAirborneBreak,
                            boolean blockJustBroke) {
        // 1. The block we were breaking just broke → start an inter-block pause.
        if (blockJustBroke) {
            engagedTargetId = NO_TARGET;
            int pause = cfg.humanize()
                ? randRange(cfg.interBlockPauseMinTicks(), cfg.interBlockPauseMaxTicks()) : 0;
            if (pause > 0) {
                phase = Phase.PAUSE;
                counter = pause;
            } else {
                phase = Phase.IDLE;
            }
            return BreakAction.WAIT;
        }

        // 2. Serving an inter-block pause (runs even before the next target commits).
        if (phase == Phase.PAUSE) {
            if (--counter > 0) return BreakAction.WAIT;
            phase = Phase.IDLE;
        }

        // 3. Nothing to break.
        if (targetId == NO_TARGET) {
            phase = Phase.IDLE;
            engagedTargetId = NO_TARGET;
            return BreakAction.WAIT;
        }

        // 4. Waiting to land before a penalized airborne break.
        if (phase == Phase.AIRBORNE_WAIT) {
            if (onGround) {
                phase = Phase.IDLE; // landed → engage at full speed below
            } else if (allowAirborneBreak || --counter <= 0) {
                phase = Phase.BREAKING; // last resort: break slowly in the air
                return BreakAction.HOLD;
            } else {
                return BreakAction.WAIT;
            }
        }

        // 5. A genuinely new committed target → reaction delay before the first swing.
        if (targetId != engagedTargetId
                && phase != Phase.BREAKING && phase != Phase.TAP_SETTLE) {
            engagedTargetId = targetId;
            int reaction = cfg.humanize()
                ? randRange(cfg.reactionMinTicks(), cfg.reactionMaxTicks()) : 0;
            if (reaction > 0) {
                phase = Phase.REACTION;
                counter = reaction;
                return BreakAction.WAIT;
            }
            phase = Phase.IDLE; // engage immediately below
        }

        // 6. Serving a reaction delay.
        if (phase == Phase.REACTION) {
            if (--counter > 0) return BreakAction.WAIT;
            phase = Phase.IDLE;
        }

        // 7. A multi-tick break already in progress — hold means hold.
        if (phase == Phase.BREAKING) {
            return BreakAction.HOLD;
        }

        // 8. Settling after an instant tap.
        if (phase == Phase.TAP_SETTLE) {
            if (--counter > 0) return BreakAction.WAIT;
            phase = Phase.IDLE;
        }

        // 9. Engage decision.
        boolean penalizedAirborne = tier != BreakTier.INSTANT && !onGround;
        if (penalizedAirborne && !allowAirborneBreak && cfg.maxAirborneWaitTicks() > 0) {
            phase = Phase.AIRBORNE_WAIT;
            counter = cfg.maxAirborneWaitTicks();
            return BreakAction.WAIT;
        }
        if (tier == BreakTier.MULTI_TICK || penalizedAirborne) {
            phase = Phase.BREAKING;
            return BreakAction.HOLD;
        }
        // INSTANT (any) or INSTANT_GROUND_ONLY while grounded → a single tap.
        phase = Phase.TAP_SETTLE;
        counter = Math.max(1, cfg.tapSettleTicks());
        return BreakAction.TAP;
    }
}
```

- [ ] **Step 5: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "ru.smole.addon.feature.superminer.BreakCadenceControllerTest"`
Expected: PASS (10 tests).

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/BreakAction.java \
        src/main/java/ru/smole/addon/feature/superminer/BreakCadenceController.java \
        src/test/java/ru/smole/addon/feature/superminer/BreakCadenceControllerTest.java
git commit -m "feat(superminer): pure BreakCadenceController state machine

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01ER2g4KSctBTKDRBCQ9CtzM"
```

---

### Task 3: Wire adaptive breaking into SuperMiner

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/MineMode.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: `BreakTiming.classify(...)`, `BreakCadenceController` + `Config` + `NO_TARGET` (Tasks 1–2), `BreakTier`, `BreakAction`.
- Produces: no new public API; behavioral change only. `MineMode.Adaptive` is the new default.

> This task has no unit test (it is Minecraft-bound); it is verified by a clean
> `./gradlew build` plus manual `runClient` observation. Do all edits, then build,
> then commit.

- [ ] **Step 1: Add `Adaptive` to `MineMode`**

Replace the entire contents of `src/main/java/ru/smole/addon/feature/superminer/MineMode.java`:

```java
package ru.smole.addon.feature.superminer;

public enum MineMode {
    Adaptive,
    Click,
    Hold
}
```

- [ ] **Step 2: Add imports to `SuperMiner.java`**

Find (near line 39):

```java
import ru.smole.addon.feature.superminer.DigDownPolicy;
```

Insert immediately above it:

```java
import ru.smole.addon.feature.superminer.BreakAction;
import ru.smole.addon.feature.superminer.BreakCadenceController;
import ru.smole.addon.feature.superminer.BreakTier;
import ru.smole.addon.feature.superminer.BreakTiming;
```

- [ ] **Step 3: Add `TAP_SETTLE_TICKS` constant**

Find:

```java
    private static final int MAX_BREAK_TICKS = 1200;
```

Insert immediately below it:

```java
    /** Ticks a single tap "settles" before it may re-tap — matches vanilla's post-break cooldown. */
    private static final int TAP_SETTLE_TICKS = 5;
```

- [ ] **Step 4: Add the `sgHumanize` group**

Find:

```java
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgArea = settings.createGroup("Mining Area");
```

Replace with:

```java
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgHumanize = settings.createGroup("Humanize");
    private final SettingGroup sgArea = settings.createGroup("Mining Area");
```

- [ ] **Step 5: Update the `mine-mode` setting default + description, and add humanize settings**

Find the whole `mineMode` setting block:

```java
    private final Setting<MineMode> mineMode = sgGeneral.add(new EnumSetting.Builder<MineMode>()
        .name("mine-mode")
        .description("Hold = simulate holding LMB. Click = simulate clicking LMB.")
        .defaultValue(MineMode.Hold)
        .build()
    );
```

Replace with:

```java
    private final Setting<MineMode> mineMode = sgGeneral.add(new EnumSetting.Builder<MineMode>()
        .name("mine-mode")
        .description("Adaptive = tap instant blocks, hold slow ones (human-like). Hold/Click = manual override.")
        .defaultValue(MineMode.Adaptive)
        .build()
    );

    private final Setting<Boolean> humanize = sgHumanize.add(new BoolSetting.Builder()
        .name("humanize")
        .description("Add human input cadence (reaction delay, inter-block pauses). Adaptive mode only.")
        .defaultValue(true)
        .visible(() -> mineMode.get() == MineMode.Adaptive)
        .build()
    );

    private final Setting<Integer> reactionDelay = sgHumanize.add(new IntSetting.Builder()
        .name("reaction-delay")
        .description("Max ticks of reaction delay before the first swing on a new block (randomized 0..N).")
        .defaultValue(3)
        .min(0).max(10).sliderRange(0, 10)
        .visible(() -> mineMode.get() == MineMode.Adaptive && humanize.get())
        .build()
    );

    private final Setting<Integer> interBlockPause = sgHumanize.add(new IntSetting.Builder()
        .name("inter-block-pause")
        .description("Max ticks of pause after a block breaks before the next (randomized 0..N).")
        .defaultValue(4)
        .min(0).max(20).sliderRange(0, 20)
        .visible(() -> mineMode.get() == MineMode.Adaptive && humanize.get())
        .build()
    );

    private final Setting<Integer> maxAirborneWait = sgHumanize.add(new IntSetting.Builder()
        .name("max-airborne-wait")
        .description("Max ticks to wait to land before mining a penalized block in the air (0 = mine in air at once).")
        .defaultValue(12)
        .min(0).max(60).sliderRange(0, 60)
        .visible(() -> mineMode.get() == MineMode.Adaptive)
        .build()
    );
```

- [ ] **Step 6: Add state fields**

Find:

```java
    // Mining action
    private boolean attackKeyPressed = false;
    private int holdResetTimer = 0;
    private boolean isInResetPause = false;
    private int resetPauseTicks = 0;
```

Insert immediately below that block:

```java
    // Adaptive break cadence
    private final BreakCadenceController cadence = new BreakCadenceController(new Random());
    private int tapCooldown = 0;
    private long breakTargetId = BreakCadenceController.NO_TARGET;
    private Block breakTargetType = null;
```

(`Random` is imported at line 10; `Block` at line 28 — no new imports needed.)

- [ ] **Step 7: Reset cadence on MINING exit**

Find (in `exitState`):

```java
            case MINING -> {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
                holdResetTimer = 0;
                isInResetPause = false;
                resetPauseTicks = 0;
                if (sweep != null) sweep.reset();
                targetBlock = null;
```

Replace the run of statements before `if (sweep != null)` so it reads:

```java
            case MINING -> {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
                holdResetTimer = 0;
                isInResetPause = false;
                resetPauseTicks = 0;
                cadence.reset();
                tapCooldown = 0;
                breakTargetId = BreakCadenceController.NO_TARGET;
                breakTargetType = null;
                if (sweep != null) sweep.reset();
                targetBlock = null;
```

- [ ] **Step 8: Reset cadence on MINING entry**

Find (in `enterState`):

```java
            case MINING -> {
                emptyCandidateTicks = 0;
                if (mc.player != null) {
                    serverYaw = mc.player.getYaw();
                    serverPitch = mc.player.getPitch();
                }
            }
```

Replace with:

```java
            case MINING -> {
                emptyCandidateTicks = 0;
                cadence.reset();
                tapCooldown = 0;
                breakTargetId = BreakCadenceController.NO_TARGET;
                breakTargetType = null;
                if (mc.player != null) {
                    serverYaw = mc.player.getYaw();
                    serverPitch = mc.player.getPitch();
                }
            }
```

- [ ] **Step 9: Keep holding through candidate flicker in Adaptive too**

Find (in `tickMining`, the empty-candidate grace branch):

```java
            if (++emptyCandidateTicks < EMPTY_CANDIDATE_GRACE) {
                if (mineMode.get() == MineMode.Hold) {
                    mineBlockHold(!(pauseMiningWhileMoving.get() && isPlayerMoving()));
                }
                return;
            }
```

Replace the inner condition so both Hold and Adaptive preserve an in-progress hold across a 1-tick raycast flicker:

```java
            if (++emptyCandidateTicks < EMPTY_CANDIDATE_GRACE) {
                if (mineMode.get() != MineMode.Click) {
                    mineBlockHold(!(pauseMiningWhileMoving.get() && isPlayerMoving()));
                }
                return;
            }
```

- [ ] **Step 10: Replace the break dispatch**

Find:

```java
        if (mineMode.get() == MineMode.Hold) {
            // Hold means hold: LMB stays down for the entire MINING state.
            // Releasing it even for one tick — a crosshair raycast flicker, a
            // retarget gap — reads as a separate click and resets vanilla
            // break progress, so blocks never finish and get cycled through.
            mineBlockHold(true);
        } else {
            BlockPos crosshair = getCrosshairBlock();
            if (crosshair != null && blocksToMineSet.contains(crosshair)) {
                mineBlockClick(crosshair);
            }
        }
```

Replace with:

```java
        if (tapCooldown > 0) tapCooldown--;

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
```

- [ ] **Step 11: Add `tickAdaptiveBreak` and `tapOnce`, and remove `mineBlockClick`**

Find the `mineBlockClick` method:

```java
    private void mineBlockClick(BlockPos pos) {
        if (mc.player == null || mc.world == null || pos == null) return;

        KeyBinding attackKey = mc.options.attackKey;
        IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;
        accessor.setTimesPressed(accessor.getTimesPressed() + 1);
        attackKey.setPressed(true);
    }
```

Replace it with:

```java
    /**
     * Adaptive break: classify the committed target, ask the cadence controller
     * what a human would do this tick, and drive the existing key primitives.
     * Timing stays vanilla — HOLD keeps the attack key down and vanilla accumulates
     * break progress; TAP registers a single click for instant blocks; WAIT lifts
     * the key during reaction delay / inter-block pause / waiting to land.
     */
    private void tickAdaptiveBreak() {
        // Did the block we were breaking last tick disappear (break) this tick?
        boolean blockJustBroke = false;
        if (breakTargetId != BreakCadenceController.NO_TARGET) {
            BlockPos prev = BlockPos.fromLong(breakTargetId);
            Block nowType = mc.world.getBlockState(prev).getBlock();
            if (nowType != breakTargetType) blockJustBroke = true;
        }

        long targetId = targetBlock != null
            ? targetBlock.asLong() : BreakCadenceController.NO_TARGET;

        boolean onGround = mc.player.isOnGround();
        BreakTier tier = BreakTier.MULTI_TICK;
        if (targetBlock != null) {
            BlockState ts = mc.world.getBlockState(targetBlock);
            float delta = ts.calcBlockBreakingDelta(mc.player, mc.world, targetBlock);
            tier = BreakTiming.classify(delta, onGround).tier();
        }

        BreakCadenceController.Config cfg = new BreakCadenceController.Config(
            humanize.get(), 0, reactionDelay.get(), 0, interBlockPause.get(),
            TAP_SETTLE_TICKS, maxAirborneWait.get());

        // Airborne mining stays a last resort: we never force it here. The
        // controller's own max-airborne-wait timeout is the "eventually mine in
        // the air" fallback when the player cannot get back on the ground.
        boolean allowAirborneBreak = false;

        BreakAction action = cadence.tick(cfg, targetId, tier, onGround,
            allowAirborneBreak, blockJustBroke);
        switch (action) {
            case HOLD -> mineBlockHold(true);
            case WAIT -> mineBlockHold(false);
            case TAP -> tapOnce(targetBlock);
        }

        // Remember the current target's identity for next-tick break detection.
        if (targetBlock != null) {
            breakTargetId = targetBlock.asLong();
            breakTargetType = mc.world.getBlockState(targetBlock).getBlock();
        } else {
            breakTargetId = BreakCadenceController.NO_TARGET;
            breakTargetType = null;
        }
    }

    /**
     * Register exactly one left-click (one {@code doAttack}) at the target,
     * self-guarded by {@link #tapCooldown} so calling it every tick still yields at
     * most one human-paced tap per settle window. Does not hold the key, so no
     * release bookkeeping is needed.
     */
    private void tapOnce(BlockPos pos) {
        if (pos == null || mc.player == null || mc.world == null) return;
        if (tapCooldown > 0) return;
        KeyBinding attackKey = mc.options.attackKey;
        IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;
        accessor.setTimesPressed(accessor.getTimesPressed() + 1);
        tapCooldown = TAP_SETTLE_TICKS;
    }
```

- [ ] **Step 12: DRY the candidate break-ticks through `BreakTiming`**

Find (in `collectAimCandidates`):

```java
            int breakTicks = breakDelta >= 1f ? 1 : Math.min(MAX_BREAK_TICKS, (int) Math.ceil(1f / breakDelta));
```

Replace with:

```java
            int breakTicks = BreakTiming.classify(breakDelta, mc.player.isOnGround()).breakTicks();
```

- [ ] **Step 13: Build**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: `BUILD SUCCESSFUL`. All unit tests (including Tasks 1–2) pass; no compile errors; no unused-symbol failures (`mineBlockClick` is gone, `MAX_BREAK_TICKS` still used elsewhere).

- [ ] **Step 14: Manual verification (`runClient`)**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew runClient`
In a creative/survival test world with the module enabled and a pickaxe held:
- Mine **grass / a plant** (instant): confirm a single tap per block, brief pause between blocks — not a continuous hold.
- Mine **stone** (multi-tick): confirm a continuous hold until it breaks, then a pause.
- **Jump** while a stone target is in range: confirm it waits (does not start the slow airborne break) and resumes on landing; if kept airborne past `max-airborne-wait` it eventually breaks in the air.
- Toggle `mine-mode` to **Hold** and **Click**: confirm Hold holds, Click taps at a sane rate (not 20/s).

Note: `runClient` is interactive — the implementer confirms the four behaviors, then closes the client.

- [ ] **Step 15: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/MineMode.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): adaptive human-paced breaking (Adaptive default)

Route breaking through BreakTiming + BreakCadenceController: tap instant
blocks, hold multi-tick ones, reaction delay + inter-block pause, bounded
airborne wait. Hold/Click kept as manual overrides; Click now taps once
via tapOnce instead of clicking every tick.

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01ER2g4KSctBTKDRBCQ9CtzM"
```

---

### Task 4: Verify + tidy the `use-area` settings UI

The requested behavior (show `pos-1`/`pos-2` only when `use-area` is on, below the
toggle) is **already applied in the working tree**: `useArea` is declared first
(`defaultValue(true)`) and both `pos1`/`pos2` carry `.visible(useArea::get)`. This
task confirms it and fixes the over-indented `.visible(...)` lines from the manual
edit.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (the `sgArea` block)

- [ ] **Step 1: Confirm order + visibility**

Run: `grep -n -A6 'use-area\|pos-1\|pos-2' src/main/java/ru/smole/addon/feature/SuperMiner.java`
Expected: `use-area` block appears **before** `pos-1`/`pos-2`; both `pos-1` and
`pos-2` builders include `.visible(useArea::get)`. If not (e.g. the working-tree
edit was reverted), reorder so `useArea` is declared first and add
`.visible(useArea::get)` to each of `pos1`/`pos2`.

- [ ] **Step 2: Fix indentation of the `pos1` builder**

Find:

```java
    private final Setting<BlockPos> pos1 = sgArea.add(new BlockPosSetting.Builder()
        .name("pos-1")
        .description("First corner of the mining area.")
        .defaultValue(BlockPos.ORIGIN)
            .visible(useArea::get)
        .build()
    );
```

Replace with:

```java
    private final Setting<BlockPos> pos1 = sgArea.add(new BlockPosSetting.Builder()
        .name("pos-1")
        .description("First corner of the mining area.")
        .defaultValue(BlockPos.ORIGIN)
        .visible(useArea::get)
        .build()
    );
```

- [ ] **Step 3: Fix indentation of the `pos2` builder**

Find:

```java
    private final Setting<BlockPos> pos2 = sgArea.add(new BlockPosSetting.Builder()
        .name("pos-2")
        .description("Second corner of the mining area.")
        .defaultValue(BlockPos.ORIGIN)
            .visible(useArea::get)
        .build()
    );
```

Replace with:

```java
    private final Setting<BlockPos> pos2 = sgArea.add(new BlockPosSetting.Builder()
        .name("pos-2")
        .description("Second corner of the mining area.")
        .defaultValue(BlockPos.ORIGIN)
        .visible(useArea::get)
        .build()
    );
```

- [ ] **Step 4: Build to confirm nothing broke**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit (only if Step 1 required changes or Steps 2–3 changed anything)**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "style(superminer): tidy use-area pos1/pos2 visibility gating

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01ER2g4KSctBTKDRBCQ9CtzM"
```

If `git status` shows no change after Steps 2–3 (already clean), skip the commit.

---

## Self-Review

**1. Spec coverage:**
- Vanilla timing kept (no force-break) → Global Constraints + Task 3 uses only the attack key. ✓
- `BreakTiming` classifier (tier + ticks, airborne reconstruction) → Task 1. ✓
- Three tiers = user's instant / instant-in-air / not-instant → Task 1 tests cover all three plus airborne. ✓
- `BreakCadenceController` (reaction delay, tap-vs-hold, inter-block pause, airborne last-resort, injected Random) → Task 2. ✓
- `Adaptive` default + `Hold`/`Click` overrides; Click fixed to single tap → Task 3 Steps 1, 5, 10, 11. ✓
- `sgHumanize` group + locked defaults (reaction 0–3, pause 0–4, airborne-wait 12, tapSettle 5, humanize on) → Task 3 Step 5. ✓
- Block-broke poll ("observe, don't assume") → Task 3 Step 11 (`blockJustBroke`). ✓
- Airborne last-resort via timeout → Task 2 (`AIRBORNE_WAIT` → HOLD) + Task 3 (`allowAirborneBreak=false`, comment). ✓
- DRY `breakTicks` through `BreakTiming` → Task 3 Step 12. ✓
- `use-area` UI (already applied) → Task 4 verify + tidy. ✓

**2. Placeholder scan:** No TBD/TODO; every code step shows complete code; every command has expected output. ✓

**3. Type consistency:** `BreakTiming.classify` returns `Result(tier, breakTicks)` — used as `.tier()` (Task 3 Step 11) and `.breakTicks()` (Task 3 Step 12). `BreakCadenceController.tick(Config, long, BreakTier, boolean, boolean, boolean)` and `NO_TARGET` — call site in Task 3 Step 11 matches. `Config(humanize, reactionMin, reactionMax, pauseMin, pauseMax, tapSettle, maxAirborneWait)` — constructed identically in the test helper (Task 2) and Task 3 Step 11 (`0, reactionDelay.get(), 0, interBlockPause.get(), TAP_SETTLE_TICKS, maxAirborneWait.get()`). `TAP_SETTLE_TICKS == 5 == cfg tapSettleTicks` in tests. `BreakAction { HOLD, TAP, WAIT }` — switch arms in Task 3 Step 11 match. ✓

No issues found.
