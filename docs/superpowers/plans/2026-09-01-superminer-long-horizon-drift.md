# SuperMiner Long-Horizon Drift Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make SuperMiner's excavation vary over minutes — heading, layer order, face raggedness — without moving the 20 blocks/second ceiling.

**Architecture:** One Ornstein-Uhlenbeck noise source with a three-minute time constant feeds two consumers. `TargetSelector` adds a bounded, one-sided penalty in degrees to each candidate's `costBias`, which can only reorder candidates that were already within that bound of each other. `DescentGovernor.leftoverMax()` stops returning the constant `0` and returns a drifting 0..3 instead, so layers stop coming out perfectly clean. Nothing per-tick changes, and the cost ordering inside a stretch is untouched.

**Tech Stack:** Java 21, Fabric, Minecraft 26.2 (official mappings, no refmap), Meteor Client `1.21.11-SNAPSHOT`, JUnit 5 (`org.junit.jupiter:junit-jupiter:5.10.2`), Gradle.

**Spec:** `docs/superpowers/specs/2026-09-01-superminer-long-horizon-drift-design.md`

---

> **SUPERSEDED IN ONE PLACE — the budget arithmetic. 2026-09-01.**
>
> This plan's Global Constraint that "the drift budget is bounded by
> `hopDeg(dist) + budgetDeg <= degPerTick`" is right in FORM and was executed against two
> different wrong values of `degPerTick`, in that order: 25 with no reason given, then 10.19
> from `AimCostPolicy.headDegPerTick`. The settled answer is 25 deg/tick, and the reason —
> which neither draft gave — is that `SweepRetargetPolicy.MIN_STROKE_DEG = 35` gates whether an
> eased stroke opens at all, and a face hop of 16.26 degrees is under it, so neither the `2/PI`
> bell factor nor the `max-turn-speed` cap applies. `headDegPerTick` prices a retarget stroke
> and is the wrong function for this motion. **Read
> `docs/superpowers/specs/2026-09-01-superminer-long-horizon-drift-design.md`, section "The
> budget, and what makes it a guarantee — CORRECTED TWICE", for the derivation and the code
> sites.**
>
> Two things below are therefore stale and are left standing as the record of what was
> executed: `DEFAULT_BIAS_DEG = 6.0` (it ships at **0.0** — the band is real but unmeasured in
> the field, so the operator opts in), and Task 2's ceiling tests (replaced by three tests that
> assert the inequalities the band rests on rather than a rate). Task 3's
> `DESCEND_LEFTOVER_DRIFT_MAX` also became the `drift-leftover` setting, default **0**, so both
> halves ship inert. The task bodies are not rewritten: they are a log, not instructions.

---

## Global Constraints

- **The ceiling is not to be crossed.** `AimCostPolicy.floorTicksPerBlock` is `max(breakTicks, hopDeg(dist) / degPerTick)`; for one-shot blocks the ceiling is 20 BPS while `hopDeg / degPerTick <= 1`. The drift budget is bounded by `hopDeg(dist) + budgetDeg <= degPerTick`, and Task 2 asserts that inequality in a test rather than trusting it.
- **Chaos is macro, never micro.** Time constant is 180 seconds. Nothing in this plan touches `HeadDriver`'s per-tick wobble, `RotationJitter`, or stroke variation.
- **The face stays contiguous.** No jumping to another region of the mining box.
- **The body stays on the ground and its gait is untouched.** No change to `Walker`, `PathPilot`, `TravelGaitPolicy` or `StepPacePolicy`.
- **Pure policy classes carry no Minecraft types** so they stay unit-testable, matching every existing `*Policy` in `feature/superminer/`.
- **The bias is one-sided.** A block in the preferred direction is penalised 0; one opposite is penalised `budgetDeg`. Never a discount — a two-sided bias would let two candidates differ by `2 * budgetDeg` and would break the arithmetic the ceiling guarantee rests on.

---

## File Structure

**Created:**
- `src/main/java/ru/smole/addon/feature/superminer/DriftField.java` — the noise source and both of its bounded readouts. Pure.
- `src/test/java/ru/smole/addon/feature/superminer/DriftFieldTest.java`

