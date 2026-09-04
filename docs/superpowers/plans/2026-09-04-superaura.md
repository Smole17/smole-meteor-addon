# SuperAura Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `super-aura` Meteor module that grinds mobs inside a bounded area with the pathfinder, a driven (not snapped) head, a cone-gated attack, and the same failsafe / notification / session / diagnostics stack SuperMiner has.

**Architecture:** New package `ru.smole.addon.feature.superaura` (pure, unit-tested policies) plus `ru.smole.addon.feature.superaura.runtime` (everything touching Minecraft). Neutral code is reused, not forked: `pathfinder/*`, `superminer/failsafe/*`, `superminer/notify/*`, and the pure rotation/walk policies. Exactly three edits land in existing code.

**Tech Stack:** Java 25, Fabric loader 0.19.3, Minecraft 26.2 (official names, no remap), meteor-client 26.2-SNAPSHOT, JUnit Jupiter 5.10.2, Gradle.

**Spec:** `docs/superpowers/specs/2026-09-04-superaura-design.md`

## Global Constraints

- **Pure policy classes carry no Minecraft types.** Everything in `feature/superaura/` (not `runtime/`) imports only `java.*`. This is the tested surface; it matches every `*Policy` in `feature/superminer/`.
- **SuperMiner is not refactored.** The only edits to existing code are Task 9 (`ServerAim` owner token + its call sites), Task 10 (`SessionLimiter.Limits`), and Task 21 (module registration + mutual exclusion). Nothing in `superminer/runtime` changes shape.
- **The hit ships after the rotation**, from `SendMovementPacketsEvent.Post`, never from `TickEvent.Pre`. See `SuperMiner:494`.
- **Test naming is prose_with_underscores**, matching `BreakAimConePolicyTest`. Package-private test classes, `org.junit.jupiter.api.Test`.
- **Build/test commands:** `./gradlew test --tests "ru.smole.addon.feature.superaura.*"` for the policy suite, `./gradlew build` for the whole thing.
- **Constants that the tuning pass will move** live in their policy as `public static final`, never inline: `REPATH_DIST = 3.0`, `REPATH_MIN_TICKS = 20`, `EXCLUDE_MS = 30_000`, `MAX_PATH_FAILURES = 3`, `NO_DAMAGE_MS = 8_000`, `LEASH_MARGIN = 8.0`, `MAX_JITTER_TICKS = 3`.
- **Commit after every task**, with the `feat(superaura):` / `refactor(superminer):` prefix used below.

---

## File Structure

| File | Responsibility |
|---|---|
| `feature/superaura/AuraState.java` | the four states |
| `feature/superaura/TargetStickinessPolicy.java` | when a held target is dropped, and why |
| `feature/superaura/TargetExclusionPolicy.java` | per-entity ban book: path failures, no-damage stalls |
| `feature/superaura/LeashPolicy.java` | distance outside the area box; the leash test |
| `feature/superaura/AimPointPolicy.java` | a point on a moving AABB, clamped to reach |
| `feature/superaura/RepathPolicy.java` | when A* may be re-issued for a moving target |
| `feature/superaura/AttackPacePolicy.java` | the three pace modes plus hit jitter |
| `feature/superaura/CritWindowPolicy.java` | jump / wait-for-fall / attack-now |
| `feature/superaura/WeaponChoicePolicy.java` | which slot to hold, given each slot's damage |
| `feature/superaura/runtime/AuraSettings.java` | every setting, one object |
| `feature/superaura/runtime/HuntArea.java` | the box; delegates its maths to `LeashPolicy` |
| `feature/superaura/runtime/EntityScanner.java` | candidate filter over `TargetUtils` |
| `feature/superaura/runtime/AuraTargetSelector.java` | sticky pick, exclusions, leash |
| `feature/superaura/runtime/AuraHead.java` | aim point → ease-hop or slew → GCD → `ServerAim` |
| `feature/superaura/runtime/AttackDriver.java` | gates, pace, crits, weapon swap, the hit |
| `feature/superaura/runtime/AuraWalker.java` | direct steering toward a `Vec3` |
| `feature/superaura/runtime/AuraPathPilot.java` | A* to a moving target, throttled |
| `feature/superaura/runtime/AuraDiagnostics.java` | counters and the periodic log dump |
| `feature/superaura/runtime/AuraNotifications.java` | glue over `superminer/notify/*` |
| `feature/superaura/runtime/AuraStateMachine.java` | tick order, state transitions |
| `feature/superaura/runtime/AuraRenderer.java` | target box, aim point, area, path |
| `feature/SuperAura.java` | the module: events, wiring, mutual exclusion |

---

### Task 1: `AuraState` and `TargetStickinessPolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/AuraState.java`
- Create: `src/main/java/ru/smole/addon/feature/superaura/TargetStickinessPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superaura/TargetStickinessPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `enum AuraState { IDLE, HUNTING, FIGHTING, RETURNING }`; `TargetStickinessPolicy.Drop` with values `NONE, DEAD, EXCLUDED, LEASHED, OUT_OF_AREA`; `static Drop evaluate(boolean alive, boolean excluded, boolean withinLeash, boolean inArea)`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superaura/TargetStickinessPolicyTest.java`:

```java
package ru.smole.addon.feature.superaura;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TargetStickinessPolicyTest {

    @Test
    void a_healthy_reachable_target_inside_the_area_is_kept() {
        assertEquals(TargetStickinessPolicy.Drop.NONE,
            TargetStickinessPolicy.evaluate(true, false, true, true));
    }

    @Test
    void death_drops_the_target() {
        assertEquals(TargetStickinessPolicy.Drop.DEAD,
            TargetStickinessPolicy.evaluate(false, false, true, true));
    }

    @Test
    void exclusion_drops_the_target() {
        assertEquals(TargetStickinessPolicy.Drop.EXCLUDED,
            TargetStickinessPolicy.evaluate(true, true, true, true));
    }

    @Test
    void the_leash_drops_the_target() {
        assertEquals(TargetStickinessPolicy.Drop.LEASHED,
            TargetStickinessPolicy.evaluate(true, false, false, true));
    }

    @Test
    void leaving_the_area_drops_the_target() {
        assertEquals(TargetStickinessPolicy.Drop.OUT_OF_AREA,
            TargetStickinessPolicy.evaluate(true, false, true, false));
    }

    @Test
    void death_is_reported_ahead_of_every_other_reason() {
        // A dead mob that is also excluded and outside the area is reported DEAD:
        // the diagnostics count is meant to say why the bot moved on, and "it died"
        // is the answer that matters. Ordering here is the contract, not an accident.
        assertEquals(TargetStickinessPolicy.Drop.DEAD,
            TargetStickinessPolicy.evaluate(false, true, false, false));
    }

    @Test
    void exclusion_outranks_the_leash_and_the_area() {
        assertEquals(TargetStickinessPolicy.Drop.EXCLUDED,
            TargetStickinessPolicy.evaluate(true, true, false, false));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.TargetStickinessPolicyTest"`
Expected: FAIL — compilation error, `TargetStickinessPolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

`src/main/java/ru/smole/addon/feature/superaura/AuraState.java`:

```java
package ru.smole.addon.feature.superaura;

/** What the aura is doing this tick. See {@code AuraStateMachine}. */
public enum AuraState {
    /** No target worth having. */
    IDLE,
    /** A target is chosen and the body is closing on it. */
    HUNTING,
    /** The target is in reach and the hits are going out. */
    FIGHTING,
    /** The body is outside the hunt area and is walking back. Outranks the rest. */
    RETURNING
}
```

`src/main/java/ru/smole/addon/feature/superaura/TargetStickinessPolicy.java`:

```java
package ru.smole.addon.feature.superaura;

/**
 * Whether the selector keeps the target it already has.
 *
 * <p>Sticky by default: a target is held until one of four conditions breaks, and
 * the broken one is named so the diagnostics can say why the bot moved on. The
 * order is the contract — death first, because "it died" is the answer that
 * matters when several reasons are true at once.
 */
public final class TargetStickinessPolicy {

    public enum Drop { NONE, DEAD, EXCLUDED, LEASHED, OUT_OF_AREA }

    private TargetStickinessPolicy() {}

