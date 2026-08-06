# SuperMiner Occluder Breakthrough Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When every wanted block in reach is hidden behind another block, break the
block in the way instead of walking off — capped at three such blocks per dead end.

**Architecture:** A new pure policy owns the budget. `BlockScanner` gains a probe that
reports *which* block the eye-ray stopped in (it already computes this and throws it
away). `TargetSelector` resolves at most one "door" per dead-end tick, memoized, and
injects it as the single synthetic aim candidate so the existing sweep, head drive and
creep work unchanged. The break gate and the break watch learn to recognise the
committed door — the watch especially, or the budget never decrements.

**Tech Stack:** Java 17 source level, Fabric/Meteor addon, JUnit 5. Build with **JDK 21**
(JDK 25 breaks Lombok annotation processing).

## Global Constraints

- Build and test command: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
- Pure policy classes live in `ru.smole.addon.feature.superminer`, take no Minecraft
  types, have a private constructor, and carry a class javadoc explaining *why they
  exist*, not what they do. Follow `ApproachCommitPolicy` exactly.
- Runtime classes that touch Minecraft live in `ru.smole.addon.feature.superminer.runtime`.
- Tests mirror the main package under `src/test/java`, method names are
  `lower_snake_case` sentences, and each test's comment says which field report or
  diagnostic reading it encodes.
- **No new user-facing settings.** The 2026-08-03 pass collapsed 39 knobs into constants.
- The door budget is `3`. It refills only on a genuine break, on module reset, and on
  relocation.
- The vertical brakes (`FloorScopePolicy`, `StepDownPolicy`), the ascent carve step and
  the area box are **never** overridden. Only the list filter and the scan band are.

---

### Task 1: `BreakthroughPolicy` — the budget

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/BreakthroughPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/BreakthroughPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `BreakthroughPolicy.DOOR_BUDGET` (`int`, value 3),
  `BreakthroughPolicy.mayOpen(boolean deadEnd, int doorsOpened) -> boolean`,
  `BreakthroughPolicy.afterDoorBroke(int doorsOpened) -> int`,
  `BreakthroughPolicy.afterGenuineBreak() -> int`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/BreakthroughPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BreakthroughPolicyTest {

    // ---- the rule the field report asked for ---------------------------------

    @Test
    void a_dead_end_with_budget_may_open_a_door() {
        // «он скипает блок который ему мешает и не ломает» — the whole point.
        assertTrue(BreakthroughPolicy.mayOpen(true, 0));
    }

    @Test
    void an_ordinary_tick_never_opens_a_door() {
        // Agreed scope: the breakthrough lives ONLY in a dead end. With work in
        // reach the miner must behave exactly as it did before this feature.
        assertFalse(BreakthroughPolicy.mayOpen(false, 0));
        assertFalse(BreakthroughPolicy.mayOpen(false, BreakthroughPolicy.DOOR_BUDGET - 1));
    }

    // ---- the cap that makes this safe to ship unconditionally -----------------

    @Test
    void the_budget_is_three_doors() {
        assertEquals(3, BreakthroughPolicy.DOOR_BUDGET);
    }

    @Test
    void a_spent_budget_stops_the_breakthrough() {
        assertTrue(BreakthroughPolicy.mayOpen(true, BreakthroughPolicy.DOOR_BUDGET - 1));
        assertFalse(BreakthroughPolicy.mayOpen(true, BreakthroughPolicy.DOOR_BUDGET));
    }

    @Test
    void three_doors_and_no_ore_ends_the_episode() {
        // Punch, punch, punch, find nothing — walk away like before. This is the
        // sequence that guarantees a tunnel longer than three blocks is impossible.
        int opened = 0;
        for (int i = 0; i < BreakthroughPolicy.DOOR_BUDGET; i++) {
            assertTrue(BreakthroughPolicy.mayOpen(true, opened));
            opened = BreakthroughPolicy.afterDoorBroke(opened);
        }
        assertFalse(BreakthroughPolicy.mayOpen(true, opened));
    }

    // ---- refill: a door is not progress, ore is -------------------------------

    @Test
    void a_broken_door_never_refills_the_budget() {
        // The single rule that replaces a cooldown timer. If a door refilled, the
        // miner would tunnel forever one door at a time.
        int opened = BreakthroughPolicy.afterDoorBroke(0);
        assertEquals(1, opened);
        assertEquals(2, BreakthroughPolicy.afterDoorBroke(opened));
    }

    @Test
    void a_genuine_break_refills_the_budget() {
        // Punched through to the ore and broke it: the episode succeeded, so the
        // next pocket gets its own three doors.
        assertEquals(0, BreakthroughPolicy.afterGenuineBreak());
        assertTrue(BreakthroughPolicy.mayOpen(true, BreakthroughPolicy.afterGenuineBreak()));
    }

    @Test
    void the_counter_never_runs_past_the_budget() {
        // afterDoorBroke is called from a per-tick break watch; a duplicate call must
        // not push the counter somewhere mayOpen's comparison stops describing.
        int opened = BreakthroughPolicy.DOOR_BUDGET;
        assertEquals(BreakthroughPolicy.DOOR_BUDGET, BreakthroughPolicy.afterDoorBroke(opened));
    }
}
```

- [ ] **Step 2: Run the test and verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*BreakthroughPolicyTest*"`

