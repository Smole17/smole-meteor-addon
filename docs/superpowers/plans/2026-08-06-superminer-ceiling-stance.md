# SuperMiner Ceiling Stance Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Walk the body under the overhead mass it is mining, instead of releasing the forward key and working the overhang from a two-block stand-off.

**Architecture:** A new pure policy (`CeilingStancePolicy`) answers "is the aim overhead" and "am I under it"; a new MINING body driver (`MinerStateMachine.tickCeilingStance`) picks the nearest standable overhead column and steers to it with `WalkSteerPolicy`'s octant quantiser, so the body travels correctly while the head looks straight up. The forward creep loses its overhead band, leaving one rule for one question. Mirrors `DigDownStancePolicy` / `tickDigDownStance` line for line.

**Tech Stack:** Java 17 source level, JUnit 5, Gradle wrapper. Build with **JDK 21** — the default JDK 25 breaks Lombok annotation processing.

## Global Constraints

- Build/test command (JDK 21 is mandatory):
  `JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home ./gradlew test`
- Policy classes are **pure**: no Minecraft types, no state, heavy javadoc, own unit test. World probes stay in `MinerStateMachine`.
- `CreepProbePolicy.PROBE_ABOVE` is the single source for the scan band ceiling — `BlockScanner.BAND_ABOVE` reads from it (`BlockScanner.java:81`). It must not be moved or deleted.
- **Another session is committing to this tree concurrently.** Before every edit, re-read the target region; commit at the end of every task so no work sits uncommitted.
- Spec: `docs/superpowers/specs/2026-08-06-superminer-ceiling-stance-design.md`

## File Structure

| File | Responsibility |
|---|---|
| `src/main/java/ru/smole/addon/feature/superminer/CeilingStancePolicy.java` | **create** — engages / underneath / stateWord |
| `src/test/java/ru/smole/addon/feature/superminer/CeilingStancePolicyTest.java` | **create** — the policy's unit test |
| `src/main/java/ru/smole/addon/feature/superminer/CreepProbePolicy.java` | **modify** — drop the overhead band from `counts` |
| `src/test/java/ru/smole/addon/feature/superminer/CreepProbePolicyTest.java` | **modify** — drop the overhead-distance cases |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java` | **modify** — `groundAhead(bearing)`, `ceilingGoal()`, `standable()`, `tickCeilingStance()`, the hook |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java` | **modify** — the `roof` token |

---

