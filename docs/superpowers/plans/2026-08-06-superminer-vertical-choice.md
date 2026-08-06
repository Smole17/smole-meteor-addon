# SuperMiner Vertical Choice Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make climbing a layer a peer of digging down — one ordered decision driven by a
comparison of the mass above, at and below the body — and let a ready-made step be climbed
without breaking anything.

**Architecture:** A new pure `VerticalChoicePolicy` orders the vertical verdict `UP` before
`DOWN`, which deletes the `descendNow` veto that ascent has been sitting under. Its inputs are
three block counts taken over three equal-thickness bands on one horizontal disc, with no reach
gate and no saturation, so a uniform wall ties into `STAY` and only real asymmetry moves the body.
`AscentGovernor` keeps ownership of feasibility: it probes the four orthogonal neighbours and
takes the cheapest route up, so a zero-break step beats a three-break carve automatically.

**Tech Stack:** Java 17 source level, JUnit 5, Gradle wrapper. Fabric/Meteor addon; the pure
policy classes take no Minecraft types, the `runtime/` classes do and are deliberately untested.

## Global Constraints

- **Build and test on JDK 21.** The machine default is JDK 25 and it breaks Lombok. Every Gradle
  invocation must carry `-Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home`.
- **Pure policies get unit tests; `runtime/` classes do not.** Classes under
  `ru.smole.addon.feature.superminer` that take no Minecraft types are unit-tested. Classes under
  `ru.smole.addon.feature.superminer.runtime` touch `MinecraftClient` and cannot be. If a decision
  needs a test, it belongs in a pure class.
- **No new settings.** `climb-steps` is the on/off for this feature and there is no second knob.
  The module collapsed 39 settings to constants on 2026-08-03.
- **The working tree is shared with other sessions and is dirty.** This is human-ruled acceptable.
  **Do not attempt precise or partial staging.** `git add <file>` on an already-dirty file stages
  the whole file; that is expected and must not be "fixed". Stage the files each task names and
  commit; do not use `git add -p`, do not stash, do not revert anything you did not write.
- **Band constants are shared and must not be re-stated as literals.** `BlockScanner.BAND_ABOVE`
  is `CreepProbePolicy.PROBE_ABOVE` (3); `BlockScanner.BAND_BELOW` is
  `DescentGovernor.DESCEND_FLOOR_SOLID_MIN` (3). The prospect bands live inside them.

## File Structure

| File | Responsibility |
|---|---|
| `src/main/java/ru/smole/addon/feature/superminer/VerticalChoicePolicy.java` | **New.** The ordered vertical verdict and the word for a refusal. Pure. |
| `src/test/java/ru/smole/addon/feature/superminer/VerticalChoicePolicyTest.java` | **New.** The whole rule table, including the two claims the design turns on. |
| `src/main/java/ru/smole/addon/feature/superminer/AscentStepPolicy.java` | Vocabulary: drop `ascendNow` and `OFF_WORK`, add `OFF_MASS` and `OFF_TOP`. |
| `src/test/java/ru/smole/addon/feature/superminer/AscentStepPolicyTest.java` | Follow the vocabulary; the word-count test becomes twelve. |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java` | Measure the three prospects; ask the policy; probe four neighbours and take the cheapest route. |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/DescentGovernor.java` | One new floor term: the floor is shut while a carve is committed. |
| `src/main/java/ru/smole/addon/feature/SuperMiner.java` | Bind the two governors together once. |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java` | Print the three prospect counts in the `asc` token. |

---

### Task 1: The decision node

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/VerticalChoicePolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/VerticalChoicePolicyTest.java`

**Interfaces:**
- Consumes: nothing. This is a leaf.
- Produces:
  - `VerticalChoicePolicy.Choice` — `enum { STAY, UP, DOWN }`
  - `static Choice choose(boolean dwelling, boolean capped, boolean descendNow, int depth, int massUp, int massHere, int massDown)`
  - `static String refusalWord(boolean dwelling, int depth)` — returns one of
    `AscentStepPolicy.OFF_DWELL`, `AscentStepPolicy.OFF_TOP`, `AscentStepPolicy.OFF_MASS`

**Note on ordering with Task 2:** `refusalWord` returns `AscentStepPolicy.OFF_TOP` and
`AscentStepPolicy.OFF_MASS`, which do not exist yet. Add those two constants to
`AscentStepPolicy` as part of **this** task (Step 3 below shows them); Task 2 removes the old
`OFF_WORK` and `ascendNow`. Adding two constants breaks nothing.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/VerticalChoicePolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ru.smole.addon.feature.superminer.VerticalChoicePolicy.Choice;

/**
 * The vertical verdict. Every rule of the table, plus the two claims the whole design rests on
 * and that no in-game session can prove: that UP outranks DOWN, and that a uniform wall ties.
 */
class VerticalChoicePolicyTest {

    // ------------------------------------------------------------------ rule 1: the pace

