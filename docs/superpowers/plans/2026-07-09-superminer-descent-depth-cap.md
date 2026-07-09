# SuperMiner Descent Depth Cap Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Stop free-Sweep SuperMiner from boring to the mined-out bottom of a reset-mine and stalling; cap descent to a top band of `D` layers so it strip-mines the top, stays at high BPS, and lets the mine's reset teleport it back up.

**Architecture:** One pure policy (`DescentDepthPolicy`) decides "am I too deep to descend?" from the player's feet-Y, a tracked mine-top Y, the depth setting, and whether the allowed band still has mineable mass. `SuperMiner.computeDescendNow()` consults it and refuses to descend when capped; the existing top-down block selectors then mine the walls/upper mass (widening the band) with no new mining code. The obsolete ladder-ascent feature is removed entirely.

**Tech Stack:** Java 17 source, Fabric/Meteor addon, JUnit 5 tests, Gradle wrapper, Lombok.

## Global Constraints

- **Build/test with JDK 21**, not the default JDK 25 (JDK 25 breaks Lombok). Prefix Gradle commands with:
  `JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home`
- Target file for all SuperMiner edits: `src/main/java/ru/smole/addon/feature/SuperMiner.java`.
- New policy + tests live under `ru/smole/addon/feature/superminer/` (main) and the mirrored path under `src/test/...`, matching the existing policy-class + `*PolicyTest` convention.
- The depth cap is **free-Sweep only** (`mineMode == Sweep && !useArea`). Area mode (`useArea == true`) must remain byte-for-byte unaffected — this is exactly the boundary the reverted 2026-07-09 `descend-nearby-radius` attempt violated.
- Do not introduce new dependencies. Follow the file's existing setting-builder, `switch`-expression, and diagnostics idioms.

---

## Task 1: Remove the ladder-ascent feature entirely

Delete the whole Sweep ladder-ascent subsystem (classes, `CLIMBING` state, driver, settings, fields, constants, diag) so the codebase is clean before adding the depth cap. This is a mechanical removal verified by a clean build + a grep that finds no residue.

**Files:**
- Delete: `src/main/java/ru/smole/addon/feature/superminer/LadderAscentPolicy.java`
- Delete: `src/main/java/ru/smole/addon/feature/superminer/LadderColumnScan.java`
- Delete: `src/main/java/ru/smole/addon/feature/superminer/LadderDismountPolicy.java`
- Delete: `src/test/java/ru/smole/addon/feature/superminer/LadderAscentPolicyTest.java`
- Delete: `src/test/java/ru/smole/addon/feature/superminer/LadderColumnScanTest.java`
- Delete: `src/test/java/ru/smole/addon/feature/superminer/LadderDismountPolicyTest.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (many small removals below)
- Modify: `docs/superpowers/specs/2026-07-08-superminer-ladder-ascent-design.md` (mark superseded)

**Interfaces:**
- Consumes: nothing.
- Produces: a `SuperMiner` with no `CLIMBING` state, no ascent methods/fields/settings, and a diagnostics line whose state split is `M%d W%d I%d` (no `C`) and whose trailer is `... reseed %d | cand~...` (no `asc`). Task 3 extends this same diag line.

- [ ] **Step 1: Delete the six ascent source/test files**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon
git rm src/main/java/ru/smole/addon/feature/superminer/LadderAscentPolicy.java \
       src/main/java/ru/smole/addon/feature/superminer/LadderColumnScan.java \
       src/main/java/ru/smole/addon/feature/superminer/LadderDismountPolicy.java \
       src/test/java/ru/smole/addon/feature/superminer/LadderAscentPolicyTest.java \
       src/test/java/ru/smole/addon/feature/superminer/LadderColumnScanTest.java \
       src/test/java/ru/smole/addon/feature/superminer/LadderDismountPolicyTest.java
```

- [ ] **Step 2: Remove the three ascent imports** (SuperMiner.java, near line 59)

Delete these three lines:

```java
import ru.smole.addon.feature.superminer.LadderAscentPolicy;
import ru.smole.addon.feature.superminer.LadderColumnScan;
import ru.smole.addon.feature.superminer.LadderDismountPolicy;
```

- [ ] **Step 3: Remove the `CLIMBING` enum constant** (near line 92)

In the `MinerState` enum, delete the `CLIMBING` line and fix the trailing comma so it reads:

