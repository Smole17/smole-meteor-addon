# SuperMiner Sweep Mining and Navigation Fix — Implementation Plan

> **SUPERSEDED (2026-07-02):** `SweepAimController`'s motion model described
> here (per-tick capped step, `jitterFalloffDeg` constructor parameter,
> distance-attenuated jitter) was replaced by time-scheduled bezier glides —
> see `docs/superpowers/specs/2026-07-02-superminer-bezier-glide-design.md`.
> Do not re-implement the controller tasks below against this document.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make SuperMiner mine like a real player on an instant-break server (~20 bps crosshair sweep) and stop it from getting stuck while walking, per the approved spec `docs/superpowers/specs/2026-07-01-superminer-sweep-mining-and-navigation-design.md`.

**Architecture:** A new pure `SweepAimController` leads the crosshair across the reachable block field (greedy nearest-angle target, bounded turn, stuck-exclusion, attenuated pattern jitter). Path following finally applies the waypoint rotation `PathExecutor` already computes. The A*/MovementHelper layer learns 2-tall tunnels, rejects hazards, and drops unexecutable gap jumps. Return-to-area no longer requires the pathfinder.

**Tech Stack:** Java (Fabric/Meteor addon, MC 1.21.11), Gradle wrapper, JUnit 5.10.2, Lombok available (do not use in new files here).

## Global Constraints

