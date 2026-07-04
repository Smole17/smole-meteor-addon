# SuperMiner Fast Reposition + Snappier Rotation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make SuperMiner reposition instantly on trivial terrain (flat step / single-block descent) with the pathfinder ON, and make block-to-block head rotation noticeably faster while staying smooth.

**Architecture:** Add a synchronous "direct reposition" fast-path in `handlePathfinding` that walks straight to a close, flat-or-single-step stand spot via the existing `moveToward` simple-movement mover, skipping the off-thread stand-spot search + A* + `pathCooldown` round-trip. Gate logic is extracted to a pure, unit-testable `DirectRepositionPolicy` (mirroring `MineVsWalkPolicy`/`DigDownPolicy`); the world-dependent corridor check stays in `SuperMiner`. Rotation speed-up is default-value changes only (curve/algorithm untouched).

**Tech Stack:** Java 17 (compile with JDK 21 — default JDK breaks Lombok), Fabric/Meteor Client addon, JUnit 5.

## Global Constraints

- **Build/test with JDK 21.** Use: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`. The default JDK breaks Lombok annotation processing.
- **Pure helpers stay Minecraft-free.** `DirectRepositionPolicy` must not import any `net.minecraft.*` type, so it is unit-testable without a world (same rule as `MineVsWalkPolicy`, `DigDownPolicy`).
- **Test packages mirror `src/main/java`** under `src/test/java`. JUnit 5 (`org.junit.jupiter`).
- **Follow existing style:** `MovementHelper` is referenced by fully-qualified name in `SuperMiner` (no import line); keep that convention.
- **Only touch the files named in each task.** The working tree already has unrelated uncommitted changes (SuperMiner.java, EaseRotation.java, RotationController.java, deleted pattern files); do not stage or revert those — `git add` only the exact paths listed per task.

---

### Task 1: `DirectRepositionPolicy` pure gate + unit test

The trivial-terrain predicate: is the stand spot one flat step away or a single
block up/down, and within the horizontal gate? Pure so it is tested without a
world.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/DirectRepositionPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/DirectRepositionPolicyTest.java`