```java
    private enum MinerState {
        IDLE,       // No blocks to mine
        MINING,     // Actively breaking a target block
        WALKING,    // Moving to a block via pathfinder or simple movement
        RETURNING   // Walking back to mining area
    }
```

- [ ] **Step 4: Remove the ascent constants block** (near lines 179-190)

Delete the comment banner and all eight constants:

```java
    // Sweep ladder ascent (LadderAscentPolicy / LadderColumnScan /
    // LadderDismountPolicy; docs/superpowers/specs/2026-07-08-superminer-ladder-ascent-design.md):
    // ...
    private static final int ASCENT_STARVE_TICKS = 50;
    private static final int ASCENT_MINE_DECAY = 2;
    private static final int ASCENT_COOLDOWN_TICKS = 300;
    private static final int ASCENT_RESEARCH_COOLDOWN = 100;
    private static final int LADDER_SEARCH_RADIUS = 24;
    private static final int LADDER_SCAN_DOWN = 4;
    private static final int LADDER_SCAN_UP = 8;
    private static final int LADDER_EXCLUSION_TTL = 600;
```

(Delete the whole contiguous comment-plus-constants region; the surrounding constants are unrelated and stay.)

- [ ] **Step 5: Remove the two ascent diag counter fields** (near lines 881-882)

```java
    private int diagWinClimbTicks = 0;       // ticks spent in CLIMBING this window
    private int diagWinAscents = 0;          // ladder ascents triggered this window
```

- [ ] **Step 6: Remove the ascent runtime + climb fields** (near lines 983-995)

Delete the comment and fields:

```java
    // Sweep ladder ascent runtime state (see tickAscent). ascentColumn != null
    // means an ascent is in flight: approaching the base while state==WALKING,
    // riding up while state==CLIMBING.
    private WalkTargetExclusions ladderExclusions = new WalkTargetExclusions(LADDER_EXCLUSION_TTL);
    private LadderColumnScan.Column ascentColumn = null;
    private BlockPos ascentBase = null;
    private BlockPos ascentApproach = null;
    private int ascentStarvedTicks = 0;
    private int ascentCooldown = 0;
    private int ladderResearchCooldown = 0;
    private double climbMaxY = -Double.MAX_VALUE;
    private int climbNoProgressTicks = 0;
    private BlockPos dismountTarget = null;   // floor cell chosen to step off onto
```

- [ ] **Step 7: Remove the two ascent settings** (near lines 560-575)

Delete both setting blocks in full — `climb-ladders`:

```java
    private final Setting<Boolean> climbLadders = sgPathfinder.add(new BoolSetting.Builder()
        .name("climb-ladders")
        .description("When the area is mined out, walk to the nearest ladder and climb up until minable blocks appear. Sweep mode without a fixed area only.")
        .defaultValue(true)
        .build()
    );
```

and `ascend-min-blocks` (the full builder for `.name("ascend-min-blocks")`). Leave the `allowJump` setting immediately above them intact.

- [ ] **Step 8: Remove `resetAscent()` and its call sites**

Delete the whole method (near lines 1183-1192):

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

In `onActivate()` delete these lines (near 1109-1112):

```java
        ladderExclusions = new WalkTargetExclusions(LADDER_EXCLUSION_TTL);
        resetAscent();
        ascentCooldown = 0;
        ladderResearchCooldown = 0;
```

In `onDeactivate()` delete the `resetAscent();` call (near 1151).

- [ ] **Step 9: Remove ascent bookkeeping from `onActivate()` diag reset** (near line 1065)

Change:

```java
        diagWinMiningTicks = diagWinWalkingTicks = diagWinIdleTicks = 0;
        diagWinClimbTicks = diagWinAscents = 0;
        diagWinStateFlips = diagWinStallTicks = diagWinTransitions = diagWinSnaps = 0;
```

to (drop the middle line):

```java
        diagWinMiningTicks = diagWinWalkingTicks = diagWinIdleTicks = 0;
        diagWinStateFlips = diagWinStallTicks = diagWinTransitions = diagWinSnaps = 0;
```

- [ ] **Step 10: Remove all `case CLIMBING` switch arms**

In the state-label switch (near line 1040) delete `case CLIMBING -> "Climb";`.

In `exitState` (near line 1236) delete `case CLIMBING -> releaseAllKeys();`.

In `enterState` (near lines 1278-1282) delete the arm:

```java
            case CLIMBING -> {
                climbMaxY = -Double.MAX_VALUE;
                climbNoProgressTicks = 0;
                dismountTarget = null;
            }
```

