# SuperMiner anti-cheat hardening — design

Date: 2026-07-25
Status: approved, implementing

## Threat model (established, not assumed)

The target server runs **Grim** (`GrimAnticheat/Grim`, branch `2.0`). The Grim source was
read directly from a clone at HEAD `85dd3d9`, cross-checked against release tag `v2.3.73`.
Two facts drive this whole design:

1. **Grim observes rotation only through flying packets — 20 Hz maximum.**
   `CheckManagerListener.handleFlying` builds exactly one `RotationUpdate` per
   rotation-bearing packet. Sub-tick, per-frame smoothing is *invisible* to Grim. Our
   frame-rate humanisation buys nothing against Grim; it buys everything against a human
   watching a replay. Design accordingly: correctness at the **tick** boundary is what
   Grim sees.

2. **The complete set of live rotation checks in open-source Grim is two:**
   `AimModulo360` and `AimDuplicateLook` (`CheckManager.java:165-169`). `Baritone.java`
   exists but is never instantiated — dead code. `AimProcessor` derives mouse sensitivity
   via a running GCD, but in the open branch its output is consumed only by
   `DuplicateRotPlace` (block *placing*). Block-break rotation validation (`RotationBreak`)
   is `experimental = true` and `experimental-checks` defaults to `false`.

Consequences: after the already-landed no-wrap continuity fix, our packet-level exposure
to stock Grim is narrow and specific. The residual risk is (a) a handful of concrete bugs
that can still emit an impossible rotation, and (b) behaviour a human reviewer sees.
This design closes (a) completely and builds the reactive layer for (b).

Note `AimModulo360` carries `decay = 0.005` — 200x slower than the default. Its VL is
effectively permanent for a session. One bad frame is not forgiven.

## Confirmed defects being fixed

Each was verified by reading the code, not inferred.

### D1 — unbounded frame gap in the rotation choke point
`RotationSlew.advance` (`RotationSlew.java:173`) integrates `dtSec` with no upper bound,
and `SuperMiner.applyRotationFrame` (`:2707`) passes the raw wall-clock gap.
`lastRotFrameMs` is reset only when `driveRotation` is false (`:2625`), so a stall while
the module *is* driving — alt-tab, GC pause, chunk hitch, resource reload — leaves a valid
stale timestamp. The next frame saturates the integrator (`a` clamps to
`maxSpeed / 0.06`, `vel` clamps to `maxSpeed`) and emits a position step of
`maxSpeed * gap`: up to **1800° in a single packet** at the 900 deg/s floor.

That is both a visible whip and precisely the raw-delta shape `AimModulo360` keys on.
`RotationJitter` already guards this (`MAX_DT = 0.25`, `RotationJitter.java:31`); the glide
and the FOLLOW controller are bounded by `remaining`. Only the final choke point is open.

### D2 — the break gate ray-traces a different angle than the one that breaks blocks
`getCrosshairBlock()` (`SuperMiner.java:4638`) builds its ray from `serverYaw/serverPitch`,
which `applyRotationFrame` deliberately keeps free of the wobble, the jitter and the slew
lag (`:2717-2721`). Vanilla breaks `mc.crosshairTarget`, i.e. the ray from the **applied**
angle. The two can differ by the wobble amplitude plus the jitter plus transient slew lag
— about 3.6° at defaults, ≈0.28 blocks at 4.5 reach.

The whitelist release gate (`:2400`) and `crosshairOnTarget` (`:2109`) therefore evaluate a
ray that is not the one the next click uses. Two consequences: blocks get broken that the
gate believes it refused, and the gate reports arrival on a block the crosshair is not on.
On a server with `experimental-checks` enabled this is also what `RotationBreak` flags.

### D3 — `restore-rotation` writes a raw absolute angle outside the choke point
`onDeactivate` (`:1139-1142`) does `setYaw(lastMiningYaw); setPitch(lastMiningPitch)` with
no interpolation and no bound. `lastMiningYaw` tracks the applied angle every driven frame,
so while we own the camera this is a no-op. The moment we stop driving (IDLE, `rotate` off,
a screen opens) and the player moves the mouse, it becomes a single-packet teleport of
arbitrary magnitude. It is the one rotation path that bypasses every guarantee
`RotationSlew` exists to provide.