**Modified:**
- `runtime/MinerSettings.java` — one new setting, `drift-bias`.
- `runtime/TargetSelector.java:57-68` (constructor) and `:369` (the `costBias` computation).
- `runtime/DescentGovernor.java:41-45` (constructor) and `:60-67` — `DESCEND_LEFTOVER_MAX` retired, `leftoverMax()` made public and drifting.
- `runtime/MinerDiagnostics.java:216`, `:561`, `:770` — the census denominator stops being a constant.
- `feature/SuperMiner.java` — owns the single `DriftField`, advances it once per tick, seeds it on activate, and captures the live cap for the census.
- `src/test/java/ru/smole/addon/feature/superminer/AimCostPolicyTest.java` — two added tests pinning the budget against the ceiling.

**Do not touch:** `HeadDriver`, `RotationJitter`, `Walker`, `PathPilot`. The drift is macro; those are the per-tick layer and are explicitly out of scope.

---

### Task 1: The drift field

`RotationJitter` is already an Ornstein-Uhlenbeck process — mean-reverting noise clamped to [-1, 1] — with `TAU = 0.30` seconds. The shape is right; only the time constant is wrong for this job. `DriftField` is the same process at 180 seconds, with three channels: two horizontal ones that make a preference direction, and one scalar for the descent threshold.

Both readouts are bounded **by construction** rather than by the caller remembering to clamp. That is the whole safety argument, so it is what the test hammers.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/DriftField.java`
- Create: `src/test/java/ru/smole/addon/feature/superminer/DriftFieldTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `DriftField.TAU_SEC` = `180.0` (double)
  - `DriftField.DEFAULT_BIAS_DEG` = `6.0` (double) — the shipped `drift-bias` default, kept here so a pure test can assert against the real value
  - `new DriftField(java.util.Random)`
  - `void advance(double dtSec)`
  - `double biasDeg(double dirX, double dirZ, double budgetDeg)` — one-sided penalty in `[0, budgetDeg]`
  - `int leftover(int maxLeftover)` — in `[0, maxLeftover]`
  - `void reset()`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/DriftFieldTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The slow noise behind long-horizon drift.
 *
 * <p>Same Ornstein-Uhlenbeck shape as {@link RotationJitter}, six hundred times slower: the
 * miner's heading should be recognisably the same for a stretch of mining and recognisably
 * different a quarter of an hour later. Per-tick variation is {@code HeadDriver}'s job and
 * already exists.
 *
 * <p>The property that carries the whole design is BOUNDEDNESS. The budget is what keeps the
 * throughput ceiling intact, so a readout that could exceed its bound on an unlucky draw would
 * make the guarantee a hope. Both readouts clamp inside the class, not at the call site.
 */
class DriftFieldTest {

    /** One client tick. */
    private static final double TICK = 0.05;

    @Test
    void the_bias_never_exceeds_the_budget_and_is_never_a_discount() {
        DriftField f = new DriftField(new Random(11));
        double budget = 6.0;
        for (int i = 0; i < 20000; i++) {
            f.advance(TICK);
            for (double[] dir : new double[][] {{1, 0}, {0, 1}, {-1, 0}, {0, -1}, {3, 4}, {-7, 2}}) {
                double b = f.biasDeg(dir[0], dir[1], budget);
                assertTrue(b >= 0.0, "bias " + b + " was a discount");
                assertTrue(b <= budget + 1e-9, "bias " + b + " exceeded budget " + budget);
            }
        }
    }

    @Test
    void the_spread_between_two_directions_is_at_most_one_budget() {
        // This is the arithmetic the ceiling guarantee rests on: the worst case a candidate
        // can be mis-ordered by is one budget, not two. A two-sided bias would double it.
        DriftField f = new DriftField(new Random(23));
        double budget = 6.0;
        for (int i = 0; i < 20000; i++) {
            f.advance(TICK);
            double a = f.biasDeg(1, 0, budget);
            double b = f.biasDeg(-1, 0, budget);
            assertTrue(Math.abs(a - b) <= budget + 1e-9,
                "spread " + Math.abs(a - b) + " exceeded budget " + budget);
        }
    }

    @Test
    void a_zero_budget_turns_the_drift_off() {
        DriftField f = new DriftField(new Random(5));
        for (int i = 0; i < 1000; i++) {
            f.advance(TICK);
            assertEquals(0.0, f.biasDeg(1, 0, 0.0), 0.0);
            assertEquals(0.0, f.biasDeg(0, 1, 0.0), 0.0);
        }
    }

    @Test
    void a_direction_of_zero_length_gets_no_bias() {
        // A block at the eye has no bearing to prefer or avoid. Must not divide by zero.
        DriftField f = new DriftField(new Random(6));
        f.advance(TICK);
        assertEquals(0.0, f.biasDeg(0, 0, 6.0), 0.0);
    }

