# SuperMiner failsafe hardening — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make SuperMiner's failsafe layer see a same-server world move, stop
confusing a mine reset with a staff teleport, react to chat and to server-opened
GUIs, and escalate from Pause to Disable when the same client is probed repeatedly.

**Architecture:** The layer keeps its existing shape — pure, unit-tested detectors
plus one Minecraft-facing plumbing class (`SuperMinerFailsafe`) that translates
world state into their vocabulary and applies what they decide. Three new pure
classes join the four that exist. `SuperMinerFailsafe` gains a per-tick world-key
poll that resolves *before* anything else, so the teleport detector only ever sees
displacement the world verdict did not already explain.

**Tech Stack:** Java 17 source level, Fabric + Meteor Client addon (MC 1.21.11),
JUnit 5, Lombok (compileOnly), Gradle wrapper.

Spec: `docs/superpowers/specs/2026-08-03-superminer-failsafe-hardening-design.md`

## Global Constraints

- **Build with JDK 21.** The machine default is JDK 25, which breaks Lombok's
  annotation processor. Every gradle command in this plan is prefixed
  `JAVA_HOME=$(/usr/libexec/java_home -v 21)`.
- **Never rename or reorder an existing Meteor setting.** Meteor persists a
  setting by group name + setting name; a rename silently resets that value to its
  default on every existing installation. New settings are **appended** to the
  `Failsafe` group, after `failsafe-world-change`.
- **Pure detectors take no Minecraft types and no clock.** Time arrives as a
  `long nowMs` parameter. This is what makes them unit-testable; it is not
  stylistic.
- **`MinerClock.nowMs()` is `System.nanoTime()/1_000_000`.** Monotonic, safe from
  any thread, but *not* epoch-based. Only ever take differences.
- **Anything reached from the netty thread may not read the world or the player.**
  That covers `SuperMinerFailsafe.onPacket` and the new
  `SuperMinerFailsafe.onServerScreen`. They queue or set a volatile; the client
  tick consumes.
- **Line numbers in this plan are indicative, not authoritative.** A parallel effort
  is committing into the same files, and each task shifts the next one's anchors.
  Re-verify every `file:line` reference against the working tree immediately before
  editing, and stop rather than guess if a file has moved.
- **Baseline: 758 tests in 72 classes, all green** (measured 2026-08-03). Verify
  before starting and after every task. Note that piping gradle into `tail`/`grep`
  masks its exit code — read the `BUILD SUCCESSFUL` line, do not trust `$?`.

---

## File structure

**Create (all under `src/main/java/ru/smole/addon/feature/superminer/failsafe/`):**

| File | Responsibility |
|---|---|
| `FailsafeHistory.java` | A sliding time-window ledger of event timestamps. One kind of event per instance. |
| `WorldChangeProbe.java` | Remembers the last world key; says whether the current one is new. |
| `TeleportScopePolicy.java` | Decides whether to arm the teleport probe, and at which of the two thresholds. |

**Create (tests, mirroring the package under `src/test/java/`):**
`FailsafeHistoryTest.java`, `WorldChangeProbeTest.java`, `TeleportScopePolicyTest.java`

**Modify:**

| File | Change |
|---|---|
| `failsafe/FailsafeType.java` | add `SERVER_SCREEN(3)`, `CHAT_MENTION(7)` |
| `failsafe/TeleportProbe.java` | remember the threshold it armed with; drop `poll`'s threshold parameter |
| `failsafe/SuperMinerFailsafe.java` | world poll, screen inbox, chat entry point, escalation, `effectiveReaction()`, diag token |
| `runtime/MinerSettings.java` | 3 new settings, `failsafe-teleport` default flip, 2 rewritten descriptions |
| `runtime/MinerDiagnostics.java` | `fs` token on the diag line |
| `runtime/MinerNotifications.java` | `chatTriggerDisarmed` alert |
| `feature/SuperMiner.java` | constants, `failsafeConfig()`, area test, screen + chat handlers, effective reaction |
| `test/.../TeleportProbeTest.java` | update `poll` call sites; add the armed-threshold regression |
| `test/.../FailsafeArbiterTest.java` | priority cases for the two new types |

---

## Task 0: Confirm the baseline

- [ ] **Step 1: Run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: `BUILD SUCCESSFUL`. If it fails, stop and report — every later task's
"tests pass" gate is meaningless otherwise.

---

## Task 1: `FailsafeHistory`

A sliding-window count of *when* something happened. Deliberately type-free: two
instances are used (committed trips, and chat suspicions), and giving it a
`FailsafeType` parameter would mean one of them carried a field it never varied.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeHistory.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/failsafe/FailsafeHistoryTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `void record(long nowMs)`, `int countWithin(long windowMs, long nowMs)`,
  `void reset()`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/failsafe/FailsafeHistoryTest.java`:

```java
package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The ledger behind two rules that both hinge on "how often lately": promoting a
 * Pause to a Disable when the same client keeps getting probed, and disarming the
 * chat trigger when it turns out to match a routine server broadcast.
 */
class FailsafeHistoryTest {

    private static final long WINDOW = 10_000L;

    @Test
    void an_empty_ledger_counts_nothing() {
        assertEquals(0, new FailsafeHistory().countWithin(WINDOW, 5_000L));
    }

    @Test
    void entries_inside_the_window_are_counted() {
        FailsafeHistory h = new FailsafeHistory();
        h.record(1_000L);
        h.record(2_000L);
        h.record(3_000L);
        assertEquals(3, h.countWithin(WINDOW, 5_000L));
    }

    @Test
    void entries_older_than_the_window_fall_out() {
        FailsafeHistory h = new FailsafeHistory();
        h.record(1_000L);
        h.record(2_000L);
        h.record(30_000L);
        assertEquals(1, h.countWithin(WINDOW, 35_000L),
            "only the 30s entry is inside a 10s window ending at 35s");
    }

    @Test
    void an_entry_exactly_on_the_window_edge_still_counts() {
        // The boundary has to be decided one way and stay decided: an escalation
        // that flickers on a millisecond is worse than either answer.
        FailsafeHistory h = new FailsafeHistory();
        h.record(5_000L);
        assertEquals(1, h.countWithin(WINDOW, 15_000L));
        assertEquals(0, h.countWithin(WINDOW, 15_001L));
    }

    @Test
    void a_zero_window_counts_only_this_instant() {
        FailsafeHistory h = new FailsafeHistory();
        h.record(5_000L);
        assertEquals(1, h.countWithin(0L, 5_000L));
        assertEquals(0, h.countWithin(0L, 5_001L));
    }

    @Test
    void reset_empties_it() {
        FailsafeHistory h = new FailsafeHistory();
        h.record(1_000L);
        h.reset();
        assertEquals(0, h.countWithin(WINDOW, 1_000L));
    }