    @Test
    void the_dwell_outranks_every_other_reason_to_move() {
        // The shared pace, and the anti-elevator hysteresis: LayerDwellPolicy.track restarts the
        // layer clock on ANY change of feet Y, upward included, so a completed climb shuts the
        // next one for the same window. Nothing may reach around it.
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            true, true, true, 5, 99, 0, 0));
    }

    // ------------------------------------------------------------------ rule 2: the cap

    @Test
    void the_depth_cap_becomes_a_trampoline() {
        // The cap already refuses the floor and had nothing to escalate to, so the miner ground
        // the band until the starvation valve let it sink anyway. Now the cap says "up".
        assertEquals(Choice.UP, VerticalChoicePolicy.choose(
            false, true, false, 5, 0, 99, 99));
    }

    // ------------------------------------------------------------------ rule 3: the mine top

    @Test
    void at_the_top_of_the_mine_it_never_climbs() {
        // depth <= 0 means the feet are at or above the tracked mine top. There is nothing
        // overhead to climb into, however the mass reads.
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, 0, 99, 0, 0));
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, -3, 99, 0, 0));
    }

    @Test
    void at_the_top_of_the_mine_the_descent_decision_still_stands() {
        assertEquals(Choice.DOWN, VerticalChoicePolicy.choose(
            false, false, true, 0, 99, 0, 0));
    }

    // ------------------------------------------------------------------ rule 4: the mass

    @Test
    void mass_overhead_wins_the_layer() {
        assertEquals(Choice.UP, VerticalChoicePolicy.choose(
            false, false, false, 3, 9, 2, 4));
    }

    @Test
    void up_outranks_down() {
        // The deleted veto, asserted. AscentGovernor used to return null outright whenever
        // descent.descendNow() held, so the two could never be compared: descent simply won.
        // Ordering UP above DOWN is the whole of "на уровне со спуском".
        assertEquals(Choice.UP, VerticalChoicePolicy.choose(
            false, false, true, 3, 9, 0, 0));
    }

    @Test
    void a_uniform_wall_ties_into_staying() {
        // The self-normalisation claim. Three bands of equal thickness over one disc means a
        // uniform mass lands in all three equally, whatever its magnitude — so the comparison
        // cannot saturate the way every threshold in this module's history has.
        for (int mass : new int[] {0, 1, 3, 40, 400}) {
            assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
                false, false, false, 3, mass, mass, mass),
                "a uniform wall of " + mass + " must not move the body");
        }
    }

    @Test
    void losing_to_either_neighbour_is_losing() {
        // Strictly greater than BOTH. Beating the floor while tying the face means the face is
        // still worth mining; beating the face while tying the floor means going up buys nothing
        // the floor would not.
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, 3, 5, 5, 0));
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, 3, 5, 0, 5));
    }

    // ------------------------------------------------------------- rules 5 and 6: fall-through

    @Test
    void with_no_vertical_preference_the_descent_decision_stands() {
        assertEquals(Choice.DOWN, VerticalChoicePolicy.choose(
            false, false, true, 3, 0, 9, 9));
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, 3, 0, 9, 9));
    }

    // ------------------------------------------------------------------------ the words

    @Test
    void every_refusal_names_the_guard_that_actually_refused() {
        assertEquals(AscentStepPolicy.OFF_DWELL, VerticalChoicePolicy.refusalWord(true, 5));
        assertEquals(AscentStepPolicy.OFF_TOP, VerticalChoicePolicy.refusalWord(false, 0));
        assertEquals(AscentStepPolicy.OFF_TOP, VerticalChoicePolicy.refusalWord(false, -2));
        assertEquals(AscentStepPolicy.OFF_MASS, VerticalChoicePolicy.refusalWord(false, 5));
    }

    @Test
    void the_refusal_word_shares_the_choice_order() {
        // The one hazard of naming the cause in a second method: the two could drift, and a word
        // that names a guard which did not actually fire is worse than no word. Sweep the whole
        // small input space and assert that whenever the verdict is not UP, refusalWord names a
        // guard that is genuinely true.
        for (boolean dwelling : new boolean[] {false, true}) {
            for (boolean capped : new boolean[] {false, true}) {
                for (boolean descendNow : new boolean[] {false, true}) {
                    for (int depth : new int[] {-1, 0, 1, 5}) {
                        for (int up : new int[] {0, 5}) {
                            for (int here : new int[] {0, 5}) {
                                for (int down : new int[] {0, 5}) {
                                    Choice c = VerticalChoicePolicy.choose(
                                        dwelling, capped, descendNow, depth, up, here, down);
                                    if (c == Choice.UP) continue;
                                    String w = VerticalChoicePolicy.refusalWord(dwelling, depth);
                                    if (w.equals(AscentStepPolicy.OFF_DWELL)) {
                                        assertEquals(true, dwelling, "off:dwell without a dwell");
                                    } else if (w.equals(AscentStepPolicy.OFF_TOP)) {
                                        assertEquals(true, depth <= 0, "off:top above the top");
                                    } else {
                                        assertEquals(AscentStepPolicy.OFF_MASS, w);
                                        assertEquals(true, up <= Math.max(here, down),
                                            "off:mass while the mass said up");
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home --tests "*VerticalChoicePolicyTest*"
```

Expected: compilation failure — `cannot find symbol: class VerticalChoicePolicy`.

- [ ] **Step 3: Add the two new words to `AscentStepPolicy`**

In `src/main/java/ru/smole/addon/feature/superminer/AscentStepPolicy.java`, in the state-word
constant block, insert after `OFF_CREEP`:

```java
    /** The vertical comparison lost: the mass overhead beat neither the body's own level nor the
     *  mass underfoot. The term that dominates a healthy session, exactly as {@code off:work}
     *  did before it — a wall in front of the miner feeds the here band and the up band alike. */
    public static final String OFF_MASS = "off:mass";
    /** The feet are at or above the tracked top of the mine, so there is nothing overhead to
     *  climb into whatever the mass says. See {@code DescentGovernor#cycleTopY}. */
    public static final String OFF_TOP = "off:top";
```

- [ ] **Step 4: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/VerticalChoicePolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Up, down, or neither — the single ordered vertical verdict.
 *
 * <p><b>Why this exists.</b> Ascent and descent used to be two independent triggers with a veto
 * between them: {@code AscentGovernor} returned null outright whenever {@code descendNow} held, so
 * the two were never actually compared and descent simply won. Worse, each trigger asked its own
 * differently-shaped question — descent counted everything at or above the feet, ascent counted a
 * cylinder at body level — so there was no sense in which they could agree or disagree. Here they
 * are one answer, and <b>the order of the rules is the arbitration</b>.
 *
 * <p><b>Comparisons, not thresholds.</b> Three features in this module have now been killed by a
 * saturating count used as a trigger: {@code descend-nearby-radius} (2026-07-09, reverted), the
 * first ascent trigger (at-or-below the feet — the floor is always there) and the shipped one (a
 * 120-cell cylinder at body level — the walls are always there). A saturating count is safe as a
 * VETO, where saturation means "do nothing", and fatal as a TRIGGER, where it means "never". The
 * escape is arithmetic: two counts taken the same way over the same geometry saturate together,
 * and the ubiquitous mass cancels out of their difference. So nothing here compares a count
 * against a constant.
 *
 * <p><b>Feasibility is deliberately not an input.</b> This decides the direction; whether there is
 * anywhere to climb from where the body stands is a world probe and belongs to
 * {@code AscentGovernor}. Keeping them apart is what preserves the {@code arm} word — "the trigger
 * fired and there was nowhere to go" — which is the one readout that tells a dead trigger from a
 * starved one, and which a carvability input would make unreachable by construction.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class VerticalChoicePolicy {

    private VerticalChoicePolicy() {}

    /** Which way the body should move next, if either. */
    public enum Choice {
        /**
         * No vertical preference. <b>Not</b> a refusal to descend: the floor permission falls
         * through to {@code DescentDepthPolicy#floorAllowed}'s existing behaviour, which is how
         * the miner descends most of the time (see {@code DigDownPolicy}).
         */
        STAY,
        /** Climb a layer, if {@code AscentGovernor} can find a route. */
        UP,
        /** Prefer the floor — {@code DescentGovernor#descendNow}, unchanged. */
        DOWN
    }

    /**
     * The verdict for this tick.
     *
     * @param dwelling   {@code DescentGovernor#dwelling} — the layer pace is holding
     * @param capped     {@code DescentGovernor#capped} — the depth cap is refusing the floor
     * @param descendNow {@code DescentGovernor#descendNow} — the descent decision
     * @param depth      {@code cycleTopY - feetY}: layers below the tracked top of the mine
     * @param massUp     mineable in-list blocks two and three layers above the feet
     * @param massHere   the same at the feet and one above them
     * @param massDown   the same one and two layers below the feet
     */
    public static Choice choose(boolean dwelling, boolean capped, boolean descendNow,
                                int depth, int massUp, int massHere, int massDown) {
        // 1. The pace outranks everything, in both directions. It is also the anti-elevator
        //    hysteresis, for free: LayerDwellPolicy#track restarts the layer clock on ANY change
        //    of feet Y, so a completed climb shuts the floor and the next climb alike.
        if (dwelling) return Choice.STAY;
        // 2. The cap has spent its whole life refusing the floor with nothing to escalate to,
        //    which is how the miner ended up grinding a spent band until the starvation valve let
        //    it sink anyway. Give it somewhere to go.
        if (capped) return Choice.UP;
        // 3. At or above the tracked mine top there is nothing overhead to climb into. Guarding
        //    here rather than inside rule 4 is deliberate: it must skip the mass comparison
        //    entirely, not merely lose it.
        if (depth <= 0) return descendNow ? Choice.DOWN : Choice.STAY;
        // 4. Strictly greater than BOTH neighbours. Beating the floor while tying the face means
        //    the face is still worth mining where the body already stands.
        if (massUp > massHere && massUp > massDown) return Choice.UP;
        // 5-6. Nothing wanted up: today's descent decision stands, and otherwise no preference.
        return descendNow ? Choice.DOWN : Choice.STAY;
    }

    /**
     * The {@code asc} word for a verdict that was not {@link Choice#UP}.
     *
     * <p>Named in its own method rather than returned from {@link #choose} so the verdict type
     * stays the three things a caller can act on. <b>The guard order here must match
     * {@link #choose}'s</b> — a word naming a guard that did not actually fire is worse than no
     * word at all, and {@code VerticalChoicePolicy#the_refusal_word_shares_the_choice_order}
     * sweeps the input space to hold the two together.
     */
    public static String refusalWord(boolean dwelling, int depth) {
        if (dwelling) return AscentStepPolicy.OFF_DWELL;
        if (depth <= 0) return AscentStepPolicy.OFF_TOP;
        return AscentStepPolicy.OFF_MASS;
    }
}
```

- [ ] **Step 5: Run the test to verify it passes**

```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home --tests "*VerticalChoicePolicyTest*"
```

Expected: PASS, 10 tests, no warnings.

- [ ] **Step 6: Run the full suite**

```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```

Expected: PASS. The baseline before this plan is 992 tests.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/VerticalChoicePolicy.java \
        src/main/java/ru/smole/addon/feature/superminer/AscentStepPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/VerticalChoicePolicyTest.java
git commit -m "feat(superminer): one ordered vertical verdict, up before down"
```

---

### Task 2: The governor asks the policy

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/AscentStepPolicy.java` (remove
  `ascendNow` and `OFF_WORK`)
- Modify: `src/test/java/ru/smole/addon/feature/superminer/AscentStepPolicyTest.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java`

**Interfaces:**
- Consumes: `VerticalChoicePolicy.choose`, `VerticalChoicePolicy.refusalWord`,
  `AscentStepPolicy.OFF_MASS`, `AscentStepPolicy.OFF_TOP` (Task 1);
  `DescentGovernor#dwelling()`, `#capped()`, `#descendNow()`, `#cycleTopY()` (all already public);
  `BlockScanner#blocks`, `#isEmpty()`.
- Produces: `AscentGovernor` package-visible fields `massUpTick`, `massHereTick`, `massDownTick`
  and the package-visible accessors `massUp()`, `massHere()`, `massDown()` that Task 5 reads.

**Context for the implementer.** `AscentGovernor.compute()` currently does two things this task
removes. It vetoes outright on `descent.dwelling() || descent.descendNow()` (line ~265), which is
the veto the whole design deletes; and it gates the trigger on `workHereReachable()`, a count over
a 120-cell cylinder that saturates on the fourth block in any mine and is why the feature never
fired once in-game. Read the class javadoc before editing — it explains the frozen-column and
deadline machinery this task must not disturb.

**One consequence to be aware of, and it is intended.** Deleting the dwell veto means a committed
carve now SURVIVES the layer dwell. It previously did not: `LayerDwellPolicy.BURST_GAP_TICKS` (12)
equals `ClimbPolicy.HOP_TICKS` (12) and `track` restarts on any feet-Y change, so the dwell nulled
the carve about tick 3 of a 12-tick jump arc — a trap that bit three separate consumers on
2026-08-05. Anti-elevator behaviour is unaffected, because a *new* commitment still cannot be
taken while dwelling (`choose` rule 1 returns `STAY`). Do not add the veto back to the held-carve
path.

- [ ] **Step 1: Delete the dead trigger from `AscentStepPolicy`**

In `src/main/java/ru/smole/addon/feature/superminer/AscentStepPolicy.java`:

Delete the entire `ascendNow` method and its javadoc (the block starting
`* Whether to prefer climbing right now — the counterpart of` and ending with the method's
closing brace).

Delete the `OFF_WORK` constant and its javadoc:

```java
    /** The body slot still has work in it: mine the face you are standing at. */
    public static final String OFF_WORK = "off:work";
```

In the class javadoc, replace the paragraph that begins `<p><b>What is deliberately not here.</b>`
with:

```java
 * <p><b>What is deliberately not here.</b> Whether to jump, and which way to move. The first
 * already has an owner in {@link ClimbPolicy#climbHop}, and the two dead predecessors of this
 * feature both died of a second climber that reinvented its rules. The second moved to
 * {@link VerticalChoicePolicy} on 2026-08-06: the trigger that lived here compared a count of the
 * blocks around the body against a constant, and in a mine that count saturates on its fourth
 * block, so it could never fire. The carve does not authorise a hop and no longer decides to
 * climb; it changes the world until the existing models say yes.
```

In `stateWord`'s javadoc, replace `{@link #OFF_WORK}` with `{@link #OFF_MASS}, {@link #OFF_TOP}`
and change "The eleven words" to "The twelve words".

- [ ] **Step 2: Update `AscentStepPolicyTest` and run it to see it fail**

In `src/test/java/ru/smole/addon/feature/superminer/AscentStepPolicyTest.java`:

Delete the three tests under the `// ---- trigger` heading and the heading itself:
`a_worked_out_body_slot_with_a_carvable_step_arms_the_ascent`,
`a_full_body_slot_outranks_climbing`, `an_uncarvable_column_refuses_at_any_count`.

In `a_commitment_outranks_every_silent_cause`, replace `AscentStepPolicy.OFF_WORK` with
`AscentStepPolicy.OFF_MASS`.

In `an_armed_trigger_with_no_carvable_column_reports_arm`, replace `AscentStepPolicy.OFF_WORK`
with `AscentStepPolicy.OFF_MASS`.

In `every_silent_cause_reaches_the_readout_under_its_own_name` and in
`the_eleven_words_are_eleven_distinct_words`, replace `AscentStepPolicy.OFF_WORK,` with
`AscentStepPolicy.OFF_MASS, AscentStepPolicy.OFF_TOP,` in both string arrays.

Rename `the_eleven_words_are_eleven_distinct_words` to
`the_twelve_words_are_twelve_distinct_words` and change its final assertion to:

```java
        assertEquals(12, words.size(), "every asc word must be producible and distinct");
```

Run:

```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home --tests "*AscentStepPolicyTest*"
```

Expected: compilation failure — `AscentGovernor` still calls the removed `ascendNow`. That is the
RED signal for this task: the governor is the thing that has to change.

- [ ] **Step 3: Rewire `AscentGovernor` — the fields**

In `src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java`:

Add to the imports:

```java
import ru.smole.addon.feature.superminer.VerticalChoicePolicy;
```

Delete the `ASCEND_WORK_HERE_MAX` constant and its whole javadoc block.

Replace the two memo fields:

```java
    private int workHereReachableTick = 0;
    private boolean workHereReachableValid = false;
```

with:

```java
    /**
     * The three prospect counts and their memo. See {@link #measureMass}.
     *
     * <p>Package-visible so {@link MinerDiagnostics} can print them without a getter apiece: the
     * numbers exist to be read in a session log, and a token that shows only the verdict is
     * exactly what made three dead triggers in a row indistinguishable from healthy ones.
     */
    int massUpTick = 0, massHereTick = 0, massDownTick = 0;
    private boolean massValid = false;
```

Add the band constant next to `CARVE_COOLDOWN_TICKS`:

```java
    /**
     * Layers in each prospect band: {@code +2..+3} above, {@code 0..+1} here, {@code -1..-2}
     * below.
     *
     * <p><b>Equal thickness in every direction is the entire self-normalisation argument.</b> A
     * uniform wall lands in all three bands equally and the comparison ties, so the body stays and
     * mines — which is why this decision needs no threshold and therefore cannot saturate. Bands
     * of unequal thickness would put a constant bias in the comparison and reintroduce exactly
     * the failure mode ({@code descend-nearby-radius}, and both dead ascent triggers) that
     * comparing instead of thresholding exists to escape.
     *
     * <p>Two fits inside the free-Sweep scan band in both directions
     * ({@code BlockScanner.BAND_ABOVE} and {@code BAND_BELOW} are both 3), so nothing about the
     * scan has to change.
     */
    private static final int BAND_LAYERS = 2;
```

In `reset()` and in `tick()`, replace `workHereReachableValid` with `massValid` (one occurrence
each; `reset()` reads `carveValid = workHereReachableValid = false;` and `tick()` reads
`carveValid = workHereReachableValid = false;`).

- [ ] **Step 4: Rewire `AscentGovernor` — the decision**

Delete this whole block from `compute()`, javadoc comment and all:

```java
        if (descent.dwelling() || descent.descendNow()) {
            reasonTick = AscentStepPolicy.OFF_DWELL;
            clearCarve();
            return null;
        }
```

Replace the tail of `compute()` — everything from `BlockPos ahead = feet.offset(...)` to the end
of the method — with:

```java
        BlockPos ahead = feet.offset(Direction.fromHorizontalDegrees(mc.player.getYaw()));
        if (cooldownTicks > 0 && ahead.equals(cooldownColumn)) {
            // Distinct from `arm`: a column written off a moment ago and a column that was
            // never carvable to begin with are two different diagnoses.
            reasonTick = AscentStepPolicy.COOL;
            return null;
        }

        // The direction, from the one place that decides directions. Feasibility is NOT asked
        // here and must not be folded in: `arm` — the trigger fired and there was nowhere to go —
        // is the readout that separates a dead trigger from a starved one, and it only exists
        // because the two questions are answered in different places.
        measureMass();
        int depth = descent.cycleTopY() == Integer.MIN_VALUE
            ? 0
            : descent.cycleTopY() - feet.getY();
        boolean dwelling = descent.dwelling();
        armedTick = VerticalChoicePolicy.choose(dwelling, descent.capped(), descent.descendNow(),
            depth, massUpTick, massHereTick, massDownTick) == VerticalChoicePolicy.Choice.UP;
        if (!armedTick) {
            reasonTick = VerticalChoicePolicy.refusalWord(dwelling, depth);
            return null;
        }

        Carve fresh = probeAt(feet, ahead);
        if (fresh == null) return null;   // armedTick stands: word() renders `arm`
        step = ahead;
        commitTicks = CARVE_COMMIT_TICKS;
        return fresh;
```

- [ ] **Step 5: Rewire `AscentGovernor` — the measurement**

Delete `workHereReachable()` and `computeWorkHereReachable()` entirely, javadoc and all, and put
this in their place:

```java
    /**
     * The three prospect counts: mineable in-list blocks two bands above the feet, at them, and
     * below them, over one horizontal disc. Memoized for the tick.
     *
     * <p><b>These are prospects, not a work queue, and the difference is the whole point.</b> The
     * count this replaced asked "what can I reach and see from here" and then compared it against
     * a constant — which in a mine is answered by the tunnel walls on the fourth block of the
     * loop, every tick, so {@code ascendNow} could never return true. These ask "what would I gain
     * by moving a layer", which is by definition about mass the body cannot reach yet.
     *
     * <p>Three properties are load-bearing:
     *
     * <ul>
     *   <li><b>The radius is HORIZONTAL.</b> Measuring squared eye distance instead — as every
     *       other count in this module does — would sample each band over a different disc, since
     *       the eye sits 1.62 above the feet. The {@code +2} band would get a wider disc than the
     *       {@code -2} band and the equal-volume argument would simply be false.
     *   <li><b>No reach or accessibility gate.</b> Buried floor rock is never eye-visible, so a
     *       reach-gated {@code massDown} would read ~0 everywhere and UP would win everywhere —
     *       the exact inverse of the bug being fixed. {@link BlockScanner#collect} applies no
     *       visibility filter, so {@link BlockScanner#blocks} already holds what is wanted.
     *   <li><b>No saturation.</b> Saturation destroys a comparison's inputs exactly as a threshold
     *       destroys a count. All three are counted to completion.
     * </ul>
     *
     * <p>No per-block filtering beyond the bands and the disc: {@link BlockScanner#collect}
     * already rejects air, unbreakable blocks and everything off the mine list, so every member of
     * {@code scanner.blocks} is mineable mass by construction.
     */
    private void measureMass() {
        if (massValid) return;
        massValid = true;
        massUpTick = massHereTick = massDownTick = 0;
        if (mc.player == null || scanner.isEmpty()) return;

        BlockPos feet = mc.player.getBlockPos();
        double range = cfg.range.get();
        double radiusSq = range * range;

        for (BlockPos pos : scanner.blocks) {
            int dx = pos.getX() - feet.getX();
            int dz = pos.getZ() - feet.getZ();
            if (dx * dx + dz * dz > radiusSq) continue;   // horizontal, never eye distance
            int dy = pos.getY() - feet.getY();
            if (dy >= 2 && dy < 2 + BAND_LAYERS) massUpTick++;
            else if (dy >= 0 && dy < BAND_LAYERS) massHereTick++;
            else if (dy <= -1 && dy > -1 - BAND_LAYERS) massDownTick++;
        }
    }
```

- [ ] **Step 6: Run the tests**

```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```

Expected: PASS, output pristine. `AscentStepPolicyTest` now has 16 tests (19 minus the three
deleted).

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/AscentStepPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/AscentStepPolicyTest.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java
git commit -m "fix(superminer): the ascent trigger was a saturating count and never fired"
```

---

### Task 3: Four routes up, cheapest wins

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java`

**Interfaces:**
- Consumes: `AscentGovernor#probeAt(BlockPos, BlockPos)` and `AscentGovernor.Carve#remaining()`,
  both already present.
- Produces: nothing new. This changes which column `compute()` commits to.

**Context for the implementer.** The operator's instruction:

> необязательно вскапывать блок чтобы подняться. пусть ещё параллельно ищет способы без этого

A climb does not have to cost three breaks. `AscentStepPolicy.remaining` already returns 0 when the
three cells above an existing step are all clear, and the governor already renders that as the
`hop` word and jumps without breaking anything — the free route exists and works. It is simply
never *found*, because `compute()` only ever probes one cell: `feet.offset(fromHorizontalDegrees(yaw))`.

So probe the four orthogonal neighbours and take the strictly cheapest. Facing first, then the two
sides, then behind, so ties keep the body pointed where it already looks — and a zero-break step
beats a three-break carve automatically, with no special case for it.

`AscentStepPolicy.stillAhead` already accepts any orthogonally adjacent cell at feet level
(`dy == 0 && |dx| + |dz| == 1`), so the commitment geometry needs no change.

- [ ] **Step 1: Replace the single probe with the route search**

In `compute()`, replace everything from `BlockPos ahead = feet.offset(...)` down to the
`reasonTick = AscentStepPolicy.COOL; return null; }` block, and the later `Carve fresh = probeAt(feet, ahead);`
line, so that the tail of the method reads exactly:

```java
        // The direction, from the one place that decides directions. Feasibility is NOT asked
        // here and must not be folded in: `arm` — the trigger fired and there was nowhere to go —
        // is the readout that separates a dead trigger from a starved one, and it only exists
        // because the two questions are answered in different places.
        measureMass();
        int depth = descent.cycleTopY() == Integer.MIN_VALUE
            ? 0
            : descent.cycleTopY() - feet.getY();
        boolean dwelling = descent.dwelling();
        armedTick = VerticalChoicePolicy.choose(dwelling, descent.capped(), descent.descendNow(),
            depth, massUpTick, massHereTick, massDownTick) == VerticalChoicePolicy.Choice.UP;
        if (!armedTick) {
            reasonTick = VerticalChoicePolicy.refusalWord(dwelling, depth);
            return null;
        }

        Carve best = null;
        BlockPos bestStep = null;
        boolean anyCooled = false;
        for (Direction d : routeOrder()) {
            BlockPos cand = feet.offset(d);
            if (cooldownTicks > 0 && cand.equals(cooldownColumn)) {
                anyCooled = true;
                continue;
            }
            Carve c = probeAt(feet, cand);
            if (c == null) continue;
            // Strictly cheaper, so a tie keeps the earlier candidate — which is the one nearer
            // the direction the body already faces.
            if (best == null || c.remaining() < best.remaining()) {
                best = c;
                bestStep = cand;
            }
            // Nothing can beat free: a step that is already standing with three clear cells over
            // it costs no breaks at all, which is the whole point of searching more than one cell.
            if (best.remaining() == 0) break;
        }

        if (best == null) {
            if (anyCooled) {
                // Every route that might have worked is inside its post-abandon cooldown. Report
                // `cool` rather than `arm`: a cooldown only exists after an abandon, so the word
                // already implies the trigger fired, and `arm` would claim the columns were tried
                // and found unusable when they were not tried at all.
                armedTick = false;
                reasonTick = AscentStepPolicy.COOL;
            }
            return null;   // otherwise armedTick stands and word() renders `arm`
        }

        step = bestStep;
        commitTicks = CARVE_COMMIT_TICKS;
        return best;
```

- [ ] **Step 2: Add the candidate ordering helper**

Add this private method directly below `compute()`:

```java
    /**
     * The four orthogonal neighbours to try, nearest the body's own facing first.
     *
     * <p>Order is the tie-break, and the tie-break is the only humanising control this search has:
     * with strictly-cheaper wins, equal-cost routes resolve to whichever the body already faces,
     * so a climb never turns the head for nothing. Behind is last and can therefore only win by
     * being strictly cheaper than everything in front — in practice, by being free.
     *
     * <p>Costs four world probes of four reads each, on a decision memoized once per tick.
     */
    private Direction[] routeOrder() {
        Direction facing = Direction.fromHorizontalDegrees(mc.player.getYaw());
        return new Direction[] {
            facing,
            facing.rotateYClockwise(),
            facing.rotateYCounterclockwise(),
            facing.getOpposite()
        };
    }
```

- [ ] **Step 3: Correct the class javadoc**

The class javadoc's "Why the column is frozen" paragraph says the step is "held as an ABSOLUTE
position rather than a direction". That is still true and still the reason. Append to that
paragraph:

```java
 * Since 2026-08-06 the frozen column is also <em>chosen</em> rather than assumed: all four
 * orthogonal neighbours are probed and the cheapest route wins, so an already-standing step with
 * clear cells over it is climbed for no breaks at all. {@link AscentStepPolicy#stillAhead} already
 * accepted any orthogonal neighbour, so nothing about the commitment had to change.
```

- [ ] **Step 4: Run the full suite**

```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```

Expected: PASS, output pristine. No test changes: this task moves no decision into a pure class,
it changes which column a `runtime/` class probes.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java
git commit -m "feat(superminer): climb the cheapest of four routes, free steps first"
```

---

### Task 4: The floor is shut while a carve is committed

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/DescentGovernor.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java:202` (the constructor)

**Interfaces:**
- Consumes: `AscentGovernor#ascendNow()` (already public).
- Produces: `DescentGovernor#bindAscent(BooleanSupplier)`.

**Context for the implementer.** The window this protects is the **carve**, not the landing.

> Corrected 2026-08-06, after the Task 2 review. This plan originally justified the change as
> "otherwise the miner gains a layer and immediately mines itself back down", and that reasoning
> was wrong: `AscentStepPolicy.stillAhead` requires `dy == 0`, and the floored feet Y crosses the
> layer boundary on the way UP, so the carve is already gone before the body lands. The landing is
> covered by a different brake — `LayerDwellPolicy.track` restarts on any feet-Y change, so
> `dwelling` shuts the floor for at least `BURST_GAP_TICKS` after every climb.

What is left uncovered, and what this task is actually for: while `remaining > 0` the body stands
still on the old layer breaking three cells, feet Y constant, carve committed — and `floorAllowed`
is wide open, because `DigDownPolicy.allowed` returns true whenever there is no near at-or-above
walk target, which is the common case in free-Sweep MINING. Nothing stops the aim chain nominating
the block under the body's own feet in the middle of that. Digging the take-off platform out from
under yourself while cutting the landing is the failure; the step ahead is protected separately, by
`stepRefuses` in `MinerStateMachine`.

`DescentGovernor`'s class javadoc carries a standing
instruction — "Every floor permission is combined in `floorAllowed` and nowhere else... Do not
re-scatter it" — written after a permission added in one place slipped through three copies of it
and was inert for three weeks. So this goes in `floorAllowed` and is delivered by injection, not
by a new parameter: `floorAllowed` has four call sites (`TargetSelector.java:332`, `:422`, `:481`
and `MinerStateMachine.java:1594`) and all four would pass the identical value.

`SuperMiner` builds `descent` before `ascent` as field initialisers, so the binding cannot be a
field initialiser; it goes in the constructor at `SuperMiner.java:202`.

- [ ] **Step 1: Add the binding to `DescentGovernor`**

`java.util.function.BooleanSupplier` is already imported. Add the field directly below the
`mining` field:

```java
    /**
     * Whether a step-ascent carve is committed right now — see {@code AscentGovernor}.
     *
     * <p>Injected rather than passed to {@link #floorAllowed} as a parameter. All four call sites
     * would compute the identical value, and a parameter every caller derives the same way is a
     * parameter that eventually gets derived wrong somewhere; this class's standing rule is that
     * floor permissions are combined in one place. Defaults to "no ascent", so an unbound governor
     * behaves exactly as it did before this existed.
     */
    private BooleanSupplier ascending = () -> false;
```

Add the setter directly below the constructor:

```java
    /**
     * Wire the ascent in. Called once by {@code SuperMiner}, which cannot do it in a field
     * initialiser because this governor is constructed first — the ascent needs it.
     */
    public void bindAscent(BooleanSupplier ascending) {
        this.ascending = ascending;
    }
```

- [ ] **Step 2: Shut the floor in `floorAllowed`**

In `floorAllowed`, insert immediately after the `if (mc.player == null) return true;` line:

```java
        // A committed carve outranks every floor permission below. While the three cells are
        // being cut the body stands still on the old layer, and DigDownPolicy hands the floor
        // out freely whenever no near at-or-above walk target exists — so without this the aim
        // chain can nominate the block under the body's own feet and dig the take-off platform
        // away while the landing is still being opened. The step ahead is protected elsewhere
        // (stepRefuses); this protects the ground the jump leaves from.
        if (ascending.getAsBoolean()) return false;
```

Add to the class javadoc's bullet list of brakes, after the descent-commitment bullet:

```java
 *   <li><b>A committed carve</b> shuts the floor outright while the three cells of a climb are
 *       being cut. It is the only brake here that is not about descending at all: the body stands
 *       still on the old layer for that whole window, and the permission below hands out the
 *       floor freely with no near walk target — so the take-off platform is exactly what would
 *       get mined away. The landing needs no help from here: the layer dwell restarts on the
 *       feet-Y change the hop itself causes.
```

- [ ] **Step 3: Bind the two governors in `SuperMiner`**

In the constructor at `SuperMiner.java:202`, immediately after the `super(...)` call, add:

```java
        // Deferred to the constructor because the fields are initialised in declaration order and
        // `descent` is built before `ascent` — the ascent reads the descent's brakes, so the
        // dependency only closes here.
        descent.bindAscent(ascent::ascendNow);
```

- [ ] **Step 4: Confirm the tick order makes this a memo read, and record it**

`AscentGovernor#carve()` is memoized and self-primed from `AscentGovernor#tick()`, and
`SuperMiner.java:547` runs `ascent.tick()` before `stateMachine.tick()` (line 552), which is what
reaches every `floorAllowed` call site. So `ascending.getAsBoolean()` is a memo read and cannot
recurse back into the descent.

Verify this by reading `SuperMiner.java:536-552` and confirm the order is `descent.tick()` →
`scanner.tickScan()` → `ascent.tick()` → `exclusions.tick()` → `stateMachine.tick()`. **If the
order differs from that, stop and report it** — a `floorAllowed` reached before `ascent.tick()`
would compute the carve mid-tick from a stale scan set.

State what you found in your report.

- [ ] **Step 5: Run the full suite**

```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```

Expected: PASS, output pristine.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/DescentGovernor.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "fix(superminer): shut the floor while a climb is committed"
```

---

### Task 5: Print the three counts

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java`

**Interfaces:**
- Consumes: `AscentGovernor` fields `massUpTick`, `massHereTick`, `massDownTick` (Task 2).
- Produces: `MinerDiagnostics` public fields `ascMassUp`, `ascMassHere`, `ascMassDown`.

**Context for the implementer.** Three features in this position have now died of a measurement
that was always saturated, and in the session log every one of them looked exactly like a healthy
trigger that happened to have nothing to do. The verdict word alone cannot tell those apart; the
numbers can. `ascState` is already published by the governor writing straight to the diagnostics
object (`AscentGovernor#carve` does `diag.ascState = word();`), so follow that pattern.

The counts are **live gauges, not window counters**: they must NOT be reset in `clearWindow()`,
exactly as `ascState` is not. Read the comment on `ascState` at `MinerDiagnostics.java:120` before
editing.

- [ ] **Step 1: Add the fields to `MinerDiagnostics`**

Directly below the `ascClimbs` / `ascAbandons` declarations, add:

```java
    /**
     * The three prospect counts behind the vertical verdict: mineable mass two bands above the
     * feet, at them, and below them. See {@code AscentGovernor#measureMass}.
     *
     * <p>Printed because the word alone is not enough. Three ascent triggers have now been killed
     * by a count that was saturated in every mine, and each time the token read exactly like a
     * healthy trigger with nothing to do — {@code off:work} in every window was indistinguishable
     * from a trigger that could not fire. With the numbers on the line, "the signal is starving"
     * and "the measure is broken" are one glance apart.
     *
     * <p>Live gauges, deliberately NOT cleared in {@link #clearWindow()} — same reason
     * {@link #ascState} is not.
     */
    public int ascMassUp = 0, ascMassHere = 0, ascMassDown = 0;
```

- [ ] **Step 2: Publish them from `AscentGovernor`**

At the end of `measureMass()`, after the loop, add:

```java
        diag.ascMassUp = massUpTick;
        diag.ascMassHere = massHereTick;
        diag.ascMassDown = massDownTick;
```

- [ ] **Step 3: Put them in the token**

In `MinerDiagnostics`, replace:

```java
        String ascStr = ascState + " up" + ascClimbs + " x" + ascAbandons;
```

with:

```java
        String ascStr = ascState
            + " m" + ascMassUp + "/" + ascMassHere + "/" + ascMassDown
            + " up" + ascClimbs + " x" + ascAbandons;
```

Extend the comment block directly above it by appending:

```java
        // `m<up>/<here>/<down>` is the vertical comparison's own input: mass two bands above the
        // feet, at them, below them. `off:mass` with the three roughly equal is the comparison
        // correctly declining to move on a uniform wall; `off:mass` with `up` pinned at 0 all
        // session means the band above is genuinely empty, not that the measure is broken.
```

- [ ] **Step 4: Run the full suite**

```bash
./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```

Expected: PASS, output pristine.

- [ ] **Step 5: Build the jar**

```bash
./gradlew build -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```

Expected: BUILD SUCCESSFUL. Note the produced artifact under `build/libs/` in your report — the
in-game verification needs to know which jar carries this work, and a stale jar has cost this
module a whole diagnosis before.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java
git commit -m "feat(superminer): print the vertical comparison's own inputs"
```

---

## Verifying it in game

Not a task — the operator does this. What to read, in order:

1. **`asc off:mass m0/12/9`** — the comparison is running and declining. Correct behaviour beside
   a wall. If `up` stays 0 for a whole session in a mine that has ceilings, the bands are wrong.
2. **`asc off:mass m9/9/9`** — a uniform wall. The self-normalisation working as designed.
3. **`asc arm`** with a healthy `m` — the trigger fires and all four neighbours refuse. Expected
   in a smooth-walled corridor; a session that is *only* ever `arm` means the carve geometry, not
   the trigger, is the next thing to look at.
4. **`asc hop` with `up0`** — the carve completes and the jump does not. This is the known
   unverified premise from 2026-08-05: the take-off relies on the creep pressing the body toward
   the frozen column, but `wallInFront()` probes along the LIVE head yaw, which sweeps. Now that
   the column can be to the side or behind, this is *more* likely, not less.
5. **`asc off:top`** at depth 0 — right at the mine top, which is where a reset leaves the body.
   Expected immediately after every reset and for as long as it works the top layer.

## Self-Review

**Spec coverage:**

| Spec section | Task |
|---|---|
| 1. The decision node | Task 1 |
| 2. The three measures | Task 2, Steps 3 and 5 |
| 3. Two routes up | Task 3 |
| 4. The one change to descent | Task 4 |
| 5. Diagnostics | Task 1 Step 3 (`OFF_MASS`, `OFF_TOP`), Task 2 Step 1 (`OFF_WORK` removed), Task 5 (the counts) |
| 6. Tests | Task 1 Step 1 — both named claims (`up_outranks_down`, `a_uniform_wall_ties_into_staying`) present |

**Type consistency:** `choose` takes seven parameters in the order
`(dwelling, capped, descendNow, depth, massUp, massHere, massDown)` in the spec, the test, the
implementation and the call site in Task 2 Step 4 and Task 3 Step 1. `refusalWord(dwelling, depth)`
likewise. `Carve#remaining()` is the existing accessor used in Task 3.
`massUpTick`/`massHereTick`/`massDownTick` are declared in Task 2 Step 3 and read in Task 2 Step 4,
Task 3 Step 1 and Task 5 Step 2 under those exact names.

**Known overlap:** Task 3 Step 1 rewrites part of what Task 2 Step 4 wrote. This is deliberate —
Task 2 delivers a working single-column trigger that can be reviewed and reverted on its own, and
Task 3 widens the search. The replacement text in Task 3 is given in full so the implementer never
has to reconstruct it.
