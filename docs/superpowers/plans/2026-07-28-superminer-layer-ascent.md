# SuperMiner Layer Ascent Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When jumping is enabled, SuperMiner sometimes leaves a finished layer by hopping one block up onto an adjacent ledge instead of always digging down.

**Architecture:** Fork the module's single existing vertical decision. `descendNow()` already fires once per layer to say "this layer is spent, dig down"; a new `maybeArmAscent()` intercepts that fork, and when a standable +1 ledge sits next to a mass worth working, a dice roll may commit to a one-block hop instead. Commitment is a single nullable field (`ascentTarget`) — no new `MinerState`. A dedicated ~25-line driver in `tickWalking()` performs the hop, because `moveToward`'s obstacle branch strafes sideways exactly when the body touches a ledge. All decision arithmetic lives in a new pure `AscentPolicy`; the world probes stay in `SuperMiner`, matching how `DescentDepthPolicy` and `directCorridorClear` are split today.

**Tech Stack:** Java 17+ source, Fabric / Meteor Client addon, Gradle wrapper, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-07-28-superminer-layer-ascent-design.md`

## Global Constraints

- **Build with JDK 21.** The machine default is JDK 25 and the project's Lombok 1.18.30 fails on it. Every Gradle invocation in this plan must carry `-Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"`.
- **Scope is `mineMode == Sweep && !useArea`.** Area mode must stay byte-for-byte identical. That exact boundary has already produced one multi-hour regression; never widen it.
- **Gated on `allow-jump`.** With `allow-jump` off, or `ascend-chance == 0`, behaviour must be identical to the current build.
- **Never climb above `cycleTopY`** (the highest feet-Y seen this mine cycle). An ascent only recovers height lost to descending.
- **The depth cap keeps absolute priority.** The `ascentTarget` guard goes *after* the `DescentDepthPolicy.capped` check in `computeDescendNow()`, never before.
- **Pure policy classes take no Minecraft types** — that is what makes them unit-testable in this repo.
- Tests live in `src/test/java/` mirroring `src/main/java/`, JUnit 5, class package-private, methods `snake_case` (see `DescentDepthPolicyTest`).

---

