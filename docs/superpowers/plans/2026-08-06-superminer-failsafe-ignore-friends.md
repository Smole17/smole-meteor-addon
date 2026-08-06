# Failsafe ignores Meteor friends — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A player in Meteor's friends list no longer trips SuperMiner's `failsafe-player-nearby` detector, behind a new `failsafe-ignore-friends` toggle that is on by default.

**Architecture:** One predicate added to `SuperMinerFailsafe.checkProximity`, the Minecraft-facing half of the failsafe layer, which already builds the list of nearby entity ids that the pure `ProximityProbe` consumes. A friend is dropped from that list, so the probe's dwell clock never sees them. The probe itself is not touched: its opening `retainAll` already discards the accumulated dwell of anyone absent from the list.

**Tech Stack:** Java 17+ source, Fabric / Minecraft 1.21.11, Meteor Client 1.21.11-SNAPSHOT (`meteordevelopment.meteorclient.systems.friends.Friends`), Gradle wrapper, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-08-06-superminer-failsafe-ignore-friends-design.md`

## Global Constraints

- **Build with JDK 21, never the machine default.** Every Gradle command in this plan must carry `-Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"`. The default `java` here is JDK 25, and this project's Lombok 1.18.30 dies during annotation-processor init on it with `NoSuchFieldException: com.sun.tools.javac.code.TypeTag :: UNKNOWN`.
- **Meteor persists a setting by its group name plus its own name, and renders settings in declaration order.** Do not rename, reorder, or move any existing setting in `MinerSettings` — each of those silently resets that value to its default on every existing installation. The new setting is *appended after* `failsafeProximityCheck`; nothing already there moves.
- **`SuperMinerFailsafe.Config` is a positional record.** The new component goes directly after `proximityCheck`, and the matching argument in `SuperMiner.failsafeConfig()` must move to the same position. Getting these out of step compiles fine only if the neighbouring types differ — here `proximityCheck` and `ignoreFriends` are both `boolean`, so a misplacement is silent. Check the position, not just the count.
- **No new unit test.** This is the spec's stated decision, not an oversight: the code lives in a class its own javadoc calls "deliberately only plumbing", it cannot be instantiated without a `MinecraftClient`, and the sole pure fragment (`!isFriend`) is a tautology. `ProximityProbeTest` already covers the eviction behaviour the change relies on. Do not add a mock-heavy test to satisfy habit.

---

## File Structure

| File | Change | Responsibility |
|---|---|---|
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` | Modify | Declares the `failsafeIgnoreFriends` knob and its GUI visibility |
| `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java` | Modify | Carries the flag in `Config`; applies the filter in `checkProximity` |
| `src/main/java/ru/smole/addon/feature/SuperMiner.java` | Modify | Passes the setting into the per-tick `Config` |
| `src/main/java/ru/smole/addon/feature/superminer/failsafe/ProximityProbe.java` | Modify | Javadoc only — records that friends never reach it |

All four changes are one deliverable: the setting alone is dead, and the `Config` component alone does not compile until its call site is updated. They ship as a single task and a single commit.

---

### Task 1: The friend exemption

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` (field declaration near line 105; builder near line 488)
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java` (record component near line 56; `checkProximity` at lines 489-502)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (`failsafeConfig()` at lines 745-772)
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/ProximityProbe.java` (class javadoc, lines 6-16)
- Test: none — see Global Constraints

**Interfaces:**
- Consumes: `Friends.get().isFriend(PlayerEntity)` from Meteor — already used in this repo at `src/main/java/ru/smole/addon/feature/RightAura.java:339` via its inverse `shouldAttack`. `MinerSettings.failsafe` and `MinerSettings.failsafeProximityCheck`, both `Setting<Boolean>`, for the visibility predicate.
- Produces: `MinerSettings.failsafeIgnoreFriends` — a `public final Setting<Boolean>`. `SuperMinerFailsafe.Config.ignoreFriends()` — a `boolean` accessor, the sixth component of the record.

---

- [ ] **Step 1: Declare the setting field in `MinerSettings`**

In the `// --- Failsafe ---` block, immediately after the `failsafeProximityCheck` declaration (line 105):

```java
    public final Setting<Boolean> failsafeProximityCheck;
    public final Setting<Boolean> failsafeIgnoreFriends;
    public final Setting<Boolean> failsafeWorldChangeCheck;
```

- [ ] **Step 2: Build the setting, immediately after the `failsafeProximityCheck` builder**

The builder block currently ending at line 494 is followed by `failsafeWorldChangeCheck`. Insert between them:

```java
        failsafeIgnoreFriends = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-ignore-friends")
            .description("Do not count players on your Meteor friends list toward failsafe-player-nearby. The detector exists to catch somebody watching, and a friend standing in a shared mine is the one nearby player who is not that. Note that Meteor matches a friend by NAME, not by UUID: on a server with nick or disguise plugins a stranger wearing a friend's name inherits the exemption, so turn this off there.")
            .defaultValue(true)
            .visible(() -> failsafe.get() && failsafeProximityCheck.get())
            .build()
        );
```