### Task 1: `CeilingStancePolicy` and its test

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/CeilingStancePolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/CeilingStancePolicyTest.java`

**Interfaces:**
- Consumes: `CreepProbePolicy.OVERHEAD_MIN` (existing, value 2)
- Produces:
  - `static boolean engages(int targetDy)`
  - `static boolean underneath(int blockX, int blockZ, int feetX, int feetZ)`
  - `static String stateWord(boolean enabled, boolean aimOverhead, boolean haveGoal, boolean under, boolean footed)`
  - `static final String OFF_CFG/OFF_AIM/OFF_NONE/UNDER/OFF_FOOT/WALK`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/CeilingStancePolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CeilingStancePolicyTest {

    // ---- engages: which aims are the stance's business ----------------------

    @Test
    void an_aim_above_the_body_slot_engages_the_stance() {
        assertTrue(CeilingStancePolicy.engages(2));
        assertTrue(CeilingStancePolicy.engages(3));
    }

    @Test
    void the_body_slot_and_the_floor_belong_to_the_creep_and_the_dig_down_stance() {
        assertFalse(CeilingStancePolicy.engages(1));
        assertFalse(CeilingStancePolicy.engages(0));
        assertFalse(CeilingStancePolicy.engages(-1));
    }

    @Test
    void the_engage_boundary_is_the_creep_probe_band() {
        // "Above the body's own 1x2 slot" is one question, asked once.
        assertTrue(CeilingStancePolicy.engages(CreepProbePolicy.OVERHEAD_MIN));
        assertFalse(CeilingStancePolicy.engages(CreepProbePolicy.OVERHEAD_MIN - 1));
    }

    // ---- underneath: the stop condition -------------------------------------

    @Test
    void the_own_column_is_underneath() {
        assertTrue(CeilingStancePolicy.underneath(10, -4, 10, -4));
    }

    @Test
    void a_neighbour_column_is_not_underneath_however_close_it_is() {
        // The regression this whole change is about: the old rule stopped the body
        // at a DISTANCE (CeilingReachPolicy.OVERHEAD_HORIZ_MAX = 2.0), which reads
        // "close enough to look at" and was used to mean "close enough to stand
        // under". One column over is under a metre away and is still not under it.
        assertFalse(CeilingStancePolicy.underneath(11, -4, 10, -4));
        assertFalse(CeilingStancePolicy.underneath(10, -3, 10, -4));
        assertFalse(CeilingStancePolicy.underneath(11, -3, 10, -4));
        assertFalse(CeilingStancePolicy.underneath(12, -4, 10, -4));
    }

    @Test
    void underneath_is_a_column_test_and_carries_no_height_term() {
        // Same x/z answers the same way whatever the caller's block is doing
        // vertically — the height question is engages()'s, and keeping the two
        // apart is what stops a single constant answering both again.
        assertTrue(CeilingStancePolicy.underneath(0, 0, 0, 0));
        assertFalse(CeilingStancePolicy.underneath(0, 1, 0, 0));
    }

    // ---- stateWord: no refusal may be silent --------------------------------

    @Test
    void every_guard_has_its_own_word() {
        assertEquals(CeilingStancePolicy.OFF_CFG,
            CeilingStancePolicy.stateWord(false, true, true, false, true));
        assertEquals(CeilingStancePolicy.OFF_AIM,
            CeilingStancePolicy.stateWord(true, false, true, false, true));
        assertEquals(CeilingStancePolicy.OFF_NONE,
            CeilingStancePolicy.stateWord(true, true, false, false, true));
        assertEquals(CeilingStancePolicy.UNDER,
            CeilingStancePolicy.stateWord(true, true, true, true, true));
        assertEquals(CeilingStancePolicy.OFF_FOOT,
            CeilingStancePolicy.stateWord(true, true, true, false, false));
        assertEquals(CeilingStancePolicy.WALK,
            CeilingStancePolicy.stateWord(true, true, true, false, true));
    }

    @Test
    void under_outranks_the_footing_refusal() {
        // A body already under its goal has nowhere to step, so a footing refusal
        // there would name a guard that never fired. Same requirement
        // VerticalChoicePolicy.refusalWord carries.
        assertEquals(CeilingStancePolicy.UNDER,
            CeilingStancePolicy.stateWord(true, true, true, true, false));
    }

    @Test
    void the_guard_order_holds_over_the_whole_input_space() {
        // Sweep every combination and assert the word is the FIRST failing guard in
        // the driver's own order, not merely a word consistent with the inputs.
        for (int bits = 0; bits < 32; bits++) {
            boolean enabled = (bits & 1) != 0;
            boolean aimOverhead = (bits & 2) != 0;
            boolean haveGoal = (bits & 4) != 0;
            boolean under = (bits & 8) != 0;
            boolean footed = (bits & 16) != 0;

            String expected;
            if (!enabled) expected = CeilingStancePolicy.OFF_CFG;
            else if (!aimOverhead) expected = CeilingStancePolicy.OFF_AIM;
            else if (!haveGoal) expected = CeilingStancePolicy.OFF_NONE;
            else if (under) expected = CeilingStancePolicy.UNDER;
            else if (!footed) expected = CeilingStancePolicy.OFF_FOOT;
            else expected = CeilingStancePolicy.WALK;

            assertEquals(expected,
                CeilingStancePolicy.stateWord(enabled, aimOverhead, haveGoal, under, footed),
                "bits=" + bits);
        }
    }
}
```

- [ ] **Step 2: Run the test and watch it fail**

Run:
```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home \
  ./gradlew test --tests "*CeilingStancePolicyTest"
```
Expected: compilation failure — `cannot find symbol: class CeilingStancePolicy`.

- [ ] **Step 3: Write the policy**

