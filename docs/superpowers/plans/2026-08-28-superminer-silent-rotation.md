# SuperMiner Silent Rotation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a `Silent` rotation mode in which SuperMiner's aim reaches the server only inside `ServerboundMovePlayerPacket`, leaving the camera to its owner.

**Architecture:** `HeadDriver` keeps its whole humanising pipeline but, in Silent, publishes the result to a static `ServerAim` instead of writing `mc.player`. A `LocalPlayer` mixin redirects the two rotation reads inside `sendPosition` to that value, and rotates the move vector in `modifyInput` so walking still follows the aim. Because nothing writes the player, `mc.hitResult` no longer points at the target, so the miner drives `MultiPlayerGameMode` itself with a position and face from its own raytrace.

**Tech Stack:** Java 25, Fabric Loom, Minecraft 26.2 (official names, no refmap), Meteor Client 26.2-SNAPSHOT, SpongePowered Mixin, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-08-28-superminer-silent-rotation-design.md`

## Global Constraints

- **Java 25** toolchain; build with `./gradlew build`, test with `./gradlew test`.
- **26.2 ships unobfuscated and this addon builds without a refmap.** Every mixin
  name — `@Shadow`, `method = "..."`, `@At(target = "...")` — must match the
  target class literally. javac never checks them; `MixinTargetNamesTest` does.
- **`Client` mode must stay byte-identical.** Every task keeps the default path
  working; a reviewer rejects any task that changes behaviour with
  `rotation-mode` on `Client`.
- **No copied vanilla method bodies** in the new mixin. Redirect and inject only.
- **Test style:** pure policy class + JUnit 5 with `@DisplayName` sentences, as
  in `src/test/java/ru/smole/addon/feature/superminer/`. Classes that touch
  `Minecraft` are not unit-tested; the decision inside them is extracted until
  it is testable.
- **Silent is not usable until Task 6.** Tasks 1-5 land inert or partial; that
  is expected, and `Client` covers the gap.

---

### Task 1: The aim source and the mode setting

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/RotationMode.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/runtime/ServerAim.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` (field beside `rotate`, line 68; construction beside `rotate`, line 355)
- Test: `src/test/java/ru/smole/addon/feature/superminer/ServerAimTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `RotationMode.Client` / `RotationMode.Silent`;
  `ServerAim.active()`, `ServerAim.yaw(float fallback)`,
  `ServerAim.pitch(float fallback)`, `ServerAim.publish(float yaw, float pitch)`,
  `ServerAim.release()`; `MinerSettings.rotationMode` and
  `MinerSettings.silent()`.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superminer/ServerAimTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.smole.addon.feature.superminer.runtime.ServerAim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one answer to "where is this client aiming, as the server sees it".
 *
 * <p>The fallback is a parameter rather than a read of {@code mc.player} so the class
 * carries no Minecraft dependency and the Client path is provably the old one: inactive
 * means "hand back exactly what the caller already had".
 */
class ServerAimTest {

    @BeforeEach
    void clear() {
        ServerAim.release();
    }

    @Test
    @DisplayName("inactive hands back the caller's own rotation, unchanged")
    void inactiveIsTheIdentity() {
        assertFalse(ServerAim.active());
        assertEquals(137.5f, ServerAim.yaw(137.5f), 1e-6);
        assertEquals(-42f, ServerAim.pitch(-42f), 1e-6);
    }

    @Test
    @DisplayName("a published aim overrides the fallback until it is released")
    void publishedAimWins() {
        ServerAim.publish(90f, 30f);

        assertTrue(ServerAim.active());
        assertEquals(90f, ServerAim.yaw(137.5f), 1e-6);
        assertEquals(30f, ServerAim.pitch(-42f), 1e-6);

        ServerAim.release();

        assertFalse(ServerAim.active());
        assertEquals(137.5f, ServerAim.yaw(137.5f), 1e-6);
    }

    @Test
    @DisplayName("a non-finite aim is refused rather than shipped to the server")
    void garbageNeverBecomesAPacket() {
        // AimSafety.isWritable already refuses these before mc.player is written; the same
        // bar applies here, because in Silent this value IS the packet.
        ServerAim.publish(Float.NaN, 0f);
        assertFalse(ServerAim.active());

        ServerAim.publish(0f, Float.POSITIVE_INFINITY);
        assertFalse(ServerAim.active());
    }

    @Test
    @DisplayName("a refused publish leaves the previous aim standing")
    void garbageDoesNotClobberAGoodAim() {
        ServerAim.publish(12f, 3f);
        ServerAim.publish(Float.NaN, Float.NaN);

        assertTrue(ServerAim.active());
        assertEquals(12f, ServerAim.yaw(0f), 1e-6);
        assertEquals(3f, ServerAim.pitch(0f), 1e-6);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests '*ServerAimTest*'`
Expected: FAIL — compilation error, `package ru.smole.addon.feature.superminer.runtime.ServerAim does not exist`.

- [ ] **Step 3: Write the enum**

`src/main/java/ru/smole/addon/feature/superminer/RotationMode.java`:

```java
package ru.smole.addon.feature.superminer;

/** How the miner's aim reaches the server. See {@code ServerAim}. */
public enum RotationMode {
    /** The miner turns the player: the camera follows and vanilla breaks what the crosshair is on. */
    Client,
    /** The aim leaves only in the movement packet: the camera stays the player's own. */
    Silent
}
```

- [ ] **Step 4: Write the aim source**

`src/main/java/ru/smole/addon/feature/superminer/runtime/ServerAim.java`:

```java
package ru.smole.addon.feature.superminer.runtime;

/**
 * Where this client is aiming, as the SERVER sees it.
 *
 * <p>In {@code Client} mode that is simply the player's own rotation, because the miner
 * turns the player and {@code sendPosition} ships what it finds. In {@code Silent} nothing
 * writes the player, so this is the only place the aim exists: {@code LocalPlayerMixin}
 * reads it when the movement packet is built, and every caller that used to ask
 * {@code mc.player.getYRot()} "where am I looking" asks here instead.
 *
 * <p>The fallback is a parameter, never a read of {@code mc.player} inside this class. That
 * keeps the class free of Minecraft — it is unit-tested — and makes the Client path the
 * identity rather than a re-derivation of it.
 *
 * <p>Static because the mixin has no other way to reach the module, and {@code volatile}
 * because publish happens on the render thread ({@code HeadDriver.applyFrame}) while the
 * read happens on the client tick thread.
 */
public final class ServerAim {

    private static volatile boolean active;
    private static volatile float yaw;
    private static volatile float pitch;

    private ServerAim() {}

    public static boolean active() {
        return active;
    }

    public static float yaw(float fallback) {
        return active ? yaw : fallback;
    }

    public static float pitch(float fallback) {
        return active ? pitch : fallback;
    }

    /** Take over the outgoing rotation. A non-finite pair is refused, not shipped. */
    public static void publish(float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) return;
        ServerAim.yaw = yaw;
        ServerAim.pitch = pitch;
        active = true;
    }

    /** Hand the outgoing rotation back to the player: module off, mode Client, or stood down. */
    public static void release() {
        active = false;
    }
}
```

- [ ] **Step 5: Run test to verify it passes**

Run: `./gradlew test --tests '*ServerAimTest*'`
Expected: PASS, 4 tests.

- [ ] **Step 6: Add the setting**

In `MinerSettings.java`, beside the `rotate` field declaration (line 68):

```java
   public final Setting<RotationMode> rotationMode;
```

Add the import beside the existing `MineMode` one (line 22):

```java
import ru.smole.addon.feature.superminer.RotationMode;
```

In the constructor, immediately after the `rotate` builder (line 355-360):

```java
        rotationMode = sgRotation.add(new EnumSetting.Builder<RotationMode>()
            .name("rotation-mode")
            .description("Client = the miner turns the player: the camera follows and vanilla breaks whatever the crosshair is on. Silent = the aim leaves only in the movement packet, the camera stays yours, and the miner drives the break itself. Client is the default because only the server can say whether Silent's packet stream reads as human.")
            .defaultValue(RotationMode.Client)
            .visible(rotate::get)
            .build()
        );
```

And a helper at the end of the class, so no call site has to spell the pair out:

```java
    /** True while the miner owns the outgoing rotation instead of the player's. */
    public boolean silent() {
        return rotate.get() && rotationMode.get() == RotationMode.Silent;
    }
```

- [ ] **Step 7: Build and run the whole suite**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL, every existing test still passing — nothing reads
`rotationMode` yet, so this cannot have changed behaviour.

- [ ] **Step 8: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/RotationMode.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/ServerAim.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java \
        src/test/java/ru/smole/addon/feature/superminer/ServerAimTest.java
git commit -m "feat(superminer): the aim source silent rotation is built on"
```

---

### Task 2: The rotation redirect

**Files:**
- Create: `src/main/java/ru/smole/addon/mixin/player/LocalPlayerMixin.java`
- Modify: `src/main/resources/smole-addon.json` (mixin list)
- Test: `src/test/java/ru/smole/addon/mixin/MixinTargetNamesTest.java` (existing; it scans the mixin tree, so it picks the new file up with no edit)

**Interfaces:**
- Consumes: `ServerAim.yaw(float)`, `ServerAim.pitch(float)` from Task 1.
- Produces: the outgoing `ServerboundMovePlayerPacket` carrying `ServerAim`'s
  angles whenever it is active. No Java-visible API.

- [ ] **Step 1: Write the mixin**

`src/main/java/ru/smole/addon/mixin/player/LocalPlayerMixin.java`:

```java
package ru.smole.addon.mixin.player;

import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import ru.smole.addon.feature.superminer.runtime.ServerAim;

