# SuperMiner instant-break priority — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make Sweep charge a pass for the time its endpoint spends being ground down, so a block the held tool one-shots outranks one it does not.

**Architecture:** One new pure policy converts "ticks of latched head time" into the degrees-of-equivalent-travel unit `SweepPassPolicy`'s cost denominator is already written in (`sweep-speed / 20` degrees per tick). Both Sweep selectors — the dense-face `pick` and the thin-face `reAim` — add that charge to the endpoint's cost. Neither turn-worth veto, neither the stroke cap, nor `harvest`/`crossed` learn about it: they keep measuring the raw turn and the unweighted count, for the reasons the spec's §5 gives.

**Tech Stack:** Java 25, JUnit 5, Gradle wrapper. All three production classes are Minecraft-free except `MinerStateMachine`, so everything with a test is a pure unit test.

**Spec:** `docs/superpowers/specs/2026-08-17-superminer-instant-break-priority-design.md`

## Global Constraints

- Package for the new class and its test: `ru.smole.addon.feature.superminer` (`src/main/java/...` and `src/test/java/...`, mirrored).
- The one-shot threshold is **read from** `AimCommitPolicy.ONE_SHOT_TICKS`, never re-stated as a literal `1`.
- `breakTicks == 0` means "the scanner had no estimate" and must be charged **nothing**, matching `AimCommitPolicy.crossable(0) == true`.
- Every new `SweepPassPolicy` overload's narrower sibling delegates with `latchDegPerTick = 0f`, which must be bit-for-bit today's behaviour. Existing tests and call sites do not change.
- Neither turn-worth veto and neither stroke cap may see the charge. They keep measuring the raw screen angle / raw turn.
- Nothing outside Sweep changes: `harvest`, `crossed`, `FrontDrillPolicy`, `TargetSelector`, the walk target and the non-Sweep `costBias` path are untouched.
- Default `sweep-speed` is `500.0` °/s, so the reference charge in every test is `25f` degrees per tick.
- Build/test command is the wrapper from the repo root: `./gradlew test`.

---