    @Test
    void the_ledger_does_not_grow_without_bound() {
        // A session runs for hours; a detector that fires in a loop must not turn
        // the ledger into a leak.
        FailsafeHistory h = new FailsafeHistory();
        for (int i = 0; i < 10_000; i++) h.record(i);
        assertEquals(FailsafeHistory.MAX_ENTRIES, h.size());
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*FailsafeHistoryTest"`
Expected: compilation failure — `FailsafeHistory` does not exist.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeHistory.java`:

```java
package ru.smole.addon.feature.superminer.failsafe;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * How often something has happened lately.
 *
 * <p>Two rules in the failsafe layer are rate rules rather than event rules, and
 * both are here for the same reason: a single occurrence is ordinary and a burst
 * is not. A staff member who probes the same client three times in a quarter of an
 * hour is working on it deliberately, and answering that with three identical
 * pauses is a stronger signal than the one the arbiter's jitter was added to hide.
 * A chat trigger that matches three times in five minutes is not catching staff, it
 * is matching a server broadcast, and leaving it armed wedges the module.
 *
 * <p>Deliberately holds no event type. Each instance tracks one kind of event; a
 * type field would be constant in every instance that exists.
 *
 * <p>Pure; time is passed in as {@code nowMs}.
 */
public final class FailsafeHistory {

    /** Bound, so a detector stuck in a loop cannot grow this for a whole session.
     *  Far above any threshold anyone would set — this is a leak guard, not a
     *  policy. */
    static final int MAX_ENTRIES = 64;

    private final Deque<Long> entries = new ArrayDeque<>();

    public void record(long nowMs) {
        entries.addLast(nowMs);
        while (entries.size() > MAX_ENTRIES) entries.removeFirst();
    }

    /**
     * @param windowMs how far back to look; an entry exactly {@code windowMs} old
     *                 counts, one a millisecond older does not
     * @return entries recorded in {@code [nowMs - windowMs, nowMs]}
     */
    public int countWithin(long windowMs, long nowMs) {
        long cutoff = nowMs - Math.max(0L, windowMs);
        int n = 0;
        for (long at : entries) {
            if (at >= cutoff && at <= nowMs) n++;
        }
        return n;
    }

    int size() {
        return entries.size();
    }

    public void reset() {
        entries.clear();
    }
}
```

- [ ] **Step 4: Run the test and watch it pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*FailsafeHistoryTest"`
Expected: `BUILD SUCCESSFUL`, 7 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeHistory.java \
        src/test/java/ru/smole/addon/feature/superminer/failsafe/FailsafeHistoryTest.java
git commit -m "$(cat <<'EOF'
feat(superminer): add FailsafeHistory, a sliding-window trip ledger

Backs two rate rules the layer is about to gain: escalating a repeated
Pause to a Disable, and disarming a chat trigger that turns out to match
a routine server broadcast.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 2: `WorldChangeProbe`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/failsafe/WorldChangeProbe.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/failsafe/WorldChangeProbeTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `enum WorldChangeProbe.Verdict { FIRST, SAME, CHANGED }`,
  `Verdict observe(String worldKey)`, `String current()`, `void reset()`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/failsafe/WorldChangeProbeTest.java`:

```java
package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.failsafe.WorldChangeProbe.Verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class WorldChangeProbeTest {

    private static final String MINE = "minecraft:mineworld";
    private static final String JAIL = "minecraft:jail";

    @Test
    void the_first_world_primes_and_does_not_trip() {
        assertEquals(Verdict.FIRST, new WorldChangeProbe().observe(MINE));
    }

    @Test
    void staying_put_never_trips() {
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        assertEquals(Verdict.SAME, p.observe(MINE));
        assertEquals(Verdict.SAME, p.observe(MINE));
    }

    @Test
    void a_different_world_trips_exactly_once() {
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        assertEquals(Verdict.CHANGED, p.observe(JAIL));
        assertEquals(Verdict.SAME, p.observe(JAIL),
            "the second tick in the new world is not a second change");
    }

    @Test
    void going_back_is_also_a_change() {
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        p.observe(JAIL);
        assertEquals(Verdict.CHANGED, p.observe(MINE));
    }

    @Test
    void an_absent_world_is_ignored_rather_than_recorded() {
        // mc.world is briefly null around a disconnect. Recording that as the
        // current key would make the first tick back in the SAME world read as a
        // change, and pause the miner every time the connection hiccuped.
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        assertEquals(Verdict.SAME, p.observe(null));
        assertEquals(Verdict.SAME, p.observe("  "));
        assertEquals(Verdict.SAME, p.observe(MINE));
    }

    @Test
    void reset_re_primes_without_tripping() {
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        p.reset();
        assertNull(p.current());
        assertEquals(Verdict.FIRST, p.observe(JAIL),
            "after a reset the next world is a first sighting, not an intervention");
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*WorldChangeProbeTest"`
Expected: compilation failure — `WorldChangeProbe` does not exist.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/failsafe/WorldChangeProbe.java`:

```java
package ru.smole.addon.feature.superminer.failsafe;

/**
 * Whether the world under us is the one we were in a moment ago.
 *
 * <p>The layer's world signal used to be Meteor's {@code GameJoinedEvent} alone,
 * which fires on the full login handshake. A move between two worlds of the
 * <em>same</em> server does not send one — it sends a respawn — so a warp to a jail
 * world, a Multiverse hop or a nether portal tripped nothing at all. Comparing the
 * client's own world key each tick catches every one of them regardless of which
 * packet carried it, and CraftBukkit gives each extra world its own key, so this is
 * not limited to the three vanilla dimensions.
 *
 * <p>The key is held as an opaque string precisely so this class stays pure and
 * testable; the caller stringifies {@code mc.world.getRegistryKey()}.
 */
public final class WorldChangeProbe {

    public enum Verdict {
        /** The observation that primed the probe. Not an intervention. */
        FIRST,
        SAME,
        CHANGED
    }

    private String key;

    /**
     * @param worldKey the current world's key; null or blank is ignored outright —
     *                 state untouched, {@link Verdict#SAME} returned. {@code mc.world}
     *                 is briefly null around a disconnect, and recording that as the
     *                 current key would make the first tick back in the same world
     *                 read as a change.
     */
    public Verdict observe(String worldKey) {
        if (worldKey == null || worldKey.isBlank()) return Verdict.SAME;
        if (key == null) {
            key = worldKey;
            return Verdict.FIRST;
        }
        if (key.equals(worldKey)) return Verdict.SAME;
        key = worldKey;
        return Verdict.CHANGED;
    }

    /** The last world key observed, or null before the first sighting. */
    public String current() {
        return key;
    }

    public void reset() {
        key = null;
    }
}
```

- [ ] **Step 4: Run the test and watch it pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*WorldChangeProbeTest"`
Expected: `BUILD SUCCESSFUL`, 6 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/WorldChangeProbe.java \
        src/test/java/ru/smole/addon/feature/superminer/failsafe/WorldChangeProbeTest.java
git commit -m "$(cat <<'EOF'
feat(superminer): add WorldChangeProbe

The layer's only world signal was GameJoinedEvent, which fires on the full
login handshake. A move between two worlds of the same server sends a
respawn instead, so a warp to another world tripped nothing.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 3: `TeleportProbe` remembers the threshold it armed with

Preparation for the two-threshold teleport check. Today `poll` re-reads the
threshold from its caller; once the caller can arm at 10 or at 100, arming at 10
and polling at 100 would read every escape teleport as `REVERTED`.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/TeleportProbe.java:19-54`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java:283` (call site)
- Test: `src/test/java/ru/smole/addon/feature/superminer/failsafe/TeleportProbeTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `Verdict poll(long nowMs, double curX, double curY, double curZ)` —
  the trailing `double thresholdBlocks` parameter is **removed**. `onServerPosition`
  is unchanged in signature.

- [ ] **Step 1: Write the failing test**

Add to `TeleportProbeTest`, and update **every existing `poll(...)` call in the
file** by deleting its trailing `THRESHOLD` argument:

```java
    @Test
    void the_threshold_it_armed_with_is_the_one_it_judges_by() {
        // Armed by a short hop that landed outside the mining area — the caller
        // uses a low bar for those. Judging it later against the high in-area bar
        // would call a teleport that plainly stuck a revert.
        TeleportProbe p = new TeleportProbe();
        assertTrue(p.onServerPosition(25, 64, 10, 10, 64, 10, 0L, 10.0, CONFIRM));
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM, 25, 64, 10));
    }

    @Test
    void a_burst_of_mixed_thresholds_is_judged_by_the_loosest() {
        // Two server positions inside one confirmation window, armed at different
        // bars. The displacement that qualified at the low bar is the one that
        // mattered, so the low bar is what persistence is measured against.
        TeleportProbe p = new TeleportProbe();
        assertTrue(p.onServerPosition(25, 64, 10, 10, 64, 10, 0L, 10.0, CONFIRM));
        assertTrue(p.onServerPosition(200, 64, 10, 10, 64, 10, 10L, 100.0, CONFIRM));
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM + 10L, 25, 64, 10),
            "15 blocks from the original spot clears the 10 bar it first armed at");
    }