### Task 1: `AscentPolicy` — the decision

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/AscentPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/AscentPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `public static boolean AscentPolicy.shouldAscend(boolean layerDone, boolean ledgeFound, int upperMass, int minUpperMass, int ledgeY, int cycleTopY, boolean cooldownReady, int rollPct, int chancePct)` — Task 4 calls this.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/AscentPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AscentPolicyTest {

    // Baseline: layer done, ledge found at Y=97 under a cycle top of Y=100,
    // 12 wanted blocks above it (min 8), cooldown ready, 35% chance.
    private static boolean baseline(int rollPct) {
        return AscentPolicy.shouldAscend(true, true, 12, 8, 97, 100, true, rollPct, 35);
    }

    @Test
    void disabled_when_chance_is_zero() {
        // 0% = feature off: never ascends even with everything else satisfied.
        assertFalse(AscentPolicy.shouldAscend(true, true, 12, 8, 97, 100, true, 0, 0));
    }

    @Test
    void never_ascends_when_the_layer_is_not_done() {
        // The fork only exists at the "layer done -> descend" decision. A dense
        // face being mined must never be interrupted to go climbing.
        assertFalse(AscentPolicy.shouldAscend(false, true, 12, 8, 97, 100, true, 0, 35));
    }

    @Test
    void never_ascends_without_a_ledge() {
        assertFalse(AscentPolicy.shouldAscend(true, false, 12, 8, 97, 100, true, 0, 35));
    }

    @Test
    void never_ascends_when_the_upper_mass_is_too_thin() {
        // 7 < 8: not worth the hop, dig down instead.
        assertFalse(AscentPolicy.shouldAscend(true, true, 7, 8, 97, 100, true, 0, 35));
    }

    @Test
    void ascends_exactly_at_the_mass_threshold() {
        assertTrue(AscentPolicy.shouldAscend(true, true, 8, 8, 97, 100, true, 0, 35));
    }

    @Test
    void ceiling_blocks_a_ledge_above_the_cycle_top() {
        // Ledge at Y=101 with the cycle anchored at Y=100: the ascent may only
        // recover height lost to descending, never climb past the cycle top.
        assertFalse(AscentPolicy.shouldAscend(true, true, 12, 8, 101, 100, true, 0, 35));
    }

    @Test
    void ceiling_allows_a_ledge_exactly_at_the_cycle_top() {
        assertTrue(AscentPolicy.shouldAscend(true, true, 12, 8, 100, 100, true, 0, 35));
    }

    @Test
    void fails_closed_when_the_cycle_top_is_unanchored() {
        // Integer.MIN_VALUE = no anchor yet (fresh activation): no ceiling can be
        // enforced, so refuse rather than climb blind.
        assertFalse(AscentPolicy.shouldAscend(true, true, 12, 8, 97, Integer.MIN_VALUE, true, 0, 35));
    }

    @Test
    void never_ascends_while_cooling_down() {
        assertFalse(AscentPolicy.shouldAscend(true, true, 12, 8, 97, 100, false, 0, 35));
    }

    @Test
    void roll_below_the_chance_ascends() {
        // 34 < 35 -> up.
        assertTrue(baseline(34));
    }

    @Test
    void roll_at_or_above_the_chance_descends() {
        // 35 is NOT < 35 -> down. With rollPct drawn from nextInt(100), a chance
        // of 35 therefore fires on exactly 35 of the 100 possible rolls.
        assertFalse(baseline(35));
        assertFalse(baseline(99));
    }

    @Test
    void chance_of_one_hundred_always_ascends() {
        // nextInt(100) tops out at 99, so 100% must fire on every roll.
        assertTrue(AscentPolicy.shouldAscend(true, true, 12, 8, 97, 100, true, 99, 100));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

```bash
./gradlew test --tests "*AscentPolicyTest" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: FAIL — compilation error, `cannot find symbol: class AscentPolicy`.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/AscentPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Whether the miner should leave a finished layer by climbing ONE layer up onto
 * an adjacent ledge instead of digging down.
 *
 * <p>SuperMiner's vertical movement was one-way: {@link LayerDescentPolicy}
 * decided "this layer is spent" and the only outcome was to dig the floor. This
 * policy is the fork at that same decision — the layer is spent either way, so
 * the only question is which direction to leave it in. Because it is reachable
 * only at that fork, a dense wall face being mined at full speed can never be
 * interrupted to go climbing.
 *
 * <p>The roll ({@code rollPct} vs {@code chancePct}) is what makes the behaviour
 * read as human: sometimes up, sometimes down, with no fixed alternation for an
 * observer to lock onto. The caller draws the roll so this class stays
 * deterministic.
 *
 * <p>{@code ledgeY <= cycleTopY} is a hard ceiling: an ascent may only recover
 * height lost to descending, never climb above where the mine cycle started. An
 * unanchored {@code cycleTopY} ({@link Integer#MIN_VALUE}) fails closed.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes (mirrors
 * {@link DescentDepthPolicy} / {@link DigDownPolicy}). The ledge search and the
 * hop itself need the world and stay in {@code SuperMiner}.
 */
public final class AscentPolicy {

    private AscentPolicy() {}

    /**
     * @param layerDone     whether the existing descend gate says this layer is spent
     * @param ledgeFound    whether a standable ledge one block up was located
     * @param upperMass     wanted blocks at or above the ledge that would be in reach from it
     * @param minUpperMass  how much of that mass makes the hop worth it
     * @param ledgeY        feet Y of the candidate ledge
     * @param cycleTopY     tracked top of the current mine; {@link Integer#MIN_VALUE} = unanchored
     * @param cooldownReady whether the post-attempt cooldown has elapsed
     * @param rollPct       caller's dice roll, 0..99
     * @param chancePct     configured ascent chance in percent; {@code <= 0} disables
     * @return {@code true} to climb instead of descending
     */
    public static boolean shouldAscend(boolean layerDone,
                                       boolean ledgeFound,
                                       int upperMass, int minUpperMass,
                                       int ledgeY, int cycleTopY,
                                       boolean cooldownReady,
                                       int rollPct, int chancePct) {
        if (chancePct <= 0) return false;                  // feature off
        if (!layerDone || !ledgeFound || !cooldownReady) return false;
        if (cycleTopY == Integer.MIN_VALUE) return false;  // no anchor: fail closed
        if (ledgeY > cycleTopY) return false;              // ceiling
        if (upperMass < minUpperMass) return false;
        return rollPct < chancePct;
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

```bash
./gradlew test --tests "*AscentPolicyTest" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: PASS, 12 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/AscentPolicy.java \
        src/test/java/ru/smole/addon/feature/superminer/AscentPolicyTest.java
git commit -m "feat(superminer): AscentPolicy — decide when to climb a layer instead of digging down"
```

---

### Task 2: Setting, constants and state fields

Wiring scaffolding only. After this task the module compiles and the new setting is visible, but nothing reads `ascentTarget` yet, so behaviour is unchanged.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (imports ~line 53, constants ~line 210, setting ~line 594, fields ~line 1052, `onActivate` ~line 1338, `exitState` ~line 1494)

**Interfaces:**
- Consumes: `AscentPolicy` from Task 1 (imported here, first used in Task 4).
- Produces: fields `ascentTarget` (`BlockPos`, nullable), `ascentDeadline` (`int`), `ascentCooldownUntil` (`long`); setting `ascendChance` (`Setting<Integer>`); constants `ASCENT_MIN_UPPER_MASS`, `ASCENT_RANK_CAP`, `ASCENT_DEADLINE_TICKS`, `ASCENT_COOLDOWN_MS`, `ASCENT_RETRY_MS`. Tasks 3 and 4 use all of these.

- [ ] **Step 1: Add the import**

In the `ru.smole.addon.feature.superminer` import block, insert alphabetically — directly after `import ru.smole.addon.feature.superminer.AimSafety;` (line 54):

```java
import ru.smole.addon.feature.superminer.AscentPolicy;
```

- [ ] **Step 2: Add the constants**

Directly after `private static final int DESCEND_FLOOR_SOLID_MIN = 5;` (line 210):

```java
    // Layer ascent (see AscentPolicy /
    // docs/superpowers/specs/2026-07-28-superminer-layer-ascent-design.md): at the
    // same "layer done -> descend" fork the miner may instead hop ONE layer up onto
    // an adjacent ledge, when a standable ledge sits beside it and at least
    // ASCENT_MIN_UPPER_MASS wanted blocks remain at or above that ledge in reach.
    private static final int ASCENT_MIN_UPPER_MASS = 8;
    // Ledge candidates are ranked by that mass; stop counting once a candidate is
    // comfortably past the threshold. Bounds the ranking pass over blocksToMine
    // (up to 8 candidates x the scan set) in the dense case, which is the only
    // case where the set is large.
    private static final int ASCENT_RANK_CAP = 32;
    // Ticks a committed hop may take before it is abandoned (~2s; a one-block step
    // over at most 1.5 blocks of ground).
    private static final int ASCENT_DEADLINE_TICKS = 40;
    // After a SUCCESSFUL climb: stops back-to-back staircase runs.
    private static final long ASCENT_COOLDOWN_MS = 4000L;
    // After a rejected roll / missing ledge / abandoned hop: stops per-tick
    // re-evaluation of the same fork.
    private static final long ASCENT_RETRY_MS = 1500L;
```

- [ ] **Step 3: Add the setting**

Directly after the `maxDescentDepth` setting's closing `);` (line 594), before `useSneak`:

```java
    private final Setting<Integer> ascendChance = sgPathfinder.add(new IntSetting.Builder()
        .name("ascend-chance")
        .description("Chance, in percent, that a finished layer is left by climbing ONE layer UP onto an adjacent ledge instead of digging down - when a standable ledge is right next to you and there is still mass above it. 0 disables (always dig down, the old behaviour). Never climbs above the height the current mine cycle started at. Sweep mode, no fixed area.")
        .defaultValue(35)
        .min(0).max(100).sliderRange(0, 100)
        .visible(() -> mineMode.get() == MineMode.Sweep && !useArea.get()
            && usePathfinder.get() && autoWalk.get() && allowJump.get())
        .build()
    );
```

- [ ] **Step 4: Add the state fields**

Directly after `private int cycleTopY = Integer.MIN_VALUE;` (line 1052):

```java
    // Layer ascent (see AscentPolicy). A non-null ascentTarget means a hop onto
    // that ledge is COMMITTED: descendNow() yields so the floor stops being eaten,
    // and tickWalking drives the hop until the feet reach the ledge or the deadline
    // expires. ascentCooldownUntil is a wall-clock (nowMs) stamp gating the next
    // evaluation of the fork.
    private BlockPos ascentTarget = null;
    private int ascentDeadline = 0;
    private long ascentCooldownUntil = 0L;
```

- [ ] **Step 5: Reset on activate**

In `onActivate()`, directly after `cycleTopY = mc.player != null ? mc.player.getBlockPos().getY() : Integer.MIN_VALUE;` (line 1338):

```java
        ascentTarget = null;
        ascentDeadline = 0;
        ascentCooldownUntil = 0L;
```

- [ ] **Step 6: Clear on leaving WALKING**

A committed hop only lives inside WALKING. In `exitState`, in the `case WALKING, RETURNING ->` branch, directly after `pathCooldown = 0;` (line 1493):

```java
                // A committed ascent belongs to the walking state that drives it;
                // leaving WALKING for any reason abandons it rather than letting it
                // resume against a stale ledge on the next walk.
                ascentTarget = null;
                ascentDeadline = 0;
```

- [ ] **Step 7: Compile**

```bash
./gradlew compileJava \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL. (`ascentTarget` / `ascendChance` are written but not yet read — that is fine, Java does not warn on unused private fields here, and Tasks 3–4 read them.)

- [ ] **Step 8: Run the full suite to confirm nothing regressed**

```bash
./gradlew test \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: PASS, all tests green.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): ascend-chance setting + layer-ascent state fields"
```

---

### Task 3: Ledge search and the hop driver

Adds the geometry and the movement, wired into `tickWalking()` behind `ascentTarget != null`. Nothing sets `ascentTarget` yet, so behaviour is still unchanged — this task is reviewable purely as "is the hop mechanically correct".

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (new methods after `descendNow()`/`bandHasMass` ~line 2074; `tickWalking` ~line 3198)

**Interfaces:**
- Consumes: `ascentTarget`, `ascentDeadline`, `ascentCooldownUntil`, `ASCENT_RANK_CAP`, `ASCENT_DEADLINE_TICKS`, `ASCENT_COOLDOWN_MS`, `ASCENT_RETRY_MS` from Task 2; existing `cycleTopY`, `range`, `blocksToMine`, `turnTowardWalk(float,float)`, `nowMs()`, `diagnostics`.
- Produces: `private BlockPos findAscentLedge()` (nullable), `private int ascentUpperMass(BlockPos ledge)`, `private boolean tickAscentHop()`, `private void endAscent(long cooldownMs)`, and the field `diagWinAscents`. Task 4 calls `findAscentLedge` / `ascentUpperMass`; Task 5 reads `diagWinAscents`.

- [ ] **Step 1: Add the diagnostics counter field**

In the diagnostics field block (starting `private long diagWinStartMs = 0;`, line 1059), add alongside the other `diagWin*` counters:

```java
    private int diagWinAscents = 0;
```

- [ ] **Step 2: Add the ledge search**

Insert directly after `bandHasMass(int capY)` closes (line 2074), before `computeDescendNow()`:

```java
    /**
     * The best standable ledge exactly one block above the feet among the eight
     * horizontal neighbours, or null when none qualifies.
     *
     * <p>"Standable" is {@code isSafeToStandAt} at {@code (nx, feetY + 1, nz)}:
     * two blocks of clearance with solid ground below. Because the candidate sits
     * at {@code feetY + 1}, that solid ground <em>is</em> the step-up block, so no
     * separate step check is needed.
     *
     * <p>Candidates are ranked by how much wanted mass standing there would put in
     * reach ({@link #ascentUpperMass}); ties keep the first, so the choice is
     * deterministic. The {@code cycleTopY} ceiling is applied here as well as in
     * {@link AscentPolicy}, so a candidate above it never even gets counted.
     */
    private BlockPos findAscentLedge() {
        if (mc.player == null || mc.world == null) return null;
        if (cycleTopY == Integer.MIN_VALUE) return null;   // unanchored: fail closed

        BlockPos feet = mc.player.getBlockPos();
        int ledgeY = feet.getY() + 1;
        if (ledgeY > cycleTopY) return null;               // ceiling

        BlockPos best = null;
        int bestMass = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos ledge = new BlockPos(feet.getX() + dx, ledgeY, feet.getZ() + dz);
                if (!ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, ledge)) continue;
                int mass = ascentUpperMass(ledge);
                if (mass > bestMass) {
                    bestMass = mass;
                    best = ledge;
                }
            }
        }
        return best;
    }

    /** Wanted blocks at or above {@code ledge} that would be in reach from standing
     *  on it — the "is the layer above worth climbing to" input. Eye height on the
     *  ledge is {@code ledgeY + 1.62}, the same stand-spot eye probe
     *  {@link #findMiningPosition} uses. Counting stops at {@link #ASCENT_RANK_CAP}
     *  so the ranking pass stays bounded on a dense scan set. */
    private int ascentUpperMass(BlockPos ledge) {
        double rangeSq = range.get() * range.get();
        Vec3d ledgeEye = new Vec3d(ledge.getX() + 0.5, ledge.getY() + 1.62, ledge.getZ() + 0.5);
        int mass = 0;
        for (BlockPos pos : blocksToMine) {
            if (pos.getY() < ledge.getY()) continue;
            if (ledgeEye.squaredDistanceTo(Vec3d.ofCenter(pos)) > rangeSq) continue;
            if (++mass >= ASCENT_RANK_CAP) break;
        }
        return mass;
    }
```

- [ ] **Step 3: Add the hop driver**

Insert directly after `ascentUpperMass` from Step 2:

```java
    /**
     * Drive a committed one-layer hop onto {@link #ascentTarget}.
     *
     * <p>Returns true when this tick was fully handled. False means the ascent just
     * ended — arrived, expired, or the ledge is gone — and the caller should fall
     * through to the normal walking body, which then re-decides MINING vs WALKING
     * vs IDLE from the new elevation with the existing rules.
     *
     * <p>Deliberately <em>not</em> {@link #moveToward}: its obstacle branch releases
     * forwardKey and strafes sideways the moment {@code horizontalCollision} goes
     * true — which is exactly when the body touches the ledge — so the bot would
     * slide along the face instead of climbing it.
     */
    private boolean tickAscentHop() {
        if (mc.player == null || mc.world == null || mc.options == null) {
            ascentTarget = null;
            ascentDeadline = 0;
            return false;
        }

        double dx = ascentTarget.getX() + 0.5 - mc.player.getX();
        double dz = ascentTarget.getZ() + 0.5 - mc.player.getZ();
        double horizSq = dx * dx + dz * dz;

        // Arrived: standing at (or above) the ledge level, over its column.
        if (mc.player.getBlockPos().getY() >= ascentTarget.getY() && horizSq < 0.36) {
            if (diagnostics.get()) diagWinAscents++;
            endAscent(ASCENT_COOLDOWN_MS);
            return false;
        }

        // Timed out, or the ledge was mined / changed under us: hand back to the
        // normal walk path rather than mashing forward at a spot that is gone.
        if (--ascentDeadline <= 0
                || !ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, ascentTarget)) {
            endAscent(ASCENT_RETRY_MS);
            return false;
        }

        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        turnTowardWalk(targetYaw, WalkMath.computeWalkPitch(
            mc.player.getEyeY(), ascentTarget.getY() + 1.0, Math.sqrt(horizSq)));

        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        // Sneak would refuse to walk off the current edge, which is half of a hop.
        mc.options.sneakKey.setPressed(false);

        // Face first, then walk into the ledge with jump held. No strafe.
        boolean facing = WalkMath.facingHeading(mc.player.getYaw(), targetYaw, 30f);
        mc.options.forwardKey.setPressed(facing);
        mc.options.jumpKey.setPressed(facing && mc.player.isOnGround());
        return true;
    }

    /** End a committed ascent, release its keys and start the given cooldown. */
    private void endAscent(long cooldownMs) {
        ascentTarget = null;
        ascentDeadline = 0;
        ascentCooldownUntil = nowMs() + cooldownMs;
        if (mc.options != null) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
        }
    }
```

- [ ] **Step 4: Wire the driver into `tickWalking`**

In `tickWalking()`, directly after the null guard `if (mc.player == null || mc.world == null) return;` (line 3198) and before `BlockPos walkTarget = findWalkTarget();`:

```java
        // A committed layer hop owns the movement until it lands or expires; when
        // it ends it falls through to the normal walk decision below.
        if (ascentTarget != null && tickAscentHop()) return;
```

- [ ] **Step 5: Compile and run the full suite**

```bash
./gradlew build \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL, all tests green. If `WalkMath` does not resolve, qualify it as `ru.smole.addon.pathfinder.WalkMath` — `moveToward` (`SuperMiner.java:3731`) already uses the short name, so the import should be present.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): ledge search + one-layer hop driver (not yet armed)"
```

---

### Task 4: Arm the fork

The behaviour change. Everything before this was inert.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (`computeDescendNow` ~line 2095, new `maybeArmAscent` after `findAscentLedge`, `tickMining` Sweep branch ~line 2361)

**Interfaces:**
- Consumes: `AscentPolicy.shouldAscend(...)` (Task 1); `findAscentLedge()`, `ascentUpperMass(BlockPos)` (Task 3); `ascentTarget`, `ascentDeadline`, `ascentCooldownUntil`, `ascendChance`, `ASCENT_MIN_UPPER_MASS`, `ASCENT_DEADLINE_TICKS`, `ASCENT_RETRY_MS` (Task 2); existing `descendNow()`, `descendNowValid`, `releaseCreepForward()`, `setState(MinerState)`, `tickWalking()`, `nowMs()`.
- Produces: `private boolean maybeArmAscent()`.

**Ordering trap to check while implementing:** `setState(newState)` (`SuperMiner.java:1453`) calls `exitState(state)` on the **old** state. `maybeArmAscent` runs with `state == MINING`, so `setState(WALKING)` exits MINING and the `ascentTarget = null` added to `exitState`'s WALKING branch in Task 2 does **not** fire. If that ever inverts, the feature silently disarms itself on the tick it arms.

- [ ] **Step 1: Make `computeDescendNow` yield to a committed ascent**

In `computeDescendNow()`, directly after the depth-cap block closes (line 2095, the `}` closing `if (!useArea.get() && maxDescentDepth.get() > 0) {`) and before the `// Thin upper layer?` comment:

```java
        // A committed layer hop replaces this descent: stop eating the floor so the
        // ledge we are about to stand on does not get mined out from under the plan.
        // Placed AFTER the depth cap deliberately — the cap keeps absolute priority,
        // and when it is suppressing descent this fork is never reached anyway.
        if (ascentTarget != null) return false;
```

- [ ] **Step 2: Add the arming method**

Insert directly after `findAscentLedge()` closes (added in Task 3), before `ascentUpperMass`:

```java
    /**
     * Layer-ascent fork. At the moment {@link #descendNow()} says "this layer is
     * spent, dig down", roll instead for a ONE-layer hop onto an adjacent ledge
     * (see {@link AscentPolicy}). Reachable only at that fork, so a dense wall face
     * is never interrupted to go climbing — the property that keeps BPS intact.
     *
     * <p>Free-Sweep only: {@code computeDescendNow} already returns false outside
     * Sweep, so {@code descendNow()} below is the mode gate; {@code useArea} and
     * {@code allowJump} are checked explicitly.
     *
     * @return true when a hop was armed and this tick was handed to
     *         {@link #tickWalking()}; the caller must return immediately.
     */
    private boolean maybeArmAscent() {
        if (ascentTarget != null) return false;                    // already climbing
        if (ascendChance.get() <= 0) return false;                 // feature off
        if (useArea.get() || !allowJump.get()) return false;
        if (mc.player == null || mc.world == null) return false;

        long now = nowMs();
        if (now < ascentCooldownUntil) return false;
        if (!descendNow()) return false;                           // not at the fork

        BlockPos ledge = findAscentLedge();
        boolean ascend = AscentPolicy.shouldAscend(
            true,                                                  // descendNow() above
            ledge != null,
            ledge == null ? 0 : ascentUpperMass(ledge),
            ASCENT_MIN_UPPER_MASS,
            ledge == null ? 0 : ledge.getY(),
            cycleTopY,
            true,                                                  // cooldown checked above
            ThreadLocalRandom.current().nextInt(100),
            ascendChance.get());

        if (!ascend) {
            // Rejected: back off briefly so the fork is not re-rolled every tick,
            // and let descendNow() stay true — the bot digs down, as before.
            ascentCooldownUntil = now + ASCENT_RETRY_MS;
            return false;
        }

        ascentTarget = ledge;
        ascentDeadline = ASCENT_DEADLINE_TICKS;
        // The memoized descendNow() == true above is now stale: we go UP, not down.
        // Every later reader this tick must see the guard added to computeDescendNow.
        descendNowValid = false;
        releaseCreepForward();
        targetBlock = null;
        setState(MinerState.WALKING);
        tickWalking();
        return true;
    }
```

- [ ] **Step 3: Call it from the Sweep branch of `tickMining`**

In `tickMining()`, inside the `if (mineMode.get() == MineMode.Sweep && rotate.get())` block: after the stall-watchdog `if (mineStallTicks >= ... ) { ... return; }` closes (line 2360) and before the `// Speed-first straggler abandonment` comment:

```java
            // Layer ascent fork: where the layer-done decision would dig down, it
            // may instead hop one layer UP onto an adjacent ledge. Placed before the
            // straggler check so a thinning layer resolves as "climb" or "descend"
            // before it can resolve as "trek somewhere else".
            if (maybeArmAscent()) return;
```

- [ ] **Step 4: Verify the off-switch is exact**

Read back the three gates and confirm each independently disables the feature with no other code path touched: `ascendChance.get() <= 0`, `useArea.get()`, `!allowJump.get()`. Confirm `computeDescendNow`'s new guard sits *after* the `DescentDepthPolicy.capped` block, not before.

```bash
grep -n "ascentTarget != null\|maybeArmAscent\|DescentDepthPolicy.capped" \
  src/main/java/ru/smole/addon/feature/SuperMiner.java
```

Expected: the `ascentTarget != null` guard inside `computeDescendNow` reports a **higher** line number than `DescentDepthPolicy.capped`.

- [ ] **Step 5: Build and run the full suite**

```bash
./gradlew build \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL, all tests green.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): arm the layer-ascent fork at the descend decision"
```

---

### Task 5: Diagnostics readout

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (`diagTick` ~lines 1851–1868)

**Interfaces:**
- Consumes: `diagWinAscents` (Task 3), `ascentTarget`, `ascentCooldownUntil` (Task 2).
- Produces: nothing consumed by later tasks.

- [ ] **Step 1: Build the readout string**

In `diagTick()`, directly after the `depthStr` assignment closes (line 1854) and before the `ChatUtils.info(` call:

```java
        // Layer-ascent readout: successful climbs this window, plus what the fork is
        // doing right now — "on" while a hop is committed, "cd" while cooling down
        // after one, "-" when it is free to fire.
        String ascState = ascentTarget != null ? "on"
            : (nowMs() < ascentCooldownUntil ? "cd" : "-");
```

- [ ] **Step 2: Add the token to the format string and args**

Change the format string's `... reseed %d depth %s | cand~%.1f ...` to insert `asc %d/%s` after `depth %s`:

```java
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "stall %d | state M%d W%d I%d flips %d | fwd %d%% front %d%% reseed %d depth %s asc %d/%s | cand~%.1f | stuck %d/%d",
            elapsed / 1000.0, bps, diagWinBrokeDown, diagWinBrokeFlat, easesPerBlock,
            diagWinSnaps, diagWinTransitions,
            diagWinStallTicks, diagWinMiningTicks, diagWinWalkingTicks, diagWinIdleTicks,
            diagWinStateFlips, fwdPct, frontPct, diagWinReseeds, depthStr, diagWinAscents, ascState,
            avgCand, diagWinStuckExcluded, stuckBlocks.size());
```

- [ ] **Step 3: Reset the counter at window end**

In the reset block at the bottom of `diagTick()`, change line 1868 to also clear the new counter:

```java
        diagWinStuckExcluded = diagWinFrontDrillTicks = diagWinReseeds = diagWinAscents = 0;
```

- [ ] **Step 4: Build and run the full suite**

```bash
./gradlew build \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL, all tests green. Confirm the format string has exactly as many `%` conversions as arguments (21 each) — a mismatch throws at runtime, not compile time.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): asc n/state token in the diag line"
```

---

## In-Game Verification (manual, after Task 5)

Not automatable — the ledge search and the hop need a live world. Run in the wool mine on the grind server.

**Setup:** free-Sweep (`mine-mode = Sweep`, `use-area` off), `use-pathfinder` on, `auto-walk` on, `allow-jump` on, `ascend-chance = 35`, `diagnostics` on.

**Expect:**
- When a layer finishes, the bot sometimes steps up onto a neighbouring ledge and resumes mining from there, and sometimes digs down as before. No fixed alternation.
- `asc n/-` in the diag line increments occasionally; `asc 0/on` appears for at most ~2 s at a time.
- `depth d/5` stays within the cap — the ascent must not let the bot drift above the cycle top.
- BPS on a dense face is unchanged from the pre-change build (the fork cannot fire while a wall is being eaten).
- No hopping in place, no sliding sideways along a face, no staircase runs of back-to-back climbs.

**Regression check:** set `ascend-chance = 0` and confirm behaviour is identical to the current build. Then set `use-area` on and confirm area mode is unaffected.

**If the hop wedges** (repeated `asc 0/cd` with no successful climbs): the 40-tick deadline is firing. Check whether `use-sneak` is fighting the hop, and whether the chosen ledge is a diagonal the body cannot reach in a straight line.