### Task 1: `LatchCostPolicy` — what a latched tick costs

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/LatchCostPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/LatchCostPolicyTest.java`

**Interfaces:**
- Consumes: `AimCommitPolicy.ONE_SHOT_TICKS` (`public static final int`, value 1) and `AimCommitPolicy.crossable(int)`.
- Produces:
  - `public static float LatchCostPolicy.degPerTick(double sweepSpeedDegPerSec)`
  - `public static float LatchCostPolicy.extraDeg(int breakTicks, float degPerTick)`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/LatchCostPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LatchCostPolicyTest {

    /** The default sweep-speed the miner ships with (MinerSettings). */
    private static final double DEFAULT_SWEEP_SPEED = 500.0;
    /** ...and the charge it implies. */
    private static final float LATCH = 25f;

    @Test
    void a_tick_is_worth_the_travel_the_head_would_have_made_in_it() {
        // The denominator of pick() is degrees of equivalent travel and the head travels
        // at sweep-speed, so the conversion is arithmetic, not a tuning choice.
        assertEquals(LATCH, LatchCostPolicy.degPerTick(DEFAULT_SWEEP_SPEED), 1e-5f);
        assertEquals(12.5f, LatchCostPolicy.degPerTick(250.0), 1e-5f,
            "and it tracks the setting: a slower head makes a grinding tick cheaper");
    }

    @Test
    void a_block_the_pass_takes_in_passing_is_free() {
        // One tick is what a crossing gives a block anyway, so a one-shot block adds
        // nothing to the cost of the pass that ends on it.
        assertEquals(0f, LatchCostPolicy.extraDeg(AimCommitPolicy.ONE_SHOT_TICKS, LATCH), 1e-5f);
    }

    @Test
    void an_unknown_break_time_is_charged_nothing() {
        // breakTicks is 0 when the scanner could make no estimate. AimCommitPolicy already
        // reads that as crossable — absence of an estimate is not evidence of slowness —
        // and the two must agree, or a block is counted in the corridor and charged for at
        // the endpoint.
        assertTrue(AimCommitPolicy.crossable(0));
        assertEquals(0f, LatchCostPolicy.extraDeg(0, LATCH), 1e-5f);
    }

    @Test
    void only_the_ticks_beyond_the_first_are_charged() {
        // Gravel under an iron shovel Eff III is 2 ticks: one the crossing would have
        // given it, one the head has to stand there for.
        assertEquals(25f, LatchCostPolicy.extraDeg(2, LATCH), 1e-5f);
        assertEquals(875f, LatchCostPolicy.extraDeg(36, LATCH), 1e-5f);
    }

    @Test
    void everything_charged_is_something_the_pass_cannot_cross() {
        // The property that keeps this class and AimCommitPolicy from drifting apart:
        // charged exactly when not crossable, free exactly when crossable.
        for (int ticks = 0; ticks <= 5; ticks++) {
            boolean free = LatchCostPolicy.extraDeg(ticks, LATCH) == 0f;
            assertEquals(AimCommitPolicy.crossable(ticks), free,
                "breakTicks " + ticks + ": charge and crossability disagree");
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*LatchCostPolicyTest"`
Expected: FAIL — compilation error, `cannot find symbol: class LatchCostPolicy`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/LatchCostPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * What it costs the sweep to stand on a block instead of crossing it.
 *
 * <p>The other half of {@link AimCommitPolicy}. That class decides WHETHER the head must
 * latch onto a target — a block the tool cannot take down in the one tick a crossing gives
 * it has to be held until it breaks — and its javadoc says so of the pass endpoint in
 * particular: "the endpoint is the one block the pass does not merely cross: the head lands
 * there and the aim commit holds it until it breaks, however long that takes."
 *
 * <p>Only the first half of that sentence ever reached the arithmetic.
 * {@code SweepPassPolicy.harvest} stopped COUNTING a slow block in the corridor, and the
 * endpoint was rightly exempted from the count — but it was also, silently, exempt from any
 * COST. So a 2-tick gravel endpoint and a 1-tick sand endpoint were worth the same 1 for the
 * same {@code turn + REAIM_COST_DEG}, while one of them parks the head for an extra tick and
 * the other does not, and the nearer one won. That is the reported «выберет гравий, который
 * не ломается моментально».
 *
 * <p>This class is the missing price. The denominator of {@code pick} is degrees of
 * <em>equivalent travel</em> and the head travels at {@code sweep-speed}, so a tick of
 * standing still converts into that unit directly, with no tuning constant to pick:
 *
 * <pre>  degPerTick = sweep-speed / 20   // 25 degrees at the default 500 deg/s  </pre>
 *
 * <p>Derived from the live setting rather than frozen, so the charge stays honest when the
 * speed is tuned: at 250 deg/s a grinding tick really is worth only 12.5 degrees of travel.
 *
 * <p>Uncapped on purpose. Stone under a shovel is ~150 ticks and earns +3725 degrees, which
 * is worth nothing against anything else in reach — correct, that is the complaint at its
 * extreme — while two slow blocks still order properly against each other, so "grind the
 * gravel, not the stone" falls out of the same expression with no special case.
 *
 * <p>Pure, so it is unit-testable without Minecraft classes.
 */
public final class LatchCostPolicy {

    private LatchCostPolicy() {}

    /** Minecraft's fixed tick rate. */
    private static final float TICKS_PER_SECOND = 20f;

    /** Degrees of equivalent head travel one tick of latched time is worth. */
    public static float degPerTick(double sweepSpeedDegPerSec) {
        return (float) (sweepSpeedDegPerSec / TICKS_PER_SECOND);
    }