```

- [ ] **Step 2: Run it and watch it fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*TeleportProbeTest"`
Expected: compilation failure — `poll` still takes four arguments.

- [ ] **Step 3: Write the implementation**

In `TeleportProbe.java`, add the field beside the existing snapshot fields:

```java
    private double armedThreshold;
```

In `onServerPosition`, after the `if (!armed) { ... }` block and before `armed = true;`:

```java
        // Across a burst the LOOSEST bar wins. The two bars mean "inside the mine"
        // and "thrown out of it"; if either qualified, the displacement is real, and
        // judging persistence by the stricter one would discard the very case the
        // looser bar exists to catch.
        armedThreshold = armed ? Math.min(armedThreshold, thresholdBlocks) : thresholdBlocks;
```

Replace `poll` entirely:

```java
    /** Verdict for this instant, given where we actually are now. Terminal verdicts
     *  disarm, so each is delivered exactly once. Judged against the threshold this
     *  probe armed with, not whatever the caller would use today. */
    public Verdict poll(long nowMs, double curX, double curY, double curZ) {
        if (!armed) return Verdict.NONE;
        if (nowMs < dueMs) return Verdict.PENDING;
        armed = false;
        return distance(snapX, snapY, snapZ, curX, curY, curZ) >= armedThreshold
            ? Verdict.PERSISTED : Verdict.REVERTED;
    }
```

In `SuperMinerFailsafe.java:283`, drop the trailing argument:

```java
        TeleportProbe.Verdict tp = teleportProbe.poll(nowMs, curX, curY, curZ);
```

- [ ] **Step 4: Run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: `BUILD SUCCESSFUL`. Every previously green test stays green.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/TeleportProbe.java \
        src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java \
        src/test/java/ru/smole/addon/feature/superminer/failsafe/TeleportProbeTest.java
git commit -m "$(cat <<'EOF'
fix(superminer): TeleportProbe judges by the threshold it armed with

poll() re-read the threshold from its caller. With the two-bar teleport
check about to land, arming at 10 and polling at 100 would read every
escape teleport as a revert.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 4: `TeleportScopePolicy`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/failsafe/TeleportScopePolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/failsafe/TeleportScopePolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `record TeleportScopePolicy.Decision(boolean arm, double thresholdBlocks)`,
  `static Decision decide(boolean sameWorldEnabled, boolean insideArea, double normalBlocks, double escapeBlocks)`.

Note: the policy takes **no** `worldChanged` flag. Suppressing a cross-world
comparison is structural — `SuperMinerFailsafe.tick` takes an early exit on a world
change and the probe is never reached — not a policy input.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/failsafe/TeleportScopePolicyTest.java`:

```java
package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.failsafe.TeleportScopePolicy.Decision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rule that finally makes the teleport check usable on a mine that resets by
 * teleporting you. It shipped disabled for exactly one reason: at a flat 10-block
 * bar, the every-cycle reset tripped it, and a detector drowned by its own false
 * positives detects nothing.
 */
class TeleportScopePolicyTest {

    private static final double NORMAL = 100.0;
    private static final double ESCAPE = 10.0;

    private static Decision decide(boolean enabled, boolean insideArea) {
        return TeleportScopePolicy.decide(enabled, insideArea, NORMAL, ESCAPE);
    }

    @Test
    void a_disabled_check_never_arms() {
        assertFalse(decide(false, true).arm());
        assertFalse(decide(false, false).arm());
    }

    @Test
    void inside_the_mine_the_bar_is_the_high_one() {
        // The reset lifts the player 10-60 blocks and leaves them in their own mine.
        // 100 clears that with margin.
        Decision d = decide(true, true);
        assertTrue(d.arm());
        assertEquals(NORMAL, d.thresholdBlocks());
    }

    @Test
    void thrown_out_of_the_mine_the_bar_drops() {
        // Landing outside the configured area is something the reset never does, so
        // a much shorter hop is already meaningful.
        Decision d = decide(true, false);
        assertTrue(d.arm());
        assertEquals(ESCAPE, d.thresholdBlocks());
    }

}
```

> **Corrected during execution.** This test originally carried a fourth case,
> `with_no_area_configured_only_the_high_bar_exists()`, asserting
> `decide(true, true).thresholdBlocks() == NORMAL`. Review caught that its inputs
> are byte-identical to `inside_the_mine_the_bar_is_the_high_one` and its
> assertions a strict subset, so it could not fail independently under any
> implementation — while its name promised coverage of a scenario (`use-area`
> off) that the test never touched, since `MiningArea` does not appear in a pure
> class. The human ruled the finding governs; the case was deleted. The real
> `MiningArea.contains` interaction is exercised in Task 7, where an actual area
> predicate exists.

- [ ] **Step 2: Run it and watch it fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*TeleportScopePolicyTest"`
Expected: compilation failure — `TeleportScopePolicy` does not exist.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/failsafe/TeleportScopePolicy.java`:

```java
package ru.smole.addon.feature.superminer.failsafe;

/**
 * Whether a server-imposed move is worth arming the teleport probe for, and how far
 * it has to be.
 *
 * <p>The check shipped disabled, and its own setting description told the operator
 * to leave it that way. The reason was a single flat threshold: a mine that resets
 * by teleporting the player upward every cycle tripped it every cycle. The fix is
 * not a bigger number, it is a second question — <em>where</em> did it put you.
 *
 * <ul>
 *   <li><b>Inside your own mine</b> — the reset's own territory. The bar has to sit
 *       above whatever the reset moves you, so it is high.</li>
 *   <li><b>Outside it</b> — something the reset never does. A much shorter hop is
 *       already an answer.</li>
 * </ul>
 *
 * <p>A cross-world move is not represented here. Coordinates in two different worlds
 * are not commensurable, so the caller resolves the world verdict first and never
 * reaches this class on a tick the world changed.
 *
 * <p>Pure.
 */
public final class TeleportScopePolicy {

    /** @param thresholdBlocks meaningless when {@code arm} is false */
    public record Decision(boolean arm, double thresholdBlocks) { }

    private static final Decision STAND_DOWN = new Decision(false, 0);

    private TeleportScopePolicy() { }