### D4 — the head keeps rotating while a screen is open
`applyRotationFrame` is called unconditionally from the `Render3DEvent` handler (`:4720`)
and nothing in the module checks `mc.currentScreen`. `Render3DEvent` still fires while an
inventory, chest or pause menu is open. Vanilla cannot rotate the camera in that state —
the mouse is ungrabbed and `Mouse#updateMouse` feeds no rotation. So the server sees look
deltas during a window in which the client is provably incapable of producing them. The
module also keeps holding the attack key.

### D5 — a server-forced rotation is fought back within ~40-100 ms
The slew measures its error against the **live** head (`RotationSlew.java:139-140`) and
drives it back to the commanded aim at up to `headSpeedCeiling()` ≈ 900 deg/s with
`tau = 40 ms`. This is a deliberate feature for absorbing foreign rotations smoothly, but a
forced `PlayerPositionLookS2CPacket` / `PlayerRotationS2CPacket` is exactly how both staff
and `BadPacketsB` (live by default) probe a bot. A human takes 200-400 ms and never returns
to the exact prior angle. There is no packet handler anywhere in the module, so nothing
suppresses the correction.

### D6 — no NaN guard at the write point
`MathHelper.clamp(NaN, -90, 90)` returns `NaN`. A degenerate aim vector would put `NaN` on
the wire. `BadPacketsD` (invalid pitch) is live by default and its source comment reads
`// Ban.`

## What the reference macros do (and what we take)

Read from source: `JellyLabScripts/MightyMiner` @ `28a67b8`, `JellyLabScripts/FarmHelper`
@ `b7a878e`.

Both independently converge on our existing invariant — **accumulate deltas, never assign
an absolute yaw** (`rotationYaw += bezier - lastBezier`). That is confirmation the current
structure is right, not a workaround.

What they have that we do not, and that this design ports:

- **Two-phase failsafe arbitration.** A detector never acts. It *enqueues* a suspicion and
  arms one randomised commit window (MightyMiner 3000 ms, FarmHelper 2000 + rand 500).
  Only when the window elapses is the highest-priority entry committed. This collapses
  several symptoms of one staff check into a single reaction and randomises reaction
  latency for free. Reacting within one tick of a staff check is itself superhuman.
- **Confirm-after-a-window, with an explicit withdraw path.** Both `RotationFailsafe` and
  `TeleportFailsafe` snapshot state, wait 500 ms, then re-test *against the snapshot*. If
  the anomaly was reverted — the admin rotated you and rotated you back — they remove
  themselves from the queue and log, verbatim, "DO NOT REACT TO THIS OR YOU WILL GET
  BANNED". Without this a failsafe is a bait-detector.
- **Explain-away before alarming.** `TeleportFailsafe` reconstructs the absolute position
  honouring the relative-position flags, so an ordinary relative correction is not read as
  a teleport.
- **Graduated reactions.** Not every trigger should disable. MightyMiner's `ProfileFailsafe`
  has the highest priority and merely closes the screen and keeps mining.

Neither has GCD / mouse-sensitivity quantisation. That stays out of scope here: against
open-source Grim it is provably unused for digging, and it is cheaper to add later than to
carry now.

## Design

### New package `ru.smole.addon.feature.superminer.failsafe`

Seven small classes. The decision logic is pure — no Minecraft types, time passed in as
`nowMs` — so it is unit-testable in the idiom the rest of `superminer/` already uses.

| Class | Responsibility |
|---|---|
| `FailsafeType` | Enum + priority (lower wins): `WORLD_CHANGE(2)`, `FORCED_ROTATION(4)`, `TELEPORT(5)`, `PLAYER_NEARBY(5)`. Carries a human label for the alert and the webhook. |
| `FailsafeReaction` | Enum `Pause` / `Disable` / `AlertOnly`. |
| `FailsafeArbiter` | Pure two-phase arbiter. `suspect(type, nowMs)` enqueues and arms **one** randomised commit window; `withdraw(type)` removes a suspicion that explained itself; `poll(nowMs)` returns the committed type once, or null. |
| `RotationProbe` | Pure. `onServerRotation(pktYaw, pktPitch, liveYaw, livePitch, nowMs)` snapshots; `poll(nowMs, curYaw, curPitch)` returns `PENDING` / `PERSISTED` / `REVERTED`. Exempts the benign `yawDiff == 360 && pitchDiff == 0` server artefact. |
| `TeleportProbe` | Pure. Same shape for position; the caller resolves relative flags before calling, so the probe sees absolute coordinates only. |
| `WebhookPayload` | Pure. Builds the Discord-compatible JSON string. Escaping and field assembly are testable; nothing here touches the network. |
| `WebhookNotifier` | Thin I/O wrapper: `MeteorExecutor.execute(() -> Http.post(url).bodyJson(payload).ignoreExceptions().send())`. No-op on a blank URL, plus a minimum interval so a flapping failsafe cannot spam the channel. |

