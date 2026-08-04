# SuperMiner layer clear percent — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** In area + layer mining, let the operator say what share of a band is enough (`layer-clear-percent`, default 75) so the miner drops to the next band instead of grinding every layer clean, never climbs back to a band it left, and stands still rather than scavenging when the mine is worked out.

**Architecture:** One new pure policy class (`LayerClearPolicy`) holds the arithmetic — baseline census, threshold test, settle counter, lift detection — and is unit-tested without Minecraft. `LayerPlanner` (the class that already owns "when to change band") gains the per-band bookkeeping, a `BitSet` of written-off bands, and an `exhausted` flag. `MinerStateMachine` gains one early exit that stands the body down while that flag holds. Nothing else in the mining pipeline changes.

**Tech Stack:** Java 17 source level, Fabric / Meteor Client addon, JUnit 5, Gradle wrapper. Lombok is present but not used by any file in this plan.

**Spec:** `docs/superpowers/specs/2026-08-04-superminer-layer-clear-percent-design.md`

## Global Constraints

- **Build with JDK 21.** The machine's default `java` is JDK 25 and the project's Lombok 1.18.30 fails on it. Every Gradle command in this plan carries `-Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"`. Do not drop it.
- **Meteor persists settings by group name + setting name.** Never rename or move an existing setting. The one new setting is *appended* to the existing `Mining Area` group, which disturbs no saved key.
- **Scope is `use-area && layer-mining`.** Free-Sweep's depth cap (`DescentDepthPolicy`), its layer dwell (`LayerDwellPolicy`) and the Sweep crumb-stop must behave exactly as they do today. In particular: do **not** remove the crumb-stop's `!(cfg.useArea.get() && cfg.layerMining.get())` guard in `MinerStateMachine.tick()`.
- **Ascent is tombstoned.** Nothing in this work may make the miner target a band above itself. That is the whole reason retirement exists.
- **Pure policy classes carry the logic and the tests.** `runtime/` classes touch Minecraft and stay unit-test-free, as the rest of the package does.
- Package for pure policies: `ru.smole.addon.feature.superminer`. Package for Minecraft-coupled runtime: `ru.smole.addon.feature.superminer.runtime`.

## File Structure

| File | Status | Responsibility |
|---|---|---|
| `src/main/java/ru/smole/addon/feature/superminer/LayerClearPolicy.java` | create | The arithmetic: baseline, regeneration, threshold, settle counter, lift test. Pure. |
| `src/test/java/ru/smole/addon/feature/superminer/LayerClearPolicyTest.java` | create | Its tests. |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` | modify | The `layer-clear-percent` knob. |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/LayerPlanner.java` | modify | Per-band bookkeeping, retirement, exhaustion, the new advance trigger, the diag token. |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java` | modify | The stand-down early exit. |
| `src/main/java/ru/smole/addon/feature/SuperMiner.java` | modify | Wiring: `layers::exhausted` into the state machine, the status token into diagnostics. |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java` | modify | The `layer` token and the `clear` field in `[SM cfg]`. |

---