- **Every Gradle command MUST run on JDK 21** (default JDK 25 breaks Lombok). Always append: `-Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home`
- Repo root: `/Users/smole17/IdeaProjects/smole-meteor-addon`. All paths below are relative to it.
- **No setting is added, removed, or renamed** in `SuperMiner`. Only descriptions/`.visible()` conditions change where a task says so.
- New pure classes (`SweepAimController`, `WalkMath`) must import **no Minecraft classes** — they are unit-tested without the game.
- Do not touch `src/main/resources/smole-addon.json`, any mixin except the one deletion in Task 7, `SmoleAddon.java`, or any `pattern/*.java` file.
- Never run `./gradlew runClient` (interactive; manual verification is the user's step).
- The working tree contains unrelated staged/unstaged changes (`SmoleAddon.java`, deleted test files, untracked `OffhandRefill.java`, `logs/`). **Commit only the files your task names** — always `git add <explicit paths>`, never `git add -A`/`-u`/`.`.
- Commit message footer (every commit):
  ```
  Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_014fQyM71qjdq872UfotD81P
  ```

---

### Task 1: SweepAimController (pure sweep-aim core) + tests

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java`

**Interfaces:**
- Consumes: nothing (pure Java).
- Produces (used verbatim by Task 6):
  - `SweepAimController(int maxTargetTicks, int exclusionTtl, float jitterFalloffDeg)`
  - `record Candidate(long id, float yaw, float pitch)`, `record Aim(float yaw, float pitch)`
  - `Aim tick(float curYaw, float curPitch, float maxStepDeg, float jitterYaw, float jitterPitch, List<Candidate> candidates)`
  - `long targetId()` (returns `SweepAimController.NO_TARGET` when none), `void reset()`
  - static helpers `wrapDegrees(float)`, `angularDistance(float,float,float,float)`, `stepAngle(float,float,float)`

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.SweepAimController.Aim;
import ru.smole.addon.feature.superminer.SweepAimController.Candidate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SweepAimControllerTest {

    private static SweepAimController controller() {
        return new SweepAimController(100, 100, 15f);
    }

    @Test
    void selects_nearest_candidate_by_angle() {
        SweepAimController c = controller();
        List<Candidate> candidates = List.of(
            new Candidate(1L, 60f, 0f),
            new Candidate(2L, 10f, 5f),
            new Candidate(3L, -40f, 0f)
        );
        c.tick(0f, 0f, 25f, 0f, 0f, candidates);
        assertEquals(2L, c.targetId());
    }

    @Test
    void selection_is_wrap_aware_across_180() {
        SweepAimController c = controller();
        // From yaw 170: candidate at -170 is 20 deg away, candidate at 140 is 30 deg away.
        List<Candidate> candidates = List.of(
            new Candidate(1L, 140f, 0f),
            new Candidate(2L, -170f, 0f)
        );
        Aim aim = c.tick(170f, 0f, 10f, 0f, 0f, candidates);
        assertEquals(2L, c.targetId());
        // Step must go +10 (through 180), not -10.
        assertEquals(180f, aim.yaw(), 1e-4);
    }

    @Test
    void step_is_bounded_and_exact_when_close() {
        assertEquals(25f, SweepAimController.stepAngle(0f, 90f, 25f), 1e-4);
        assertEquals(90f, SweepAimController.stepAngle(80f, 90f, 25f), 1e-4);
        assertEquals(-10f, SweepAimController.stepAngle(0f, -10f, 25f), 1e-4);
    }

    @Test
    void advances_to_next_target_when_current_disappears() {
        SweepAimController c = controller();
        List<Candidate> candidates = new ArrayList<>(List.of(
            new Candidate(1L, 0f, 0f),
            new Candidate(2L, 30f, 0f),
            new Candidate(3L, 60f, 0f)
        ));
        c.tick(0f, 0f, 90f, 0f, 0f, candidates);
        assertEquals(1L, c.targetId());
        candidates.remove(0); // block broken
        c.tick(0f, 0f, 90f, 0f, 0f, candidates);
        assertEquals(2L, c.targetId());
        candidates.remove(0);
        c.tick(30f, 0f, 90f, 0f, 0f, candidates);
        assertEquals(3L, c.targetId());
    }

    @Test
    void serpentine_visits_grid_in_nearest_angle_order() {
        SweepAimController c = controller();
        List<Candidate> candidates = new ArrayList<>(List.of(
            new Candidate(1L, -20f, 0f),
            new Candidate(2L, 0f, 0f),
            new Candidate(3L, 20f, 0f),
            new Candidate(4L, 20f, 10f),
            new Candidate(5L, 0f, 10f),
            new Candidate(6L, -20f, 10f)
        ));
        List<Long> visitOrder = new ArrayList<>();
        float yaw = 0f, pitch = 0f;
        for (int i = 0; i < 500 && !candidates.isEmpty(); i++) {
            Aim aim = c.tick(yaw, pitch, 10f, 0f, 0f, candidates);
            yaw = aim.yaw();
            pitch = aim.pitch();
            long id = c.targetId();
            Candidate target = candidates.stream().filter(x -> x.id() == id).findFirst().orElse(null);
            if (target != null
                && SweepAimController.angularDistance(yaw, pitch, target.yaw(), target.pitch()) < 0.01f) {
                visitOrder.add(id); // "broken": crosshair arrived
                candidates.remove(target);
            }
        }
        // Greedy nearest-angle walk from (0,0): 2 (d=0) -> 5 (d=10) -> 4
        // (d=20, ties with 6 but earlier in list) -> 3 (d=10) -> 1 (d=40) -> 6.
        assertEquals(List.of(2L, 5L, 4L, 3L, 1L, 6L), visitOrder);
    }

    @Test
    void stuck_target_is_excluded_then_becomes_eligible_after_ttl() {
        // Selection tick doesn't increment the survival counter, so with
        // maxTargetTicks=3 the target survives ticks 1-4 and is excluded on
        // tick 5 (counter reaches 4 > 3). TTL 5 is set on tick 5 and
        // decremented at the start of ticks 6-10; it expires during tick 10,
        // making the candidate selectable again that same tick.
        SweepAimController c = new SweepAimController(3, 5, 15f);
        List<Candidate> one = List.of(new Candidate(7L, 50f, 0f));
        for (int i = 0; i < 4; i++) {
            c.tick(0f, 0f, 0.001f, 0f, 0f, one); // never reaches, never breaks
            assertEquals(7L, c.targetId());
        }
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // survival counter exceeds max -> excluded
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        for (int i = 0; i < 4; i++) {
            c.tick(0f, 0f, 0.001f, 0f, 0f, one);
            assertEquals(SweepAimController.NO_TARGET, c.targetId());
        }
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // TTL expired -> selectable again
        assertEquals(7L, c.targetId());
    }

    @Test
    void jitter_is_attenuated_near_target_and_full_far_away() {
        SweepAimController c = new SweepAimController(100, 100, 15f);
        // 5 deg from target: attenuation = 5/15; big step -> lands on target (yaw 5).
        Aim near = c.tick(0f, 0f, 90f, 3f, 0f, List.of(new Candidate(1L, 5f, 0f)));
        assertEquals(5f + 3f * (5f / 15f), near.yaw(), 1e-4);

        SweepAimController c2 = new SweepAimController(100, 100, 15f);
        // 90 deg away: attenuation clamps to 1.
        Aim far = c2.tick(0f, 0f, 10f, 3f, 0f, List.of(new Candidate(1L, 90f, 0f)));
        assertEquals(10f + 3f, far.yaw(), 1e-4);
    }

    @Test
    void no_candidates_returns_current_aim_and_no_target() {
        SweepAimController c = controller();
        Aim aim = c.tick(12f, -3f, 25f, 5f, 5f, List.of());
        assertEquals(12f, aim.yaw(), 1e-4);
        assertEquals(-3f, aim.pitch(), 1e-4);
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }

    @Test
    void reset_clears_target_and_exclusions() {
        // maxTargetTicks=0: the first survival tick after selection excludes.
        SweepAimController c = new SweepAimController(0, 100, 15f);
        List<Candidate> one = List.of(new Candidate(9L, 50f, 0f));
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // selected
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // excluded now (TTL 100)
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        c.reset();
        c.tick(0f, 0f, 0.001f, 0f, 0f, one);
        assertEquals(9L, c.targetId());
    }

    @Test
    void wrapDegrees_matches_convention() {
        assertEquals(-160f, SweepAimController.wrapDegrees(200f), 1e-4);
        assertEquals(160f, SweepAimController.wrapDegrees(-200f), 1e-4);
        assertEquals(-180f, SweepAimController.wrapDegrees(180f), 1e-4);
        assertNotEquals(0f, SweepAimController.angularDistance(170f, 0f, -170f, 0f));
        assertTrue(SweepAimController.angularDistance(170f, 0f, -170f, 0f) < 21f);
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew test --tests "*SweepAimControllerTest*" -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: FAIL — compilation error, `SweepAimController` does not exist.

- [ ] **Step 3: Implement SweepAimController**

Create `src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Pure sweep-aim controller: leads the crosshair across a field of aim
 * candidates with a bounded per-tick turn, greedy nearest-angle target
 * selection, stuck-target exclusion, and distance-attenuated jitter.
 * Deliberately free of Minecraft classes so it is unit-testable.
 */
public final class SweepAimController {

    /** An aimable block: id is BlockPos.asLong(), yaw/pitch aim at its target point. */
    public record Candidate(long id, float yaw, float pitch) {}

    public record Aim(float yaw, float pitch) {}

    public static final long NO_TARGET = Long.MIN_VALUE;

    private final int maxTargetTicks;
    private final int exclusionTtl;
    private final float jitterFalloffDeg;

    private long targetId = NO_TARGET;
    private int targetTicks = 0;
    private final Map<Long, Integer> excluded = new HashMap<>();

    public SweepAimController(int maxTargetTicks, int exclusionTtl, float jitterFalloffDeg) {
        this.maxTargetTicks = maxTargetTicks;
        this.exclusionTtl = exclusionTtl;
        this.jitterFalloffDeg = jitterFalloffDeg;
    }

    public long targetId() {
        return targetId;
    }

    public void reset() {
        targetId = NO_TARGET;
        targetTicks = 0;
        excluded.clear();
    }

    /**
     * One tick of the sweep. Candidates are the currently reachable filtered
     * blocks; a candidate disappearing from the list means it broke (or became
     * unreachable) and the sweep flows on to the nearest remaining one.
     */
    public Aim tick(float curYaw, float curPitch, float maxStepDeg,
                    float jitterYaw, float jitterPitch, List<Candidate> candidates) {
        tickExclusions();

        Candidate target = find(candidates, targetId);

        // Anti-stuck: a target that survives too long under the crosshair is
        // temporarily excluded (unbreakable, or raycast keeps missing it).
        if (target != null && ++targetTicks > maxTargetTicks) {
            excluded.put(targetId, exclusionTtl);
            target = null;
        }

        if (target == null) {
            target = selectNearest(curYaw, curPitch, candidates);
            targetId = target == null ? NO_TARGET : target.id();
            targetTicks = 0;
        }

        if (target == null) return new Aim(curYaw, curPitch);

        float distance = angularDistance(curYaw, curPitch, target.yaw(), target.pitch());
        float yaw = stepAngle(curYaw, target.yaw(), maxStepDeg);
        float pitch = stepAngle(curPitch, target.pitch(), maxStepDeg);

        // Jitter fades out near the target so the crosshair actually lands.
        float attenuation = Math.min(1f, distance / jitterFalloffDeg);
        return new Aim(yaw + jitterYaw * attenuation, pitch + jitterPitch * attenuation);
    }

    private void tickExclusions() {
        Iterator<Map.Entry<Long, Integer>> it = excluded.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Integer> e = it.next();
            if (e.getValue() <= 1) it.remove();
            else e.setValue(e.getValue() - 1);
        }
    }

    private static Candidate find(List<Candidate> candidates, long id) {
        if (id == NO_TARGET) return null;
        for (Candidate c : candidates) {
            if (c.id() == id) return c;
        }
        return null;
    }

    private Candidate selectNearest(float yaw, float pitch, List<Candidate> candidates) {
        Candidate best = null;
        float bestDist = Float.MAX_VALUE;
        for (Candidate c : candidates) {
            if (excluded.containsKey(c.id())) continue;
            float dist = angularDistance(yaw, pitch, c.yaw(), c.pitch());
            if (dist < bestDist) {
                bestDist = dist;
                best = c;
            }
        }
        return best;
    }

    public static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }

    public static float angularDistance(float yaw1, float pitch1, float yaw2, float pitch2) {
        float dYaw = wrapDegrees(yaw2 - yaw1);
        float dPitch = pitch2 - pitch1;
        return (float) Math.sqrt(dYaw * dYaw + dPitch * dPitch);
    }

    /** Move current toward target by at most maxStep degrees (wrap-aware for yaw). */
    public static float stepAngle(float current, float target, float maxStep) {
        float diff = wrapDegrees(target - current);
        if (Math.abs(diff) <= maxStep) return current + diff;
        return current + Math.signum(diff) * maxStep;
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew test --tests "*SweepAimControllerTest*" -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: `BUILD SUCCESSFUL`, 10 tests pass. If `serpentine_visits_grid_in_nearest_angle_order` fails, print the actual order and re-derive the greedy walk by hand from the candidate coordinates before touching anything — fix the code, not the test, unless your hand derivation matches the actual order.

- [ ] **Step 5: Commit**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && git add src/main/java/ru/smole/addon/feature/superminer/SweepAimController.java src/test/java/ru/smole/addon/feature/superminer/SweepAimControllerTest.java && git commit -m "feat(superminer): add pure SweepAimController for crosshair sweep mining

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014fQyM71qjdq872UfotD81P"
```

---

### Task 2: WalkMath (pure waypoint-reach + walk-pitch helpers) + tests

**Files:**
- Create: `src/main/java/ru/smole/addon/pathfinder/WalkMath.java`
- Test: `src/test/java/ru/smole/addon/pathfinder/WalkMathTest.java`

**Interfaces:**
- Consumes: nothing (pure Java; no Minecraft imports).
- Produces (used verbatim by Task 5):
  - `static boolean isWaypointReached(boolean feetOnTarget, double horizontalDist, double verticalDist, double reachDistance)`
  - `static float computeWalkPitch(double eyeY, double targetTopY, double horizontalDist)`

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/ru/smole/addon/pathfinder/WalkMathTest.java`:

```java
package ru.smole.addon.pathfinder;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalkMathTest {

    @Test
    void reached_when_feet_on_target_regardless_of_distances() {
        assertTrue(WalkMath.isWaypointReached(true, 99.0, 99.0, 0.8));
    }

    @Test
    void reached_when_close_horizontally_and_within_one_block_vertically() {
        assertTrue(WalkMath.isWaypointReached(false, 0.5, 0.5, 0.8));
        assertTrue(WalkMath.isWaypointReached(false, 0.79, 1.1, 0.8));
    }

    @Test
    void not_reached_from_a_block_below_an_ascend_waypoint() {
        // Standing one block below: vertical center distance is 1.5 — the old
        // "< 2.0" rule wrongly accepted this and desynced the path.
        assertFalse(WalkMath.isWaypointReached(false, 0.5, 1.5, 0.8));
    }

    @Test
    void not_reached_when_horizontally_far() {
        assertFalse(WalkMath.isWaypointReached(false, 0.9, 0.5, 0.8));
    }

    @Test
    void walk_pitch_is_mildly_down_on_flat_ground() {
        // Eye at 65.62 (feet y=64), flat waypoint top at 65.0, 3 blocks away.
        float pitch = WalkMath.computeWalkPitch(65.62, 65.0, 3.0);
        assertEquals(8.81f, pitch, 0.05f);
    }

    @Test
    void walk_pitch_is_slightly_up_on_ascents() {
        // Ascend waypoint (one block up): top at 66.0.
        float pitch = WalkMath.computeWalkPitch(65.62, 66.0, 3.0);
        assertEquals(-5.43f, pitch, 0.05f);
    }

    @Test
    void walk_pitch_is_clamped_to_45_degrees() {
        assertEquals(-45f, WalkMath.computeWalkPitch(65.62, 200.0, 1.0), 1e-4);
        assertEquals(45f, WalkMath.computeWalkPitch(200.0, 65.0, 1.0), 1e-4);
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew test --tests "*WalkMathTest*" -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: FAIL — compilation error, `WalkMath` does not exist.

- [ ] **Step 3: Implement WalkMath**

Create `src/main/java/ru/smole/addon/pathfinder/WalkMath.java`:

```java
package ru.smole.addon.pathfinder;

/**
 * Pure math for path following. No Minecraft classes — unit-testable.
 */
public final class WalkMath {

    private WalkMath() {}

    /**
     * A waypoint counts as reached only when the feet are on it, or the player
     * is horizontally close AND within one block vertically. The previous
     * "vertical < 2.0" rule accepted standing a full block below an ascend
     * waypoint, which desynced the executor from the planned path.
     */
    public static boolean isWaypointReached(boolean feetOnTarget, double horizontalDist,
                                            double verticalDist, double reachDistance) {
        if (feetOnTarget) return true;
        return horizontalDist < reachDistance && verticalDist <= 1.1;
    }

    /**
     * Pitch toward the waypoint's upper face, with the horizontal distance
     * padded so close waypoints don't force a steep stare at the ground:
     * mildly down on flat ground, slightly up on ascents. Clamped to ±45°.
     */
    public static float computeWalkPitch(double eyeY, double targetTopY, double horizontalDist) {
        double padded = Math.max(horizontalDist, 4.0);
        double pitch = -Math.toDegrees(Math.atan2(targetTopY - eyeY, padded));
        return (float) Math.max(-45.0, Math.min(45.0, pitch));
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew test --tests "*WalkMathTest*" -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: `BUILD SUCCESSFUL`, 7 tests pass.

- [ ] **Step 5: Commit**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && git add src/main/java/ru/smole/addon/pathfinder/WalkMath.java src/test/java/ru/smole/addon/pathfinder/WalkMathTest.java && git commit -m "feat(pathfinder): add WalkMath with strict waypoint-reach and walk-pitch helpers

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014fQyM71qjdq872UfotD81P"
```

---

### Task 3: MovementHelper — hazards before the empty-collision shortcut

**Files:**
- Modify: `src/main/java/ru/smole/addon/pathfinder/MovementHelper.java`

**Interfaces:**
- Consumes: nothing new.
- Produces: same public API; `getFallDistance` now returns `Integer.MAX_VALUE` when the fall column contains a hazard/obstruction (callers already compare `<= maxFallHeight`, so MAX_VALUE is rejected).

There is no way to unit-test this without a Minecraft `World`; the gate is compilation plus the Task 8 manual checklist.

- [ ] **Step 1: Replace `canWalkThrough(World, BlockPos)`**

In `MovementHelper.java`, replace the whole body of `public static boolean canWalkThrough(World world, BlockPos pos)` (currently lines 37–82) with:

```java
    public static boolean canWalkThrough(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        Block block = state.getBlock();

        // Air is always passable
        if (state.isAir()) return true;

        // Hazards FIRST: fire, cobweb, portals, berry bushes, powder snow and
        // source fluids all have empty collision shapes, so they must be
        // rejected before the empty-collision-shape shortcut below — otherwise
        // the pathfinder walks through lava and cobwebs.
        if (block == Blocks.FIRE || block == Blocks.SOUL_FIRE) return false;
        if (block == Blocks.COBWEB) return false;
        if (block == Blocks.END_PORTAL || block == Blocks.NETHER_PORTAL) return false;
        if (block == Blocks.SWEET_BERRY_BUSH) return false;
        if (block == Blocks.POWDER_SNOW) return false;
        if (!state.getFluidState().isEmpty()) return false;

        // No collision -> passable (plants, grass, torches, etc.)
        if (state.getCollisionShape(world, pos).isEmpty()) return true;

        // Flowers, grass, etc are passable
        if (block instanceof PlantBlock) return true;
        if (block instanceof TallPlantBlock) return true;

        // Open doors/gates are passable
        if (block instanceof DoorBlock) {
            return state.get(DoorBlock.OPEN);
        }
        if (block instanceof FenceGateBlock) {
            return state.get(FenceGateBlock.OPEN);
        }

        // Trapdoors are not passable (unless open and horizontal)
        if (block instanceof TrapdoorBlock) {
            return false;
        }

        // Signs, buttons, pressure plates are passable
        if (block instanceof AbstractSignBlock) return true;
        if (block instanceof ButtonBlock) return true;
        if (block instanceof PressurePlateBlock) return true;

        // Default: not passable if we got here
        return false;
    }
```

(The old dead checks for FIRE/COBWEB/END_PORTAL and the late fluid check are subsumed; do not leave duplicates below the shortcut.)

- [ ] **Step 2: Make `getFallDistance(World, BlockPos)` hazard-aware**

Replace the body of `public static int getFallDistance(World world, BlockPos pos)` (currently lines 195–203) with:

```java
    public static int getFallDistance(World world, BlockPos pos) {
        int fall = 0;
        BlockPos check = pos.down();
        while (!canStandOn(world, check) && fall < 256) {
            // A block we can neither stand on nor pass through is a hazard or
            // obstruction (lava, fire, cobweb, closed trapdoor...): no landing.
            if (!canWalkThrough(world, check)) return Integer.MAX_VALUE;
            fall++;
            check = check.down();
        }
        return fall;
    }
```

- [ ] **Step 3: Compile**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew compileJava -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: `BUILD SUCCESSFUL`. (`Blocks.SOUL_FIRE`, `Blocks.NETHER_PORTAL`, `Blocks.SWEET_BERRY_BUSH`, `Blocks.POWDER_SNOW` all exist in `net.minecraft.block.Blocks`, already imported.)

- [ ] **Step 4: Commit**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && git add src/main/java/ru/smole/addon/pathfinder/MovementHelper.java && git commit -m "fix(pathfinder): check hazards before empty-collision shortcut; hazard-aware fall distance

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014fQyM71qjdq872UfotD81P"
```

---

### Task 4: AStarPathfinder — 2-tall tunnels, no gap jumps, proper closed set, Y-safe smoothing; PathNode cleanup

**Files:**
- Modify: `src/main/java/ru/smole/addon/pathfinder/AStarPathfinder.java`
- Modify: `src/main/java/ru/smole/addon/pathfinder/PathNode.java`

**Interfaces:**
- Consumes: `MovementHelper.isSafeToStandAt/canFitAt/canWalkThrough/getFallDistance` (Task 3 semantics).
- Produces: same public API (`findPath(BlockPos,BlockPos)`, `findPath(World,BlockPos,BlockPos)`, `smoothPath(List<BlockPos>)`, `stop()`, `isCalculating()`); `PathNode` loses `heapIndex` and `hash(...)`.

Not unit-testable without a `World`; gate is compilation + Task 8.

- [ ] **Step 1: PathNode cleanup**

In `PathNode.java`:
1. Delete the field `public int heapIndex = -1;`
2. Delete the entire `public static long hash(int x, int y, int z)` method.
3. Replace `hashCode()` with:

```java
    @Override
    public int hashCode() {
        return Long.hashCode(BlockPos.asLong(x, y, z));
    }
```

- [ ] **Step 2: Precompute the move set and drop gap jumps**

In `AStarPathfinder.java`:

1. Add a field after the settings fields (`allowJump` etc.):

```java
    private final int[][] moves;
```

2. In the 4-arg constructor, add as the last line: `this.moves = buildMoves();`

3. Rename `private int[][] getMoves()` to `private int[][] buildMoves()` and **delete these move groups from it** (they require a sprint-jump the executor cannot perform and stranded the player):

```java
            // Gap jumps (jump over 1 block gap) - horizontal distance 2
            moves.add(new int[]{2, 0, 0});
            moves.add(new int[]{-2, 0, 0});
            moves.add(new int[]{0, 0, 2});
            moves.add(new int[]{0, 0, -2});

            // Gap jumps with elevation change (+1 or -1)
            moves.add(new int[]{2, 1, 0});
            moves.add(new int[]{-2, 1, 0});
            moves.add(new int[]{0, 1, 2});
            moves.add(new int[]{0, 1, -2});
            moves.add(new int[]{2, -1, 0});
            moves.add(new int[]{-2, -1, 0});
            moves.add(new int[]{0, -1, 2});
            moves.add(new int[]{0, -1, -2});
```

4. In the search loop, change `for (int[] move : getMoves())` to `for (int[] move : moves)`.

- [ ] **Step 3: Rewrite `calculateMoveCost` for 2-tall tunnels**

Replace the whole method `calculateMoveCost` with (the gap-jump branch is gone because dist-2 moves no longer exist; destination clearance is exactly `isSafeToStandAt` = feet + head + floor, so standard 1x2 tunnels are traversable):

```java
    private double calculateMoveCost(World world, int fromX, int fromY, int fromZ, int toX, int toY, int toZ, int[] move) {
        BlockPos to = new BlockPos(toX, toY, toZ);

        // Check if chunk is loaded
        if (!world.isChunkLoaded(toX >> 4, toZ >> 4)) {
            return INF_COST;
        }

        boolean isDiagonal = move[0] != 0 && move[2] != 0;
        boolean isAscending = move[1] > 0;
        boolean isDescending = move[1] < 0;

        // Jump arc needs headroom above the CURRENT position only; the
        // destination itself is validated by isSafeToStandAt (2 blocks tall).
        if (isAscending && !MovementHelper.canWalkThrough(world, new BlockPos(fromX, fromY + 2, fromZ))) {
            return INF_COST;
        }

        // Check if destination is valid (can stand there)
        if (!MovementHelper.isSafeToStandAt(world, to)) {
            // Maybe we can fall to a safe position (only for flat cardinal moves)
            if (move[1] == 0 && !isDiagonal) {
                if (!MovementHelper.canFitAt(world, to)) return INF_COST;
                int fallDist = MovementHelper.getFallDistance(world, to);
                if (fallDist > 0 && fallDist <= maxFallHeight) {
                    BlockPos landingPos = to.down(fallDist);
                    if (MovementHelper.isSafeToStandAt(world, landingPos)) {
                        boolean canFall = true;
                        for (int i = 1; i < fallDist; i++) {
                            if (!MovementHelper.canWalkThrough(world, to.down(i))) {
                                canFall = false;
                                break;
                            }
                        }
                        if (canFall) {
                            return WALK_COST + fallDist * FALL_COST;
                        }
                    }
                }
            }
            return INF_COST;
        }

        double cost;

        // Diagonal movement
        if (isDiagonal) {
            BlockPos side1 = new BlockPos(fromX + move[0], fromY, fromZ);
            BlockPos side2 = new BlockPos(fromX, fromY, fromZ + move[2]);

            boolean canPassSide1 = MovementHelper.canFitAt(world, side1);
            boolean canPassSide2 = MovementHelper.canFitAt(world, side2);

            if (!canPassSide1 && !canPassSide2) {
                return INF_COST;
            }
            cost = DIAGONAL_COST;

            if (isAscending) {
                cost += JUMP_COST;
            } else if (isDescending) {
                cost += FALL_COST * Math.abs(move[1]);
            }
        }
        // Ascending (jumping up 1 block)
        else if (isAscending) {
            cost = JUMP_COST;
        }
        // Descending (drop down 1+ blocks)
        else if (isDescending) {
            int fallHeight = Math.abs(move[1]);

            // Check that the path is clear for falling
            for (int i = 0; i < fallHeight; i++) {
                BlockPos fallPos = new BlockPos(toX, fromY - i, toZ);
                if (!MovementHelper.canWalkThrough(world, fallPos)) {
                    return INF_COST;
                }
            }

            cost = WALK_COST + fallHeight * FALL_COST;
        }
        // Normal horizontal walk
        else {
            cost = WALK_COST;
        }

        return cost;
    }
```

(Note the old unconditional `canWalkThrough(to.y+1) && canWalkThrough(to.y+2)` block and the `horizDist >= 2` head check are gone; `from` variable was unused and is dropped.)

- [ ] **Step 4: Proper closed set and re-insertion in `findPath`**

Replace the body of `public List<BlockPos> findPath(World world, BlockPos start, BlockPos goal)` with:

```java
    public List<BlockPos> findPath(World world, BlockPos start, BlockPos goal) {
        calculating = true;

        PriorityQueue<PathNode> openSet = new PriorityQueue<>(
                Comparator.comparingDouble(n -> n.fCost)
        );
        Map<Long, PathNode> allNodes = new HashMap<>();
        Set<Long> closed = new HashSet<>();

        PathNode startNode = new PathNode(start.getX(), start.getY(), start.getZ(), goal);
        startNode.gCost = 0;
        startNode.fCost = startNode.hCost;
        openSet.add(startNode);
        allNodes.put(BlockPos.asLong(start.getX(), start.getY(), start.getZ()), startNode);

        PathNode closestNode = startNode;
        double closestDistance = startNode.hCost;

        int iterations = 0;

        while (!openSet.isEmpty() && calculating && iterations < maxIterations) {
            PathNode current = openSet.poll();

            // Lazy deletion: a node can sit in the queue multiple times with
            // stale priorities; only the first (best) poll is expanded.
            if (!closed.add(BlockPos.asLong(current.x, current.y, current.z))) continue;

            iterations++;

            if (current.hCost < closestDistance) {
                closestNode = current;
                closestDistance = current.hCost;
            }

            if (current.x == goal.getX() && current.y == goal.getY() && current.z == goal.getZ()) {
                calculating = false;
                return reconstructPath(current);
            }

            for (int[] move : moves) {
                int nx = current.x + move[0];
                int ny = current.y + move[1];
                int nz = current.z + move[2];

                long key = BlockPos.asLong(nx, ny, nz);
                if (closed.contains(key)) continue;

                double moveCost = calculateMoveCost(world, current.x, current.y, current.z, nx, ny, nz, move);
                if (moveCost >= INF_COST) continue;

                PathNode neighbor = allNodes.get(key);
                if (neighbor == null) {
                    neighbor = new PathNode(nx, ny, nz, goal);
                    allNodes.put(key, neighbor);
                }

                double tentativeG = current.gCost + moveCost;
                if (tentativeG < neighbor.gCost) {
                    neighbor.parent = current;
                    neighbor.gCost = tentativeG;
                    neighbor.fCost = tentativeG + neighbor.hCost;
                    openSet.add(neighbor); // re-insert; stale copies skipped via `closed`
                }
            }
        }

        calculating = false;

        if (closestNode != startNode && closestDistance < startNode.hCost) {
            return reconstructPath(closestNode);
        }

        return null;
    }
```

Add the missing imports at the top of the file: `java.util.HashSet`, `java.util.Set`.

- [ ] **Step 5: Y-safe smoothing**

Replace `smoothPath` and add the helper (keep `hasLineOfSight` as is):

```java
    /**
     * Smooth the path using line-of-sight checks. Only same-Y runs may be
     * merged: collapsing step-ups produced 2-block rises the executor cannot
     * climb.
     */
    public List<BlockPos> smoothPath(List<BlockPos> path) {
        if (path == null || path.size() <= 2) return path;

        List<BlockPos> smoothed = new ArrayList<>();
        smoothed.add(path.get(0));

        int current = 0;
        while (current < path.size() - 1) {
            int furthest = current + 1;

            for (int i = path.size() - 1; i > current + 1; i--) {
                if (isSameYRun(path, current, i) && hasLineOfSight(path.get(current), path.get(i))) {
                    furthest = i;
                    break;
                }
            }

            smoothed.add(path.get(furthest));
            current = furthest;
        }

        return smoothed;
    }

    private boolean isSameYRun(List<BlockPos> path, int from, int to) {
        int y = path.get(from).getY();
        for (int i = from + 1; i <= to; i++) {
            if (path.get(i).getY() != y) return false;
        }
        return true;
    }
```

- [ ] **Step 6: Compile**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew compileJava -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 7: Commit**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && git add src/main/java/ru/smole/addon/pathfinder/AStarPathfinder.java src/main/java/ru/smole/addon/pathfinder/PathNode.java && git commit -m "fix(pathfinder): traverse 2-tall tunnels, drop unexecutable gap jumps, add closed set, Y-safe smoothing

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014fQyM71qjdq872UfotD81P"
```

---

### Task 5: PathExecutor — strict reach check, movement-direction jumps, no blind forward, waypoint rotation output

**Files:**
- Modify: `src/main/java/ru/smole/addon/pathfinder/PathExecutor.java`

**Interfaces:**
- Consumes: `WalkMath.isWaypointReached(...)`, `WalkMath.computeWalkPitch(...)` from Task 2.
- Produces (used by Task 7): `MovementInput` without the `backward` field; `input.targetYaw`/`input.targetPitch` are now the authoritative walk rotation (yaw toward waypoint, pitch from `WalkMath.computeWalkPitch`).

- [ ] **Step 1: Remove dead recalculation machinery and `backward`**

In `PathExecutor.java`:
1. Delete fields `recalcAttempts`, `MAX_RECALC_ATTEMPTS`, `ticksSinceLastWaypoint`, `MAX_TICKS_PER_WAYPOINT` and the whole `needsRecalculation()` method.
2. Delete the lines that touch the removed fields elsewhere: in `setPath(...)` remove `this.ticksSinceLastWaypoint = 0;` and `this.recalcAttempts = 0; // Reset attempts on new path`; in `tick()` remove `ticksSinceLastWaypoint++;` and both `ticksSinceLastWaypoint = 0;` lines.
3. In `MovementInput`, delete `public boolean backward = false;`.
4. In `applyMovement(...)`, replace `mc.options.backKey.setPressed(input.backward);` with `mc.options.backKey.setPressed(false);`.

- [ ] **Step 2: Strict reach check via WalkMath**

In `tick()`, replace this block:

```java
        // More lenient reach check - consider reached if close horizontally and not too far vertically
        boolean reachedWaypoint = horizontalDist < reachDistance && verticalDist < 2.0;

        // Also consider reached if we're on the same block
        BlockPos playerBlock = mc.player.getBlockPos();
        if (playerBlock.equals(target) || playerBlock.equals(target.down())) {
            reachedWaypoint = true;
        }
```

with:

```java
        BlockPos playerBlock = mc.player.getBlockPos();
        boolean reachedWaypoint = WalkMath.isWaypointReached(
                playerBlock.equals(target), horizontalDist, verticalDist, reachDistance);
```

(The `target.down()` equivalence is intentionally gone — it "reached" ascend waypoints from below.)

- [ ] **Step 3: Stop walking blindly forward when far off-angle**

Replace the steering `else` branch:

```java
        } else {
            // Target is behind - move forward anyway (player should turn)
            input.forward = true;
        }
```

with:

```java
        } else {
            // Target is far off-angle: turn in place (the caller applies
            // input.targetYaw/targetPitch); walking now would leave the path.
        }
```

- [ ] **Step 4: Jump probe uses the movement direction, not the look direction**

Replace the gap-detection block inside the `if (allowJump)` section:

```java
            // Jump if there's a gap in front (air below the next block)
            if (mc.player.isOnGround() && horizontalDist > 1.0 && horizontalDist < 4.0) {
                // Check if there's a gap between player and target
                BlockPos playerFeet = mc.player.getBlockPos();
                BlockPos inFront = playerFeet.offset(mc.player.getHorizontalFacing());
                if (mc.world != null && !MovementHelper.isSafeToStandAt(mc.world, inFront)) {
                    // There's a gap - need to jump
                    shouldJump = true;
                }
            }
```

with:

```java
            // Jump if there's a gap toward the waypoint (probe the block in the
            // MOVEMENT direction — the look direction may briefly differ while
            // the turn catches up).
            if (mc.player.isOnGround() && horizontalDist > 1.0 && horizontalDist < 4.0) {
                BlockPos playerFeet = mc.player.getBlockPos();
                Direction moveDir = Math.abs(dx) > Math.abs(dz)
                        ? (dx > 0 ? Direction.EAST : Direction.WEST)
                        : (dz > 0 ? Direction.SOUTH : Direction.NORTH);
                BlockPos inFront = playerFeet.offset(moveDir);
                if (mc.world != null && !MovementHelper.isSafeToStandAt(mc.world, inFront)) {
                    shouldJump = true;
                }
            }
```

Add the import `net.minecraft.util.math.Direction`.

- [ ] **Step 5: Authoritative walk rotation output**

Replace the rotation-output block at the end of `tick()`:

```java
        // Calculate target rotation (for server-side rotation if needed)
        input.targetYaw = targetYaw;
        input.targetPitch = (float) -Math.toDegrees(Math.atan2(dy, horizontalDist));
```

with:

```java
        // Walk rotation: yaw toward the waypoint, mild pitch toward its top
        // face. The caller (SuperMiner.applyPathfindingMovement) applies these.
        input.targetYaw = targetYaw;
        input.targetPitch = WalkMath.computeWalkPitch(mc.player.getEyeY(), target.getY() + 1.0, horizontalDist);
```

- [ ] **Step 6: Compile and run the test suite**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: `BUILD SUCCESSFUL` (compiles; SweepAimController + WalkMath tests pass). Note: `SuperMiner.applyPathfindingMovement` still copies the old fields — it references `input.backward`; if compilation of `SuperMiner.java` fails on `backward`, apply the minimal interim fix there: delete the line `adjusted.backward = input.backward;` (Task 7 rewrites that method anyway).

- [ ] **Step 7: Commit**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && git add src/main/java/ru/smole/addon/pathfinder/PathExecutor.java src/main/java/ru/smole/addon/feature/SuperMiner.java && git commit -m "fix(pathfinder): strict waypoint reach, movement-direction jump probe, no blind forward, walk rotation output

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014fQyM71qjdq872UfotD81P"
```

(If `SuperMiner.java` needed no interim fix, drop it from `git add`.)

---

### Task 6: SuperMiner — sweep mining in the MINING state

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: `SweepAimController` API from Task 1 (constructor `(100, 100, 15f)`; `tick(...)`; `targetId()`; `NO_TARGET`; `reset()`).
- Produces: `collectAimCandidates()`, `computeJitter()`, `getCrosshairBlock()`, `mineBlockHold(boolean)` — all private to SuperMiner; Task 7 leaves them untouched.

All steps below are in `SuperMiner.java`. It cannot be unit-tested (Minecraft client classes); the gate is compilation + Task 8.

- [ ] **Step 1: Imports and fields**

1. Add imports:

```java
import java.util.EnumMap;
import java.util.Map;
import ru.smole.addon.feature.superminer.SweepAimController;
import ru.smole.addon.feature.superminer.pattern.EllipsePattern;
import ru.smole.addon.feature.superminer.pattern.HeartPattern;
import ru.smole.addon.feature.superminer.pattern.LimaconPattern;
import ru.smole.addon.feature.superminer.pattern.LissajousPattern;
import ru.smole.addon.feature.superminer.pattern.RandomPattern;
import ru.smole.addon.feature.superminer.pattern.SinePattern;
import ru.smole.addon.feature.superminer.pattern.SpiralPattern;
import ru.smole.addon.feature.superminer.pattern.ZigzagPattern;
```

2. In the "Runtime State" section: delete the fields `private int targetTicks = 0;` (under `// Target`) and `private float baseYaw, basePitch;` stays for now (Task 7 removes it — do NOT remove here, `updateWalkingRotation` still uses it). Add:

```java
    // Sweep mining
    private SweepAimController sweep;
    private final Map<PatternType, RotationPattern> patternCache = new EnumMap<>(PatternType.class);
```

3. Delete all remaining references to the deleted `targetTicks` field:
   - in `onActivate()`: the line `targetTicks = 0;`
   - in `tickIdle()`, `tickWalking()`, `tickReturning()`: each block
     ```java
         if (reachable != null) {
             targetBlock = reachable;
             targetTicks = 0;
             findNextTarget();
             setState(MinerState.MINING);
             tickMining();
             return;
         }
     ```
     becomes
     ```java
         if (reachable != null) {
             setState(MinerState.MINING);
             tickMining();
             return;
         }
     ```

4. In `onActivate()`: after the `pathExecutor` setup block, add:

```java
        sweep = new SweepAimController(MAX_TARGET_TICKS, 100, 15f);
        patternCache.clear();
```

   Leave the `baseYaw = serverYaw;` and `basePitch = MathHelper.clamp(serverPitch, -45, 45);` lines in `onActivate()` untouched — `updateWalkingRotation` still uses those fields until Task 7 removes both.

5. In `exitState(MinerState s)`, extend the `case MINING ->` block by adding at its end:

```java
                if (sweep != null) sweep.reset();
                targetBlock = null;
```

- [ ] **Step 2: Replace `tickMining()`**

Replace the entire `tickMining()` method with:

```java
    private void tickMining() {
        if (mc.player == null || mc.world == null) return;

        List<SweepAimController.Candidate> candidates = collectAimCandidates();

        if (candidates.isEmpty()) {
            targetBlock = null;
            if (blocksToMine.isEmpty()) {
                setState(MinerState.IDLE);
            } else {
                setState(MinerState.WALKING);
            }
            return;
        }

        float minP = minPitch.get().floatValue();
        float maxP = maxPitch.get().floatValue();

        if (rotate.get()) {
            float[] jitter = computeJitter();
            SweepAimController.Aim aim = sweep.tick(serverYaw, serverPitch,
                rotationSpeed.get().floatValue(), jitter[0], jitter[1], candidates);
            serverYaw = aim.yaw();
            serverPitch = MathHelper.clamp(aim.pitch(), minP, maxP);
            mc.player.setYaw(serverYaw);
            mc.player.setPitch(serverPitch);
            lastMiningYaw = serverYaw;
            lastMiningPitch = serverPitch;
        } else {
            // No mining rotation: track the vanilla crosshair, still keep a
            // target for the attack-key logic and render.
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            sweep.tick(serverYaw, serverPitch, rotationSpeed.get().floatValue(), 0f, 0f, candidates);
        }

        targetBlock = sweep.targetId() == SweepAimController.NO_TARGET
            ? null : BlockPos.fromLong(sweep.targetId());
        findNextTarget();

        if (pauseMiningWhileMoving.get() && isPlayerMoving()) {
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            return;
        }

        // Blacklist guard: never keep the attack key down while the crosshair
        // is over a block we are not allowed to break (instant-break servers
        // would destroy it the same tick).
        BlockPos crosshair = getCrosshairBlock();
        boolean crosshairSafe = crosshair == null || blocksToMine.contains(crosshair);

        if (mineMode.get() == MineMode.Hold) {
            mineBlockHold(targetBlock != null && crosshairSafe);
        } else if (crosshair != null && blocksToMine.contains(crosshair)) {
            mineBlockClick(crosshair);
        }

        if (useSneak.get() && mc.options != null) {
            mc.options.sneakKey.setPressed(true);
        }
    }
```

- [ ] **Step 3: Add `collectAimCandidates()` and `computeJitter()`**

Add these methods right after `tickMining()`:

```java
    private List<SweepAimController.Candidate> collectAimCandidates() {
        List<SweepAimController.Candidate> candidates = new ArrayList<>();
        if (mc.player == null || mc.world == null) return candidates;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();

        for (BlockPos pos : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq > rangeSq) continue;

            BlockState blockState = mc.world.getBlockState(pos);
            if (blockState.isAir()) continue;
            if (blockState.getHardness(mc.world, pos) < 0) continue;
            if (!isBlockAccessible(playerPos, pos)) continue;
            if (!isBlockReachable(eyePos, blockCenter)) continue;

            Vec3d aimPoint = getTargetPoint(pos);
            candidates.add(new SweepAimController.Candidate(
                pos.asLong(), getYaw(aimPoint), getPitch(aimPoint)));
        }
        return candidates;
    }

    private float[] computeJitter() {
        PatternType type = rotationPattern.get();
        if (type == PatternType.Direct) return new float[]{0f, 0f};

        RotationPattern pattern = patternCache.computeIfAbsent(type, this::createPattern);
        patternAngle += patternSpeed.get(); // unbounded on purpose: SpiralPattern needs a growing phase
        float halfWidth = (float) (patternWidth.get() / 2.0);
        float halfHeight = (float) (patternHeight.get() / 2.0);
        float[] offsets = pattern.calculate(patternAngle, halfWidth, halfHeight);
        offsets[1] = MathHelper.clamp(offsets[1], -halfHeight, halfHeight);
        return offsets;
    }

    private RotationPattern createPattern(PatternType type) {
        return switch (type) {
            case Ellipse -> new EllipsePattern();
            case Limacon -> new LimaconPattern();
            case Lissajous -> new LissajousPattern();
            case Spiral -> new SpiralPattern();
            case Zigzag -> new ZigzagPattern();
            case Random -> new RandomPattern();
            case Sine -> new SinePattern();
            case Heart -> new HeartPattern();
            case Direct -> (angle, halfWidth, halfHeight) -> new float[]{0f, 0f};
        };
    }
```

- [ ] **Step 4: Crosshair raycast + Hold refactor; delete the orbit machinery**

1. Replace `getBlockLookingAt()` with (rename + membership check removed — the caller decides):

```java
    private BlockPos getCrosshairBlock() {
        if (mc.player == null || mc.world == null) return null;

        Vec3d eyePos = mc.player.getEyePos();
        Vec3d lookVec = getVectorForRotation(serverPitch, serverYaw);
        Vec3d endPos = eyePos.add(lookVec.multiply(range.get()));

        BlockHitResult hitResult = mc.world.raycast(new RaycastContext(
            eyePos, endPos,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            mc.player
        ));

        return hitResult.getType() == HitResult.Type.BLOCK ? hitResult.getBlockPos() : null;
    }
```

2. Change `mineBlockHold`'s signature and gate from `private void mineBlockHold(BlockPos lookingAt)` to `private void mineBlockHold(boolean shouldHold)`, and replace the line `boolean hasReachable = targetBlock != null && isTargetValid();` with nothing — then change `if (hasReachable) {` to `if (shouldHold) {`. Everything else in the method stays byte-identical.

3. Delete these now-unused methods entirely: `updateMiningRotation()`, `applyPattern(RotationPattern)`, `applyDirectRotation()`, `isTargetValid()`, `findBestReachableBlockExcluding(BlockPos)`.

4. `findBestReachableBlock()` currently delegates to the deleted method. Replace it with a direct implementation (same logic, no exclusion):

```java
    private BlockPos findBestReachableBlock() {
        if (mc.player == null || mc.world == null || blocksToMine.isEmpty()) return null;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();

        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;

        for (BlockPos pos : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq > rangeSq) continue;
            if (distSq >= bestDistSq) continue;

            BlockState blockState = mc.world.getBlockState(pos);
            if (blockState.isAir()) continue;
            if (blockState.getHardness(mc.world, pos) < 0) continue;

            if (!isBlockAccessible(playerPos, pos)) continue;
            if (!isBlockReachable(eyePos, blockCenter)) continue;

            best = pos;
            bestDistSq = distSq;
        }

        return best;
    }
```

5. `patternAngle` declaration changes from `private double patternAngle = 0;` — keep as is (it is already a `double`; it just no longer wraps).

- [ ] **Step 5: Compile**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew compileJava -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: `BUILD SUCCESSFUL`. Common leftovers if it fails: a stray reference to `targetTicks`, `isTargetValid`, `getBlockLookingAt`, or `findBestReachableBlockExcluding` — all must be gone per the steps above. (`updateWalkingRotation`, `smoothLerpAngle`, `baseYaw`/`basePitch` are still present and referenced — that is expected until Task 7.)

- [ ] **Step 6: Commit**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && git add src/main/java/ru/smole/addon/feature/SuperMiner.java && git commit -m "feat(superminer): sweep-aim mining with blacklist crosshair guard and cached patterns

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014fQyM71qjdq872UfotD81P"
```

---

### Task 7: SuperMiner — walking rotation, pathfinder-free return, scan/visibility; delete empty accessor

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`
- Delete: `src/main/java/ru/smole/addon/mixin/IClientPlayerInteractionManagerAccessor.java` (0-byte placeholder, not registered in `smole-addon.json`)

**Interfaces:**
- Consumes: `MovementInput.targetYaw`/`targetPitch` from Task 5; `lerpAngle(float,float,float)` (existing private helper in SuperMiner).
- Produces: `turnToward(float, float)` private helper; final state of SuperMiner.

- [ ] **Step 1: Apply waypoint rotation in `applyPathfindingMovement`**

Replace the whole method with:

```java
    private void applyPathfindingMovement(PathExecutor.MovementInput input) {
        if (mc.options == null || mc.player == null) return;

        PathExecutor.MovementInput adjusted = new PathExecutor.MovementInput();
        adjusted.forward = input.forward;
        adjusted.strafe = input.strafe;
        adjusted.jump = allowJump.get() && input.jump;
        adjusted.sprint = input.sprint;
        pathExecutor.applyMovement(adjusted);

        // The executor steers relative to the body; somebody has to actually
        // turn the body toward the waypoint — this was the missing piece that
        // made path following walk off course. Skip the turn on the tick the
        // path finishes: tick() then returns a default input (targetYaw 0).
        if (pathExecutor.isActive()) {
            turnToward(input.targetYaw, input.targetPitch);
        }

        if (useSneak.get()) {
            mc.options.sneakKey.setPressed(true);
        }
    }

    /** Bounded-speed body turn used while WALKING/RETURNING (independent of the `rotate` setting). */
    private void turnToward(float targetYaw, float targetPitch) {
        float speed = rotationSpeed.get().floatValue();
        serverYaw = lerpAngle(mc.player.getYaw(), targetYaw, speed);
        serverPitch = lerpAngle(mc.player.getPitch(), targetPitch, speed);
        mc.player.setYaw(serverYaw);
        mc.player.setPitch(serverPitch);
    }
```

- [ ] **Step 2: Remove the ore-facing walk rotation**

1. In `tickWalking()`, replace:

```java
        if (usePathfinder.get() && autoWalk.get()) {
            handlePathfinding(walkTarget);
            // Pathfinder uses strafe-based movement, apply smooth rotation separately
            if (rotate.get()) {
                updateWalkingRotation(walkTarget);
                mc.player.setYaw(serverYaw);
                mc.player.setPitch(serverPitch);
            }
        } else {
```

with:

```java
        if (usePathfinder.get() && autoWalk.get()) {
            handlePathfinding(walkTarget);
        } else {
```

2. In `tickReturning()`, replace:

```java
        if (usePathfinder.get() && autoWalk.get()) {
            handlePathfinding(returnTarget);
            if (rotate.get()) {
                updateWalkingRotation(returnTarget);
                mc.player.setYaw(serverYaw);
                mc.player.setPitch(serverPitch);
            }
        } else {
```

with:

```java
        if (usePathfinder.get() && autoWalk.get()) {
            handlePathfinding(returnTarget);
        } else {
```

3. Delete the methods `updateWalkingRotation(BlockPos)` and `smoothLerpAngle(float, float, float)` entirely.

4. Delete the field `private float baseYaw, basePitch;` and its two assignments in `onActivate()` (`baseYaw = serverYaw;` and `basePitch = MathHelper.clamp(serverPitch, -45, 45);`).

- [ ] **Step 3: Return-to-area without the pathfinder**

1. In `shouldReturn()`, change:

```java
        if (!useArea.get() || !returnToArea.get() || !usePathfinder.get()) return false;
```

to:

```java
        if (!useArea.get() || !returnToArea.get()) return false;
```

2. Setting visibility — `returnToArea`: change `.visible(() -> usePathfinder.get() && useArea.get())` to `.visible(useArea::get)`.
3. Setting visibility — `maxReturnDistance`: change `.visible(() -> usePathfinder.get() && useArea.get() && returnToArea.get())` to `.visible(() -> useArea.get() && returnToArea.get())`.
4. In `scanBlocks()`, change `boolean includeAllInArea = useArea.get() && usePathfinder.get();` to `boolean includeAllInArea = useArea.get();` (WALKING needs out-of-range area blocks in the list regardless of how movement is executed).

- [ ] **Step 4: Setting descriptions/visibility for the sweep**

1. `rotationSpeed` setting: remove the line `.visible(() -> rotate.get() && rotationPattern.get() == PatternType.Direct)` and change its `.description(...)` to `"How fast the crosshair moves (degrees per tick). Governs the mining sweep and the walking turn."`.
2. `rotate` setting: change `.description(...)` to `"Rotate towards blocks while mining. Walking always rotates toward the path."`.

- [ ] **Step 5: Delete the empty accessor file**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && git rm src/main/java/ru/smole/addon/mixin/IClientPlayerInteractionManagerAccessor.java
```

- [ ] **Step 6: Full test run**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew test -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: `BUILD SUCCESSFUL`; all tests (SweepAimControllerTest, WalkMathTest) pass.

- [ ] **Step 7: Commit**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && git add src/main/java/ru/smole/addon/feature/SuperMiner.java && git commit -m "fix(superminer): rotate toward path waypoints, pathfinder-free return-to-area, drop empty accessor

Co-Authored-By: Claude Fable 5 <noreply@anthropic.com>
Claude-Session: https://claude.ai/code/session_014fQyM71qjdq872UfotD81P"
```

(`git rm` already staged the deletion, so it is included.)

---

### Task 8: Final verification and handoff notes

**Files:**
- No source changes (fix regressions here if the build reveals any).

- [ ] **Step 1: Full clean build (compile + tests + remap)**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && ./gradlew build -Dorg.gradle.java.home=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home
```
Expected: `BUILD SUCCESSFUL`; jar in `build/libs/`. If anything fails, fix and amend the responsible task's commit.

- [ ] **Step 2: Grep for leftovers**

Run:
```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon && grep -rn "heapIndex\|needsRecalculation\|updateMiningRotation\|updateWalkingRotation\|smoothLerpAngle\|isTargetValid\|findBestReachableBlockExcluding\|getBlockLookingAt\|PathNode.hash" src/main/java/
```
Expected: no output. Any hit is a missed deletion — fix it.

- [ ] **Step 3: Report the manual checklist (do NOT run runClient yourself)**

Report to the user that code work is done and list the manual `./gradlew runClient` checks from the spec:
1. Sweep: on an instant-break area, crosshair flows across blocks with LMB held, ~20 bps, no orbiting around one block.
2. Blacklist protection: a blacklisted block in the sweep path is not broken.
3. 2-tall tunnel: pathfinder walks through a 1x2 corridor.
4. Lava: pathfinder refuses to path across/into a lava pool.
5. Return-to-area works with `use-pathfinder` OFF.
6. Player turns toward waypoints while walking (no more walking backward/sideways off the path).
7. Recommended config: `mine-mode: Hold`, `rotate: on`, `use-pathfinder: on`, `allow-jump: on`.