/**
 * Sends SuperMiner's aim without turning the player.
 *
 * <p>26.2 {@code LocalPlayer.sendPosition()} reads each angle twice — once to build
 * {@code ServerboundMovePlayerPacket.Rot}/{@code PosRot}, once to store
 * {@code yRotLast}/{@code xRotLast}, which is what next tick's "has the angle moved enough
 * to be worth a packet" test compares against. Both reads go through the redirects below,
 * so the sent angle and the comparison are drawn from the same stream; redirecting only the
 * first would make the client believe it had already sent an angle it never sent.
 *
 * <p><b>Why not {@code @Overwrite}.</b> Meteor injects at HEAD and TAIL of this exact
 * method to post {@code SendMovementPacketsEvent.Pre}/{@code Post}, which carry its own
 * {@code Rotations}, NoFall and more; an overwrite clobbers them. A redirect also leaves no
 * copy of a vanilla body to keep in sync on the next update.
 *
 * <p><b>Scope.</b> With {@link ServerAim} inactive both methods return the argument they
 * were handed, which is the value vanilla was about to use — so with the miner off, or in
 * {@code Client} mode, this mixin is the identity.
 */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {

    @Redirect(
        method = "sendPosition",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/client/player/LocalPlayer;getYRot()F"))
    private float smoleServerYaw(LocalPlayer self) {
        return ServerAim.yaw(self.getYRot());
    }

    @Redirect(
        method = "sendPosition",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/client/player/LocalPlayer;getXRot()F"))
    private float smoleServerPitch(LocalPlayer self) {
        return ServerAim.pitch(self.getXRot());
    }
}
```

- [ ] **Step 2: Register the mixin**

In `src/main/resources/smole-addon.json`, add to the `mixins` array after
`"input.MouseMixin"`:

```json
    "player.LocalPlayerMixin",
```

- [ ] **Step 3: Run the name test to verify the targets resolve**

Run: `./gradlew test --tests '*MixinTargetNamesTest*'`
Expected: PASS. The test reflects on the real `LocalPlayer` from the 26.2 jar
and checks that `sendPosition`, `getYRot` and `getXRot` exist; `sendPosition` is
private, and `methodsOf` walks `getDeclaredMethods`, so it is covered.

If it FAILS with `@At target ... does not exist`, the descriptor in
`target = "..."` is wrong — fix the string, do not weaken the test.

- [ ] **Step 4: Build**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. Nothing publishes to `ServerAim` yet, so the
redirects are the identity and the client behaves exactly as before.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/mixin/player/LocalPlayerMixin.java \
        src/main/resources/smole-addon.json
git commit -m "feat(superminer): send the miner's aim without turning the player"
```

---

### Task 3: HeadDriver publishes instead of writing the player

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/HeadDriver.java` (`applyFrame` tail, lines 297-322; `releaseCamera`, line 382; `restoreOnDeactivate`, line 133; `reset`, line 118)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (`onDeactivate`, line 228; `standDown`, line 470)
- Test: `src/test/java/ru/smole/addon/feature/superminer/GcdQuantizerFrozenOriginTest.java`

**Interfaces:**
- Consumes: `ServerAim.publish/release`, `MinerSettings.silent()` from Task 1.
- Produces: `HeadDriver` publishing every frame while Silent is on and
  `driveRotation` is true; `ServerAim` released on stand-down and deactivate.

**Why the test below exists.** `RotationSlew.advance` and
`GcdQuantizer.quantise` are handed "where the head is now" as
`mc.player.getYRot()` (`HeadDriver.java:300,306`). In Silent the player never
moves, so that origin is frozen: the slew integrates from the same point every
frame and the quantiser rounds the same delta every frame. The head would never
arrive. The fix is to feed them the last *published* angle, and the test pins
the failure mode so the next person does not undo it.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superminer/GcdQuantizerFrozenOriginTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins why silent rotation must quantise against the last SENT angle, not the player's.
 *
 * <p>In Client mode the two are the same thing: the miner writes the player, so next
 * frame's origin is last frame's output. In Silent nothing writes the player, and an origin
 * read from it is frozen for the whole run — the head would round the same delta forever
 * and never arrive. See {@code HeadDriver.applyFrame}.
 */
class GcdQuantizerFrozenOriginTest {

    private static final float GCD = 0.15f;

    @Test
    @DisplayName("walking the origin forward converges on the target")
    void movingOriginArrives() {
        // quantise rounds the DELTA onto the lattice: rint(0.4 / 0.15) = 3 steps = 0.45
        // per frame. Two hundred frames of that is 90 degrees of travel.
        float origin = 0f;
        for (int frame = 0; frame < 200; frame++) {
            origin = GcdQuantizer.quantise(origin, origin + 0.4f, GCD);
        }
        assertEquals(90f, origin, 1f);
    }

    @Test
    @DisplayName("a frozen origin quantises to the same angle every frame — the head never moves")
    void frozenOriginStalls() {
        float frozen = 0f;
        float first = GcdQuantizer.quantise(frozen, frozen + 0.4f, GCD);
        float tenth = first;
        for (int frame = 0; frame < 10; frame++) {
            tenth = GcdQuantizer.quantise(frozen, frozen + 0.4f, GCD);
        }

        // Ten frames in, the head is still exactly one step from where it started: the
        // origin never moved, so every frame re-rounds the same 0.4 and emits the same
        // 0.45. This is what reading mc.player.getYRot() in Silent would do.
        assertEquals(first, tenth, 1e-6);
        assertEquals(0.45f, tenth, 1e-6);
    }
}
```

- [ ] **Step 2: Run test to verify it passes for the right reason**

Run: `./gradlew test --tests '*GcdQuantizerFrozenOriginTest*'`
Expected: PASS. This one documents existing behaviour rather than driving new
code — if `movingOriginArrives` FAILS, `GcdQuantizer.quantise` does not mean
what this task assumes and the implementation below must be re-derived before
going further.

- [ ] **Step 3: Publish instead of writing the player**

In `HeadDriver`, add the field beside `lastMiningYaw` (line 51):

```java
    private float sentYaw, sentPitch;
    private boolean sentValid = false;
```

Replace the tail of `applyFrame` (lines 297-322) so the origin follows the mode:

```java
        boolean silent = cfg.silent();
        float originYaw = silent && sentValid ? sentYaw : mc.player.getYRot();
        float originPitch = silent && sentValid ? sentPitch : mc.player.getXRot();

        float dtRot = lastRotFrameMs == Long.MIN_VALUE ? 0f
            : Math.max(0f, (now - lastRotFrameMs) / 1000f);
        lastRotFrameMs = now;
        RotationSlew.Aim out = slew.advance(originYaw, originPitch,
            appliedYaw, appliedPitch, dtRot, HEAD_SMOOTHING_MS / 1000f, headSpeedCeiling());
        appliedYaw = out.yaw();
        appliedPitch = AimSafety.sanitizePitch(out.pitch(), serverPitch);

        float gcd = mouseQuantum();
        appliedYaw = GcdQuantizer.quantise(originYaw, appliedYaw, gcd);
        appliedPitch = GcdQuantizer.quantise(originPitch, appliedPitch, gcd);

        if (!AimSafety.isWritable(appliedYaw, appliedPitch)) {
            releaseCamera();
            return;
        }

        if (silent) {
            ServerAim.publish(appliedYaw, appliedPitch);
            Rotations.serverYaw = appliedYaw;
            Rotations.serverPitch = appliedPitch;
            sentYaw = appliedYaw;
            sentPitch = appliedPitch;
            sentValid = true;
        } else {
            mc.player.setYRot(appliedYaw);
            mc.player.setXRot(appliedPitch);
            mc.player.setOldRot();
            cameraOwned = true;
        }
        serverYaw = yaw;
        serverPitch = pitch;
        lastMiningYaw = appliedYaw;
        lastMiningPitch = appliedPitch;
```

Add the import:

```java
import meteordevelopment.meteorclient.utils.player.Rotations;
```

`Rotations.serverYaw/serverPitch` is the pair Meteor renders and reports from;
writing it keeps Meteor's idea of where this client points in step with what the
server was told.

- [ ] **Step 4: Release the aim only where the run actually ends**

**`releaseCamera()` must NOT release the aim.** It is called from the top of
`applyFrame` whenever `driveRotation` is false, and `SuperMiner.onTick` clears
that flag at the start of every tick before the state machine sets it again
(`SuperMiner.java:246`). A frame rendered inside that window would hand the
rotation back for one frame, and if `sendPosition` ran there the server would
receive the human's camera angle — a rotation jump out of nowhere, which is
precisely the shape an anticheat is looking for. Leaving the last aim published
is also the truthful behaviour: a player who stops moving the mouse keeps
looking where they were looking.

For the same reason `sentValid` stays true across `releaseCamera()`. It is the
origin the next publish eases from; clearing it would re-seed the origin from
the frozen camera and produce exactly the jump the field exists to avoid.

In `HeadDriver.reset()` (line 118), add beside the other resets:

```java
        sentValid = false;
```

In `HeadDriver.restoreOnDeactivate()` (line 133), guard the whole body — there
is nothing to give back when the camera was never taken:

```java
    public void restoreOnDeactivate() {
        ServerAim.release();
        sentValid = false;
        if (cfg.silent()) {
            cameraOwned = false;
            return;
        }
        // ... existing body unchanged
```

In `SuperMiner.standDown()` (line 470), add as the first line:

```java
        ServerAim.release();
```

`standDown()` runs whenever the failsafe holds control
(`SuperMiner.java:305`) — including the `cameraFreeUntilMs` grace after a
server-forced rotation. Without this release, the miner's next packet would
revert what the server just did and `RotationProbe` could never see whether the
forced angle persisted.

In `SuperMiner.onDeactivate()` (line 228), add beside
`head.restoreOnDeactivate();`:

```java
        ServerAim.release();
```

Add the import to `SuperMiner.java`:

```java
import ru.smole.addon.feature.superminer.runtime.ServerAim;
```

- [ ] **Step 5: Run the whole suite**

Run: `./gradlew test`
Expected: PASS. With `rotation-mode` defaulting to `Client`, `cfg.silent()` is
false everywhere and the code above takes the same branch it always took.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/HeadDriver.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java \
        src/test/java/ru/smole/addon/feature/superminer/GcdQuantizerFrozenOriginTest.java
git commit -m "feat(superminer): publish the aim in Silent instead of turning the player"
```

---

### Task 4: MoveFix

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/MoveFixPolicy.java`
- Modify: `src/main/java/ru/smole/addon/mixin/player/LocalPlayerMixin.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/MoveFixPolicyTest.java`

**Interfaces:**
- Consumes: `ServerAim.active()`, `ServerAim.yaw(float)` from Task 1.
- Produces: `MoveFixPolicy.Move(float strafe, float forward)` and
  `MoveFixPolicy.rotate(float strafe, float forward, float deltaDeg)`.

**The property that matters.** Vanilla turns an input vector into world movement
with `LivingEntity.getInputVector`, which is the rotation matrix
`(x·cos − z·sin, z·cos + x·sin)` at the player's yaw. In Silent the server holds
our silent yaw and our unmodified key presses (26.2 sends those separately in
`ServerboundPlayerInputPacket`), so it reconstructs `R(silentYaw)·I`. The client
computes `R(clientYaw)·M`. Setting `M = R(silentYaw − clientYaw)·I` makes the
two identical — which is what the test asserts, rather than a hand-derived
direction.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superminer/MoveFixPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the one property MoveFix exists for: what the client actually walks equals what the
 * server reconstructs from the rotation we sent and the keys we pressed.
 *
 * <p>{@link #world} is vanilla's own transform, copied from
 * {@code LivingEntity.getInputVector}: world = (x·cos − z·sin, z·cos + x·sin) at the yaw
 * being used. The tests compare our rotated input under the CAMERA's yaw against the raw
 * input under the SILENT yaw — the two things that must not diverge.
 */
class MoveFixPolicyTest {

    private static float[] world(float strafe, float forward, float yaw) {
        float sin = (float) Math.sin(Math.toRadians(yaw));
        float cos = (float) Math.cos(Math.toRadians(yaw));
        return new float[]{strafe * cos - forward * sin, forward * cos + strafe * sin};
    }

    @Test
    @DisplayName("an unrotated input is handed back untouched")
    void zeroDeltaIsTheIdentity() {
        MoveFixPolicy.Move m = MoveFixPolicy.rotate(0.3f, 1f, 0f);
        assertEquals(0.3f, m.strafe(), 1e-6);
        assertEquals(1f, m.forward(), 1e-6);
    }

    @Test
    @DisplayName("standing still stays standing still")
    void noInputStaysNoInput() {
        MoveFixPolicy.Move m = MoveFixPolicy.rotate(0f, 0f, 123f);
        assertEquals(0f, m.strafe(), 1e-6);
        assertEquals(0f, m.forward(), 1e-6);
    }

    @Test
    @DisplayName("walking forward under a free camera goes where the server thinks it goes")
    void forwardMatchesTheServersReconstruction() {
        float[] cameraYaws = {0f, 37f, -128f, 359f};
        float[] silentYaws = {0f, 90f, 180f, -73f};

        for (float camera : cameraYaws) {
            for (float silent : silentYaws) {
                MoveFixPolicy.Move m = MoveFixPolicy.rotate(0f, 1f, silent - camera);
                float[] walked = world(m.strafe(), m.forward(), camera);
                float[] expected = world(0f, 1f, silent);

                assertEquals(expected[0], walked[0], 1e-4,
                    "x, camera=" + camera + " silent=" + silent);
                assertEquals(expected[1], walked[1], 1e-4,
                    "z, camera=" + camera + " silent=" + silent);
            }
        }
    }

    @Test
    @DisplayName("a strafe is preserved as faithfully as a forward")
    void diagonalsSurviveTheRotation() {
        MoveFixPolicy.Move m = MoveFixPolicy.rotate(1f, 1f, 45f);
        float[] walked = world(m.strafe(), m.forward(), 10f);
        float[] expected = world(1f, 1f, 55f);

        assertEquals(expected[0], walked[0], 1e-4);
        assertEquals(expected[1], walked[1], 1e-4);
    }

    @Test
    @DisplayName("rotating does not change how fast you go")
    void lengthIsPreserved() {
        MoveFixPolicy.Move m = MoveFixPolicy.rotate(0.6f, 0.8f, 137f);
        double before = Math.hypot(0.6f, 0.8f);
        double after = Math.hypot(m.strafe(), m.forward());
        assertEquals(before, after, 1e-4);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests '*MoveFixPolicyTest*'`
Expected: FAIL — `cannot find symbol: class MoveFixPolicy`.

- [ ] **Step 3: Write the policy**

`src/main/java/ru/smole/addon/feature/superminer/MoveFixPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Turns "walk forward along the aim" into "walk along the aim while facing somewhere else".
 *
 * <p>With the camera free and the aim silent, three things the server holds must still
 * agree: the rotation we sent, the key presses we sent, and the positions that follow.
 * Vanilla derives movement from the CLIENT yaw, so leaving the input alone would walk the
 * camera's way while the server reconstructed the aim's way, and every step would be a
 * mismatch. Rotating the input by the difference makes the two identical — the keys stay
 * honest, and the movement is the one the server expects.
 *
 * <p>The matrix is vanilla's own, from {@code LivingEntity.getInputVector}.
 */
public final class MoveFixPolicy {

    private MoveFixPolicy() {}

    /** An input vector as vanilla holds it: x is strafe, y (here: forward) is forward. */
    public record Move(float strafe, float forward) {}

    public static Move rotate(float strafe, float forward, float deltaDeg) {
        if (strafe == 0f && forward == 0f) return new Move(strafe, forward);

        double delta = Math.toRadians(deltaDeg);
        float sin = (float) Math.sin(delta);
        float cos = (float) Math.cos(delta);

        return new Move(strafe * cos - forward * sin, forward * cos + strafe * sin);
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests '*MoveFixPolicyTest*'`
Expected: PASS, 5 tests.

- [ ] **Step 5: Wire the policy into the mixin**

Add to `LocalPlayerMixin`:

```java
    /**
     * MoveFix: walk where the aim points, not where the camera does.
     *
     * <p>26.2 derives movement from {@code modifyInput(input.getMoveVector())} inside
     * {@code applyInput}, and sends the raw key presses separately in
     * {@code ServerboundPlayerInputPacket}. Rotating the vector here — and only here —
     * leaves the keys honest while the walk follows the silent yaw, so the server's
     * reconstruction matches the positions it receives. See {@link MoveFixPolicy}.
     */
    @Inject(method = "modifyInput", at = @At("RETURN"), cancellable = true)
    private void smoleMoveFix(Vec2 input, CallbackInfoReturnable<Vec2> cir) {
        if (!ServerAim.active()) return;

        Vec2 out = cir.getReturnValue();
        if (out == null || (out.x == 0f && out.y == 0f)) return;

        LocalPlayer self = (LocalPlayer) (Object) this;
        float delta = ServerAim.yaw(self.getYRot()) - self.getYRot();
        MoveFixPolicy.Move fixed = MoveFixPolicy.rotate(out.x, out.y, delta);

        cir.setReturnValue(new Vec2(fixed.strafe(), fixed.forward()));
    }
```

with the imports:

```java
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.smole.addon.feature.superminer.MoveFixPolicy;
```

- [ ] **Step 6: Verify the new target resolves and the build is clean**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL, `MixinTargetNamesTest` passing — it now also checks
that `modifyInput` exists on `LocalPlayer`.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/MoveFixPolicy.java \
        src/main/java/ru/smole/addon/mixin/player/LocalPlayerMixin.java \
        src/test/java/ru/smole/addon/feature/superminer/MoveFixPolicyTest.java
git commit -m "feat(superminer): walk where the silent aim points"
```

---

### Task 5: The silent raytrace

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/BlockScanner.java` (`getCrosshairBlock`, lines 439-454)
- Test: none — the change is one angle source inside a method that needs a
  `ClientLevel` to clip against. It is covered by the build and by Task 8's
  in-client checklist. Do not fake a level to manufacture a test.

**Interfaces:**
- Consumes: `ServerAim.yaw(float)`, `ServerAim.pitch(float)`.
- Produces: `BlockScanner.getAimHit()` returning `BlockHitResult` or `null`;
  `getCrosshairBlock()` keeps its signature and now delegates.

- [ ] **Step 1: Rewrite the raytrace around the aim source**

Replace `getCrosshairBlock` (lines 439-454) with:

```java
    /**
     * The block the miner is aiming at, and the face it would hit.
     *
     * <p>Cast from {@link ServerAim} rather than from the player, because in Silent the
     * player's rotation is the human's camera and has nothing to do with where the miner
     * is working. In Client mode {@code ServerAim} is inactive and hands back exactly the
     * player rotation this used to read.
     */
    public BlockHitResult getAimHit() {
        if (mc.player == null || mc.level == null) return null;

        Vec3 eyePos = mc.player.getEyePosition();
        Vec3 lookVec = getVectorForRotation(
            ServerAim.pitch(mc.player.getXRot()),
            ServerAim.yaw(mc.player.getYRot()));
        Vec3 endPos = eyePos.add(lookVec.scale(cfg.range.get()));

        BlockHitResult hitResult = mc.level.clip(new ClipContext(
            eyePos, endPos,
            ClipContext.Block.OUTLINE,
            ClipContext.Fluid.NONE,
            mc.player
        ));

        return hitResult.getType() == HitResult.Type.BLOCK ? hitResult : null;
    }

    public BlockPos getCrosshairBlock() {
        BlockHitResult hit = getAimHit();
        return hit == null ? null : hit.getBlockPos();
    }
```

Add the import if it is not already there:

```java
import ru.smole.addon.feature.superminer.runtime.ServerAim;
```

- [ ] **Step 2: Build and run the suite**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL. In `Client` mode the arguments to
`getVectorForRotation` are the same two values as before.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/BlockScanner.java
git commit -m "feat(superminer): raytrace from the aim, not from the camera"
```

---

### Task 6: Break without a crosshair

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/SilentBreakPolicy.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/runtime/SilentBreaker.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/BreakDriver.java` (`hold`, lines 56-101; `releaseAndReset`, lines 43-49)
- Test: `src/test/java/ru/smole/addon/feature/superminer/SilentBreakPolicyTest.java`

**Interfaces:**
- Consumes: `BlockScanner.getAimHit()` from Task 5; `MinerSettings.silent()`
  from Task 1.
- Produces: `SilentBreakPolicy.Action` (`IDLE`, `DRIVE`, `ABORT`) and
  `SilentBreakPolicy.decide(boolean shouldBreak, boolean haveTarget, boolean destroying)`;
  `SilentBreaker.drive(boolean shouldBreak)` and `SilentBreaker.abort()`.

**What the breaker mirrors.** 26.2 `Minecraft.continueAttack(boolean)` — the
method the attack key drives — does exactly this, and the packets it produces
are the stream `DigPacketFilter` and Grim already know:

```java
if (holding && hitResult is a block && !level.getBlockState(pos).isAir()) {
    if (gameMode.continueDestroyBlock(pos, direction)) {
        level.addBreakingBlockEffect(pos, direction);
        player.swing(InteractionHand.MAIN_HAND);
    }
} else {
    gameMode.stopDestroyBlock();
}
```

`continueDestroyBlock` itself decides whether this is a fresh `START` (it calls
`startDestroyBlock` when the target changed) or another tick of the same grind,
so the breaker does not need that branch — but the swing does not come free, and
a dig stream without swings is not the vanilla stream.

- [ ] **Step 1: Write the failing test**

`src/test/java/ru/smole/addon/feature/superminer/SilentBreakPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The gate in front of the silent breaker, kept out of the class that talks to Minecraft.
 *
 * <p>It mirrors {@code Minecraft.continueAttack}: drive while there is something to break,
 * and otherwise send the abort exactly once — the ABORT_DESTROY_BLOCK vanilla sends when
 * the attack key comes up mid-grind. Sending it when nothing is in flight would be a packet
 * the server discards and a line in Grim's log for no gain.
 */
class SilentBreakPolicyTest {

    @Test
    @DisplayName("a wanted target under an open gate is driven")
    void breakingDrivesTheGameMode() {
        assertEquals(SilentBreakPolicy.Action.DRIVE,
            SilentBreakPolicy.decide(true, true, false));
        assertEquals(SilentBreakPolicy.Action.DRIVE,
            SilentBreakPolicy.decide(true, true, true));
    }

    @Test
    @DisplayName("a closed gate mid-grind aborts, the way releasing the key does")
    void closingTheGateAbortsTheGrind() {
        assertEquals(SilentBreakPolicy.Action.ABORT,
            SilentBreakPolicy.decide(false, true, true));
        assertEquals(SilentBreakPolicy.Action.ABORT,
            SilentBreakPolicy.decide(true, false, true));
    }

    @Test
    @DisplayName("nothing in flight means nothing to abort")
    void idleStaysSilent() {
        assertEquals(SilentBreakPolicy.Action.IDLE,
            SilentBreakPolicy.decide(false, true, false));
        assertEquals(SilentBreakPolicy.Action.IDLE,
            SilentBreakPolicy.decide(true, false, false));
        assertEquals(SilentBreakPolicy.Action.IDLE,
            SilentBreakPolicy.decide(false, false, false));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests '*SilentBreakPolicyTest*'`
Expected: FAIL — `cannot find symbol: class SilentBreakPolicy`.

- [ ] **Step 3: Write the policy**

`src/main/java/ru/smole/addon/feature/superminer/SilentBreakPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * Whether the silent breaker drives the game mode this tick, aborts, or stays quiet.
 *
 * <p>The shape is {@code Minecraft.continueAttack}'s: the attack key held over a block is
 * DRIVE, the key coming up mid-grind is ABORT, and everything else is nothing at all.
 */
public final class SilentBreakPolicy {

    public enum Action { IDLE, DRIVE, ABORT }

    private SilentBreakPolicy() {}

    public static Action decide(boolean shouldBreak, boolean haveTarget, boolean destroying) {
        if (shouldBreak && haveTarget) return Action.DRIVE;
        return destroying ? Action.ABORT : Action.IDLE;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests '*SilentBreakPolicyTest*'`
Expected: PASS, 3 tests.

- [ ] **Step 5: Write the breaker**

`src/main/java/ru/smole/addon/feature/superminer/runtime/SilentBreaker.java`:

```java
package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import ru.smole.addon.feature.superminer.SilentBreakPolicy;

/**
 * Breaks the miner's target without the crosshair being on it.
 *
 * <p>In Silent nothing writes the player, so {@code mc.hitResult} follows the human's
 * camera and vanilla's attack key would break whatever THEY are looking at. The position
 * and face come from {@link BlockScanner#getAimHit()} instead, and the game mode is driven
 * directly — which keeps client-side prediction, destroy progress, sounds, the addon's own
 * {@code ClientPlayerInteractionManagerMixin} (so BetterMine still fires) and every packet
 * that passes {@code DigPacketFilter}.
 *
 * <p>The body mirrors 26.2 {@code Minecraft.continueAttack} deliberately, swing included:
 * a dig stream without swings is not the stream Grim was measured against.
 */
public final class SilentBreaker {

    private final Minecraft mc = Minecraft.getInstance();
    private final BlockScanner scanner;

    public SilentBreaker(BlockScanner scanner) {
        this.scanner = scanner;
    }

    /** True while a grind this breaker started is still in flight. */
    public boolean destroying() {
        return mc.gameMode != null && mc.gameMode.isDestroying();
    }

    public void drive(boolean shouldBreak) {
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;

        BlockHitResult hit = scanner.getAimHit();
        boolean haveTarget = hit != null && !mc.level.getBlockState(hit.getBlockPos()).isAir();

        switch (SilentBreakPolicy.decide(shouldBreak, haveTarget, destroying())) {
            case DRIVE -> {
                BlockPos pos = hit.getBlockPos();
                Direction face = hit.getDirection();
                if (mc.gameMode.continueDestroyBlock(pos, face)) {
                    mc.level.addBreakingBlockEffect(pos, face);
                    mc.player.swing(InteractionHand.MAIN_HAND);
                }
            }
            case ABORT -> mc.gameMode.stopDestroyBlock();
            case IDLE -> { }
        }
    }

    /** Stop a grind outright — the miner standing down, or the module going off. */
    public void abort() {
        if (mc.gameMode != null && destroying()) mc.gameMode.stopDestroyBlock();
    }
}
```

- [ ] **Step 6: Branch the break driver**

In `BreakDriver`, add the field and construct it beside `scanner` (line 14):

```java
    private final SilentBreaker silentBreaker;
```

and in the constructor (line 22):

```java
        this.silentBreaker = new SilentBreaker(scanner);
```

In `hold(boolean shouldHold)`, after the two existing refusals (`shouldHold &&
!crosshairOnWantedBlock()` and `shouldHold && attackLatched`, lines 58-64),
insert the branch:

```java
        if (cfg.silent()) {
            silentBreaker.drive(shouldHold);
            attackKeyPressed = shouldHold;
            return;
        }
```

`holdReset` stays below it, untouched: it exists to re-press a key that Silent
never presses.

In `releaseAndReset()` (line 43), add as the first line:

```java
        silentBreaker.abort();
```

- [ ] **Step 7: Run the whole suite and build**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL, every test passing. In `Client` mode `cfg.silent()`
is false, `SilentBreaker` is constructed but never driven, and `abort()` is a
no-op because `isDestroying()` is only true for a grind vanilla started — which
`stopDestroyBlock` would end anyway.

- [ ] **Step 8: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/SilentBreakPolicy.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/SilentBreaker.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/BreakDriver.java \
        src/test/java/ru/smole/addon/feature/superminer/SilentBreakPolicyTest.java
git commit -m "feat(superminer): break the miner's target without the crosshair"
```

---

### Task 7: The cursor gate stops applying

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/BreakGatePolicy.java` (both `classify` overloads, lines 12-48)
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java` (`recordBreakGate`, lines 1296-1310)
- Test: `src/test/java/ru/smole/addon/feature/superminer/BreakGatePolicyTest.java` (existing; add the cases below)

**Interfaces:**
- Consumes: `MinerSettings.silent()`, `BlockScanner.getAimHit()`.
- Produces: `BreakGatePolicy.classify(..., boolean cursorLocked, ..., boolean cooling, boolean silent)`
  — one extra trailing parameter on the ten-argument overload; the nine-argument
  overload keeps its signature and passes `false`.

**Why.** `BreakGatePolicy.java:41` refuses to break while the mouse is not
grabbed, because vanilla's `continueAttack` is driven by the attack key and does
nothing ungrabbed — the failure `MouseMixin` was written for. In Silent the
miner calls the game mode directly, so the grab is irrelevant and the gate would
report a blocker that is not blocking anything.

- [ ] **Step 1: Write the failing test**

Add to `BreakGatePolicyTest`:

```java
    @Test
    @DisplayName("an ungrabbed cursor blocks the key-driven path and nothing else")
    void cursorGateIsClientOnly() {
        // Client: vanilla's continueAttack does nothing ungrabbed, so the miner would sweep
        // a live face breaking nothing — the failure MouseMixin exists for.
        assertEquals(BreakBlocker.CURSOR, BreakGatePolicy.classify(
            false, false, false, false, false, false, false, false, true, false, false));

        // Silent: the game mode is driven directly, so the grab has no bearing on it.
        assertEquals(BreakBlocker.NONE, BreakGatePolicy.classify(
            false, false, false, false, false, false, false, false, true, false, true));
    }

    @Test
    @DisplayName("silent does not soften any other blocker")
    void everyOtherBlockerSurvivesSilent() {
        assertEquals(BreakBlocker.PAUSED, BreakGatePolicy.classify(
            true, false, false, false, false, true, false, false, true, false, true));
        assertEquals(BreakBlocker.LATCH, BreakGatePolicy.classify(
            false, false, false, false, true, true, false, false, true, false, true));
        assertEquals(BreakBlocker.NO_BLOCK_TARGET, BreakGatePolicy.classify(
            false, false, false, false, false, true, false, false, false, false, true));
    }
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests '*BreakGatePolicyTest*'`
Expected: FAIL — no `classify` overload takes eleven arguments.

- [ ] **Step 3: Add the parameter**

In `BreakGatePolicy`, give the long overload a trailing `boolean silent` and
gate the cursor check on it:

```java
        if (!cursorLocked && !silent) return BreakBlocker.CURSOR;
```

Keep both existing overloads delegating with `silent = false`, so no current
call site changes meaning:

```java
    public static BreakBlocker classify(boolean breakPaused,
                                        boolean whitelistRelease,
                                        boolean floorRelease,
                                        boolean stepRelease,
                                        boolean attackLatched,
                                        boolean cursorLocked,
                                        boolean usingItem,
                                        boolean piercingWeapon,
                                        boolean blockTarget,
                                        boolean cooling) {
        return classify(breakPaused, whitelistRelease, floorRelease, stepRelease, attackLatched,
            cursorLocked, usingItem, piercingWeapon, blockTarget, cooling, false);
    }
```

- [ ] **Step 4: Feed it the mode and the silent hit**

In `MinerStateMachine.recordBreakGate` (line 1300), replace the `mc.hitResult`
argument and add the mode:

```java
        BreakBlocker blocker = BreakGatePolicy.classify(
            breakPaused,
            releaseForWhitelist,
            releaseForFloor,
            releaseForStep,
            breaker.attackLatched,
            mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed(),
            mc.player.isUsingItem(),
            mc.player.getMainHandItem().has(DataComponents.PIERCING_WEAPON),
            cfg.silent() ? scanner.getAimHit() != null
                         : mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.BLOCK,
            cooling,
            cfg.silent());
```

- [ ] **Step 5: Run the suite**

Run: `./gradlew test`
Expected: PASS, including the two new cases.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/BreakGatePolicy.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java \
        src/test/java/ru/smole/addon/feature/superminer/BreakGatePolicyTest.java
git commit -m "feat(superminer): the cursor gate is the key path's, not Silent's"
```

---

### Task 8: Every remaining reader of the aim

**Files:**
- Modify, each at the sites listed below:
  - `src/main/java/ru/smole/addon/feature/superminer/runtime/Walker.java:62,110-112`
  - `src/main/java/ru/smole/addon/feature/superminer/runtime/PathPilot.java` (the `getYRot() + steerErrorDeg` site)
  - `src/main/java/ru/smole/addon/feature/superminer/runtime/TargetSelector.java`
  - `src/main/java/ru/smole/addon/feature/superminer/runtime/AscentGovernor.java`
  - `src/main/java/ru/smole/addon/feature/superminer/runtime/PositionBreaker.java`
  - `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerStateMachine.java` (the aim-reading sites; `459`, `470`, `682` are head seeds)
  - `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerDiagnostics.java`
  - `src/main/java/ru/smole/addon/feature/superminer/runtime/ManualObserver.java:82` and the head-travel sites
  - `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java:193` and the `curYaw`/`curPitch` seed
- Test: none new — these are substitutions inside client-coupled classes. The
  guard is that `Client` mode is the identity, which the whole existing suite
  and Task 9's checklist cover.

**Interfaces:**
- Consumes: `ServerAim.yaw(float)`, `ServerAim.pitch(float)`.
- Produces: nothing new.

**The rule, applied one site at a time.** A read of `mc.player.getYRot()` that
asks *"where is the miner aiming"* becomes
`ServerAim.yaw(mc.player.getYRot())`. A read that asks *"where is the player's
body"* stays as it is. When a site is genuinely ambiguous, leave it and write
the site down in the commit message rather than guessing — a wrong substitution
here produces plausible telemetry, not a crash, which is the expensive kind of
mistake.

Concretely:

| Site | Asks | Change |
|---|---|---|
| `Walker.java:62` steer error vs `targetYaw` | where the aim is | substitute |
| `Walker.java:110-112` detour bearing | where the aim is | substitute |
| `PathPilot` steer error | where the aim is | substitute |
| `TargetSelector` candidate scoring | where the aim is | substitute |
| `AscentGovernor` facing test | where the aim is | substitute |
| `PositionBreaker` aim check | where the aim is | substitute |
| `MinerStateMachine:459,470,682` head seeds | where the aim is | substitute |
| `MinerDiagnostics` head sample | where the aim is | substitute |
| `ManualObserver` head travel | where the aim is | substitute |
| `SuperMinerFailsafe:193` `curYaw`/`curPitch` | what the server was told | substitute |

- [ ] **Step 1: Substitute, one file per commit-sized chunk**

For each file in the table, replace the reads and add:

```java
import ru.smole.addon.feature.superminer.runtime.ServerAim;
```

Example, `Walker.java:62`:

```java
        float steerErr = SweepAimController.wrapDegrees(
            targetYaw - ServerAim.yaw(mc.player.getYRot()));
```

- [ ] **Step 2: Verify nothing was missed**

Run:
```bash
grep -rn "mc.player.getYRot()\|mc.player.getXRot()\|player.getYRot()\|player.getXRot()" \
  src/main/java/ru/smole/addon/feature/superminer/
```
Expected: every remaining hit is either inside a `ServerAim.yaw(...)` /
`ServerAim.pitch(...)` argument, or in `HeadDriver` where the Client branch
writes the player. Anything else is an unconverted reader — go back to Step 1.

- [ ] **Step 3: Run the suite**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL, all tests passing.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/
git commit -m "feat(superminer): every aim reader asks ServerAim, not the camera"
```

---

### Task 9: Verify it in the real client

**Files:** none — this task produces a finding, not a diff.

No unit test can answer the two questions that decide whether this shipped:
does the miner still mine, and does the packet stream read as human. Both are
answered in the client and on the server. Do not report the feature working
before this task is done and its numbers written down.

- [ ] **Step 1: Build and install the jar**

Run: `./gradlew build`
Copy `build/libs/` output into the Prism instance's mods folder — **never over
a running client**; close the game first.

- [ ] **Step 2: Confirm Client mode is untouched**

With `rotation-mode` on `Client`, run a session and read the `[SM cfg]` line in
the log to confirm the settings actually in force. Confirm BPS and one-shot rate
land where previous `Client` sessions did. A regression here means an earlier
task was not the identity it claimed to be.

- [ ] **Step 3: Switch to Silent and watch four things**

With `rotation-mode` on `Silent`:

1. The camera does not move while the miner mines — move the mouse freely and
   the aim keeps working.
2. Blocks actually break. If they do not, read the `blocked[]` diagnostics for
   which `BreakBlocker` is firing.
3. Walking arrives where it used to. A MoveFix sign error shows up as the miner
   walking at an angle to the path, or in circles.
4. Standing down — trip the failsafe deliberately — hands the rotation back:
   the next packet carries the player's own angles.

- [ ] **Step 4: Read the server console**

Grim's alerts exist only in the server console, whose clock is local−3h. Compare
the alert rate against the `Client` session from Step 2, stratified on one-shot
rate — it swings several times the throughput on its own and has faked a
regression before.

- [ ] **Step 5: Write the numbers down**

Record BPS, one-shot rate and the alert counts for both modes in the plan's
commit message or a follow-up doc. If Silent is worse, the fallback is the
dropdown, not a revert.