### Task 1: `LayerClearPolicy` — the arithmetic

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/LayerClearPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/LayerClearPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces (every later task depends on these exact signatures):
  - `public static final int UNSET = -1`
  - `static int trackBaseline(int baseline, int remaining)`
  - `static boolean regenerated(int baseline, int remaining)`
  - `static boolean cleared(int baseline, int remaining, int percentRequired)`
  - `static int settle(int ticks, boolean cleared, boolean workableInReach)`
  - `static boolean liftedOffBand(int playerY, int bandMaxY, int tolerance)`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/LayerClearPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LayerClearPolicyTest {

    /** Mirrors LayerPlanner.LAYER_CLEARED_SETTLE_TICKS. */
    private static final int SETTLE = 10;

    // --- trackBaseline ---------------------------------------------------

    @Test
    void the_first_census_of_a_band_becomes_its_baseline() {
        assertEquals(400, LayerClearPolicy.trackBaseline(LayerClearPolicy.UNSET, 400));
    }

    @Test
    void an_empty_band_is_a_legitimate_baseline() {
        assertEquals(0, LayerClearPolicy.trackBaseline(LayerClearPolicy.UNSET, 0));
    }

    @Test
    void mining_the_band_down_leaves_the_baseline_alone() {
        assertEquals(400, LayerClearPolicy.trackBaseline(400, 399));
        assertEquals(400, LayerClearPolicy.trackBaseline(400, 0));
    }

    @Test
    void a_band_that_grows_raises_its_baseline() {
        assertEquals(500, LayerClearPolicy.trackBaseline(400, 500));
    }

    // --- regenerated -----------------------------------------------------

    @Test
    void mining_down_is_not_a_regeneration() {
        assertFalse(LayerClearPolicy.regenerated(400, 399));
        assertFalse(LayerClearPolicy.regenerated(400, 400));
    }

    @Test
    void a_band_that_holds_more_than_its_baseline_regenerated() {
        assertTrue(LayerClearPolicy.regenerated(400, 401));
    }

    @Test
    void an_unset_baseline_is_never_a_regeneration() {
        assertFalse(LayerClearPolicy.regenerated(LayerClearPolicy.UNSET, 400));
    }

    /**
     * The wake-up case. A band written off with a remnant re-baselines to that
     * remnant, so a refill reads as growth. Without that re-baseline the refill
     * would only reach the ORIGINAL baseline, never exceed it, and the miner
     * would wait at a full mine forever.
     */
    @Test
    void a_written_off_band_wakes_up_when_it_refills() {
        int baselineAtExhaustion = 100; // the remnant left behind
        assertTrue(LayerClearPolicy.regenerated(baselineAtExhaustion, 400));
    }

    // --- cleared ---------------------------------------------------------

    @Test
    void below_the_threshold_the_band_is_not_cleared() {
        assertFalse(LayerClearPolicy.cleared(400, 101, 75)); // 74.75% mined
    }

    @Test
    void at_or_past_the_threshold_the_band_is_cleared() {
        assertTrue(LayerClearPolicy.cleared(400, 100, 75)); // exactly 75%
        assertTrue(LayerClearPolicy.cleared(400, 40, 75));
    }

    /** 100 must reproduce the old behaviour exactly: only an empty band counts. */
    @Test
    void a_hundred_percent_means_mine_it_clean() {
        assertFalse(LayerClearPolicy.cleared(400, 1, 100));
        assertTrue(LayerClearPolicy.cleared(400, 0, 100));
    }

    /** 0 is a legitimate fastest-descent mode, not a degenerate one. */
    @Test
    void zero_percent_clears_the_band_the_moment_it_is_measured() {
        assertTrue(LayerClearPolicy.cleared(400, 400, 0));
    }

    @Test
    void an_empty_or_unset_baseline_is_never_cleared() {
        assertFalse(LayerClearPolicy.cleared(0, 0, 75));
        assertFalse(LayerClearPolicy.cleared(LayerClearPolicy.UNSET, 0, 75));
    }

    /** A regenerated band has mined a negative amount; it must not read as done,
     *  not even at a zero threshold. */
    @Test
    void a_band_that_grew_past_its_baseline_is_not_cleared() {
        assertFalse(LayerClearPolicy.cleared(400, 401, 0));
        assertFalse(LayerClearPolicy.cleared(400, 401, 75));
    }

    /** Pins the long arithmetic: done in int, (baseline - remaining) * 100 wraps
     *  negative past ~21 million and a finished band would read as unfinished. */
    @Test
    void a_huge_band_does_not_overflow() {
        assertTrue(LayerClearPolicy.cleared(30_000_000, 0, 75));
        assertFalse(LayerClearPolicy.cleared(30_000_000, 29_000_000, 75));
    }

    // --- settle ----------------------------------------------------------

    @Test
    void the_settle_counter_only_runs_while_cleared_and_starved() {
        assertEquals(1, LayerClearPolicy.settle(0, true, false));
        assertEquals(2, LayerClearPolicy.settle(1, true, false));
    }

    @Test
    void a_workable_block_in_reach_resets_the_settle_counter() {
        assertEquals(0, LayerClearPolicy.settle(9, true, true));
    }

    @Test
    void a_band_below_the_threshold_resets_the_settle_counter() {
        assertEquals(0, LayerClearPolicy.settle(9, false, false));
    }

    @Test
    void the_band_is_left_behind_after_exactly_ten_settled_ticks() {
        int ticks = 0;
        for (int i = 0; i < SETTLE; i++) {
            assertTrue(ticks < SETTLE, "must not reach the threshold early");
            ticks = LayerClearPolicy.settle(ticks, true, false);
        }
        assertEquals(SETTLE, ticks);
    }

    // --- liftedOffBand ---------------------------------------------------

    @Test
    void a_teleport_above_the_band_is_a_lift() {
        assertTrue(LayerClearPolicy.liftedOffBand(70, 60, 4));
    }

    @Test
    void standing_at_or_inside_the_tolerance_is_not_a_lift() {
        assertFalse(LayerClearPolicy.liftedOffBand(64, 60, 4));
        assertFalse(LayerClearPolicy.liftedOffBand(61, 60, 4));
        assertFalse(LayerClearPolicy.liftedOffBand(60, 60, 4));
    }

    @Test
    void falling_is_never_a_lift_however_far() {
        assertFalse(LayerClearPolicy.liftedOffBand(10, 60, 4));
        assertFalse(LayerClearPolicy.liftedOffBand(-40, 60, 4));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

```bash
./gradlew test --tests "*LayerClearPolicyTest*" -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: compilation failure, `cannot find symbol: class LayerClearPolicy`.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/LayerClearPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * How much of a band has to be gone before the miner may drop to the next one,
 * and the two events that hand a written-off mine back.
 *
 * <p>A band used to advance only when every in-list block of it was gone
 * anywhere in the box. That makes the endgame of every band the slowest and
 * least human part of a session: trekking the mine to pick off scattered
 * leftovers one at a time, at a fraction of the ~20 BPS a solid face gives.
 * Mining a layer perfectly is not the goal and never was — throughput that
 * looks like a player is.
 *
 * <p><b>What the percentage is measured against.</b> In area mode
 * {@code BlockScanner.collect} applies no distance, reach or line-of-sight
 * filter, so the scan set is a census of every mineable, in-list block of the
 * current band across the whole box, and its size does not depend on where the
 * player stands. {@code baseline} is that size when the band became current;
 * {@code remaining} is that size now. Mined cells over band volume was the
 * obvious alternative and is wrong: blocks outside the list, and air that was
 * there before the session started, would inflate the reading with no work done.
 *
 * <p>{@link #trackBaseline} only ever grows, which is what makes
 * {@link #regenerated} possible — so callers must ask {@code regenerated} BEFORE
 * tracking, or the growth is absorbed and the signal is lost.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class LayerClearPolicy {

    /** No census has been taken for the current band yet. */
    public static final int UNSET = -1;

    private LayerClearPolicy() {}

    /**
     * The band's census to measure progress against: the first reading seen, and
     * from then on the largest. It never shrinks on its own — a band being mined
     * out must not quietly redefine "full" as it goes, or nothing would ever
     * read as cleared.
     */
    public static int trackBaseline(int baseline, int remaining) {
        if (baseline == UNSET) return remaining;
        return Math.max(baseline, remaining);
    }

    /** Whether the band now holds more than its baseline — the mine came back. */
    public static boolean regenerated(int baseline, int remaining) {
        return baseline != UNSET && remaining > baseline;
    }

    /**
     * Whether enough of the band is gone to allow dropping to the next one.
     *
     * <p>No special case is needed at either end: at 100 the inequality holds
     * only when nothing is left (the old mine-it-clean behaviour), and at 0 it
     * holds from the first measurement of a non-empty band.
     *
     * <p>The arithmetic is done in {@code long} deliberately — see the overflow
     * test.
     */
    public static boolean cleared(int baseline, int remaining, int percentRequired) {
        if (baseline <= 0) return false;
        long mined = (long) baseline - remaining;
        return mined * 100L >= (long) percentRequired * baseline;
    }

    /**
     * Consecutive ticks the band has been both cleared and starved (nothing
     * workable within reach). The threshold permits the drop; running out of
     * work nearby triggers it, so the miner finishes what is around it and falls
     * instead of trekking off after the leftovers.
     */
    public static int settle(int ticks, boolean cleared, boolean workableInReach) {
        return cleared && !workableInReach ? ticks + 1 : 0;
    }

    /**
     * Whether the player is above the band it was working by more than the given
     * tolerance — the signature of the mine's reset teleport, and the one event
     * that makes written-off bands worth mining again. A FALL is not a lift, so
     * descending through the mine never hands anything back.
     */
    public static boolean liftedOffBand(int playerY, int bandMaxY, int tolerance) {
        return playerY > bandMaxY + tolerance;
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

```bash
./gradlew test --tests "*LayerClearPolicyTest*" -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: PASS, 22 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/LayerClearPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/LayerClearPolicyTest.java
git commit -m "feat(superminer): the layer clear arithmetic"
```

---

### Task 2: The `layer-clear-percent` setting

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` (field block at line ~74, builder block at line ~289)

**Interfaces:**
- Consumes: nothing.
- Produces: `public final Setting<Integer> layerClearPercent` on `MinerSettings`, read as `cfg.layerClearPercent.get()` (an `int`, 0–100).

- [ ] **Step 1: Declare the field**

In the `// --- Mining Area ---` field block, immediately after `topToBottom`:

```java
    public final Setting<Boolean> topToBottom;
    public final Setting<Integer> layerClearPercent;
```

- [ ] **Step 2: Build the setting**

In the constructor's `// --- Mining Area ---` section, immediately after the `topToBottom` builder and before `// --- Rotation ---`. Appending at the end of the group is what keeps every saved key intact:

```java
        layerClearPercent = sgArea.add(new IntSetting.Builder()
            .name("layer-clear-percent")
            .description("How much of the current layer has to be gone before the bot may drop to the next one. It does not drop the instant the threshold is met: it drops once the threshold is met AND there is nothing left to mine within reach, so it finishes the face around it and falls, instead of trekking across the mine picking off the last scattered blocks one at a time - the slowest and least human part of every layer. Mining a layer perfectly is not the goal; ~20 blocks a second is, and grazing the layer below on the way down is fine. A layer left with a remnant is written off and never returned to (the bot cannot climb back up), and when there is no layer left below it, the bot stands still and waits for the mine to reset rather than scavenging the last three blocks. 100 = mine every layer clean, exactly as before. 0 = mine what is in reach, then drop.")
            .defaultValue(75)
            .min(0).max(100).sliderRange(0, 100)
            .visible(() -> useArea.get() && layerMining.get())
            .build()
        );
```

- [ ] **Step 3: Compile**

```bash
./gradlew compileJava -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL. (`IntSetting` is already imported by this file.)

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java
git commit -m "feat(superminer): layer-clear-percent setting"
```

---

### Task 3: `LayerPlanner` — retirement, the threshold trigger, exhaustion

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/LayerPlanner.java` (whole file — replace its contents with the version below)

**Interfaces:**
- Consumes: every `LayerClearPolicy` method from Task 1; `cfg.layerClearPercent` from Task 2.
- Produces:
  - `public boolean exhausted()` — true only while the mine is worked out AND `use-area && layer-mining` are both on. Task 4 reads this.
  - `public String statusToken()` — the `layer` diagnostics token. Task 5 reads this.
  - Unchanged and still relied on elsewhere: `reset()`, `tick()`, `onBlockBroke()`, `layerTrekTicks()`.

- [ ] **Step 1: Replace the file**

Replace the entire contents of `src/main/java/ru/smole/addon/feature/superminer/runtime/LayerPlanner.java` with:

```java
package ru.smole.addon.feature.superminer.runtime;

import java.util.BitSet;
import java.util.Comparator;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import ru.smole.addon.feature.superminer.LayerClearPolicy;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MinerState;

import java.util.function.Supplier;

/**
 * When to give up on the current layer and drop to the next one.
 *
 * <p>{@link MiningArea} knows WHICH band is being worked and what its bounds
 * are; this decides WHEN to change it. Splitting the two is what keeps the
 * dependency graph acyclic — the scanner needs the bounds, and this needs the
 * scanner.
 *
 * <p><b>A band does not have to be mined clean.</b> {@code layer-clear-percent}
 * says how much of it is enough; past that, the band is left the moment nothing
 * is workable within reach. See {@link LayerClearPolicy} for what the percentage
 * is measured against and why the endgame of a band is worth skipping at all.
 *
 * <p><b>Two watchdogs, because one was not enough.</b> {@link #layerStuckCounter}
 * counts ticks with nothing workable in reach — but it is candidate-gated, so any
 * block drifting into range for a single tick re-arms it, and the field diag
 * showed exactly that: 1-4 MINING ticks every few seconds, zero breaks, W20/20,
 * the band never advancing. So {@link #layerTrekTicks} counts WALKING ticks since
 * the last real BREAK instead. Progress in a band is a break, not a sighting.
 * It is WALKING-only so a slow block under the crosshair can never trip it.
 *
 * <p><b>A band that is left behind is written off.</b> Leaving a remnant in every
 * band piles leftovers up ABOVE the miner, and the nearest band that still has
 * blocks would then point it upward at blocks it cannot climb to — ladder ascent
 * and layer ascent are both tombstoned. So {@link #retired} records every band
 * left behind and {@link #closestLayerWithBlocks} skips them: the miner only ever
 * looks down. When there is nothing left to look down at, {@link #exhausted}
 * stands the body still (the state machine's stand-down) until the mine comes
 * back. Scavenging the last three blocks of a written-off band is the slowest
 * mining there is and the most obvious tell there is.
 *
 * <p>Two signals hand the mine back, and both are cheap: the reset teleport
 * lifting the player above the band it was working ({@link
 * LayerClearPolicy#liftedOffBand}), and the band under the miner growing past its
 * baseline ({@link LayerClearPolicy#regenerated}).
 */
public final class LayerPlanner {

    private static final int LAYER_STUCK_THRESHOLD = 60;
    /** WALKING ticks in one band with zero breaks before the band is written off
     *  and the miner descends (~5s). */
    private static final int LAYER_TREK_THRESHOLD = 100;
    /** Ticks the band must stay BOTH cleared and starved before it is left behind.
     *  Half a second, so a one-tick raycast flicker cannot drop a band. */
    private static final int LAYER_CLEARED_SETTLE_TICKS = 10;

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;
    private final MiningArea area;
    private final BlockScanner scanner;
    private final MinerExclusions exclusions;
    private final TargetSelector selector;
    private final PathPilot path;
    private final Supplier<MinerState> state;

    private int layerStuckCounter = 0;
    /** WALKING ticks spent in the current band without a single break. Reset ONLY
     *  by a real break (and by a band change) — resetting it on a mere in-range
     *  candidate is exactly the starvation that pins layerStuckCounter, since the
     *  mine-vs-walk gate walks straight past those. */
    private int layerTrekTicks = 0;
    private int layerRestartCooldown = 0;

    /** The band's census when it became current; see {@link LayerClearPolicy}. */
    private int bandBaseline = LayerClearPolicy.UNSET;
    /** Consecutive ticks the band has been cleared and starved. */
    private int clearedSettleTicks = 0;
    /** Bands left behind. Indices, so it survives nothing else changing. */
    private final BitSet retired = new BitSet();
    /** Nothing left to descend into that has not been written off. */
    private boolean exhausted = false;

    public LayerPlanner(MinerSettings cfg, MiningArea area, BlockScanner scanner,
                        MinerExclusions exclusions, TargetSelector selector, PathPilot path,
                        Supplier<MinerState> state) {
        this.cfg = cfg;
        this.area = area;
        this.scanner = scanner;
        this.exclusions = exclusions;
        this.selector = selector;
        this.path = path;
        this.state = state;
    }

    public void reset() {
        // Start on the nearest layer that still has blocks: starting at the top
        // while standing at the bottom of a shaft points every walk target at
        // unreachable ceiling blocks, and starting on the already spent layer
        // underfoot never mines anything.
        retired.clear();
        exhausted = false;
        area.setCurrentLayerIndex(startLayer());
        layerRestartCooldown = 0;
        onBandChanged();
    }

    public int layerTrekTicks() {
        return layerTrekTicks;
    }

    /**
     * Whether the mine is worked out and the body should stand still. Gated on the
     * mode as well as the flag: turning layer mining off mid-session must not leave
     * a stale write-off freezing the module.
     */
    public boolean exhausted() {
        return exhausted && cfg.useArea.get() && cfg.layerMining.get();
    }

    /**
     * The {@code layer} diagnostics token: band index (0-based, as the code counts
     * them) / total, mined% / threshold, and how many bands have been written off.
     * {@code wait} means the mine is worked out and the miner is deliberately idle —
     * the one thing a silent session needs to distinguish from a wedge.
     */
    public String statusToken() {
        if (!cfg.useArea.get() || !cfg.layerMining.get()) return "off";
        String band = area.currentLayerIndex() + "/" + area.totalLayers();
        if (exhausted) return band + " wait";
        int pct = bandBaseline > 0
            ? Math.max(0, (bandBaseline - scanner.blocks.size()) * 100 / bandBaseline)
            : 0;
        return band + " " + pct + "%/" + cfg.layerClearPercent.get() + " ret" + retired.cardinality();
    }

    /** A block broke: this band is producing, so it is not a dead trek. */
    public void onBlockBroke() {
        layerTrekTicks = 0;
    }

    public void tick() {
        if (mc.player == null) return;

        // Recalculate layer if player is far from current one. This is also where the
        // mine's reset teleport is caught, so it must run even while exhausted.
        recalculateLayerIfNeeded();
        if (layerRestartCooldown > 0) layerRestartCooldown--;

        // The band census, and the two questions asked of it. regenerated() has to be
        // asked BEFORE trackBaseline absorbs the growth, or the signal is lost.
        int remaining = scanner.blocks.size();
        if (LayerClearPolicy.regenerated(bandBaseline, remaining)) resume();
        bandBaseline = LayerClearPolicy.trackBaseline(bandBaseline, remaining);

        // Worked out with nowhere left to go: the state machine is holding the body
        // still, and there is no band bookkeeping left to do until the mine returns.
        if (exhausted) return;

        if (scanner.blocks.isEmpty()) {
            retireAndAdvance();
            return;
        }

        // "Workable", not merely "reachable": a reachable-but-unmineable
        // block (floor vetoed by the dig-down rule, wrong tool) must still
        // count as stuck so the layer advances instead of hanging.
        boolean hasWorkable = selector.hasMineableCandidate();
        if (!hasWorkable) {
            layerStuckCounter++;
            if (layerStuckCounter >= LAYER_STUCK_THRESHOLD) {
                retireAndAdvance();
                return;
            }
        } else {
            layerStuckCounter = 0;
        }

        // Enough of the band is gone: leave the rest. The threshold PERMITS; running
        // out of work within reach TRIGGERS — so the miner clears the face around it
        // and falls, rather than crossing the mine after the leftovers. Because the
        // trigger requires nothing workable in reach, the column under the feet is
        // spent too by the time it fires, which is what puts the next band directly
        // underfoot and lets DigDownPolicy grant the floor with no further change.
        clearedSettleTicks = LayerClearPolicy.settle(clearedSettleTicks,
            LayerClearPolicy.cleared(bandBaseline, remaining, cfg.layerClearPercent.get()),
            hasWorkable);
        if (clearedSettleTicks >= LAYER_CLEARED_SETTLE_TICKS) {
            retireAndAdvance();
            return;
        }

        // Trek watchdog. layerStuckCounter above is candidate-gated, so any
        // block drifting into range for a single tick re-arms it — and the diag
        // showed exactly that: 1-4 MINING ticks every few seconds, 0 breaks,
        // W20/20, the band never advancing. Progress in a band is a BREAK, so
        // count WALKING ticks since the last one instead: past
        // LAYER_TREK_THRESHOLD the remaining mass is not workable from here and
        // descending beats walking further. WALKING-only, so a slow block under
        // the crosshair cannot trip it.
        if (state.get() == MinerState.WALKING && ++layerTrekTicks >= LAYER_TREK_THRESHOLD) {
            retireAndAdvance();
        }
    }

    /**
     * Leave the current band behind: write it off so nothing ever climbs back to it,
     * then take the next one down. Every advance path goes through here, so the
     * write-off cannot be forgotten on one of them.
     */
    private void retireAndAdvance() {
        retired.set(area.currentLayerIndex());
        if (tryNextLayer()) {
            scanner.rescan();
        } else {
            restartFromClosestLayer();
        }
    }

    /**
     * Write the mine off and stand down.
     *
     * <p>The baseline is re-taken here on purpose: a band abandoned with a remnant of
     * 100 out of 400 would otherwise refill to 400, which is not MORE than its 400
     * baseline, {@link LayerClearPolicy#regenerated} would stay false and the miner
     * would wait out a full mine forever.
     */
    private void exhaust() {
        exhausted = true;
        bandBaseline = scanner.blocks.size();
        clearedSettleTicks = 0;
    }

    /**
     * The band grew under the miner: the mine regenerated. Take every write-off back
     * and carry on from the band already being worked — the growth WAS in this band,
     * so it is the right one to work, and the normal restart/recalculate paths pick
     * another if it turns out to be spent.
     */
    private void resume() {
        retired.clear();
        exhausted = false;
        layerRestartCooldown = 0;
        onBandChanged();
        exclusions.clearWalk();
        selector.clearWalkTargetCache();
        scanner.rescan();
    }

    /** Per-band state, cleared everywhere the band index moves. */
    private void onBandChanged() {
        bandBaseline = LayerClearPolicy.UNSET;
        clearedSettleTicks = 0;
        layerStuckCounter = 0;
        layerTrekTicks = 0;
    }

    /** The band to start on: nearest with blocks, else nearest by Y. */
    private int startLayer() {
        if (mc.player == null || !cfg.useArea.get() || !cfg.layerMining.get()) return 0;
        int best = closestLayerWithBlocks();
        return best >= 0 ? best : nearestLayerByY();
    }

    /**
     * The nearest band that still contains mineable blocks and has NOT been written
     * off, or -1 when there is none. Plain nearest-by-Y stranded the module after it
     * finished the bottom: the closest layer was the empty one it was standing in.
     * Skipping the written-off ones is what keeps the miner from turning round and
     * targeting leftovers above it, which it cannot climb to.
     */
    private int closestLayerWithBlocks() {
        if (mc.player == null || !cfg.useArea.get() || !cfg.layerMining.get()) return -1;
        for (int layer : layersNearestFirst()) {
            if (retired.get(layer)) continue;
            if (layerHasBlocks(layer)) return layer;
        }
        return -1;
    }

    /** Fallback when no band has blocks: the nearest one, empty or not. */
    private int nearestLayerByY() {
        Integer[] order = layersNearestFirst();
        return order.length > 0 ? order[0] : 0;
    }

    /** Band indices, nearest to the player first, with a penalty for bands above. */
    private Integer[] layersNearestFirst() {
        if (mc.player == null) return new Integer[]{0};

        int playerY = mc.player.getBlockPos().getY();
        int totalLayers = area.totalLayers();
        Integer[] order = new Integer[totalLayers];
        for (int i = 0; i < totalLayers; i++) order[i] = i;
        java.util.Arrays.sort(order, Comparator.comparingInt(layer -> {
            int[] bounds = area.layerBounds(layer);
            if (playerY < bounds[0]) return bounds[0] - playerY + 5; // penalty for above
            if (playerY > bounds[1]) return playerY - bounds[1];
            return 0;
        }));
        return order;
    }

    /** Whether any block in the layer passes the mining filter — early-outs
     *  on the first match, so full-area cost is paid only for spent layers. */
    private boolean layerHasBlocks(int layerIndex) {
        if (mc.world == null) return false;

        int[] bounds = area.layerBounds(layerIndex);
        int minX = Math.min(cfg.pos1.get().getX(), cfg.pos2.get().getX());
        int maxX = Math.max(cfg.pos1.get().getX(), cfg.pos2.get().getX());
        int minZ = Math.min(cfg.pos1.get().getZ(), cfg.pos2.get().getZ());
        int maxZ = Math.max(cfg.pos1.get().getZ(), cfg.pos2.get().getZ());
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int y = bounds[0]; y <= bounds[1]; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    pos.set(x, y, z);
                    BlockState state = mc.world.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (state.getHardness(mc.world, pos) < 0) continue;
                    Block block = state.getBlock();
                    if (cfg.listMode.get() == ListMode.Whitelist && !cfg.whitelist.get().contains(block)) continue;
                    if (cfg.listMode.get() == ListMode.Blacklist && cfg.blacklist.get().contains(block)) continue;
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Layers only ever advance downward, so once the last one is consumed the
     * module would stand forever even after the server regenerates the mine.
     * When there is nothing left to progress to, restart from the nearest
     * band that still has blocks and has not been written off; when there is no
     * such band at all, the mine is worked out and the miner stands down.
     */
    private void restartFromClosestLayer() {
        if (mc.player == null || !cfg.useArea.get() || !cfg.layerMining.get()) return;

        int bestLayer = closestLayerWithBlocks();
        if (bestLayer < 0) {
            exhaust();
            return;
        }
        // The cooldown stops rescan churn; it is deliberately checked AFTER the
        // write-off test, because exhaustion is a state to enter, not a rescan to
        // throttle — and entering it is what stops this being asked again at all.
        if (layerRestartCooldown > 0) return;
        if (bestLayer == area.currentLayerIndex()) return;

        layerRestartCooldown = 100;
        area.setCurrentLayerIndex(bestLayer);
        path.initialBlocksInRange = 0;
        onBandChanged();
        exclusions.clearWalk();
        selector.clearWalkTargetCache();
        scanner.rescan();
    }

    private void recalculateLayerIfNeeded() {
        if (mc.player == null || !cfg.useArea.get() || !cfg.layerMining.get()) return;

        int playerY = mc.player.getBlockPos().getY();
        int[] currentBounds = area.currentLayerBounds();
        if (currentBounds == null) return;

        int distanceToLayer;
        if (playerY < currentBounds[0]) distanceToLayer = currentBounds[0] - playerY;
        else if (playerY > currentBounds[1]) distanceToLayer = playerY - currentBounds[1];
        else distanceToLayer = 0;

        // Re-pick the layer as soon as the player is clearly off it (mine
        // reset teleports, falls): the old fixed threshold of 10 blocks left
        // shallow mines stuck on a buried stale layer with nothing workable.
        int tolerance = Math.max(4, cfg.layerHeight.get() + 2);

        // The mine's reset puts the player back on top of it, well above the band
        // being worked, and that is the one event that makes a written-off band worth
        // mining again. A fall is not a lift, so descending through the mine never
        // hands anything back. See LayerClearPolicy#liftedOffBand.
        if (LayerClearPolicy.liftedOffBand(playerY, currentBounds[1], tolerance)) {
            retired.clear();
            exhausted = false;
        }

        if (distanceToLayer > tolerance) {
            int bestLayer = startLayer();
            if (bestLayer != area.currentLayerIndex()) {
                area.setCurrentLayerIndex(bestLayer);
                path.initialBlocksInRange = 0;
                onBandChanged();
                exclusions.clearWalk();
                selector.clearWalkTargetCache();
                scanner.rescan();
            }
        }
    }

    private boolean tryNextLayer() {
        if (!cfg.useArea.get() || !cfg.layerMining.get()) return false;
        int nextLayer = area.currentLayerIndex() + 1;
        if (nextLayer < area.totalLayers()) {
            area.setCurrentLayerIndex(nextLayer);
            path.initialBlocksInRange = 0;
            onBandChanged();
            exclusions.clearWalk();
            selector.clearWalkTargetCache();
            return true;
        }
        return false;
    }
}
```

- [ ] **Step 2: Compile**

```bash
./gradlew compileJava -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Confirm nothing else called the removed private method**

The old private `closestLayerToPlayer()` is gone, replaced by `closestLayerWithBlocks()` / `nearestLayerByY()` / `startLayer()`. Verify no other file referenced it (it was private, so this should print nothing):

```bash
grep -rn "closestLayerToPlayer" src/main src/test
```

Expected: no output.

- [ ] **Step 4: Run the full test suite**

```bash
./gradlew test -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL, no failures.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/LayerPlanner.java
git commit -m "feat(superminer): leave a layer at the clear percent, and write it off"
```

---

### Task 4: The stand-down — `MinerStateMachine` and the wiring

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java` (imports, field block ~line 180, constructor ~line 198, `tick()` ~line 448)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (state machine construction, ~line 181)

**Interfaces:**
- Consumes: `LayerPlanner.exhausted()` from Task 3.
- Produces: `MinerStateMachine`'s constructor gains a final parameter `BooleanSupplier layersExhausted`, appended after `MinerDiagnostics diag`.

- [ ] **Step 1: Add the import**

In `MinerStateMachine.java`, beside the existing `java.util` imports at the top:

```java
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
```

- [ ] **Step 2: Add the field**

Directly after the `private final MinerDiagnostics diag;` declaration:

```java
    private final MinerDiagnostics diag;
    /** Whether the layer planner has written the whole mine off. @see LayerPlanner#exhausted */
    private final BooleanSupplier layersExhausted;
```

- [ ] **Step 3: Extend the constructor**

```java
    public MinerStateMachine(MinerSettings cfg, MiningArea area, BlockScanner scanner,
                             DescentGovernor descent, TargetSelector selector, HeadDriver head,
                             Walker walker, BreakDriver breaker, PathPilot path,
                             MinerDiagnostics diag, BooleanSupplier layersExhausted) {
        this.cfg = cfg;
        this.area = area;
        this.scanner = scanner;
        this.descent = descent;
        this.selector = selector;
        this.head = head;
        this.walker = walker;
        this.breaker = breaker;
        this.path = path;
        this.diag = diag;
        this.layersExhausted = layersExhausted;
    }
```

- [ ] **Step 4: Add the stand-down exit**

In `tick()`, immediately after the existing `// No blocks -> IDLE` block and before the crumb-stop comment block:

```java
        // No blocks -> IDLE
        if (scanner.blocks.isEmpty()) {
            if (state != MinerState.IDLE) setState(MinerState.IDLE);
            targetBlock = null;
            nextTarget = null;
            releaseCreepForward();
            return;
        }

        // The mine is worked out: every band is written off and there is none left
        // below to drop into. Stand still and wait for it to reset. Picking the last
        // three blocks off a written-off band is the slowest mining there is and the
        // most obvious tell there is — a player who has emptied a mine waits or
        // teleports, and waiting is the only one of those available. The layer planner
        // keeps running (SuperMiner ticks it before this) and hands the mine back on
        // its own the moment the reset lifts the player or the band refills.
        if (layersExhausted.getAsBoolean()) {
            if (state != MinerState.IDLE) setState(MinerState.IDLE);
            targetBlock = null;
            nextTarget = null;
            walker.releaseAllKeys();
            releaseCreepForward();
            diag.tick();
            return;
        }
```

- [ ] **Step 5: Wire it in `SuperMiner`**

In `SuperMiner.java`, the state machine field (~line 181). `layers` is declared above it and is therefore already constructed, so a method reference is safe here — unlike the lambdas the earlier fields need:

```java
    /** The IDLE/MINING/WALKING/RETURNING machine; see {@link MinerStateMachine}. */
    private final MinerStateMachine stateMachine = new MinerStateMachine(
        cfg, area, scanner, descent, selector, head, walker, breaker, path, diag,
        layers::exhausted);
```

- [ ] **Step 6: Compile and test**

```bash
./gradlew build -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL, all tests pass.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): stand down on a worked-out mine instead of scavenging"
```

---

### Task 5: Diagnostics — the `layer` token and the config line

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java` (field block ~line 48, constructor ~line 60, `logConfig()` ~line 163, `tick()`'s readout ~line 320)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (diagnostics construction, ~line 135)

**Interfaces:**
- Consumes: `LayerPlanner.statusToken()` from Task 3, `cfg.layerClearPercent` from Task 2.
- Produces: nothing other tasks depend on.

- [ ] **Step 1: Add the field and constructor parameter**

`java.util.function.Supplier` is already imported by this file. Beside the existing `layerTrekTicks` supplier field:

```java
    private final IntSupplier layerTrekTicks;
    /** The band readout, formatted by its owner. @see LayerPlanner#statusToken */
    private final Supplier<String> layerStatus;
```

```java
    public MinerDiagnostics(MinerSettings cfg, DescentGovernor descent, MinerExclusions exclusions,
                            Supplier<MinerState> state, IntSupplier layerTrekTicks,
                            Supplier<String> layerStatus) {
        this.cfg = cfg;
        this.descent = descent;
        this.exclusions = exclusions;
        this.state = state;
        this.layerTrekTicks = layerTrekTicks;
        this.layerStatus = layerStatus;
    }
```

(If the existing field declaration for `layerTrekTicks` sits elsewhere in the field block, leave it where it is and simply add `layerStatus` next to it.)

- [ ] **Step 2: Put the threshold in `[SM cfg]`**

In `logConfig()`, extend the area group of the format string and add the argument in the matching position — the format is positional, so the new argument must land immediately after `cfg.topToBottom.get()`:

```java
        String line = String.format(
            "[SM cfg] mode %s | area %s (layer %s h%d t2b %s clear %d%%) | range %.1f near %.1f | "
                + "maxDepth %d dwell %d | rotate %s pitch %.0f..%.0f | "
                + "path %s autoWalk %s jump %s sprint %s | pauseWhileMoving %s creep %s sneak %s | "
                + "list %s (wl %d bl %d) | onlyPickaxe %s | returnToArea %s",
            cfg.mineMode.get(), cfg.useArea.get(), cfg.layerMining.get(), cfg.layerHeight.get(),
            cfg.topToBottom.get(), cfg.layerClearPercent.get(), cfg.range.get(), cfg.nearMassGate(),
            cfg.maxDescentDepth.get(), cfg.layerDwellTicks.get(),
```

Leave the rest of the argument list untouched.

- [ ] **Step 3: Add the `layer` token to the per-second line**

In `tick()`, directly after the `dwellStr` block:

```java
        // Band readout: index/total, how much of the band is gone against the
        // threshold that would let it go, and how many bands have been written off.
        // "wait" is the one that matters most in a silent log — it separates a miner
        // deliberately idle at a worked-out mine from a wedged one.
        String layerStr = layerStatus.get();
```

Then extend the printed line — the token goes after `dwell %s`, and its argument after `dwellStr`:

```java
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "stall %d | state M%d W%d I%d flips %d | fwd %d%% front %d%% reseed %d depth %s "
                + "| dwell %s | layer %s | cand~%.1f | stuck %d/%d | latch %d xtgt %d "
                + "| blk %s | wpr %d trek %d | wlk %s | froze %d | why %s | pin %s | hop %s | fs %s",
            elapsed / 1000.0, bps, brokeDown, brokeFlat, easesPerBlock,
            snaps, transitions,
            stallTicks, miningTicks, walkingTicks, idleTicks,
            stateFlips, fwdPct, frontPct, reseeds, depthStr, dwellStr, layerStr,
            avgCand, stuckExcluded, exclusions.stuckSize(), latchTicks,
            noBlockTargetTicks, blkStr, walkPastReachable, layerTrekTicks.getAsInt(), wlkStr,
            walkFrozenTicks, gateStr, pinStr, hopStr, failsafeToken);
```

- [ ] **Step 4: Wire it in `SuperMiner`**

`diag` is constructed *before* `layers`, so this one must stay a lambda — a method reference would dereference a null field at construction time:

```java
    /** The per-second throughput/stall readout and its counters. @see MinerDiagnostics */
    final MinerDiagnostics diag = new MinerDiagnostics(cfg, descent, exclusions,
        () -> this.stateMachine.state(), () -> this.layers.layerTrekTicks(),
        () -> this.layers.statusToken());
```

- [ ] **Step 5: Build and test**

```bash
./gradlew build -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL, all tests pass.

- [ ] **Step 6: Verify the format string by eye**

`String.format` positional mistakes only fail at runtime. Count the conversions and the arguments in the two strings just edited and confirm they match:

```bash
grep -n "SM cfg\|SM diag" src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java
```

Confirm `[SM cfg]` has 25 conversions for 25 arguments (`%%` is not one), and `[SM diag]` has one more `%s` than before with `layerStr` in the matching slot.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): the layer diag token"
```

---

## In-game verification (the operator runs this)

Unit tests cover the arithmetic; everything else is Minecraft-coupled and has to be seen. With `diagnostics` on, in a layered area:

1. **The threshold fires.** `layer` climbs past the configured percent and the band index advances shortly after — not at 100%.
2. **The tail is gone.** No long WALKING runs at 0 BPS across the mine chasing single blocks at the end of a band (`wpr`/`trek` stay low near a band change).
3. **It never turns round.** The band index only ever increases until a reset; `ret` grows with it.
4. **The bottom.** On reaching the last band, the readout goes to `layer <n>/<n> wait`, the body stands still, no keys, no head movement.
5. **The reset wakes it.** When the mine resets and lifts the player, mining resumes by itself within a second or two and `ret` returns to 0.

---

## Implementation notes (2026-08-04, after the fact)

Two defects surfaced while writing Task 3 and were fixed there rather than shipped. The
spec was amended to match; this plan's Task 3 text describes the version that was replaced.

1. **The upward search at the bottom is always useless, so it is gone.**
   `restartFromClosestLayer` looked for the nearest non-retired band with blocks once the
   descent ran out. By construction the only candidates are bands ABOVE the miner — the
   index has already walked every band below the one it started on — and it cannot climb.
   The result was seconds of walking under an unreachable mass until the trek watchdog
   wrote that band off too. `retireAndAdvance` now exhausts immediately when there is no
   band below, and `restartFromClosestLayer` and its cooldown were deleted.
2. **A write-off outlived its mode.** `exhausted` was cleared only by a module reset, a
   lift or a regeneration — and `tick()` is not called at all while layer mining is off, so
   toggling the setting off and back on left the body standing. `LayerPlanner.onModeOff()`,
   called from `SuperMiner.onTick`'s else branch, drops the write-offs on those ticks.