    /**
     * @param sameWorldEnabled the operator armed the same-world teleport check
     * @param insideArea       the DESTINATION is inside the configured mining area.
     *                         Always true when {@code use-area} is off, which is what
     *                         makes free-Sweep fall through to the high bar.
     * @param normalBlocks     bar for a destination inside the area
     * @param escapeBlocks     bar for a destination outside it
     */
    public static Decision decide(boolean sameWorldEnabled, boolean insideArea,
                                  double normalBlocks, double escapeBlocks) {
        if (!sameWorldEnabled) return STAND_DOWN;
        return new Decision(true, insideArea ? normalBlocks : escapeBlocks);
    }
}
```

- [ ] **Step 4: Run the test and watch it pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*TeleportScopePolicyTest"`
Expected: `BUILD SUCCESSFUL`, 3 tests (see the correction note above).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/TeleportScopePolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/failsafe/TeleportScopePolicyTest.java
git commit -m "$(cat <<'EOF'
feat(superminer): add TeleportScopePolicy

Two bars instead of one: a high one for a destination inside your own
mine, where the reset lives, and a low one for a destination outside it,
which the reset never produces.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 5: Two new `FailsafeType` members

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeType.java:12-27`
- Test: `src/test/java/ru/smole/addon/feature/superminer/failsafe/FailsafeArbiterTest.java`

**Interfaces:**
- Produces: `FailsafeType.SERVER_SCREEN` (priority 3, label `"server screen"`),
  `FailsafeType.CHAT_MENTION` (priority 7, label `"chat mention"`).

- [ ] **Step 1: Write the failing test**

Append to `FailsafeArbiterTest`:

```java
    @Test
    void a_server_opened_screen_outranks_a_forced_rotation() {
        // A menu opened on you has no benign reading; a rotation might still be a
        // resync. Report the cause with the narrower explanation.
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.FORCED_ROTATION, 0L, BASE, JITTER);
        a.suspect(FailsafeType.SERVER_SCREEN, 0L, BASE, JITTER);
        assertEquals(FailsafeType.SERVER_SCREEN, a.poll(BASE + JITTER));
    }

    @Test
    void a_world_change_still_outranks_a_server_screen() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.SERVER_SCREEN, 0L, BASE, JITTER);
        a.suspect(FailsafeType.WORLD_CHANGE, 0L, BASE, JITTER);
        assertEquals(FailsafeType.WORLD_CHANGE, a.poll(BASE + JITTER));
    }

    @Test
    void a_chat_mention_loses_to_everything_else() {
        // The loosest signal in the layer. If staff both wrote to you and turned
        // your head, the head is the fact worth reporting.
        for (FailsafeType other : FailsafeType.values()) {
            if (other == FailsafeType.CHAT_MENTION) continue;
            FailsafeArbiter a = arbiter();
            a.suspect(FailsafeType.CHAT_MENTION, 0L, BASE, JITTER);
            a.suspect(other, 0L, BASE, JITTER);
            assertEquals(other, a.poll(BASE + JITTER),
                other + " should outrank a chat mention");
        }
    }

    @Test
    void a_chat_mention_alone_still_commits() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.CHAT_MENTION, 0L, BASE, JITTER);
        assertEquals(FailsafeType.CHAT_MENTION, a.poll(BASE + JITTER));
    }
```

- [ ] **Step 2: Run it and watch it fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*FailsafeArbiterTest"`
Expected: compilation failure — `SERVER_SCREEN` and `CHAT_MENTION` do not exist.

- [ ] **Step 3: Write the implementation**

Replace the enum constants in `FailsafeType.java` with, in priority order:

```java
    /** The world went away under us: a warp, a dimension change, a server move.
     *  Ranked first because every other symptom is downstream of it. */
    WORLD_CHANGE(2, "world change"),

    /** The server opened a container on us — a captcha, a check panel, a verify
     *  menu. Ranked just below a world change because it has no benign reading:
     *  the client's own screens send no such packet, so somebody did this. */
    SERVER_SCREEN(3, "server screen"),

    /** The server pointed our head somewhere we did not. The classic staff probe:
     *  a bot snaps straight back, a human takes 200-400 ms and lands elsewhere. */
    FORCED_ROTATION(4, "forced rotation"),

    /** The server moved us. Ranked below rotation because a forced rotation is the
     *  more specific signal when both fire together. */
    TELEPORT(5, "teleport"),

    /** Another player has been standing on top of us. */
    PLAYER_NEARBY(6, "player nearby"),

    /** Somebody said our name, or matched a keyword we armed. Ranked last on
     *  purpose: it is the loosest signal in the layer, and a staff member who both
     *  wrote to us and turned our head has told us something more specific than the
     *  message did. */
    CHAT_MENTION(7, "chat mention");
```

- [ ] **Step 4: Run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeType.java \
        src/test/java/ru/smole/addon/feature/superminer/failsafe/FailsafeArbiterTest.java
git commit -m "$(cat <<'EOF'
feat(superminer): add SERVER_SCREEN and CHAT_MENTION failsafe types

Priorities placed either side of the existing set: a menu opened on you
outranks a forced rotation, a chat line loses to everything.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 6: Settings

Three new settings, one default flip, two rewritten descriptions. No unit test —
Meteor settings need a bootstrapped client — so the gate is compilation plus a
careful read of the constraint at the top of this plan: **append only, never rename
or reorder.**

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java`
  (field block `:106-113`, imports at `:1-20`, Failsafe declarations `:449-510`)

> **Line numbers re-verified 2026-08-03 after a parallel commit (4490ed7) added a
> `failsafe-desktop-alert` setting to this same group.** That setting is now the
> LAST one in the Failsafe group (declared `:504-510`, field at `:113`). Everything
> this task appends goes **after it**, not after `failsafe-world-change`.

**Interfaces:**
- Produces: `cfg.failsafeServerScreenCheck` (`Setting<Boolean>`),
  `cfg.failsafeChatCheck` (`Setting<Boolean>`),
  `cfg.failsafeChatKeywordList` (`Setting<List<String>>`),
  `cfg.failsafeChatKeywords()` → `ChatKeywords` (compiled, cached).

- [ ] **Step 1: Add the imports**

In `MinerSettings.java`, add to the import block:

```java
import meteordevelopment.meteorclient.settings.StringListSetting;
import ru.smole.addon.feature.superminer.notify.ChatKeywords;
```

- [ ] **Step 2: Declare the fields**

After `public final Setting<Boolean> failsafeDesktopAlert;` (`:113`, the last
field in the Failsafe block):

```java
    public final Setting<Boolean> failsafeServerScreenCheck;
    public final Setting<Boolean> failsafeChatCheck;
    public final Setting<List<String>> failsafeChatKeywordList;

    /** Compiled from {@link #failsafeChatKeywordList}, recompiled only when the
     *  operator edits it. Deliberately NOT the notify list: an over-broad entry
     *  there merely swallows alerts, whereas the same entry here would pause the
     *  module on every chat line. */
    private ChatKeywords compiledFailsafeKeywords = ChatKeywords.NONE;