In the main state dispatch (near line 1485) delete:

```java
            case CLIMBING -> tickClimbing(); // normally unreachable: tickAscent owns CLIMBING ticks
```

In `diagTick` (near line 1514) delete `case CLIMBING -> diagWinClimbTicks++;`.

- [ ] **Step 11: Remove ascent decrements + `tickAscent()` call in `onTick`**

Near lines 1418-1420 delete:

```java
        ladderExclusions.tick();
        if (ascentCooldown > 0) ascentCooldown--;
        if (ladderResearchCooldown > 0) ladderResearchCooldown--;
```

Near lines 1439-1448 delete the comment and the whole `tickAscent()` block:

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

- [ ] **Step 12: Update the diagnostics format string** (in `diagTick`, near lines 1529-1539)

Replace the `ChatUtils.info(...)` call and the window-reset block. Old:

```java
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "stall %d | state M%d W%d C%d I%d flips %d | fwd %d%% front %d%% reseed %d asc %d | cand~%.1f | stuck %d/%d",
            elapsed / 1000.0, bps, diagWinBrokeDown, diagWinBrokeFlat, easesPerBlock,
            diagWinSnaps, diagWinTransitions,
            diagWinStallTicks, diagWinMiningTicks, diagWinWalkingTicks, diagWinClimbTicks, diagWinIdleTicks,
            diagWinStateFlips, fwdPct, frontPct, diagWinReseeds, diagWinAscents, avgCand, diagWinStuckExcluded, stuckBlocks.size());

        diagWinStartMs = now;
        diagWinBrokeDown = diagWinBrokeFlat = 0;
        diagWinMiningTicks = diagWinWalkingTicks = diagWinIdleTicks = 0;
        diagWinClimbTicks = diagWinAscents = 0;
        diagWinStateFlips = diagWinStallTicks = diagWinTransitions = diagWinSnaps = 0;
```

New (drop the `C%d` column + `asc %d` and their args; drop the climb/ascent reset line):

```java
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "stall %d | state M%d W%d I%d flips %d | fwd %d%% front %d%% reseed %d | cand~%.1f | stuck %d/%d",
            elapsed / 1000.0, bps, diagWinBrokeDown, diagWinBrokeFlat, easesPerBlock,
            diagWinSnaps, diagWinTransitions,
            diagWinStallTicks, diagWinMiningTicks, diagWinWalkingTicks, diagWinIdleTicks,
            diagWinStateFlips, fwdPct, frontPct, diagWinReseeds, avgCand, diagWinStuckExcluded, stuckBlocks.size());

        diagWinStartMs = now;
        diagWinBrokeDown = diagWinBrokeFlat = 0;
        diagWinMiningTicks = diagWinWalkingTicks = diagWinIdleTicks = 0;
        diagWinStateFlips = diagWinStallTicks = diagWinTransitions = diagWinSnaps = 0;
```

- [ ] **Step 13: Delete the entire "Sweep Ladder Ascent" method section** (near lines 2793-3107)

Delete from the banner comment:

```java
    // =========================================================================
    // Sweep Ladder Ascent (see the 2026-07-08 ladder-ascent design)
    // =========================================================================
```

through the end of `abortAscent(...)` — i.e., all of: `tickAscent`, `findLadderColumn`, `beginAscent`, `tickAscentApproach`, `tickClimbing`, `climbMassNearby`, `standableExit`, `climbYaw`, `dirYaw`, `finishAscent`, `abortAscent`. Stop **before** the next banner:

```java
    // =========================================================================
    //  ... (tickReturning section) ...
```

Leave `tickReturning()` and everything after it intact.

- [ ] **Step 14: Verify no ascent residue remains**

Run:

```bash
grep -rniE "ascent|climb|ladder" src/main/java/ru/smole/addon/feature/SuperMiner.java
```

Expected: **no output**. Any match is a straggler (field, comment, or call) — delete it. Then:

```bash
grep -rn "Ladder" src/main/java/ru/smole/addon/feature/superminer/ src/test/java/ru/smole/addon/feature/superminer/
```

Expected: **no output** (all ladder classes/tests deleted).

- [ ] **Step 15: Build + test to confirm the removal compiles clean**