    @Test
    void the_preference_actually_moves_and_is_not_periodic() {
        DriftField f = new DriftField(new Random(7));
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (int i = 0; i < 60000; i++) {   // 50 minutes of ticks
            f.advance(TICK);
            double v = f.biasDeg(1, 0, 6.0);
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        assertTrue(max - min > 3.0,
            "the preference barely moved over 50 minutes: spread " + (max - min));
    }

    @Test
    void it_holds_its_heading_across_a_minute_and_forgets_it_across_an_hour() {
        // The point of the whole design: correlated over minutes, decorrelated over an hour.
        DriftField f = new DriftField(new Random(13));
        for (int i = 0; i < 4000; i++) f.advance(TICK);   // let it settle

        double start = f.biasDeg(1, 0, 6.0);
        for (int i = 0; i < 600; i++) f.advance(TICK);    // 30 seconds
        double afterHalfMinute = f.biasDeg(1, 0, 6.0);
        for (int i = 0; i < 72000; i++) f.advance(TICK);  // an hour
        double afterAnHour = f.biasDeg(1, 0, 6.0);

        assertTrue(Math.abs(afterHalfMinute - start) < Math.abs(afterAnHour - start),
            "half a minute (" + Math.abs(afterHalfMinute - start)
                + ") should stay closer than an hour (" + Math.abs(afterAnHour - start) + ")");
    }

    @Test
    void two_seeds_walk_different_paths() {
        // Two sessions on the same geometry must not dig the same hole.
        DriftField a = new DriftField(new Random(1));
        DriftField b = new DriftField(new Random(2));
        for (int i = 0; i < 6000; i++) { a.advance(TICK); b.advance(TICK); }
        assertNotEquals(a.biasDeg(1, 0, 6.0), b.biasDeg(1, 0, 6.0), 1e-6);
    }

    @Test
    void leftover_stays_inside_its_bound() {
        DriftField f = new DriftField(new Random(17));
        for (int i = 0; i < 20000; i++) {
            f.advance(TICK);
            int v = f.leftover(3);
            assertTrue(v >= 0 && v <= 3, "leftover " + v + " outside 0..3");
        }
    }

    @Test
    void a_leftover_bound_of_zero_is_the_old_behaviour() {
        // DESCEND_LEFTOVER_MAX was 0 and layers came out perfectly clean. Passing 0 must
        // reproduce that exactly, so the setting can be turned off without a second branch.
        DriftField f = new DriftField(new Random(19));
        for (int i = 0; i < 2000; i++) {
            f.advance(TICK);
            assertEquals(0, f.leftover(0));
            assertEquals(0, f.leftover(-1));
        }
    }

    @Test
    void leftover_uses_its_whole_range_over_a_long_run() {
        DriftField f = new DriftField(new Random(29));
        boolean sawLow = false, sawHigh = false;
        for (int i = 0; i < 120000; i++) {
            f.advance(TICK);
            int v = f.leftover(3);
            if (v == 0) sawLow = true;
            if (v == 3) sawHigh = true;
        }
        assertTrue(sawLow, "never left a clean layer over 100 minutes");
        assertTrue(sawHigh, "never left the maximum over 100 minutes");
    }

    @Test
    void reset_returns_it_to_the_middle() {
        DriftField f = new DriftField(new Random(31));
        for (int i = 0; i < 10000; i++) f.advance(TICK);
        f.reset();
        // At rest the preference has no direction, so no direction is penalised over another.
        assertEquals(f.biasDeg(1, 0, 6.0), f.biasDeg(-1, 0, 6.0), 1e-9);
    }

    @Test
    void a_non_positive_step_changes_nothing() {
        DriftField f = new DriftField(new Random(37));
        for (int i = 0; i < 100; i++) f.advance(TICK);
        double before = f.biasDeg(1, 0, 6.0);
        f.advance(0.0);
        f.advance(-1.0);
        assertEquals(before, f.biasDeg(1, 0, 6.0), 0.0);
    }

    @Test
    void the_shipped_default_is_the_one_the_settings_use() {
        assertEquals(6.0, DriftField.DEFAULT_BIAS_DEG, 0.0);
        assertEquals(180.0, DriftField.TAU_SEC, 0.0);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests 'ru.smole.addon.feature.superminer.DriftFieldTest'`
Expected: FAIL — compilation error, `cannot find symbol: class DriftField`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/DriftField.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.Random;

/**
 * Slow noise, for variation measured in minutes rather than ticks.
 *
 * <p>The same Ornstein-Uhlenbeck process {@link RotationJitter} uses — mean-reverting, clamped
 * to [-1, 1] — with a time constant six hundred times longer. {@code RotationJitter} exists to
 * make a single head movement look unrehearsed; this exists to make an HOUR of mining look
 * unrehearsed, which is a different problem with a different frequency.
 *
 * <p>Three channels. Two horizontal ones make a preference direction, which is what bends the
 * face's heading and leaves it ragged. One scalar decides how much of a layer the miner is
 * willing to leave behind before going down. Vertical drift is deliberately absent: the Y axis
 * belongs to the descent governor, and a preference that tilted would fight it.
 *
 * <p><b>Both readouts clamp here, not at the call site.</b> The budget is what keeps the
 * throughput ceiling intact — see the spec's arithmetic — so a readout that could overshoot on
 * an unlucky draw would turn a guarantee into a hope. {@link #biasDeg} is also ONE-SIDED: it
 * only ever penalises, never discounts, so two candidates can differ by at most one budget.
 * A two-sided bias would let them differ by two and would silently double the cost the ceiling
 * was computed against.
 *
 * <p>Pure; no Minecraft types, so it is unit-tested.
 */
public final class DriftField {

    /**
     * Three minutes. Long enough that a heading is recognisably the same for a stretch of
     * mining, short enough that it is recognisably different a quarter of an hour later.
     */
    public static final double TAU_SEC = 180.0;

    /**
     * The shipped {@code drift-bias}, in degrees. Lives here rather than in {@code
     * MinerSettings} so the pure ceiling test can assert against the value that actually
     * ships — {@code MinerSettings} carries Meteor types and cannot be reached from a
     * unit test.
     */
    public static final double DEFAULT_BIAS_DEG = 6.0;

    private static final double NOISE = Math.sqrt(0.5 / TAU_SEC);

    /**
     * Longest step the integrator will take in one call, in seconds. {@link RotationJitter}
     * caps at 0.25s against a 0.30s tau; the same ratio here would be minutes, which is
     * pointless — five seconds is far below tau and still absorbs a lag spike without the
     * walk jumping.
     */
    private static final double MAX_DT = 5.0;

    private final Random random;

    private double nx;
    private double nz;
    private double ns;

    public DriftField(Random random) {
        this.random = random;
    }

    public void advance(double dtSec) {
        if (dtSec <= 0) return;
        if (dtSec > MAX_DT) dtSec = MAX_DT;
        nx = step(nx, dtSec);
        nz = step(nz, dtSec);
        ns = step(ns, dtSec);
    }

    private double step(double n, double dt) {
        n += -(dt / TAU_SEC) * n + NOISE * Math.sqrt(dt) * random.nextGaussian();
        if (n > 1.0) return 1.0;
        if (n < -1.0) return -1.0;
        return n;
    }

    /**
     * What this field adds to the cost of a block lying in the horizontal direction
     * {@code (dirX, dirZ)}, in degrees.
     *
     * <p>Zero for a block dead in the preferred direction, {@code budgetDeg} for one dead
     * against it, and in between for everything else. The direction need not be a unit vector.
     */
    public double biasDeg(double dirX, double dirZ, double budgetDeg) {
        if (!(budgetDeg > 0)) return 0.0;
        double dirLen = Math.sqrt(dirX * dirX + dirZ * dirZ);
        if (!(dirLen > 0)) return 0.0;

        double px = nx, pz = nz;
        double pLen = Math.sqrt(px * px + pz * pz);
        if (!(pLen > 0)) return 0.5 * budgetDeg;
        if (pLen > 1.0) { px /= pLen; pz /= pLen; }

        double dot = (px * dirX + pz * dirZ) / dirLen;
        if (dot > 1.0) dot = 1.0;
        if (dot < -1.0) dot = -1.0;
        return (1.0 - dot) * 0.5 * budgetDeg;
    }

    /** How many reachable blocks the miner may leave above before descending, in [0, max]. */
    public int leftover(int maxLeftover) {
        if (maxLeftover <= 0) return 0;
        double u = (ns + 1.0) * 0.5;
        int v = (int) Math.floor(u * (maxLeftover + 1));
        if (v < 0) return 0;
        return Math.min(maxLeftover, v);
    }

    /** Back to rest — module toggled, or a fresh session. */
    public void reset() {
        nx = nz = ns = 0.0;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests 'ru.smole.addon.feature.superminer.DriftFieldTest'`
Expected: PASS, 12 tests.

- [ ] **Step 5: Run the whole suite**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. Baseline before this task is 1812 tests; expect 1824.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/DriftField.java \
        src/test/java/ru/smole/addon/feature/superminer/DriftFieldTest.java
git commit -m "feat(superminer): add the drift field — the same noise as the head's, six hundred times slower"
```

---

### Task 2: The budgeted tiebreak

`SweepAimController.selectBest` scores every candidate as `angularDistance(...) + c.costBias()` — one sum, in degrees. `TargetSelector:369` builds that `costBias` from `AimCostPolicy.costDeg`. Adding a bounded one-sided penalty there can only reorder candidates whose scores were already within the bound of each other, which on a dense face is many of them and costs nothing.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java:57-68`, `:369`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`
- Modify: `src/test/java/ru/smole/addon/feature/superminer/AimCostPolicyTest.java`

**Interfaces:**
- Consumes: `DriftField.biasDeg(double, double, double)`, `DriftField.DEFAULT_BIAS_DEG`, `DriftField.advance(double)`, `DriftField.reset()` from Task 1.
- Produces:
  - `MinerSettings.driftBias` — `Setting<Double>`, name `drift-bias`
  - `SuperMiner.drift` — the single shared `DriftField`, package-private field
  - `TargetSelector` constructor gains a trailing `DriftField drift` parameter

- [ ] **Step 1: Write the failing test**

Add to `src/test/java/ru/smole/addon/feature/superminer/AimCostPolicyTest.java`, inside the existing class:

```java
    // --- the drift budget against the ceiling ------------------------------

    /**
     * The inequality the whole long-horizon-drift design rests on.
     *
     * <p>{@code floorTicksPerBlock} is {@code max(breakTicks, hopDeg / degPerTick)}, so a
     * one-shot mine sits at exactly one tick per block — 20 BPS — while the head's angular
     * step stays inside one tick of travel. The drift adds at most one budget to that step,
     * so the budget is free precisely while {@code hop + budget <= degPerTick}.
     *
     * <p>Shipped values: sweep-speed 500 deg/s is 25 deg/tick, and the working stand-off is
     * three blocks.
     */
    @Test
    void the_shipped_drift_budget_is_free_at_the_working_stand_off() {
        double degPerTick = 25.0;
        double hop = AimCostPolicy.hopDeg(3.0);

        assertTrue(hop + DriftField.DEFAULT_BIAS_DEG <= degPerTick,
            "drift budget " + DriftField.DEFAULT_BIAS_DEG + " on top of a " + hop
                + " degree hop exceeds the head's " + degPerTick + " deg/tick");

        assertEquals(1.0, AimCostPolicy.floorTicksPerBlock(1, 3.0, degPerTick), 1e-9,
            "the undrifted ceiling was not 20 BPS to begin with");
    }

    /**
     * And the headroom it is spending, stated so a change to either constant fails loudly
     * rather than quietly eating throughput.
     */
    @Test
    void the_free_headroom_at_the_working_stand_off_is_what_the_spec_claims() {
        double degPerTick = 25.0;
        double headroom = degPerTick - AimCostPolicy.hopDeg(3.0);
        assertEquals(8.7, headroom, 0.05);
    }
```

If `AimCostPolicyTest` does not already import them, add:

```java
import static org.junit.jupiter.api.Assertions.assertTrue;
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests 'ru.smole.addon.feature.superminer.AimCostPolicyTest'`
Expected: FAIL — compilation error, `cannot find symbol: variable DriftField`, because Task 1's class is in the same package but the test file may not reference it yet. If Task 1 is already committed the symbol resolves and the test PASSES immediately — that is fine and expected for this one assertion pair; it is a guard, not a red-green cycle. Say so in your report.

- [ ] **Step 3: Add the setting**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java`, declare the field beside the other `Setting<Double>` declarations near the top:

```java
    public final Setting<Double> driftBias;
```

and add the builder in the `sgGeneral` group, immediately after the `packet-break` block:

```java
        driftBias = sgGeneral.add(new DoubleSetting.Builder()
            .name("drift-bias")
            .description("Degrees of extra head travel per block the miner may spend on picking a block that is not strictly the cheapest. It buys variation over MINUTES: a preference direction drifts on a three-minute time constant, so the face advances on a heading that wanders instead of an axis, layers come out ragged instead of planed, and two sessions on the same geometry do not dig the same hole. It is free until it is not, and the line is exact: the ceiling is one tick per block while the head's angular step stays inside one tick of travel, so the budget costs nothing while `hop + drift-bias <= deg/tick`. At the shipped sweep-speed of 500 deg/s that is 25 deg/tick, and at a three-block stand-off the hop is 16.3 degrees — so 8.7 degrees are free and 6.0 ships. Past the headroom each degree costs a twenty-fifth of a tick per block. Standing closer shrinks the headroom fast, because a nearer block subtends a wider angle: at two blocks only 2.4 degrees are free, and at one block the hop alone already exceeds the budget and the ceiling is 13.6 BPS before any drift. Zero turns the drift off entirely.")
            .defaultValue(DriftField.DEFAULT_BIAS_DEG)
            .min(0.0)
            .max(20.0)
            .sliderRange(0.0, 20.0)
            .build()
        );
```

Add the import if it is not already present (the file imports the `superminer` package members individually or by wildcard — match what is there):

```java
import ru.smole.addon.feature.superminer.DriftField;
```

- [ ] **Step 4: Own and advance the field in SuperMiner**

In `src/main/java/ru/smole/addon/feature/SuperMiner.java`, add the imports beside the other superminer imports:

```java
import ru.smole.addon.feature.superminer.DriftField;
import java.util.Random;
```

Declare the field ABOVE the `descent` declaration — both `TargetSelector` and `DescentGovernor` take it, and Java initialises instance fields in declaration order:

```java
    /**
     * One noise source, two consumers: the selector's tiebreak and the descent threshold.
     * Shared deliberately — two independent fields would let the heading and the layer
     * order drift out of sympathy with each other, which reads as two machines, not one.
     */
    final DriftField drift = new DriftField(new Random());
```

Advance it once per tick. In `onTick(TickEvent.Pre)`, immediately before the closing `stateMachine.tick();`:

```java
        drift.advance(0.05);
        stateMachine.tick();
```

Seed it fresh on activation. In `onActivate()`, beside `scanner.reset();`:

```java
        drift.reset();
```

- [ ] **Step 5: Thread it into the selector**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java`, add the field beside the other finals at `:28-35`:

```java
    private final DriftField drift;
```

Extend the constructor at `:57-68`:

```java
    public TargetSelector(MinerSettings cfg, BlockScanner scanner, DescentGovernor descent,
                          MinerExclusions exclusions, HeadDriver head, MinerDiagnostics diag,
                          AscentGovernor ascent, DriftField drift) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.descent = descent;
        this.exclusions = exclusions;
        this.head = head;
        this.diag = diag;
        this.ascent = ascent;
        this.drift = drift;
    }
```

The file already has `import ru.smole.addon.feature.superminer.*;` at `:8`, so `DriftField` resolves without a new import.

Update the construction site in `SuperMiner.java:123`:

```java
    final TargetSelector selector = new TargetSelector(cfg, scanner, descent, exclusions, head, diag, ascent, drift);
```

- [ ] **Step 6: Apply the bias**

In `TargetSelector`, at the `costBias` computation (currently `:369`), add the drift term after the below-feet term so the whole bias is assembled in one place:

```java
            float costBias = (float) AimCostPolicy.costDeg(
                breakTicks, Math.sqrt(distSq), cfg.range.get(), sweepDegPerTick());
            if (pos.getY() < playerPos.getY()) {
                costBias += (playerPos.getY() - pos.getY()) * BELOW_FEET_DEG;
            }
            // Long-horizon drift. A one-sided penalty in the same degrees selectBest already
            // scores in, bounded by drift-bias — so it can only reorder candidates that were
            // already within one budget of each other, and the ceiling arithmetic holds. The
            // direction is horizontal from the FEET, not the eye: this bends where the face
            // advances, which is a ground-plane question, and mixing the eye's height into it
            // would make the bias flap as the head pitches.
            costBias += (float) drift.biasDeg(
                pos.getX() + 0.5 - (playerPos.getX() + 0.5),
                pos.getZ() + 0.5 - (playerPos.getZ() + 0.5),
                cfg.driftBias.get());
```

- [ ] **Step 7: Run the tests**

Run: `./gradlew cleanTest test`
Expected: BUILD SUCCESSFUL, 1826 tests (1824 after Task 1, plus the two added in Step 1), 0 failures, 0 errors.

- [ ] **Step 8: Verify the off switch by reading, not guessing**

Confirm that `drift-bias` at `0.0` makes this change inert: `DriftField.biasDeg` returns `0.0` on `!(budgetDeg > 0)`, so `costBias` is bit-identical to today. State that in your report — an operator needs a way back and it must not depend on a second setting.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java \
        src/test/java/ru/smole/addon/feature/superminer/AimCostPolicyTest.java
git commit -m "feat(superminer): let a drifting preference break ties the cost function leaves level"
```

---

### Task 3: The drifting descent threshold

`DescentGovernor.leftoverMax()` returns the constant `DESCEND_LEFTOVER_MAX = 0`, which is why the miner descends only when nothing reachable remains above and every layer comes out planed flat. It becomes a drifting 0..3 from the same field's scalar channel.

The leftovers are collected later and that costs travel, but no machinery is added: `AscentGovernor` exists to go back up, and `upperReachable()` is already the count `leftoverMax()` is compared against at `:210` and `:286`.

**The constant has two OTHER readers, and both must move with it.** This is the part of the task that is easy to get wrong:

- `TargetSelector.computeUpperClear():134` applies the SAME cap to decide whether the layer above counts as clear. Leave it a constant while the governor drifts and the two disagree — the governor says "this many leftovers are fine, descend" while the selector still says "upper is not clear" — and the miner argues with itself at every layer boundary.
- `MinerDiagnostics:561` prints the cap as the denominator of `dsc u%d/%d`. A constant denominator against a drifting numerator is a census that lies.

Both are fixed by making the governor's own accessor public and having everyone read it, so there is exactly one place the threshold is decided.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/DescentGovernor.java:41-45`, `:60-67`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java:134`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java:216`, `:561`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java:83` (construction), `:452` (diagnostics capture)

**Interfaces:**
- Consumes: `DriftField.leftover(int)` from Task 1; `SuperMiner.drift` from Task 2.
- Produces:
  - `DescentGovernor.DESCEND_LEFTOVER_DRIFT_MAX` = `3` (int); `DESCEND_LEFTOVER_MAX` is retired
  - `DescentGovernor.leftoverMax()` becomes **public** — `public int leftoverMax()`
  - `MinerDiagnostics.descLeftoverCap` (int, default `0`)

- [ ] **Step 1: Take the drift field and make the threshold drift**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/DescentGovernor.java`, add the field beside the other finals near `:20-40`:

```java
    private final DriftField drift;
```

Add the import beside the other `feature.superminer` imports:

```java
import ru.smole.addon.feature.superminer.DriftField;
```

Extend the constructor at `:41-45`:

```java
    public DescentGovernor(MinerSettings cfg, BlockScanner scanner, BooleanSupplier mining,
                           DriftField drift) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.mining = mining;
        this.drift = drift;
    }
```

Replace the constant at `:60` and the accessor at `:65-67`:

```java
    /**
     * The most reachable blocks the miner may leave above it before going down.
     *
     * <p>This was the constant 0, and 0 is why every layer came out planed flat — the miner
     * descended only when nothing reachable remained. A drifting threshold is what makes the
     * excavation stop looking machined, and three is the ceiling because a leftover the miner
     * can still see from the layer below is one it collects on the way past; a larger one is
     * not variation, it is a second pass, and the walk back is the one cost in this design
     * the angular budget does not cover.
     */
    public static final int DESCEND_LEFTOVER_DRIFT_MAX = 3;