Create `src/main/java/ru/smole/addon/feature/superminer/CeilingStancePolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Where the body belongs while the head mines the ceiling — and the words for why it
 * is not going there.
 *
 * <p><b>The bug this exists for.</b> During MINING the body has exactly one driver,
 * {@code MinerStateMachine#tickCreepIntoWall}, and it presses forward only when
 * {@code wallInFront} finds wanted mass along a single ray. {@link CreepProbePolicy}
 * used to refuse overhead mass inside {@code CeilingReachPolicy.OVERHEAD_HORIZ_MAX}
 * (2.0), so the moment the remaining work was the overhang above, the forward key was
 * released and the miner worked it from wherever it happened to stop. That is the
 * reported «стоит и копает медленно», and by the module's own measured law
 * ({@code BPS ~= 20 x fwd%}) a released forward key IS the missing throughput.
 *
 * <p>The bound was the aim rule's, sized so the 3x3 ring of columns overhead stays
 * aimable — its own javadoc derives it from the diagonal neighbour at
 * {@code hypot(1.2, 1.2) = 1.70}. Answering "may I look at it" is not answering "am I
 * under it", and using one constant for both parked the body two blocks short.
 *
 * <p><b>Why a stance and not a bigger creep.</b> Digging down has the same shape and
 * already has the answer: {@code tickDigDownStance} exists because "the creep releases
 * forward and drives nothing at all at exactly the moment the stance matters". Mining
 * up had no counterpart — the ascent asymmetry {@link AscentStepPolicy} opens by
 * naming, applied to the body instead of the feet.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The world probes that
 * find a goal column and test its footing live in {@code MinerStateMachine}, next to
 * the scanner they ask.
 */
public final class CeilingStancePolicy {

    private CeilingStancePolicy() {}

    /**
     * Whether an aim this far off the feet is the stance's business.
     *
     * <p>{@link CreepProbePolicy#OVERHEAD_MIN} rather than a literal 2: "the first
     * layer above the body's own 1x2 slot" is one question and the creep already asks
     * it. This is the reuse that is justified — the same question, one definition —
     * as against the {@code OVERHEAD_HORIZ_MAX} borrow this class exists to undo,
     * where one constant answered two different questions.
     *
     * @param targetDy committed aim block Y minus feet Y
     */
    public static boolean engages(int targetDy) {
        return targetDy >= CreepProbePolicy.OVERHEAD_MIN;
    }

    /**
     * Whether the body already stands under this column — the stop condition, and
     * deliberately a COLUMN test rather than a distance.
     *
     * <p>"Am I under it" is exactly "is it my column". The same correction
     * {@link AimConditioningPolicy#degenerate(int, int, int, int)} made when it
     * replaced a {@code horizDist < 0.8} threshold: "Same column is therefore not an
     * approximation of the old threshold: it is the precise characterisation, and it
     * needs no tuning."
     *
     * <p>Carries no height term on purpose. How high the mass is, is
     * {@link #engages}'s question; keeping the two apart is what stops one constant
     * answering both again.
     */
    public static boolean underneath(int blockX, int blockZ, int feetX, int feetZ) {
        return blockX == feetX && blockZ == feetZ;
    }

    // ------------------------------------------------------------------ state word

    /** {@code creep-into-wall} off, or {@code pause-mining-while-moving} on — the two
     *  settings that stand the creep down, standing the stance down for the same
     *  reasons. */
    public static final String OFF_CFG = "off:cfg";
    /** The committed aim is not overhead: the creep owns this tick, as it always did. */
    public static final String OFF_AIM = "off:aim";
    /** Nothing overhead inside the working sector has a column the body could stand in. */
    public static final String OFF_NONE = "off:none";
    /** Already under the goal. The terminal state, and the correct answer — pressing
     *  on from here walks the body out from under the mass it is mining. */
    public static final String UNDER = "under";
    /** A goal the body is not yet under, and the step-down brake refuses the next cell. */
    public static final String OFF_FOOT = "off:foot";
    /** Steering toward the goal. */
    public static final String WALK = "walk";

    /**
     * The live word for the {@code roof} diagnostics token.
     *
     * <p>Every refusal past the trigger leaves a DISTINGUISHABLE mark: a predecessor
     * of the ascent feature was proved dead purely by elimination from an unchanging
     * word, and "bare {@code off} silently meant three different things" is a defect a
     * unit test catches and no in-game session does.
     *
     * <p><b>The order here is the arbitration and must match the driver's</b> — a word
     * naming a guard that did not fire is worse than no word. {@link #UNDER} outranks
     * {@link #OFF_FOOT} because a body already under its goal has nowhere to step.
     *
     * @param enabled     the settings that gate the creep also permit the stance
     * @param aimOverhead {@link #engages} held for this tick's committed aim
     * @param haveGoal    a standable overhead column was found in the sector
     * @param under       {@link #underneath} that goal
     * @param footed      {@code StepDownPolicy.mayAdvance} permits the next cell
     */
    public static String stateWord(boolean enabled, boolean aimOverhead,
                                   boolean haveGoal, boolean under, boolean footed) {
        if (!enabled) return OFF_CFG;
        if (!aimOverhead) return OFF_AIM;
        if (!haveGoal) return OFF_NONE;
        if (under) return UNDER;
        if (!footed) return OFF_FOOT;
        return WALK;
    }
}
```

- [ ] **Step 4: Run the test and watch it pass**

Run:
```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home \
  ./gradlew test --tests "*CeilingStancePolicyTest"
```
Expected: `BUILD SUCCESSFUL`, 8 tests passing.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/CeilingStancePolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/CeilingStancePolicyTest.java
git commit -m "feat(superminer): name where the body belongs under a ceiling"
```

---

### Task 2: The creep gives up the overhead band

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/CreepProbePolicy.java`
- Modify: `src/test/java/ru/smole/addon/feature/superminer/CreepProbePolicyTest.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java` (the `wallInFront` call site only)

