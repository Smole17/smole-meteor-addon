# SuperMiner — silent rotation: the aim leaves in the packet, not in the camera — 2026-08-28

## What we are building

Today SuperMiner aims by writing the player: `HeadDriver` computes a humanised
yaw/pitch every frame and calls `mc.player.setYRot/setXRot`
(`HeadDriver.java:315`). Everything downstream follows from that one write — the
camera turns, `mc.hitResult` lands on the target, `BreakDriver` holds
`keyAttack` and vanilla breaks whatever the crosshair is on, `Walker` steers by
turning the player and pressing forward, and `sendPosition` ships the same
angles to the server because they are the player's angles.

This adds a second mode, **Silent**, in which the miner's angles reach the
server *only* in `ServerboundMovePlayerPacket` and the camera stays where its
owner left it. The mode is one setting — `rotationMode: Client | Silent`, added
to `MinerSettings` beside `rotate` in the `sgRotation` group — and `Client`,
today's behaviour untouched, is the default.

Silent is not one substitution. Cutting the client write cuts three things that
silently depend on it, and each needs its own answer:

| What breaks | Why | Answer |
|---|---|---|
| the aim reaching the server | nothing writes the player any more | `@Redirect` on `getYRot`/`getXRot` inside `LocalPlayer.sendPosition` |
| walking | movement is derived from the client yaw in `applyInput`, before the packet | MoveFix: rotate the move vector in `LocalPlayer.modifyInput` |
| breaking | vanilla `continueAttack` breaks what `mc.hitResult` is on, i.e. what the free camera sees | the miner drives `MultiPlayerGameMode` with its own position and face |

## Constraints

- **`Client` mode does not change.** Every behaviour, every packet and every
  diagnostic counter stays byte-identical with the mode off, so the BPS and
  one-shot-rate series measured so far remain comparable across the switch.
- **One source of aim.** Eleven files under `feature/superminer/` read
  `mc.player.getYRot()/getXRot()` as "where am I looking". In Silent that is no
  longer true, so they read one accessor instead of the player.
- **Nothing hand-rolls dig packets.** The break path keeps going through
  `MultiPlayerGameMode`, so client-side prediction, progress, sounds, swings,
  `BetterMine`'s mixin and `DigPacketFilter`/`BreakPacketGuard` all keep working
  on the same packet stream they see today.
- **The packet stream stays vanilla-shaped.** Rotation, key presses and position
  must reconstruct into the same movement on the server; the aim being silent
  must not make the three disagree.
- **No copied vanilla method bodies.** `LocalPlayer.sendPosition` is redirected,
  not reimplemented, so Meteor's `SendMovementPacketsEvent` injections survive
  and there is no vanilla copy to keep in sync on the next update.

## Architecture

```
 HeadDriver (per frame)
   wobble → jitter → slew → GCD quantise
        │
        ├── Client mode ──► mc.player.setYRot/setXRot ──► vanilla everything (today)
        │
        └── Silent mode ──► ServerAim.publish(yaw, pitch)
                                  │
        ┌─────────────────────────┼──────────────────────────┬─────────────────────┐
        ▼                         ▼                          ▼                     ▼
 LocalPlayerMixin          LocalPlayerMixin           BlockScanner          failsafe / observer
 @Redirect getYRot/getXRot @Inject modifyInput        silent raytrace       ServerAim.yaw/pitch
   in sendPosition           (MoveFix)                     │
        │                         │                        ▼
        ▼                         ▼                  SilentBreaker
  MovePlayerPacket          move vector rotated      gameMode.startDestroyBlock(pos, face)
  carries the aim           into camera frame        gameMode.continueDestroyBlock(pos, face)
```

| Class | Responsibility |
|---|---|
| `runtime/ServerAim` | the one answer to "where is this client aiming, as the server sees it"; falls back to the player's own rotation when Silent is off |
| `mixin/player/LocalPlayerMixin` | redirects the two rotation reads inside `sendPosition`; rotates the move vector at the tail of `modifyInput` |
| `runtime/SilentBreaker` | drives `MultiPlayerGameMode` at the miner's own target and face |
| `MoveFixPolicy` | pure 2D rotation of the input vector between the aim frame and the camera frame |
| `SilentBreakPolicy` | pure decision: start, continue, or abort, given the target and what is already in flight |
| `BreakGatePolicy` | existing; gains the mode, so the cursor-grab blocker applies to `Client` only |

## The aim source

```java
public final class ServerAim {
    private static volatile boolean active;
    private static volatile float yaw, pitch;

    public static boolean active();
    public static float yaw(float fallback);    // active ? yaw : fallback
    public static float pitch(float fallback);
    public static void publish(float yaw, float pitch);
    public static void release();               // Silent off, module off, stand down
}
```

