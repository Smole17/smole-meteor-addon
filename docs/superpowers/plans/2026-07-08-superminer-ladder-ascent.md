# SuperMiner Ladder Ascent Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When a Sweep-mode SuperMiner is starved at the bottom of a mined-out mine, it walks to the nearest ladder column, climbs until minable blocks appear, steps off, and resumes mining — instead of grinding crumbs or idling.

**Architecture:** Three new pure policy classes (`LadderAscentPolicy`, `LadderDismountPolicy`, `LadderColumnScan`) carry all decision logic and are unit-tested without Minecraft. `SuperMiner.java` gains a `CLIMBING` state and an ascent driver (`tickAscent`) that runs in `onTick` *before* the empty-blocks / crumb-stop early-returns. The A* pathfinder and `PathExecutor` are untouched; the ladder approach reuses the existing WALKING machinery.

**Tech Stack:** Java 17 syntax (records, switch arrows), Fabric/Yarn mappings for MC 1.21.11, Meteor Client module API, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-07-08-superminer-ladder-ascent-design.md` — read it first.

## Global Constraints

- **Build/test only with JDK 21**: prefix every gradle command with `JAVA_HOME=$(/usr/libexec/java_home -v 21)`. The default JDK 25 breaks Lombok annotation processing.
- Test command: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test` (all), or `--tests "*LadderAscentPolicyTest*"` for one class.
- **Never `git add -A` / `git add .`** — the repo has an untracked `logs/` directory that must not be committed. Stage explicit paths only.
- Constants copied verbatim from the spec: `ASCENT_STARVE_TICKS = 50`, `ASCENT_COOLDOWN_TICKS = 300`, `ASCENT_RESEARCH_COOLDOWN = 100`, `LADDER_SEARCH_RADIUS = 24`, `LADDER_EXCLUSION_TTL = 600`, `CLIMB_STUCK_TICKS = 40`. Ladder scan Y window: `-4..+8` around feet. Climb pitch: `-35f` (negative = looking up). Dismount mass band: candidate Y within `[feetY - 1, feetY + 2]`.
- Ascent is gated on: `climb-ladders` setting on, `mineMode == MineMode.Sweep`, `!useArea`. It never interrupts MINING or RETURNING.
- Line numbers below are for the working tree as of commit 718b79a + the pre-existing uncommitted changes (committed in Task 0). They drift as tasks land — treat them as anchors and search for the quoted code.

---

### Task 0: Commit the pre-existing working-tree changes

The working tree already contains finished work from a previous session (flat-sweep throughput fix + passable-block outline aim fix), including modifications to `SuperMiner.java`. It must be committed first so later task commits contain only ladder-ascent changes.

**Files:**
- Modify: nothing — commit existing state.

- [ ] **Step 1: Inspect what is pending**

Run: `git status --short && git diff --stat`
Expected: modified `SuperMiner.java`, `SuperNuker.java`, `superminer/EaseRotation.java`, `superminer/MineMode.java`, `EaseRotationTest.java`; untracked policy files (`FrontDrillPolicy`, `LayerDescentPolicy`, `RotationJitter`, `RotationSnapPolicy`, `WalkTargetPolicy` + their tests); untracked `logs/`.

- [ ] **Step 2: Verify the pending work passes tests**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: `BUILD SUCCESSFUL`, all tests pass. If not, STOP and report — do not commit broken pre-existing work.

- [ ] **Step 3: Commit everything except `logs/`**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java \
        src/main/java/ru/smole/addon/feature/SuperNuker.java \
        src/main/java/ru/smole/addon/feature/superminer/EaseRotation.java \
        src/main/java/ru/smole/addon/feature/superminer/MineMode.java \
        src/main/java/ru/smole/addon/feature/superminer/FrontDrillPolicy.java \
        src/main/java/ru/smole/addon/feature/superminer/LayerDescentPolicy.java \
        src/main/java/ru/smole/addon/feature/superminer/RotationJitter.java \
        src/main/java/ru/smole/addon/feature/superminer/RotationSnapPolicy.java \
        src/main/java/ru/smole/addon/feature/superminer/WalkTargetPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/EaseRotationTest.java \
        src/test/java/ru/smole/addon/feature/superminer/FrontDrillPolicyTest.java \
        src/test/java/ru/smole/addon/feature/superminer/LayerDescentPolicyTest.java \
        src/test/java/ru/smole/addon/feature/superminer/RotationJitterTest.java \
        src/test/java/ru/smole/addon/feature/superminer/RotationSnapPolicyTest.java \
        src/test/java/ru/smole/addon/feature/superminer/WalkTargetPolicyTest.java
git commit -m "feat(superminer): flat-sweep throughput fixes + passable-block outline aim

Pre-existing session work: Sweep creep-into-wall, fixed BPS counter,
front-drill/layer-descent/walk-target policies, rotation jitter/snap,
COLLIDER->OUTLINE crosshair for foot-level plants.

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01JXoz2edcaMd7Vs8Jc4hxLp"
```

Then run `git status --short` — expected: only `?? logs/` remains.

---

### Task 1: LadderAscentPolicy (pure) + test

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/LadderAscentPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/LadderAscentPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `LadderAscentPolicy.shouldAscend(int starvedTicks, int starveMinTicks, int cooldownTicks) -> boolean` — used by `SuperMiner.tickAscent()` in Task 4.

- [ ] **Step 1: Write the failing test**

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LadderAscentPolicyTest {

    // Same thresholds the miner uses (SuperMiner.ASCENT_STARVE_TICKS / _COOLDOWN_TICKS).
    private static final int STARVE = 50;

    @Test
    void fires_only_after_sustained_starvation() {
        // The mine-bottom bug: 0 BPS + cand~0 must persist ~2.5s before the
        // miner commits to a ladder — a one-scan blip must not send it climbing.
        assertFalse(LadderAscentPolicy.shouldAscend(0, STARVE, 0));
        assertFalse(LadderAscentPolicy.shouldAscend(STARVE - 1, STARVE, 0));
        assertTrue(LadderAscentPolicy.shouldAscend(STARVE, STARVE, 0));
        assertTrue(LadderAscentPolicy.shouldAscend(STARVE + 100, STARVE, 0));
    }

    @Test
    void cooldown_blocks_retrigger() {
        // After a dismount the miner must commit to the new layer (15s), not
        // bounce straight back onto the ladder.
        assertFalse(LadderAscentPolicy.shouldAscend(STARVE, STARVE, 1));
        assertFalse(LadderAscentPolicy.shouldAscend(STARVE * 4, STARVE, 300));
        assertTrue(LadderAscentPolicy.shouldAscend(STARVE, STARVE, 0));
        assertTrue(LadderAscentPolicy.shouldAscend(STARVE, STARVE, -5));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*LadderAscentPolicyTest*"`