**Interfaces:**
- Consumes: nothing new
- Produces: `CreepProbePolicy.counts(int dyOffFeet)` — **the `double probeDist` parameter is removed**. `OVERHEAD_MIN` and `PROBE_ABOVE` keep their present values and visibility; `BlockScanner.BAND_ABOVE` still reads `PROBE_ABOVE`.

- [ ] **Step 1: Rewrite the test first**

Replace the two overhead-band tests in `src/test/java/ru/smole/addon/feature/superminer/CreepProbePolicyTest.java`. Delete `overhead_mass_out_ahead_is_worth_closing_on`, `overhead_mass_already_underfoot_does_not_drive_the_body_on` and `the_overhead_stop_is_the_ceiling_reach_bound`, and put this in their place (keeping the `// ---- the overhead band` heading):

```java
    // ---- the overhead band now belongs to the stance ------------------------

    @Test
    void overhead_mass_no_longer_drives_the_creep_at_all() {
        // CeilingStancePolicy owns closing on overhead mass, and it walks the body
        // all the way under it instead of stopping two blocks short. Two rules for
        // one question is what stopped the body here in the first place.
        assertFalse(CreepProbePolicy.counts(2));
        assertFalse(CreepProbePolicy.counts(3));
    }

    @Test
    void the_body_slot_is_exactly_what_is_left() {
        assertTrue(CreepProbePolicy.counts(CreepProbePolicy.OVERHEAD_MIN - 1));
        assertFalse(CreepProbePolicy.counts(CreepProbePolicy.OVERHEAD_MIN));
    }
```

Then drop the `double` argument from the four surviving tests, so they read:

```java
    @Test
    void feet_level_counts_at_any_distance() {
        assertTrue(CreepProbePolicy.counts(0));
    }

    @Test
    void head_level_counts_at_any_distance() {
        assertTrue(CreepProbePolicy.counts(1));
    }

    @Test
    void above_the_worked_band_never_counts() {
        assertFalse(CreepProbePolicy.counts(CreepProbePolicy.PROBE_ABOVE + 1));
        assertFalse(CreepProbePolicy.counts(10));
    }

    @Test
    void below_the_feet_never_counts() {
        assertFalse(CreepProbePolicy.counts(-1));
    }
```

Delete `the_probe_band_matches_the_scan_band` — `PROBE_ABOVE` is no longer a bound `counts` applies; it is the scan band constant `BlockScanner` and the stance read, and Task 1's `the_engage_boundary_is_the_creep_probe_band` covers the constant that `counts` still uses.

- [ ] **Step 2: Run and watch it fail**

Run:
```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home \
  ./gradlew test --tests "*CreepProbePolicyTest"
```
Expected: compilation failure — `method counts cannot be applied to given types` (the test now passes one argument, the method takes two).

- [ ] **Step 3: Narrow `counts` to the body slot**

In `CreepProbePolicy.java`, replace the `counts` method and the class-comment paragraph that justified the overhead band.

Replace this paragraph of the class javadoc:

```
 * <p><b>Why the two bands need different rules.</b> A wall face needs no stop condition:
 * collision pins the body against it, and the instant the front block breaks the body slides
 * in one cell. Nothing collides with a ceiling. Pressing forward at overhead mass with the
 * same open-ended rule would walk the body straight out from under the mass it is working —
 * trading one stand-off for another. So the overhead band counts only while there is still
 * ground to cover, and the distance at which it stops counting is
 * {@link CeilingReachPolicy#OVERHEAD_HORIZ_MAX}, the same bound that decides a block is
 * overhead in the first place. Tied to that constant rather than written as a literal so
 * "close enough to work" and "close enough to stop walking" can never drift apart.
```

with:

```
 * <p><b>Why the overhead band left again (2026-08-06).</b> It was here, stopping at
 * {@link CeilingReachPolicy#OVERHEAD_HORIZ_MAX}, on the reasoning that nothing collides with
 * a ceiling so the press needs an explicit stop. The stop was right and the bound was not:
 * 2.0 is the AIM rule's, sized so the 3x3 ring of columns overhead stays aimable, and using
 * it here answered "may I look at it" where the question was "am I under it" — parking the
 * body two blocks short of every overhang and reproducing this class's own bug one layer up
 * («стоит и копает медленно»). Closing on overhead mass now belongs entirely to
 * {@link CeilingStancePolicy}, which walks the body under the column and stops on a column
 * test that needs no constant. One question, one rule, one place.
```

Then replace `counts`:

