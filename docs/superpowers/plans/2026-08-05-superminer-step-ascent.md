# SuperMiner Step Ascent Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let SuperMiner gain a layer while mining, by clearing the three cells that turn the
block ahead into a mountable step and then taking that step with the jump model it already has.

**Architecture:** Ascent is a target priority inside `MINING`, never a state. A pure
`AscentStepPolicy` answers the geometry and the trigger; a thin `AscentGovernor` probes the
world, freezes one column and holds a deadline; the sweep gains a `STEP CARVE` aim slot beside
its own-column dig; the break gate gains a `STEP` refusal that spares the step; and the forward
creep gains a take-off that calls the existing `ClimbProbe` / `ClimbPolicy` / `HopArc`.

**Tech Stack:** Java 17 source level, Fabric / Meteor addon, JUnit 5, Lombok (unused here).

## Global Constraints

- **Build and test on JDK 21.** The machine default is JDK 25 and Lombok 1.18.30 fails on it.
  Every gradle command in this plan carries
  `-Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home`.
- **Spec is the source of truth:** `docs/superpowers/specs/2026-08-05-superminer-step-ascent-design.md`.
- **No new machine state.** Nothing in this plan adds a value to `MinerState` or a branch to
  the state dispatch.
- **No second jump driver.** The take-off is a new *caller* of `ClimbPolicy.climbHop`, never a
  new rule. `ClimbPolicy`, `ClimbProbe` and `HopArc` are used unchanged.
- **Pure policies carry the decisions.** Classes in `feature/superminer/` take no Minecraft
  types and get unit tests; classes in `feature/superminer/runtime/` may touch
  `MinecraftClient` and are not unit-tested.
- **Movement keys go through `WalkSteerPolicy`.** A head-relative key is not a valid answer to
  a travel-relative question; the body and the crosshair can differ by 180 degrees.
- **Javadoc carries the why.** Every class and non-obvious constant in this codebase explains
  the failure it exists for. Match that density.

---

### Task 1: `AscentStepPolicy` — the pure geometry and trigger

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/AscentStepPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/AscentStepPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `enum AscentStepPolicy.Cell { CLEAR, WANTED, BLOCKED }`
  - `static boolean carvable(boolean stepSolid, Cell landingLow, Cell landingHigh, Cell headroom)`
  - `static int remaining(Cell landingLow, Cell landingHigh, Cell headroom)`
  - `static boolean ascendNow(int lowerReachableCount, int lowerThinMax, boolean carvable)`
  - `static final int CARVE_CELLS = 3`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/AscentStepPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static ru.smole.addon.feature.superminer.AscentStepPolicy.Cell.*;

/**
 * The geometry of gaining a layer, expressed as decisions.
 *
 * <p>The miner descends freely and could not climb at all: its one climbing move is a jump
 * onto an existing one-block step, and in solid mass that step never exists. It has to be
 * carved — three cells cleared, one spared — and this is the arithmetic of that.
 */
class AscentStepPolicyTest {

    // ------------------------------------------------------------------ carvable

    @Test
    void a_solid_step_under_three_wanted_cells_is_carvable() {
        // The ordinary case in a mine face: the step is there, everything over it is ours.
        assertTrue(AscentStepPolicy.carvable(true, WANTED, WANTED, WANTED));
    }

    @Test
    void a_natural_step_costs_nothing_and_is_still_carvable() {
        // Cheapest ascent there is: the cells are already open, only the jump remains.
        assertTrue(AscentStepPolicy.carvable(true, CLEAR, CLEAR, CLEAR));
        assertEquals(0, AscentStepPolicy.remaining(CLEAR, CLEAR, CLEAR));
    }

    @Test
    void no_step_to_stand_on_is_never_carvable() {
        // Open air ahead: there is nothing to mount, whatever the cells above say.
        assertFalse(AscentStepPolicy.carvable(false, CLEAR, CLEAR, CLEAR));
        assertFalse(AscentStepPolicy.carvable(false, WANTED, WANTED, WANTED));
    }

    @Test
    void one_blocked_cell_kills_the_column_whichever_one_it_is() {
        // Bedrock, a WorldGuard-held rim block, anything outside the mine list that stops
        // the body: the column cannot be opened, so the tick must not commit to it.
        assertFalse(AscentStepPolicy.carvable(true, BLOCKED, WANTED, WANTED));
        assertFalse(AscentStepPolicy.carvable(true, WANTED, BLOCKED, WANTED));
        assertFalse(AscentStepPolicy.carvable(true, WANTED, WANTED, BLOCKED));
    }

    // ----------------------------------------------------------------- remaining

    @Test
    void remaining_counts_only_the_cells_that_still_need_breaking() {
        assertEquals(3, AscentStepPolicy.remaining(WANTED, WANTED, WANTED));
        assertEquals(2, AscentStepPolicy.remaining(CLEAR, WANTED, WANTED));
        assertEquals(1, AscentStepPolicy.remaining(CLEAR, CLEAR, WANTED));
        assertEquals(0, AscentStepPolicy.remaining(CLEAR, CLEAR, CLEAR));
    }

    @Test
    void remaining_never_exceeds_the_declared_cell_count() {
        assertEquals(AscentStepPolicy.CARVE_CELLS,
            AscentStepPolicy.remaining(WANTED, WANTED, WANTED));
    }

    // ------------------------------------------------------------------ trigger

    @Test
    void a_thinned_out_lower_layer_with_a_carvable_step_arms_the_ascent() {
        assertTrue(AscentStepPolicy.ascendNow(0, 3, true));
        assertTrue(AscentStepPolicy.ascendNow(3, 3, true), "the threshold itself arms");
    }

    @Test
    void work_still_within_reach_at_or_below_the_feet_outranks_climbing() {
        // The mirror of the descent trigger: you leave a layer when it has thinned to a
        // scatter, not while there is a face in front of you.
        assertFalse(AscentStepPolicy.ascendNow(4, 3, true));
        assertFalse(AscentStepPolicy.ascendNow(40, 3, true));
    }