The fallback is a parameter rather than a read of `mc.player` inside the class,
so call sites read `ServerAim.yaw(mc.player.getYRot())` and the class itself
carries no Minecraft dependency — which is what makes it testable headlessly,
the same bargain every policy class in this package makes.

`active` is set only while the module is on **and** the mode is `Silent`. With
it false every accessor returns the player's own rotation, which is what the
callers read today — that is what makes the `Client` path unchanged rather than
merely equivalent. `release()` is called from the module's deactivate, from the
mode switch, and on world leave, so a stale aim can never outlive the run that
published it.

Both mixin methods live in one new class, `mixin/player/LocalPlayerMixin`,
registered in `smole-addon.json` beside the existing entries.

`HeadDriver` keeps its whole pipeline. Only the sink at the end of
`applyRotation` changes, plus one correction: `RotationSlew.advance` and
`GcdQuantizer.quantise` currently take "where the head is now" from
`mc.player.getYRot()` (`HeadDriver.java:300,306`). In Silent the player never
moves, so those must read the last *published* angle instead, or the slew
integrates against a frozen origin and the head never arrives. `cameraOwned`,
`restoreOnDeactivate` and `AimSafety.restorable` become no-ops in Silent: no
camera was taken, so none is given back.

## The rotation redirect

`LocalPlayer.sendPosition()` is private in 26.2. It reads `getYRot()`/`getXRot()`
twice each: once to build `ServerboundMovePlayerPacket.Rot`/`PosRot`, and once
to store `yRotLast`/`xRotLast`, which is what the next tick's "has the angle
moved enough to be worth a packet" test compares against.

```java
@Redirect(method = "sendPosition",
          at = @At(value = "INVOKE",
                   target = "Lnet/minecraft/client/player/LocalPlayer;getYRot()F"))
private float smoleServerYaw(LocalPlayer self) { return ServerAim.yaw(); }
```

and the same for `getXRot`. Both reads go through the redirect, so the sent
angle and the "did it move" comparison are drawn from the same stream. Redirect
rather than `@Overwrite` for three reasons: Meteor injects at HEAD and TAIL of
this exact method for `SendMovementPacketsEvent.Pre/Post` and an overwrite
clobbers them; there is no vanilla body to keep in sync on the next update; and
the surface is two call sites rather than a method.

Nothing else in `sendPosition` is touched — sprint, position, on-ground and the
reminder counter stay vanilla.

The same publish also writes `Rotations.serverYaw/serverPitch`, the pair Meteor
uses for rendering and HUD, so Meteor's idea of where this client points agrees
with what the server was told.

## MoveFix

26.2 computes movement as `modifyInput(input.getMoveVector())` inside
`applyInput`, and sends the raw key presses separately in
`ServerboundPlayerInputPacket`. So the server holds three things: the yaw we
sent, the keys we pressed, and the positions that followed.

With the camera free and the aim silent those three disagree: the client walks
along the camera's yaw while the server reconstructs along the silent one. The
fix is to rotate the move vector by `silentYaw − clientYaw` at the tail of
`modifyInput`:

```java
@Inject(method = "modifyInput", at = @At("RETURN"), cancellable = true)
```

Then the physical movement follows the silent yaw, the keys still read
"forward", and the server's reconstruction — silent yaw × forward — matches the
positions it receives. `Walker` is not touched: it still turns the head toward
the path and presses forward (`Walker.java:59-73,139`), and the mixin converts.

The rotation is a four-line pure function, and it lives in `MoveFixPolicy` so
it can be tested without a client.

## Breaking without a crosshair

`MultiPlayerGameMode.startDestroyBlock(BlockPos, Direction)` and
`continueDestroyBlock(BlockPos, Direction)` take the position and the face
explicitly — `mc.hitResult` is vanilla's *caller*, not their input. So the miner
calls them itself:

- **The face** comes from a silent raytrace. `BlockScanner.getCrosshairBlock()`
  (`BlockScanner.java:439`) already casts its own `level.clip` from the eye
  along `getXRot/getYRot`; the change is the angle source, plus a sibling that
  returns the whole `BlockHitResult` so the face survives.
- **`BreakDriver.hold()`** in Silent does not touch `keyAttack`. It runs
  `SilentBreaker` instead, which starts on a new target, continues on the same
  one, and calls `stopDestroyBlock()` — vanilla's `ABORT_DESTROY_BLOCK` — when
  the target changes or the miner releases. The `holdReset` and `attackLatched`
  behaviours carry over unchanged, since they gate the drive, not the key.