Expected: compilation failure — `cannot find symbol: class BreakthroughPolicy`.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/BreakthroughPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * How many blocks the miner may break purely to get at something it does want.
 *
 * <p>{@code BlockScanner.findVisibleAimPoint} refuses any block whose eye-ray stops
 * in a different block, and refuses it for a good reason: aiming at a ghost would
 * break the wall instead of the target. But nothing ever followed up on the
 * refusal. The block in the way became a target only by coincidence — when it
 * happened to pass the list filter, the scan band and the vertical brakes on its own
 * — and when it did not, two things were true at once: no selector ever nominated
 * it, and the break gate would have let the attack key up on it anyway
 * ({@code releaseForWhitelist}). A pocket of wanted mass behind one unwanted block
 * was a permanent dead end, and the sweep re-nominated elsewhere forever.
 *
 * <p>So the block in the way gets a name — a <b>door</b> — and a budget. The budget
 * is the whole safety mechanism, and it is deliberately not a timer:
 *
 * <ul>
 *   <li>a door may only be opened when the ordinary candidate set is <em>empty</em>,
 *       so ordinary mining is bit-for-bit unchanged;</li>
 *   <li>each door actually broken costs one of {@link #DOOR_BUDGET};</li>
 *   <li>the budget refills <em>only</em> on a genuine break — a block the user's list
 *       wants. A broken door never refills it.</li>
 * </ul>
 *
 * <p>That last rule is what bounds this arithmetically rather than by tuning. Punch
 * three doors, find ore, break it: three more. Find nothing: walk away as before, and
 * earn the next three only after a genuine break somewhere else. A tunnel longer than
 * {@link #DOOR_BUDGET} blocks cannot be produced by any sequence of ticks.
 *
 * <p>It matters because the alternative was rejected on sight: an unbounded
 * breakthrough turns a Whitelist user's ore miner into a full-face tunneller, which
 * is the opposite of this module's stated priority (balance throughput against
 * behaviour that reads as human, not mine the whole mine out).
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the door search that
 * consumes it lives in {@code TargetSelector}.
 */
public final class BreakthroughPolicy {

    private BreakthroughPolicy() {}

    /** Doors one dead-end episode may open before the miner walks away instead. */
    public static final int DOOR_BUDGET = 3;

    /**
     * @param deadEnd     the ordinary candidate set came out empty this tick
     * @param doorsOpened doors broken since the last genuine break
     */
    public static boolean mayOpen(boolean deadEnd, int doorsOpened) {
        // Not "prefer the door" and not "try the door first" — only ever the last
        // thing tried, on a tick that was otherwise about to walk away.
        if (!deadEnd) return false;
        return doorsOpened < DOOR_BUDGET;
    }

    /** A door came down. Clamped: the break watch that calls this is per-tick, and a
     *  counter drifting past the budget would stop describing anything. */
    public static int afterDoorBroke(int doorsOpened) {
        return Math.min(DOOR_BUDGET, doorsOpened + 1);
    }

    /** A block the list actually wants came down — the episode paid off. */
    public static int afterGenuineBreak() {
        return 0;
    }
}
```

- [ ] **Step 4: Run the test and verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*BreakthroughPolicyTest*"`

Expected: PASS, 8 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/BreakthroughPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/BreakthroughPolicyTest.java
git commit -m "feat(superminer): budget the occluder breakthrough

A door may only be opened on a dead-end tick, costs one of three, and the
budget refills only on a genuine break — never on another door. That single
rule bounds the tunnel arithmetically and needs no timer."
```

---

### Task 2: `BlockScanner` — report the block in the way

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/BlockScanner.java:460-537`

**Interfaces:**
- Consumes: nothing from Task 1.
- Produces: `BlockScanner.findOccluder(Vec3d eyePos, BlockPos pos) -> BlockPos` (null when
  the block is not occluded, or when there is no pitch-legal aim point at all);
  `BlockScanner.insideArea(BlockPos pos) -> boolean`.

**Why no test:** these are thin wrappers over `mc.world.raycast`. The project has no
Minecraft test harness, which is exactly why every testable rule is pushed into a pure
policy class. The behaviour is verified by Task 6's build plus in-game.

- [ ] **Step 1: Extract the shared aim-point list**

In `BlockScanner.java`, replace the body of `findVisibleAimPoint` (currently lines
460-537) so the candidate-point construction becomes its own method. Keep every
existing comment in the extracted method verbatim — they document rules that cost
whole sessions to find.

Cut everything from `Vec3d blockCenter = Vec3d.ofCenter(pos);` down to the end of the
`for (Direction d : Direction.values())` loop into a new private method placed
immediately above `findVisibleAimPoint`:

```java
    /**
     * The points on {@code pos} worth trying to put the crosshair on, in preference
     * order. Shared by {@link #findVisibleAimPoint} and {@link #findOccluder} so the
     * two cannot disagree about which ray was cast — the occluder reported by one has
     * to be the occluder that made the other return null, or the breakthrough opens a
     * door onto a block that was never actually blocked.
     *
     * @return null when the block is refused outright (see the own-column note below)
     */
    private List<Vec3d> aimCandidatePoints(Vec3d eyePos, BlockPos pos) {
        if (mc.world == null || mc.player == null) return null;

        Vec3d blockCenter = Vec3d.ofCenter(pos);
        double dx = blockCenter.x - eyePos.x;
        double dy = blockCenter.y - eyePos.y;
        double dz = blockCenter.z - eyePos.z;
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // <<< keep the full existing own-column comment block here verbatim >>>
        if (dy < -4.0 && horizontalDist < 0.3) return null;

        // <<< keep the rest of the existing body verbatim: the aim-points list, the
        //     non-full-cube outline-centre point, the near/far face heuristic points,
        //     blockCenter, and the exposed-face loop >>>

        return points;
    }
```

Then `findVisibleAimPoint` becomes:

```java
    public Vec3d findVisibleAimPoint(Vec3d eyePos, BlockPos pos) {
        List<Vec3d> points = aimCandidatePoints(eyePos, pos);
        if (points == null) return null;

        for (Vec3d point : points) {
            if (!pitchWithinLimits(eyePos, point)) continue;
            // The COLLIDER raycast plus the hit==pos acceptance test (shared with
            // the off-thread stand-spot search via rayReachesTarget) already
            // rejects any occluder between the eye and the target, breakable or
            // not, exactly — no separate unbreakable pre-scan.
            if (rayReachesTarget(mc.world, eyePos, point, pos, ShapeContext.of(mc.player))) {
                return point;
            }
        }
        return null;
    }
```

Keep the existing javadoc on `findVisibleAimPoint` unchanged.

- [ ] **Step 2: Add `findOccluder`**

Immediately after `findVisibleAimPoint`:

```java
    /**
     * Which block the eye-ray stops in on the way to {@code pos} — the block in the
     * way, the thing {@link #findVisibleAimPoint} already computes and discards.
     *
     * <p>Walks the same points in the same order and returns the first one's blocker,
     * so the door it names is the door that denied the highest-preference aim point.
     * Returns null when the block is reachable after all, when no aim point is
     * pitch-legal, or when the ray flies clear — in all three the caller has no door
     * to open and must fall through to its ordinary behaviour.
     *
     * <p>Costs one raycast per pitch-legal point and is deliberately NOT memoized:
     * {@code TargetSelector} calls it only on a dead-end tick and only for the nearest
     * few occluded blocks. See {@code TargetSelector.DOOR_PROBE_LIMIT}.
     */
    public BlockPos findOccluder(Vec3d eyePos, BlockPos pos) {
        List<Vec3d> points = aimCandidatePoints(eyePos, pos);
        if (points == null) return null;

        for (Vec3d point : points) {
            if (!pitchWithinLimits(eyePos, point)) continue;
            BlockHitResult hit = mc.world.raycast(new RaycastContext(
                eyePos, point,
                RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,
                ShapeContext.of(mc.player)));
            if (hit == null || hit.getType() != HitResult.Type.BLOCK) continue;
            BlockPos hitPos = hit.getBlockPos();
            if (hitPos.equals(pos)) continue;   // this point was never blocked
            return hitPos;
        }
        return null;
    }
```

- [ ] **Step 3: Add the area accessor**

`MiningArea` is a constructor dependency of the scanner and of nothing the selector
holds. Rather than thread a second handle through `TargetSelector`'s constructor, expose
the one question the door search asks. Add immediately below `wantedAt` (after line 165):

```java
    /** Whether area mode is off, or this position is inside the box. The door search
     *  asks this directly because a door is by definition NOT in the scan set, and the
     *  scan is where every other consumer's area test already happened. */
    public boolean insideArea(BlockPos pos) {
        return area.contains(pos);
    }
```

- [ ] **Step 4: Compile**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew compileJava`

Expected: BUILD SUCCESSFUL. If `List` is not already imported it is — `findVisibleAimPoint`
already builds `new ArrayList<>(6)`.

- [ ] **Step 5: Run the full test suite (regression check on the extraction)**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`

Expected: PASS. The extraction is behaviour-preserving; any failure means a comment or
line was dropped in the cut-and-paste.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/BlockScanner.java
git commit -m "feat(superminer): name the block in the way

findVisibleAimPoint already knows which block stopped the ray and threw it
away. Extract the aim-point list both probes share, and add findOccluder to
report it, so the two can never disagree about which ray was cast."
```

---

### Task 3: `TargetSelector` — one definition of the vertical brakes

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java:336-351, 426-435`

**Interfaces:**
- Consumes: nothing.
- Produces: `private boolean stanceAllows(BlockPos pos, BlockPos playerPos, boolean digDownAllowed, boolean dwelling)`.

**Why this task exists:** the below-feet brake test is already copy-pasted between
`collectAimCandidates` and `hasMineableCandidate`, with a comment on the second copy
warning that the two "must agree block for block". Task 4 needs a third caller. Adding a
third copy of a rule that already carries that warning is how `depth 10/5 c100%` happened.
This task is a pure refactor with no behaviour change — commit it separately so the next
task's diff is only the feature.

- [ ] **Step 1: Add the shared predicate**

Add immediately above `collectAimCandidates` (before line 313):

```java
    /**
     * The below-feet vertical brakes, in one place.
     *
     * <p>{@link #collectAimCandidates}, {@link #hasMineableCandidate} and the
     * breakthrough door search must refuse the same block, or the miner does through
     * one what it was forbidden through another — which is exactly how the depth cap
     * came to read {@code c100%} while the player sank a layer a second. The two hot
     * loops carried this rule twice already, with a comment on the second copy saying
     * so; a third copy was not survivable.
     *
     * <p>At or above the feet this is always true: these are descent brakes and
     * nothing else.
     */
    private boolean stanceAllows(BlockPos pos, BlockPos playerPos,
                                 boolean digDownAllowed, boolean dwelling) {
        if (pos.getY() >= playerPos.getY()) return true;
        // A refused descent refuses the SINKING COLUMN, not every low block in reach.
        // Applying it to both is what bored the 1x2 corridor: the brakes deleted the
        // whole low ring, the workspace shrank to the scan band's feet..feet+3, and
        // passage-first plus the forward creep collapsed that to the walkable slot.
        // See FloorScopePolicy.
        if (!FloorScopePolicy.mineable(digDownAllowed,
                pos.getX() == playerPos.getX() && pos.getZ() == playerPos.getZ(),
                playerPos.getY() - pos.getY())) return false;
        // ...and do not dig the ground out from under the body's own path while the
        // dwell says this layer is unfinished. This is the descent PACE, moved off the
        // body: holding the creep back paced it perfectly and cost a third of the
        // throughput doing it. See StepDownPolicy.
        return StepDownPolicy.mayMineFooting(inWalkPath(pos, playerPos), dwelling);
    }
```

- [ ] **Step 2: Use it in `collectAimCandidates`**

Replace lines 338-351 (from `boolean below = ...` through the `StepDownPolicy` guard)
with:

```java
            boolean below = pos.getY() < playerPos.getY();
            if (!stanceAllows(pos, playerPos, digDownAllowed, dwelling)) continue;
```

`below` stays — it is still read by the descend near-gate a few lines down.

- [ ] **Step 3: Use it in `hasMineableCandidate`**

Replace lines 428-435 (from `boolean below = ...` through the `StepDownPolicy` guard)
with the same two lines:

```java
            boolean below = pos.getY() < playerPos.getY();
            if (!stanceAllows(pos, playerPos, digDownAllowed, dwelling)) continue;
```

- [ ] **Step 4: Run the full test suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`

Expected: PASS, no test count change. This is a pure refactor; a failure means the
predicate's short-circuit order differs from the inlined version.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java
git commit -m "refactor(superminer): one definition of the below-feet brakes

The rule was already copy-pasted between the two candidate passes, with a
comment on the second copy warning they must agree block for block. The door
search needs a third caller; extract instead of pasting again."
```

---

### Task 4: `TargetSelector` — find the door and offer it

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java:177`

**Interfaces:**
- Consumes: `BreakthroughPolicy.mayOpen/afterDoorBroke/afterGenuineBreak/DOOR_BUDGET`
  (Task 1); `BlockScanner.findOccluder`, `BlockScanner.insideArea` (Task 2);
  `stanceAllows` (Task 3).
- Produces: `TargetSelector.breakthroughDoor() -> BlockPos` (computes + memoizes),
  `TargetSelector.committedDoor() -> BlockPos` (reads the memo, never computes),
  `TargetSelector.onDoorBroke()`, `TargetSelector.onGenuineBreak()`,
  `TargetSelector.doorsOpened() -> int`. The constructor gains a trailing
  `AscentGovernor ascent` parameter.

- [ ] **Step 1: Add the constructor dependency**

`AscentGovernor` is constructed at `SuperMiner.java:132`, well before `TargetSelector` at
line 177, so this introduces no forward reference. Change the field block and constructor
(lines 57-96):

```java
    private final DescentGovernor descent;
    private final AscentGovernor ascent;
    private final MinerExclusions exclusions;
```

```java
    public TargetSelector(MinerSettings cfg, BlockScanner scanner, DescentGovernor descent,
                          MinerExclusions exclusions, HeadDriver head, MinerDiagnostics diag,
                          AscentGovernor ascent) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.descent = descent;
        this.exclusions = exclusions;
        this.head = head;
        this.diag = diag;
        this.ascent = ascent;
    }