    /**
     * What an endpoint with this break time adds to the cost of the pass that ends on it.
     *
     * <p>The threshold is read from {@link AimCommitPolicy#ONE_SHOT_TICKS} and never
     * re-stated: "how many ticks a pass gives a block" is one fact, and a second copy of it
     * that drifted would price passes the corridor is not counting. Zero ticks — the
     * scanner had no estimate — is therefore free, exactly as
     * {@link AimCommitPolicy#crossable} reads it.
     *
     * @param breakTicks   the tool's expected break time for the block, in ticks, as
     *                     {@link BreakTiming#classify} estimates it
     * @param degPerTick   from {@link #degPerTick}
     */
    public static float extraDeg(int breakTicks, float degPerTick) {
        if (breakTicks <= AimCommitPolicy.ONE_SHOT_TICKS) return 0f;
        return (breakTicks - AimCommitPolicy.ONE_SHOT_TICKS) * degPerTick;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*LatchCostPolicyTest"`
Expected: PASS, 5 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/LatchCostPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/LatchCostPolicyTest.java
git commit -m "feat(superminer): price a tick of grinding in degrees of travel"
```

---

### Task 2: `SweepPassPolicy` charges the endpoint

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/SweepPassPolicy.java` — the 7-arg `pick` (currently `:227-283`) and the 5-arg `reAim` (currently `:316-335`)
- Test: `src/test/java/ru/smole/addon/feature/superminer/SweepPassPolicyTest.java` (append)

**Interfaces:**
- Consumes: `LatchCostPolicy.extraDeg(int, float)` and `LatchCostPolicy.degPerTick(double)` from Task 1.
- Produces, for Task 3:
  - `public static Pass pick(List<SweepAimController.Candidate> pool, float headYaw, float headPitch, int direction, float maxStrokeDeg, Weigher weigher, float minValue, float latchDegPerTick)`
  - `public static Pass reAim(List<SweepAimController.Candidate> pool, float headYaw, float headPitch, int direction, float minValue, float latchDegPerTick)`
  - Both existing shorter overloads keep their signatures and delegate with `0f`.

- [ ] **Step 1: Write the failing test**

Append to `src/test/java/ru/smole/addon/feature/superminer/SweepPassPolicyTest.java`, immediately before the closing brace of the class:

```java
    // ---- what a slow ENDPOINT costs the pass that ends on it -------------------

    /** The charge at the default sweep-speed of 500 deg/s. */
    private static final float LATCH = 25f;

    /** A candidate with an explicit break time. Ids follow the at() convention. */
    private static Candidate ticks(float yaw, int breakTicks) {
        return new Candidate((long) yaw, yaw, 0f, 0f, breakTicks);
    }

    @Test
    void a_one_shot_block_outranks_a_nearer_one_the_tool_cannot_one_shot() {
        // The report. Iron shovel Eff III: sand is 1 tick, gravel is 2 — so the gravel
        // parks the head for an extra tick, which at 500 deg/s is 25 degrees of travel it
        // never got charged for. Gravel: 1/(2+15+25) = 0.0238. Sand: 1/(10+15) = 0.0400.
        List<Candidate> pool = List.of(ticks(2f, 2), ticks(10f, 1));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);

        assertEquals(10f, byId(pool, p.id()).yaw(), "the block that breaks in one tick");
    }

    @Test
    void and_that_is_the_behaviour_being_changed() {
        // The same pool with no charge picks the gravel — so the test above is asserting a
        // change rather than passing vacuously on geometry that already favoured the sand.
        List<Candidate> pool = List.of(ticks(2f, 2), ticks(10f, 1));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, 0f);

        assertEquals(2f, byId(pool, p.id()).yaw());
    }

    @Test
    void the_preference_is_a_trade_and_not_a_filter() {
        // Past ~25 degrees of extra turn, eating the gravel under the crosshair really is
        // the better deal. Gravel: 1/(2+15+25) = 0.0238. Sand at 40: 1/(40+15) = 0.0182.
        List<Candidate> pool = List.of(ticks(2f, 2), ticks(40f, 1));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);

        assertEquals(2f, byId(pool, p.id()).yaw(),
            "a lone fast block across the face is not worth the turn");
    }

    @Test
    void a_one_shot_mine_ranks_exactly_as_it_did() {
        // The regression guard for the ~20 BPS lawnmower: every charge is identically
        // zero, so the metric is the one the measurement was taken on.
        List<Candidate> pool = List.of(at(15f), at(25f), at(35f), at(45f));

        SweepPassPolicy.Pass charged = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);
        SweepPassPolicy.Pass plain = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertEquals(plain.id(), charged.id());
        assertEquals(45f, byId(pool, charged.id()).yaw(), "still the far endpoint");
    }

    @Test
    void a_uniformly_slow_mine_ranks_exactly_as_it_did() {
        // Every charge is identically EQUAL, so only the absolute values shrink and
        // nothing reads those. The face is still swept nearest-first.
        List<Candidate> pool = List.of(slow(15f), slow(25f), slow(35f), slow(45f));

        SweepPassPolicy.Pass charged = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);
        SweepPassPolicy.Pass plain = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertEquals(plain.id(), charged.id());
        assertEquals(15f, byId(pool, charged.id()).yaw());
    }

    @Test
    void reAim_turns_to_the_cheapest_block_not_the_nearest() {
        // The thin-face branch never looked at breakTicks at all. A 3-tick block at 10
        // degrees costs 10 + 50; a one-shot at 20 costs 20.
        List<Candidate> pool = List.of(ticks(10f, 3), ticks(20f, 1));

        SweepPassPolicy.Pass charged = SweepPassPolicy.reAim(pool, 0f, 0f, 1, 0f, LATCH);
        SweepPassPolicy.Pass plain = SweepPassPolicy.reAim(pool, 0f, 0f, 1, 0f, 0f);

        assertEquals(20f, byId(pool, charged.id()).yaw());
        assertEquals(10f, byId(pool, plain.id()).yaw(), "and that is what it used to do");
    }

    @Test
    void the_stroke_cap_still_measures_the_raw_turn() {
        // The cap is how far the head may PHYSICALLY swing in one pass; a virtual cost has
        // no business shortening it. A 2-tick block at 45 is inside the 50-degree cap and
        // must stay eligible even though its charged cost is 70. Were the cap applied to
        // the cost, the loop would come up empty and the reAim fallback would answer 60.
        List<Candidate> pool = List.of(ticks(45f, 2), ticks(60f, 1));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);

        assertEquals(45f, byId(pool, p.id()).yaw());
    }

    @Test
    void the_pick_veto_still_measures_the_raw_turn() {
        // "Is this swing worth making at all" is not the same question as "which of these
        // passes is better", and the escape from a refused face is dear — a MINING ban
        // plus a cluster exclusion. A face of slow mass right in front is not a face worth
        // leaving, so the floor must judge the 20-degree turn on its 20 degrees:
        // 1/(400/50+15) = 0.0435, over the floor. Charged, it would be refused.
        assertNotNull(SweepPassPolicy.pick(
            List.of(slow(20f)), 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR, LATCH));

        // ...and it has not become "accept everything slow": the same block at 40 degrees
        // is refused at the same boundary a one-shot block is. 1/(1600/50+15) = 0.0213.
        assertNull(SweepPassPolicy.pick(
            List.of(slow(40f)), 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR, LATCH));
        assertNull(SweepPassPolicy.pick(
            List.of(at(40f)), 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR, LATCH));
    }

    @Test
    void the_reAim_veto_still_measures_the_raw_angle() {
        // Same split, one branch over: charging the veto the cost rather than the angle
        // would pull the "follow a straggler out to about 23 degrees" boundary inward for
        // slow blocks only — a throughput charge quietly deciding an abandonment question.
        assertNotNull(SweepPassPolicy.reAim(List.of(slow(20f)), 0f, 0f, 1, FLOOR, LATCH));
        assertNull(SweepPassPolicy.reAim(List.of(slow(60f)), 0f, 0f, 1, FLOOR, LATCH));
    }

    @Test
    void the_uncharged_overloads_are_todays_behaviour() {
        // Every existing call site and every other test in this class goes through these,
        // so they must not move.
        List<Candidate> pool = List.of(ticks(2f, 2), ticks(10f, 1));

        assertEquals(SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP).id(),
            SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP,
                SweepPassPolicy.UNIFORM, 0f, 0f).id());
        assertEquals(SweepPassPolicy.reAim(pool, 0f, 0f, 1).id(),
            SweepPassPolicy.reAim(pool, 0f, 0f, 1, 0f, 0f).id());
    }
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*SweepPassPolicyTest"`
Expected: FAIL — compilation error, no `pick(...)` / `reAim(...)` overload taking the extra `float`.

- [ ] **Step 3: Write minimal implementation**

In `src/main/java/ru/smole/addon/feature/superminer/SweepPassPolicy.java`:

**3a.** Turn the current 7-arg `pick` into a delegating overload and add the 8-arg one. Keep the entire existing javadoc block on the 7-arg version, and add this delegation body:

```java
    public static Pass pick(List<SweepAimController.Candidate> pool,
                            float headYaw, float headPitch,
                            int direction, float maxStrokeDeg,
                            Weigher weigher, float minValue) {
        return pick(pool, headYaw, headPitch, direction, maxStrokeDeg, weigher, minValue, 0f);
    }
```

**3b.** Add the 8-arg `pick` carrying the old body, with this javadoc and these two changed lines:

```java
    /**
     * As above, but an endpoint the pass cannot take down in passing is charged for the
     * head time it will hold: {@code latchDegPerTick} degrees of equivalent travel per tick
     * beyond the first ({@link LatchCostPolicy}). {@code 0f} disables the charge and
     * reproduces the previous behaviour exactly.
     *
     * <p>The charge is in the RANKING denominator and nowhere else. It is not in the stroke
     * cap, which bounds how far the head may physically swing in one pass and has no
     * business being shortened by a virtual cost; and it is not in the worth veto, which
     * asks whether a swing is worth making at all — a question about mass being there, not
     * about how long it takes. Letting it into the veto would make a solid face of gravel
     * read as not worth turning for, and the escape from a refused face is a MINING ban
     * plus a cluster exclusion. Same split, same reasoning, as {@link #PREFERRED_WEIGHT}.
     */
    public static Pass pick(List<SweepAimController.Candidate> pool,
                            float headYaw, float headPitch,
                            int direction, float maxStrokeDeg,
                            Weigher weigher, float minValue, float latchDegPerTick) {
```

Inside its loop, the value line becomes — note `turn > maxStrokeDeg` above it is untouched:

```java
            float h = harvest(pool, headYaw, headPitch, c, weigher);
            // The endpoint is the one block the pass does not merely cross: the head lands
            // there and the aim commit holds it until it breaks. Charge that.
            float latch = LatchCostPolicy.extraDeg(c.breakTicks(), latchDegPerTick);
            float value = h / (turn + REAIM_COST_DEG + latch);
```

Everything else in the body — the direction bonus, the `VALUE_EPS` tie-break, the `reAim` fallback, the veto on `bestTurn` — stays exactly as it is.

**3c.** Same shape for `reAim`: keep the 5-arg version as a delegate and add the 6-arg one.

```java
    public static Pass reAim(List<SweepAimController.Candidate> pool,
                             float headYaw, float headPitch, int direction, float minValue) {
        return reAim(pool, headYaw, headPitch, direction, minValue, 0f);
    }

    /**
     * As above, with the endpoint's grinding time charged the same way {@link #pick}
     * charges it — this branch had no notion of break time at all and took the smallest
     * angle however long the block took.
     *
     * <p>The winner's RAW angle, not its charged cost, is what goes on to the veto. The
     * veto's boundary — follow a straggler out to about 23 degrees, leave it past that —
     * is an abandonment rule, and pulling it inward for slow blocks only would be a
     * throughput charge deciding a question that is not about throughput.
     */
    public static Pass reAim(List<SweepAimController.Candidate> pool,
                             float headYaw, float headPitch, int direction, float minValue,
                             float latchDegPerTick) {
        int dir = direction < 0 ? -1 : 1;
        SweepAimController.Candidate best = null;
        float bestCost = Float.MAX_VALUE;
        float bestAng = Float.MAX_VALUE;
        for (SweepAimController.Candidate c : pool) {
            float ang = AimConditioningPolicy.screenAngle(headYaw, headPitch, c.yaw(), c.pitch());
            float cost = ang + LatchCostPolicy.extraDeg(c.breakTicks(), latchDegPerTick);
            if (cost < bestCost) { bestCost = cost; bestAng = ang; best = c; }
        }
        if (best == null) return null;
        // The guard is worth its line HERE and not in pick(): crossed() walks the pool,
        // and a zero floor can never refuse, so this skips an O(n) scan per re-aim on
        // every caller that does not want the veto.
        if (minValue > 0f
                && turnWorth(crossed(pool, headYaw, headPitch, best), bestAng) < minValue) {
            return null;
        }
        float off = SweepAimController.wrapDegrees(best.yaw() - headYaw);
        return new Pass(best.id(), off == 0f ? dir : (off < 0f ? -1 : 1));
    }
```

**3d.** In the class javadoc, after the paragraph beginning "The intent behind aiming far is sound", add one sentence so the metric's cost side is documented where its value side is:

```
 * <p>The cost side gained a second term later, for the same kind of reason: an endpoint the
 * tool cannot take in passing holds the head until it breaks, and that time is as real as
 * the travel. See {@link LatchCostPolicy}.
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*SweepPassPolicyTest"`
Expected: PASS — the 10 new tests plus all 30-odd pre-existing ones, which must be green unchanged.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/SweepPassPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/SweepPassPolicyTest.java
git commit -m "feat(superminer): a slow endpoint pays for the head time it holds"
```

---

### Task 3: Turn the charge on in the miner

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java` — insert a helper, then three call sites (currently `:1433`, `:1455`, `:1611`)

**Interfaces:**
- Consumes: the 8-arg `pick` and 6-arg `reAim` from Task 2, and `LatchCostPolicy.degPerTick(double)` from Task 1.
- Produces: nothing for later tasks — this is the last one.

Note: the file already has `import ru.smole.addon.feature.superminer.*;`, so `LatchCostPolicy` needs no new import. `cfg.sweepSpeed` is the `Setting<Double>` declared in `MinerSettings` (default `500.0`).

- [ ] **Step 1: Add the helper**

Add this private method to `MinerStateMachine`, directly above `private void tickSweepMining(...)` (currently `:1099`):

```java
    /**
     * What a tick of grinding is worth in the units the pass metric costs travel in.
     *
     * <p>A method rather than a local because {@code onTurnRefused} needs the same number
     * and does not share a frame with the sweep tick — and the two MUST agree, or the
     * diagnostic names a block the sweep would never have taken. Read from the live
     * setting, so tuning {@code sweep-speed} retunes the charge with it.
     */
    private float latchDegPerTick() {
        return LatchCostPolicy.degPerTick(cfg.sweepSpeed.get());
    }
```

- [ ] **Step 2: Thread it into the dense-face pass**

At `:1433`, `SweepPassPolicy.pick` gains the argument:

```java
                SweepPassPolicy.Pass pass = SweepPassPolicy.pick(
                    sweepPool, head.serverYaw, head.serverPitch, sweepDir, SWEEP_MAX_STROKE_DEG,
                    id -> isBodyLevel(id, fFeetY) ? SweepPassPolicy.PREFERRED_WEIGHT : 1f,
                    worthFloor, latchDegPerTick());
```

- [ ] **Step 3: Thread it into the thin-face re-aim**

At `:1455`:

```java
                SweepPassPolicy.Pass reAim = SweepPassPolicy.reAim(
                    candidates, head.serverYaw, head.serverPitch, sweepDir, worthFloor,
                    latchDegPerTick());
```

- [ ] **Step 4: Thread it into the refusal diagnostic**

At `:1611`, inside `onTurnRefused`. The zero floor stays — it names the block `reAim` WOULD have taken — but the charge must be the live one or the token points at the wrong block:

```java
        SweepPassPolicy.Pass refused =
            SweepPassPolicy.reAim(candidates, head.serverYaw, head.serverPitch, sweepDir, 0f,
                                  latchDegPerTick());
```

- [ ] **Step 5: Verify the whole build**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. The full suite must be green — in particular `MixinTargetNamesTest`, `SweepPassPolicyTest`, `AimCommitPolicyTest` and `LatchCostPolicyTest`.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java
git commit -m "feat(superminer): sweep prefers the block the tool one-shots"
```

---

## Out of scope, stated so it is not "fixed" by accident

- `SweepPassPolicy.harvest` / `crossed` — the corridor already refuses to count what the tool cannot break in passing (`AimCommitPolicy.crossable`), and `crossed` deliberately counts everything for the veto.
- `FrontDrillPolicy` and its branch at `MinerStateMachine:1254-1289` — a correctness rule (do not reach past the block in front of the body), not a throughput one. It keeps taking the nearest low front block whatever its hardness.
- `TargetSelector` — the aim pool, `costBias` (read only by the non-Sweep modes), `findWalkTarget` and the cluster scoring.
- `MinerSettings` — no new setting. The charge is derived from `sweep-speed`, which already exists.
- The `grindFace` worth-floor exemption at `:1378` — unchanged and still needed; the charge applies inside an all-slow pool and correctly orders it.