```

- [ ] **Step 3: Flip the teleport default and rewrite its description**

Replace the `failsafeTeleportCheck` block (`:480-486`) with:

```java
        failsafeTeleportCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-teleport")
            .description("Trip when the server moves you WITHIN THE SAME WORLD and you are still displaced afterwards. A move to another world is handled by failsafe-world-change instead, because coordinates in two worlds cannot be compared. Two distances apply: a teleport that leaves you inside your mining area has to be a long one (a mine that resets by teleporting you must not read as an intervention), while one that throws you out of the area counts at a much shorter distance, because a reset never does that.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );
```

- [ ] **Step 4: Rewrite the world-change description**

Replace the `failsafeWorldChangeCheck` description string (`:498`) with:

```java
            .description("Trip when the world under you changes — a warp to another world of the same server, a dimension change, a proxy hop to another backend, a full rejoin. This is also what catches a teleport ACROSS worlds; the teleport check above only sees moves inside one.")
```

- [ ] **Step 5: Append the three new settings**

Immediately after the `failsafeDesktopAlert` block (which ends at `:510`), before
the `// --- Render ---` comment at `:512`. Appending after the LAST existing
setting in the group is what keeps every saved config intact:

```java
        failsafeServerScreenCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-server-screen")
            .description("Trip when the SERVER opens a container on you — a captcha, a check panel, a verify menu. Your own inventory sends no such packet, so this only ever fires on something somebody opened.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );

        failsafeChatCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-chat")
            .description("Trip when a chat line names you, or matches one of the keywords below. On a live server this is the FIRST thing that happens — somebody types your name long before anybody turns your head. OFF by default because the false positives are server-specific: an auto-sell plugin broadcasting your name every minute would wedge the module. If that happens the trigger disarms itself for the session and says so.")
            .defaultValue(false)
            .visible(failsafe::get)
            .build()
        );

        failsafeChatKeywordList = sgFailsafe.add(new StringListSetting.Builder()
            .name("failsafe-chat-keywords")
            .description("Extra triggers for the check above, each a Java regular expression matched anywhere in a line, ignoring case. Your own name always counts and does not need listing. Keep these NARROW — this list stops the module, unlike the notify list which only sends a message.")
            .defaultValue(List.of())
            .visible(() -> failsafe.get() && failsafeChatCheck.get())
            .build()
        );
```

- [ ] **Step 6: Add the compiled-keyword accessor**

Next to the existing public accessors at the bottom of the class:

```java
    /** The failsafe chat triggers, compiled. Mirrors NotifySettings' cache: chat is
     *  spammy and a Pattern.compile per entry per line is work this does not need. */
    public ChatKeywords failsafeChatKeywords() {
        compiledFailsafeKeywords = compiledFailsafeKeywords.updatedFor(failsafeChatKeywordList.get());
        return compiledFailsafeKeywords;
    }
```

- [ ] **Step 7: Compile**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew compileJava`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 8: Verify no existing setting name changed**

Run: `git diff -U0 src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java | grep -E '^[-+].*\.name\('`
Expected: only **added** (`+`) `.name(...)` lines, three of them. A removed
(`-`) `.name(...)` line means an existing setting was renamed — stop and undo it.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java
git commit -m "$(cat <<'EOF'
feat(superminer): failsafe settings for chat, server screens, and scoped teleport

failsafe-teleport now means "within the same world" and defaults on: the
two-bar scope keeps a mine reset from reaching it. Three settings appended
to the group; no existing name touched, so saved configs are unaffected.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 7: Wire the world verdict and the teleport scope into the layer

The core of the spec's §1 and §2. `SuperMinerFailsafe` resolves the world first and
takes an early exit on a change, so nothing downstream ever compares coordinates
across a world boundary.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java`
  (anchors move as tasks land — re-verify before editing)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`
  (constants `:66-76`, constructor call `:221`, `failsafeConfig()` `:441-461`)

**Interfaces:**
- Consumes: `WorldChangeProbe`, `TeleportScopePolicy` (Tasks 2 and 4).
- Produces: `interface SuperMinerFailsafe.AreaTest { boolean insideArea(double x, double y, double z); }`;
  `SuperMinerFailsafe(MinecraftClient, Random, Consumer<String>, AreaTest)`;
  `Config` gains `double teleportEscapeBlocks` as a new component, appended after
  `teleportThresholdBlocks`.

- [ ] **Step 1: Add the area-test interface and the probe field**

In `SuperMinerFailsafe.java`, add after the `ServerMove` record:

```java
    /** "Is this destination inside the configured mining area?" — asked of the
     *  module, because {@code MiningArea} is a runtime type and this class must not
     *  reach into it. Always true when {@code use-area} is off. */
    @FunctionalInterface
    public interface AreaTest {
        boolean insideArea(double x, double y, double z);
    }
```

Add to the field block beside the other probes:

```java
    private final WorldChangeProbe worldProbe = new WorldChangeProbe();
    private final AreaTest areaTest;
```

Extend the constructor:

```java
    public SuperMinerFailsafe(MinecraftClient mc, Random random, Consumer<String> chat,
                              AreaTest areaTest) {
        this.mc = mc;
        this.arbiter = new FailsafeArbiter(random);
        this.chat = chat;
        this.areaTest = areaTest;
    }
```

- [ ] **Step 2: Add the escape threshold to `Config`**

In the `Config` record, immediately after `double teleportThresholdBlocks,`:

```java
        /** Bar for a same-world teleport whose destination is OUTSIDE the mining
         *  area. Lower than the in-area bar: a mine reset never puts you there. */
        double teleportEscapeBlocks,
```

- [ ] **Step 3: Resolve the world at the top of `tick`**

In `tick`, add `worldProbe.reset();` to the `player == null` branch (beside
`rotationHistory.reset()`), then insert this block after the `curX/curY/curZ`
locals are read and **before** the `if (!primed)` check:

```java
        // The world is resolved before anything else, and a change ends the tick.
        // Every downstream comparison in this class is against the previous tick's
        // position or rotation, and neither survives a world boundary: coordinates
        // in two worlds are not commensurable, and the rotation arriving with a
        // spawn is part of arriving, not somebody turning your head. Taking the
        // same exit as an unprimed tick re-bases both against the world we are
        // actually in now.
        String worldKey = mc.world == null ? null : mc.world.getRegistryKey().getValue().toString();
        if (worldProbe.observe(worldKey) == WorldChangeProbe.Verdict.CHANGED) {
            // Cleared, not drained: the queue holds the transition itself. Netty can
            // push the arrival packet a moment after this line, which is exactly why
            // the snapshot below has to happen too — next tick compares that packet
            // against a base taken in the NEW world and correctly finds no jump.
            inbox.clear();
            teleportProbe.reset();
            rotationProbe.reset();
            rotationHistory.reset();
            if (cfg.enabled() && cfg.worldChangeCheck()) {
                arbiter.suspect(FailsafeType.WORLD_CHANGE, nowMs,
                    cfg.reactDelayMs(), cfg.reactDelayRandomMs());
            }
            snapshot(curYaw, curPitch, curX, curY, curZ, nowMs);
            return null;
        }
```

- [ ] **Step 4: Route the teleport arming through the policy**

In `drainInbox`, replace the trailing `if (m.hasPos() && cfg.enabled() && cfg.teleportCheck())`
block (`:261-264`) with:

```java
            if (m.hasPos()) {
                TeleportScopePolicy.Decision scope = TeleportScopePolicy.decide(
                    cfg.enabled() && cfg.teleportCheck(),
                    areaTest.insideArea(ax, ay, az),
                    cfg.teleportThresholdBlocks(), cfg.teleportEscapeBlocks());
                if (scope.arm()) {
                    teleportProbe.onServerPosition(ax, ay, az, prevX, prevY, prevZ, nowMs,
                        scope.thresholdBlocks(), cfg.confirmMs());
                }
            }
```

- [ ] **Step 5: Reset the world probe**

In `reset()`, beside the other probe resets:

```java
        worldProbe.reset();
```

- [ ] **Step 6: Update the module's constants and config**

In `SuperMiner.java`, replace the `FS_TELEPORT_BLOCKS` constant (`:70`) with:

```java
    // Two bars for a same-world teleport. The operator's mine resets by lifting the
    // player 10-60 blocks, in the same world, every cycle — which is why this check
    // used to ship off. 100 clears the reset with margin; a destination outside the
    // mining area is something the reset never produces, so it counts at 10.
    private static final double FS_TELEPORT_BLOCKS = 100.0;
    private static final double FS_TELEPORT_ESCAPE_BLOCKS = 10.0;
```

In `failsafeConfig()` (`:441-461`), add the escape bar immediately after
`FS_TELEPORT_BLOCKS`:

```java
            FS_TELEPORT_BLOCKS,
            FS_TELEPORT_ESCAPE_BLOCKS,
```

At `:220-222`, pass the area test:

```java
        if (failsafeLayer == null) {
            failsafeLayer = new SuperMinerFailsafe(mc, new Random(), ChatUtils::warning,
                (x, y, z) -> area.contains(BlockPos.ofFloored(x, y, z)));
        }
```

(`BlockPos` is already imported at `SuperMiner.java:17`; `MiningArea.contains`
returns true unconditionally when `use-area` is off.)

- [ ] **Step 7: Run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 8: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "$(cat <<'EOF'
fix(superminer): the failsafe sees a same-server world move, and scopes teleports by it

The world key is polled each tick and resolved before anything else; a
change ends the tick the same way an unprimed one does, so no comparison
ever crosses a world boundary. What remains reaches the teleport probe
through TeleportScopePolicy's two bars.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 8: Escalation and the effective reaction

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java`
  (`Config`, fields, `commit` `:309-316`, `reset`)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (the `tripped` block, `failsafeConfig()`)

**Interfaces:**
- Consumes: `FailsafeHistory` (Task 1).
- Produces: `SuperMinerFailsafe.effectiveReaction()` → `FailsafeReaction`;
  `Config` gains `int escalateTrips, long escalateWindowMs` appended after `pauseMs`.

- [ ] **Step 1: Add the config components**

At the end of the `Config` record's component list, after `long pauseMs`:

```java
        ,
        /** Commits inside {@link #escalateWindowMs} that promote a Pause to a
         *  Disable. Answering repeated probes with identical pauses is a stronger
         *  signal than the one the arbiter's jitter exists to hide. */
        int escalateTrips,
        long escalateWindowMs
```

(Written as a continuation of the existing list — the `,` goes after `long pauseMs`.)

- [ ] **Step 2: Add the ledger and the effective reaction**

Fields:

```java
    private final FailsafeHistory commits = new FailsafeHistory();
    /** The reaction {@link #commit} actually applied, which is not the configured
     *  one once escalation has promoted it. */
    private FailsafeReaction effectiveReaction = FailsafeReaction.Pause;
    /** When the last commit happened, for the diagnostics token. */
    private long lastCommitMs = NEVER;
```

- [ ] **Step 3: Promote inside `commit`**

Replace `commit` with:

```java
    private void commit(Config cfg, long nowMs, FailsafeType type,
                        double x, double y, double z) {
        committed = type;
        lastCommitMs = nowMs;
        commits.record(nowMs);

        // AlertOnly is exempt on purpose: it exists so the operator can watch the
        // thresholds against a live server WITHOUT the module reacting, and quietly
        // turning it into a shutdown would defeat the only reason to select it.
        FailsafeReaction reaction = cfg.reaction();
        boolean escalated = reaction == FailsafeReaction.Pause
            && commits.countWithin(cfg.escalateWindowMs(), nowMs) >= cfg.escalateTrips();
        if (escalated) reaction = FailsafeReaction.Disable;
        effectiveReaction = reaction;

        if (reaction == FailsafeReaction.Pause) resumeAtMs = nowMs + cfg.pauseMs();

        String where = String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f", x, y, z);
        chat.accept("SuperMiner failsafe: " + type.label()
            + " (" + reaction + (escalated ? ", escalated" : "") + ") at " + where);
    }
```

- [ ] **Step 4: Expose it, and reset it**

Beside `committed()`:

```java
    /** The reaction actually in force for the last commit. Not the same as the
     *  setting once repeats have promoted a Pause to a Disable — the caller must ask
     *  here rather than reading the setting, or it will pause when the layer already
     *  decided to stop. */
    public FailsafeReaction effectiveReaction() {
        return effectiveReaction;
    }
```

In `reset()`:

```java
        commits.reset();
        effectiveReaction = FailsafeReaction.Pause;
        lastCommitMs = NEVER;
```

- [ ] **Step 5: Feed the constants and read the effective reaction**

In `SuperMiner.java`, beside the other `FS_` constants:

```java
    // Three interventions in a quarter of an hour is not a warp pad somebody walked
    // past; it is a person working on this client, and answering that with a fourth
    // identical 30-second pause is the tell.
    private static final int FS_ESCALATE_TRIPS = 3;
    private static final long FS_ESCALATE_WINDOW_MS = 900_000L;
```

At the end of `failsafeConfig()`'s argument list, after `FS_PAUSE_SECONDS * 1000L`:

```java
            FS_PAUSE_SECONDS * 1000L,
            FS_ESCALATE_TRIPS,
            FS_ESCALATE_WINDOW_MS
```

Replace the `disabling` line in the `tripped` block:

```java
            boolean disabling = cfg.failsafe.get()
                && failsafeLayer.effectiveReaction() == FailsafeReaction.Disable;
```

- [ ] **Step 6: Run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "$(cat <<'EOF'
feat(superminer): escalate a repeated Pause to a Disable

Three commits in fifteen minutes promotes the reaction. The arbiter
randomises WHEN it reacts; nothing varied WHAT it did, so a staff member
probing six times got six identical pauses and six identical resumptions.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 9: The server-opened-screen trigger

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java`
  (`Config`, fields, `tick`, `reset`)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (new handler, imports, config)

**Interfaces:**
- Consumes: `FailsafeType.SERVER_SCREEN` (Task 5), `cfg.failsafeServerScreenCheck` (Task 6).
- Produces: `void SuperMinerFailsafe.onServerScreen(long nowMs)` — **netty-safe**;
  `Config` gains `boolean serverScreenCheck` appended after `worldChangeCheck`.

- [ ] **Step 1: Add the config component and the volatile inbox**

In `Config`, after `boolean worldChangeCheck,`:

```java
        boolean serverScreenCheck,
```

Fields:

```java
    /** Set on the netty thread by {@link #onServerScreen}, consumed on the client
     *  thread by {@link #tick}. volatile for the same reason the packet queue is
     *  concurrent: the two threads are genuinely different. */
    private volatile long pendingScreenAtMs = NEVER;
```

- [ ] **Step 2: Add the netty-side entry point**

Beside `onPacket`, under the "Netty thread" heading:

```java
    /**
     * The server opened a container on us. Netty thread — the mixin behind
     * {@code InventoryOpenEvent} injects at the HEAD of {@code onOpenScreen}, before
     * {@code NetworkThreadUtils.forceMainThread}, so this must touch nothing but a
     * field. A later stamp simply overwrites an unconsumed earlier one; a burst of
     * menus is one intervention.
     */
    public void onServerScreen(long nowMs) {
        pendingScreenAtMs = nowMs;
    }
```

- [ ] **Step 3: Consume it in `tick`**

Add `pendingScreenAtMs = NEVER;` to the `player == null` branch (currently at `:206`),
then insert this after the world-change block from Task 7 and before `drainInbox`:

```java
        if (pendingScreenAtMs != NEVER) {
            pendingScreenAtMs = NEVER;
            if (cfg.enabled() && cfg.serverScreenCheck()) {
                arbiter.suspect(FailsafeType.SERVER_SCREEN, nowMs,
                    cfg.reactDelayMs(), cfg.reactDelayRandomMs());
            }
        }
```

In `reset()`:

```java
        pendingScreenAtMs = NEVER;
```

- [ ] **Step 4: Subscribe the module**

In `SuperMiner.java`, add the import:

```java
import ru.smole.addon.event.inventory.InventoryOpenEvent;
```

Add the handler beside `onPacketReceive`:

```java
    /** Netty thread, like {@link #onPacketReceive}: the mixin posts this at the HEAD
     *  of {@code onOpenScreen}, before the packet is handed to the main thread. The
     *  layer only stamps a field here. MinerClock is nanoTime-based and safe to call
     *  from any thread. */
    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        SuperMinerFailsafe f = failsafeLayer;
        if (f != null) f.onServerScreen(MinerClock.nowMs());
    }