Expected: FAIL — compilation error, `LadderAscentPolicy` does not exist.

- [ ] **Step 3: Write the implementation**

```java
package ru.smole.addon.feature.superminer;

/**
 * Whether to start a ladder ascent — the Sweep answer to "the bottom of the
 * mine is worked out."
 *
 * <p>When the area around the player is starved (no viable walk-target mass
 * anywhere in scan range and only crumbs nearby — the same condition as the
 * crumb-stop), the miner used to grind leftovers or idle at 0 BPS. The human
 * move is to climb the mine-wall ladder back to a richer layer. This policy
 * decides <em>when</em> that commitment is made:
 * <ul>
 *   <li><b>Sustained starvation</b>: the starved condition must hold for
 *       {@code starveMinTicks} consecutive ticks (~2.5 s) so a single empty
 *       scan blip never sends the miner walking off to a ladder;</li>
 *   <li><b>Post-dismount cooldown</b>: after stepping off a ladder the miner
 *       commits to the new layer for {@code cooldownTicks} (~15 s) instead of
 *       oscillating climb/dismount/climb.</li>
 * </ul>
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The caller
 * (SuperMiner.tickAscent) applies the mode gates: climb-ladders setting on,
 * Sweep mode, non-area, state not MINING/RETURNING.
 */
public final class LadderAscentPolicy {

    private LadderAscentPolicy() {}

    /**
     * @param starvedTicks   consecutive ticks the sweep has been starved
     *                       (no viable mass + only crumbs nearby)
     * @param starveMinTicks required starvation duration before ascending
     * @param cooldownTicks  ticks left of the post-dismount cooldown
     *                       ({@code <= 0} means ready)
     * @return true to start an ascent (find a ladder and climb)
     */
    public static boolean shouldAscend(int starvedTicks, int starveMinTicks, int cooldownTicks) {
        return starvedTicks >= starveMinTicks && cooldownTicks <= 0;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*LadderAscentPolicyTest*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/LadderAscentPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/LadderAscentPolicyTest.java
git commit -m "feat(superminer): LadderAscentPolicy — when to climb out of a mined-out bottom

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01JXoz2edcaMd7Vs8Jc4hxLp"
```

---

### Task 2: LadderDismountPolicy (pure) + test

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/LadderDismountPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/LadderDismountPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `LadderDismountPolicy.Decision` enum (`CONTINUE`, `DISMOUNT`, `ABORT`) and `LadderDismountPolicy.decide(boolean viableMassNearby, boolean standableExit, boolean atTop, int noProgressTicks, int stuckTicksMax) -> Decision` — used by `SuperMiner.tickClimbing()` in Task 4.

- [ ] **Step 1: Write the failing test**

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ru.smole.addon.feature.superminer.LadderDismountPolicy.Decision.ABORT;
import static ru.smole.addon.feature.superminer.LadderDismountPolicy.Decision.CONTINUE;
import static ru.smole.addon.feature.superminer.LadderDismountPolicy.Decision.DISMOUNT;

class LadderDismountPolicyTest {

    // Same threshold the miner uses (SuperMiner.CLIMB_STUCK_TICKS).
    private static final int STUCK = 40;

    @Test
    void ore_with_a_floor_to_step_onto_dismounts() {
        // The "climb until you see ore" rule: viable mass at this height AND
        // somewhere to stand -> get off and mine.
        assertEquals(DISMOUNT, LadderDismountPolicy.decide(true, true, false, 0, STUCK));
        // Even at the very top, ore+exit is still a dismount.
        assertEquals(DISMOUNT, LadderDismountPolicy.decide(true, true, true, 0, STUCK));
    }

    @Test
    void ore_without_an_exit_keeps_climbing() {
        // Mass visible but sheer wall here — keep going, an exit may appear higher.
        assertEquals(CONTINUE, LadderDismountPolicy.decide(true, false, false, 0, STUCK));
    }

    @Test
    void top_of_ladder_dismounts_or_aborts_by_exit() {
        // Ran out of ladder: step off if possible, otherwise this column leads
        // nowhere -> abort (caller excludes it).
        assertEquals(DISMOUNT, LadderDismountPolicy.decide(false, true, true, 0, STUCK));
        assertEquals(ABORT, LadderDismountPolicy.decide(false, false, true, 0, STUCK));
    }

    @Test
    void stuck_climb_aborts() {
        // 2s without gaining height: blocked ladder / trapdoor / plugged shaft.
        assertEquals(ABORT, LadderDismountPolicy.decide(false, false, false, STUCK, STUCK));
        assertEquals(ABORT, LadderDismountPolicy.decide(true, false, false, STUCK + 1, STUCK));
        // One tick shy is still fine.
        assertEquals(CONTINUE, LadderDismountPolicy.decide(false, false, false, STUCK - 1, STUCK));
    }