The visibility predicate is stricter than the `.visible(failsafe::get)` used by every other row in this group, and that is deliberate: those rows are independent detectors, while this one only modifies `failsafe-player-nearby`, which is itself off by default. Showing it while that check is off would advertise a knob that changes nothing.

- [ ] **Step 3: Add the `ignoreFriends` component to `SuperMinerFailsafe.Config`**

In the record header, directly after `proximityCheck` (line 56):

```java
        boolean proximityCheck,
        /** Skip players on Meteor's friends list when deciding who is standing
         *  nearby. Only meaningful while {@link #proximityCheck} is on. */
        boolean ignoreFriends,
        boolean worldChangeCheck,
```

- [ ] **Step 4: Pass the setting through `SuperMiner.failsafeConfig()`**

In the constructor call at lines 746-771, directly after the `cfg.failsafeProximityCheck.get()` argument (line 751):

```java
            cfg.failsafeProximityCheck.get(),
            cfg.failsafeIgnoreFriends.get(),
            cfg.failsafeWorldChangeCheck.get(),
```

Both arguments are `boolean`, so a wrong position here compiles cleanly and silently swaps two flags. Confirm the new line sits between the proximity and world-change arguments before moving on.

- [ ] **Step 5: Import `Friends` in `SuperMinerFailsafe`**

The import block ends at line 18 with the `net.minecraft` imports. Meteor imports sort before them; add at the top of the third-party group, matching the ordering used in `RightAura.java`:

```java
import meteordevelopment.meteorclient.systems.friends.Friends;
import net.minecraft.client.MinecraftClient;
```

- [ ] **Step 6: Apply the filter in `checkProximity`**

Replace the loop body at lines 495-498. Before:

```java
        for (AbstractClientPlayerEntity other : mc.world.getPlayers()) {
            if (other == self) continue;
            if (other.squaredDistanceTo(self) <= radiusSq) nearby.add(other.getId());
        }
```

After:

```java
        for (AbstractClientPlayerEntity other : mc.world.getPlayers()) {
            if (other == self) continue;
            if (other.squaredDistanceTo(self) > radiusSq) continue;
            // The distance test gates the friends lookup, never the reverse.
            // getPlayers() is every player on the server, while isFriend is a
            // linear scan of the friends list with a string compare per entry;
            // only the handful actually inside the radius pay for it.
            if (cfg.ignoreFriends() && Friends.get().isFriend(other)) continue;
            nearby.add(other.getId());
        }
```

Use `isFriend`, not `RightAura`'s `shouldAttack` — the same call with the sense flipped. The question here is "is this person a friend", and `!shouldAttack` would read as combat logic inside a detector that has nothing to do with combat.

- [ ] **Step 7: Record the exemption in `ProximityProbe`'s javadoc**

The class javadoc's last paragraph (lines 14-15) currently reads:

```java
 * <p>Pure; the caller supplies the entity ids currently inside the radius, so the
 * distance test and the entity list stay on the Minecraft side.
```

Extend it, so the rule is visible where the dwell rule is read:

```java
 * <p>Pure; the caller supplies the entity ids currently inside the radius, so the
 * distance test and the entity list stay on the Minecraft side. Friends are filtered
 * out there too and never appear here at all — which is also why a player added to
 * the friends list mid-dwell simply loses their accumulated time: they drop out of
 * the supplied list, and the {@code retainAll} below evicts them like anyone who
 * walked away.
```

- [ ] **Step 8: Compile**

```bash
./gradlew compileJava -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: `BUILD SUCCESSFUL`. A failure naming `Config` means the argument list in Step 4 is the wrong length; a failure naming `Friends` means Step 5 was skipped.

- [ ] **Step 9: Run the full suite**

```bash
./gradlew build -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: `BUILD SUCCESSFUL`, with the existing tests green — `ProximityProbeTest` in particular, which must be unaffected. Do not report success without reading the actual output.

- [ ] **Step 10: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java \
        src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java \
        src/main/java/ru/smole/addon/feature/superminer/failsafe/ProximityProbe.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): a friend standing in the mine is not somebody watching"
```

Stage exactly these four paths. The working tree carries unrelated in-flight work; `git add -A` would sweep it into this commit.

---

## Manual verification

The unit suite cannot reach this code, so the behaviour is confirmed in game. Run:

```bash
./gradlew runClient -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

1. Turn on `failsafe` and `failsafe-player-nearby`. Confirm `failsafe-ignore-friends` appears in the group only while both are on, and disappears when `failsafe-player-nearby` is switched off.
2. Add a second player to Meteor's friends list. Have them stand within 4 blocks for more than the 6-second hold (`FS_PLAYER_RADIUS` / `FS_PLAYER_HOLD_MS`, `SuperMiner.java:79-80`). Expected: nothing trips, no `SuperMiner failsafe: player nearby` line in chat.
3. With the friend still standing there, have a non-friend join them past the hold. Expected: the failsafe commits normally — one exempt player must not shield the rest.
4. Switch `failsafe-ignore-friends` off with the friend still standing there. Expected: they trip only after a fresh full hold, not immediately — the dwell restarts rather than crediting the exempt time.