    @Test
    void an_uncarvable_column_refuses_at_any_count() {
        // Nowhere to go up means the trigger must not arm — a commitment with no column
        // is the dead-trigger failure mode both predecessors died of, made observable.
        assertFalse(AscentStepPolicy.ascendNow(0, 3, false));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run:
```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home --tests "*AscentStepPolicyTest*"
```
Expected: compilation failure — `cannot find symbol: class AscentStepPolicy`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/AscentStepPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Whether a step up can be carved here, what it costs, and whether it is time.
 *
 * <p><b>The asymmetry this exists for.</b> Descent is a first-class mechanism in this module —
 * a trigger ({@code DescentGovernor#descendNow}), a priority slot in the aim chain, two brakes
 * and a commitment. Ascent was nothing: the one climbing move the module has is a jump onto an
 * existing one-block step ({@link ClimbPolicy}), and in a mine that step never exists. The
 * body-level preference ({@link SweepPassPolicy#PREFERRED_WEIGHT}, {@code FrontDrillPolicy})
 * eats it as fast as the face produces it, so what is left overhead is an overhang.
 *
 * <p><b>The geometry.</b> With feet at {@code F} and the cell ahead {@code A = F.offset(travel)},
 * gaining a layer needs exactly this:
 *
 * <ul>
 *   <li>{@code A} <b>stays solid</b> — it is the step;</li>
 *   <li>{@code A.up(1)} cleared — the landing's lower half;</li>
 *   <li>{@code A.up(2)} cleared — the landing's upper half;</li>
 *   <li>{@code F.up(2)} cleared — take-off headroom, without which a two-high corridor
 *       leaves ~0.2 blocks of rise and the step top is unreachable however long forward is
 *       held (see {@link ClimbPolicy#mountable}).</li>
 * </ul>
 *
 * <p>Which is baritone's {@code MovementAscend} — {@code src.up(2)}, {@code dest},
 * {@code dest.up(1)} — arrived at independently and for the same reasons. So ascent is three
 * ordinary breaks plus one jump, and needs no new movement primitive.
 *
 * <p><b>What is deliberately not here.</b> Whether to jump. That question already has an
 * owner in {@link ClimbPolicy#climbHop}, and the two dead predecessors of this feature both
 * died of a second climber that reinvented its rules. The carve does not authorise a hop; it
 * changes the world until the existing model says yes.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The world probes that classify
 * the cells live in {@code AscentGovernor}, next to the block scanner they ask.
 */
public final class AscentStepPolicy {

    private AscentStepPolicy() {}

    /** How many cells a carve clears. Three, and the fourth is the one it spares. */
    public static final int CARVE_CELLS = 3;

    /**
     * What stands in a cell the carve needs open.
     *
     * <p>The distinction that matters is {@link #WANTED} against {@link #BLOCKED}: the first
     * is work the sweep will do on its own once the cell is nominated, the second is a
     * surface the break gate will never hold the attack key on — a WorldGuard-held rim
     * block, bedrock, anything outside the mine list. Treating the second as work is how a
     * miner ends up committed to a column it can never open.
     */
    public enum Cell {
        /** Already passable — costs nothing. */
        CLEAR,
        /** Solid, and the break gate would hold the key on it. */
        WANTED,
        /** Solid, and it will not break. One of these makes the column unusable. */
        BLOCKED
    }

    /**
     * Whether a step can be carved in this column at all.
     *
     * <p>{@code stepSolid} is asked as impassability, not as "is air" — a torch or a plant in
     * the travel column is not something to stand on, and reading it as one is the bug
     * {@link ClimbProbe} was built to stop repeating.
     *
     * @param stepSolid   the cell ahead at feet level is impassable, i.e. there is a step
     * @param landingLow  the cell one above the step
     * @param landingHigh the cell two above the step
     * @param headroom    the cell two above the player's own feet
     */
    public static boolean carvable(boolean stepSolid, Cell landingLow, Cell landingHigh,
                                   Cell headroom) {
        if (!stepSolid) return false;
        return landingLow != Cell.BLOCKED
            && landingHigh != Cell.BLOCKED
            && headroom != Cell.BLOCKED;
    }

    /**
     * How many of the three cells still need breaking. Zero means the step is ready and the
     * only thing left is the jump. Feeds the {@code asc} diagnostics token, which is the one
     * readout that separates "carves and cannot climb" from "never carves".
     */
    public static int remaining(Cell landingLow, Cell landingHigh, Cell headroom) {
        int n = 0;
        if (landingLow == Cell.WANTED) n++;
        if (landingHigh == Cell.WANTED) n++;
        if (headroom == Cell.WANTED) n++;
        return n;
    }

    /**
     * Whether to prefer climbing right now — the exact mirror of
     * {@link LayerDescentPolicy#descendNow}, and deliberately shaped the same way so the two
     * cannot drift.
     *
     * <p>Descent fires when the reachable mass at or above the feet has thinned to a scatter
     * while a solid column sits underfoot. Ascent fires when the reachable mass at or below
     * the feet has thinned to a scatter while a step can be carved ahead. The miner goes up
     * instead of standing there grinding the last crumbs, which is the design priority for
     * this module stated in the terms of one decision.
     *
     * <p><b>Not arguments here:</b> the layer dwell and the descend decision. They sit in
     * {@code AscentGovernor}, above the call to this method, exactly as {@code capped()} and
     * {@code dwelling()} sit in {@code DescentGovernor#descendNow} above its call to
     * {@link LayerDescentPolicy}. Keeping the arithmetic separate from the brakes is what
     * makes both of them testable.
     *
     * @param lowerReachableCount reachable, still-mineable, in-list blocks at or below the
     *                            feet within mining range
     * @param lowerThinMax        at or below this count the layer counts as thinned out
     * @param carvable            {@link #carvable} for the column the body is facing
     */
    public static boolean ascendNow(int lowerReachableCount, int lowerThinMax, boolean carvable) {
        return carvable && lowerReachableCount <= lowerThinMax;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run:
```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home --tests "*AscentStepPolicyTest*"
```
Expected: PASS, 10 tests.

- [ ] **Step 5: Run the whole suite to check nothing regressed**

Run:
```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: BUILD SUCCESSFUL, existing test count + 10.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/AscentStepPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/AscentStepPolicyTest.java
git commit -m "feat(superminer): the arithmetic of carving a step up"
```

---

### Task 2: The `climb-steps` setting and the shared threshold

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` (field
  declaration near line 87, builder near line 388)
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/DescentGovernor.java:45`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `public final Setting<Boolean> MinerSettings.climbSteps`
  - `static final int DescentGovernor.DESCEND_UPPER_THIN_MAX` (was `private`)

This task has no test of its own: a setting declaration and a visibility change are verified by
the build, and the behaviour they enable is tested in Tasks 3-6.

- [ ] **Step 1: Widen the descent threshold's visibility**

In `DescentGovernor.java`, change line 45 from `private static final` to package-visible and
say why, matching the comment `DESCEND_FLOOR_SOLID_MIN` already carries ten lines below it:

```java
    // Package-visible for the same reason DESCEND_FLOOR_SOLID_MIN is: AscentGovernor's
    // threshold is defined AS this one, so the two halves of the mirror cannot drift apart
    // into a miner that leaves a layer downward at one density and upward at another.
    static final int DESCEND_UPPER_THIN_MAX = 3;
```

- [ ] **Step 2: Declare the setting field**

In `MinerSettings.java`, add after the `creepIntoWall` declaration (line 87):

```java
    public final Setting<Boolean> climbSteps;
```

- [ ] **Step 3: Build the setting**

In `MinerSettings.java`, add immediately after the `creepIntoWall` builder block (which starts
at line 388) — same group, `sgPathfinder`:

```java
        climbSteps = sgPathfinder.add(new BoolSetting.Builder()
            .name("climb-steps")
            .description("Let the bot gain a layer while mining: when the work at and below its feet has thinned out, it clears the two blocks above the block in front and the one over its own head, then steps up onto what is left. Three ordinary breaks and one jump - it never goes anywhere to climb, it only climbs where it is already digging. The layer-dwell-ticks pace governs it exactly as it governs digging down, so it cannot ride up and down. Sweep mode only.")
            .defaultValue(true)
            .visible(() -> feetBandGoverns())
            .build()
        );
```

- [ ] **Step 4: Verify the build**

Run:
```bash
./gradlew compileJava -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/DescentGovernor.java
git commit -m "feat(superminer): the climb-steps setting"
```

---

### Task 3: `AscentGovernor` and the `asc` diagnostics token

The trigger becomes observable before anything acts on it. That order is deliberate: round 1 of
the layer ascent measured **dead** — zero ascents in 45 seconds — and was only diagnosable
because every rejection past the gate left a mark. Shipping the actuator first would have made
this feature's first session unreadable.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`
  (fields near line 81, `clearWindow` near line 665, the format string near line 626)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (field near line 130, tick at
  494, reset at 260, relocation at 538)

**Interfaces:**
- Consumes: `AscentStepPolicy.carvable/remaining/ascendNow/Cell` (Task 1),
  `MinerSettings.climbSteps` and `DescentGovernor.DESCEND_UPPER_THIN_MAX` (Task 2).
- Produces:
  - `public record AscentGovernor.Carve(BlockPos step, BlockPos landingLow, BlockPos landingHigh, BlockPos headroom, int remaining)`
    with `public boolean isCarveCell(BlockPos p)`
  - `public Carve AscentGovernor.carve()` — the committed carve, or `null`
  - `public boolean AscentGovernor.ascendNow()` — `carve() != null`
  - `public void AscentGovernor.tick()`, `reset()`, `onRelocated()`
  - `public String MinerDiagnostics.ascState`, `public int MinerDiagnostics.ascClimbs`,
    `public int MinerDiagnostics.ascAbandons`

- [ ] **Step 1: Add the diagnostics fields**

In `MinerDiagnostics.java`, add beside `ledgeHolds` (line 81):

```java
    /**
     * The step-ascent readout, written once a tick by {@code AscentGovernor}.
     *
     * <p>{@code ascState} is the important half and the counters are the confirmation.
     * A gate chain that goes quiet is only diagnosable if every rejection past the trigger
     * leaves a mark: round 1 of the removed layer ascent was proved dead by elimination from
     * 45 consecutive windows of an unchanging state word, and nothing else in the log could
     * have said so. See AscentGovernor for the word list.
     */
    public String ascState = "off";
    /** Layers actually gained this window — feet Y above the step it took off from. */
    public int ascClimbs = 0;
    /** Carves abandoned on the deadline this window. */
    public int ascAbandons = 0;
```

In `clearWindow()` (line 658), add to the counter reset block beside `hopsTaken`:

```java
        ascClimbs = ascAbandons = 0;
```

`ascState` is deliberately **not** cleared: it is a live state word, not a window census, and
blanking it once a second would print `off` for whichever tick happened to land on the boundary.

- [ ] **Step 2: Add the token to the diagnostics line**

In the `ChatUtils.info(...)` call (line 626), append `| asc %s` to the format string right
after `| hop %s`, and the argument after `hopStr`:

```java
                + "| blk %s | aim %s | wpr %d | wlk %s | froze %d | why %s | pin %s | hop %s | asc %s | fs %s",
```

and build `ascStr` beside `hopStr` (line 589):

```java
        // Step-ascent readout: the live state word, layers gained, carves abandoned. The
        // word matters more than the counters — `off` in every window means the trigger
        // never fired, `arm` means it fired and found no column, `c n/3` means it is
        // carving, and `hop` with no `up` means the carve works and the jump does not.
        String ascStr = ascState + " up" + ascClimbs + " x" + ascAbandons;
```

...then pass `ascStr` in the argument list immediately after `hopStr` and before
`failsafeToken`.

- [ ] **Step 3: Write the governor**

Create `src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java`:

```java
package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import ru.smole.addon.feature.superminer.AscentStepPolicy;
import ru.smole.addon.feature.superminer.BlockEval;
import ru.smole.addon.pathfinder.MovementHelper;

/**
 * Whether to climb a layer, and which column to carve to do it.
 *
 * <p>The mirror of {@link DescentGovernor}, and deliberately the smaller half. Descent needs
 * three brakes because breaking the block underfoot moves the body whether or not anything
 * agreed to it; a climb cannot happen by accident, so what this class needs is a trigger, one
 * frozen column and a deadline.
 *
 * <p><b>It holds no decision.</b> The geometry and the trigger arithmetic are
 * {@link AscentStepPolicy}; the jump is {@code ClimbPolicy}; the pace is
 * {@code DescentGovernor#dwelling}. What is left here is the world probes and the memo, which
 * is exactly the split that makes {@code DescentGovernor} untestable and everything it decides
 * tested.
 *
 * <p><b>Why the column is frozen.</b> The head roams the sweep sector while the body creeps
 * along it, so a column read live off the yaw jitters between neighbours and no carve ever
 * finishes — the same reason {@code sweepEndpointId} and {@code frontDrillId} are latched. The
 * step is held as an ABSOLUTE position rather than a direction: the body moves, and a frozen
 * direction re-derived from moved feet names a different cell every time it advances.
 *
 * <p><b>Why there is a deadline.</b> Two reasons, and the second is the one that bites. A
 * commitment nobody can finish would hold the step protection open forever; and
 * {@code MinerStateMachine}'s body-pin watchdog is suspended while a carve is committed —
 * the creep is deliberately pressed into a block that is deliberately not being broken, so the
 * pin fires by construction and would latch the very step the climb needs. Suspending a
 * watchdog is only safe when the thing suspending it cannot last.
 */
public final class AscentGovernor {

    /**
     * The layer counts as thinned out at this many reachable blocks at or below the feet.
     *
     * <p>Defined AS the descent threshold, not as a literal equal to it: the two are one
     * decision seen from opposite sides ("this layer is a scatter, leave it"), and a miner
     * that left a layer downward at one density and upward at another would be describing a
     * rule nobody wrote.
     */
    static final int ASCEND_LOWER_THIN_MAX = DescentGovernor.DESCEND_UPPER_THIN_MAX;

    /**
     * Ticks a committed carve has to finish before it is written off.
     *
     * <p>Twice {@code DESCEND_COMMIT_TICKS} because a carve is three breaks where a descent
     * is one, and comfortably past the {@code PIN_WINDOW_TICKS} it suspends — a deadline
     * shorter than the watchdog it silences would make the silence pointless.
     */
    private static final int CARVE_COMMIT_TICKS = 60;

    /**
     * Ticks a written-off column stays refused. Keyed to that column alone: a face the miner
     * could not open says nothing about the one beside it, and a global cooldown would turn
     * one bad column into a dead feature for five seconds at a time.
     */
    private static final int CARVE_COOLDOWN_TICKS = 100;

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final DescentGovernor descent;
    private final MinerDiagnostics diag;

    /** The cell that must NOT break: the step, ahead at feet level. Null when uncommitted. */
    private BlockPos step = null;
    private int commitTicks = 0;

    private BlockPos cooldownColumn = null;
    private int cooldownTicks = 0;

    // Per-tick memos. Every consumer on the tick asks the same question, and one of the
    // answers walks the scan set.
    private Carve carveTick = null;
    private boolean carveValid = false;
    /** The trigger's own half held this tick — the layer at and below the feet has thinned
     *  out — whether or not a column turned out to be carvable. Exists purely so the `asc`
     *  token can tell "never fired" from "fired and found nowhere to go", which are two
     *  different bugs with two different fixes. */
    private boolean armedTick = false;
    private int lowerReachableTick = 0;
    private boolean lowerReachableValid = false;

    public AscentGovernor(MinerSettings cfg, BlockScanner scanner, DescentGovernor descent,
                          MinerDiagnostics diag) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.descent = descent;
        this.diag = diag;
    }

    /**
     * A committed carve: the step to spare and the cells to clear.
     *
     * @param step        the block ahead at feet level; breaking it destroys the climb
     * @param landingLow  {@code step.up(1)}
     * @param landingHigh {@code step.up(2)}
     * @param headroom    the cell two above the player's own feet, re-derived every tick
     *                    because it moves with the body
     * @param remaining   how many of the three are still solid
     */
    public record Carve(BlockPos step, BlockPos landingLow, BlockPos landingHigh,
                        BlockPos headroom, int remaining) {

        /** Whether this position is one of the three cells the carve is clearing. */
        public boolean isCarveCell(BlockPos p) {
            return p.equals(landingLow) || p.equals(landingHigh) || p.equals(headroom);
        }
    }

    // ------------------------------------------------------------------- lifecycle

    public void reset() {
        clearCarve();
        cooldownColumn = null;
        cooldownTicks = 0;
        carveValid = lowerReachableValid = false;
        diag.ascState = "off";
    }

    /** A teleport invalidates the frozen column completely — it names a cell in a mine we
     *  were just lifted out of. */
    public void onRelocated() {
        reset();
    }

    /** Age the commitment and the cooldown, and notice a completed climb. Must run before
     *  any decision reads them, next to {@link DescentGovernor#tick()}. */
    public void tick() {
        carveValid = lowerReachableValid = false;
        if (cooldownTicks > 0) cooldownTicks--;

        // A climb is finished the moment the feet are above the step: it is the floor now.
        if (step != null && mc.player != null
                && mc.player.getBlockPos().getY() > step.getY()) {
            diag.ascClimbs++;
            clearCarve();
            return;
        }

        if (commitTicks > 0 && --commitTicks == 0) abandon();
    }

    // --------------------------------------------------------------------- decision

    /** Whether a carve is committed this tick. Equivalent to {@code carve() != null}; kept
     *  under the descent's name so the two halves read alike at the call sites. */
    public boolean ascendNow() {
        return carve() != null;
    }

    /**
     * The carve committed this tick, or {@code null}.
     *
     * <p>Memoized and self-priming, so it is safe to read from any point in the tick: the aim
     * chain, the break gate and the creep all ask it, and making the answer depend on which
     * of them ran first is the kind of ordering coupling this module has already paid for.
     */
    public Carve carve() {
        if (carveValid) return carveTick;
        carveValid = true;
        armedTick = false;
        carveTick = compute();
        diag.ascState = word();
        return carveTick;
    }

    private Carve compute() {
        if (mc.player == null || mc.world == null) return null;
        if (!cfg.climbSteps.get() || !cfg.feetBandGoverns()) return null;

        // The pace, and the incumbent. The dwell is the same brake, on the same clock, that
        // governs the sinking column — one layer, one move, then work it. And a descent
        // decision outranks a climb outright: they cannot both be right, and the depth cap
        // already bounds descent, so letting it win costs nothing.
        //
        // Note the dwell also supplies the anti-elevator hysteresis for free: LayerDwellPolicy
        // restarts the layer clock on ANY change of feet Y, upward included, so a completed
        // climb shuts both the floor and the next climb for the same window.
        if (descent.dwelling() || descent.descendNow()) {
            clearCarve();
            return null;
        }

        BlockPos feet = mc.player.getBlockPos();

        if (step != null) {
            Carve held = stillAhead(feet) ? probeAt(feet, step) : null;
            if (held == null) abandon();
            return held;
        }

        BlockPos ahead = feet.offset(Direction.fromHorizontalDegrees(mc.player.getYaw()));
        boolean cooling = cooldownTicks > 0 && ahead.equals(cooldownColumn);
        Carve fresh = cooling ? null : probeAt(feet, ahead);
        // Recorded before the decision, not after it: a trigger that holds and finds nowhere
        // to climb has to be distinguishable in the log from one that never held at all.
        armedTick = lowerReachable() <= ASCEND_LOWER_THIN_MAX;
        if (!AscentStepPolicy.ascendNow(lowerReachable(), ASCEND_LOWER_THIN_MAX, fresh != null)) {
            return null;
        }
        step = ahead;
        commitTicks = CARVE_COMMIT_TICKS;
        return fresh;
    }

    /** Whether the frozen step is still the cell dead ahead at feet level. The body creeps
     *  and is shoved; once it is not, the commitment names a cell the climb cannot use. */
    private boolean stillAhead(BlockPos feet) {
        if (step.getY() != feet.getY()) return false;
        return Math.abs(step.getX() - feet.getX()) + Math.abs(step.getZ() - feet.getZ()) == 1;
    }

    /** Build the carve for an absolute step cell, or {@code null} if this column cannot be
     *  opened. */
    private Carve probeAt(BlockPos feet, BlockPos stepCell) {
        boolean stepSolid = !MovementHelper.canWalkThrough(mc.world, stepCell);
        AscentStepPolicy.Cell low = classify(stepCell.up(1));
        AscentStepPolicy.Cell high = classify(stepCell.up(2));
        AscentStepPolicy.Cell head = classify(feet.up(2));
        if (!AscentStepPolicy.carvable(stepSolid, low, high, head)) return null;
        return new Carve(stepCell, stepCell.up(1), stepCell.up(2), feet.up(2),
            AscentStepPolicy.remaining(low, high, head));
    }

    /**
     * What stands in a cell.
     *
     * <p>Passability, not {@code isAir} — a torch in the column is not a wall. And
     * {@link BlockScanner#wantedAt} rather than set membership: the set is a throttled
     * snapshot of a banded sphere and says no to plenty of blocks the gate would happily
     * break, so classifying from it would write off columns that are perfectly open.
     */
    private AscentStepPolicy.Cell classify(BlockPos p) {
        if (MovementHelper.canWalkThrough(mc.world, p)) return AscentStepPolicy.Cell.CLEAR;
        return scanner.wantedAt(p) ? AscentStepPolicy.Cell.WANTED : AscentStepPolicy.Cell.BLOCKED;
    }

    /**
     * Reachable, still-mineable, in-list blocks at or BELOW the feet, saturating at the
     * threshold — the exact mirror of {@code DescentGovernor#computeUpperReachable}, down to
     * the saturation, because every caller only compares it against the bound and a full
     * layer would otherwise cost a reach check per block.
     *
     * <p>The feet layer counts here and in the upper count both. That overlap is deliberate
     * and harmless: the two triggers are separated by their second terms and by the explicit
     * descent-wins test above, not by the boundary.
     */
    private int lowerReachable() {
        if (lowerReachableValid) return lowerReachableTick;
        lowerReachableValid = true;
        lowerReachableTick = computeLowerReachable();
        return lowerReachableTick;
    }

    private int computeLowerReachable() {
        if (mc.player == null || mc.world == null || scanner.isEmpty()) return 0;
        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = cfg.range.get() * cfg.range.get();

        int n = 0;
        for (BlockPos pos : scanner.blocks) {
            if (pos.getY() > playerPos.getY()) continue;
            if (eyePos.squaredDistanceTo(Vec3d.ofCenter(pos)) > rangeSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f) continue;
            if (!e.accessible || !scanner.reachableFromEye(pos)) continue;
            if (++n > ASCEND_LOWER_THIN_MAX) return n;   // saturate; nobody needs the rest
        }
        return n;
    }

    // ------------------------------------------------------------------ bookkeeping

    private void abandon() {
        if (step != null) {
            cooldownColumn = step;
            cooldownTicks = CARVE_COOLDOWN_TICKS;
            diag.ascAbandons++;
        }
        clearCarve();
    }

    private void clearCarve() {
        step = null;
        commitTicks = 0;
    }

    /** The live state word for the {@code asc} token. See {@link MinerDiagnostics#ascState}. */
    private String word() {
        if (carveTick == null) return armedTick ? "arm" : "off";
        return carveTick.remaining() == 0 ? "hop" : "c " + carveTick.remaining() + "/"
            + AscentStepPolicy.CARVE_CELLS;
    }
}
```

- [ ] **Step 4: Wire it into the module**

In `SuperMiner.java`, add the field after the `diag` declaration (which ends around line 128;
the governor must come after `diag` because it writes to it, and after `descent` because it
asks it):

```java
    /** Whether to climb a layer, and which column to carve. @see AscentGovernor */
    final AscentGovernor ascent = new AscentGovernor(cfg, scanner, descent, diag);
```

Then, at the three lifecycle sites, add the ascent line beside the descent one:

- line 260 (activation reset), after `descent.reset(...)`:
```java
        ascent.reset();
```
- line 494 (per-tick), after `descent.tick()`:
```java
        ascent.tick();
```
- line 538 (relocation), after `descent.onRelocated(...)`:
```java
        ascent.onRelocated();
```

- [ ] **Step 5: Verify the build and the suite**

Run:
```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: BUILD SUCCESSFUL, same test count as Task 1 (no new tests — `AscentGovernor` is a
world adapter and is deliberately untested, exactly like `DescentGovernor`).

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): the ascent trigger, and the asc token that proves it fires"
```

---

### Task 4: `BreakBlocker.STEP` — spare the step

The protection lands before the thing it protects. The attack key is held **continuously** and
vanilla breaks whatever the crosshair crosses, so a sweep pass between two perfectly legal
endpoints would take the step out from under the climb in passing. That is exactly the failure
`BreakBlocker.FLOOR` was added for.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/BreakBlocker.java` (after `FLOOR`)
- Modify: `src/main/java/ru/smole/addon/feature/superminer/BreakGatePolicy.java`
  (`classify`, line 64)
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java`
  (constructor line 189, `driveBreakGate` line 1492, `recordBreakGate` line 1595)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (state machine construction,
  line 179)
- Test: `src/test/java/ru/smole/addon/feature/superminer/BreakGatePolicyTest.java`

**Interfaces:**
- Consumes: `AscentGovernor.carve()` and `Carve.step()` (Task 3).
- Produces:
  - `BreakBlocker.STEP` with label `"step"`
  - `BreakGatePolicy.classify(..., boolean stepRelease, ...)` — a new fourth parameter, after
    `floorRelease`
  - `MinerStateMachine(cfg, area, scanner, descent, ascent, selector, head, walker, breaker, path, diag)`
    — `ascent` inserted after `descent`

- [ ] **Step 1: Write the failing test**

Add to `src/test/java/ru/smole/addon/feature/superminer/BreakGatePolicyTest.java`:

```java
    @Test
    void the_step_a_carve_is_sparing_names_its_own_gate() {
        // The climb needs the block in front of the feet to survive, and the attack key is
        // held continuously — so a pass crossing it would break it without any decision
        // having been made. Same shape as the FLOOR release, same reason.
        assertEquals(BreakBlocker.STEP,
            BreakGatePolicy.classify(false, false, false, true, false, true, false, false, true));
    }

    @Test
    void a_whitelist_or_floor_refusal_still_outranks_the_step() {
        // Ordering is press-site order, and the step release is evaluated last of our three.
        assertEquals(BreakBlocker.WHITELIST,
            BreakGatePolicy.classify(false, true, false, true, false, true, false, false, true));
        assertEquals(BreakBlocker.FLOOR,
            BreakGatePolicy.classify(false, false, true, true, false, true, false, false, true));
    }

    @Test
    void the_step_release_outranks_every_vanilla_refusal() {
        // With our key up, vanilla's terms are moot; reporting one would point the next
        // investigation at the wrong layer.
        assertEquals(BreakBlocker.STEP,
            BreakGatePolicy.classify(false, false, false, true, true, false, true, true, false));
    }
```

Note the argument order used above:
`classify(breakPaused, whitelistRelease, floorRelease, stepRelease, attackLatched, cursorLocked, usingItem, piercingWeapon, blockTarget)`.

- [ ] **Step 2: Run test to verify it fails**

Run:
```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home --tests "*BreakGatePolicyTest*"
```
Expected: compilation failure — no `BreakBlocker.STEP`, and `classify` takes 8 arguments.

- [ ] **Step 3: Add the enum constant**

In `BreakBlocker.java`, insert directly after `FLOOR`:

```java
    /**
     * The crosshair rests on the step a committed step-ascent carve is sparing.
     *
     * <p>The one block a climb depends on surviving. Nothing aims at it — the carve targets
     * the three cells around it — but the attack key is held CONTINUOUSLY and vanilla breaks
     * whatever the crosshair crosses, so a sweep pass between two legal endpoints would take
     * the step away and leave the miner standing in the hole it was about to climb out of.
     * The same hazard, and the same fix, as {@link #FLOOR}.
     */
    STEP("step"),
```

- [ ] **Step 4: Add the parameter to `classify`**

In `BreakGatePolicy.java`, add the parameter after `floorRelease` and the branch after the
`FLOOR` one, plus its javadoc line:

```java
     * @param stepRelease      the crosshair block is the step a committed ascent carve is
     *                         sparing ({@code AscentGovernor})
```

```java
    public static BreakBlocker classify(boolean breakPaused,
                                        boolean whitelistRelease,
                                        boolean floorRelease,
                                        boolean stepRelease,
                                        boolean attackLatched,
                                        boolean cursorLocked,
                                        boolean usingItem,
                                        boolean piercingWeapon,
                                        boolean blockTarget) {
        // --- our key-up reasons, in press-site order ---
        if (breakPaused) return BreakBlocker.PAUSED;
        if (whitelistRelease) return BreakBlocker.WHITELIST;
        if (floorRelease) return BreakBlocker.FLOOR;
        if (stepRelease) return BreakBlocker.STEP;
        if (attackLatched) return BreakBlocker.LATCH;
```

- [ ] **Step 5: Give the state machine the governor**

In `MinerStateMachine.java`, add the field beside `descent` (line 169):

```java
    private final AscentGovernor ascent;
```

and the constructor parameter immediately after `descent` (line 190), with the assignment:

```java
    public MinerStateMachine(MinerSettings cfg, MiningArea area, BlockScanner scanner,
                             DescentGovernor descent, AscentGovernor ascent,
                             TargetSelector selector, HeadDriver head,
                             Walker walker, BreakDriver breaker, PathPilot path,
                             MinerDiagnostics diag) {
        ...
        this.ascent = ascent;
```

In `SuperMiner.java` line 179, pass it:

```java
    private final MinerStateMachine stateMachine = new MinerStateMachine(
        cfg, area, scanner, descent, ascent, selector, head, walker, breaker, path, diag);
```

- [ ] **Step 6: Wire the gate**

In `MinerStateMachine.driveBreakGate` (line 1492), after the `releaseForFloor` line:

```java
        // ...and the block a committed carve is sparing, asked where the block actually
        // breaks. The selectors never aim at it, which is exactly why this is needed: the
        // key is held continuously, so a pass crossing it breaks it with no decision behind
        // the break. See BreakBlocker.STEP.
        boolean releaseForStep = !releaseForWhitelist && !releaseForFloor && stepRefuses(cross);
```

Update the three uses:

```java
        deadAim.tick(releaseForWhitelist || releaseForFloor || releaseForStep || cross == null);
        if (mc.options != null) {
            mc.options.attackKey.setPressed(
                !breakPaused && !releaseForWhitelist && !releaseForFloor && !releaseForStep
                    && !breaker.attackLatched);
        }
        recordBreakGate(breakPaused, releaseForWhitelist, releaseForFloor, releaseForStep);
```

`releaseForStep` belongs in `deadAim.tick` for the same reason the other two do: holding an aim
on a block we refuse to break breaks nothing now and nothing later, so the turn away from it is
free — and omitting it would manufacture the dead-aim runs `DeadAimPolicy` exists to measure.

Add the probe beside `floorRefuses` (line 1529):

```java
    /**
     * Whether the crosshair is resting on the step a committed ascent carve is sparing.
     *
     * <p>Deliberately asked of {@code AscentGovernor} and not re-derived here: the candidate
     * set, the break gate and the body must refuse the same block, or the miner simply does
     * through one what it was forbidden through another.
     */
    private boolean stepRefuses(BlockPos cross) {
        if (cross == null) return false;
        AscentGovernor.Carve carve = ascent.carve();
        return carve != null && cross.equals(carve.step());
    }
```

Add the parameter to `recordBreakGate` (line 1595) and pass it through to `classify`:

```java
    private void recordBreakGate(boolean breakPaused, boolean releaseForWhitelist,
                                 boolean releaseForFloor, boolean releaseForStep) {
        if (mc.player == null) return;
        BreakBlocker blocker = BreakGatePolicy.classify(
            breakPaused,
            releaseForWhitelist,
            releaseForFloor,
            releaseForStep,
            breaker.attackLatched,
            ...
```

- [ ] **Step 7: Run tests to verify they pass**

Run:
```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: BUILD SUCCESSFUL. Fix any other `classify(` call sites the compiler names — there
should be none outside `MinerStateMachine` and the test.

- [ ] **Step 8: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/BreakBlocker.java \
        src/main/java/ru/smole/addon/feature/superminer/BreakGatePolicy.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java \
        src/test/java/ru/smole/addon/feature/superminer/BreakGatePolicyTest.java
git commit -m "feat(superminer): the break gate spares the step a carve is cutting"
```

---

### Task 5: The `STEP CARVE` aim slot

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java`
  (`tickSweepMining`, immediately after the own-column dig block that ends at line 1049)

**Interfaces:**
- Consumes: `AscentGovernor.carve()`, `Carve.isCarveCell` (Task 3); the `ascent` field (Task 4).
- Produces: nothing new.

- [ ] **Step 1: Insert the slot**

In `tickSweepMining`, directly after the `OWN-COLUMN DIG` block (which closes at line 1049) and
before the `PINNED PASSAGE` block:

```java
        // STEP CARVE (up). The mirror of the own-column dig above, one rung below it: a
        // descent decision outranks a climb, and AscentGovernor already refuses to arm while
        // descendNow() holds, so the ordering only makes explicit what cannot happen anyway.
        //
        // While a carve is committed the aim is drawn from its three cells, nearest first —
        // which is also how it reads: clear what is in your face, then the ceiling. This is a
        // PREFERENCE, never a pool restriction: if none of the three is in the candidate pool
        // this tick (occluded, out of pitch, not yet rescanned) the branch yields to the ones
        // below rather than parking the head on nothing, and the carve's own deadline is what
        // bounds a column that never becomes selectable.
        if (aim == null) {
            AscentGovernor.Carve carve = ascent.carve();
            if (carve != null) {
                double best = Double.MAX_VALUE;
                for (SweepAimController.Candidate c : candidates) {
                    if (!carve.isCarveCell(BlockPos.fromLong(c.id()))) continue;
                    double d = distSqOf(c);
                    if (d < best) {
                        best = d;
                        aim = c;
                    }
                }
            }
        }
```

- [ ] **Step 2: Verify the build and the suite**

Run:
```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: BUILD SUCCESSFUL, test count unchanged.

- [ ] **Step 3: Sanity-check the priority chain by reading it**

Confirm by eye that `tickSweepMining` now reads, in order: own-column dig, step carve, pinned
passage, front-drill, dense pass / re-aim — and that each later block is still guarded by
`if (aim == null)`. A block that forgot its guard would silently outrank everything above it.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java
git commit -m "feat(superminer): the sweep cuts the step it is going to climb"
```

---

### Task 6: The step-up hop

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java`
  (new field beside `bodyPin` ~line 274, `tickCreepIntoWall` line 1696, `reset()` line 395)

**Interfaces:**
- Consumes: `AscentGovernor.carve()` (Task 3); `ClimbProbe.probe`, `ClimbPolicy.climbHop`,
  `HopArc`, `WalkSteerPolicy.bearingOf` / `.steer`, `SweepAimController.wrapDegrees` (existing).
- Produces: nothing new.

**Why this is safe to place first in `tickCreepIntoWall`:** the creep runs **last** in the
mining tick — `driveBreakGate` at line 1348 and `tickCreepIntoWall` at line 1381, and the same
order in `parkHeadKeepMining` (1561/1563). By the time this runs the head and the attack key are
already driven for the tick, so owning the movement keys here suspends nothing. That is the
whole difference from the removed layer ascent, whose driver seized the tick from the FIRST line
of `tickWalking` and stood the body still through the head-turn phase.

- [ ] **Step 1: Add the imports and the arc field**

Add the imports `ru.smole.addon.pathfinder.ClimbProbe` and `net.minecraft.util.math.Direction`
if not already present.

Beside `bodyPin` (line 274):

```java
    /** The committed step-up arc. A hop is not a single-tick decision: ClimbPolicy.mountable
     *  needs onGround, which is false from the very next tick, so something has to remember
     *  the arc is in progress. Same class the walker uses, for the same reason. See HopArc. */
    private final HopArc stepHop = new HopArc();
    /** The step the arc was taken at; a different step is a different climb and its attempt
     *  count does not carry over. */
    private BlockPos stepHopStep = null;
```

In `reset()` (line 395), beside `bodyPin.reset()`:

```java
        stepHop.reset();
        stepHopStep = null;
```

- [ ] **Step 2: Write the hop driver**

Add this method directly above `tickCreepIntoWall`:

```java
    /**
     * Take the step the carve just finished cutting.
     *
     * <p>Nothing new is decided here. The carve does not authorise a jump — it changes the
     * world until {@link ClimbPolicy#climbHop} says yes, asked through {@link ClimbProbe} with
     * the same four inputs the walker's obstacle branch asks. This is a second CALLER of the
     * climb model, not a second climb model, and that distinction is the whole reason the two
     * removed ascent features are not being repeated.
     *
     * <p>The take-off is correct by construction: the creep has been pressing the body into
     * the face, so the jump leaves the ground with real horizontal velocity. A jump taken from
     * a standstill goes straight up and lands where it started, which is what
     * {@code ClimbPolicy}'s javadoc warns about and what killed the layer ascent's hop.
     *
     * <p>Steering goes through {@link WalkSteerPolicy} rather than pressing plain W: the head
     * is mining and can point up to 180 degrees away from the step, so a head-relative key
     * would carry the body past the step instead of onto it.
     *
     * @return true when the arc owns this tick's movement keys
     */
    private boolean tickStepHop() {
        if (mc.player == null || mc.world == null || mc.options == null) return false;
        if (!cfg.allowJump.get()) return false;

        AscentGovernor.Carve carve = ascent.carve();
        if (carve == null || !carve.step().equals(stepHopStep)) {
            // A different step is a different climb: nothing about the arcs spent on the
            // previous one applies here.
            stepHop.reset();
            stepHopStep = carve == null ? null : carve.step();
        }

        BlockPos feet = mc.player.getBlockPos();
        if (stepHop.advance(mc.player.isOnGround(), feet.getY()) == HopArc.Phase.FLYING) {
            driveHopKeys(feet, stepHopStep);
            return true;
        }
        if (carve == null || carve.remaining() > 0) return false;

        ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.world, feet, travelTo(feet, carve.step()));
        if (!ClimbPolicy.climbHop(ahead.rise(), ahead.landingClear(), ahead.headroomClear(),
                mc.player.isOnGround(), stepHop.attempts())) {
            return false;
        }
        stepHop.takeOff(feet.getY());
        diag.hopTaken();
        driveHopKeys(feet, carve.step());
        return true;
    }

    /** Hold the body along the step's bearing for the whole arc, jumping only from the
     *  ground. Sneak is released: it scales the movement input by 0.3 in the AIR too, so a
     *  sneaked hop has no carry. */
    private void driveHopKeys(BlockPos feet, BlockPos step) {
        if (step == null) return;
        float bearing = WalkSteerPolicy.bearingOf(step.getX() - feet.getX(),
            step.getZ() - feet.getZ());
        WalkSteerPolicy.Steer s = WalkSteerPolicy.steer(
            SweepAimController.wrapDegrees(bearing - mc.player.getYaw()));
        mc.options.forwardKey.setPressed(s.forward());
        mc.options.backKey.setPressed(s.back());
        mc.options.leftKey.setPressed(s.strafe() < 0);
        mc.options.rightKey.setPressed(s.strafe() > 0);
        mc.options.sprintKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
        mc.options.jumpKey.setPressed(mc.player.isOnGround());
    }

    /** The horizontal direction from the feet to an adjacent cell. */
    private static Direction travelTo(BlockPos feet, BlockPos step) {
        int dx = step.getX() - feet.getX();
        if (dx > 0) return Direction.EAST;
        if (dx < 0) return Direction.WEST;
        return step.getZ() - feet.getZ() > 0 ? Direction.SOUTH : Direction.NORTH;
    }
```

- [ ] **Step 3: Hook it into the creep and suspend the pin**

At the very top of `tickCreepIntoWall` (line 1697, after the `mc.options == null` guard):

```java
        // The arc owns the movement keys while it is in flight. This suspends nothing: the
        // creep runs LAST in the mining tick, so the head and the attack key are already
        // driven by the time we get here.
        if (tickStepHop()) return;
```

At the bottom of `tickCreepIntoWall`, replace the body-pin call (line 1729) with:

```java
        // ...and watch whether the push is achieving anything — unless a carve is committed,
        // in which case the body is pressed into a block that is deliberately NOT being
        // broken, so the pin fires by construction and would latch the very step the climb
        // needs. Safe to suspend only because the carve carries its own deadline
        // (AscentGovernor.CARVE_COMMIT_TICKS), after which the pin resumes with nothing
        // changed.
        if (ascent.ascendNow()) {
            bodyPin.reset();
        } else if (mc.player != null
                && bodyPin.advance(creep, mc.player.getX(), mc.player.getZ())) {
            onBodyPinned();
        }
```

- [ ] **Step 4: Verify the build and the suite**

Run:
```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: BUILD SUCCESSFUL, test count unchanged.

- [ ] **Step 5: Build the jar**

Run:
```bash
./gradlew build -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: BUILD SUCCESSFUL, a remapped jar in `build/libs/`.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java
git commit -m "feat(superminer): take the step the carve cut"
```

---

## Verification in game

The plan's tests prove the arithmetic; only a session proves the feature. Read the `asc` token
in the diagnostics line, in this order:

1. **`asc off` in every window** — the trigger never fires. This is the failure mode that
   killed round 1 of the layer ascent. The suspect is `lowerReachable`: check it against the
   `cand` token, since a face in front keeps the count well over 3 by design.
2. **`arm` with no `c`** — the trigger fires and no column is carvable. Check whether `BLOCKED`
   is coming from the whitelist rather than from geometry; the `wl` type tally names it.
3. **`c n/3` climbing, `up 0`, `x` rising** — carving works, the jump does not. The next thing
   to read is `ClimbProbe`'s three outputs at the moment of the deadline, and the `hop` token,
   which counts take-offs.
4. **`up` rising** — the feature works. Then watch `dY` and `Yrng` for whether the height is
   staying bounded, and `BPS` for whether the carve is paying for itself.

Date the jar before diagnosing anything from a log: the token set is a build fingerprint, and a
stale jar has already cost this project a whole diagnosis. `asc` appearing in the line at all is
the proof that the build under test contains this work.

---

## Self-Review

**Spec coverage:**

| Spec section | Task |
|---|---|
| `AscentStepPolicy` (pure, incl. `ascendNow`) | 1 |
| `climb-steps` setting | 2 |
| `AscentGovernor`, trigger, commitment, cooldown, `lowerReachable` | 3 |
| `ASCEND_LOWER_THIN_MAX` defined as the descent constant | 2 (visibility), 3 (definition) |
| Diagnostics `asc` token | 3 |
| `BreakBlocker.STEP` + `stepRefuses` + `deadAim` inclusion | 4 |
| `STEP CARVE` aim slot | 5 |
| The hop in `tickCreepIntoWall` | 6 |
| `bodyPin` suspension | 6 |
| Brakes / hysteresis (dwell reused, no ceiling) | 3 (`compute()` gates on `dwelling`/`descendNow`) |
| `chaseWorthwhile` untouched | all — no task modifies it |
| Tests | 1, 4 |

**Placeholder scan:** none — every step carries the literal code or the literal command.

**Type consistency:** `Carve` is produced in Task 3 and consumed by name in Tasks 4, 5 and 6
with the same accessors (`step()`, `remaining()`, `isCarveCell`). `classify`'s new parameter is
added in Task 4 and every call site in that same task. `MinerStateMachine`'s constructor gains
`ascent` in Task 4 and both its call sites are updated there. `ascent` is the field name in both
`SuperMiner` and `MinerStateMachine`.

**One thing left to the implementer's judgement:** whether `travelTo` deserves to move next to
`ClimbProbe` in the pathfinder package. It is three lines and has one caller; leaving it private
is the YAGNI answer unless a second caller appears.