```java
    /**
     * Whether mass this far off the feet is worth pressing the body toward.
     *
     * <p>The body slot and nothing else, now — collision is the stop condition there, so it
     * needs no distance rule, which is why this takes no distance. Above it is
     * {@link CeilingStancePolicy}'s and below it is {@code StepDownPolicy}'s.
     *
     * @param dyOffFeet layer relative to the feet cell; {@code 0} is the feet slot
     */
    public static boolean counts(int dyOffFeet) {
        // The floor belongs to StepDownPolicy and the dig-down stance. A creep driven by it
        // would trundle around the rim of the pit it just dug — the case the original
        // body-height-only probe was written to avoid, and which stays avoided.
        if (dyOffFeet < 0) return false;
        return dyOffFeet < OVERHEAD_MIN;
    }
```

- [ ] **Step 4: Take the overhead loop out of `wallInFront`**

In `MinerStateMachine.java`, inside `wallInFront()`, delete the overhead probe block — the `for (int dy = CreepProbePolicy.OVERHEAD_MIN; ...)` loop together with the comment above it that begins "...and the rest of the worked band above them". The feet/eye line above it and the `blocksTheBody` terminator below it stay exactly as they are.

Then fix the paragraph in `wallInFront`'s javadoc that begins "<p>The band is {@link CreepProbePolicy}'s, not the body's own 1x2 slot." — replace that whole paragraph with:

```
     * <p>The band is the body's own 1x2 slot. It probed {@code feet+2} and {@code feet+3}
     * too between 2026-08-05 and 2026-08-06; that half moved to
     * {@link CeilingStancePolicy}, which walks the body UNDER overhead mass rather than
     * toward it and so cannot stop short of it. See {@link CreepProbePolicy}.
```

- [ ] **Step 5: Run and watch it pass**

Run:
```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home \
  ./gradlew test
```
Expected: `BUILD SUCCESSFUL`. The whole suite, not just this test — `counts` changed signature and `BlockScanner` reads `PROBE_ABOVE`.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/CreepProbePolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/CreepProbePolicyTest.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java
git commit -m "refactor(superminer): one definition of closing on overhead mass"
```

---

### Task 3: `groundAhead` takes the bearing it is probing

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java`

**Interfaces:**
- Produces: `private boolean groundAhead(float bearingDeg)` — the no-arg form is gone; `tickCreepIntoWall` passes `mc.player.getYaw()`.

This task is a pure refactor: no behaviour changes, because the only existing caller passes the yaw the method used to read itself. It is separated so Task 4's diff contains only new behaviour.

- [ ] **Step 1: Change the signature and the body**

Replace `groundAhead()` (near `MinerStateMachine.java:2259`, re-read to confirm) with:

```java
    /**
     * Whether the cell the body is about to walk into has solid footing under it.
     *
     * <p>Two conditions, and the second one is what keeps this from costing throughput.
     * The cell has to be one the body can actually ENTER — if solid mass is standing in
     * it, the body is not going anywhere and the creep is doing its real job, pressing
     * into the face, so there is no step down to refuse and this answers yes. Only when
     * the way is open does the floor under it matter.
     *
     * <p><b>The bearing is a parameter and not the live yaw.</b> The creep passes the yaw,
     * because the creep pushes the body along the live head and that is the cell it walks
     * into. {@code tickCeilingStance} travels on a bearing of its own — that is the whole
     * point of it, the head is looking straight up — so reading the yaw here would have
     * tested the footing of a cell the body was never going to enter.
     *
     * @param bearingDeg Minecraft yaw of the direction the body is travelling
     */
    private boolean groundAhead(float bearingDeg) {
        if (mc.player == null || mc.world == null) return true;
        double rad = Math.toRadians(bearingDeg);
        double ax = mc.player.getX() - Math.sin(rad) * StepDownPolicy.PROBE_AHEAD;
        double az = mc.player.getZ() + Math.cos(rad) * StepDownPolicy.PROBE_AHEAD;
        BlockPos cell = BlockPos.ofFloored(ax, mc.player.getY(), az);
        if (blocksTheBody(cell)) return true;               // not going in there anyway
        return blocksTheBody(cell.down());
    }
```

- [ ] **Step 2: Update the one existing caller**

In `tickCreepIntoWall`, change:

```java
        boolean creep = wall && StepDownPolicy.mayAdvance(groundAhead(), descent.dwelling());
```

to:

```java
        boolean creep = wall && StepDownPolicy.mayAdvance(
            groundAhead(mc.player == null ? 0f : mc.player.getYaw()), descent.dwelling());
```

- [ ] **Step 3: Build and run the suite**

Run:
```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home \
  ./gradlew test
```
Expected: `BUILD SUCCESSFUL`, same test count as Task 2.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java
git commit -m "refactor(superminer): probe the footing of the cell we are actually entering"
```

---

### Task 4: The `roof` diagnostics token

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`