```

And at `SuperMiner.java:177`:

```java
    final TargetSelector selector = new TargetSelector(cfg, scanner, descent, exclusions, head, diag, ascent);
```

- [ ] **Step 2: Add the door state and lifecycle**

Add the constant next to `CRUMB_STOP_MIN` (after line 46):

```java
    /** How many occluded wanted blocks are probed for a door on a dead-end tick.
     *  {@code scanner.blocks} is nearest-first, and each probe is a raycast no memo can
     *  serve, so the search stops after the nearest few rather than casting across the
     *  whole range*3 scan sphere. A door further out than this is a door the body should
     *  walk to, not punch from here. */
    private static final int DOOR_PROBE_LIMIT = 12;
```

Add the fields next to the other per-tick memos (after line 74):

```java
    // Per-tick memo of the breakthrough door: read by the candidate passes, the break
    // gate and the break watch, and they MUST see the same block or the gate opens on
    // something no selector nominated.
    private BlockPos doorTick = null;
    private boolean doorTickValid = false;
    /** Doors broken since the last genuine break. @see BreakthroughPolicy */
    private int doorsOpened = 0;
```

Extend `reset()` (line 98) — this is what refills the budget on module activation and on
relocation, both of which already call it:

```java
    public void reset() {
        walkTargetTick = null;
        walkTargetTickValid = false;
        stuckOverrideValid = false;
        doorTick = null;
        doorTickValid = false;
        doorsOpened = 0;
        walkTargetCached = null;
        walkTargetCacheAge = 0;
        walkTargetCachedAtX = Double.MAX_VALUE;
        walkTargetCachedAtZ = Double.MAX_VALUE;
        walkTargetViable = false;
        walkTargetCachedViable = false;
    }