```

Add `cfg.failsafeServerScreenCheck.get(),` to `failsafeConfig()` immediately after
`cfg.failsafeWorldChangeCheck.get(),`.

- [ ] **Step 5: Run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "$(cat <<'EOF'
feat(superminer): trip the failsafe when the server opens a screen on us

InventoryOpenEvent already existed and four other modules used it; the
failsafe did not. The module stood down while a screen was open, but
silently — no alert, nothing in the Discord feed telling the operator a
captcha had been opened on their AFK client.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 10: The chat trigger and its noise valve

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (the `tripped` block, `onReceiveMessage`)

**Interfaces:**
- Consumes: `FailsafeHistory` (Task 1), `FailsafeType.CHAT_MENTION` (Task 5),
  `cfg.failsafeChatCheck` / `cfg.failsafeChatKeywords()` (Task 6),
  `ChatWatch.isAboutMe(String, String, ChatKeywords)` (existing, static).
- Produces: `void SuperMinerFailsafe.onChatMention(Config, long nowMs)`,
  `boolean SuperMinerFailsafe.pollChatDisarmed()` (one-shot),
  `void MinerNotifications.chatTriggerDisarmed(long nowMs)`;
  `Config` gains `boolean chatCheck, int chatNoiseTrips, long chatNoiseWindowMs`
  appended after `serverScreenCheck` / at the end respectively.

- [ ] **Step 1: Add the config components**

In `Config`, after `boolean serverScreenCheck,`:

```java
        boolean chatCheck,