**Interfaces:**
- Consumes: `diag.roofState` and `diag.roofTicks`, written by `recordRoof` in Task 5
- Produces: the two public fields, plus a `roof <pct>% <word>` token on the `[SM diag]` line

- [ ] **Step 1: Add the fields**

Beside `public int fwdTicks` (near `MinerDiagnostics.java:100`, re-read to confirm), add:

```java
    /**
     * The ceiling-stance readout, and the reason it cannot be inferred from {@code fwd}.
     *
     * <p>{@code fwdTicks} counts ticks the CREEP pressed forward, and on every tick the
     * stance owns, the creep never runs — so a working stance and a dead one both read
     * {@code fwd 0%}. {@code roofTicks} is the stance's own half of the same measurement.
     *
     * <p>{@code roofState} is the important one. Read beside {@code ceil} in {@code shape}
     * (breaks in the 3x3 of columns overhead): {@code roof 0% off:none} with a non-zero
     * {@code ceil} is the 2026-08-06 bug back — the head working a ceiling the body is not
     * standing under.
     */
    public int roofTicks = 0;
```

And beside `public String ascState = "off";` (near `:135`), add:

```java
    /** Live ceiling-stance word — see {@link CeilingStancePolicy}. Deliberately NOT
     *  cleared in {@link #clearWindow()}, for the same reason {@code ascState} is not:
     *  the window boundary falls on an arbitrary tick and a blanked word reads as a
     *  state that never occurred. */
    public String roofState = CeilingStancePolicy.OFF_AIM;
```

Add the import for `ru.smole.addon.feature.superminer.CeilingStancePolicy` if the file imports policies individually.

- [ ] **Step 2: Clear the counter each window**

Find the line that resets the per-window counters (near `:806`):

```java
        candSum = walkPastReachable = approachHolds = fwdTicks = ledgeHolds = 0;
```

and add `roofTicks` to it:

```java
        candSum = walkPastReachable = approachHolds = fwdTicks = ledgeHolds = roofTicks = 0;
```

- [ ] **Step 3: Build the token and print it**

Beside `int fwdPct = ...` (near `:646`), add:

```java
        int roofPct = miningTicks > 0 ? roofTicks * 100 / miningTicks : 0;
```

Then in the `ChatUtils.info(...)` call, extend the format string by adding ` roof %d%% %s` immediately after the existing `fwd %d%% ledge %d`, so that fragment reads:

```
fwd %d%% ledge %d roof %d%% %s front %d%% sub %d reseed %d turn %s depth %s
```

and add the two arguments in the matching position of the argument list — immediately after `fwdPct, ledgeHolds,`:

```java
            stateFlips, shapeStr, fwdPct, ledgeHolds, roofPct, roofState, frontPct,
```

The format string and the argument list must be edited together; `ChatUtils.info` String.formats its first argument, so a count mismatch throws at runtime rather than at compile time.

- [ ] **Step 4: Build**

Run:
```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home \
  ./gradlew build
```
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Verify the format string by eye**

Re-read the whole `ChatUtils.info(` call and count `%` conversions against arguments. `%%` is a literal percent and takes no argument. This is the one defect in this plan that the compiler cannot catch.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java
git commit -m "feat(superminer): say whether the body is under the ceiling it works"
```

---

### Task 5: The stance driver

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java`

**Interfaces:**
- Consumes: `CeilingStancePolicy.engages/underneath/stateWord` (Task 1), `groundAhead(float)` (Task 3), `diag.roofState`/`diag.roofTicks` (Task 4), existing `WalkSteerPolicy.bearingOf/steer`, `SweepAimController.wrapDegrees`, `StepDownPolicy.mayAdvance`, `walker.releaseTravelKeys()`, `bodyPin`, `stepHop`, `descent.dwelling()`, `scanner.blocks`, `cfg.sweepArc`, `sweepFaceYaw`
- Produces: `private boolean tickCeilingStance(boolean breakPaused)`, `private BlockPos ceilingGoal()`, `private boolean standable(BlockPos cell)`, `private boolean inSweepSector(double dx, double dz)`

No unit test: this is a Minecraft-coupled driver, and the codebase's convention is that decisions live in tested pure policies while drivers do not get unit tests. The decisions this task adds are all in Task 1's policy or in Task 2/3's existing tested helpers. Verification is the compile plus the full suite.

- [ ] **Step 1: Add the import**

Confirm `CeilingStancePolicy` is imported at the top of `MinerStateMachine.java` alongside the other `ru.smole.addon.feature.superminer.*` policy imports; add it if the file imports policies individually.

- [ ] **Step 2: Write the goal probes**

Add these three private methods next to `groundAhead`/`blocksTheBody`:

```java
    /**
     * The nearest column with overhead mass in it that the body could stand in — the
     * stance's destination.
     *
     * <p><b>Not the committed aim target</b>, deliberately. The sweep retargets roughly
     * every tick, and a travel bearing recomputed from it would chatter the WASD octants
     * tick after tick — a key trace no player produces, and the exact stutter
     * {@code SweepPassPolicy}'s endpoint latch exists to keep out of the head. The nearest
     * qualifying column changes only when a block breaks.
     *
     * <p>Tests are ordered cheapest first: the band, then the running minimum, then the
     * sector, then the world probes. The own column short-circuits the last two — the body
     * is standing in it, so it is trivially standable, and its bearing is the sub-block
     * noise {@code AimConditioningPolicy} was written about, which no sector test should be
     * asked to interpret.
     */
    private BlockPos ceilingGoal() {
        if (mc.player == null || mc.world == null || scanner.blocks.isEmpty()) return null;
        BlockPos feet = mc.player.getBlockPos();
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        BlockPos best = null;
        double bestSq = Double.MAX_VALUE;
        for (BlockPos p : scanner.blocks) {
            int dy = p.getY() - feet.getY();
            if (dy < CreepProbePolicy.OVERHEAD_MIN || dy > CreepProbePolicy.PROBE_ABOVE) continue;
            double cx = p.getX() + 0.5 - px;
            double cz = p.getZ() + 0.5 - pz;
            double dsq = cx * cx + cz * cz;
            if (dsq >= bestSq) continue;
            BlockPos stand = new BlockPos(p.getX(), feet.getY(), p.getZ());
            boolean own = CeilingStancePolicy.underneath(
                p.getX(), p.getZ(), feet.getX(), feet.getZ());
            if (!own && (!inSweepSector(cx, cz) || !standable(stand))) continue;
            best = stand;
            bestSq = dsq;
        }
        return best;
    }

    /**
     * Whether the body could occupy this cell: both body cells clear, and something
     * solid under it.
     *
     * <p>Collision, not the mine set — this asks where a body can physically stand, so a
     * passable block (short grass, a flower) is not in the way and an un-whitelisted stone
     * is, exactly as {@link #frontObstacle} reads it.
     */
    private boolean standable(BlockPos cell) {
        return !blocksTheBody(cell)
            && !blocksTheBody(cell.up())
            && blocksTheBody(cell.down());
    }

    /**
     * Whether a horizontal offset points inside the working sector — the same anti-spin
     * bound {@link #inSweepCone} holds the aim pass to, asked of the body.
     *
     * <p>Without it the stance would happily walk off to a stray block behind the miner,
     * which is the "circles a few blocks to break them" the sweep arc was introduced to
     * end. A zero-length offset has no bearing and is the own column, which the caller has
     * already accepted.
     */
    private boolean inSweepSector(double dx, double dz) {
        float bearing = WalkSteerPolicy.bearingOf(dx, dz);
        if (!Float.isFinite(bearing)) return true;
        return Math.abs(SweepAimController.wrapDegrees(bearing - sweepFaceYaw))
            <= cfg.sweepArc.get().floatValue();
    }
```

- [ ] **Step 3: Write the driver**

Add next to `tickDigDownStance`:

```java
    /**
     * Walk the body under the ceiling it is mining.
     *
     * <p>The mirror of {@link #tickDigDownStance}, and it exists for the same sentence:
     * the creep drives nothing useful in this geometry. {@code wallInFront} probes a
     * single ray along the LIVE HEAD, and for a ceiling target that yaw is the bearing of
     * a sub-block horizontal offset — {@code AimConditioningPolicy} holds the yaw only
     * when the aim is own-column AND near-vertical, and explicitly excludes the ceiling
     * aim point from the second half ("a ratio of 1.4 — nowhere near vertical"). Correct
     * for the head, which needs that bearing to land the crosshair; wrong for the body,
     * which used to inherit it.
     *
     * <p>So the body gets a heading of its own. {@code WalkSteerPolicy} quantises it onto
     * the eight WASD octants, which are measured relative to the body yaw, so the body
     * travels correctly <em>while the head looks straight up</em> — the coupling this
     * whole change is about. Sprint off (a controlled walk, not a charge), and the
     * settings that stand the creep down stand this down too.
     *
     * @return whether this tick's body is the stance's to drive; {@code false} hands the
     *         tick back to {@link #tickCreepIntoWall} exactly as before this existed
     */
    private boolean tickCeilingStance(boolean breakPaused) {
        if (mc.options == null || mc.player == null || mc.world == null) return false;
        boolean enabled = cfg.creepIntoWall.get()
            && !breakPaused
            && !cfg.pauseMiningWhileMoving.get();
        if (!enabled) {
            recordRoof(CeilingStancePolicy.OFF_CFG, false);
            return false;
        }
        BlockPos goal = ceilingGoal();
        if (goal == null) {
            recordRoof(CeilingStancePolicy.OFF_NONE, false);
            return false;
        }

        // This branch owns the movement keys and returns without ever reaching
        // tickCreepIntoWall, so an arc in flight stops being advanced here. Drop it —
        // cancel(), not reset(): the attempt count is keyed to the destination and must
        // outlive one interrupted arc, per HopArc.cancel's contract.
        stepHop.cancel();
        mc.options.jumpKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);

        BlockPos feet = mc.player.getBlockPos();
        if (CeilingStancePolicy.underneath(goal.getX(), goal.getZ(), feet.getX(), feet.getZ())) {
            // Under it: stand and let the head work. Pressing on from here is precisely
            // what walks the body out from under the mass it is mining.
            walker.releaseTravelKeys();
            bodyPin.reset();
            recordRoof(CeilingStancePolicy.UNDER, false);
            return true;
        }

        float bearing = WalkSteerPolicy.bearingOf(
            goal.getX() + 0.5 - mc.player.getX(), goal.getZ() + 0.5 - mc.player.getZ());
        if (!Float.isFinite(bearing)) {
            walker.releaseTravelKeys();
            bodyPin.reset();
            recordRoof(CeilingStancePolicy.UNDER, false);
            return true;
        }
        if (!StepDownPolicy.mayAdvance(groundAhead(bearing), descent.dwelling())) {
            // The same brake the creep answers to, asked about the cell this stance is
            // actually entering. Hold rather than hand back: the creep would only press
            // along the head yaw instead, which is where this went wrong to begin with.
            walker.releaseTravelKeys();
            bodyPin.reset();
            recordRoof(CeilingStancePolicy.OFF_FOOT, false);
            return true;
        }

        WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(
            SweepAimController.wrapDegrees(bearing - mc.player.getYaw()));
        mc.options.forwardKey.setPressed(s.forward());
        mc.options.backKey.setPressed(s.back());
        mc.options.leftKey.setPressed(s.strafe() < 0);
        mc.options.rightKey.setPressed(s.strafe() > 0);
        recordRoof(CeilingStancePolicy.WALK, true);
        // Same watchdog the creep feeds, for the same reason: a body leaning on something
        // it will never get past is caught by the policy that already exists rather than
        // by a second one written here.
        if (bodyPin.advance(true, mc.player.getX(), mc.player.getZ())) onBodyPinned();
        return true;
    }

    /** One tick of the {@code roof} token: the live word, and whether the body moved on it. */
    private void recordRoof(String word, boolean drove) {
        if (!cfg.diagnostics.get()) return;
        diag.roofState = word;
        if (drove) diag.roofTicks++;
    }
```

- [ ] **Step 4: Hook it in**

In `tickSweepMining`, between the dig-down stance block and the `tickCreepIntoWall(breakPaused);` call (around `MinerStateMachine.java:1500`, re-read to confirm), insert:

```java
        // ...and the mirror. A block above the body's own slot is a different movement
        // problem again: nothing collides with a ceiling, so there is no face to press
        // against and the body has to be walked UNDER the mass instead. The creep cannot
        // do it — it steers by the live head, which a ceiling aim turns into the bearing
        // of a sub-block offset. See tickCeilingStance.
        if (CeilingStancePolicy.engages(targetBlock.getY() - feetPos.getY())) {
            if (tickCeilingStance(breakPaused)) return;
        } else {
            recordRoof(CeilingStancePolicy.OFF_AIM, false);
        }
```

- [ ] **Step 5: Build and run the suite**

Run:
```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home \
  ./gradlew build
```
Expected: `BUILD SUCCESSFUL` — compile plus the full test suite. (`build`, not `test`, so the mixin/remap steps run over the changed runtime class.)

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java
git commit -m "feat(superminer): walk the body under the ceiling it is mining"
```

---

## Verification

After Task 5, from a clean state:

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home \
  ./gradlew build
git status --short
```

Expected: `BUILD SUCCESSFUL`, and no modified tracked files left uncommitted.

In-game verification is outstanding and cannot be done from here. The check is one `[SM diag]` window taken while the miner works an overhang:

- `roof` non-zero with the word cycling `walk` → `under` means the stance is driving.
- `roof 0% off:none` beside a non-zero `ceil` in `shape` means it is not, and the fault is in `ceilingGoal`'s filters.
- `roof 0% off:cfg` means `creep-into-wall` is off or `pause-mining-while-moving` is on — a setting, not a defect.
- `fwd` is expected to FALL and BPS to RISE; that pair is the signature of work moving from the creep to the stance, and reading `fwd` alone would misreport it as a regression.