```

Extend `startTick()` (line 121):

```java
    public void startTick() {
        walkTargetTickValid = false;
        stuckOverrideValid = false;
        doorTickValid = false;
    }
```

- [ ] **Step 3: Add the door search**

Add immediately after `hasMineableCandidate()` (after line 449):

```java
    /**
     * The block to break in order to get at wanted mass that nothing can aim at.
     *
     * <p>Resolved at most once per tick and memoized, because three consumers read it
     * — both candidate passes and the break gate — and a gate opening on a block the
     * selectors did not nominate is a key held on something nobody decided to break.
     *
     * <p>Computes only on a dead-end tick and only while the budget lasts, so on an
     * ordinary mining tick this costs one integer comparison. See
     * {@link BreakthroughPolicy}.
     */
    public BlockPos breakthroughDoor() {
        if (doorTickValid) return doorTick;
        doorTickValid = true;
        doorTick = computeBreakthroughDoor();
        return doorTick;
    }

    /**
     * The door already resolved this tick, without resolving one. The break gate and
     * the break watch read this: they run on every tick, including the great majority
     * that are not dead ends, and must not pay for a scan to be told "no door".
     */
    public BlockPos committedDoor() {
        return doorTickValid ? doorTick : null;
    }

    /** Doors broken since the last genuine break — the diagnostics token. */
    public int doorsOpened() {
        return doorsOpened;
    }

    /** A door came down: spend one unit of budget. */
    public void onDoorBroke() {
        doorsOpened = BreakthroughPolicy.afterDoorBroke(doorsOpened);
    }

    /** A block the list wants came down: the episode paid off, refill. */
    public void onGenuineBreak() {
        doorsOpened = BreakthroughPolicy.afterGenuineBreak();
    }

    private BlockPos computeBreakthroughDoor() {
        if (mc.player == null || mc.world == null) return null;
        // Budget first: on a spent episode this is the whole cost of the feature.
        if (!BreakthroughPolicy.mayOpen(true, doorsOpened)) return null;
        // ...then the dead end. hasOrdinaryCandidate, NOT hasMineableCandidate — the
        // latter calls back into this method. Both callers reach here only after their
        // own pass came out empty, so this second scan runs on dead-end ticks and
        // nowhere else, and its raycasts are served by the aim-point memo the first
        // pass just filled.
        if (hasOrdinaryCandidate()) return null;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = cfg.range.get() * cfg.range.get();
        boolean descend = descent.descendNow();
        boolean digDownAllowed = descent.floorAllowed(findWalkTarget());
        boolean dwelling = descent.dwelling();
        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();
        int probed = 0;

        for (BlockPos pos : scanner.blocks) {
            if (probed >= DOOR_PROBE_LIMIT) break;
            // Every filter hasMineableCandidate applies, in its order — a door onto a
            // block the sweep would drop anyway buys nothing and spends budget.
            if (isStuckSkipped(pos)) continue;
            if (!stanceAllows(pos, playerPos, digDownAllowed, dwelling)) continue;
            double distSq = eyePos.squaredDistanceTo(Vec3d.ofCenter(pos));
            if (distSq > rangeSq) continue;
            if (descend && pos.getY() >= playerPos.getY() && distSq > nearGateSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f || !e.accessible) continue;
            // ...except the last one, inverted. Only blocks refused for OCCLUSION have a
            // door; anything the filters above dropped was dropped for a reason no
            // amount of breaking can fix.
            if (scanner.visibleAimPoint(pos) != null) continue;

            probed++;
            BlockPos door = scanner.findOccluder(eyePos, pos);
            if (door != null && doorWorkable(door, playerPos, eyePos, rangeSq,
                                             digDownAllowed, dwelling)) {
                return door;
            }
        }
        return null;
    }

    /**
     * Whether this door may be broken. The list filter and the scan band are the only
     * two gates a door is exempt from — everything below is either physics or a
     * protection the user asked for, and overriding any of it would be doing through
     * the breakthrough what the miner is forbidden through the sweep.
     */
    private boolean doorWorkable(BlockPos door, BlockPos playerPos, Vec3d eyePos,
                                 double rangeSq, boolean digDownAllowed, boolean dwelling) {
        // Held the crosshair on it and it did not break: server-protected, and it will
        // not break this time either.
        if (exclusions.stuckExcluded(door.asLong())) return false;
        // The user drew a box. A door outside it is someone else's block.
        if (!scanner.insideArea(door)) return false;
        if (eyePos.squaredDistanceTo(Vec3d.ofCenter(door)) > rangeSq) return false;
        BlockEval e = scanner.evalAt(playerPos, door);
        if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f || !e.accessible) return false;
        // Descent brakes: a door under the feet is still the ground under the feet.
        if (!stanceAllows(door, playerPos, digDownAllowed, dwelling)) return false;
        // The step a committed carve is sparing. Taking it out drops the landing and the
        // body falls back exactly where it started. See AscentGovernor.
        AscentGovernor.Carve carve = ascent.carve();
        if (carve != null && door.equals(carve.step())) return false;
        // And it has to be aimable itself, or this trades one unreachable block for
        // another. A second layer of wall is opened by the NEXT dead-end tick, on the
        // next unit of budget — never by recursing here.
        return scanner.visibleAimPoint(door) != null;
    }