Run:

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home ./gradlew build
```

Expected: `BUILD SUCCESSFUL`, all remaining tests pass, no unresolved-symbol errors.

- [ ] **Step 16: Mark the old ascent spec superseded**

At the top of `docs/superpowers/specs/2026-07-08-superminer-ladder-ascent-design.md`, add a line directly under the title:

```markdown
> **SUPERSEDED (2026-07-09):** the ladder-ascent feature was removed. See
> `docs/superpowers/specs/2026-07-09-superminer-descent-depth-cap-design.md`.
```

- [ ] **Step 17: Commit**

```bash
git add -A
git commit -m "refactor(superminer): remove Sweep ladder-ascent feature

Non-human behaviour and superseded by the descent depth cap. Drops the
CLIMBING state, ladder policies/scan, ascent driver, climb-ladders /
ascend-min-blocks settings, and the asc/C diagnostics fields."
```

---

## Task 2: Add `DescentDepthPolicy` (pure decision + tests)

A tiny pure class that decides whether descent is capped, unit-tested in isolation — mirrors the existing `DigDownPolicy` / `LayerDescentPolicy` pattern.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/DescentDepthPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/DescentDepthPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `static boolean DescentDepthPolicy.capped(int feetY, int cycleTopY, int maxDepth, boolean bandHasMass)` — `true` means "refuse to descend this tick." Task 3 calls this from `computeDescendNow`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/DescentDepthPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DescentDepthPolicyTest {

    // Mine top at Y=100, D=5 -> cap Y = 95: descent blocked once feet reach Y<=95.

    @Test
    void disabled_when_max_depth_is_zero() {
        // 0 = feature off: never capped, whatever the depth.
        assertFalse(DescentDepthPolicy.capped(10, 100, 0, true));
    }

    @Test
    void not_capped_while_within_the_band() {
        // Feet at Y=97, three below the top: still in the allowed band, descend freely.
        assertFalse(DescentDepthPolicy.capped(97, 100, 5, true));
    }

    @Test
    void not_capped_one_layer_above_the_cap() {
        // Feet at Y=96 (> cap 95): still allowed to drop to the cap layer.
        assertFalse(DescentDepthPolicy.capped(96, 100, 5, true));
    }

    @Test
    void capped_at_the_cap_layer_when_band_has_mass() {
        // Feet at Y=95 (== cap) with work still above: refuse to go deeper.
        assertTrue(DescentDepthPolicy.capped(95, 100, 5, true));
    }

    @Test
    void capped_below_the_cap_when_band_has_mass() {
        // Feet at Y=90 (already below cap, e.g. escape valve let it down earlier)
        // with band mass above: keep it working the band, not deeper.
        assertTrue(DescentDepthPolicy.capped(90, 100, 5, true));
    }

    @Test
    void escape_valve_when_band_is_empty() {
        // At/below the cap but the allowed band has NO mineable mass left in range:
        // ignore the cap and allow descent rather than lock up.
        assertFalse(DescentDepthPolicy.capped(95, 100, 5, false));
        assertFalse(DescentDepthPolicy.capped(90, 100, 5, false));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run:

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home \
  ./gradlew test --tests "*DescentDepthPolicyTest"
```

Expected: FAIL — compilation error, `DescentDepthPolicy` does not exist.