    public static Drop evaluate(boolean alive, boolean excluded,
                                boolean withinLeash, boolean inArea) {
        if (!alive) return Drop.DEAD;
        if (excluded) return Drop.EXCLUDED;
        if (!withinLeash) return Drop.LEASHED;
        if (!inArea) return Drop.OUT_OF_AREA;
        return Drop.NONE;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.TargetStickinessPolicyTest"`
Expected: PASS, 7 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/AuraState.java \
        src/main/java/ru/smole/addon/feature/superaura/TargetStickinessPolicy.java \
        src/test/java/ru/smole/addon/feature/superaura/TargetStickinessPolicyTest.java
git commit -m "feat(superaura): the four states, and the named reason a target is dropped"
```

---

### Task 2: `TargetExclusionPolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/TargetExclusionPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superaura/TargetExclusionPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `TargetExclusionPolicy` (stateful, entity ids are `int`) with `MAX_PATH_FAILURES = 3`, `NO_DAMAGE_MS = 8_000L`, `EXCLUDE_MS = 30_000L`; methods `void onPathFailure(int id, long nowMs)`, `void onPathSuccess(int id)`, `void onHealthSample(int id, float health, long nowMs)`, `boolean excluded(int id, long nowMs)`, `void forget(int id)`, `void tick(long nowMs)`, `void reset()`, `int size()`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superaura/TargetExclusionPolicyTest.java`:

```java
package ru.smole.addon.feature.superaura;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TargetExclusionPolicyTest {

    private static final int ID = 42;

    @Test
    void an_unknown_target_is_not_excluded() {
        assertFalse(new TargetExclusionPolicy().excluded(ID, 0L));
    }

    @Test
    void three_consecutive_path_failures_exclude_it() {
        TargetExclusionPolicy p = new TargetExclusionPolicy();
        p.onPathFailure(ID, 1000L);
        p.onPathFailure(ID, 1100L);
        assertFalse(p.excluded(ID, 1100L));
        p.onPathFailure(ID, 1200L);
        assertTrue(p.excluded(ID, 1200L));
    }

    @Test
    void a_success_clears_the_failure_run() {
        TargetExclusionPolicy p = new TargetExclusionPolicy();
        p.onPathFailure(ID, 1000L);
        p.onPathFailure(ID, 1100L);
        p.onPathSuccess(ID);
        p.onPathFailure(ID, 1200L);
        assertFalse(p.excluded(ID, 1200L), "the run restarted, so two is not three");
    }

    @Test
    void the_ban_expires() {
        TargetExclusionPolicy p = new TargetExclusionPolicy();
        p.onPathFailure(ID, 0L);
        p.onPathFailure(ID, 0L);
        p.onPathFailure(ID, 0L);
        assertTrue(p.excluded(ID, TargetExclusionPolicy.EXCLUDE_MS - 1));
        assertFalse(p.excluded(ID, TargetExclusionPolicy.EXCLUDE_MS));
    }

    @Test
    void eight_seconds_of_hitting_with_no_health_drop_excludes_it() {
        TargetExclusionPolicy p = new TargetExclusionPolicy();
        p.onHealthSample(ID, 20f, 0L);
        p.onHealthSample(ID, 20f, TargetExclusionPolicy.NO_DAMAGE_MS - 1);
        assertFalse(p.excluded(ID, TargetExclusionPolicy.NO_DAMAGE_MS - 1));
        p.onHealthSample(ID, 20f, TargetExclusionPolicy.NO_DAMAGE_MS);
        assertTrue(p.excluded(ID, TargetExclusionPolicy.NO_DAMAGE_MS));
    }

    @Test
    void a_health_drop_restarts_the_no_damage_clock() {
        TargetExclusionPolicy p = new TargetExclusionPolicy();
        p.onHealthSample(ID, 20f, 0L);
        p.onHealthSample(ID, 19f, 5000L);
        p.onHealthSample(ID, 19f, 12_000L);
        assertFalse(p.excluded(ID, 12_000L), "7s since the last damage, not 12");
        p.onHealthSample(ID, 19f, 13_000L);
        assertTrue(p.excluded(ID, 13_000L));
    }

    @Test
    void healing_is_not_damage_and_does_not_restart_the_clock() {
        // A regenerating mob that we never actually hurt is exactly the case this
        // exclusion exists for. Rising health must not read as progress.
        TargetExclusionPolicy p = new TargetExclusionPolicy();
        p.onHealthSample(ID, 10f, 0L);
        p.onHealthSample(ID, 14f, 4000L);
        p.onHealthSample(ID, 20f, TargetExclusionPolicy.NO_DAMAGE_MS);
        assertTrue(p.excluded(ID, TargetExclusionPolicy.NO_DAMAGE_MS));
    }

    @Test
    void targets_are_tracked_apart() {
        TargetExclusionPolicy p = new TargetExclusionPolicy();
        p.onPathFailure(1, 0L);
        p.onPathFailure(1, 0L);
        p.onPathFailure(1, 0L);
        assertTrue(p.excluded(1, 0L));
        assertFalse(p.excluded(2, 0L));
    }

    @Test
    void tick_drops_entries_whose_ban_has_run_out() {
        TargetExclusionPolicy p = new TargetExclusionPolicy();
        p.onPathFailure(ID, 0L);
        p.onPathFailure(ID, 0L);
        p.onPathFailure(ID, 0L);
        assertEquals(1, p.size());
        p.tick(TargetExclusionPolicy.EXCLUDE_MS + 1);
        assertEquals(0, p.size(), "an expired ban must not leak an entry per mob forever");
    }

    @Test
    void reset_empties_the_book() {
        TargetExclusionPolicy p = new TargetExclusionPolicy();
        p.onPathFailure(ID, 0L);
        p.reset();
        assertEquals(0, p.size());
        assertFalse(p.excluded(ID, 0L));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.TargetExclusionPolicyTest"`
Expected: FAIL — `TargetExclusionPolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

`src/main/java/ru/smole/addon/feature/superaura/TargetExclusionPolicy.java`:

```java
package ru.smole.addon.feature.superaura;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * The ban book: which targets the selector must stop choosing, and until when.
 *
 * <p>Two ways in. Three consecutive pathfinding failures means the body cannot get
 * there — a mob across a ravine, or behind a wall the pathfinder will not open.
 * Eight seconds of fighting with no drop in its health means the hits are not
 * landing — a mob in water below us, one an anticheat is refusing the swings on,
 * or one that heals as fast as we hit. SuperMiner closed the same hole for blocks
 * with {@code excludeStuck}; without it the bot latches on forever.
 *
 * <p>Entity ids are {@code int} deliberately: this class stays free of Minecraft
 * types so it can be unit-tested, and {@code Entity.getId()} is what the caller
 * passes.
 */
public final class TargetExclusionPolicy {

    /** Matches {@code PathPilot.MAX_PATH_FAILURES}, so both give up at the same count. */
    public static final int MAX_PATH_FAILURES = 3;

    /** Fighting this long with no health drop means the hits are not landing. */
    public static final long NO_DAMAGE_MS = 8_000L;

    /** How long a ban stands. Long enough to move on, short enough to come back. */
    public static final long EXCLUDE_MS = 30_000L;

    private static final class Entry {
        int pathFailures;
        float lastHealth = Float.NaN;
        long lastDropMs;
        boolean healthSeen;
        long bannedUntilMs = Long.MIN_VALUE;
    }

    private final Map<Integer, Entry> book = new HashMap<>();

    public void onPathFailure(int id, long nowMs) {
        Entry e = book.computeIfAbsent(id, k -> new Entry());
        if (++e.pathFailures >= MAX_PATH_FAILURES) ban(e, nowMs);
    }

    public void onPathSuccess(int id) {
        Entry e = book.get(id);
        if (e != null) e.pathFailures = 0;
    }

    public void onHealthSample(int id, float health, long nowMs) {
        Entry e = book.computeIfAbsent(id, k -> new Entry());
        if (!e.healthSeen) {
            e.healthSeen = true;
            e.lastHealth = health;
            e.lastDropMs = nowMs;
            return;
        }
        // Only a DROP counts as progress. Healing is the very case this catches.
        if (health < e.lastHealth) e.lastDropMs = nowMs;
        e.lastHealth = health;
        if (nowMs - e.lastDropMs >= NO_DAMAGE_MS) ban(e, nowMs);
    }

    public boolean excluded(int id, long nowMs) {
        Entry e = book.get(id);
        return e != null && nowMs < e.bannedUntilMs;
    }

    public void forget(int id) {
        book.remove(id);
    }

    /** Sweep expired bans so the book does not grow one entry per mob ever seen. */
    public void tick(long nowMs) {
        Iterator<Map.Entry<Integer, Entry>> it = book.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (e.bannedUntilMs != Long.MIN_VALUE && nowMs >= e.bannedUntilMs) it.remove();
        }
    }

    public void reset() {
        book.clear();
    }

    public int size() {
        return book.size();
    }

    private void ban(Entry e, long nowMs) {
        e.bannedUntilMs = nowMs + EXCLUDE_MS;
        e.pathFailures = 0;
        e.healthSeen = false;
        e.lastDropMs = nowMs;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.TargetExclusionPolicyTest"`
Expected: PASS, 10 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/TargetExclusionPolicy.java \
        src/test/java/ru/smole/addon/feature/superaura/TargetExclusionPolicyTest.java
git commit -m "feat(superaura): ban targets the body cannot reach and hits do not hurt"
```

---

### Task 3: `LeashPolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/LeashPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superaura/LeashPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `LeashPolicy.MARGIN = 8.0`; `static double distanceOutside(double x, double y, double z, double minX, double minY, double minZ, double maxX, double maxY, double maxZ)`; `static boolean beyondLeash(double distanceOutside, double margin)`. Task 11's `HuntArea` delegates its maths here so the box arithmetic is tested without a client.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superaura/LeashPolicyTest.java`:

```java
package ru.smole.addon.feature.superaura;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeashPolicyTest {

    // A 10x10x10 box with its corner at the origin.
    private static double outside(double x, double y, double z) {
        return LeashPolicy.distanceOutside(x, y, z, 0, 0, 0, 10, 10, 10);
    }

    @Test
    void a_point_inside_the_box_is_zero_away_from_it() {
        assertEquals(0.0, outside(5, 5, 5), 1e-9);
        assertEquals(0.0, outside(0, 0, 0), 1e-9);
        assertEquals(0.0, outside(10, 10, 10), 1e-9);
    }

    @Test
    void a_point_off_one_face_is_its_distance_to_that_face() {
        assertEquals(3.0, outside(13, 5, 5), 1e-9);
        assertEquals(4.0, outside(5, -4, 5), 1e-9);
    }

    @Test
    void a_point_off_a_corner_is_the_diagonal() {
        assertEquals(5.0, outside(13, 5, 14), 1e-9);
    }

    @Test
    void the_leash_is_a_strict_margin() {
        assertFalse(LeashPolicy.beyondLeash(8.0, 8.0));
        assertTrue(LeashPolicy.beyondLeash(8.01, 8.0));
    }

    @Test
    void a_margin_of_zero_or_less_leashes_at_the_boundary() {
        assertFalse(LeashPolicy.beyondLeash(0.0, 0.0));
        assertTrue(LeashPolicy.beyondLeash(0.01, 0.0));
    }

    @Test
    void corners_given_in_either_order_describe_the_same_box() {
        assertEquals(LeashPolicy.distanceOutside(13, 5, 5, 0, 0, 0, 10, 10, 10),
                     LeashPolicy.distanceOutside(13, 5, 5, 10, 10, 10, 0, 0, 0), 1e-9);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.LeashPolicyTest"`
Expected: FAIL — `LeashPolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

`src/main/java/ru/smole/addon/feature/superaura/LeashPolicy.java`:

```java
package ru.smole.addon.feature.superaura;

/**
 * How far outside the hunt area something is, and when that is too far.
 *
 * <p>The leash is what stops a chase: a mob that keeps running pulls the bot with
 * it, and without a bound the grind ends up across the map. The margin is measured
 * from the box surface, not its centre, so the same number means the same thing
 * whatever size the area is.
 *
 * <p>{@code HuntArea} delegates here rather than doing the arithmetic itself —
 * that is what keeps the box maths testable without a client.
 */
public final class LeashPolicy {

    /** Blocks past the area boundary before a target is let go. */
    public static final double MARGIN = 8.0;

    private LeashPolicy() {}

    /** Zero inside the box; otherwise the euclidean distance to its surface. */
    public static double distanceOutside(double x, double y, double z,
                                         double minX, double minY, double minZ,
                                         double maxX, double maxY, double maxZ) {
        double loX = Math.min(minX, maxX), hiX = Math.max(minX, maxX);
        double loY = Math.min(minY, maxY), hiY = Math.max(minY, maxY);
        double loZ = Math.min(minZ, maxZ), hiZ = Math.max(minZ, maxZ);

        double dx = Math.max(0.0, Math.max(loX - x, x - hiX));
        double dy = Math.max(0.0, Math.max(loY - y, y - hiY));
        double dz = Math.max(0.0, Math.max(loZ - z, z - hiZ));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public static boolean beyondLeash(double distanceOutside, double margin) {
        return distanceOutside > margin;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.LeashPolicyTest"`
Expected: PASS, 6 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/LeashPolicy.java \
        src/test/java/ru/smole/addon/feature/superaura/LeashPolicyTest.java
git commit -m "feat(superaura): the leash — distance outside the box, measured from its surface"
```

---

### Task 4: `AimPointPolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/AimPointPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superaura/AimPointPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `AimPointPolicy.Point(double x, double y, double z)`; `static Point resolve(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double u, double v, double w)`; `static Point nearestOnBox(double eyeX, double eyeY, double eyeZ, double minX, ..., double maxZ)`; `static Point clampToReach(Point wanted, double eyeX, double eyeY, double eyeZ, double reach, double minX, ..., double maxZ)`; `static final double DEFAULT_V_LOW = 0.6`, `DEFAULT_V_HIGH = 0.8`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superaura/AimPointPolicyTest.java`:

```java
package ru.smole.addon.feature.superaura;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AimPointPolicyTest {

    // A 1x2x1 mob box standing at the origin — roughly a zombie.
    private static final double MINX = 0, MINY = 0, MINZ = 0;
    private static final double MAXX = 1, MAXY = 2, MAXZ = 1;

    private static AimPointPolicy.Point resolve(double u, double v, double w) {
        return AimPointPolicy.resolve(MINX, MINY, MINZ, MAXX, MAXY, MAXZ, u, v, w);
    }

    @Test
    void the_centre_is_half_way_along_every_axis() {
        AimPointPolicy.Point p = resolve(0.5, 0.5, 0.5);
        assertEquals(0.5, p.x(), 1e-9);
        assertEquals(1.0, p.y(), 1e-9);
        assertEquals(0.5, p.z(), 1e-9);
    }

    @Test
    void the_default_band_lands_on_the_upper_body() {
        AimPointPolicy.Point low = resolve(0.5, AimPointPolicy.DEFAULT_V_LOW, 0.5);
        AimPointPolicy.Point high = resolve(0.5, AimPointPolicy.DEFAULT_V_HIGH, 0.5);
        assertTrue(low.y() > 1.0, "above the waist of a 2-block mob");
        assertTrue(high.y() < 2.0, "below the very top of the hitbox");
    }

    @Test
    void the_point_rides_the_box_when_the_mob_moves() {
        // Same normalised coordinates against a box shifted 5 east: the point must
        // move with the body. This is the whole reason the aim is stored normalised.
        AimPointPolicy.Point here = resolve(0.25, 0.75, 0.5);
        AimPointPolicy.Point there = AimPointPolicy.resolve(5, 0, 0, 6, 2, 1, 0.25, 0.75, 0.5);
        assertEquals(here.x() + 5, there.x(), 1e-9);
        assertEquals(here.y(), there.y(), 1e-9);
        assertEquals(here.z(), there.z(), 1e-9);
    }

    @Test
    void normalised_coordinates_outside_the_unit_range_are_clamped_onto_the_box() {
        AimPointPolicy.Point p = resolve(-3, 9, 0.5);
        assertEquals(0.0, p.x(), 1e-9);
        assertEquals(2.0, p.y(), 1e-9);
    }

    @Test
    void a_degenerate_box_collapses_to_its_own_point_rather_than_producing_a_nan() {
        AimPointPolicy.Point p = AimPointPolicy.resolve(3, 3, 3, 3, 3, 3, 0.5, 0.5, 0.5);
        assertEquals(3.0, p.x(), 1e-9);
        assertEquals(3.0, p.y(), 1e-9);
        assertEquals(3.0, p.z(), 1e-9);
    }

    @Test
    void the_nearest_point_on_the_box_is_the_eye_clamped_into_it() {
        AimPointPolicy.Point p = AimPointPolicy.nearestOnBox(
            -4, 1, 0.5, MINX, MINY, MINZ, MAXX, MAXY, MAXZ);
        assertEquals(0.0, p.x(), 1e-9);
        assertEquals(1.0, p.y(), 1e-9);
        assertEquals(0.5, p.z(), 1e-9);
    }

    @Test
    void a_point_already_in_reach_is_left_alone() {
        AimPointPolicy.Point wanted = resolve(0.5, 0.7, 0.5);
        AimPointPolicy.Point got = AimPointPolicy.clampToReach(
            wanted, 0.5, 1.4, -1, 3.0, MINX, MINY, MINZ, MAXX, MAXY, MAXZ);
        assertEquals(wanted.x(), got.x(), 1e-9);
        assertEquals(wanted.y(), got.y(), 1e-9);
        assertEquals(wanted.z(), got.z(), 1e-9);
    }

    @Test
    void a_point_out_of_reach_is_pulled_to_the_nearest_spot_on_the_hitbox() {
        // Eye low and far east, aiming at the mob's head: the head is out of reach
        // while its near flank is not. The aim moves to the flank rather than
        // refusing the target outright.
        AimPointPolicy.Point head = resolve(0.5, 0.95, 0.5);
        AimPointPolicy.Point got = AimPointPolicy.clampToReach(
            head, 3.4, 0.2, 0.5, 3.0, MINX, MINY, MINZ, MAXX, MAXY, MAXZ);
        assertEquals(1.0, got.x(), 1e-9);
        assertEquals(0.2, got.y(), 1e-9);
        assertEquals(0.5, got.z(), 1e-9);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.AimPointPolicyTest"`
Expected: FAIL — `AimPointPolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

`src/main/java/ru/smole/addon/feature/superaura/AimPointPolicy.java`:

```java
package ru.smole.addon.feature.superaura;

/**
 * Where on a mob the head is pointed.
 *
 * <p>The point is stored as normalised hitbox coordinates and resolved against the
 * target's CURRENT box every tick, so it rides the body as the mob walks. Storing
 * an absolute position would mean re-choosing every tick; aiming at the centroid —
 * which is what every other aura in this addon does — puts the crosshair on a
 * mathematically perfect spot, every tick, forever, which is the single most
 * legible signature a bot has.
 *
 * <p>The default band is the upper body: people aim at the torso and head, not the
 * feet.
 */
public final class AimPointPolicy {

    public record Point(double x, double y, double z) {}

    /** The upper-body band the aim point is drawn from. */
    public static final double DEFAULT_V_LOW = 0.6;
    public static final double DEFAULT_V_HIGH = 0.8;

    private AimPointPolicy() {}

    /** Normalised {@code (u, v, w)} against the box, each clamped to {@code [0, 1]}. */
    public static Point resolve(double minX, double minY, double minZ,
                                double maxX, double maxY, double maxZ,
                                double u, double v, double w) {
        return new Point(
            lerp(minX, maxX, u),
            lerp(minY, maxY, v),
            lerp(minZ, maxZ, w));
    }

    /** The eye clamped into the box: the closest point of the hitbox to the eye. */
    public static Point nearestOnBox(double eyeX, double eyeY, double eyeZ,
                                     double minX, double minY, double minZ,
                                     double maxX, double maxY, double maxZ) {
        return new Point(
            clampBetween(eyeX, minX, maxX),
            clampBetween(eyeY, minY, maxY),
            clampBetween(eyeZ, minZ, maxZ));
    }

    /**
     * The wanted point if it is in reach; otherwise the nearest point on the box.
     *
     * <p>"Nearest point on the box" IS the nearest reachable spot, so this either
     * keeps the preferred aim or gives up the preference — it never invents a
     * position off the hitbox. If even the nearest point is out of reach the caller's
     * own range gate refuses the target; that is not this method's decision.
     */
    public static Point clampToReach(Point wanted,
                                     double eyeX, double eyeY, double eyeZ, double reach,
                                     double minX, double minY, double minZ,
                                     double maxX, double maxY, double maxZ) {
        double dx = wanted.x() - eyeX, dy = wanted.y() - eyeY, dz = wanted.z() - eyeZ;
        if (dx * dx + dy * dy + dz * dz <= reach * reach) return wanted;
        return nearestOnBox(eyeX, eyeY, eyeZ, minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static double lerp(double a, double b, double t) {
        double lo = Math.min(a, b), hi = Math.max(a, b);
        return lo + (hi - lo) * Math.clamp(t, 0.0, 1.0);
    }

    private static double clampBetween(double v, double a, double b) {
        return Math.clamp(v, Math.min(a, b), Math.max(a, b));
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.AimPointPolicyTest"`
Expected: PASS, 8 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/AimPointPolicy.java \
        src/test/java/ru/smole/addon/feature/superaura/AimPointPolicyTest.java
git commit -m "feat(superaura): an aim point that rides the hitbox instead of sitting at its centroid"
```

---

### Task 5: `RepathPolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/RepathPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superaura/RepathPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `RepathPolicy.REPATH_DIST = 3.0`, `REPATH_MIN_TICKS = 20`; `static boolean shouldRepath(boolean noActivePath, boolean pathBroken, double targetDriftBlocks, int ticksSinceIssued, double repathDist, int minTicks)`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superaura/RepathPolicyTest.java`:

```java
package ru.smole.addon.feature.superaura;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepathPolicyTest {

    private static final double D = RepathPolicy.REPATH_DIST;
    private static final int T = RepathPolicy.REPATH_MIN_TICKS;

    private static boolean repath(boolean noPath, boolean broken, double drift, int ticks) {
        return RepathPolicy.shouldRepath(noPath, broken, drift, ticks, D, T);
    }

    @Test
    void a_live_path_to_a_target_that_has_barely_moved_is_kept() {
        assertFalse(repath(false, false, 1.0, 5));
    }

    @Test
    void no_path_always_means_search() {
        assertTrue(repath(true, false, 0.0, 0));
    }

    @Test
    void a_broken_path_always_means_search() {
        assertTrue(repath(false, true, 0.0, 0));
    }

    @Test
    void a_target_that_has_run_past_the_band_is_repathed_at_once() {
        assertFalse(repath(false, false, D, 1), "the band edge is still inside it");
        assertTrue(repath(false, false, D + 0.01, 1));
    }

    @Test
    void a_stale_path_is_refreshed_even_if_the_target_has_not_moved() {
        assertFalse(repath(false, false, 0.0, T - 1));
        assertTrue(repath(false, false, 0.0, T));
    }

    @Test
    void the_throttle_holds_a_walking_mob_to_one_search_per_second() {
        // The load-bearing case. A mob drifting under the band must NOT produce a
        // search per tick — PathReuse.targetChanged would, because any difference at
        // all is a change, and a search longer than one tick could then never finish.
        int searches = 0;
        for (int tick = 0; tick < 100; tick++) {
            int sinceIssued = tick % T;
            if (repath(false, false, 0.4, sinceIssued)) searches++;
        }
        assertTrue(searches <= 5, "at most one per " + T + " ticks, got " + searches);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.RepathPolicyTest"`
Expected: FAIL — `RepathPolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

`src/main/java/ru/smole/addon/feature/superaura/RepathPolicy.java`:

```java
package ru.smole.addon.feature.superaura;

/**
 * When A* may be re-issued for a target that is walking away.
 *
 * <p>{@code PathReuse.targetChanged} is the rule for blocks: any difference from
 * the position the search was issued for is a change. For a moving mob that is
 * true on every single tick, so using it here would cancel and re-issue the search
 * every tick — and, as {@code PathReuse}'s own javadoc explains, a search that
 * takes longer than one tick could then never survive to feed the executor.
 *
 * <p>So: a distance band the target may wander inside, a staleness timer that
 * refreshes the route about once a second anyway, and the two unconditional cases —
 * no path, or a broken one.
 */
public final class RepathPolicy {

    /** Blocks the target may drift from the search origin before we re-issue. */
    public static final double REPATH_DIST = 3.0;

    /** Ticks between refreshes when nothing else has forced one. One second. */
    public static final int REPATH_MIN_TICKS = 20;

    private RepathPolicy() {}

    public static boolean shouldRepath(boolean noActivePath, boolean pathBroken,
                                       double targetDriftBlocks, int ticksSinceIssued,
                                       double repathDist, int minTicks) {
        if (noActivePath || pathBroken) return true;
        if (ticksSinceIssued >= minTicks) return true;
        return targetDriftBlocks > repathDist;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.RepathPolicyTest"`
Expected: PASS, 6 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/RepathPolicy.java \
        src/test/java/ru/smole/addon/feature/superaura/RepathPolicyTest.java
git commit -m "feat(superaura): throttle A* for a moving target — PathReuse's rule repaths every tick here"
```

---

### Task 6: `AttackPacePolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/AttackPacePolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superaura/AttackPacePolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `AttackPacePolicy.Mode { FullCooldown, CustomDelay, NoDelay }`; `MAX_JITTER_TICKS = 3`; instance methods `boolean poll(Mode mode, float attackStrengthScale, float delayTicks)` (call exactly once per tick), `void onHit(int nextJitterTicks)`, `void reset()`; static `float effectiveDelayTicks(int hitDelayTicks, double tps, boolean tpsSync)`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superaura/AttackPacePolicyTest.java`:

```java
package ru.smole.addon.feature.superaura;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttackPacePolicyTest {

    @Test
    void no_delay_fires_every_tick_when_the_jitter_is_zero() {
        AttackPacePolicy p = new AttackPacePolicy();
        for (int i = 0; i < 5; i++) {
            assertTrue(p.poll(AttackPacePolicy.Mode.NoDelay, 0f, 0f));
            p.onHit(0);
        }
    }

    @Test
    void full_cooldown_waits_for_the_charge() {
        AttackPacePolicy p = new AttackPacePolicy();
        assertFalse(p.poll(AttackPacePolicy.Mode.FullCooldown, 0.4f, 0f));
        assertFalse(p.poll(AttackPacePolicy.Mode.FullCooldown, 0.99f, 0f));
        assertTrue(p.poll(AttackPacePolicy.Mode.FullCooldown, 1.0f, 0f));
    }

    @Test
    void custom_delay_counts_ticks_since_the_last_hit() {
        AttackPacePolicy p = new AttackPacePolicy();
        p.onHit(0);
        assertFalse(p.poll(AttackPacePolicy.Mode.CustomDelay, 0f, 3f), "1 tick");
        assertFalse(p.poll(AttackPacePolicy.Mode.CustomDelay, 0f, 3f), "2 ticks");
        assertTrue(p.poll(AttackPacePolicy.Mode.CustomDelay, 0f, 3f), "3 ticks");
    }

    @Test
    void the_jitter_delays_the_hit_after_the_pace_says_go() {
        // The point of the jitter: it is measured from the moment the base condition
        // is met, not from the last hit, so it spreads a FullCooldown rhythm too —
        // a constant 13/13/13 interval is the cheapest pattern there is to detect.
        AttackPacePolicy p = new AttackPacePolicy();
        p.onHit(2);
        assertFalse(p.poll(AttackPacePolicy.Mode.FullCooldown, 1.0f, 0f), "armed, +0");
        assertFalse(p.poll(AttackPacePolicy.Mode.FullCooldown, 1.0f, 0f), "armed, +1");
        assertTrue(p.poll(AttackPacePolicy.Mode.FullCooldown, 1.0f, 0f), "armed, +2");
    }

    @Test
    void losing_the_pace_condition_disarms_the_jitter_countdown() {
        AttackPacePolicy p = new AttackPacePolicy();
        p.onHit(2);
        assertFalse(p.poll(AttackPacePolicy.Mode.FullCooldown, 1.0f, 0f));
        assertFalse(p.poll(AttackPacePolicy.Mode.FullCooldown, 0.2f, 0f), "charge lost");
        assertFalse(p.poll(AttackPacePolicy.Mode.FullCooldown, 1.0f, 0f), "countdown restarts");
        assertFalse(p.poll(AttackPacePolicy.Mode.FullCooldown, 1.0f, 0f));
        assertTrue(p.poll(AttackPacePolicy.Mode.FullCooldown, 1.0f, 0f));
    }

    @Test
    void the_jitter_is_clamped_to_the_documented_maximum() {
        AttackPacePolicy p = new AttackPacePolicy();
        p.onHit(99);
        int ticks = 0;
        while (!p.poll(AttackPacePolicy.Mode.NoDelay, 0f, 0f)) {
            ticks++;
            if (ticks > 50) break;
        }
        assertEquals(AttackPacePolicy.MAX_JITTER_TICKS, ticks);
    }

    @Test
    void a_negative_jitter_is_treated_as_none() {
        AttackPacePolicy p = new AttackPacePolicy();
        p.onHit(-5);
        assertTrue(p.poll(AttackPacePolicy.Mode.NoDelay, 0f, 0f));
    }

    @Test
    void tps_sync_stretches_the_delay_when_the_server_is_behind() {
        assertEquals(4f, AttackPacePolicy.effectiveDelayTicks(4, 20.0, true), 1e-6);
        assertEquals(8f, AttackPacePolicy.effectiveDelayTicks(4, 10.0, true), 1e-6);
        assertEquals(4f, AttackPacePolicy.effectiveDelayTicks(4, 10.0, false), 1e-6);
    }

    @Test
    void a_zero_or_negative_tps_reading_is_ignored_rather_than_dividing_by_it() {
        assertEquals(4f, AttackPacePolicy.effectiveDelayTicks(4, 0.0, true), 1e-6);
        assertEquals(4f, AttackPacePolicy.effectiveDelayTicks(4, -3.0, true), 1e-6);
    }

    @Test
    void reset_clears_the_countdown_and_the_jitter() {
        AttackPacePolicy p = new AttackPacePolicy();
        p.onHit(3);
        p.reset();
        assertTrue(p.poll(AttackPacePolicy.Mode.NoDelay, 0f, 0f));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.AttackPacePolicyTest"`
Expected: FAIL — `AttackPacePolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

`src/main/java/ru/smole/addon/feature/superaura/AttackPacePolicy.java`:

```java
package ru.smole.addon.feature.superaura;

/**
 * How often the hit goes out.
 *
 * <p>Three modes, matching the gate already proven in {@code RightAura:354-368} so
 * the auras in this addon behave alike. On top of them, a jitter of a few ticks —
 * measured from the moment the pace condition is MET, not from the last hit, so it
 * spreads a full-cooldown rhythm as well as a fixed-delay one. A constant interval
 * is the cheapest pattern in the world to detect and the spread costs nothing.
 *
 * <p>{@code poll} advances the counters itself and must be called exactly once per
 * tick, whether or not the caller intends to hit. Calling it twice double-counts.
 */
public final class AttackPacePolicy {

    public enum Mode {
        /** Wait for the 1.9 charge: maximum damage per swing. */
        FullCooldown,
        /** A fixed number of ticks between hits. */
        CustomDelay,
        /**
         * Every tick. The server runs its own ticker off the arriving packets and
         * scales damage by that one (see {@code NoAttackDelay}), so this buys
         * throughput on one-shot mobs and nothing else.
         */
        NoDelay
    }

    public static final int MAX_JITTER_TICKS = 3;

    private int ticksSinceHit;
    /** Ticks since the pace condition was met; -1 while it is not. */
    private int ticksArmed = -1;
    private int jitter;

    public boolean poll(Mode mode, float attackStrengthScale, float delayTicks) {
        ticksSinceHit++;

        boolean paced = switch (mode) {
            case NoDelay -> true;
            case CustomDelay -> ticksSinceHit >= delayTicks;
            case FullCooldown -> attackStrengthScale >= 1f;
        };

        if (!paced) {
            ticksArmed = -1;
            return false;
        }

        ticksArmed = ticksArmed < 0 ? 0 : ticksArmed + 1;
        return ticksArmed >= jitter;
    }

    /**
     * Record the hit and set the spread for the next one.
     *
     * <p>The caller draws {@code nextJitterTicks}; pass 0 in {@code NoDelay}, where
     * a spread would defeat the mode's whole purpose.
     */
    public void onHit(int nextJitterTicks) {
        ticksSinceHit = 0;
        ticksArmed = -1;
        jitter = Math.clamp(nextJitterTicks, 0, MAX_JITTER_TICKS);
    }

    public void reset() {
        ticksSinceHit = 0;
        ticksArmed = -1;
        jitter = 0;
    }

    /** {@code RightAura}'s scaling: a server at half TPS gets twice the wait. */
    public static float effectiveDelayTicks(int hitDelayTicks, double tps, boolean tpsSync) {
        if (!tpsSync || tps <= 0) return hitDelayTicks;
        return (float) (hitDelayTicks / (tps / 20.0));
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.AttackPacePolicyTest"`
Expected: PASS, 10 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/AttackPacePolicy.java \
        src/test/java/ru/smole/addon/feature/superaura/AttackPacePolicyTest.java
git commit -m "feat(superaura): three pace modes, and a jitter measured from when the pace says go"
```

---

### Task 7: `CritWindowPolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/CritWindowPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superaura/CritWindowPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `CritWindowPolicy.Mode { Off, OnlyWhenStill, Always }`; `CritWindowPolicy.Verdict { ATTACK_NOW, JUMP_THEN_WAIT, WAIT_FOR_FALL }`; `static Verdict decide(Mode mode, boolean pathing, boolean bodyMoving, boolean onGround, double fallDistance)`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superaura/CritWindowPolicyTest.java`:

```java
package ru.smole.addon.feature.superaura;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CritWindowPolicyTest {

    private static final CritWindowPolicy.Verdict NOW = CritWindowPolicy.Verdict.ATTACK_NOW;
    private static final CritWindowPolicy.Verdict JUMP = CritWindowPolicy.Verdict.JUMP_THEN_WAIT;
    private static final CritWindowPolicy.Verdict FALL = CritWindowPolicy.Verdict.WAIT_FOR_FALL;

    @Test
    void mode_off_never_jumps() {
        assertEquals(NOW, CritWindowPolicy.decide(
            CritWindowPolicy.Mode.Off, false, false, true, 0));
    }

    @Test
    void standing_still_on_the_ground_is_where_the_jump_happens() {
        assertEquals(JUMP, CritWindowPolicy.decide(
            CritWindowPolicy.Mode.OnlyWhenStill, false, false, true, 0));
    }

    @Test
    void on_the_way_up_the_hit_is_held() {
        assertEquals(FALL, CritWindowPolicy.decide(
            CritWindowPolicy.Mode.OnlyWhenStill, false, false, false, 0));
    }

    @Test
    void falling_is_the_crit_window() {
        assertEquals(NOW, CritWindowPolicy.decide(
            CritWindowPolicy.Mode.OnlyWhenStill, false, false, false, 0.3));
    }

    @Test
    void the_path_executor_owning_the_jump_key_suppresses_crits() {
        // Both this policy and PathExecutor press jump. Two writers on one key is a
        // bot that pogos instead of walking, so while a path is driving, crits are off.
        assertEquals(NOW, CritWindowPolicy.decide(
            CritWindowPolicy.Mode.Always, true, false, true, 0));
        assertEquals(NOW, CritWindowPolicy.decide(
            CritWindowPolicy.Mode.OnlyWhenStill, true, false, true, 0));
    }

    @Test
    void only_when_still_gives_up_the_crit_while_the_body_walks() {
        assertEquals(NOW, CritWindowPolicy.decide(
            CritWindowPolicy.Mode.OnlyWhenStill, false, true, true, 0));
    }

    @Test
    void always_takes_the_crit_even_while_the_body_walks_under_its_own_steam() {
        assertEquals(JUMP, CritWindowPolicy.decide(
            CritWindowPolicy.Mode.Always, false, true, true, 0));
    }

    @Test
    void a_negative_fall_distance_is_not_a_crit_window() {
        assertEquals(FALL, CritWindowPolicy.decide(
            CritWindowPolicy.Mode.Always, false, false, false, -1));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.CritWindowPolicyTest"`
Expected: FAIL — `CritWindowPolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

`src/main/java/ru/smole/addon/feature/superaura/CritWindowPolicy.java`:

```java
package ru.smole.addon.feature.superaura;

/**
 * Whether to spend this hit on a crit, and what to do to get one.
 *
 * <p>A crit needs the player falling and off the ground. That costs a jump, and the
 * jump key already has a writer: {@code PathExecutor} presses it to climb steps.
 * Two writers on one key is a bot that pogos instead of walking, so whenever a path
 * is driving the body this policy stands down entirely.
 */
public final class CritWindowPolicy {

    public enum Mode {
        /** Never jump for a crit. */
        Off,
        /** Crit only with the body at rest — the default. */
        OnlyWhenStill,
        /** Crit whenever the path executor is not driving. */
        Always
    }

    public enum Verdict {
        /** Hit now, if every other gate agrees. */
        ATTACK_NOW,
        /** Press jump this tick and hold the hit. */
        JUMP_THEN_WAIT,
        /** Airborne but still rising: hold the hit until the fall starts. */
        WAIT_FOR_FALL
    }

    private CritWindowPolicy() {}

    public static Verdict decide(Mode mode, boolean pathing, boolean bodyMoving,
                                 boolean onGround, double fallDistance) {
        if (mode == Mode.Off) return Verdict.ATTACK_NOW;
        if (pathing) return Verdict.ATTACK_NOW;
        if (mode == Mode.OnlyWhenStill && bodyMoving) return Verdict.ATTACK_NOW;

        if (onGround) return Verdict.JUMP_THEN_WAIT;
        return fallDistance > 0 ? Verdict.ATTACK_NOW : Verdict.WAIT_FOR_FALL;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.CritWindowPolicyTest"`
Expected: PASS, 8 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/CritWindowPolicy.java \
        src/test/java/ru/smole/addon/feature/superaura/CritWindowPolicyTest.java
git commit -m "feat(superaura): crit window — and it stands down while the path owns the jump key"
```

---

### Task 8: `WeaponChoicePolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/WeaponChoicePolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superaura/WeaponChoicePolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `WeaponChoicePolicy.STAY = -1`; `WeaponChoicePolicy.Candidate(int slot, double damage)`; `static int best(java.util.List<Candidate> candidates, int currentSlot)`.

**Scope, deliberately narrow.** Meteor already models attack damage properly:
`DamageUtils.getAttackDamage(LivingEntity attacker, Entity target, ItemStack weapon)`
folds in Sharpness, Smite, Bane of Arthropods and Impaling against the target's own
entity-type tags, the 1.9 charge, the mace, and the target's armour reductions. A
second hand-rolled copy of that arithmetic here would be a worse model that drifts
out of step with the game. So the runtime computes damage with `DamageUtils` and
this policy owns only the part that is genuinely ours: the **selection rule**, where
the flicker bug lives.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superaura/WeaponChoicePolicyTest.java`:

```java
package ru.smole.addon.feature.superaura;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WeaponChoicePolicyTest {

    private static WeaponChoicePolicy.Candidate slot(int slot, double damage) {
        return new WeaponChoicePolicy.Candidate(slot, damage);
    }

    @Test
    void the_hardest_hitting_slot_wins() {
        assertEquals(2, WeaponChoicePolicy.best(
            List.of(slot(0, 4.0), slot(2, 9.5), slot(3, 7.0)), 0));
    }

    @Test
    void a_tie_keeps_the_slot_already_held() {
        // Two identical swords must not make the hotbar flicker between them: a swap
        // costs a tick and shows up on the wire as a slot change bought for nothing.
        List<WeaponChoicePolicy.Candidate> hotbar = List.of(slot(3, 7.0), slot(5, 7.0));
        assertEquals(5, WeaponChoicePolicy.best(hotbar, 5));
        assertEquals(3, WeaponChoicePolicy.best(hotbar, 3));
    }

    @Test
    void a_tie_with_the_held_slot_out_of_the_running_takes_the_first_of_the_equals() {
        assertEquals(3, WeaponChoicePolicy.best(List.of(slot(3, 7.0), slot(5, 7.0)), 8));
    }

    @Test
    void the_held_slot_is_kept_when_it_is_already_the_best() {
        assertEquals(4, WeaponChoicePolicy.best(
            List.of(slot(1, 3.0), slot(4, 8.0)), 4));
    }

    @Test
    void an_empty_hotbar_asks_for_no_swap() {
        assertEquals(WeaponChoicePolicy.STAY, WeaponChoicePolicy.best(List.of(), 4));
    }

    @Test
    void a_hotbar_of_nothing_but_zero_damage_slots_still_names_one() {
        // Bare fists in every slot: there is nothing to gain, but the caller compares
        // the answer to the held slot and swaps only on a difference, so STAY here
        // would be indistinguishable from "no candidates" and is not what we mean.
        assertEquals(2, WeaponChoicePolicy.best(List.of(slot(2, 0.0), slot(6, 0.0)), 9));
    }

    @Test
    void non_finite_damage_never_wins() {
        assertEquals(1, WeaponChoicePolicy.best(
            List.of(slot(0, Double.NaN), slot(1, 5.0)), 9));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.WeaponChoicePolicyTest"`
Expected: FAIL — `WeaponChoicePolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

`src/main/java/ru/smole/addon/feature/superaura/WeaponChoicePolicy.java`:

```java
package ru.smole.addon.feature.superaura;

import java.util.List;

/**
 * Which hotbar slot to hold, given what each one would do to this target.
 *
 * <p>Deliberately NOT a damage model. Meteor's {@code DamageUtils.getAttackDamage}
 * already folds in the enchantments against the target's entity-type tags, the 1.9
 * charge, the mace, and the target's armour; a copy of that arithmetic here would be
 * a worse model that drifts out of step with the game. The caller computes the
 * damages and this decides what to do with them.
 *
 * <p>The rule worth testing is the tie. Two identical swords must not make the
 * hotbar flicker: a swap costs a tick and shows up on the wire as a slot change
 * bought for no damage at all.
 */
public final class WeaponChoicePolicy {

    /** No candidates: hold whatever is in hand. */
    public static final int STAY = -1;

    public record Candidate(int slot, double damage) {}

    private WeaponChoicePolicy() {}

    public static int best(List<Candidate> candidates, int currentSlot) {
        int bestSlot = STAY;
        double bestDamage = Double.NEGATIVE_INFINITY;

        for (Candidate c : candidates) {
            double d = c.damage();
            if (Double.isNaN(d)) continue;
            if (d > bestDamage) {
                bestDamage = d;
                bestSlot = c.slot();
            } else if (d == bestDamage && c.slot() == currentSlot) {
                bestSlot = currentSlot;
            }
        }
        return bestSlot;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.superaura.WeaponChoicePolicyTest"`
Expected: PASS, 7 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/WeaponChoicePolicy.java \
        src/test/java/ru/smole/addon/feature/superaura/WeaponChoicePolicyTest.java
git commit -m "feat(superaura): pick the hotbar slot by Meteor's damage model, and hold it on a tie"
```

---

### Task 9: `ServerAim` gains an owner

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/ServerAim.java` (whole file)
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/HeadDriver.java:147`, `:318`, `:340`, `:349` and a new `releaseAim()` method
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java:254`, `:529`, `:620`
- Test: `src/test/java/ru/smole/addon/feature/superminer/runtime/ServerAimTest.java` (new directory)

**Interfaces:**
- Consumes: nothing.
- Produces: `ServerAim.publish(Object owner, float yaw, float pitch)` returning `boolean`; `ServerAim.release(Object owner)`; `ServerAim.ownedBy(Object owner)`; `ServerAim.forceRelease()` (tests and hard resets only). The readers `active()`, `yaw(float)`, `pitch(float)` keep their present signatures — no reader changes. `HeadDriver.releaseAim()` releases the miner's claim.

**Why this is not optional:** `ServerAim` is a static singleton with no writer identity. With two modules publishing, whichever wrote last owns the outgoing rotation and neither knows. The module-level mutual exclusion in Task 21 is the user-visible rule; this is the backstop that makes a mistake in it a no-op instead of a silently wrong angle on the wire.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superminer/runtime/ServerAimTest.java`:

```java
package ru.smole.addon.feature.superminer.runtime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerAimTest {

    private static final Object MINER = new Object();
    private static final Object AURA = new Object();

    @BeforeEach
    @AfterEach
    void clearTheStaticState() {
        ServerAim.forceRelease();
    }

    @Test
    void nothing_is_published_until_somebody_claims_it() {
        assertFalse(ServerAim.active());
        assertEquals(12f, ServerAim.yaw(12f), 1e-6);
        assertEquals(-3f, ServerAim.pitch(-3f), 1e-6);
    }

    @Test
    void the_first_publisher_becomes_the_owner() {
        assertTrue(ServerAim.publish(MINER, 90f, 10f));
        assertTrue(ServerAim.active());
        assertTrue(ServerAim.ownedBy(MINER));
        assertFalse(ServerAim.ownedBy(AURA));
        assertEquals(90f, ServerAim.yaw(0f), 1e-6);
        assertEquals(10f, ServerAim.pitch(0f), 1e-6);
    }

    @Test
    void a_second_writer_is_refused_and_changes_nothing() {
        ServerAim.publish(MINER, 90f, 10f);
        assertFalse(ServerAim.publish(AURA, -45f, 0f));
        assertEquals(90f, ServerAim.yaw(0f), 1e-6);
        assertTrue(ServerAim.ownedBy(MINER));
    }

    @Test
    void the_owner_may_keep_publishing() {
        ServerAim.publish(MINER, 90f, 10f);
        assertTrue(ServerAim.publish(MINER, 91f, 11f));
        assertEquals(91f, ServerAim.yaw(0f), 1e-6);
    }

    @Test
    void releasing_hands_the_aim_to_the_next_claimant() {
        ServerAim.publish(MINER, 90f, 10f);
        ServerAim.release(MINER);
        assertFalse(ServerAim.active());
        assertTrue(ServerAim.publish(AURA, -45f, 0f));
        assertTrue(ServerAim.ownedBy(AURA));
    }

    @Test
    void a_non_owner_cannot_release_somebody_elses_claim() {
        ServerAim.publish(MINER, 90f, 10f);
        ServerAim.release(AURA);
        assertTrue(ServerAim.active());
        assertTrue(ServerAim.ownedBy(MINER));
    }

    @Test
    void a_non_finite_pair_is_still_refused() {
        assertFalse(ServerAim.publish(MINER, Float.NaN, 0f));
        assertFalse(ServerAim.publish(MINER, 0f, Float.POSITIVE_INFINITY));
        assertFalse(ServerAim.active());
    }

    @Test
    void a_null_owner_cannot_publish() {
        assertFalse(ServerAim.publish(null, 90f, 10f));
        assertFalse(ServerAim.active());
    }

    @Test
    void nobody_owns_an_inactive_aim() {
        assertFalse(ServerAim.ownedBy(MINER));
        assertFalse(ServerAim.ownedBy(null));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "ru.smole.addon.feature.superminer.runtime.ServerAimTest"`
Expected: FAIL — `publish(Object, float, float)`, `ownedBy` and `forceRelease` do not exist.

- [ ] **Step 3: Rewrite `ServerAim`**

Replace the body of `src/main/java/ru/smole/addon/feature/superminer/runtime/ServerAim.java` from `public final class ServerAim {` to the end of the file with:

```java
public final class ServerAim {

    private static volatile boolean active;
    private static volatile float yaw;
    private static volatile float pitch;
    /**
     * Who published the current angle. Two modules (SuperMiner and SuperAura) can
     * both drive a head, and without an identity here the later writer silently
     * wins every frame. Compared by reference: the token is the driver instance.
     */
    private static volatile Object owner;

    private ServerAim() {}

    public static boolean active() {
        return active;
    }

    public static float yaw(float fallback) {
        return active ? yaw : fallback;
    }

    public static float pitch(float fallback) {
        return active ? pitch : fallback;
    }

    /** Whether {@code owner}'s own last publish is still the angle on the wire. */
    public static boolean ownedBy(Object owner) {
        return active && owner != null && ServerAim.owner == owner;
    }

    /**
     * Take over the outgoing rotation, or keep it.
     *
     * <p>Refused — and the published angle left untouched — when somebody else holds
     * it, when the owner is null, or when the pair is not finite.
     *
     * @return whether this call is the angle now on the wire
     */
    public static boolean publish(Object owner, float yaw, float pitch) {
        if (owner == null) return false;
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) return false;
        if (active && ServerAim.owner != null && ServerAim.owner != owner) return false;

        ServerAim.owner = owner;
        ServerAim.yaw = yaw;
        ServerAim.pitch = pitch;
        active = true;
        return true;
    }

    /**
     * Hand the outgoing rotation back to the player: module off, mode Client, or
     * stood down. A release from anybody but the owner is ignored, so one module
     * standing down cannot strip the other's aim mid-flight.
     */
    public static void release(Object owner) {
        if (owner == null) return;
        if (ServerAim.owner != null && ServerAim.owner != owner) return;
        active = false;
        ServerAim.owner = null;
    }

    /** Unconditional. For tests and for a hard reset that must not care who held it. */
    public static void forceRelease() {
        active = false;
        owner = null;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "ru.smole.addon.feature.superminer.runtime.ServerAimTest"`
Expected: PASS, 9 tests. The main source set will NOT compile yet — that is Step 5.

- [ ] **Step 5: Update the four call sites in `HeadDriver`**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/HeadDriver.java`:

At line 147, inside `restoreOnDeactivate()`, replace `ServerAim.release();` with `ServerAim.release(this);`

At line 318, replace:

```java
        boolean published = silent && ServerAim.active();
```

with:

```java
        boolean published = silent && ServerAim.ownedBy(this);
```

At line 340, replace `ServerAim.publish(appliedYaw, appliedPitch);` with `ServerAim.publish(this, appliedYaw, appliedPitch);`

At line 349, replace:

```java
            if (ServerAim.active()) ServerAim.release();
```

with:

```java
            if (ServerAim.ownedBy(this)) ServerAim.release(this);
```

Then add this method next to `restoreOnDeactivate()`:

```java
    /**
     * Give up the outgoing rotation on behalf of the module.
     *
     * <p>The claim is held by this driver instance, so {@code SuperMiner} cannot
     * release it directly any more — it asks here.
     */
    public void releaseAim() {
        ServerAim.release(this);
    }
```

- [ ] **Step 6: Update the three call sites in `SuperMiner`**

In `src/main/java/ru/smole/addon/feature/SuperMiner.java`, replace `ServerAim.release();` with `head.releaseAim();` at lines 254 (in `onDeactivate`), 529 (in `standDown`) and 620 (in `onGameLeft`). Keep every surrounding comment as it stands — the note at 251-253 about the double call being deliberate and idempotent is still exactly true.

If the `ru.smole.addon.feature.superminer.runtime.ServerAim` import in `SuperMiner.java` becomes unused after this, remove it; `SuperMiner` imports `runtime.*` so most likely nothing changes.

- [ ] **Step 7: Verify the whole thing still builds and every existing test passes**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. Pay attention to `GcdQuantizerFrozenOriginTest` and the rest of the superminer suite — the `published` flag at line 318 now asks "is it still mine" rather than "is it anyone's", which is what the comment above it already claimed.

- [ ] **Step 8: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/ServerAim.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/HeadDriver.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java \
        src/test/java/ru/smole/addon/feature/superminer/runtime/ServerAimTest.java
git commit -m "refactor(superminer): give ServerAim an owner, so two head drivers cannot overwrite each other"
```

---

### Task 10: `SessionLimiter` takes an interface instead of `MinerSettings`

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/SessionLimiter.java:19-26`, `:55`, `:58`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` (class declaration + two methods)

**Interfaces:**
- Consumes: nothing.
- Produces: `SessionLimiter.Limits` with `double sessionLimitHours()` and `java.util.List<String> sessionEndCommands()`; `SessionLimiter(Limits cfg)`. `MinerSettings implements SessionLimiter.Limits`. Task 11's `AuraSettings` implements it too, which is how the aura gets the session budget without a second copy of the class.

**No new test:** the change is a type substitution with no behavioural surface of its own; `SessionLimitPolicy` and `CommandSequence` already carry the logic and their tests. The gate is that the existing suite still passes.

- [ ] **Step 1: Add the interface and swap the field type**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/SessionLimiter.java`, replace:

```java
    private final MinerSettings cfg;

    private final SessionLimitPolicy budget = new SessionLimitPolicy();
    private CommandSequence sequence;

    private boolean spent;

    public SessionLimiter(MinerSettings cfg) {
        this.cfg = cfg;
    }
```

with:

```java
    /**
     * The two settings this class reads. An interface rather than a settings object
     * because SuperAura runs the same hours budget and the same end-of-session
     * commands, and a second copy of this class to serve it would be two places to
     * fix the next bug in.
     */
    public interface Limits {
        double sessionLimitHours();
        java.util.List<String> sessionEndCommands();
    }

    private final Limits cfg;

    private final SessionLimitPolicy budget = new SessionLimitPolicy();
    private CommandSequence sequence;

    private boolean spent;

    public SessionLimiter(Limits cfg) {
        this.cfg = cfg;
    }
```

- [ ] **Step 2: Point the two reads at the interface**

At line 55, replace `cfg.sessionLimitHours.get()` with `cfg.sessionLimitHours()`.
At line 58, replace `cfg.sessionEndCommands.get()` with `cfg.sessionEndCommands()`.

- [ ] **Step 3: Have `MinerSettings` implement it**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java`, change the class declaration to:

```java
public final class MinerSettings implements SessionLimiter.Limits {
```

(if the class is not declared `final`, keep whatever modifiers it already has and only add the `implements` clause), and add these two methods at the end of the class body:

```java
    @Override
    public double sessionLimitHours() {
        return sessionLimitHours.get();
    }

    @Override
    public List<String> sessionEndCommands() {
        return sessionEndCommands.get();
    }
```

`java.util.List` is already imported in `MinerSettings` (the `Setting<List<Block>>` fields need it); if it is not, add `import java.util.List;`.

- [ ] **Step 4: Verify**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. `SuperMiner`'s `new SessionLimiter(cfg)` still compiles unchanged, because `MinerSettings` now satisfies `Limits`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/SessionLimiter.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java
git commit -m "refactor(superminer): SessionLimiter reads two getters, not a settings object"
```

---

### Task 11: `AuraSettings` and `HuntArea`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AuraSettings.java`
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/HuntArea.java`

**Interfaces:**
- Consumes: `SessionLimiter.Limits` (Task 10), `LeashPolicy` (Task 3), `AttackPacePolicy.Mode` (Task 6), `CritWindowPolicy.Mode` (Task 7).
- Produces: `AuraSettings(Settings settings)` with the public `Setting<?>` fields named below, plus `boolean silent()`, `ChatKeywords failsafeChatKeywords()`, `double sessionLimitHours()`, `List<String> sessionEndCommands()`, and `public final NotifySettings notify`. `HuntArea(AuraSettings cfg)` with `boolean contains(BlockPos)`, `boolean contains(double x, double y, double z)`, `double distanceOutside(double x, double y, double z)`, `BlockPos center()`, `BlockPos findReturnTarget(BlockPos playerPos)`, and `int minX() … maxZ()`.

**No unit test:** both classes are Minecraft-facing glue. `HuntArea`'s arithmetic lives in `LeashPolicy` and is tested there (Task 3) — that is the whole reason it was put there.

- [ ] **Step 1: Write `AuraSettings`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AuraSettings.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import java.util.List;
import java.util.Set;

import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BlockPosSetting;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.Settings;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import ru.smole.addon.compat.EntityAgeTest;
import ru.smole.addon.feature.superaura.AttackPacePolicy;
import ru.smole.addon.feature.superaura.CritWindowPolicy;
import ru.smole.addon.feature.superaura.LeashPolicy;
import ru.smole.addon.feature.superminer.RotationMode;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.notify.ChatKeywords;
import ru.smole.addon.feature.superminer.notify.NotifySettings;
import ru.smole.addon.feature.superminer.runtime.SessionLimiter;

/**
 * Every SuperAura setting, in one object.
 *
 * <p>Shaped like {@code MinerSettings}: the module owns one of these and every
 * runtime class reads it, so no component has to be handed a dozen suppliers.
 * Implements {@code SessionLimiter.Limits} so the shared session budget works
 * without a second copy of that class.
 */
public final class AuraSettings implements SessionLimiter.Limits {

    private final SettingGroup sgGeneral;
    private final SettingGroup sgTargeting;
    private final SettingGroup sgCombat;
    private final SettingGroup sgMovement;
    private final SettingGroup sgArea;
    private final SettingGroup sgFailsafe;
    private final SettingGroup sgNotify;
    private final SettingGroup sgSession;
    private final SettingGroup sgRender;

    private ChatKeywords compiledFailsafeKeywords;

    // General
    public final Setting<Boolean> rotate;
    public final Setting<RotationMode> rotationMode;
    public final Setting<Double> maxTurnSpeed;
    public final Setting<Double> aimCone;
    public final Setting<Boolean> diagnostics;

    // Targeting
    public final Setting<Set<EntityType<?>>> entities;
    public final Setting<SortPriority> priority;
    public final Setting<Double> range;
    public final Setting<Double> wallsRange;
    public final Setting<EntityAgeTest> mobAgeFilter;
    public final Setting<Boolean> ignoreNamed;
    public final Setting<Boolean> ignorePassive;
    public final Setting<Boolean> ignoreTamed;

    // Combat
    public final Setting<AttackPacePolicy.Mode> paceMode;
    public final Setting<Integer> hitDelay;
    public final Setting<Boolean> tpsSync;
    public final Setting<CritWindowPolicy.Mode> critMode;
    public final Setting<Boolean> autoSwitch;
    public final Setting<Boolean> swapBack;
    public final Setting<Integer> switchDelay;
    public final Setting<Boolean> swingHand;

    // Movement
    public final Setting<Boolean> usePathfinder;
    public final Setting<Boolean> allowSprint;
    public final Setting<Boolean> allowJump;
    public final Setting<Double> directRange;

    // Hunt Area
    public final Setting<Boolean> useArea;
    public final Setting<BlockPos> pos1;
    public final Setting<BlockPos> pos2;
    public final Setting<Boolean> returnToArea;
    public final Setting<Double> leashMargin;

    // Failsafe
    public final Setting<Boolean> failsafe;
    public final Setting<FailsafeReaction> failsafeReaction;
    public final Setting<Boolean> failsafeRotationCheck;
    public final Setting<Boolean> failsafeTeleportCheck;
    public final Setting<Boolean> failsafeProximityCheck;
    public final Setting<Boolean> failsafeIgnoreFriends;
    public final Setting<Boolean> failsafeWorldChangeCheck;
    public final Setting<Boolean> failsafeServerScreenCheck;
    public final Setting<Boolean> failsafeChatCheck;
    public final Setting<List<String>> failsafeChatKeywordList;
    public final Setting<List<String>> failsafeCommands;
    public final Setting<Boolean> failsafeDesktopAlert;
    public final Setting<Boolean> respectServerRotation;
    public final Setting<Double> lowHealth;
    public final Setting<FailsafeReaction> lowHealthReaction;

    // Session
    public final Setting<Double> sessionLimitHours;
    public final Setting<List<String>> sessionEndCommands;

    // Render
    public final Setting<Boolean> render;
    public final Setting<ShapeMode> shapeMode;
    public final Setting<Boolean> renderPath;

    public final NotifySettings notify;

    public AuraSettings(Settings settings) {
        compiledFailsafeKeywords = ChatKeywords.NONE;

        sgGeneral = settings.getDefaultGroup();
        sgTargeting = settings.createGroup("Targeting");
        sgCombat = settings.createGroup("Combat");
        sgMovement = settings.createGroup("Movement");
        sgArea = settings.createGroup("Hunt Area");
        sgFailsafe = settings.createGroup("Failsafe");
        sgNotify = settings.createGroup("Notifications");
        sgSession = settings.createGroup("Session");
        sgRender = settings.createGroup("Render");

        rotate = sgGeneral.add(new BoolSetting.Builder()
            .name("rotate")
            .description("Turn the head toward the target before hitting. Off means the hits go out at whatever angle the player happens to hold, which is what the other auras in this addon do.")
            .defaultValue(true)
            .build()
        );
        rotationMode = sgGeneral.add(new EnumSetting.Builder<RotationMode>()
            .name("rotation-mode")
            .description("Client turns the player and the camera follows. Silent puts the aim only in the movement packet, leaving the camera yours. Same seam SuperMiner uses.")
            .defaultValue(RotationMode.Silent)
            .visible(rotate::get)
            .build()
        );
        maxTurnSpeed = sgGeneral.add(new DoubleSetting.Builder()
            .name("max-turn-speed")
            .description("Ceiling on how fast the head tracks, in degrees per second. Low enough to lag a running mob slightly, which is what a hand does.")
            .defaultValue(360.0)
            .min(30.0)
            .sliderRange(60.0, 900.0)
            .visible(rotate::get)
            .build()
        );
        aimCone = sgGeneral.add(new DoubleSetting.Builder()
            .name("aim-cone")
            .description("Refuse the hit while the aim point is further off-axis than this. This is what makes the rotation mean something: without it the module swings while the head is still travelling, and the server judges the hit by the angle it actually received. 0 = no gate.")
            .defaultValue(30.0)
            .min(0.0)
            .sliderRange(0.0, 90.0)
            .build()
        );
        diagnostics = sgGeneral.add(new BoolSetting.Builder()
            .name("diagnostics")
            .description("Dump kills/min, time-to-kill, cone misses and walk branches to the log every few seconds. This log is how the numbers get tuned afterwards.")
            .defaultValue(false)
            .build()
        );

        entities = sgTargeting.add(new EntityTypeListSetting.Builder()
            .name("entities")
            .description("What to kill.")
            .onlyAttackable()
            .defaultValue(EntityTypes.ZOMBIE, EntityTypes.SKELETON, EntityTypes.SPIDER)
            .build()
        );
        priority = sgTargeting.add(new EnumSetting.Builder<SortPriority>()
            .name("priority")
            .description("How a target is picked when several qualify. The pick is then held until it dies — there is no max-targets here, stickiness replaces it.")
            .defaultValue(SortPriority.LowestDistance)
            .build()
        );
        range = sgTargeting.add(new DoubleSetting.Builder()
            .name("range")
            .description("Attack range, measured to the nearest point of the hitbox rather than the mob's feet.")
            .defaultValue(4.5)
            .min(0.0)
            .sliderMax(6.0)
            .build()
        );
        wallsRange = sgTargeting.add(new DoubleSetting.Builder()
            .name("walls-range")
            .description("Range for a target we cannot see. Keep it short: hitting through a wall is the loudest thing this module can do.")
            .defaultValue(3.5)
            .min(0.0)
            .sliderMax(6.0)
            .build()
        );
        mobAgeFilter = sgTargeting.add(new EnumSetting.Builder<EntityAgeTest>()
            .name("mob-age-filter")
            .description("Baby, adult, or both.")
            .defaultValue(EntityAgeTest.Both)
            .build()
        );
        ignoreNamed = sgTargeting.add(new BoolSetting.Builder()
            .name("ignore-named")
            .description("Skip mobs carrying a custom name — usually somebody's pet or a server fixture.")
            .defaultValue(true)
            .build()
        );
        ignorePassive = sgTargeting.add(new BoolSetting.Builder()
            .name("ignore-passive")
            .description("Only fight sometimes-passive mobs while they are targeting you.")
            .defaultValue(true)
            .build()
        );
        ignoreTamed = sgTargeting.add(new BoolSetting.Builder()
            .name("ignore-tamed")
            .description("Never hit a tamed animal.")
            .defaultValue(true)
            .build()
        );

        paceMode = sgCombat.add(new EnumSetting.Builder<AttackPacePolicy.Mode>()
            .name("pace-mode")
            .description("FullCooldown waits for the 1.9 charge and is the most damage per swing. CustomDelay uses hit-delay below. NoDelay swings every tick — the server runs its own cooldown ticker off the arriving packets and scales damage by that one, so NoDelay buys throughput on one-shot mobs and nothing else.")
            .defaultValue(AttackPacePolicy.Mode.FullCooldown)
            .build()
        );
        hitDelay = sgCombat.add(new IntSetting.Builder()
            .name("hit-delay")
            .description("Ticks between hits in CustomDelay.")
            .defaultValue(4)
            .min(0)
            .sliderRange(0, 20)
            .visible(() -> paceMode.get() == AttackPacePolicy.Mode.CustomDelay)
            .build()
        );
        tpsSync = sgCombat.add(new BoolSetting.Builder()
            .name("tps-sync")
            .description("Stretch hit-delay when the server is behind: at 10 TPS the wait doubles.")
            .defaultValue(false)
            .visible(() -> paceMode.get() == AttackPacePolicy.Mode.CustomDelay)
            .build()
        );
        critMode = sgCombat.add(new EnumSetting.Builder<CritWindowPolicy.Mode>()
            .name("crit-mode")
            .description("Jump and hit on the way down for a crit. OnlyWhenStill is the default because the path executor presses the same jump key, and two writers on one key is a bot that pogos instead of walking — crits stand down entirely while a path is driving.")
            .defaultValue(CritWindowPolicy.Mode.OnlyWhenStill)
            .build()
        );
        autoSwitch = sgCombat.add(new BoolSetting.Builder()
            .name("auto-switch")
            .description("Swap to whichever hotbar slot hits this mob hardest, counting Sharpness, Smite and Bane of Arthropods.")
            .defaultValue(true)
            .build()
        );
        swapBack = sgCombat.add(new BoolSetting.Builder()
            .name("swap-back")
            .description("Return to the slot you were holding once the target is down.")
            .defaultValue(true)
            .visible(autoSwitch::get)
            .build()
        );
        switchDelay = sgCombat.add(new IntSetting.Builder()
            .name("switch-delay")
            .description("Ticks to wait after a slot change before the next hit. The swap costs its own tick.")
            .defaultValue(2)
            .min(0)
            .sliderRange(0, 10)
            .visible(autoSwitch::get)
            .build()
        );
        swingHand = sgCombat.add(new BoolSetting.Builder()
            .name("swing-hand")
            .description("Play the swing animation. Off is quieter locally but visibly wrong to anyone watching you.")
            .defaultValue(true)
            .build()
        );

        usePathfinder = sgMovement.add(new BoolSetting.Builder()
            .name("use-pathfinder")
            .description("Walk to targets out of reach with A*. Off means the module only fights what comes to it.")
            .defaultValue(true)
            .build()
        );
        allowSprint = sgMovement.add(new BoolSetting.Builder()
            .name("allow-sprint")
            .description("Sprint on the long legs of a chase.")
            .defaultValue(true)
            .visible(usePathfinder::get)
            .build()
        );
        allowJump = sgMovement.add(new BoolSetting.Builder()
            .name("allow-jump")
            .description("Let the path executor jump steps.")
            .defaultValue(true)
            .visible(usePathfinder::get)
            .build()
        );
        directRange = sgMovement.add(new DoubleSetting.Builder()
            .name("direct-range")
            .description("Inside this distance the body steers straight at the target instead of running A*. This is the common case in a mob grind, and it costs nothing to re-evaluate every tick.")
            .defaultValue(8.0)
            .min(0.0)
            .sliderRange(0.0, 24.0)
            .visible(usePathfinder::get)
            .build()
        );

        useArea = sgArea.add(new BoolSetting.Builder()
            .name("use-area")
            .description("Only fight inside the box below, and walk back into it when pushed out.")
            .defaultValue(false)
            .build()
        );
        pos1 = sgArea.add(new BlockPosSetting.Builder()
            .name("pos-1")
            .description("First corner of the hunt area.")
            .defaultValue(BlockPos.ZERO)
            .visible(useArea::get)
            .build()
        );
        pos2 = sgArea.add(new BlockPosSetting.Builder()
            .name("pos-2")
            .description("Second corner of the hunt area.")
            .defaultValue(BlockPos.ZERO)
            .visible(useArea::get)
            .build()
        );
        returnToArea = sgArea.add(new BoolSetting.Builder()
            .name("return-to-area")
            .description("Walk back when the body ends up outside the box.")
            .defaultValue(true)
            .visible(useArea::get)
            .build()
        );
        leashMargin = sgArea.add(new DoubleSetting.Builder()
            .name("leash-margin")
            .description("Blocks past the area boundary a target may pull you before it is dropped. Measured from the box surface, so the number means the same thing whatever size the area is.")
            .defaultValue(LeashPolicy.MARGIN)
            .min(0.0)
            .sliderRange(0.0, 32.0)
            .visible(useArea::get)
            .build()
        );

        failsafe = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe")
            .description("React when something happens that a grinding player would react to: the server turns your head, teleports you, opens a menu on you, or someone stands over you.")
            .defaultValue(true)
            .build()
        );
        failsafeReaction = sgFailsafe.add(new EnumSetting.Builder<FailsafeReaction>()
            .name("failsafe-reaction")
            .description("Pause: stand down for the hold, then carry on. Disable: switch the module off. AlertOnly: report and keep going, for tuning against a live server.")
            .defaultValue(FailsafeReaction.Pause)
            .visible(failsafe::get)
            .build()
        );
        failsafeRotationCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-rotation")
            .description("Trip when the server turns your head for you.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );
        failsafeTeleportCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-teleport")
            .description("Trip when the server moves you within the same world and you stay displaced.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );
        failsafeProximityCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-proximity")
            .description("Trip while another player stands close for long enough to be watching.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );
        failsafeIgnoreFriends = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-ignore-friends")
            .description("Do not count Meteor friends as watchers.")
            .defaultValue(true)
            .visible(() -> failsafe.get() && failsafeProximityCheck.get())
            .build()
        );
        failsafeWorldChangeCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-world-change")
            .description("Trip on a move to another world, where coordinates cannot be compared.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );
        failsafeServerScreenCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-server-screen")
            .description("Trip when the server opens an inventory screen on you.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );
        failsafeChatCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-chat")
            .description("Trip when a chat line is about you.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );
        failsafeChatKeywordList = sgFailsafe.add(new StringListSetting.Builder()
            .name("failsafe-chat-keywords")
            .description("Extra triggers for the check above, each a Java regular expression matched anywhere in a line, ignoring case. Your own name always counts. Keep these NARROW — this list stops the module.")
            .defaultValue(List.of())
            .visible(() -> failsafe.get() && failsafeChatCheck.get())
            .build()
        );
        failsafeCommands = sgFailsafe.add(new StringListSetting.Builder()
            .name("failsafe-commands")
            .description("What to type when a failsafe trips, one line per second. A line starting with / is a server command, a line starting with . is a Meteor command, anything else is said in chat. Runs on Pause and Disable, never on AlertOnly.")
            .defaultValue(List.of())
            .visible(failsafe::get)
            .build()
        );
        failsafeDesktopAlert = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-desktop-alert")
            .description("Raise a desktop notification when a failsafe trips.")
            .defaultValue(false)
            .visible(failsafe::get)
            .build()
        );
        respectServerRotation = sgFailsafe.add(new BoolSetting.Builder()
            .name("respect-server-rotation")
            .description("Adopt a rotation the server forces instead of fighting it back.")
            .defaultValue(true)
            .build()
        );
        lowHealth = sgFailsafe.add(new DoubleSetting.Builder()
            .name("low-health")
            .description("React at or below this many half-hearts. The only survival behaviour in this version: there is no auto-eat and no auto-heal, so this is what stops the grind before it kills you. 0 = off.")
            .defaultValue(8.0)
            .min(0.0)
            .sliderRange(0.0, 20.0)
            .build()
        );
        lowHealthReaction = sgFailsafe.add(new EnumSetting.Builder<FailsafeReaction>()
            .name("low-health-reaction")
            .description("What low-health does. Pause holds and lets health come back; Disable switches off; AlertOnly only reports.")
            .defaultValue(FailsafeReaction.Disable)
            .visible(() -> (Double) lowHealth.get() > 0.0)
            .build()
        );

        sessionLimitHours = sgSession.add(new DoubleSetting.Builder()
            .name("session-limit-hours")
            .description("Stop after this many hours of module uptime: stand down, run session-end-commands, switch off. The budget accumulates across toggles and only resets once the limit has fired. 0 = no limit.")
            .defaultValue(3.5)
            .min(0.0)
            .max(24.0)
            .sliderRange(0.0, 12.0)
            .build()
        );
        sessionEndCommands = sgSession.add(new StringListSetting.Builder()
            .name("session-end-commands")
            .description("What to run when the hours run out, one line per second, before the module switches off.")
            .defaultValue(List.of())
            .visible(() -> (Double) sessionLimitHours.get() > 0.0)
            .build()
        );

        render = sgRender.add(new BoolSetting.Builder()
            .name("render")
            .description("Draw the target, the aim point and the area.")
            .defaultValue(true)
            .build()
        );
        shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
            .name("shape-mode")
            .description("How the shapes are rendered.")
            .defaultValue(ShapeMode.Both)
            .visible(render::get)
            .build()
        );
        renderPath = sgRender.add(new BoolSetting.Builder()
            .name("render-path")
            .description("Draw the A* route to the target.")
            .defaultValue(false)
            .visible(render::get)
            .build()
        );

        notify = new NotifySettings(sgNotify);
    }

    public ChatKeywords failsafeChatKeywords() {
        compiledFailsafeKeywords = compiledFailsafeKeywords.updatedFor(failsafeChatKeywordList.get());
        return compiledFailsafeKeywords;
    }

    /** True while the aura owns the outgoing rotation instead of the player's. */
    public boolean silent() {
        return rotate.get() && rotationMode.get() == RotationMode.Silent;
    }

    @Override
    public double sessionLimitHours() {
        return sessionLimitHours.get();
    }

    @Override
    public List<String> sessionEndCommands() {
        return sessionEndCommands.get();
    }
}
```

- [ ] **Step 2: Write `HuntArea`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/HuntArea.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import ru.smole.addon.feature.superaura.LeashPolicy;
import ru.smole.addon.pathfinder.MovementHelper;

/**
 * The box the grind happens in.
 *
 * <p>The shape of {@code MiningArea}, with one difference that matters: containment
 * takes doubles as well as a {@code BlockPos}, because a mob stands between blocks
 * and rounding its position to a cell before the test moves the boundary by up to a
 * block. The arithmetic itself lives in {@code LeashPolicy}, which is where it can
 * be unit-tested without a client.
 */
public final class HuntArea {

    private final Minecraft mc = Minecraft.getInstance();
    private final AuraSettings cfg;

    public HuntArea(AuraSettings cfg) {
        this.cfg = cfg;
    }

    public int minX() { return Math.min(cfg.pos1.get().getX(), cfg.pos2.get().getX()); }
    public int minY() { return Math.min(cfg.pos1.get().getY(), cfg.pos2.get().getY()); }
    public int minZ() { return Math.min(cfg.pos1.get().getZ(), cfg.pos2.get().getZ()); }
    public int maxX() { return Math.max(cfg.pos1.get().getX(), cfg.pos2.get().getX()); }
    public int maxY() { return Math.max(cfg.pos1.get().getY(), cfg.pos2.get().getY()); }
    public int maxZ() { return Math.max(cfg.pos1.get().getZ(), cfg.pos2.get().getZ()); }

    public boolean contains(BlockPos pos) {
        return contains(pos.getX(), pos.getY(), pos.getZ());
    }

    public boolean contains(double x, double y, double z) {
        if (!cfg.useArea.get()) return true;
        return distanceOutside(x, y, z) <= 0.0;
    }

    /** Zero inside the box, otherwise the distance to its surface. Always 0 when the area is off. */
    public double distanceOutside(double x, double y, double z) {
        if (!cfg.useArea.get()) return 0.0;
        // maxX+1 and friends: the corner settings name BLOCKS, and a block spans a
        // whole unit. Treating maxX as the surface would exclude the last block's
        // own volume, which is where a mob standing in the corner lives.
        return LeashPolicy.distanceOutside(x, y, z,
            minX(), minY(), minZ(),
            maxX() + 1.0, maxY() + 1.0, maxZ() + 1.0);
    }

    public BlockPos center() {
        if (!cfg.useArea.get()) return null;
        return new BlockPos(
            (cfg.pos1.get().getX() + cfg.pos2.get().getX()) / 2,
            (cfg.pos1.get().getY() + cfg.pos2.get().getY()) / 2,
            (cfg.pos1.get().getZ() + cfg.pos2.get().getZ()) / 2);
    }

    /** The nearest cell inside the box that the body can actually stand in. */
    public BlockPos findReturnTarget(BlockPos playerPos) {
        if (mc.level == null || !cfg.useArea.get()) return null;

        BlockPos nearest = null;
        double nearestDist = Double.MAX_VALUE;

        for (int y = minY(); y <= maxY(); y++) {
            for (int x = minX(); x <= maxX(); x++) {
                for (int z = minZ(); z <= maxZ(); z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!MovementHelper.isSafeToStandAt(mc.level, pos)) continue;
                    double dist = playerPos.distSqr(pos);
                    if (dist < nearestDist) {
                        nearestDist = dist;
                        nearest = pos;
                    }
                }
            }
        }
        return nearest;
    }
}
```

- [ ] **Step 3: Verify it compiles**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL. If `EntityTypes.ZOMBIE` / `SKELETON` / `SPIDER` do not resolve, check the constant names against `net.minecraft.world.entity.EntityTypes` in this mapping set (26.2 uses official names) and use whatever three common hostiles are there — the choice of defaults is not load-bearing.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/AuraSettings.java \
        src/main/java/ru/smole/addon/feature/superaura/runtime/HuntArea.java
git commit -m "feat(superaura): the settings panel and the hunt area box"
```

---

### Task 12: `EntityScanner`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/EntityScanner.java`

**Interfaces:**
- Consumes: `AuraSettings`, `HuntArea` (Task 11).
- Produces: `EntityScanner(AuraSettings cfg, HuntArea area)` with `boolean acceptable(Entity e)`, `Entity best()`, `boolean inAttackRange(Entity e)`, `boolean visible(Entity e)`, and `static double hitboxDistance(Entity e)`.

**No unit test:** every line of it reads Minecraft state. The filter semantics are lifted from `RightAura:312-352`, which is the behaviour the user already runs.

- [ ] **Step 1: Write `EntityScanner`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/EntityScanner.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.zombie.ZombifiedPiglin;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * Which entities are worth fighting at all.
 *
 * <p>The filter is lifted from {@code RightAura:312-352} — same settings, same
 * meanings — with one addition: a candidate outside the hunt area is refused here
 * rather than in the selector, so nothing downstream ever sees an out-of-area mob.
 *
 * <p>Every range test measures to the nearest point of the HITBOX, never to the
 * entity position. A two-block mob's feet understate how reachable its chest is,
 * and the attack gate and this filter have to agree on what "in range" means or the
 * selector picks targets the driver then refuses to hit.
 */
public final class EntityScanner {

    private final Minecraft mc = Minecraft.getInstance();
    private final AuraSettings cfg;
    private final HuntArea area;

    public EntityScanner(AuraSettings cfg, HuntArea area) {
        this.cfg = cfg;
        this.area = area;
    }

    /** The best candidate under the configured priority, or null. */
    public Entity best() {
        if (mc.player == null || mc.level == null) return null;
        return TargetUtils.get(this::acceptable, cfg.priority.get());
    }

    public boolean acceptable(Entity entity) {
        if (mc.player == null || entity == null) return false;
        if (entity.equals(mc.player) || entity.equals(mc.getCameraEntity())) return false;
        if (!entity.isAlive()) return false;
        if (entity instanceof LivingEntity living && living.isDeadOrDying()) return false;

        if (!cfg.entities.get().contains(entity.getType())) return false;
        if (!area.contains(entity.getX(), entity.getY(), entity.getZ())) return false;
        if (cfg.ignoreNamed.get() && entity.hasCustomName()) return false;

        if (hitboxDistance(entity) > cfg.range.get()) return false;
        if (!visible(entity)) return false;

        if (cfg.ignoreTamed.get()
            && entity instanceof OwnableEntity tameable
            && tameable.getOwner() != null
            && tameable.getOwner().getUUID().equals(mc.player.getUUID())) return false;

        if (cfg.ignorePassive.get()) {
            if (entity instanceof EnderMan enderman && !enderman.isAngry()) return false;
            if (entity instanceof ZombifiedPiglin piglin && !piglin.isAggressive()) return false;
            if (entity instanceof Wolf wolf && !wolf.isAggressive()) return false;
        }

        if (entity instanceof Player player) {
            if (player.isCreative()) return false;
            if (!Friends.get().shouldAttack(player)) return false;
        }

        if (entity instanceof Animal animal) {
            return switch (cfg.mobAgeFilter.get()) {
                case Baby -> animal.isBaby();
                case Adult -> !animal.isBaby();
                case Both -> true;
            };
        }
        return true;
    }

    /** Whether the hit may go out at all: within reach of the hitbox. */
    public boolean inAttackRange(Entity entity) {
        if (entity == null || mc.player == null) return false;
        return hitboxDistance(entity) <= cfg.range.get();
    }

    /** Seen, or close enough that walls-range allows it anyway. */
    public boolean visible(Entity entity) {
        return PlayerUtils.canSeeEntity(entity) || PlayerUtils.isWithin(entity, cfg.wallsRange.get());
    }

    /** Distance from the player position to the nearest point of the entity's box. */
    public static double hitboxDistance(Entity entity) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || entity == null) return Double.MAX_VALUE;
        AABB box = entity.getBoundingBox();
        double x = Mth.clamp(mc.player.getX(), box.minX, box.maxX);
        double y = Mth.clamp(mc.player.getY(), box.minY, box.maxY);
        double z = Mth.clamp(mc.player.getZ(), box.minZ, box.maxZ);
        return Math.sqrt(mc.player.distanceToSqr(x, y, z));
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL. If `net.minecraft.world.entity.animal.wolf.Wolf` or `monster.zombie.ZombifiedPiglin` do not resolve, copy the import lines verbatim from `RightAura.java:36-45` — that file is already correct for this mapping set.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/EntityScanner.java
git commit -m "feat(superaura): candidate filter, measuring range to the hitbox rather than the feet"
```

---

### Task 13: `AuraTargetSelector`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AuraTargetSelector.java`

**Interfaces:**
- Consumes: `EntityScanner` (Task 12), `HuntArea`, `AuraSettings` (Task 11), `TargetStickinessPolicy` (Task 1), `TargetExclusionPolicy` (Task 2), `LeashPolicy` (Task 3).
- Produces: `AuraTargetSelector(AuraSettings cfg, HuntArea area, EntityScanner scanner, TargetExclusionPolicy exclusions)` with `void tick(long nowMs)`, `Entity target()`, `boolean beyondLeash()`, `void onPathFailure(long nowMs)`, `void onPathSuccess()`, `TargetStickinessPolicy.Drop pollDrop()`, `int drops()`, `void reset()`.

**Why `pollDrop` and not a diagnostics reference:** the selector must not know about `AuraDiagnostics` (Task 18) — the counter reads the selector, not the other way round. `pollDrop` returns the last drop reason once and clears it.

- [ ] **Step 1: Write `AuraTargetSelector`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AuraTargetSelector.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import ru.smole.addon.feature.superaura.LeashPolicy;
import ru.smole.addon.feature.superaura.TargetExclusionPolicy;
import ru.smole.addon.feature.superaura.TargetStickinessPolicy;

/**
 * Picks one target and holds it.
 *
 * <p>Sticky on purpose. Re-picking every tick under {@code SortPriority} makes the
 * bot swing at whichever mob drifted closest this instant, spreading damage across a
 * crowd and killing nothing; it also makes the head hop between targets, which is
 * the most visible thing an aura can do. So the pick is held until one of the four
 * conditions in {@code TargetStickinessPolicy} breaks, and the broken one is
 * recorded so the diagnostics can say why.
 */
public final class AuraTargetSelector {

    private final Minecraft mc = Minecraft.getInstance();
    private final AuraSettings cfg;
    private final HuntArea area;
    private final EntityScanner scanner;
    private final TargetExclusionPolicy exclusions;

    private Entity target;
    private TargetStickinessPolicy.Drop pendingDrop = TargetStickinessPolicy.Drop.NONE;
    private int drops;

    public AuraTargetSelector(AuraSettings cfg, HuntArea area,
                              EntityScanner scanner, TargetExclusionPolicy exclusions) {
        this.cfg = cfg;
        this.area = area;
        this.scanner = scanner;
        this.exclusions = exclusions;
    }

    public Entity target() {
        return target;
    }

    public void tick(long nowMs) {
        exclusions.tick(nowMs);
        if (mc.player == null || mc.level == null) {
            target = null;
            return;
        }

        if (target != null) {
            TargetStickinessPolicy.Drop drop = TargetStickinessPolicy.evaluate(
                alive(target),
                exclusions.excluded(target.getId(), nowMs),
                !beyondLeash(),
                area.contains(target.getX(), target.getY(), target.getZ()));

            if (drop != TargetStickinessPolicy.Drop.NONE) {
                if (drop == TargetStickinessPolicy.Drop.DEAD) exclusions.forget(target.getId());
                pendingDrop = drop;
                drops++;
                target = null;
            }
        }

        // Feed the no-damage clock only while a target is actually held: samples taken
        // while we are walking toward it would time it out for the walk, not the fight.
        if (target instanceof LivingEntity living) {
            exclusions.onHealthSample(target.getId(), living.getHealth(), nowMs);
            if (exclusions.excluded(target.getId(), nowMs)) {
                pendingDrop = TargetStickinessPolicy.Drop.EXCLUDED;
                drops++;
                target = null;
            }
        }

        if (target == null) {
            Entity candidate = scanner.best();
            if (candidate != null && !exclusions.excluded(candidate.getId(), nowMs)) {
                target = candidate;
            }
        }
    }

    /** Whether the BODY has been pulled too far outside the hunt area. */
    public boolean beyondLeash() {
        if (mc.player == null || !cfg.useArea.get()) return false;
        double outside = area.distanceOutside(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        return LeashPolicy.beyondLeash(outside, cfg.leashMargin.get());
    }

    public void onPathFailure(long nowMs) {
        if (target != null) exclusions.onPathFailure(target.getId(), nowMs);
    }

    public void onPathSuccess() {
        if (target != null) exclusions.onPathSuccess(target.getId());
    }

    /** The last drop reason, returned once. {@code NONE} when nothing was dropped. */
    public TargetStickinessPolicy.Drop pollDrop() {
        TargetStickinessPolicy.Drop d = pendingDrop;
        pendingDrop = TargetStickinessPolicy.Drop.NONE;
        return d;
    }

    public int drops() {
        return drops;
    }

    public void reset() {
        target = null;
        pendingDrop = TargetStickinessPolicy.Drop.NONE;
        drops = 0;
        exclusions.reset();
    }

    private static boolean alive(Entity e) {
        if (!e.isAlive()) return false;
        return !(e instanceof LivingEntity living) || !living.isDeadOrDying();
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/AuraTargetSelector.java
git commit -m "feat(superaura): hold one target until a named condition breaks"
```

---

### Task 14: `AuraHead`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AuraHead.java`

**Interfaces:**
- Consumes: `AimPointPolicy` (Task 4), `AuraSettings` (Task 11), `ServerAim` with an owner (Task 9), and the reused `EaseRotation`, `RotationSlew`, `RotationJitter`, `GcdQuantizer`, `SweepAimController.wrapDegrees`, `AimSafety`.
- Produces: `AuraHead(AuraSettings cfg, java.util.Random random)` with `void track(Entity target, long nowMs)`, `void applyFrame()`, `Vec3 aimPoint(Entity target)`, `double offAxisDeg(Vec3 point)`, `boolean withinCone(Vec3 point)`, `float yaw()`, `float pitch()`, `void releaseAim()`, `void reset()`.

**No unit test:** the maths it stands on is already tested — `AimPointPolicy` in Task 4, and `EaseRotation` / `RotationSlew` / `GcdQuantizer` / `RotationJitter` by the existing superminer suite. What is left here is Minecraft wiring.

**The two branches, restated:** a target change (or a jump past `HOP_THRESHOLD_DEG`) queues an `EaseRotation` hop — the same Bézier arc the miner throws between blocks. Everything else is `RotationSlew` under the speed ceiling, so the head lags a running mob slightly instead of locking to it.

- [ ] **Step 1: Write `AuraHead`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AuraHead.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import java.util.Random;

import meteordevelopment.meteorclient.utils.player.Rotations;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superaura.AimPointPolicy;
import ru.smole.addon.feature.superminer.AimSafety;
import ru.smole.addon.feature.superminer.BreakAimConePolicy;
import ru.smole.addon.feature.superminer.EaseRotation;
import ru.smole.addon.feature.superminer.GcdQuantizer;
import ru.smole.addon.feature.superminer.RotationJitter;
import ru.smole.addon.feature.superminer.RotationSlew;
import ru.smole.addon.feature.superminer.SweepAimController;
import ru.smole.addon.feature.superminer.runtime.ServerAim;

/**
 * The head, pointed at a mob that is moving.
 *
 * <p>Two branches. A change of target — or any jump past {@code HOP_THRESHOLD_DEG} —
 * goes through {@code EaseRotation}: the same Bézier arc SuperMiner throws between
 * blocks, its duration scaled by the distance covered. Everything else is
 * {@code RotationSlew} under the configured speed ceiling, which is what leaves the
 * head trailing a running mob by a few degrees instead of welded to its hitbox.
 *
 * <p>The aim point itself is normalised hitbox coordinates ({@code AimPointPolicy}),
 * re-drawn on a target change and at random every {@code REPICK_MIN_MS}..
 * {@code REPICK_MAX_MS}. It rides the body between re-draws; that is what stops the
 * crosshair sitting on a mathematically perfect centroid every tick forever.
 *
 * <p>This instance is the {@code ServerAim} owner token. One head, one claim.
 */
public final class AuraHead {

    /** An angular jump larger than this is thrown as an arc, not slewed. */
    private static final float HOP_THRESHOLD_DEG = 25f;
    private static final long HOP_BASE_MS = 150L;
    private static final float HOP_CURVE = 0.35f;

    private static final long REPICK_MIN_MS = 800L;
    private static final long REPICK_MAX_MS = 2000L;

    /** Smoothing time constant for the tracking branch. Matches HeadDriver's feel. */
    private static final float SMOOTHING_SEC = 0.06f;

    /** Degrees of tremor laid over the tracked aim. */
    private static final double TREMOR_AMP_DEG = 0.35;

    private final Minecraft mc = Minecraft.getInstance();
    private final AuraSettings cfg;
    private final Random random;

    private final EaseRotation hop = new EaseRotation();
    private final RotationSlew slew = new RotationSlew();
    private final RotationJitter tremor;

    private float curYaw, curPitch;
    private float wantYaw, wantPitch;
    private boolean primed;

    private int aimedAtId = Integer.MIN_VALUE;
    private double u = 0.5, v = 0.7, w = 0.5;
    private long repickAtMs = Long.MIN_VALUE;

    private long lastFrameMs = Long.MIN_VALUE;

    public AuraHead(AuraSettings cfg, Random random) {
        this.cfg = cfg;
        this.random = random;
        this.tremor = new RotationJitter(random);
    }

    public float yaw() { return curYaw; }
    public float pitch() { return curPitch; }

    /**
     * Choose this tick's wanted angle. Called from the tick, before the frame.
     *
     * @param target the held target, or null to let the head rest where it is
     */
    public void track(Entity target, long nowMs) {
        if (mc.player == null) return;

        if (!primed) {
            curYaw = mc.player.getYRot();
            curPitch = mc.player.getXRot();
            wantYaw = curYaw;
            wantPitch = curPitch;
            primed = true;
        }

        if (target == null) return;

        boolean newTarget = target.getId() != aimedAtId;
        if (newTarget || nowMs >= repickAtMs) {
            repick(nowMs);
            aimedAtId = target.getId();
        }

        Vec3 point = aimPoint(target);
        Vec3 eye = mc.player.getEyePosition();
        float toYaw = yawTo(eye, point);
        float toPitch = pitchTo(eye, point);

        float jump = SweepAimController.angularDistance(wantYaw, wantPitch, toYaw, toPitch);
        wantYaw = toYaw;
        wantPitch = toPitch;

        if (newTarget || jump > HOP_THRESHOLD_DEG) {
            hop.clear();
            hop.queue(EaseRotation.buildHop(curYaw, curPitch, toYaw, toPitch,
                HOP_BASE_MS, cfg.maxTurnSpeed.get(), HOP_CURVE));
            hop.start(curYaw, curPitch, nowMs);
        }
    }

    /** Advance the head and put it on the wire. Called from the render event. */
    public void applyFrame() {
        if (mc.player == null || !primed) return;
        if (!cfg.rotate.get()) {
            releaseAim();
            return;
        }

        long now = System.currentTimeMillis();
        float dt = lastFrameMs == Long.MIN_VALUE ? 0f
            : Math.max(0f, (now - lastFrameMs) / 1000f);
        lastFrameMs = now;

        boolean silent = cfg.silent();
        // In Silent the origin must be the last PUBLISHED angle: the player never
        // moves, so reading it would freeze the origin and the GCD step below would
        // round the same delta every frame. Same reasoning as HeadDriver.
        float originYaw = silent && ServerAim.ownedBy(this) ? curYaw : mc.player.getYRot();
        float originPitch = silent && ServerAim.ownedBy(this) ? curPitch : mc.player.getXRot();

        float outYaw, outPitch;
        if (hop.active()) {
            EaseRotation.Aim a = hop.sample(now);
            outYaw = a.yaw();
            outPitch = a.pitch();
            slew.reset();
        } else {
            tremor.advance(dt);
            float jitteredYaw = wantYaw + (float) tremor.yawOffset(TREMOR_AMP_DEG);
            float jitteredPitch = wantPitch + (float) tremor.pitchOffset(TREMOR_AMP_DEG);
            RotationSlew.Aim a = slew.advance(originYaw, originPitch,
                jitteredYaw, jitteredPitch, dt, SMOOTHING_SEC, cfg.maxTurnSpeed.get().floatValue());
            outYaw = a.yaw();
            outPitch = a.pitch();
        }

        outPitch = AimSafety.sanitizePitch(outPitch, originPitch);

        float gcd = mc.options == null ? 0f
            : GcdQuantizer.quantum(mc.options.sensitivity().get());
        outYaw = GcdQuantizer.quantise(originYaw, outYaw, gcd);
        outPitch = GcdQuantizer.quantise(originPitch, outPitch, gcd);

        if (!AimSafety.isWritable(outYaw, outPitch)) return;

        curYaw = outYaw;
        curPitch = outPitch;

        if (silent) {
            ServerAim.publish(this, outYaw, outPitch);
            Rotations.serverYaw = outYaw;
            Rotations.serverPitch = outPitch;
        } else {
            // rotation-mode is live: a Silent -> Client flip must hand the outgoing
            // rotation back, or LocalPlayerMixin keeps overriding every packet.
            if (ServerAim.ownedBy(this)) ServerAim.release(this);
            mc.player.setYRot(outYaw);
            mc.player.setXRot(outPitch);
            mc.player.setOldRot();
        }
    }

    /** Where on this target the head is pointed, in world space, right now. */
    public Vec3 aimPoint(Entity target) {
        if (target == null || mc.player == null) return null;
        AABB box = target.getBoundingBox();
        Vec3 eye = mc.player.getEyePosition();

        AimPointPolicy.Point wanted = AimPointPolicy.resolve(
            box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, u, v, w);
        AimPointPolicy.Point reachable = AimPointPolicy.clampToReach(
            wanted, eye.x, eye.y, eye.z, cfg.range.get(),
            box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
        return new Vec3(reachable.x(), reachable.y(), reachable.z());
    }

    /** Angle between where the server thinks we look and the point we mean to hit. */
    public double offAxisDeg(Vec3 point) {
        if (point == null || mc.player == null) return 180.0;
        Vec3 eye = mc.player.getEyePosition();
        float y = cfg.silent() ? curYaw : mc.player.getYRot();
        float p = cfg.silent() ? curPitch : mc.player.getXRot();
        Vec3 view = viewVector(y, p);
        return BreakAimConePolicy.offAxisDeg(view.x, view.y, view.z,
            point.x - eye.x, point.y - eye.y, point.z - eye.z);
    }

    public boolean withinCone(Vec3 point) {
        return BreakAimConePolicy.withinCone(offAxisDeg(point), cfg.aimCone.get());
    }

    public void releaseAim() {
        ServerAim.release(this);
    }

    public void reset() {
        hop.clear();
        slew.reset();
        tremor.reset();
        primed = false;
        aimedAtId = Integer.MIN_VALUE;
        repickAtMs = Long.MIN_VALUE;
        lastFrameMs = Long.MIN_VALUE;
        releaseAim();
    }

    private void repick(long nowMs) {
        u = 0.30 + random.nextDouble() * 0.40;
        v = AimPointPolicy.DEFAULT_V_LOW
            + random.nextDouble() * (AimPointPolicy.DEFAULT_V_HIGH - AimPointPolicy.DEFAULT_V_LOW);
        w = 0.30 + random.nextDouble() * 0.40;
        repickAtMs = nowMs + REPICK_MIN_MS
            + (long) (random.nextDouble() * (REPICK_MAX_MS - REPICK_MIN_MS));
    }

    private static float yawTo(Vec3 eye, Vec3 point) {
        double dx = point.x - eye.x, dz = point.z - eye.z;
        return SweepAimController.wrapDegrees(
            (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0));
    }

    private static float pitchTo(Vec3 eye, Vec3 point) {
        double dx = point.x - eye.x, dy = point.y - eye.y, dz = point.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        return (float) -Math.toDegrees(Math.atan2(dy, horiz));
    }

    private static Vec3 viewVector(float yawDeg, float pitchDeg) {
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        double cosPitch = Math.cos(pitch);
        return new Vec3(-Math.sin(yaw) * cosPitch, -Math.sin(pitch), Math.cos(yaw) * cosPitch);
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL. Two things to check if it does not:
- `AimSafety.sanitizePitch(float, float)` and `AimSafety.isWritable(float, float)` — confirm the signatures in `feature/superminer/AimSafety.java` and adapt the two calls if they differ.
- `EaseRotation.sample(long)` returns `Aim`; `active()` is a plain boolean. Both are used above as they are declared.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/AuraHead.java
git commit -m "feat(superaura): a head that arcs onto a new target and trails a running one"
```

---

### Task 15: `AttackDriver`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AttackDriver.java`

**Interfaces:**
- Consumes: `AttackPacePolicy` (Task 6), `CritWindowPolicy` (Task 7), `WeaponChoicePolicy` (Task 8), `AuraSettings` (Task 11), `EntityScanner` (Task 12), `AuraHead` (Task 14).
- Produces: `AttackDriver(AuraSettings cfg, AuraHead head, EntityScanner scanner, java.util.Random random)` with `void tick(Entity target, boolean pathing)`, `void drain()`, `void onSlotChanged()`, `void onTargetLost()`, `void reset()`, and the counters `int hits()`, `int coneMisses()`, `int swaps()`, `int critJumps()`.

**The queue/drain split is the point.** `tick` decides and stores; `drain` is called from `SendMovementPacketsEvent.Post` and does the sending. `AuraHead.applyFrame()` publishes the aim on the render event, so an attack sent from `TickEvent.Pre` would be judged by the server against the previous tick's angle. That is `named-break-ordering` again, and `SuperMiner:494` is the shape being copied.

**No unit test:** every decision it makes is delegated to a policy that already has one. What is left is Minecraft calls.

- [ ] **Step 1: Write `AttackDriver`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AttackDriver.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import meteordevelopment.meteorclient.utils.entity.DamageUtils;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.world.TickRate;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superaura.AttackPacePolicy;
import ru.smole.addon.feature.superaura.CritWindowPolicy;
import ru.smole.addon.feature.superaura.WeaponChoicePolicy;

/**
 * The hit: when it is allowed, what is in hand when it lands, and where it is sent from.
 *
 * <p>{@code tick} decides and queues; {@code drain} sends, from
 * {@code SendMovementPacketsEvent.Post}. The split is not tidiness — {@code AuraHead}
 * publishes the aim on the render event, so an attack sent from the tick would reach
 * the server judged against the PREVIOUS tick's angle. SuperMiner learned this the
 * hard way and drains its named break from the same event ({@code SuperMiner:494}).
 */
public final class AttackDriver {

    private final Minecraft mc = Minecraft.getInstance();
    private final AuraSettings cfg;
    private final AuraHead head;
    private final EntityScanner scanner;
    private final Random random;

    private final AttackPacePolicy pace = new AttackPacePolicy();

    private Entity queued;
    private int switchTimer;
    private int previousSlot = -1;
    private boolean jumpHeld;

    private int hits, coneMisses, swaps, critJumps;

    public AttackDriver(AuraSettings cfg, AuraHead head, EntityScanner scanner, Random random) {
        this.cfg = cfg;
        this.head = head;
        this.scanner = scanner;
        this.random = random;
    }

    public int hits() { return hits; }
    public int coneMisses() { return coneMisses; }
    public int swaps() { return swaps; }
    public int critJumps() { return critJumps; }

    public void tick(Entity target, boolean pathing) {
        queued = null;
        releaseJump();
        if (switchTimer > 0) switchTimer--;

        if (mc.player == null || mc.level == null) return;

        // poll() advances the pace counters and must run every tick, target or not.
        float delayTicks = AttackPacePolicy.effectiveDelayTicks(
            cfg.hitDelay.get(), TickRate.INSTANCE.getTickRate(), cfg.tpsSync.get());
        boolean paced = pace.poll(cfg.paceMode.get(),
            mc.player.getAttackStrengthScale(0.5f), delayTicks);

        if (target == null) return;
        if (!scanner.inAttackRange(target)) return;

        swapIfBetter(target);
        if (switchTimer > 0) return;
        if (!paced) return;

        Vec3 point = head.aimPoint(target);
        if (cfg.rotate.get() && !head.withinCone(point)) {
            coneMisses++;
            return;
        }

        CritWindowPolicy.Verdict verdict = CritWindowPolicy.decide(
            cfg.critMode.get(), pathing, bodyMoving(),
            mc.player.onGround(), mc.player.fallDistance);

        switch (verdict) {
            case ATTACK_NOW -> queued = target;
            case JUMP_THEN_WAIT -> {
                pressJump();
                critJumps++;
            }
            case WAIT_FOR_FALL -> { }
        }
    }

    /** Send the queued hit, now that this tick's rotation is on the wire. */
    public void drain() {
        Entity target = queued;
        queued = null;
        if (target == null || mc.player == null || mc.gameMode == null) return;
        if (!target.isAlive()) return;

        mc.gameMode.attack(mc.player, target);
        if (cfg.swingHand.get()) mc.player.swing(InteractionHand.MAIN_HAND);

        hits++;
        // NoDelay with a spread would defeat the mode's whole purpose, so it draws none.
        int jitter = cfg.paceMode.get() == AttackPacePolicy.Mode.NoDelay
            ? 0 : random.nextInt(AttackPacePolicy.MAX_JITTER_TICKS + 1);
        pace.onHit(jitter);
    }

    /** A slot change went out — from the module's {@code PacketEvent.Send} handler. */
    public void onSlotChanged() {
        switchTimer = cfg.switchDelay.get();
    }

    /** The target is gone: put the hotbar back if we moved it. */
    public void onTargetLost() {
        if (cfg.swapBack.get() && previousSlot >= 0) {
            InvUtils.swap(previousSlot, false);
            previousSlot = -1;
        }
    }

    public void reset() {
        pace.reset();
        queued = null;
        switchTimer = 0;
        previousSlot = -1;
        releaseJump();
        hits = coneMisses = swaps = critJumps = 0;
    }

    private void swapIfBetter(Entity target) {
        if (!cfg.autoSwitch.get() || mc.player == null) return;

        Inventory inventory = mc.player.getInventory();
        int hotbar = Inventory.getSelectionSize();
        int held = inventory.getSelectedSlot();

        List<WeaponChoicePolicy.Candidate> candidates = new ArrayList<>(hotbar);
        for (int slot = 0; slot < hotbar; slot++) {
            ItemStack stack = inventory.getItem(slot);
            // Meteor's model: enchantments against the target's own entity-type tags,
            // the 1.9 charge, and the target's armour. Not re-derived here.
            candidates.add(new WeaponChoicePolicy.Candidate(
                slot, DamageUtils.getAttackDamage(mc.player, target, stack)));
        }

        int pick = WeaponChoicePolicy.best(candidates, held);
        if (pick == WeaponChoicePolicy.STAY || pick == held) return;

        if (previousSlot < 0) previousSlot = held;
        InvUtils.swap(pick, false);
        swaps++;
    }

    private boolean bodyMoving() {
        if (mc.player == null) return false;
        Vec3 v = mc.player.getDeltaMovement();
        return v.x * v.x + v.z * v.z > 1.0E-4;
    }

    private void pressJump() {
        if (mc.options == null) return;
        mc.options.keyJump.setDown(true);
        jumpHeld = true;
    }

    private void releaseJump() {
        if (!jumpHeld || mc.options == null) return;
        mc.options.keyJump.setDown(false);
        jumpHeld = false;
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL. If `DamageUtils.getAttackDamage(LivingEntity, Entity, ItemStack)` does not resolve, check the overloads at `meteor-client/.../utils/entity/DamageUtils.java:160-168` — there is a two-argument form as well, and the three-argument one is the one that takes the weapon.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/AttackDriver.java
git commit -m "feat(superaura): gate the hit on the cone, pace it, and send it after the rotation"
```

---

### Task 16: `AuraWalker`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AuraWalker.java`

**Interfaces:**
- Consumes: `AuraSettings` (Task 11), `AuraHead` (Task 14), and the reused `WalkSteerPolicy`, `TravelGaitPolicy`, `SweepAimController.wrapDegrees`, `ServerAim`, `ClimbProbe`.
- Produces: `AuraWalker(AuraSettings cfg)` with `void moveToward(Vec3 target)`, `void releaseAllKeys()`, `boolean isPlayerMoving()`, `void reset()`, and `static final double ARRIVED_HORIZ_DIST = 1.0`.

**Why not reuse `Walker`:** the miner's is built from `MinerSettings`, `HeadDriver` and `MinerDiagnostics`, and it steers to a block centre while turning the head to a mining target. Steering a body toward a moving `Vec3` while a separate head tracks a hitbox is a different problem with the same primitives, and all three primitives — `WalkSteerPolicy`, `TravelGaitPolicy`, `ClimbProbe` — are reused untouched.

**Arrival distance is 1.0, not the miner's 0.5.** The aura stops when it is close enough to swing, and standing on top of a mob only pushes it around.

- [ ] **Step 1: Write `AuraWalker`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AuraWalker.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superminer.SweepAimController;
import ru.smole.addon.feature.superminer.TravelGaitPolicy;
import ru.smole.addon.feature.superminer.WalkSteerPolicy;
import ru.smole.addon.feature.superminer.runtime.ServerAim;
import ru.smole.addon.pathfinder.ClimbProbe;

/**
 * The body, steered straight at a point.
 *
 * <p>Used for the near case — a mob a few blocks away — where running A* would be
 * a search per second for a route that is "walk forwards". The keys are pressed
 * relative to the angle the SERVER has, not the player's: in Silent the player
 * never turns, so steering off {@code mc.player.getYRot()} would walk sideways.
 * Same reason {@code Walker} reads {@code ServerAim.yaw} everywhere.
 */
public final class AuraWalker {

    /** Close enough to swing. Standing on a mob only shoves it around. */
    public static final double ARRIVED_HORIZ_DIST = 1.0;

    private static final double SPRINT_JUMP_DISTANCE = 6.0;

    private final Minecraft mc = Minecraft.getInstance();
    private final AuraSettings cfg;

    private int hopIndex;

    public AuraWalker(AuraSettings cfg) {
        this.cfg = cfg;
    }

    public void moveToward(Vec3 target) {
        if (mc.player == null || mc.level == null || mc.options == null || target == null) return;

        double dx = target.x - mc.player.getX();
        double dz = target.z - mc.player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);

        if (horiz < ARRIVED_HORIZ_DIST) {
            releaseTravelKeys();
            return;
        }

        float bearing = WalkSteerPolicy.bearingOf(dx, dz);
        if (!Float.isFinite(bearing)) {
            releaseTravelKeys();
            return;
        }

        float steerErr = SweepAimController.wrapDegrees(
            bearing - ServerAim.yaw(mc.player.getYRot()));
        WalkSteerPolicy.Steer steer = WalkSteerPolicy.steer(steerErr);

        BlockPos feet = mc.player.blockPosition();
        Direction travelDir = Direction.fromYRot(bearing);
        ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.level, feet, travelDir);

        TravelGaitPolicy.Gait gait = TravelGaitPolicy.decide(
            horiz, steerErr, mc.player.onGround(),
            ahead.headroomClear(), mc.player.horizontalCollision, ahead.tooTall(),
            false, cfg.allowSprint.get(), cfg.allowJump.get(),
            SPRINT_JUMP_DISTANCE, hopIndex);

        pressSteer(steer);
        mc.options.keySprint.setDown(steer.sprintOk() && gait.sprint());

        // One step up in the way is the common blocker on a mob chase; the gait's own
        // sprint-hop covers distance, this covers the kerb.
        boolean stepUp = cfg.allowJump.get() && mc.player.onGround()
            && mc.player.horizontalCollision && ahead.landingClear() && ahead.headroomClear();
        mc.options.keyJump.setDown(gait.jump() || stepUp);
        if (gait.jump() || stepUp) hopIndex++;
    }

    public boolean isPlayerMoving() {
        if (mc.player == null) return false;
        Vec3 v = mc.player.getDeltaMovement();
        return v.x * v.x + v.z * v.z > 1.0E-4;
    }

    public void releaseAllKeys() {
        releaseTravelKeys();
    }

    public void reset() {
        hopIndex = 0;
        releaseTravelKeys();
    }

    private void pressSteer(WalkSteerPolicy.Steer steer) {
        mc.options.keyUp.setDown(steer.forward());
        mc.options.keyDown.setDown(steer.back());
        mc.options.keyLeft.setDown(steer.strafe() < 0);
        mc.options.keyRight.setDown(steer.strafe() > 0);
    }

    private void releaseTravelKeys() {
        if (mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyJump.setDown(false);
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL. Check `WalkSteerPolicy.Steer.strafe()` is `-1 / 0 / +1` (it is) and that `ClimbProbe.Ahead` exposes `headroomClear()`, `landingClear()`, `tooTall()` — `Walker:79-96` uses all three.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/AuraWalker.java
git commit -m "feat(superaura): steer the body at a moving point, off the angle the server has"
```

---

### Task 17: `AuraPathPilot`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AuraPathPilot.java`

**Interfaces:**
- Consumes: `RepathPolicy` (Task 5), `AuraSettings` (Task 11), `AuraWalker` (Task 16), and the reused `AStarPathfinder`, `PathExecutor`, `PathfindingService`, `ChunkSnapshot`, `BlockStateAccessor`, `WorldPathAccess`, `MovementHelper`.
- Produces: `AuraPathPilot(AuraSettings cfg, AuraWalker walker)` with `void follow(Entity target)`, `boolean pathActive()`, `boolean consumePathFailed()`, `boolean consumePathSucceeded()`, `java.util.List<BlockPos> remainingPath()`, `void reset()`, `void shutdown()`.

**The two consume-flags** are how the selector hears about pathfinding without this class holding a reference to it: the state machine (Task 20) polls them each tick and forwards to `AuraTargetSelector.onPathFailure/onPathSuccess`.

- [ ] **Step 1: Write `AuraPathPilot`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AuraPathPilot.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.superaura.RepathPolicy;
import ru.smole.addon.pathfinder.AStarPathfinder;
import ru.smole.addon.pathfinder.BlockStateAccessor;
import ru.smole.addon.pathfinder.ChunkSnapshot;
import ru.smole.addon.pathfinder.MovementHelper;
import ru.smole.addon.pathfinder.PathExecutor;
import ru.smole.addon.pathfinder.PathfindingService;
import ru.smole.addon.pathfinder.WorldPathAccess;

/**
 * A* to something that is walking away.
 *
 * <p>Three branches by cost. In reach: do not walk. Near and roughly straight
 * ahead: hand the body to {@code AuraWalker}, which costs nothing to re-evaluate
 * every tick and is the common case in a mob grind. Far or blocked: an off-thread
 * search, re-issued only when {@code RepathPolicy} allows it.
 *
 * <p>That throttle is the load-bearing part. Re-issuing whenever the target has
 * moved — which is {@code PathReuse.targetChanged}, the correct rule for blocks —
 * means a search per tick for a walking mob, and a search that takes longer than a
 * tick then never finishes.
 */
public final class AuraPathPilot {

    private static final int PATHFIND_MAX_ITERATIONS = 5000;
    private static final int MAX_FALL_HEIGHT = 3;
    private static final int CHUNK_RADIUS = 4;

    private final Minecraft mc = Minecraft.getInstance();
    private final AuraSettings cfg;
    private final AuraWalker walker;

    private AStarPathfinder pathfinder;
    private PathExecutor executor;
    private PathfindingService service;

    private BlockPos issuedFor;
    private int ticksSinceIssued;
    private boolean pathFailed;
    private boolean pathSucceeded;

    public AuraPathPilot(AuraSettings cfg, AuraWalker walker) {
        this.cfg = cfg;
        this.walker = walker;
    }

    public void reset() {
        pathfinder = new AStarPathfinder(PATHFIND_MAX_ITERATIONS, MAX_FALL_HEIGHT,
            true, cfg.allowJump.get());
        executor = new PathExecutor();
        executor.setAllowJump(cfg.allowJump.get());
        service = new PathfindingService();
        issuedFor = null;
        ticksSinceIssued = 0;
        pathFailed = false;
        pathSucceeded = false;
    }

    public void shutdown() {
        if (pathfinder != null) pathfinder.stop();
        if (service != null) {
            service.requestStop();
            service.shutdown();
            service = null;
        }
        if (executor != null) {
            executor.stop();
            executor.releaseAllKeys();
        }
    }

    public boolean pathActive() {
        return executor != null && executor.isActive();
    }

    public List<BlockPos> remainingPath() {
        return executor == null ? null : executor.getRemainingPath();
    }

    public boolean consumePathFailed() {
        boolean f = pathFailed;
        pathFailed = false;
        return f;
    }

    public boolean consumePathSucceeded() {
        boolean s = pathSucceeded;
        pathSucceeded = false;
        return s;
    }

    /** Drive the body toward {@code target} for one tick. */
    public void follow(Entity target) {
        if (mc.player == null || mc.level == null || target == null) return;
        ticksSinceIssued++;

        Vec3 aimAt = target.position();
        double horiz = Math.hypot(aimAt.x - mc.player.getX(), aimAt.z - mc.player.getZ());

        if (!cfg.usePathfinder.get() || horiz <= cfg.directRange.get()) {
            stopExecutor();
            walker.moveToward(aimAt);
            return;
        }

        BlockPos targetPos = target.blockPosition();
        boolean stuck = executor != null && executor.isActive() && executor.isStuck();
        if (stuck) {
            stopExecutor();
            pathFailed = true;
        }

        double drift = issuedFor == null ? Double.MAX_VALUE
            : Math.sqrt(issuedFor.distSqr(targetPos));
        boolean noActivePath = executor == null || !executor.isActive();

        if (RepathPolicy.shouldRepath(noActivePath, stuck, drift, ticksSinceIssued,
                RepathPolicy.REPATH_DIST, RepathPolicy.REPATH_MIN_TICKS)) {
            issueSearch(targetPos);
        }

        if (executor != null && executor.isActive()) {
            executor.applyMovement(executor.tick());
        } else {
            // Nothing computed yet: keep closing by hand rather than standing still,
            // which is what makes a cold first search invisible instead of a stall.
            walker.moveToward(aimAt);
        }
    }

    private void issueSearch(BlockPos targetPos) {
        if (service == null || pathfinder == null || service.isBusy()) return;

        BlockPos playerPos = mc.player.blockPosition();
        ChunkSnapshot snap = ChunkSnapshot.capture((ClientLevel) mc.level, playerPos, CHUNK_RADIUS);
        int gen = service.bumpGeneration();

        issuedFor = targetPos;
        ticksSinceIssued = 0;

        final BlockPos fPlayer = playerPos, fTarget = targetPos;
        service.submit(() -> {
            try {
                BlockStateAccessor accessor = new BlockStateAccessor(snap);
                WorldPathAccess access = new WorldPathAccess(accessor);
                BlockPos spot = standSpot(accessor, fTarget);
                List<BlockPos> raw = spot == null ? null
                    : pathfinder.findPath(access, fPlayer, spot, service::isStopRequested);
                final List<BlockPos> path = raw == null ? null : pathfinder.smoothPath(access, raw);
                mc.execute(() -> applyResult(gen, path));
            } catch (Throwable t) {
                SmoleAddon.LOG.error("SuperAura off-thread path computation failed", t);
            }
        });
    }

    private void applyResult(int gen, List<BlockPos> path) {
        if (service == null || !service.isCurrent(gen) || executor == null) return;
        if (path == null || path.isEmpty()) {
            pathFailed = true;
            return;
        }
        executor.setPath(path);
        pathSucceeded = true;
    }

    /**
     * Where to stand to hit the target: the target's own cell if it is standable,
     * otherwise a neighbour of it. A mob's cell is usually walkable — it is standing
     * in it — so this succeeds far more often than the miner's equivalent, which has
     * to find a spot with line of sight to a solid block.
     */
    private BlockPos standSpot(BlockStateAccessor accessor, BlockPos target) {
        if (MovementHelper.isSafeToStandAt(mc.level, target)) return target;
        for (BlockPos side : List.of(target.north(), target.south(),
                                     target.east(), target.west())) {
            if (MovementHelper.isSafeToStandAt(mc.level, side)) return side;
        }
        return null;
    }

    private void stopExecutor() {
        if (executor != null && executor.isActive()) {
            executor.stop();
            executor.releaseAllKeys();
        }
        issuedFor = null;
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL. Two things to confirm against `PathPilot.java`, which is the working example of every one of these calls:
- `AStarPathfinder(int, int, boolean, boolean)` and `findPath(access, from, to, stopCheck)` / `smoothPath(access, path)` — `PathPilot:57-63`, `:277-280`.
- `PathfindingService.submit / bumpGeneration / isCurrent / isBusy / isStopRequested / requestStop / shutdown` — `PathPilot:264-286`.
- `standSpot` calls `MovementHelper.isSafeToStandAt(mc.level, …)` from the worker thread. If that reads the live level rather than the snapshot, move the four checks onto `accessor` the way `PathPilot.findMiningPosition` does — a level read off-thread is a crash waiting for a chunk unload.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/AuraPathPilot.java
git commit -m "feat(superaura): chase a moving target with A*, re-issued on a throttle"
```

---

### Task 18: `AuraDiagnostics`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AuraDiagnostics.java`

**Interfaces:**
- Consumes: `AuraState` (Task 1), `TargetStickinessPolicy.Drop` (Task 1), `AuraSettings` (Task 11).
- Produces: `AuraDiagnostics(AuraSettings cfg, java.util.function.Supplier<AuraState> state)` with `void reset()`, `void logConfig()`, `void onKill(long nowMs)`, `void onDrop(TargetStickinessPolicy.Drop drop)`, `void walkBranch(Branch branch)`, `void sample(long nowMs, int hits, int coneMisses, int swaps, int critJumps, int exclusions)`, and `enum Branch { NONE, DIRECT, PATH, ARRIVED }`.

**What it is for:** the same job `MinerDiagnostics` does — the log is how the numbers get tuned afterwards, and every constant in this plan was labelled a starting value for exactly that reason. Kills/min and mean time-to-kill say whether the grind works; the cone-miss share says whether the head is keeping up with the pace; the branch histogram says whether A* is being asked to do work the direct walk should have done.

- [ ] **Step 1: Write `AuraDiagnostics`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AuraDiagnostics.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.superaura.AttackPacePolicy;
import ru.smole.addon.feature.superaura.AuraState;
import ru.smole.addon.feature.superaura.TargetStickinessPolicy;

/**
 * Counters, and a line in the log every few seconds.
 *
 * <p>Every constant in SuperAura shipped as a starting value; this is the instrument
 * that moves them. Kills per minute and mean time-to-kill say whether the grind
 * works at all. The cone-miss share says whether the head is keeping up with the
 * pace — a high one means {@code aim-cone} is too tight or {@code max-turn-speed}
 * too low, and the module is paying for swings it never sends. The branch histogram
 * says whether A* is being asked for work {@code direct-range} should have absorbed.
 */
public final class AuraDiagnostics {

    public enum Branch { NONE, DIRECT, PATH, ARRIVED }

    private static final long DUMP_PERIOD_MS = 15_000L;

    private final AuraSettings cfg;
    private final Supplier<AuraState> state;

    private final Map<Branch, Integer> branches = new EnumMap<>(Branch.class);
    private final Map<TargetStickinessPolicy.Drop, Integer> drops =
        new EnumMap<>(TargetStickinessPolicy.Drop.class);

    private long sessionStartMs = Long.MIN_VALUE;
    private long lastDumpMs = Long.MIN_VALUE;
    private long lastKillMs = Long.MIN_VALUE;

    private int kills;
    private long timeToKillSumMs;

    public AuraDiagnostics(AuraSettings cfg, Supplier<AuraState> state) {
        this.cfg = cfg;
        this.state = state;
    }

    public void reset() {
        branches.clear();
        drops.clear();
        sessionStartMs = Long.MIN_VALUE;
        lastDumpMs = Long.MIN_VALUE;
        lastKillMs = Long.MIN_VALUE;
        kills = 0;
        timeToKillSumMs = 0;
    }

    public void logConfig() {
        if (!cfg.diagnostics.get()) return;
        SmoleAddon.LOG.info("[SuperAura] cfg pace={} crit={} cone={} range={} turn={} direct={} area={} pathfinder={}",
            cfg.paceMode.get(), cfg.critMode.get(), cfg.aimCone.get(), cfg.range.get(),
            cfg.maxTurnSpeed.get(), cfg.directRange.get(), cfg.useArea.get(), cfg.usePathfinder.get());
    }

    public void onKill(long nowMs) {
        kills++;
        if (lastKillMs != Long.MIN_VALUE) timeToKillSumMs += nowMs - lastKillMs;
        lastKillMs = nowMs;
    }

    public void onDrop(TargetStickinessPolicy.Drop drop) {
        if (drop == TargetStickinessPolicy.Drop.NONE) return;
        drops.merge(drop, 1, Integer::sum);
    }

    public void walkBranch(Branch branch) {
        branches.merge(branch, 1, Integer::sum);
    }

    /** Called every tick; dumps at most once per {@code DUMP_PERIOD_MS}. */
    public void sample(long nowMs, int hits, int coneMisses, int swaps,
                       int critJumps, int exclusions) {
        if (!cfg.diagnostics.get()) return;
        if (sessionStartMs == Long.MIN_VALUE) {
            sessionStartMs = nowMs;
            lastDumpMs = nowMs;
            return;
        }
        if (nowMs - lastDumpMs < DUMP_PERIOD_MS) return;
        lastDumpMs = nowMs;

        double minutes = Math.max(1e-6, (nowMs - sessionStartMs) / 60_000.0);
        double killsPerMin = kills / minutes;
        double meanTtk = kills > 1 ? timeToKillSumMs / 1000.0 / (kills - 1) : 0.0;
        int swings = hits + coneMisses;
        double conePct = swings == 0 ? 0.0 : 100.0 * coneMisses / swings;

        SmoleAddon.LOG.info(String.format(Locale.ROOT,
            "[SuperAura] state=%s kills=%d (%.1f/min) ttk=%.1fs hits=%d coneMiss=%d (%.0f%%)"
                + " swaps=%d crits=%d excl=%d branches=%s drops=%s pace=%s",
            state.get(), kills, killsPerMin, meanTtk, hits, coneMisses, conePct,
            swaps, critJumps, exclusions, branches, drops,
            cfg.paceMode.get() == AttackPacePolicy.Mode.NoDelay ? "no-delay" : "paced"));
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/AuraDiagnostics.java
git commit -m "feat(superaura): the log that the tuning pass reads"
```

---

### Task 19: `NotifierFactory` and `AuraNotifications`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/notify/NotifierFactory.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java:196-251` (use the factory instead of its private copy)
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AuraNotifications.java`

**Interfaces:**
- Consumes: `superminer/notify/*`, `SmoleBot`, `AuraSettings` (Task 11).
- Produces: `NotifierFactory.build(SmoleBot bot, java.util.function.IntFunction<java.util.List<String>> chatContext)` returning an `AlertNotifier`; `AuraNotifications(AuraSettings cfg, java.util.function.LongUnaryOperator sessionElapsedMs)` with `void startSession(long)`, `void endSession(long)`, `void onChatLine(String)`, `void poll(long nowMs)`, `void recordKill(long nowMs)`, `void failsafeTripped(FailsafeType, FailsafeReaction, boolean disabling, long nowMs)`, `void noteSessionLimit(double hours)`, `void onDisconnected(String, long)`, `void onGameLeft()`, `java.util.List<NotifyEvent.Field> sessionFields(long nowMs)`.

**A deliberate departure from the spec, flagged.** The spec named three edits to existing code; this is a fourth. `MinerNotifications:214-250` is forty lines of `AlertNotifier` construction — dispatcher, transport wrapper, footer, chat context, id generator — with nothing miner-specific in it but the chat ring it reads. Copying it verbatim into the aura would put the same plumbing in two files, which is what the spec's own reasoning said to avoid; the reason the spec kept notifications per-module was the EVENTS (a kill is not a break), not the transport. So the transport is extracted and both modules use it. The extraction is additive — `MinerNotifications` keeps every method and every event it has.

- [ ] **Step 1: Extract `NotifierFactory`**

`src/main/java/ru/smole/addon/feature/superminer/notify/NotifierFactory.java`:

```java
package ru.smole.addon.feature.superminer.notify;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntFunction;

import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import net.minecraft.client.Minecraft;
import ru.smole.addon.feature.SmoleBot;

/**
 * Builds the {@code AlertNotifier} a module posts through.
 *
 * <p>Every part of this is transport, not policy: the dispatcher, the off-thread
 * post, the footer naming server and player, the timestamp, the attachment id.
 * SuperMiner and SuperAura report different EVENTS — a kill is not a break — but
 * they report them down the same pipe, and one copy of the pipe is enough.
 */
public final class NotifierFactory {

    private NotifierFactory() {}

    /**
     * @param chatContext how the caller supplies the last N chat lines for an embed
     */
    public static AlertNotifier build(SmoleBot bot, IntFunction<List<String>> chatContext) {
        Minecraft mc = Minecraft.getInstance();
        AlertNotifier.Transport transport = bot.transport();
        return new AlertNotifier(
            new AlertDispatcher(),
            bot.screenshots(),
            (url, contentType, body, nowMs) -> MeteorExecutor.execute(
                () -> transport.post(url, contentType, body, nowMs)),
            new AlertNotifier.Context() {
                @Override
                public List<String> chatContext(int lines) {
                    return chatContext.apply(lines);
                }

                @Override
                public String footer() {
                    String server = mc.getCurrentServer() != null
                        ? mc.getCurrentServer().ip : "singleplayer";
                    String who = mc.player != null ? mc.player.getGameProfile().name() : "?";
                    return server + " — " + who;
                }

                @Override
                public String isoTimestamp(long nowMs) {
                    return Instant.now().toString();
                }
            },
            MeteorExecutor::execute,
            () -> "smole" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
    }
}
```

- [ ] **Step 2: Point `MinerNotifications` at it**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java`, replace the whole body of the private `notifier(SmoleBot bot)` method (from `ScreenshotSource source = bot.screenshots();` to the closing brace of the method) with:

```java
        ScreenshotSource source = bot.screenshots();
        if (notifier == null || notifierSource != source) {
            notifierSource = source;
            notifier = NotifierFactory.build(bot, chatWatch::lastLines);
        }
        return notifier;
```

Add `import ru.smole.addon.feature.superminer.notify.NotifierFactory;` and delete any imports left unused by the removal (`java.time.Instant`, `java.util.concurrent.ThreadLocalRandom`, `meteordevelopment.meteorclient.utils.network.MeteorExecutor`, `AlertDispatcher` if nothing else uses it — the compiler's unused-import warnings will not fire, so check each by hand).

Run: `./gradlew build` — expected BUILD SUCCESSFUL, with the whole superminer suite green. This step changes no behaviour; if a test moves, stop and find out why before continuing.

- [ ] **Step 3: Write `AuraNotifications`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AuraNotifications.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongUnaryOperator;

import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.Minecraft;
import ru.smole.addon.desktop.DesktopNotifier;
import ru.smole.addon.feature.SmoleBot;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.failsafe.FailsafeType;
import ru.smole.addon.feature.superminer.notify.AlertNotifier;
import ru.smole.addon.feature.superminer.notify.ChatWatch;
import ru.smole.addon.feature.superminer.notify.HealthWatch;
import ru.smole.addon.feature.superminer.notify.NotifierFactory;
import ru.smole.addon.feature.superminer.notify.NotifyEvent;
import ru.smole.addon.feature.superminer.notify.NotifyKind;
import ru.smole.addon.feature.superminer.notify.ScreenshotSource;
import ru.smole.addon.feature.superminer.notify.Severity;

/**
 * What SuperAura reports, and when.
 *
 * <p>Thin on purpose. The machinery — dispatch, screenshots, chat context, the
 * health hysteresis — is the shared {@code notify} package; what lives here is the
 * list of events an AURA has, which is not the list a miner has. A kill is not a
 * break, and "no kill in N minutes" is not "no block broken in N minutes" even
 * though both mean the grind has stalled.
 */
public final class AuraNotifications {

    private static final int CHAT_RING = 64;
    private static final double LOW_HEALTH_HYSTERESIS = 2.0;

    private final Minecraft mc = Minecraft.getInstance();
    private final AuraSettings cfg;
    private final LongUnaryOperator sessionElapsedMs;

    private final ChatWatch chatWatch = new ChatWatch(CHAT_RING);
    private final HealthWatch healthWatch = new HealthWatch();
    private final DesktopNotifier desktop = DesktopNotifier.createDefault();

    private AlertNotifier notifier;
    private ScreenshotSource notifierSource;

    private long sessionStartMs = Long.MIN_VALUE;
    private long lastKillMs = Long.MIN_VALUE;
    private long lastStatusMs;
    private int kills;

    public AuraNotifications(AuraSettings cfg, LongUnaryOperator sessionElapsedMs) {
        this.cfg = cfg;
        this.sessionElapsedMs = sessionElapsedMs;
    }

    public void startSession(long nowMs) {
        sessionStartMs = nowMs;
        lastKillMs = nowMs;
        lastStatusMs = nowMs;
        kills = 0;
        healthWatch.reset();
        if (cfg.notify.sessionEnabled()) {
            post(NotifyEvent.of(NotifyKind.SessionStart, "SuperAura started", "")
                .withFields(sessionFields(nowMs)));
        }
    }

    public void endSession(long nowMs) {
        if (!cfg.notify.sessionEnabled()) return;
        post(NotifyEvent.of(NotifyKind.SessionEnd, "SuperAura stopped", "")
            .withFields(sessionFields(nowMs)));
    }

    public void recordKill(long nowMs) {
        kills++;
        lastKillMs = nowMs;
    }

    public void onChatLine(String line) {
        chatWatch.record(line);
        if (!cfg.notify.chatEnabled() || mc.player == null) return;
        String self = mc.player.getGameProfile().name();
        if (ChatWatch.isAboutMe(line, self, cfg.notify.chatKeywords())) {
            post(NotifyEvent.of(NotifyKind.Chat, "Mentioned in chat", line)
                .withSeverity(Severity.Warning));
        }
    }

    /** Called every tick. Health, stall and the periodic status embed. */
    public void poll(long nowMs) {
        if (mc.player == null) return;

        switch (healthWatch.poll(mc.player.getHealth(), cfg.notify.lowHealth(),
                LOW_HEALTH_HYSTERESIS)) {
            case LOW_HEALTH -> post(NotifyEvent.of(NotifyKind.LowHealth, "Low health",
                    String.format(Locale.ROOT, "%.1f hp", mc.player.getHealth()))
                .withSeverity(Severity.Warning));
            case DEATH -> post(NotifyEvent.of(NotifyKind.Death, "Died", "")
                .withSeverity(Severity.Critical).withFields(sessionFields(nowMs)));
            case NONE -> { }
        }

        if (cfg.notify.stuckEnabled() && lastKillMs != Long.MIN_VALUE
                && nowMs - lastKillMs >= cfg.notify.stuckMinutes() * 60_000L) {
            lastKillMs = nowMs;
            post(NotifyEvent.of(NotifyKind.Stuck, "SuperAura stalled",
                    "No kill in " + cfg.notify.stuckMinutes() + " min.")
                .withSeverity(Severity.Warning).withFields(sessionFields(nowMs)));
        }

        if (cfg.notify.statusEnabled()
                && nowMs - lastStatusMs >= cfg.notify.statusIntervalMinutes() * 60_000L) {
            lastStatusMs = nowMs;
            post(NotifyEvent.of(NotifyKind.Status, "SuperAura status", "")
                .withFields(sessionFields(nowMs)));
        }
    }

    public void failsafeTripped(FailsafeType type, FailsafeReaction reaction,
                                boolean disabling, long nowMs) {
        if (cfg.failsafeDesktopAlert.get()) {
            desktop.notify("SuperAura failsafe", type.label() + " — " + reaction);
        }
        post(NotifyEvent.of(NotifyKind.Failsafe,
                "Failsafe: " + type.label(),
                disabling ? "Module disabled." : reaction.toString())
            .withSeverity(disabling ? Severity.Critical : Severity.Warning)
            .withFields(sessionFields(nowMs)));
    }

    public void noteSessionLimit(double hours) {
        post(NotifyEvent.of(NotifyKind.SessionEnd, "Session limit reached",
            String.format(Locale.ROOT, "%.1f h budget spent.", hours)));
    }

    public void onDisconnected(String reason, long nowMs) {
        post(NotifyEvent.of(NotifyKind.Disconnect, "Disconnected", reason)
            .withSeverity(Severity.Critical).withFields(sessionFields(nowMs))
            .withoutScreenshot());
    }

    public void onGameLeft() {
        healthWatch.reset();
    }

    public List<NotifyEvent.Field> sessionFields(long nowMs) {
        List<NotifyEvent.Field> fields = new ArrayList<>(4);
        fields.add(new NotifyEvent.Field("Kills", Integer.toString(kills), true));
        if (sessionStartMs != Long.MIN_VALUE) {
            double minutes = Math.max(1e-6, (nowMs - sessionStartMs) / 60_000.0);
            fields.add(new NotifyEvent.Field("Rate",
                String.format(Locale.ROOT, "%.1f/min", kills / minutes), true));
        }
        if (mc.player != null) {
            fields.add(new NotifyEvent.Field("Position",
                String.format(Locale.ROOT, "%.0f %.0f %.0f",
                    mc.player.getX(), mc.player.getY(), mc.player.getZ()), true));
        }
        double limitHours = cfg.sessionLimitHours.get();
        if (limitHours > 0) {
            fields.add(new NotifyEvent.Field("Session",
                String.format(Locale.ROOT, "%.1f/%.1f h",
                    sessionElapsedMs.applyAsLong(nowMs) / 3_600_000.0, limitHours), true));
        }
        return List.copyOf(fields);
    }

    private void post(NotifyEvent event) {
        SmoleBot bot = deliveringBot();
        if (bot == null) return;
        ScreenshotSource source = bot.screenshots();
        if (notifier == null || notifierSource != source) {
            notifierSource = source;
            notifier = NotifierFactory.build(bot, chatWatch::lastLines);
        }
        notifier.post(event, cfg.notify.config(bot.channelEndpoint()),
            bot.imageQuality(), System.currentTimeMillis());
    }

    private SmoleBot deliveringBot() {
        SmoleBot bot = Modules.get().get(SmoleBot.class);
        if (bot == null || !bot.isActive()) return null;
        if (bot.screenshots() == null || bot.transport() == null) return null;
        return bot;
    }
}
```

- [ ] **Step 4: Verify**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. Check the `NotifyKind` constants used above (`SessionStart`, `SessionEnd`, `Chat`, `LowHealth`, `Death`, `Stuck`, `Status`, `Failsafe`, `Disconnect`) against `feature/superminer/notify/NotifyKind.java` and use whatever that enum actually declares — `MinerNotifications` is the reference for which kind goes with which event. Same for `ChatWatch.record` / `lastLines` and `DesktopNotifier.notify`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/notify/NotifierFactory.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java \
        src/main/java/ru/smole/addon/feature/superaura/runtime/AuraNotifications.java
git commit -m "feat(superaura): report kills down the pipe the miner already reports breaks down"
```

---

### Task 20: `AuraStateMachine`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AuraStateMachine.java`

**Interfaces:**
- Consumes: everything from Tasks 11–18.
- Produces: `AuraStateMachine(AuraSettings cfg, HuntArea area, EntityScanner scanner, AuraTargetSelector selector, AuraHead head, AttackDriver attack, AuraWalker walker, AuraPathPilot path, AuraDiagnostics diag)` with `AuraState state()`, `Entity target()`, `void tick(long nowMs)`, `boolean consumeKill()`, `void standDown()`, `void reset()`, `void shutdown()`.

**The order inside the tick is the contract.** Selector before state, state before head, head before movement, movement before the attack decision — and the attack SEND is not here at all, it is the module's `SendMovementPacketsEvent.Post`.

- [ ] **Step 1: Write `AuraStateMachine`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AuraStateMachine.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superaura.AuraState;
import ru.smole.addon.feature.superaura.TargetStickinessPolicy;

/**
 * The tick order, and the four states.
 *
 * <p>{@code RETURNING} outranks everything: a bot that fights its way further out of
 * its area is how a leash-less aura ends up across the map. Below that the split is
 * simply reach — a target in range is fought, one out of range is walked to.
 *
 * <p>What is deliberately NOT here is the attack send. This decides and queues; the
 * module drains from {@code SendMovementPacketsEvent.Post}, after the rotation this
 * tick chose is on the wire.
 */
public final class AuraStateMachine {

    private final Minecraft mc = Minecraft.getInstance();

    private final AuraSettings cfg;
    private final HuntArea area;
    private final EntityScanner scanner;
    private final AuraTargetSelector selector;
    private final AuraHead head;
    private final AttackDriver attack;
    private final AuraWalker walker;
    private final AuraPathPilot path;
    private final AuraDiagnostics diag;

    private AuraState state = AuraState.IDLE;
    private boolean killPending;

    public AuraStateMachine(AuraSettings cfg, HuntArea area, EntityScanner scanner,
                            AuraTargetSelector selector, AuraHead head, AttackDriver attack,
                            AuraWalker walker, AuraPathPilot path, AuraDiagnostics diag) {
        this.cfg = cfg;
        this.area = area;
        this.scanner = scanner;
        this.selector = selector;
        this.head = head;
        this.attack = attack;
        this.walker = walker;
        this.path = path;
        this.diag = diag;
    }

    public AuraState state() {
        return state;
    }

    public Entity target() {
        return selector.target();
    }

    /** True once per kill, for the diagnostics and the notifier. */
    public boolean consumeKill() {
        boolean k = killPending;
        killPending = false;
        return k;
    }

    public void tick(long nowMs) {
        if (mc.player == null || mc.level == null) {
            state = AuraState.IDLE;
            return;
        }

        selector.tick(nowMs);

        TargetStickinessPolicy.Drop drop = selector.pollDrop();
        if (drop != TargetStickinessPolicy.Drop.NONE) {
            diag.onDrop(drop);
            attack.onTargetLost();
            // A target we were holding that is now dead is a kill. It is the only
            // drop reason that means the grind worked, which is why the reason is
            // reported rather than a bare boolean.
            if (drop == TargetStickinessPolicy.Drop.DEAD) killPending = true;
        }

        if (path.consumePathFailed()) selector.onPathFailure(nowMs);
        if (path.consumePathSucceeded()) selector.onPathSuccess();

        Entity target = selector.target();
        state = decideState(target);

        switch (state) {
            case RETURNING -> {
                head.track(null, nowMs);
                BlockPos back = area.findReturnTarget(mc.player.blockPosition());
                if (back == null) {
                    walker.releaseAllKeys();
                    diag.walkBranch(AuraDiagnostics.Branch.NONE);
                } else {
                    walker.moveToward(Vec3.atCenterOf(back));
                    diag.walkBranch(AuraDiagnostics.Branch.DIRECT);
                }
            }
            case FIGHTING -> {
                head.track(target, nowMs);
                walker.releaseAllKeys();
                diag.walkBranch(AuraDiagnostics.Branch.ARRIVED);
            }
            case HUNTING -> {
                head.track(target, nowMs);
                path.follow(target);
                diag.walkBranch(path.pathActive()
                    ? AuraDiagnostics.Branch.PATH : AuraDiagnostics.Branch.DIRECT);
            }
            case IDLE -> {
                head.track(null, nowMs);
                walker.releaseAllKeys();
                diag.walkBranch(AuraDiagnostics.Branch.NONE);
            }
        }

        // Runs in every state: the pace counters must advance whether or not there is
        // anything to hit, or the first hit after a lull comes out on a stale count.
        attack.tick(state == AuraState.FIGHTING ? target : null, path.pathActive());
    }

    private AuraState decideState(Entity target) {
        if (cfg.useArea.get() && cfg.returnToArea.get()
                && !area.contains(mc.player.getX(), mc.player.getY(), mc.player.getZ())) {
            return AuraState.RETURNING;
        }
        if (target == null) return AuraState.IDLE;
        if (scanner.inAttackRange(target) && scanner.visible(target)) return AuraState.FIGHTING;
        return AuraState.HUNTING;
    }

    /** Hands and feet off, aim released. The failsafe and the session limiter call this. */
    public void standDown() {
        walker.releaseAllKeys();
        head.releaseAim();
        if (path != null) path.reset();
    }

    public void reset() {
        state = AuraState.IDLE;
        killPending = false;
        selector.reset();
        head.reset();
        attack.reset();
        walker.reset();
        path.reset();
        diag.reset();
    }

    public void shutdown() {
        standDown();
        path.shutdown();
        attack.reset();
        head.reset();
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run: `./gradlew compileJava`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/AuraStateMachine.java
git commit -m "feat(superaura): four states, and the tick order that keeps the hit behind the rotation"
```

---

### Task 21: `AuraRenderer`, the `SuperAura` module, and registration

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superaura/runtime/AuraRenderer.java`
- Create: `src/main/java/ru/smole/addon/feature/SuperAura.java`
- Modify: `src/main/java/ru/smole/addon/SmoleAddon.java` (one `Modules.get().add(...)` line)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (`onActivate`, the other half of the mutual exclusion)

**Interfaces:**
- Consumes: everything above.
- Produces: the registered module `super-aura`.

- [ ] **Step 1: Write `AuraRenderer`**

`src/main/java/ru/smole/addon/feature/superaura/runtime/AuraRenderer.java`:

```java
package ru.smole.addon.feature.superaura.runtime;

import java.util.List;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class AuraRenderer {

    private static final SettingColor TARGET_SIDE = new SettingColor(255, 0, 0, 40);
    private static final SettingColor TARGET_LINE = new SettingColor(255, 0, 0, 220);
    private static final SettingColor AIM_LINE = new SettingColor(255, 255, 0, 220);
    private static final SettingColor AREA_SIDE = new SettingColor(255, 255, 0, 20);
    private static final SettingColor AREA_LINE = new SettingColor(255, 255, 0, 100);
    private static final SettingColor PATH_LINE = new SettingColor(0, 150, 255, 200);

    private final AuraSettings cfg;
    private final HuntArea area;
    private final AuraHead head;
    private final AuraPathPilot path;

    public AuraRenderer(AuraSettings cfg, HuntArea area, AuraHead head, AuraPathPilot path) {
        this.cfg = cfg;
        this.area = area;
        this.head = head;
        this.path = path;
    }

    public void render(Render3DEvent event, Entity target) {
        if (!cfg.render.get()) return;

        if (target != null) {
            AABB box = target.getBoundingBox();
            event.renderer.box(box, TARGET_SIDE, TARGET_LINE, cfg.shapeMode.get(), 0);

            Vec3 point = head.aimPoint(target);
            if (point != null) {
                double r = 0.08;
                event.renderer.box(new AABB(point.x - r, point.y - r, point.z - r,
                    point.x + r, point.y + r, point.z + r),
                    AIM_LINE, AIM_LINE, cfg.shapeMode.get(), 0);
            }
        }

        if (cfg.useArea.get()) {
            event.renderer.box(new AABB(
                    area.minX(), area.minY(), area.minZ(),
                    area.maxX() + 1.0, area.maxY() + 1.0, area.maxZ() + 1.0),
                AREA_SIDE, AREA_LINE, cfg.shapeMode.get(), 0);
        }

        if (cfg.renderPath.get()) {
            List<BlockPos> remaining = path.remainingPath();
            if (remaining != null) {
                for (int i = 1; i < remaining.size(); i++) {
                    BlockPos a = remaining.get(i - 1), b = remaining.get(i);
                    event.renderer.line(
                        a.getX() + 0.5, a.getY() + 0.5, a.getZ() + 0.5,
                        b.getX() + 0.5, b.getY() + 0.5, b.getZ() + 0.5, PATH_LINE);
                }
            }
        }
    }
}
```

- [ ] **Step 2: Write the module**

`src/main/java/ru/smole/addon/feature/SuperAura.java`:

```java
package ru.smole.addon.feature;

import java.util.EnumMap;
import java.util.Map;
import java.util.Random;

import meteordevelopment.meteorclient.events.entity.player.SendMovementPacketsEvent;
import meteordevelopment.meteorclient.events.game.GameJoinedEvent;
import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;
import ru.smole.addon.event.network.DisconnectEvent;
import ru.smole.addon.feature.superaura.AuraState;
import ru.smole.addon.feature.superaura.TargetExclusionPolicy;
import ru.smole.addon.feature.superaura.runtime.*;
import ru.smole.addon.feature.superminer.failsafe.FailsafeCommandRunner;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.failsafe.FailsafeType;
import ru.smole.addon.feature.superminer.failsafe.SuperMinerFailsafe;
import ru.smole.addon.feature.superminer.notify.ChatWatch;
import ru.smole.addon.feature.superminer.runtime.CommandSink;
import ru.smole.addon.feature.superminer.runtime.MinerClock;
import ru.smole.addon.feature.superminer.runtime.SessionLimiter;

/**
 * Grinds mobs inside an area: the miner's architecture with the block replaced by a
 * moving hitbox.
 *
 * <p>Mutually exclusive with {@code SuperMiner}. Both drive the head and the feet,
 * and {@code ServerAim} can only carry one aim; the owner token there refuses the
 * second writer, but a user who has both switched on wants to be told, not quietly
 * given one of them.
 */
public class SuperAura extends Module {

    private static final float FS_ROTATION_DEG = 10f;
    private static final long FS_ROTATION_ECHO_MS = 1000L;
    private static final double FS_TELEPORT_BLOCKS = 100.0;
    private static final double FS_TELEPORT_ESCAPE_BLOCKS = 10.0;
    private static final double FS_PLAYER_RADIUS = 4.0;
    private static final int FS_PLAYER_HOLD_MS = 6000;
    private static final int FS_CONFIRM_MS = 500;
    private static final int FS_REACT_DELAY_MS = 2000;
    private static final int FS_REACT_DELAY_RANDOM_MS = 1500;
    private static final int FS_PAUSE_SECONDS = 30;
    private static final int FS_ESCALATE_TRIPS = 3;
    private static final long FS_ESCALATE_WINDOW_MS = 900_000L;
    private static final int FS_CHAT_NOISE_TRIPS = 3;
    private static final long FS_CHAT_NOISE_WINDOW_MS = 300_000L;
    private static final long FS_CHAT_NOISE_SPACING_MS = FS_REACT_DELAY_MS + FS_REACT_DELAY_RANDOM_MS;

    private final Random random = new Random();

    final AuraSettings cfg = new AuraSettings(settings);

    private final SessionLimiter sessionLimiter = new SessionLimiter(cfg);

    private final HuntArea area = new HuntArea(cfg);
    private final EntityScanner scanner = new EntityScanner(cfg, area);
    private final TargetExclusionPolicy exclusions = new TargetExclusionPolicy();
    private final AuraTargetSelector selector =
        new AuraTargetSelector(cfg, area, scanner, exclusions);

    private final AuraHead head = new AuraHead(cfg, random);
    private final AttackDriver attack = new AttackDriver(cfg, head, scanner, random);
    private final AuraWalker walker = new AuraWalker(cfg);
    private final AuraPathPilot path = new AuraPathPilot(cfg, walker);

    private final AuraDiagnostics diag =
        new AuraDiagnostics(cfg, () -> this.stateMachine.state());

    private final AuraStateMachine stateMachine = new AuraStateMachine(
        cfg, area, scanner, selector, head, attack, walker, path, diag);

    private final AuraNotifications notifications =
        new AuraNotifications(cfg, sessionLimiter::elapsedMs);

    private final AuraRenderer renderer = new AuraRenderer(cfg, area, head, path);

    private final FailsafeCommandRunner failsafeCommandRunner = new FailsafeCommandRunner(
        () -> cfg.failsafeCommands.get(),
        line -> CommandSink.send(line, "failsafe command"));

    private volatile SuperMinerFailsafe failsafeLayer;
    private boolean lowHealthTripped;

    public SuperAura() {
        super(SmoleAddon.CATEGORY, "super-aura",
            "Grinds mobs in an area: pathfinder to the target, a driven head, and a hit gated on the aim.");
    }

    @Override
    public String getInfoString() {
        String tag = switch (stateMachine.state()) {
            case IDLE -> "Idle";
            case HUNTING -> "Hunt";
            case FIGHTING -> "Fight";
            case RETURNING -> "Return";
        };
        return tag + " " + EntityUtils.getName(stateMachine.target());
    }

    @Override
    public void onActivate() {
        SuperMiner miner = Modules.get().get(SuperMiner.class);
        if (miner != null && miner.isActive()) {
            warning("SuperMiner is on — both drive the head and the feet, so only one may run. Turn it off first.");
            toggle();
            return;
        }

        stateMachine.reset();
        exclusions.reset();
        lowHealthTripped = false;

        if (failsafeLayer == null) {
            failsafeLayer = new SuperMinerFailsafe(mc, random, ChatUtils::warning,
                (x, y, z) -> area.contains(BlockPos.containing(x, y, z)));
        }
        failsafeLayer.reset();

        sessionLimiter.onActivate(nowMs());
        notifications.startSession(nowMs());
        diag.logConfig();
    }

    @Override
    public void onDeactivate() {
        sessionLimiter.onDeactivate(nowMs());
        notifications.endSession(nowMs());
        stateMachine.shutdown();
        if (failsafeLayer != null) failsafeLayer.reset();
        failsafeCommandRunner.onDeactivate();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null) return;

        long now = nowMs();
        notifications.poll(now);

        boolean failsafeHeldBefore = failsafeLayer != null && failsafeLayer.holdsControl(now);
        FailsafeType tripped = failsafeLayer == null ? null : failsafeLayer.tick(failsafeConfig(), now);
        if (failsafeLayer != null && failsafeLayer.pollChatDisarmed()) {
            ChatUtils.warning("SuperAura: chat failsafe disarmed — too many matches. Narrow failsafe-chat-keywords.");
        }
        if (tripped != null) {
            boolean disabling = failsafeLayer.effectiveReaction() == FailsafeReaction.Disable;
            notifications.failsafeTripped(tripped, failsafeLayer.effectiveReaction(), disabling, now);
            failsafeCommandRunner.onCommit(failsafeLayer.effectiveReaction(), now, failsafeHeldBefore);
        }

        switch (failsafeCommandRunner.tick(now)) {
            case IDLE -> { }
            case RUNNING -> { stateMachine.standDown(); return; }
            case FINISHED -> { stateMachine.standDown(); toggle(); return; }
        }

        if (!lowHealthGate()) return;

        switch (sessionLimiter.tick(now)) {
            case RUNNING -> { }
            case SHUTTING_DOWN -> { stateMachine.standDown(); return; }
            case FINISHED -> {
                stateMachine.standDown();
                notifications.noteSessionLimit(cfg.sessionLimitHours.get());
                toggle();
                return;
            }
        }

        boolean failsafeHolding = failsafeLayer != null && failsafeLayer.holdsControl(now);
        if (failsafeHolding) {
            stateMachine.standDown();
            return;
        }

        boolean screenOpen = mc.gui.screen() != null || mc.gui.overlay() != null;
        if (screenOpen) {
            stateMachine.standDown();
            return;
        }

        stateMachine.tick(now);

        if (stateMachine.consumeKill()) {
            diag.onKill(now);
            notifications.recordKill(now);
        }

        diag.sample(now, attack.hits(), attack.coneMisses(), attack.swaps(),
            attack.critJumps(), exclusions.size());
    }

    /**
     * The only survival behaviour in this version. Not a {@code FailsafeType}: adding
     * one would put a trip into SuperMiner's reaction map that the miner never fires.
     * Same reaction vocabulary, same command runner, no shared-code edit.
     *
     * @return whether the tick may continue
     */
    private boolean lowHealthGate() {
        double threshold = cfg.lowHealth.get();
        if (threshold <= 0) {
            lowHealthTripped = false;
            return true;
        }
        float hp = mc.player.getHealth();
        if (hp > threshold + 2.0f) lowHealthTripped = false;
        if (hp > threshold || lowHealthTripped) return !lowHealthTripped;

        lowHealthTripped = true;
        FailsafeReaction reaction = cfg.lowHealthReaction.get();
        warning("SuperAura: health at " + String.format("%.1f", hp) + " — " + reaction + ".");
        if (reaction == FailsafeReaction.AlertOnly) {
            lowHealthTripped = false;
            return true;
        }
        stateMachine.standDown();
        if (reaction == FailsafeReaction.Disable) toggle();
        return false;
    }

    @EventHandler
    private void onSendMovementPackets(SendMovementPacketsEvent.Post event) {
        // The hit goes out here, after this tick's rotation is on the wire. Sent from
        // TickEvent.Pre it would be judged against the previous tick's angle — the
        // named-break-ordering bug, which SuperMiner:494 fixes the same way.
        attack.drain();
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        head.applyFrame();
        renderer.render(event, stateMachine.target());
    }

    @EventHandler
    private void onPacketSend(PacketEvent.Send event) {
        if (event.packet instanceof ServerboundSetCarriedItemPacket) attack.onSlotChanged();
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        SuperMinerFailsafe f = failsafeLayer;
        if (f != null) f.onPacket(event.packet);
    }

    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        SuperMinerFailsafe f = failsafeLayer;
        if (f != null) f.onServerScreen(nowMs());
    }

    @EventHandler
    private void onGameJoined(GameJoinedEvent event) {
        if (failsafeLayer != null) failsafeLayer.onWorldChange(failsafeConfig(), nowMs());
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        notifications.onGameLeft();
        head.releaseAim();
    }

    @EventHandler
    private void onDisconnect(DisconnectEvent event) {
        notifications.onDisconnected(event.getReason(), nowMs());
    }

    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        String line = event.getMessage().getString();
        notifications.onChatLine(line);

        SuperMinerFailsafe f = failsafeLayer;
        if (f == null || mc.player == null) return;
        if (ChatWatch.isAboutMe(line, mc.player.getGameProfile().name(), cfg.failsafeChatKeywords())) {
            f.onChatMention(failsafeConfig(), nowMs());
        }
    }

    private static long nowMs() {
        return MinerClock.nowMs();
    }

    private SuperMinerFailsafe.Config failsafeConfig() {
        return new SuperMinerFailsafe.Config(
            cfg.failsafe.get(),
            cfg.failsafeReaction.get(),
            failsafeReactions(),
            cfg.failsafeRotationCheck.get(),
            cfg.failsafeTeleportCheck.get(),
            cfg.failsafeProximityCheck.get(),
            cfg.failsafeIgnoreFriends.get(),
            cfg.failsafeWorldChangeCheck.get(),
            cfg.failsafeServerScreenCheck.get(),
            cfg.failsafeChatCheck.get(),
            // Mining Fatigue is a miner probe: it invalidates computed break times.
            // It means nothing to an aura, so the check is off rather than exposed.
            false,
            cfg.respectServerRotation.get(),
            FS_ROTATION_DEG,
            FS_ROTATION_ECHO_MS,
            FS_TELEPORT_BLOCKS,
            FS_TELEPORT_ESCAPE_BLOCKS,
            FS_PLAYER_RADIUS,
            FS_PLAYER_HOLD_MS,
            FS_CONFIRM_MS,
            FS_REACT_DELAY_MS,
            FS_REACT_DELAY_RANDOM_MS,
            FS_PAUSE_SECONDS * 1000L,
            FS_ESCALATE_TRIPS,
            FS_ESCALATE_WINDOW_MS,
            FS_CHAT_NOISE_TRIPS,
            FS_CHAT_NOISE_WINDOW_MS,
            FS_CHAT_NOISE_SPACING_MS
        );
    }

    private Map<FailsafeType, FailsafeReaction> failsafeReactions() {
        FailsafeReaction fallback = cfg.failsafeReaction.get();
        EnumMap<FailsafeType, FailsafeReaction> m = new EnumMap<>(FailsafeType.class);
        for (FailsafeType type : FailsafeType.values()) m.put(type, fallback);
        return m;
    }
}
```

- [ ] **Step 3: The other half of the mutual exclusion**

In `src/main/java/ru/smole/addon/feature/SuperMiner.java`, at the very top of `onActivate()` (before `stateMachine.reset();` at line 197), add:

```java
        SuperAura aura = Modules.get().get(SuperAura.class);
        if (aura != null && aura.isActive()) {
            warning("SuperAura is on — both drive the head and the feet, so only one may run. Turn it off first.");
            toggle();
            return;
        }
```

Add `import meteordevelopment.meteorclient.systems.modules.Modules;` if it is not already there.

- [ ] **Step 4: Register the module**

In `src/main/java/ru/smole/addon/SmoleAddon.java`, next to `Modules.get().add(new SuperNuker());`, add:

```java
        Modules.get().add(new SuperAura());
```

`SmoleAddon` already imports `ru.smole.addon.feature.*`, so no import is needed.

- [ ] **Step 5: Build and run the whole suite**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL, every existing test green plus the new `superaura` suite.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superaura/runtime/AuraRenderer.java \
        src/main/java/ru/smole/addon/feature/SuperAura.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java \
        src/main/java/ru/smole/addon/SmoleAddon.java
git commit -m "feat(superaura): the module — failsafe, session, low HP, and mutual exclusion with the miner"
```

---

## Live verification

The tests prove the policies. They cannot prove the module grinds. Before calling
this done:

- [ ] **Step 1:** Build the jar and ship it to the Prism instance — never over a running client.
- [ ] **Step 2:** Turn `diagnostics` on, set a small `Hunt Area` around a mob spawn, and run for at least fifteen minutes.
- [ ] **Step 3:** Read the `[SuperAura]` lines out of the log and check four things:
  - `kills/min` is non-zero and steady, not a burst then nothing (a stall means exclusions or the leash are firing — `drops=` says which).
  - `coneMiss` share is low. A high one means `aim-cone` is tighter than `max-turn-speed` can satisfy: the module is paying for swings it never sends.
  - `branches=` is mostly `DIRECT`. A lot of `PATH` at short range means `direct-range` is set too low and A* is doing work the direct walk should absorb.
  - `excl=` stays small. A growing count means targets are being banned faster than they expire — usually a reach or visibility problem, not a pathfinding one.
- [ ] **Step 4:** Confirm the mutual exclusion by switching SuperMiner on while the aura runs: the miner must refuse and say so.