**Interfaces:**
- Consumes: nothing (leaf helper).
- Produces: `DirectRepositionPolicy.isTrivial(int playerY, int spotY, double horizontalDistSq, double maxHorizontalSq) -> boolean`. Returns true iff `abs(spotY - playerY) <= 1` and `horizontalDistSq <= maxHorizontalSq`. Consumed by `SuperMiner.tryDirectReposition` in Task 2.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/DirectRepositionPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectRepositionPolicyTest {

    // Fast-path horizontal gate used by SuperMiner: 3 blocks, squared = 9.0.
    private static final double MAX_SQ = 9.0;

    @Test
    void flat_close_spot_is_trivial() {
        // Same Y, 2 blocks away (distSq 4) -> a plain forward step.
        assertTrue(DirectRepositionPolicy.isTrivial(64, 64, 4.0, MAX_SQ));
    }

    @Test
    void single_step_down_is_trivial() {
        assertTrue(DirectRepositionPolicy.isTrivial(64, 63, 2.0, MAX_SQ));
    }

    @Test
    void single_step_up_is_trivial() {
        assertTrue(DirectRepositionPolicy.isTrivial(64, 65, 2.0, MAX_SQ));
    }

    @Test
    void two_block_drop_is_not_trivial() {
        // A 2-block descent is a real navigation decision -> defer to A*.
        assertFalse(DirectRepositionPolicy.isTrivial(64, 62, 1.0, MAX_SQ));
    }

    @Test
    void two_block_climb_is_not_trivial() {
        assertFalse(DirectRepositionPolicy.isTrivial(64, 66, 1.0, MAX_SQ));
    }

    @Test
    void beyond_horizontal_gate_is_not_trivial() {
        // Flat but 4 blocks away (distSq 16 > 9): too far for a straight micro-walk.
        assertFalse(DirectRepositionPolicy.isTrivial(64, 64, 16.0, MAX_SQ));
    }

    @Test
    void on_the_gate_boundary_is_trivial() {
        assertTrue(DirectRepositionPolicy.isTrivial(64, 64, 9.0, MAX_SQ));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*DirectRepositionPolicyTest"`
Expected: FAIL — compilation error, `DirectRepositionPolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/DirectRepositionPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Whether a reposition is trivial enough to walk straight to this tick instead
 * of running the off-thread stand-spot search + A*: the stand spot is at most a
 * single block up or down from the feet and within the horizontal fast-path
 * gate. A 2+ block climb/drop or a far spot is a real navigation decision and is
 * left to the pathfinder.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes (mirrors
 * {@link MineVsWalkPolicy} / {@link DigDownPolicy}). The straight-corridor
 * walkability check that complements this gate needs the world and stays in
 * {@code SuperMiner}.
 */
public final class DirectRepositionPolicy {

    private DirectRepositionPolicy() {}

    /**
     * @param playerY         feet Y of the player
     * @param spotY           feet Y of the resolved stand spot
     * @param horizontalDistSq squared horizontal distance player->spot (block
     *                         centres)
     * @param maxHorizontalSq  squared horizontal fast-path gate
     * @return true to take the instant straight-walk fast-path
     */
    public static boolean isTrivial(int playerY, int spotY,
                                    double horizontalDistSq, double maxHorizontalSq) {
        if (Math.abs(spotY - playerY) > 1) return false;
        return horizontalDistSq <= maxHorizontalSq;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*DirectRepositionPolicyTest"`
Expected: PASS (7 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/DirectRepositionPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/DirectRepositionPolicyTest.java
git commit -m "feat(superminer): DirectRepositionPolicy trivial-terrain gate

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_013fZYMhudGa3yY72RzSC2nj"
```

---

### Task 2: Wire the synchronous fast-path into `handlePathfinding`

Add `tryDirectReposition` + `directCorridorClear` to `SuperMiner`, call the
fast-path early in `handlePathfinding`, and trim the success `pathCooldown`.
World-dependent, so verified by build + green suite + in-game (no unit test).

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`
  - add the `DIRECT_REPOSITION_MAX*` constants near the other pathfinding constants (~line 99),
  - add `tryDirectReposition` + `directCorridorClear` methods (after `handlePathfinding`, ~line 2032),
  - insert the fast-path call in `handlePathfinding` (~line 1976, after the `blocksWithinMiningDist` block, before the `pathCooldown` gate),
  - change `pathCooldown = 5;` to `pathCooldown = 3;` in `applyPathResult` (~line 2106).

**Interfaces:**
- Consumes: `DirectRepositionPolicy.isTrivial(int, int, double, double)` (Task 1);
  existing `miningSpotFor(BlockPos) -> BlockPos`, `moveToward(BlockPos) -> void`,
  `pathExecutor` (`isActive()`, `stop()`, `releaseAllKeys()`),
  `ru.smole.addon.pathfinder.MovementHelper.canWalkThrough(World, BlockPos) -> boolean`,
  the `state` field and `MinerState.WALKING`, and the `range`/`lastPathTarget` fields.
- Produces: `tryDirectReposition(BlockPos) -> boolean` (true = movement handled this tick, caller returns).

- [ ] **Step 1: Add the fast-path distance constants**

In `src/main/java/ru/smole/addon/feature/SuperMiner.java`, immediately after the
`EMPTY_SCAN_INTERVAL` constant (currently ~line 103), add:

```java
    // Direct-reposition fast-path: when the stand spot is a flat step / single
    // block up-down and within this horizontal gate, walk straight there this
    // tick instead of the off-thread stand-spot search + A*. See
    // tryDirectReposition / DirectRepositionPolicy.
    private static final double DIRECT_REPOSITION_MAX = 3.0;
    private static final double DIRECT_REPOSITION_MAX_SQ =
        DIRECT_REPOSITION_MAX * DIRECT_REPOSITION_MAX;
```

- [ ] **Step 2: Insert the fast-path call in `handlePathfinding`**

Find this block in `handlePathfinding` (currently ~lines 1973-1985):

```java
        } else {
            initialBlocksInRange = 0;
        }

        // Cooldown between path calculations
        if (pathCooldown > 0) {
```

Insert the fast-path call between them so it reads:

```java
        } else {
            initialBlocksInRange = 0;
        }

        // Trivial reposition on simple terrain: walk straight there this tick,
        // skipping the off-thread route round-trip + pathCooldown that make a
        // one-step hop feel sluggish. Far / obstructed / steep targets fall
        // through to the A* path below unchanged.
        if (tryDirectReposition(target)) return;

        // Cooldown between path calculations
        if (pathCooldown > 0) {
```

- [ ] **Step 3: Add the `tryDirectReposition` and `directCorridorClear` methods**

Immediately after the closing brace of `handlePathfinding` (currently ~line 2032,
before `private void calculatePath`), add:

```java
    /**
     * Instant reposition on trivial terrain. When the stand spot for
     * {@code target} is one flat step away or a single block up/down and the
     * straight corridor to it is clear, walk there this tick with simple
     * movement — skipping the off-thread stand-spot search, A*, and pathCooldown
     * that make a one-step hop feel sluggish. Only fires while WALKING (the
     * RETURNING target is a raw stand position, not a block to find a spot for).
     * Returns true when it drove movement this tick (caller returns); false to
     * fall through to the normal off-thread pathfinding.
     */
    private boolean tryDirectReposition(BlockPos target) {
        if (mc.player == null || mc.world == null) return false;
        if (state != MinerState.WALKING) return false;

        // Cheap pre-gate on the TARGET so we never run the (main-thread)
        // stand-spot search for a far cluster just to reject it — that is the
        // cost the off-thread route computation exists to avoid.
        double tdx = target.getX() + 0.5 - mc.player.getX();
        double tdz = target.getZ() + 0.5 - mc.player.getZ();
        double preGate = range.get() + 2.0;
        if (tdx * tdx + tdz * tdz > preGate * preGate) return false;

        BlockPos spot = miningSpotFor(target);
        if (spot == null) return false;

        BlockPos playerPos = mc.player.getBlockPos();
        double sdx = spot.getX() + 0.5 - mc.player.getX();
        double sdz = spot.getZ() + 0.5 - mc.player.getZ();
        double spotHorizSq = sdx * sdx + sdz * sdz;
        if (!DirectRepositionPolicy.isTrivial(playerPos.getY(), spot.getY(),
                spotHorizSq, DIRECT_REPOSITION_MAX_SQ)) {
            return false;
        }

        if (!directCorridorClear(playerPos, spot)) return false;

        // Trivial hop: drop any A* follow and walk straight there this tick.
        if (pathExecutor != null && pathExecutor.isActive()) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }
        // Don't let a later genuine recompute be suppressed as "same target".
        lastPathTarget = null;
        moveToward(spot);
        return true;
    }

    /**
     * Whether the straight horizontal line from {@code from} to {@code to} is
     * walkable: every sampled intermediate column has passable body space (feet
     * and head) at the higher of the two feet levels, where the body actually
     * passes before any single-block drop. Conservative — any blocked column
     * returns false so the caller falls back to A*.
     */
    private boolean directCorridorClear(BlockPos from, BlockPos to) {
        if (mc.world == null) return false;
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        if (steps == 0) return true; // same column
        int bodyY = Math.max(from.getY(), to.getY());
        for (int i = 1; i <= steps; i++) {
            int cx = from.getX() + Math.round((float) dx * i / steps);
            int cz = from.getZ() + Math.round((float) dz * i / steps);
            BlockPos feet = new BlockPos(cx, bodyY, cz);
            if (!ru.smole.addon.pathfinder.MovementHelper.canWalkThrough(mc.world, feet)) return false;
            if (!ru.smole.addon.pathfinder.MovementHelper.canWalkThrough(mc.world, feet.up())) return false;
        }
        return true;
    }
```

- [ ] **Step 4: Trim the success cooldown in `applyPathResult`**

In `applyPathResult`, find (currently ~line 2106):

```java
            pathFailures = 0;
            pathCooldown = 5;
```

Change to:

```java
            pathFailures = 0;
            pathCooldown = 3;
```

Leave the failure-path `pathCooldown = 10;` lines unchanged.

- [ ] **Step 5: Build and run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL — compiles (new methods resolve, `MinerState.WALKING`,
`range`, `lastPathTarget`, `miningSpotFor`, `moveToward`, `pathExecutor`,
`MovementHelper.canWalkThrough` all in scope) and every existing test still passes.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "perf(superminer): instant straight-walk reposition on flat / 1-block terrain

Skip the off-thread stand-spot search + A* + pathCooldown when the stand spot is
a flat step or single block up/down with a clear corridor; walk straight there
via moveToward this tick. Far/obstructed/steep targets still route through A*.
Success pathCooldown 5->3.

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_013fZYMhudGa3yY72RzSC2nj"
```

---

### Task 3: Snappier rotation defaults (Part B)

Change three `Rotation` setting defaults so block-to-block aiming is noticeably
faster while keeping the ease curve. Existing rotation tests construct their
inputs explicitly and do not read these defaults, so they are the regression gate.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`
  (`transition-time` ~line 264, `transition-time-random` ~line 273,
  `max-turn-speed` ~line 282)

**Interfaces:**
- Consumes: nothing new.
- Produces: nothing new (default-value change; `scheduleTransition` already reads
  these settings via `EaseRotation.buildHop`).

- [ ] **Step 1: Lower the `transition-time` default**

Find the `transition-time` builder (the `IntSetting` whose `.name("transition-time")`
is at ~line 262). Its default line reads:

```java
        .name("transition-time")
        .description("Base milliseconds to ease the head to the next block (scaled by turn distance).")
        .defaultValue(250)
```

Change `.defaultValue(250)` there to:

```java
        .defaultValue(150)
```

- [ ] **Step 2: Lower the `transition-time-random` default**

Find the `transition-time-random` builder (`.name("transition-time-random")` at
~line 271). Its default line reads:

```java
        .name("transition-time-random")
        .description("Extra random milliseconds added to the transition time, per block (0..N).")
        .defaultValue(250)
```

Change that `.defaultValue(250)` to:

```java
        .defaultValue(120)
```

- [ ] **Step 3: Raise the `max-turn-speed` default**

Find the `max-turn-speed` builder (`.name("max-turn-speed")` at ~line 280). Its
default line reads:

```java
        .defaultValue(240.0)
```

Change it to:

```java
        .defaultValue(320.0)
```

- [ ] **Step 4: Build and run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL — compiles and all existing tests
(`EaseRotationTest`, `RotationControllerTest`, etc.) still pass.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): snappier block rotation defaults

transition-time 250->150ms, transition-time-random 250->120ms,
max-turn-speed 240->320deg/s. Ease curve and small-turn softness unchanged.

Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_013fZYMhudGa3yY72RzSC2nj"
```

---

## In-game verification (after all tasks)

Not a unit-testable surface — verify manually with the pathfinder ON
(`use-pathfinder` + `auto-walk`):

1. **Flat corridor:** mine along flat ground. The miner must start the forward
   reposition step in the same tick it decides to move — no multi-tick "thinking"
   stall between clearing reachable blocks and walking to the next spot.
2. **Single-block descent (layer mining):** the step down to the next spot is
   immediate, not delayed by the off-thread route.
3. **Far / walled target:** confirm the fast-path declines and A* still routes
   normally (walk to a cluster across a gap or behind a wall).
4. **Rotation:** block-to-block aiming is visibly quicker but still eases in from
   rest (no robotic snap on the first frame).

## Self-review notes

- **Spec coverage:** Part A fast-path → Tasks 1-2; `pathCooldown` trim → Task 2
  Step 4; `DirectRepositionPolicy` pure helper + test → Task 1; Part B rotation
  defaults → Task 3; unit + build verification per task; in-game section covers
  the manual checks. `WALK_TARGET_CACHE_TICKS` and reaction cadence are
  explicitly out of scope in the spec — no task, intentionally.
- **Type consistency:** `isTrivial(int, int, double, double)` signature is
  identical in Task 1 (definition) and Task 2 (call site);
  `MovementHelper.canWalkThrough(World, BlockPos)` matches the existing overload.
- **No placeholders:** every code step shows the full code; every run step shows
  the exact command + expected result.