- [ ] **Step 3: Write the minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/DescentDepthPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Whether free-Sweep descent should be <em>refused</em> right now because the
 * miner has reached the bottom of its allowed top band.
 *
 * <p>A reset-mine regenerates after N blocks are mined and teleports the player
 * back to the top, so the miner never needs to reach the true bottom — boring
 * straight down only strands the wide upper layers and drops it into a
 * ~1&nbsp;BPS nibble-trek at a worked-out bottom. Capping descent to a band of
 * {@code maxDepth} layers below the tracked mine top keeps it in dense mass at
 * full speed; the reset then cycles it back up on its own.
 *
 * <p>The cap yields (allows descent) when the band above the cap is genuinely
 * out of mineable mass in range ({@code bandHasMass == false}) — a starvation
 * escape valve so a too-small {@code maxDepth} degrades gracefully to the old
 * behaviour instead of locking up.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class DescentDepthPolicy {

    private DescentDepthPolicy() {}

    /**
     * @param feetY       the player's current feet Y
     * @param cycleTopY   tracked top of the current mine (max feet-Y seen this cycle)
     * @param maxDepth    layers below the top the miner may dig; {@code <= 0} disables the cap
     * @param bandHasMass whether any mineable block remains above the cap Y within scan range
     * @return {@code true} to refuse descending this tick
     */
    public static boolean capped(int feetY, int cycleTopY, int maxDepth, boolean bandHasMass) {
        if (maxDepth <= 0) return false;               // feature off
        if (feetY > cycleTopY - maxDepth) return false; // still within the allowed band
        return bandHasMass;                             // at/below cap: hold only if work remains
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run:

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home \
  ./gradlew test --tests "*DescentDepthPolicyTest"
```

Expected: PASS (6 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/DescentDepthPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/DescentDepthPolicyTest.java
git commit -m "feat(superminer): DescentDepthPolicy — cap descent to a top band

Pure policy: refuse descent once feet reach maxDepth layers below the tracked
mine top, with a starvation escape valve when the band is out of mass."
```

---

## Task 3: Wire the depth cap into SuperMiner

Track the mine top, add the `max-descent-depth` setting, gate `computeDescendNow()` on `DescentDepthPolicy`, and surface a `depth d/D` diagnostics field for tuning.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: `DescentDepthPolicy.capped(int, int, int, boolean)` from Task 2.
- Produces: no external API; behaviour change + a `depth %d/%d` diag field replacing the removed `asc`.

- [ ] **Step 1: Add the `cycleTopY` field**

Add near the other runtime state fields (e.g. just after the removed ascent fields' former location, alongside `descendNowValid`):

```java
    // Free-Sweep descent depth cap (see DescentDepthPolicy /
    // docs/superpowers/specs/2026-07-09-superminer-descent-depth-cap-design.md):
    // the top of the current mine = the highest feet-Y seen this cycle. A mine
    // reset teleports the player to the top, which raises feet-Y, so max() re-
    // anchors this to the mine top automatically (free-Sweep has no reset event).
    private int cycleTopY = Integer.MIN_VALUE;
```

- [ ] **Step 2: Initialise `cycleTopY` on activation**

In `onActivate()`, next to `descendNowValid = false;`, add:

```java
        cycleTopY = mc.player != null ? mc.player.getBlockPos().getY() : Integer.MIN_VALUE;
```

- [ ] **Step 3: Track the mine top each tick**

In `onTick(...)`, right after the three per-tick memo invalidations:

```java
        walkTargetTickValid = false;
        descendNowValid = false;
        stuckOverrideValid = false;
```

add:

```java
        int feetYNow = mc.player.getBlockPos().getY();
        if (cycleTopY == Integer.MIN_VALUE || feetYNow > cycleTopY) cycleTopY = feetYNow;
```

(`mc.player` is guaranteed non-null here by the guard at the top of `onTick`.)

- [ ] **Step 4: Add the `max-descent-depth` setting**

In the `sgPathfinder` group, immediately after the `allowJump` setting's closing `);` (where `climb-ladders` used to be), add:

```java
    private final Setting<Integer> maxDescentDepth = sgPathfinder.add(new IntSetting.Builder()
        .name("max-descent-depth")
        .description("How many layers below the TOP of the mine the bot may dig before descent is blocked. It then strip-mines the top band and lets the mine's reset teleport it back up, instead of boring to the bottom and stalling at ~1 BPS. If the band runs out of blocks in range it descends anyway (no lock-up). 0 disables the cap (legacy descent). Sweep mode, no fixed area.")
        .defaultValue(5)
        .min(0).max(64).sliderRange(0, 32)
        .visible(() -> mineMode.get() == MineMode.Sweep && !useArea.get())
        .build()
    );
```

- [ ] **Step 5: Add the `bandHasMass` helper**

Add near `computeDescendNow` (e.g. directly above it):

```java
    /** Any still-mineable in-list block above the cap Y — the escape-valve input
     *  for the descent depth cap. blocksToMine is the current scan set; early-out
     *  on the first qualifying block. */
    private boolean bandHasMass(int capY) {
        for (BlockPos pos : blocksToMine) {
            if (pos.getY() > capY) return true;
        }
        return false;
    }
```

- [ ] **Step 6: Gate `computeDescendNow()` on the depth cap**

In `computeDescendNow()`, immediately after:

```java
        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();
```

insert:

```java
        // Depth cap (free-Sweep top-band strip-mining): refuse to dig below the
        // allowed band while it still has workable mass above the cap. The
        // existing top-down selectors then mine the walls/upper mass instead of
        // the floor, so no extra mining code is needed. Escape valve: an empty
        // band lets descent proceed rather than lock up. See DescentDepthPolicy.
        if (!useArea.get() && maxDescentDepth.get() > 0) {
            int capY = cycleTopY - maxDescentDepth.get();
            if (DescentDepthPolicy.capped(playerPos.getY(), cycleTopY, maxDescentDepth.get(),
                    bandHasMass(capY))) {
                return false;
            }
        }
```

- [ ] **Step 7: Add the `depth d/D` diagnostics field**

In `diagTick`, change the format string produced in Task 1 from:

```java
                + "stall %d | state M%d W%d I%d flips %d | fwd %d%% front %d%% reseed %d | cand~%.1f | stuck %d/%d",
```

to:

```java
                + "stall %d | state M%d W%d I%d flips %d | fwd %d%% front %d%% reseed %d depth %d/%d | cand~%.1f | stuck %d/%d",
```

and change the argument list tail from:

```java
            diagWinStateFlips, fwdPct, frontPct, diagWinReseeds, avgCand, diagWinStuckExcluded, stuckBlocks.size());
```

to:

```java
            diagWinStateFlips, fwdPct, frontPct, diagWinReseeds,
            (cycleTopY == Integer.MIN_VALUE || mc.player == null) ? 0 : cycleTopY - mc.player.getBlockPos().getY(),
            maxDescentDepth.get(),
            avgCand, diagWinStuckExcluded, stuckBlocks.size());
```

(`depth d/D`: `d` = layers currently below the mine top, `D` = the setting.)

- [ ] **Step 8: Build + full test suite**

Run:

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home ./gradlew build
```

Expected: `BUILD SUCCESSFUL`, all tests pass (incl. `DescentDepthPolicyTest`), no warnings about unresolved symbols.

- [ ] **Step 9: Sanity-check the wiring by reading the diff**

Run:

```bash
git --no-pager diff src/main/java/ru/smole/addon/feature/SuperMiner.java
```

Confirm: `cycleTopY` is declared once, set in `onActivate`, updated each tick; `maxDescentDepth` is added once and visible only for `Sweep && !useArea`; `computeDescendNow` calls `DescentDepthPolicy.capped(...)` guarded by `!useArea.get()`; the diag line has `depth %d/%d` and no `asc`/`C`.

- [ ] **Step 10: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): depth-cap free-Sweep descent to a top band

Track the mine top (cycleTopY), add max-descent-depth (default 5, Sweep+free
only), and refuse descent past the band in computeDescendNow via
DescentDepthPolicy. Stops the bore-to-bottom stall; the reset cycles the bot
back up. Diag gains depth d/D."
```

---

## Post-implementation: in-game verification (manual, by the user)

Not a code step — flag to the user after the build is green:

- In a reset-mine, free-Sweep, `max-descent-depth = 5`: confirm the bot stays within ~5 layers of the top, keeps a dense front (BPS near vanilla ceiling), never drops into the ~1 BPS nibble-trek / head-bob, and cycles cleanly through resets (teleport to top → resumes).
- Watch the `depth d/D` diag: `d` should hover at/under `D`, not climb far past it.
- If the top band exhausts before a reset (bot descends anyway via the escape valve), raise `max-descent-depth`.

---

## Self-Review

**Spec coverage:**
- §4.1 mine-top anchor → Task 3 Steps 1-3. ✓
- §4.2 setting → Task 3 Step 4. ✓
- §4.3 gate + pure policy → Task 2 (policy+tests) + Task 3 Steps 5-6. ✓
- §4.4 escape valve (`bandHasMass`) → Task 2 (escape tests) + Task 3 Step 5. ✓
- §5 diagnostics `depth d/D` → Task 1 Step 12 (drop `asc`) + Task 3 Step 7 (add `depth`). ✓
- §6 remove ladder-ascent → Task 1 (all sub-steps) + old-spec supersede (Step 16). ✓
- §7 testing → Task 2 tests + Task 1 Step 15 / Task 3 Step 8 build; in-game section. ✓
- §8/§9 risks/files → covered by task scoping (`!useArea` guard) + file lists. ✓

**Placeholder scan:** No TBD/TODO; every code step shows exact code and every command shows expected output. ✓

**Type consistency:** `DescentDepthPolicy.capped(int feetY, int cycleTopY, int maxDepth, boolean bandHasMass)` is defined identically in Task 2 Step 3 and called with the same arg order/types in Task 3 Step 6. `cycleTopY` (int), `maxDescentDepth` (`Setting<Integer>`, read via `.get()`), and `bandHasMass(int)` are named identically across Task 3 steps. Diag format tokens and argument counts match between Task 1 Step 12 (baseline) and Task 3 Step 7 (adds `depth %d/%d` + two args). ✓