`SuperMinerFailsafe` is the Minecraft-facing glue that owns the probes, the arbiter and the
notifier. `SuperMiner` forwards packets and ticks to it and asks whether it is paused —
roughly 60 lines of wiring, not 600.

Two things the glue has to get right, both found while wiring it up:

- **Packets are queued, not handled where they arrive.** Meteor fires
  `PacketEvent.Receive` on the netty thread, so the handler does nothing but translate the
  packet and enqueue it; the queue is drained on the client tick.
- **A rotation that arrives with a relocation is not an intervention.** Every
  `PlayerPositionLookS2CPacket` carries a rotation, so a warp, a spawn, or *a mine reset
  lifting the player back to the top* would read as "someone turned my head" on every
  single cycle — and with a `Pause` reaction that is a stop every cycle, forever. A staff
  check turns you where you stand, so a packet that also moves the player at least
  `RELOCATION_BLOCKS = 1.0` does not arm the rotation probe. It still releases the camera:
  not fighting a forced look is correct either way.

That second point is also why `failsafe-teleport` defaults to **off** — this user's mine
resets by teleporting.

### `AimSafety` (pure)

The single guard on what may reach `setYaw`/`setPitch`:

- `sanitizePitch(float)` — NaN/Inf rejected, clamped to `[-90, 90]`.
- `isWritable(float yaw, float pitch)` — both finite.
- `restorable(liveYaw, livePitch, savedYaw, savedPitch, maxDeg)` — whether the deactivate
  restore may fire. False once the player has taken the mouse back, which is the only case
  where the restore is not already a no-op.

### Changes to existing files

- **`RotationSlew.advance`** — a gap larger than `MAX_FRAME_SEC = 0.1` is a stall, not a
  frame: drop the carried velocity and integrate at most `MAX_FRAME_SEC`. The per-frame
  step is then bounded by `maxSpeed * MAX_FRAME_SEC` ≈ 90° at the ceiling floor. At 10 FPS
  and above nothing changes; below it the head tracks slightly slower instead of whipping.

  *Found while testing:* clamping alone is not enough. Explicit integration of a
  critically damped law is stable only while `w·h < 2`, i.e. `h < 2·tau` — 80 ms at the
  default 40 ms smoothing. Both the clamped stall step and any client below ~12 FPS
  exceed that, and past it the tracker does not converge, it oscillates; the speed and
  acceleration clamps then turn the divergence into a full-rate shudder, every frame of
  which is a look packet. So the frame is integrated in sub-steps no longer than `tau`,
  and `w` is never allowed to exceed `1/h`. At any normal frame rate this is a single
  step and the arithmetic is unchanged — the existing tests confirm it. This was a
  latent bug in the pre-existing code, not one the clamp introduced.
- **`SuperMiner.getCrosshairBlock()`** — ray from the live `mc.player.getYaw()/getPitch()`.
  The `range` setting still bounds the ray, so nothing else in the selection logic moves.
- **`SuperMiner.onTick`** — hard gate: with `mc.currentScreen != null`, release every key
  and return with `driveRotation` left false.
- **`SuperMiner.onDeactivate`** — restore behind `AimSafety.restorable`, and via
  `continuousYaw` so even the permitted case cannot wrap.
- **`SuperMiner.applyRotationFrame`** — sanitize at the write point; skip while the
  failsafe holds the camera.
- **New `@EventHandler onPacket(PacketEvent.Receive)`** — feeds `SuperMinerFailsafe`.
  During a forced-rotation grace window the module stops driving entirely, so the client's
  own echo of the server rotation goes out untouched (`BadPacketsB`) and the slew
  re-anchors on the new angle instead of fighting it.
- **New setting group `Failsafe`** — enable, reaction mode, rotation threshold (deg),
  teleport threshold (blocks), confirm window (ms), react delay (ms), pause-on-screen,
  webhook URL, webhook mention.

## Testing