    /**
     * Public because it is read in three places and they must agree: this governor's own
     * descent decision, {@code TargetSelector.computeUpperClear}, and the diagnostics census.
     * While it was a constant, three copies of a literal were harmless; now that it moves,
     * a second copy is a bug — the selector would call a layer unclear on the same tick this
     * governor called it done.
     */
    public int leftoverMax() {
        return drift.leftover(DESCEND_LEFTOVER_DRIFT_MAX);
    }
```

Delete `public static final int DESCEND_LEFTOVER_MAX = 0;`.

- [ ] **Step 2: Point the selector at the governor**

`TargetSelector` already holds a `descent` field and already calls methods on it (`descent.floorAllowed`, `descent.descendNow`, `descent.stepDwelling`). At `:134`, replace the constant read:

```java
        int cap = descent.leftoverMax();
```

- [ ] **Step 3: Give the census the live value**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`, extend the declaration at `:216`:

```java
    public int descUpper = -1, descLevel = 0, descNowTicks = 0, descLeftoverCap = 0;
```

At `:561`, read the field instead of the constant:

```java
                ? String.format(" dsc u%d/%d now%d lvl%d",
                    descUpper, descLeftoverCap, descNowTicks, descLevel)
```

Add it to the reset beside `descUpper` at `:770`:

```java
        descUpper = -1;
        descLeftoverCap = 0;
```

- [ ] **Step 4: Capture it where the sibling value is captured**

In `SuperMiner.java` at `:452`, `diag.descUpper` is already set from the governor. Set the cap on the next line so both come from the same tick:

```java
            diag.descUpper = descent.upperReachableCount();
            diag.descLeftoverCap = descent.leftoverMax();
```

- [ ] **Step 5: Update the construction site**

In `SuperMiner.java` at `:83`, the `new DescentGovernor(cfg, scanner, ...)` call spans more than one line. Add `drift` as its trailing argument. `drift` was declared above `descent` in Task 2 Step 4, and Java initialises instance fields in declaration order, so it is non-null here.

- [ ] **Step 6: Prove the constant has no readers left**

Run: `grep -rn "DESCEND_LEFTOVER_MAX" src/`
Expected: **no output at all.** If anything remains, it is a fourth reader this plan did not find — fix it to call `descent.leftoverMax()` and say so in your report.

- [ ] **Step 7: Run the tests**

Run: `./gradlew cleanTest test`
Expected: BUILD SUCCESSFUL, 1826 tests, 0 failures, 0 errors — unchanged from Task 2, because this task adds no tests. `DriftFieldTest.leftover_stays_inside_its_bound` and `a_leftover_bound_of_zero_is_the_old_behaviour` already cover the readout; what this task changes is Minecraft-coupled wiring with no seam, the same situation `PositionBreaker` is in.

- [ ] **Step 8: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/DescentGovernor.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): stop planing every layer flat before descending"
```

---

## Self-Review

**Spec coverage.** *The drift field* → Task 1. *The budget, and what makes it a guarantee* → Task 2 Steps 1 and 3, with the inequality asserted in `AimCostPolicyTest` rather than trusted. *The drifting descent threshold* → Task 3. *Testing* → Task 1's twelve tests plus Task 2's two ceiling tests; the named regression suites (`RotationJitterTest`, `AimCostPolicyTest`, `LayerDwellPolicyTest`, `DescentDepthPolicyTest`) run in every `./gradlew test`. *Constraints* → the Global Constraints block, with the one-sided-bias rule made explicit because it is the non-obvious half of the arithmetic.

**Placeholder scan.** No TBD/TODO. Every code step carries the code; every test step carries the assertions.

**Type consistency.** `DriftField.biasDeg(double, double, double)` is declared in Task 1 and called with three doubles in Task 2 Step 6. `DriftField.leftover(int)` is declared in Task 1 and called in Task 3 Step 2. `DEFAULT_BIAS_DEG` is defined in Task 1, asserted in Task 1's last test, referenced as the setting default in Task 2 Step 3, and used in Task 2's ceiling test. `TargetSelector`'s constructor gains `DriftField drift` in Task 2 Step 5 and its only call site is updated in the same step. `DescentGovernor`'s gains it in Task 3 Step 2 with its call site in Step 3.

**One thing an executor should know.** Task 2 Step 1 writes a test that will pass immediately if Task 1 is already committed, because both live in the same package and the assertion is a guard on constants rather than a red-green cycle. That is called out in the step itself so a reviewer does not read the missing red as a skipped TDD cycle.

**A defect this review found in its own first draft, recorded because it is the interesting part.** Task 3 originally said `DESCEND_LEFTOVER_MAX` had no readers outside the line being deleted, and told the executor to expect a clean `grep`. It has two, and one is behavioural:

- `TargetSelector.computeUpperClear():134` applies the SAME cap to decide whether the layer above is clear. Had it stayed a constant while the governor drifted, the two would contradict each other at every layer boundary — the governor descending on leftovers the selector still called unclear.
- `MinerDiagnostics:561` prints the cap as the denominator of `dsc u%d/%d`, which would have become a constant denominator over a drifting numerator: a census that lies, in a project whose method depends on reading exactly that line.

Both are now in Task 3, and the fix is structural rather than three coordinated edits: `leftoverMax()` becomes public and every reader calls it, so the threshold is decided in one place. Step 6 asserts the `grep` comes back empty rather than "clean apart from the expected", which is what the first draft would have let slide.