```

and at the very end of the component list, after `long escalateWindowMs`:

```java
        ,
        /** Chat suspicions inside {@link #chatNoiseWindowMs} that disarm the chat
         *  detector for the session. */
        int chatNoiseTrips,
        long chatNoiseWindowMs
```

- [ ] **Step 2: Add the state and the entry point**

Fields:

```java
    private final FailsafeHistory chatSuspicions = new FailsafeHistory();
    private boolean chatDisarmed;
    private boolean chatDisarmReported;
```

Under the "Client thread" heading, beside `onWorldChange`:

```java
    /**
     * A chat line was aimed at us. Client thread — Meteor posts
     * {@code ReceiveMessageEvent} from the chat HUD, so unlike the packet and screen
     * paths this one needs no queue.
     *
     * <p>The valve is the reason this trigger is safe to offer at all. Whether a
     * line "names you" is decided by a rule this addon cannot audit against an
     * unknown server: an auto-sell plugin broadcasting {@code <you> sold 1000$} once
     * a minute contains your name, and {@code ChatWatch} documents that a custom
     * chat format reads your own outgoing messages back as mentions. Either would
     * wedge the module permanently, and the failure would present to the operator as
     * "it mysteriously stopped mining". Counting SUSPICIONS rather than commits lets
     * the valve close before the escalation in {@link #commit} turns the noise into
     * a shutdown.
     */
    public void onChatMention(Config cfg, long nowMs) {
        if (!cfg.enabled() || !cfg.chatCheck() || chatDisarmed) return;

        chatSuspicions.record(nowMs);
        if (chatSuspicions.countWithin(cfg.chatNoiseWindowMs(), nowMs) >= cfg.chatNoiseTrips()) {
            chatDisarmed = true;
            arbiter.withdraw(FailsafeType.CHAT_MENTION);
            return;
        }
        arbiter.suspect(FailsafeType.CHAT_MENTION, nowMs,
            cfg.reactDelayMs(), cfg.reactDelayRandomMs());
    }

    /** True exactly once, on the first tick after the valve closed, so the caller can
     *  report it. Silence here would be the worst possible outcome: a disarmed
     *  detector that nobody knows is disarmed. */
    public boolean pollChatDisarmed() {
        if (!chatDisarmed || chatDisarmReported) return false;
        chatDisarmReported = true;
        return true;
    }
```

In `reset()`:

```java
        chatSuspicions.reset();
        chatDisarmed = false;
        chatDisarmReported = false;
```

- [ ] **Step 3: Add the alert**

In `MinerNotifications.java`, beside `failsafeTripped` (currently at `:129`):

```java
    /**
     * The chat trigger matched so often it must be matching routine server traffic,
     * so it disarmed itself. CRITICAL because the operator has to act: a silently
     * disabled detector is worse than one that was never enabled.
     */
    public void chatTriggerDisarmed(long nowMs) {
        notify(NotifyEvent.of(NotifyKind.FAILSAFE, "Chat failsafe disarmed",
                "Too many chat matches in a short window — it is matching routine "
                    + "server traffic, not staff. Narrow failsafe-chat-keywords, then "
                    + "re-toggle the module to re-arm it.")
            .withSeverity(Severity.CRITICAL)
            .withFields(sessionFields(nowMs)));
    }
```

Check the imports at the top of the file already cover `Severity`, `NotifyEvent`
and `NotifyKind` — they do, `failsafeTripped` uses all three.

- [ ] **Step 4: Wire the module**

In `SuperMiner.java`, add the import:

```java
import ru.smole.addon.feature.superminer.notify.ChatWatch;
```

Replace `onReceiveMessage` (currently at `:503-508`):

```java
    /** Client thread. Every line is remembered; only some are worth reporting, and
     *  fewer still are worth reacting to.
     *
     *  <p>The failsafe branch deliberately does NOT go through
     *  {@code notifications.onChatLine}: that method returns early unless the Discord
     *  bot is configured, and the failsafe must work on a client that has never been
     *  paired. */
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
```

Add the constants beside the other `FS_` ones:

```java
    // Three matches in five minutes is not staff typing at you, it is a plugin
    // broadcast that happens to contain your name.
    private static final int FS_CHAT_NOISE_TRIPS = 3;
    private static final long FS_CHAT_NOISE_WINDOW_MS = 300_000L;
```

Add to `failsafeConfig()`: `cfg.failsafeChatCheck.get(),` immediately after
`cfg.failsafeServerScreenCheck.get(),`, and at the end of the argument list after
`FS_ESCALATE_WINDOW_MS`:

```java
            FS_ESCALATE_WINDOW_MS,
            FS_CHAT_NOISE_TRIPS,
            FS_CHAT_NOISE_WINDOW_MS