```

- [ ] **Step 4: Offer the door to both candidate passes**

In `collectAimCandidates()`, replace the closing `return candidates;` (line 399) with:

```java
        // Nothing aimable, but something wanted is sitting behind something else: offer
        // the door as the single candidate. One candidate is all the sweep needs — it
        // flies the head there, the creep pushes the body in, and the break gate below
        // recognises the same memoized block.
        if (candidates.isEmpty()) {
            BlockPos door = breakthroughDoor();
            if (door != null) {
                Vec3d doorAim = scanner.visibleAimPoint(door);
                if (doorAim != null) {
                    candidates.add(new SweepAimController.Candidate(
                        door.asLong(), head.yawTo(doorAim, door), head.pitchTo(doorAim),
                        0f, scanner.evalAt(mc.player.getBlockPos(), door).breakTicks));
                }
            }
        }
        return candidates;
```

In the candidate-gate method, rename the existing `hasMineableCandidate` to
`hasOrdinaryCandidate` and add the public wrapper. Change the signature at line 412 to:

```java
    public boolean hasOrdinaryCandidate() {
```

and add immediately after its closing brace (after line 449, before `breakthroughDoor`):

```java
    /**
     * Whether MINING has anything to do — an ordinary candidate, or a door to open.
     *
     * <p>The door has to be counted here as well as in {@link #collectAimCandidates},
     * or the two disagree and the machine flaps MINING&lt;-&gt;WALKING while breaking
     * nothing, which is the documented reason this method exists at all.
     */
    public boolean hasMineableCandidate() {
        return hasOrdinaryCandidate() || breakthroughDoor() != null;
    }
```

- [ ] **Step 5: Compile and run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`

Expected: BUILD SUCCESSFUL, all existing tests plus Task 1's 8 still passing.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): offer the door when nothing is aimable

On a dead-end tick, find the nearest wanted block refused for occlusion, name
the block in its way, and offer it as the single aim candidate. The door is
exempt from the list filter and the scan band and from nothing else: the
descent brakes, the ascent step, the area box and the stuck set all still
refuse it."
```

---

### Task 5: open the break gate and arm the break watch

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java:1546-1579`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java:129, 478-534`

**Interfaces:**
- Consumes: `TargetSelector.committedDoor()`, `onDoorBroke()`, `onGenuineBreak()` (Task 4).
- Produces: nothing for later tasks.

**Why the watch matters as much as the gate:** `SuperMiner.java:505` arms the break watch
only on a `wantedAt` crosshair block. A door is by definition not `wantedAt`, so without
this half the door's break is never observed, `onDoorBroke` never fires, the budget never
decrements and the three-block cap does not exist. Arming the watch on the door also
hands it to the stuck watchdog for free, which is what makes a WorldGuard-protected door
self-excluding instead of a permanent 0 BPS freeze.

- [ ] **Step 1: Open the break gate on the committed door**

In `MinerStateMachine.driveBreakGate`, replace line 1553:

```java
        boolean releaseForWhitelist = cross != null && !scanner.wantedAt(cross);
```

with:

```java
        // ...and the one block outside the wanted set the miner may still break: the
        // door a dead-end breakthrough committed to this tick. committedDoor() READS the
        // selector's memo and never fills it, so an ordinary mining tick pays nothing
        // and a tick that never ran a candidate pass can never open this gate by
        // accident. Everything below — the floor, the step, the latch — still applies to
        // a door exactly as it applies to wanted mass.
        boolean releaseForWhitelist = cross != null && !scanner.wantedAt(cross)
            && !cross.equals(selector.committedDoor());
```

- [ ] **Step 2: Add the watch's door flag**

In `SuperMiner.java`, next to `bpsWatchId` (line 129):

```java
    private long bpsWatchId = Long.MIN_VALUE; // block under the crosshair we're breaking (accurate BPS count)
    /** Whether the watched block is a breakthrough door rather than wanted mass. Read on
     *  the tick the break is DETECTED, written on the tick the watch is ARMED — the two
     *  are a tick apart, which is why this is a field and not a local. */
    private boolean bpsWatchDoor = false;
```

- [ ] **Step 3: Split the break bookkeeping**

In the break-detection block, after `stateMachine.onBlockBroke();` (line 484), add:

```java
                // A door spends budget and never refills it; wanted mass refills it.
                // This is the entire cap — see BreakthroughPolicy.
                if (bpsWatchDoor) selector.onDoorBroke(); else selector.onGenuineBreak();
                if (cfg.diagnostics.get() && bpsWatchDoor) {
                    // bpsWatchDoorId, not a live block-state read: by this line the
                    // position is air and a read here would name minecraft:air. The id
                    // is captured on the ARMING side (Step 4), a tick earlier, while the
                    // block still exists.
                    BlockPos doorFeet = mc.player.getBlockPos();
                    diag.onDoorBroke(bpsWatchDoorId,
                                     w.getX() - doorFeet.getX(),
                                     w.getY() - doorFeet.getY(),
                                     w.getZ() - doorFeet.getZ());
                }
```

- [ ] **Step 4: Arm the watch on the door**

Replace lines 505-506:

```java
        long newWatchId = (attacking && crossNow != null && scanner.wantedAt(crossNow))
            ? crossNow.asLong() : Long.MIN_VALUE;
```

with:

```java
        // The door has to be watched too. This watch is what detects the break, and a
        // door is by definition not wantedAt — without it the budget never decrements
        // and the three-block cap does not exist. It also hands the door to the stuck
        // watchdog below, which is what makes a server-protected door self-excluding
        // rather than a permanent freeze.
        boolean crossIsDoor = crossNow != null && crossNow.equals(selector.committedDoor());
        long newWatchId = (attacking && crossNow != null
                && (scanner.wantedAt(crossNow) || crossIsDoor))
            ? crossNow.asLong() : Long.MIN_VALUE;
        boolean newWatchDoor = newWatchId != Long.MIN_VALUE && crossIsDoor
            && !scanner.wantedAt(crossNow);
        String newWatchDoorId = newWatchDoor
            ? Registries.BLOCK.getId(mc.world.getBlockState(crossNow).getBlock()).toString()
            : null;
```

Then replace line 534:

```java
        bpsWatchId = newWatchId;
```

with:

```java
        bpsWatchId = newWatchId;
        bpsWatchDoor = newWatchDoor;
        bpsWatchDoorId = newWatchDoorId;
```

The id field goes next to `bpsWatchDoor` from Step 2 (declare it there, in Step 2, so the
Step 3 diagnostics block already compiles):

```java
    /** The door's registry id, captured while the block still exists — by the tick the
     *  break is detected the position is air. */
    private String bpsWatchDoorId = null;
```

And clear all three in `onRelocated()` (line 598-599):

```java
        bpsWatchId = Long.MIN_VALUE;
        bpsWatchDoor = false;
        bpsWatchDoorId = null;
        stuckWatchTicks = 0;
```

Confirm `net.minecraft.registry.Registries` is imported in `SuperMiner.java`; if not, add
`import net.minecraft.registry.Registries;`.

- [ ] **Step 5: Compile**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew compileJava`

Expected: one error — `diag.onDoorBroke` does not exist yet. That method arrives in Task 6.
If you are executing tasks strictly in order, comment out the two `diag.onDoorBroke` blocks
with a `// TODO(task 6)` marker, verify the rest compiles, then restore them in Task 6 and
delete the marker.

- [ ] **Step 6: Commit (after Task 6 compiles clean)**

This task and Task 6 share a compile unit. Commit them together at the end of Task 6.

---

### Task 6: the `door` diagnostics token, and the full build

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`

**Interfaces:**
- Consumes: `TargetSelector.doorsOpened()` (Task 4), `BreakthroughPolicy.DOOR_BUDGET` (Task 1).
- Produces: `MinerDiagnostics.onDoorBroke(String blockId, int dx, int dy, int dz)`,
  and the `door` token on the once-a-second line.

**Why:** the token set is this project's build fingerprint (a stale jar has already cost
one whole diagnosis), and without a `door` token the next session cannot tell "the
breakthrough never fired" from "it fired and found nothing workable".

- [ ] **Step 1: Add the counters**

Next to `approachHolds` (around line 84) in `MinerDiagnostics`:

```java
    /**
     * Doors broken this window, dead-end ticks that wanted a door and found none, and
     * the last door named.
     *
     * <p>Three readings, and only the trio tells them apart: {@code door 0/3 miss 0}
     * means the breakthrough was never needed; {@code door 0/3 miss 40} means it was
     * needed for two solid seconds and every candidate door was refused (protected,
     * out of the box, under the feet); {@code door 3/3 miss 5} means it punched its
     * whole budget and the mass behind was still not worth it.
     */
    public int doorsBroke = 0;
    public int doorMissTicks = 0;
    public String doorBlockId = null;
    public int doorDx, doorDy, doorDz;
```

- [ ] **Step 2: Add the recorder**

Next to `onBlockBroke` in the same file:

```java
    /** A breakthrough door came down. Named the same way the whitelist offender is
     *  named, because the two answer the same kind of question. */
    public void onDoorBroke(String blockId, int dx, int dy, int dz) {
        doorsBroke++;
        doorBlockId = blockId;
        doorDx = dx;
        doorDy = dy;
        doorDz = dz;
    }
```

- [ ] **Step 3: Render the token**

Before the `ChatUtils.info(...)` call (around line 679), next to where `blkStr` is built:

```java
        // door <broke>/<budget> miss <ticks> <last door>
        String doorStr = doorsBroke + "/" + BreakthroughPolicy.DOOR_BUDGET
            + " miss " + doorMissTicks
            + BreakGatePolicy.offenderTag(doorBlockId, doorDx, doorDy, doorDz);
```

Add `| door %s` to the format string immediately after `| appr %d` — i.e. change

```java
                + "| blk %s | aim %s | wpr %d appr %d | wlk %s | froze %d | why %s | pin %s | hop %s | asc %s | fs %s",
```

to

```java
                + "| blk %s | aim %s | wpr %d appr %d door %s | wlk %s | froze %d | why %s | pin %s | hop %s | asc %s | fs %s",
```

and add `doorStr` to the argument list immediately after `approachHolds`:

```java
            walkPastReachable, approachHolds, doorStr, wlkStr,
```

Confirm `ru.smole.addon.feature.superminer.BreakthroughPolicy` and
`ru.smole.addon.feature.superminer.BreakGatePolicy` are imported — the file already
imports `BreakGatePolicy` for the `blk` token; add the `BreakthroughPolicy` import if the
file does not use a wildcard.

- [ ] **Step 4: Clear the window counters**

In `clearWindow()`, extend the `candSum = walkPastReachable = ...` line (line 722):

```java
        candSum = walkPastReachable = approachHolds = fwdTicks = ledgeHolds = 0;
        doorsBroke = doorMissTicks = 0;
        doorBlockId = null;
```

- [ ] **Step 5: Count the misses**

In `MinerStateMachine.tickMining`, inside the `if (candidates.isEmpty())` branch (after
line 720), add as the first statement:

```java
            // A dead-end tick that produced no candidate AND no door: the breakthrough
            // wanted to fire and had nothing workable to fire at. Distinguishing this
            // from "never needed" is the whole reason the token carries `miss`.
            if (cfg.diagnostics.get() && BreakthroughPolicy.mayOpen(true, selector.doorsOpened())) {
                diag.doorMissTicks++;
            }
```

Add `import ru.smole.addon.feature.superminer.BreakthroughPolicy;` if the file does not
already import the package with a wildcard (it imports `ru.smole.addon.feature.superminer.*`
— check before adding).

Note: when a door *is* found, `collectAimCandidates` returns it and this branch is not
reached, so `miss` counts only genuine misses.

- [ ] **Step 6: Restore Task 5's commented-out blocks**

If you commented out the `diag.onDoorBroke` calls in Task 5 Step 5, uncomment them now and
delete the `// TODO(task 6)` markers.

- [ ] **Step 7: Full build and test**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`

Expected: BUILD SUCCESSFUL, all tests pass, jar in `build/libs/`.

- [ ] **Step 8: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): break the door under the crosshair

The break gate stops releasing on the committed door, the break watch arms on
it — without that half the budget never decrements and the three-block cap
does not exist — and a new \`door w/N miss M <id @ dx,dy,dz>\` token tells
\"never fired\" apart from \"fired and found nothing workable\"."
```

---

## Verification (in-game, by the user)

The unit tests cover the budget arithmetic only; everything else needs the game. Ask the
user to run one session with `diagnostics` on and report the `door` token:

- `door 0/3 miss 0` — the breakthrough never fired. Either the reported situation did not
  occur this session, or the wanted block is being refused for something other than
  occlusion (check `why` and `blk`).
- `door 0/3 miss N` with N large — it fired and every door was refused. The next question
  is which gate: protected (`stuck` count climbing), outside the box, or under the feet.
- `door 1..3/N miss 0` with BPS holding up — working as designed.
- A `door` count that climbs steadily all session while BPS does not — the doors are being
  broken but the mass behind them is not worth it. That would mean the dead-end trigger is
  firing too readily, and the fix is upstream in `hasOrdinaryCandidate`, not here.