    @Test
    void nothing_special_continues() {
        assertEquals(CONTINUE, LadderDismountPolicy.decide(false, false, false, 0, STUCK));
        assertEquals(CONTINUE, LadderDismountPolicy.decide(false, true, false, 0, STUCK));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*LadderDismountPolicyTest*"`
Expected: FAIL — compilation error, `LadderDismountPolicy` does not exist.

- [ ] **Step 3: Write the implementation**

```java
package ru.smole.addon.feature.superminer;

/**
 * Per-tick exit decision while riding a ladder up (see LadderAscentPolicy for
 * how the climb starts). Encodes the user-confirmed dismount rule — "climb
 * until you see ore" — plus the failure exits, in strict priority order:
 * <ol>
 *   <li>viable mass at a workable height AND a floor to step onto → DISMOUNT
 *       (this beats everything, including being at the top);</li>
 *   <li>ran out of ladder → DISMOUNT onto the top floor if there is one,
 *       otherwise ABORT (the column leads nowhere — caller excludes it);</li>
 *   <li>no upward progress for {@code stuckTicksMax} ticks → ABORT (blocked
 *       shaft, trapdoor, entity in the way);</li>
 *   <li>otherwise CONTINUE climbing.</li>
 * </ol>
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The caller
 * computes the inputs (cluster viability, standable neighbours, column top,
 * Y-progress watchdog) and executes the chosen action.
 */
public final class LadderDismountPolicy {

    public enum Decision { CONTINUE, DISMOUNT, ABORT }

    private LadderDismountPolicy() {}

    /**
     * @param viableMassNearby a candidate cluster worth mining sits within
     *                         horizontal reach at a workable height
     * @param standableExit    a horizontal neighbour of the ladder cell at the
     *                         current height can be stood on
     * @param atTop            the feet reached the top cell of the column
     * @param noProgressTicks  ticks since the climb last gained height
     * @param stuckTicksMax    abort threshold for {@code noProgressTicks}
     */
    public static Decision decide(boolean viableMassNearby, boolean standableExit,
                                  boolean atTop, int noProgressTicks, int stuckTicksMax) {
        if (viableMassNearby && standableExit) return Decision.DISMOUNT;
        if (atTop) return standableExit ? Decision.DISMOUNT : Decision.ABORT;
        if (noProgressTicks >= stuckTicksMax) return Decision.ABORT;
        return Decision.CONTINUE;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*LadderDismountPolicyTest*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/LadderDismountPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/LadderDismountPolicyTest.java
git commit -m "feat(superminer): LadderDismountPolicy — climb until ore, step off or abort

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01JXoz2edcaMd7Vs8Jc4hxLp"
```

---

### Task 3: LadderColumnScan (pure) + test

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/LadderColumnScan.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/LadderColumnScanTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces (used by `SuperMiner.findLadderColumn()` in Task 4):
  - `record Cell(int x, int y, int z)` — one climbable block found by the world scan.
  - `record Column(int x, int z, int baseY, int topY)` — a contiguous vertical run.
  - `static List<Column> group(Collection<Cell> cells)`
  - `static Column nearest(List<Column> columns, double px, double pz, Predicate<Column> excluded)` — returns `null` if none.

- [ ] **Step 1: Write the failing test**

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LadderColumnScanTest {

    private static LadderColumnScan.Cell cell(int x, int y, int z) {
        return new LadderColumnScan.Cell(x, y, z);
    }

    @Test
    void groups_contiguous_cells_into_one_column() {
        List<LadderColumnScan.Column> cols = LadderColumnScan.group(List.of(
            cell(5, 10, 7), cell(5, 11, 7), cell(5, 12, 7)));
        assertEquals(1, cols.size());
        assertEquals(new LadderColumnScan.Column(5, 7, 10, 12), cols.get(0));
    }

    @Test
    void unsorted_input_and_duplicates_are_handled() {
        List<LadderColumnScan.Column> cols = LadderColumnScan.group(List.of(
            cell(5, 12, 7), cell(5, 10, 7), cell(5, 11, 7), cell(5, 11, 7)));
        assertEquals(1, cols.size());
        assertEquals(new LadderColumnScan.Column(5, 7, 10, 12), cols.get(0));
    }

    @Test
    void a_gap_splits_the_column() {
        // A broken ladder (missing rung) is two columns — climbing the lower
        // run ends at the gap, which the dismount policy handles as "at top".
        List<LadderColumnScan.Column> cols = LadderColumnScan.group(List.of(
            cell(5, 10, 7), cell(5, 11, 7), cell(5, 13, 7), cell(5, 14, 7)));
        assertEquals(2, cols.size());
        assertTrue(cols.contains(new LadderColumnScan.Column(5, 7, 10, 11)));
        assertTrue(cols.contains(new LadderColumnScan.Column(5, 7, 13, 14)));
    }

    @Test
    void different_xz_are_different_columns() {
        List<LadderColumnScan.Column> cols = LadderColumnScan.group(List.of(
            cell(5, 10, 7), cell(6, 10, 7), cell(5, 10, 8)));
        assertEquals(3, cols.size());
    }

    @Test
    void nearest_picks_by_horizontal_distance() {
        LadderColumnScan.Column near = new LadderColumnScan.Column(2, 0, 10, 20);
        LadderColumnScan.Column far = new LadderColumnScan.Column(15, 0, 5, 30);
        LadderColumnScan.Column got = LadderColumnScan.nearest(
            List.of(far, near), 0.5, 0.5, c -> false);
        assertEquals(near, got);
    }

    @Test
    void excluded_columns_are_skipped() {
        LadderColumnScan.Column near = new LadderColumnScan.Column(2, 0, 10, 20);
        LadderColumnScan.Column far = new LadderColumnScan.Column(15, 0, 5, 30);
        LadderColumnScan.Column got = LadderColumnScan.nearest(
            List.of(far, near), 0.5, 0.5, c -> c == near);
        assertEquals(far, got);
    }

    @Test
    void empty_input_returns_no_columns_and_null_nearest() {
        assertTrue(LadderColumnScan.group(List.of()).isEmpty());
        assertNull(LadderColumnScan.nearest(List.of(), 0, 0, c -> false));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*LadderColumnScanTest*"`
Expected: FAIL — compilation error, `LadderColumnScan` does not exist.

- [ ] **Step 3: Write the implementation**

```java
package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Groups the climbable blocks found by a world scan into vertical ladder
 * columns and picks the nearest one to climb (see LadderAscentPolicy for when
 * the scan runs). A column is a contiguous vertical run of climbable cells at
 * one X/Z — a broken ladder with a missing rung is two columns, so a climb up
 * the lower run correctly ends at the gap instead of assuming the whole shaft
 * is rideable.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes: the caller does
 * the block-state iteration and exclusion bookkeeping, this class only does
 * the geometry.
 */
public final class LadderColumnScan {

    /** One climbable block cell found by the world scan. */
    public record Cell(int x, int y, int z) {}

    /** A contiguous vertical run of climbable cells at one X/Z. */
    public record Column(int x, int z, int baseY, int topY) {}

    private LadderColumnScan() {}

    /** Group cells into contiguous vertical columns (same X/Z, consecutive Y). */
    public static List<Column> group(Collection<Cell> cells) {
        Map<Long, List<Integer>> byXZ = new HashMap<>();
        for (Cell c : cells) {
            byXZ.computeIfAbsent(pack(c.x(), c.z()), k -> new ArrayList<>()).add(c.y());
        }
        List<Column> columns = new ArrayList<>();
        for (Map.Entry<Long, List<Integer>> e : byXZ.entrySet()) {
            List<Integer> ys = e.getValue();
            ys.sort(null);
            int x = unpackX(e.getKey());
            int z = unpackZ(e.getKey());
            int runStart = ys.get(0);
            int prev = ys.get(0);
            for (int i = 1; i < ys.size(); i++) {
                int y = ys.get(i);
                if (y == prev) continue;   // duplicate input cell
                if (y != prev + 1) {       // gap -> close the current run
                    columns.add(new Column(x, z, runStart, prev));
                    runStart = y;
                }
                prev = y;
            }
            columns.add(new Column(x, z, runStart, prev));
        }
        return columns;
    }

    /** Nearest non-excluded column by horizontal distance to (px, pz), or null. */
    public static Column nearest(List<Column> columns, double px, double pz,
                                 Predicate<Column> excluded) {
        Column best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Column c : columns) {
            if (excluded.test(c)) continue;
            double dx = c.x() + 0.5 - px;
            double dz = c.z() + 0.5 - pz;
            double d = dx * dx + dz * dz;
            if (d < bestDistSq) {
                bestDistSq = d;
                best = c;
            }
        }
        return best;
    }

    private static long pack(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private static int unpackX(long key) {
        return (int) (key >> 32);
    }

    private static int unpackZ(long key) {
        return (int) key;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*LadderColumnScanTest*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/LadderColumnScan.java \
        src/test/java/ru/smole/addon/feature/superminer/LadderColumnScanTest.java
git commit -m "feat(superminer): LadderColumnScan — group climbable cells, pick nearest column

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01JXoz2edcaMd7Vs8Jc4hxLp"
```

---

### Task 4: SuperMiner scaffolding — CLIMBING state, setting, constants, fields, diag

Pure wiring, no behavior yet: after this task the module compiles and behaves exactly as before (nothing sets `CLIMBING`, nothing starts an ascent). Kept separate so the big Task 5 diff is behavior-only.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: nothing new.
- Produces (Task 5 relies on these exact names): `MinerState.CLIMBING`; setting `climbLadders`; constants `ASCENT_STARVE_TICKS`, `ASCENT_COOLDOWN_TICKS`, `ASCENT_RESEARCH_COOLDOWN`, `LADDER_SEARCH_RADIUS`, `LADDER_SCAN_DOWN`, `LADDER_SCAN_UP`, `LADDER_EXCLUSION_TTL`, `CLIMB_STUCK_TICKS`, `CLIMB_PITCH`; fields `ladderExclusions`, `ascentColumn`, `ascentBase`, `ascentApproach`, `ascentStarvedTicks`, `ascentCooldown`, `ladderResearchCooldown`, `climbMaxY`, `climbNoProgressTicks`, `dismountTarget`, `diagWinClimbTicks`, `diagWinAscents`; method `resetAscent()`.

- [ ] **Step 1: Add `CLIMBING` to the state enum**

At `SuperMiner.java:82-87`, change:

```java
    private enum MinerState {
        IDLE,       // No blocks to mine
        MINING,     // Actively breaking a target block
        WALKING,    // Moving to a block via pathfinder or simple movement
        CLIMBING,   // Riding a ladder up during a sweep ascent (see tickAscent)
        RETURNING   // Walking back to mining area
    }
```

- [ ] **Step 2: Fix the exhaustive `getInfoString` switch**

At `SuperMiner.java:982-987` (`String stateTag = switch (state)`), add a case (this is a switch *expression* — the build breaks until every constant is covered):

```java
        String stateTag = switch (state) {
            case IDLE -> "Idle";
            case MINING -> "Mining";
            case WALKING -> "Walk";
            case CLIMBING -> "Climb";
            case RETURNING -> "Return";
        };
```

- [ ] **Step 3: Add the `climb-ladders` setting**

In the `// --- Pathfinder ---` settings block, directly after the `allowJump` setting (`SuperMiner.java:530-536`), insert:

```java
    private final Setting<Boolean> climbLadders = sgPathfinder.add(new BoolSetting.Builder()
        .name("climb-ladders")
        .description("When the area is mined out, walk to the nearest ladder and climb up until minable blocks appear. Sweep mode without a fixed area only.")
        .defaultValue(true)
        .build()
    );
```

- [ ] **Step 4: Add the ascent constants**

Directly after `CRUMB_STOP_MIN` (`SuperMiner.java:170`), insert:

```java
    // Sweep ladder ascent (LadderAscentPolicy / LadderColumnScan /
    // LadderDismountPolicy; docs/superpowers/specs/2026-07-08-superminer-ladder-ascent-design.md):
    // when the sweep is starved at a mined-out bottom, walk to the nearest
    // ladder column and climb until minable blocks appear.
    private static final int ASCENT_STARVE_TICKS = 50;        // 2.5s of confirmed starvation before committing
    private static final int ASCENT_COOLDOWN_TICKS = 300;     // 15s: commit to the new layer after a dismount
    private static final int ASCENT_RESEARCH_COOLDOWN = 100;  // 5s between ladder scans while starved
    private static final int LADDER_SEARCH_RADIUS = 24;       // horizontal ladder-scan radius (blocks)
    private static final int LADDER_SCAN_DOWN = 4;            // ladder-scan Y window below the feet...
    private static final int LADDER_SCAN_UP = 8;              // ...and above (entries matter, tops extend live)
    private static final int LADDER_EXCLUSION_TTL = 600;      // 30s: retry failed columns later
    private static final int CLIMB_STUCK_TICKS = 40;          // 2s without rising -> abort the climb
    private static final float CLIMB_PITCH = -35f;            // look up the ladder while climbing
```

- [ ] **Step 5: Add the ascent fields**

Directly after the `stuckBlocks` field (`SuperMiner.java:941`), insert:

```java
    // Sweep ladder ascent runtime state (see tickAscent). ascentColumn != null
    // means an ascent is in flight: approaching the base while state==WALKING,
    // riding up while state==CLIMBING.
    private WalkTargetExclusions ladderExclusions = new WalkTargetExclusions(LADDER_EXCLUSION_TTL);
    private LadderColumnScan.Column ascentColumn = null;
    private BlockPos ascentBase = null;       // ladder column base cell
    private BlockPos ascentApproach = null;   // walkable cell to path to (in front of the ladder)
    private int ascentStarvedTicks = 0;
    private int ascentCooldown = 0;
    private int ladderResearchCooldown = 0;
    private double climbMaxY = -Double.MAX_VALUE;
    private int climbNoProgressTicks = 0;
    private BlockPos dismountTarget = null;   // floor cell chosen to step off onto
```

Add the import (the `ru.smole.addon.feature.superminer` import block is alphabetized around `SuperMiner.java:43-63`):

```java
import ru.smole.addon.feature.superminer.LadderColumnScan;
```

- [ ] **Step 6: Add `resetAscent()` and lifecycle resets**

Add this method near the other small state helpers (e.g. right before `setState`, `SuperMiner.java:1122`):

```java
    /** Drops any in-flight ascent (approach or climb) without touching cooldowns. */
    private void resetAscent() {
        ascentColumn = null;
        ascentBase = null;
        ascentApproach = null;
        dismountTarget = null;
        climbMaxY = -Double.MAX_VALUE;
        climbNoProgressTicks = 0;
        ascentStarvedTicks = 0;
    }
```

In `onActivate()` (`SuperMiner.java:1000`), next to the `walkExclusions = new WalkTargetExclusions(...)` reset (line ~1052), add:

```java
        ladderExclusions = new WalkTargetExclusions(LADDER_EXCLUSION_TTL);
        resetAscent();
        ascentCooldown = 0;
        ladderResearchCooldown = 0;
```

In `onActivate()`'s diagnostics reset block (after `diagWinStuckExcluded = ...` style lines around `SuperMiner.java:1008-1012`), add:

```java
        diagWinClimbTicks = diagWinAscents = 0;
```

In `onDeactivate()` (`SuperMiner.java:1089`), after `exitState(state)`, add:

```java
        resetAscent();
```

- [ ] **Step 7: Add CLIMBING enter/exit cases to the state machine**

In `exitState` (`SuperMiner.java:1129-1166`), add before `default -> {}`:

```java
            case CLIMBING -> releaseAllKeys();
```

In `enterState` (`SuperMiner.java:1168-1207`), add before `default -> {}`:

```java
            case CLIMBING -> {
                climbMaxY = -Double.MAX_VALUE;
                climbNoProgressTicks = 0;
                dismountTarget = null;
            }
```

- [ ] **Step 8: Tick the new exclusions/cooldowns**

In `onTick`, next to `walkExclusions.tick(); stuckBlocks.tick(); ...` (`SuperMiner.java:1337-1339`), add:

```java
        ladderExclusions.tick();
        if (ascentCooldown > 0) ascentCooldown--;
        if (ladderResearchCooldown > 0) ladderResearchCooldown--;
```

- [ ] **Step 9: Diagnostics — fields, state bucket, format string**

Add two fields next to the other `diagWin*` declarations (search `private int diagWinReseeds`):

```java
    private int diagWinClimbTicks = 0;  // ticks spent in CLIMBING this window
    private int diagWinAscents = 0;     // ladder ascents triggered this window
```

In `diagTick()`'s state switch (`SuperMiner.java:1419-1423`), add:

```java
            case CLIMBING -> diagWinClimbTicks++;
```

Replace the `ChatUtils.info` call and its args (`SuperMiner.java:1436-1441`) with:

```java
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "stall %d | state M%d W%d C%d I%d flips %d | fwd %d%% front %d%% reseed %d asc %d | cand~%.1f | stuck %d/%d",
            elapsed / 1000.0, bps, diagWinBrokeDown, diagWinBrokeFlat, easesPerBlock,
            diagWinSnaps, diagWinTransitions,
            diagWinStallTicks, diagWinMiningTicks, diagWinWalkingTicks, diagWinClimbTicks, diagWinIdleTicks,
            diagWinStateFlips, fwdPct, frontPct, diagWinReseeds, diagWinAscents, avgCand, diagWinStuckExcluded, stuckBlocks.size());
```

In the window reset block right below (`SuperMiner.java:1443-1448`), add:

```java
        diagWinClimbTicks = diagWinAscents = 0;
```

- [ ] **Step 10: Build + full test suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: `BUILD SUCCESSFUL`, all existing tests + Tasks 1-3 tests pass. Behavior is unchanged (nothing reaches CLIMBING yet).

- [ ] **Step 11: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): CLIMBING state scaffolding — setting, constants, fields, diag

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01JXoz2edcaMd7Vs8Jc4hxLp"
```

---

### Task 5: Ascent driver — trigger, approach, climb, dismount

The behavior. One cohesive unit: `tickAscent()` owns the tick whenever an ascent is in flight, dispatched from `onTick` *before* the empty-blocks and crumb-stop early-returns (both fire in exactly the starved situation the ascent exists for, and neither may stomp an active climb).

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: everything Task 4 produced; `LadderAscentPolicy.shouldAscend` (Task 1); `LadderDismountPolicy.decide`/`Decision` (Task 2); `LadderColumnScan.Cell`/`Column`/`group`/`nearest` (Task 3); existing helpers `sweepOnlyCrumbsLeft()`, `findWalkTarget()`, `checkNoProgress(BlockPos)`, `handlePathfinding(BlockPos)`, `moveToward(BlockPos)`, `turnTowardWalk(float,float)`, `releaseAllKeys()`, `MovementHelper.isSafeToStandAt(World,BlockPos)`.
- Produces: nothing consumed later — this is the leaf task.

- [ ] **Step 1: Add imports**

In the `net.minecraft` import block (`SuperMiner.java:28-41`), add:

```java
import net.minecraft.block.LadderBlock;
import net.minecraft.registry.tag.BlockTags;
```

In the `ru.smole.addon` import block, add (alphabetical position):

```java
import ru.smole.addon.feature.superminer.LadderAscentPolicy;
import ru.smole.addon.feature.superminer.LadderDismountPolicy;
import ru.smole.addon.pathfinder.MovementHelper;
```

(Skip any of these already present.)

- [ ] **Step 2: Wire the dispatcher into `onTick`**

In `onTick`, directly after the RETURNING re-entry block (`SuperMiner.java:1353-1356`, the `if (state == MinerState.RETURNING) { setState(MinerState.IDLE); }`) and **before** the `// No blocks -> IDLE` block (line 1358), insert:

```java
        // Sweep ladder ascent: when the bottom is mined out, walk to the
        // nearest ladder and climb until minable blocks appear. Must run
        // BEFORE the empty-blocks and crumb-stop early-returns below — both
        // fire in exactly the starved situation the ascent exists for, and
        // neither may stomp an active approach/climb.
        if (tickAscent()) {
            diagTick();
            return;
        }
```

- [ ] **Step 3: Add the ascent driver methods**

Add a new section after `tickWalking`'s helpers (e.g. right after `checkNoProgress`, `SuperMiner.java:2660-2677`):

```java
    // =========================================================================
    // Sweep Ladder Ascent (see the 2026-07-08 ladder-ascent design)
    // =========================================================================

    /**
     * Ascent driver. Returns true when it owns this tick (an approach or climb
     * is in flight) — the caller must then skip the normal state tick. When no
     * ascent is active it only accumulates the starvation counter and fires
     * the trigger.
     */
    private boolean tickAscent() {
        if (!climbLadders.get() || mineMode.get() != MineMode.Sweep || useArea.get()) {
            if (ascentColumn != null || state == MinerState.CLIMBING) abortAscent(false);
            ascentStarvedTicks = 0;
            return false;
        }

        if (state == MinerState.CLIMBING) {
            tickClimbing();
            return true;
        }
        if (ascentColumn != null) {
            tickAscentApproach();
            return true;
        }

        // Not ascending: track starvation, maybe trigger. Never interrupt
        // active mining or an area return — starvation implies neither anyway.
        if (state == MinerState.MINING || state == MinerState.RETURNING) {
            ascentStarvedTicks = 0;
            return false;
        }
        boolean starved = blocksToMine.isEmpty() || sweepOnlyCrumbsLeft();
        ascentStarvedTicks = starved ? ascentStarvedTicks + 1 : 0;
        if (!LadderAscentPolicy.shouldAscend(ascentStarvedTicks, ASCENT_STARVE_TICKS, ascentCooldown)) {
            return false;
        }
        if (ladderResearchCooldown > 0) return false;

        LadderColumnScan.Column col = findLadderColumn();
        if (col == null) {
            // No ladder anywhere in range: degrade to today's behaviour
            // (crumb-stop / idle), but don't burn a world scan every tick.
            ladderResearchCooldown = ASCENT_RESEARCH_COOLDOWN;
            return false;
        }
        beginAscent(col);
        return true;
    }

    /**
     * One-shot world scan for the nearest climbable column. Runs only when the
     * ascent trigger fires — never per-tick. ~49x49x13 getBlockState calls,
     * comparable to one scanBlocks() pass.
     */
    private LadderColumnScan.Column findLadderColumn() {
        BlockPos feet = mc.player.getBlockPos();
        List<LadderColumnScan.Cell> cells = new ArrayList<>();
        BlockPos.Mutable probe = new BlockPos.Mutable();
        for (int x = feet.getX() - LADDER_SEARCH_RADIUS; x <= feet.getX() + LADDER_SEARCH_RADIUS; x++) {
            for (int z = feet.getZ() - LADDER_SEARCH_RADIUS; z <= feet.getZ() + LADDER_SEARCH_RADIUS; z++) {
                for (int y = feet.getY() - LADDER_SCAN_DOWN; y <= feet.getY() + LADDER_SCAN_UP; y++) {
                    probe.set(x, y, z);
                    if (mc.world.getBlockState(probe).isIn(BlockTags.CLIMBABLE)) {
                        cells.add(new LadderColumnScan.Cell(x, y, z));
                    }
                }
            }
        }
        if (cells.isEmpty()) return null;
        return LadderColumnScan.nearest(
            LadderColumnScan.group(cells), mc.player.getX(), mc.player.getZ(),
            c -> ladderExclusions.isExcluded(BlockPos.asLong(c.x(), c.baseY(), c.z())));
    }

    private void beginAscent(LadderColumnScan.Column col) {
        ascentColumn = col;
        ascentBase = new BlockPos(col.x(), col.baseY(), col.z());
        // Approach the cell in FRONT of the ladder (A* can stand there; the
        // ladder cell itself has a collision shape A* won't route into), then
        // push into the ladder for the mount. Vines etc. have no facing —
        // approach the cell directly.
        BlockState bs = mc.world.getBlockState(ascentBase);
        ascentApproach = bs.contains(LadderBlock.FACING)
            ? ascentBase.offset(bs.get(LadderBlock.FACING))
            : ascentBase;
        ascentStarvedTicks = 0;
        if (diagnostics.get()) diagWinAscents++;
        setState(MinerState.WALKING);
    }

    /** WALKING leg of the ascent: get to the ladder base and mount it. */
    private void tickAscentApproach() {
        BlockPos feet = mc.player.getBlockPos();
        boolean inColumn = feet.getX() == ascentColumn.x() && feet.getZ() == ascentColumn.z()
            && feet.getY() >= ascentColumn.baseY() - 1 && feet.getY() <= ascentColumn.topY();
        if (inColumn || mc.player.isClimbing()) {
            setState(MinerState.CLIMBING);
            return;
        }

        // The whole point of climbing is finding ore: if a rescan found a real
        // mass while we walked, drop the ascent and let the normal flow mine it.
        findWalkTarget();
        if (walkTargetViable) {
            resetAscent();
            setState(MinerState.IDLE);
            return;
        }

        nextTarget = ascentBase; // render the goal

        double dx = ascentApproach.getX() + 0.5 - mc.player.getX();
        double dz = ascentApproach.getZ() + 0.5 - mc.player.getZ();
        boolean nearApproach = dx * dx + dz * dz <= 1.5 * 1.5;
        BlockPos dest = nearApproach ? ascentBase : ascentApproach;

        if (checkNoProgress(dest)) {
            abortAscent(true); // can't reach this column — try another later
            return;
        }
        if (usePathfinder.get() && autoWalk.get() && !nearApproach) {
            handlePathfinding(dest);
        } else {
            // Final push into the ladder cell (or the whole trip when the
            // pathfinder is off) — moveToward pre-rotates and walks straight.
            moveToward(dest);
        }
    }

    /** CLIMBING leg: ride the ladder up until the dismount policy says stop. */
    private void tickClimbing() {
        BlockPos feet = mc.player.getBlockPos();

        // Dismount leg: walk off the ladder onto the chosen floor cell.
        if (dismountTarget != null) {
            double ddx = dismountTarget.getX() + 0.5 - mc.player.getX();
            double ddz = dismountTarget.getZ() + 0.5 - mc.player.getZ();
            boolean arrived = ddx * ddx + ddz * ddz <= 0.25
                || (mc.player.isOnGround() && !mc.player.isClimbing());
            if (arrived) {
                finishAscent();
                return;
            }
            moveToward(dismountTarget);
            return;
        }

        // Knocked off / walked off: on the ground away from the column. Not
        // the ladder's fault — no exclusion; the trigger may retry it.
        boolean inColumn = feet.getX() == ascentColumn.x() && feet.getZ() == ascentColumn.z();
        if (!mc.player.isClimbing() && !inColumn && mc.player.isOnGround()) {
            abortAscent(false);
            return;
        }

        // The scan window clips topY at +8; while nearing the top, extend it
        // live so a tall shaft is not mistaken for "ran out of ladder".
        if (feet.getY() >= ascentColumn.topY() - 2) {
            BlockPos.Mutable up = new BlockPos.Mutable(
                ascentColumn.x(), ascentColumn.topY() + 1, ascentColumn.z());
            while (mc.world.getBlockState(up).isIn(BlockTags.CLIMBABLE)) {
                ascentColumn = new LadderColumnScan.Column(
                    ascentColumn.x(), ascentColumn.z(), ascentColumn.baseY(), up.getY());
                up.setY(up.getY() + 1);
            }
        }

        // Y-progress watchdog.
        double y = mc.player.getY();
        if (y > climbMaxY + 0.05) {
            climbMaxY = y;
            climbNoProgressTicks = 0;
        } else {
            climbNoProgressTicks++;
        }

        BlockPos exit = standableExit(feet);
        LadderDismountPolicy.Decision d = LadderDismountPolicy.decide(
            climbMassNearby(),
            exit != null,
            feet.getY() >= ascentColumn.topY(),
            climbNoProgressTicks,
            CLIMB_STUCK_TICKS);

        switch (d) {
            case DISMOUNT -> dismountTarget = exit;
            case ABORT -> abortAscent(true);
            case CONTINUE -> {
                // Face the ladder's wall, look up, hold forward — vanilla
                // climbing does the rest. No mining from the ladder.
                turnTowardWalk(climbYaw(feet), CLIMB_PITCH);
                mc.options.forwardKey.setPressed(true);
                mc.options.jumpKey.setPressed(false);
                mc.options.sprintKey.setPressed(false);
                mc.options.sneakKey.setPressed(false); // sneak freezes the climb
                nextTarget = new BlockPos(ascentColumn.x(), ascentColumn.topY(), ascentColumn.z());
            }
        }
    }

    /**
     * A viable cluster within horizontal reach at a height workable from here
     * (feet-1 .. feet+2) — the "saw ore while climbing" dismount cue. Same
     * 5x5x5 cluster counting as scanWalkTarget, but Y-banded so an old mass
     * far below (walk-exclusion expiry) can't pull the miner back down.
     */
    private boolean climbMassNearby() {
        if (blocksToMine.isEmpty()) return false;
        BlockPos feet = mc.player.getBlockPos();
        double r = range.get() * 1.5;
        double rSq = r * r;
        BlockPos.Mutable probe = new BlockPos.Mutable();
        for (BlockPos pos : blocksToMine) {
            int dy = pos.getY() - feet.getY();
            if (dy < -1 || dy > 2) continue;
            double dx = pos.getX() + 0.5 - mc.player.getX();
            double dz = pos.getZ() + 0.5 - mc.player.getZ();
            if (dx * dx + dz * dz > rSq) continue;
            int cluster = 0;
            for (int cx = -2; cx <= 2; cx++) {
                for (int cy = -2; cy <= 2; cy++) {
                    for (int cz = -2; cz <= 2; cz++) {
                        probe.set(pos.getX() + cx, pos.getY() + cy, pos.getZ() + cz);
                        if (blocksToMineSet.contains(probe)) cluster++;
                    }
                }
            }
            if (WalkTargetPolicy.viable(cluster)) return true;
        }
        return false;
    }

    /**
     * The best standable cell next to the ladder at the current climb height,
     * or null. Prefers the side with the most candidates around it, so the
     * dismount steps toward the mass it is about to mine.
     */
    private BlockPos standableExit(BlockPos feet) {
        BlockPos cell = new BlockPos(ascentColumn.x(), feet.getY(), ascentColumn.z());
        BlockPos best = null;
        int bestNear = -1;
        for (Direction dir : Direction.Type.HORIZONTAL) {
            BlockPos n = cell.offset(dir);
            if (!MovementHelper.isSafeToStandAt(mc.world, n)) continue;
            int near = 0;
            for (BlockPos pos : blocksToMine) {
                if (Math.abs(pos.getY() - n.getY()) <= 2
                    && Math.abs(pos.getX() - n.getX()) <= 4
                    && Math.abs(pos.getZ() - n.getZ()) <= 4) near++;
            }
            if (near > bestNear) {
                bestNear = near;
                best = n;
            }
        }
        return best;
    }

    /** Yaw that faces the ladder's supporting wall (a climbing player's view). */
    private float climbYaw(BlockPos feet) {
        BlockPos cell = new BlockPos(ascentColumn.x(), feet.getY(), ascentColumn.z());
        BlockState s = mc.world.getBlockState(cell);
        if (s.contains(LadderBlock.FACING)) {
            return dirYaw(s.get(LadderBlock.FACING).getOpposite());
        }
        // Vines etc.: face any solid horizontal neighbour (the wall).
        for (Direction dir : Direction.Type.HORIZONTAL) {
            BlockPos n = cell.offset(dir);
            if (mc.world.getBlockState(n).isSolidBlock(mc.world, n)) return dirYaw(dir);
        }
        return mc.player.getYaw();
    }

    /** Player yaw looking along a horizontal direction (same formula as moveToward). */
    private static float dirYaw(Direction dir) {
        return (float) Math.toDegrees(Math.atan2(dir.getOffsetZ(), dir.getOffsetX())) - 90f;
    }

    /** Successful dismount: commit to this layer for the cooldown, back to IDLE. */
    private void finishAscent() {
        releaseAllKeys();
        ascentCooldown = ASCENT_COOLDOWN_TICKS;
        resetAscent();
        setState(MinerState.IDLE);
    }

    /** Abort the ascent; excludeColumn=false when the failure wasn't the ladder's fault. */
    private void abortAscent(boolean excludeColumn) {
        if (excludeColumn && ascentBase != null) ladderExclusions.exclude(ascentBase.asLong());
        ladderResearchCooldown = ASCENT_RESEARCH_COOLDOWN;
        resetAscent();
        releaseAllKeys();
        if (state != MinerState.IDLE) setState(MinerState.IDLE);
    }
```

- [ ] **Step 4: Bypass the "still mining here" gate in `handlePathfinding` during an ascent**

In `handlePathfinding` (`SuperMiner.java:3193`), wrap the reachable-blocks gate — everything from `// Count reachable blocks within mining distance` (line ~3201) through the closing `} else { initialBlocksInRange = 0; }` (line ~3233) — in:

```java
        // A ladder-ascent approach must not be parked by the "still mining
        // here" gate below: the reachable crumbs around a starved bottom are
        // exactly what the ascent is leaving behind.
        if (ascentColumn == null) {
            ... existing gate code, unchanged, re-indented one level ...
        }
```

(The local `blocksWithinMiningDist` is not used after the gate; nothing else changes.)

- [ ] **Step 5: Add the fallthrough-safety case to the state-tick switch**

In `onTick`'s state switch (`SuperMiner.java:1390-1395`), add:

```java
            case CLIMBING -> tickClimbing(); // normally unreachable: tickAscent owns CLIMBING ticks
```

- [ ] **Step 6: Build + full test suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: `BUILD SUCCESSFUL`, all tests pass.

If `BlockTags.CLIMBABLE` fails to resolve, the Yarn class is `net.minecraft.registry.tag.BlockTags` in 1.21.x — check the mapped name with `grep -rn "BlockTags" src/main/java/` for existing usage or the Loom-provided sources.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): sweep ladder ascent — climb out of a mined-out bottom

Starved sweep (no viable mass + crumbs only, 2.5s) now finds the nearest
ladder column, walks to its base, rides it up while rescanning, and steps
off at the first layer with a workable mass. No A*/executor changes.

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_01JXoz2edcaMd7Vs8Jc4hxLp"
```

---

## Manual in-game verification (user, after implementation)

Not automatable — reproduce the mine-bottom scenario from the 2026-07-08 log with `diagnostics` on:

1. Let the miner work the bottom until starved (diag shows `cand~0`, `0.0 BPS`).
2. Within ~3 s expect `asc 1` in the diag line, the miner walking to a wall ladder, then `C≈20` ticks/window while riding up (head tilted ~35° up, facing the wall, no mining).
3. At the first layer with ore: steps off, diag returns to `M`-dominated windows, ~18-20 BPS flat sweeping. No re-climb for ≥15 s.
4. Failure drills: stand it at a bottom with no ladders in 24 blocks (expect old behavior, one ladder scan per 5 s max); block a ladder mid-shaft with a slab (expect abort after ~2 s stuck, column excluded, another ladder tried).