New pure tests, mirroring the existing `AimModulo360Test` idiom of encoding the anticheat's
own predicate verbatim:

- `RotationSlewTest` — no single frame moves the head further than the bound, for gaps from
  one frame to ten seconds; normal-rate frames are unchanged by the clamp.
- `AimModulo360Test` — a frame gap driven through the slew never produces Grim's flag
  shape; the deactivate restore never produces it either.
- `FailsafeArbiterTest` — priority ordering, several suspicions collapsing into one
  commit, withdraw before commit cancels, withdraw after commit does not, commit fires once.
- `RotationProbeTest` — persisted vs reverted vs pending, the 360/0 exemption, sub-threshold
  rotations ignored.
- `TeleportProbeTest` — displacement confirmed only after the window, reverted displacement
  withdraws.
- `AimSafetyTest` — NaN/Inf rejected, clamp boundaries, restore refused once the head moved.
- `WebhookPayloadTest` — JSON shape and escaping.

## Addendum — D7: the rotation check fires on echoes of our own look

Found in use: the rotation failsafe trips when nobody has touched the player.

The check asked "does the angle in this packet differ from my live head by more than the
threshold". For a bot that turns at 450-750 deg/s that predicate is close to *always true*,
because the server's copy of our rotation is stale by at least one round trip and it is that
stale copy the server sends back:

- an anti-cheat **setback** restores a tracked state several ticks old;
- a **resync**, or any plugin teleport built from `player.getLocation()`, carries whatever
  yaw and pitch the server last received from us;
- every `PlayerPositionLookS2CPacket` carries a rotation whether or not one was intended.

One tick of lag at sweep speed is 22-37 degrees — three times the 10 degree default. So a
setback read as "somebody turned my head 30 degrees" and, with the default Pause reaction,
stopped the module for 30 seconds. The `RELOCATION_BLOCKS` filter did not help: a setback
moves you *back*, typically well under a block.

**Fix.** Split the one question into the two that were being conflated:

1. *Did the server move my head at all?* → hand the camera back. Unchanged predicate.
2. *Did somebody choose where it went?* → arm the failsafe. New, much narrower.

The second gets a new pure class, `RotationHistory`: a per-tick ring buffer of the angles we
recently held. A rotation we held inside the echo window is one the server could be handing
back; one we never held is one somebody picked. Per-tick sampling is the right resolution
because that is exactly the rate vanilla sends movement packets, so the server has seen those
values and no others.

It matches against the **path** through the samples, not the sample points: consecutive ticks
are up to 37 degrees apart while the tolerance is 10, so point matching would leave a hole in
the middle of every gap. Each consecutive pair is unwrapped onto one continuous line (so the
+-180 seam and an accumulated yaw are handled the same way `deviates` already handles them)
and tested as an interval on both axes.

Two secondary changes fall out:

- A server look classified as an echo or as part of a relocation now gets a short
  `ECHO_CAMERA_GRACE_MS = 150` camera grace instead of the full confirmation window. Long
  enough for the next movement packets to echo the server's angle, which is all
  `BadPacketsB` asks; the previous 500 ms cost half a second of mining on every mine reset.
- The history is not recorded while the confirmation window is open — inside it the head is
  wherever the server put it, and letting a forced angle in would make the next packet
  carrying that same angle look like an echo of our own.

**Known limit, tested and pinned.** Yaw alone stops discriminating once the window covers a
full turn (~720 ms at 500 deg/s), because then every direction is one we held. Pitch carries
the discrimination there: both axes must match the *same* segment, and a mining head lives in
a narrow pitch band while a staff check does not. This is why the window is a setting
(`failsafe-rotation-echo-window`, default 1000 ms, 0 = off) and why the pitch axis is not
optional.

New tests: `RotationHistoryTest` — echo of a stale rotation, an angle between two samples, an
angle never swept through, same yaw at a different pitch, the window cutoff, the seam, an
accumulated yaw, buffer wrap-around, the full-turn limit, non-finite input, reset.

## Out of scope

Deliberately not in this change, and why:

- **GCD / sensitivity quantisation** — unused by any live Grim check for digging.
- **Attack duty-cycle micro-pauses** — costs BPS; a separate decision.
- **Wobble frequency randomisation, ease-curve pooling** — behavioural polish, no packet
  consequence; worth doing but orthogonal to the defects above.
- **Session/break scheduling** — a larger feature in its own right.