```

Report the valve in `onTick`, immediately after the `tripped` block and before the
`holdsControl` gate:

```java
        if (failsafeLayer != null && failsafeLayer.pollChatDisarmed()) {
            ChatUtils.warning("SuperMiner: chat failsafe disarmed — too many matches. Narrow failsafe-chat-keywords.");
            notifications.chatTriggerDisarmed(failsafeNow);
        }
```

- [ ] **Step 5: Run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "$(cat <<'EOF'
feat(superminer): react to a chat line aimed at us, with a noise valve

The signal was already computed and sent to Discord while the module kept
mining. It now reaches the arbiter, through its own narrow keyword list —
the notify list stops alerts when it is too broad, this one would stop the
module — and disarms itself if it turns out to match a server broadcast.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 11: The `fs` diagnostics token

Every detector added by this plan behaves correctly by staying silent, which is the
same shape as being dead. The depth cap and the front drill were each inert for
weeks for want of exactly this.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java` (the `ChatUtils.info` diag line, currently `:306-316`)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (right after the failsafe tick, currently `:311-312`)

**Interfaces:**
- Consumes: `SuperMinerFailsafe` state from Tasks 7-10.
- Produces: `String SuperMinerFailsafe.diagToken(long nowMs)`;
  `public String MinerDiagnostics.failsafeToken` (mutable, set per tick by the module).

- [ ] **Step 1: Build the token in the layer**

Add a field to remember the window the last config carried (needed because
`diagToken` is called without one):

```java
    /** The escalation window from the last config seen, so the diagnostics token can
     *  report the same count the promotion rule uses. */
    private long lastEscalateWindowMs = 900_000L;
```

Set it at the top of `tick`, beside `lastReaction = cfg.reaction();`:

```java
        lastEscalateWindowMs = cfg.escalateWindowMs();
```

Add, under "Queries":

```java
    /**
     * One diag-line token: what committed last, how long ago, and the two pieces of
     * state that are otherwise invisible — whether the chat detector disarmed itself
     * and how close the escalation is to promoting the reaction.
     *
     * <p>Silence is the correct behaviour of every detector here, which is also what
     * a dead one looks like. This token is the difference.
     */
    public String diagToken(long nowMs) {
        StringBuilder sb = new StringBuilder();
        if (committed == null) {
            sb.append("none");
        } else {
            sb.append(committed.label().replace(' ', '-'))
              .append('@').append((nowMs - lastCommitMs) / 1000L).append('s');
        }
        if (chatDisarmed) sb.append(" chat:off");
        sb.append(" esc:").append(commits.countWithin(lastEscalateWindowMs, nowMs))
          .append('/').append(lastEscalateTrips);
        return sb.toString();
    }
```

- [ ] **Step 2: Add the field and the token to the diag line**

In `MinerDiagnostics.java`, beside the other public counters:

```java
    /** Failsafe readout, written by the module each tick rather than derived here:
     *  the layer is constructed after this class and is nullable. */
    public String failsafeToken = "off";
```

In the `ChatUtils.info(...)` call, extend the format string — add `| fs %s` after
`| pin %s`:

```java
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "stall %d | state M%d W%d I%d flips %d | fwd %d%% front %d%% reseed %d depth %s "
                + "| dwell %s | cand~%.1f | stuck %d/%d | latch %d xtgt %d "
                + "| blk %s | wpr %d trek %d | wlk %s | froze %d | why %s | pin %s | fs %s",
```

and add `failsafeToken` as the final argument, after `pinStr`.

- [ ] **Step 3: Feed it from the module**

In `SuperMiner.onTick`, right after the failsafe tick (currently `:311-312`):

```java
        diag.failsafeToken = failsafeLayer == null ? "off" : failsafeLayer.diagToken(failsafeNow);
```

- [ ] **Step 4: Run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Build the jar**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: `BUILD SUCCESSFUL`, jar in `build/libs/`.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "$(cat <<'EOF'
feat(superminer): fs token on the diag line

Every detector this pass added is correct when silent, which is also what
a dead one looks like. Reports the last commit and its age, whether the
chat valve closed, and the live escalation count.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>
EOF
)"
```

---

## Task 12: In-game verification

Nothing here is provable by unit test — the whole layer's job is to react to a live
server. Ship the jar and check the list below before the work is called done.

- [ ] **Step 1: Install and start a session**

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build
```

Copy `build/libs/smole-meteor-addon-1.1.0+mc1.21.11.jar` into the mods folder,
launch, enable `diagnostics` in the module's General group, and start mining.

- [ ] **Step 2: Confirm the baseline is quiet**

Watch the diag line for at least five mine-reset cycles.
Expected: `fs none esc:0/3` throughout — the reset must not reach either teleport bar.
If a reset trips `TELEPORT`, `FS_TELEPORT_BLOCKS` is too low for this mine; raise it.

- [ ] **Step 3: Confirm the world signal fires**

Warp to another world (`/spawn`, `/warp <somewhere>`, a portal — anything that
leaves the mine world).
Expected: chat line `SuperMiner failsafe: world change (Pause) at <coords>`, a
Discord alert if the bot is configured, and `fs world-change@Ns` on the next diag
line. This is the case that previously produced nothing at all.

- [ ] **Step 4: Confirm the screen trigger fires**

Open any server-side menu (a shop, `/ah`, any plugin GUI).
Expected: `SuperMiner failsafe: server screen (Pause)`.
Note: this fires for *any* server-opened container, including benign ones. If the
server opens menus during normal play, turn `failsafe-server-screen` off.

- [ ] **Step 5: Confirm escalation**

Trigger three failsafes within fifteen minutes.
Expected: the third chat line reads `(Disable, escalated)` and the module switches
itself off.

- [ ] **Step 6: Confirm the chat valve (optional, deliberately)**

Turn `failsafe-chat` on and mine for a while.
Expected either silence, or — if the server broadcasts your name routinely — the
`chat failsafe disarmed` warning plus `fs ... chat:off` within a few minutes. Both
outcomes are correct; the second means the valve did its job and the setting should
stay off for this server.

- [ ] **Step 7: Record the result**

Update the memory file
`~/.claude/projects/-Users-smole17-IdeaProjects-smole-meteor-addon/memory/` with what
actually fired, and mark the spec `Status: verified in game` (or record which case
failed).

---

## Self-review notes

Checked against the spec, and three of its statements were corrected during
planning. The spec has been updated to match this plan:

1. **`FailsafeHistory` carries no `FailsafeType`.** The spec gave it a per-type
   count. Two instances are used and each only ever holds one kind of event, so the
   parameter would be constant everywhere it appeared.
2. **`TeleportScopePolicy.decide` takes no `worldChanged` flag.** The spec listed
   one. Suppressing a cross-world comparison turned out to be structural —
   `tick` exits before `drainInbox` — so the flag would have been a dead constant at
   its only call site.
3. **`holdsControl` is unchanged.** The spec said it had to read the effective
   reaction. It does not: `AlertOnly` is never promoted, and a promotion to
   `Disable` toggles the module off inside the same tick, so the existing
   `lastReaction` branch is equivalent. Only `SuperMiner.java:300` changes.

Every other spec section maps to a task: §1 → Tasks 2, 7. §2 → Tasks 3, 4, 6, 7.
§3 → Tasks 1, 5, 6, 10. §4 → Tasks 5, 6, 9. §5 → Tasks 1, 8. Priority table →
Task 5. Settings table → Task 6. Diagnostics → Task 11. Tests → Tasks 1-5.
"Further steps" is deliberately unimplemented.