- **`recordBreakGate`** (`MinerStateMachine.java:1309`) reads `mc.hitResult` to
  classify why a break did not happen. In Silent it reads the silent hit, or
  every gate sample would describe the camera instead of the miner.

Everything downstream is untouched: `startDestroyBlock` still runs through the
addon's own `ClientPlayerInteractionManagerMixin`, so `BetterMine`'s extra
breaks still fire, and every packet still passes `DigPacketFilter` at
`Connection.send`.

**Packet order is unchanged.** In `Minecraft.tick`, `handleKeybinds()` — which
calls `continueAttack`/`startAttack` — runs at bytecode offset 181 and
`level.tickEntities()`, inside which `LocalPlayer.tick` calls `sendPosition`, at
244. Vanilla therefore sends a tick's dig packets *before* that tick's movement
packet, and the server digs against the previous rotation. The miner ticks on
Meteor's `TickEvent.Pre`, which is earlier still, so driving the game mode
ourselves reproduces exactly the ordering the `Client` path already produces.

## Failsafe and the manual observer

`SuperMinerFailsafe` arms `RotationProbe` when the server forces a rotation and
then asks, a moment later, whether the forced angle stuck
(`SuperMinerFailsafe.java:250,284`). Both the "before" and the "now" must come
from the same stream that the server sees, so those reads, plus
`RotationHistory` — which exists to tell our own echo from a real intervention —
and `ManualObserver`'s head-travel statistics, all move to `ServerAim`. Read
against a free camera they would report interventions that never happened.

Two behaviours change, and neither is the one "manual takeover" suggests: there
is no mouse-movement pause in the code today, because the miner owns the camera
and nothing contests it.

**The failsafe must be able to stop the aim.** When the server force-rotates the
player, `holdsControl` goes true — through `cameraFreeUntilMs` — and
`SuperMiner.standDown()` runs (`SuperMiner.java:305,470`). In `Client` mode that
is enough: the miner stops writing the player and the server's rotation stands.
In Silent, publishing would continue and every packet would revert what the
server just did, so `RotationProbe` could never observe whether the forced angle
persisted. `standDown()` and `onDeactivate()` therefore call
`ServerAim.release()`.

**The cursor-grab gate stops applying.** `BreakGatePolicy` refuses to break
while the mouse is not grabbed (`BreakGatePolicy.java:41`) because vanilla's
`continueAttack` is driven by the attack key and does nothing ungrabbed. In
Silent the miner calls the game mode directly, so the grab is irrelevant and the
gate would only invent a blocker that is not there. The rule becomes
mode-aware, in the policy, under test.

## Testing

Following the existing shape — the decision is a pure class, the driver is thin:

| Test | Covers |
|---|---|
| `MoveFixPolicyTest` | identity when the angles agree; 90° and 180° cases; diagonals; that a pure strafe stays a strafe |
| `SilentBreakPolicyTest` | start on a new target, continue on the same one, abort on a change, abort on release |
| `BreakGatePolicyTest` | an ungrabbed cursor blocks in `Client` and not in `Silent`; every other blocker keeps its order |
| `ServerAimTest` | returns the fallback while inactive; publishes, holds, and releases |
| `MixinTargetNamesTest` | `sendPosition`, `modifyInput`, `getYRot`, `getXRot` exist on the 26.2 classes |

The name test matters more than usual here: `sendPosition` and `modifyInput` are
both private, this addon builds without a refmap, and javac never validates a
mixin target — a rename in the next update compiles clean and fails on world
join.

Beyond unit tests the mode is verified on the server, since only Grim can answer
whether the packet stream reads as human: run a session in `Silent`, compare BPS
and one-shot rate against a `Client` session, and read the server console for
alerts (its clock is local−3h).

## Risks

- **Grim.** The whole point of the change is a different rotation stream, and
  whether it flags is not knowable from here. This is why the mode is a setting
  and why `Client` stays the default: the fallback is a dropdown, not a rebuild.
- **Private targets.** `sendPosition` and `modifyInput` are matched by literal
  name; a 26.x rename surfaces only as an `InvalidMixinException` on join, which
  is what `MixinTargetNamesTest` is for.
- **Other rotation modules.** Meteor's own `Rotations` and its `Rotation` module
  write `mc.player` and reach the same packet. While the miner is active in
  Silent, `ServerAim` wins: the redirect returns the miner's angle regardless of
  what wrote the player, and the two are not merged.
- **Diagnostics drift.** Any counter still reading the player's rotation in
  Silent measures the camera, not the miner. The eleven reader files are the
  checklist; missing one produces plausible-looking but meaningless telemetry
  rather than a crash.
