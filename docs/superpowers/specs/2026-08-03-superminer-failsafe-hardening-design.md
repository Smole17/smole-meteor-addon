# SuperMiner failsafe hardening — design

Date: 2026-08-03
Status: approved, ready for implementation
Targets: `ru.smole.addon.feature.superminer.failsafe`, `SuperMiner`, `MinerSettings`.

Four changes to the reactive layer. Two close holes in what it detects; two add
detectors it never had. Every Minecraft API fact below was read from the mapped
1.21.11 bytecode or from the addon's own source, not inferred.

Out of scope, deliberately: the pickaxe-durability / inventory-full guard, session
breaks, humanised resume, a `Logout` reaction, and the proximity refinement. All
five are recorded in "Further steps" at the end.

---

## 1. The world signal is nearly blind

### Root cause — confirmed from source

`SuperMinerFailsafe.onWorldChange` (`SuperMinerFailsafe.java:165`) is called from
exactly one place: `SuperMiner.onGameJoined` (`SuperMiner.java:479-482`), which
subscribes to Meteor's `GameJoinedEvent`. Meteor fires that from
`ClientPlayNetworkHandler.onGameJoin` — the full login handshake.

A move between two worlds of the *same* server does not send `GameJoinS2CPacket`.
It sends `PlayerRespawnS2CPacket`, whose `commonPlayerSpawnInfo().dimension()`
returns the destination's `RegistryKey<World>` (verified:
`net.minecraft.network.packet.s2c.play.CommonPlayerSpawnInfo#dimension`). Nothing
in the addon listens for it.

So today: `/warp jail`, `/mvtp`, a nether portal, or any plugin that moves you to
another world trips **no failsafe at all**. `failsafe-world-change` is on by
default and, on a single-server multi-world setup, has never fired.

This is not a vanilla-dimensions-only concern. CraftBukkit gives every extra world
its own dimension key in the `minecraft` namespace, so Multiverse worlds are
distinct keys on the wire exactly like the Nether is.

### Fix

A new pure detector, `WorldChangeProbe`, holding the last observed world key as an
opaque `String`:

```java
public enum Verdict { FIRST, SAME, CHANGED }
Verdict observe(String key)
void reset()
```

A null or blank key is ignored outright — state untouched, `SAME` returned — so a
transient absence of a world cannot fabricate a `CHANGED` on the way back into one.
`FIRST` is returned once, for the observation that primes the probe.

It is fed by **polling**, not by parsing a packet: `SuperMinerFailsafe.tick` reads
`mc.world.getRegistryKey().getValue().toString()` once per tick, at the very top,
before `drainInbox`. Polling is strictly better than a packet listener here:

- it catches a world change whichever packet carried it, including ones we have
  not enumerated;
- it needs no netty-thread work and no queue entry;
- `World.getRegistryKey()` is `public` (verified in bytecode) — no accessor mixin.

`GameJoinedEvent` keeps its existing path as a second, independent trigger. It is
not redundant: a proxy hop between two Bungee/Velocity backends can land you in a
world whose key is still `minecraft:overworld`, and only the join packet reveals
that. The two paths converge on the same `arbiter.suspect(WORLD_CHANGE, …)`, and
the arbiter's dedup (`FailsafeArbiter.suspect` returns early on a repeat) makes a
double signal free.

---

## 2. The teleport check cannot tell a mine reset from an intervention

### Root cause — confirmed from source

`drainInbox` (`SuperMinerFailsafe.java:261-264`) arms `TeleportProbe` on any
server position whose displacement from the previous tick reaches
`FS_TELEPORT_BLOCKS = 10.0` (`SuperMiner.java:70`). Two consequences:

**a) Cross-world coordinates are compared as if they were commensurable.** On a
world change the queued position packet carries a destination in the *new* world,
and `prevX/prevY/prevZ` still hold the *old* world's coordinates. The distance
between them is meaningless — it can be enormous or, by coincidence, zero. If
`failsafe-teleport` is on, this arms the probe with a garbage displacement and, if
`failsafe-world-change` happens to be off, reports "teleport" for what was a world
change.

**b) The routine is indistinguishable from the exceptional.** The operator's mine
resets by teleporting the player 10–60 blocks upward, in the same world, every
cycle. At a 10-block threshold every reset trips. That is why
`failsafe-teleport` ships **off** (`MinerSettings.java:479-485`) and why its
description tells the operator to leave it off — a detector disabled by its own
false-positive rate detects nothing.

### Fix

**b.1 — world-aware suppression.** When `WorldChangeProbe` returns `CHANGED` on a
tick, `tick()` clears `inbox` (every queued move belongs to the transition),
resets `teleportProbe`, raises the `WORLD_CHANGE` suspicion, then takes the same
exit as the existing `!primed` branch (`SuperMinerFailsafe.java:193-197`):
snapshot the current position and rotation and return. The next tick therefore
compares against a base taken *in the new world*, and position across a world
boundary is never compared at all.

This is the literal reading of "check the teleport against the world too": the
world verdict is resolved *first*, and the teleport detector only ever sees what
the world verdict did not already explain.

**b.2 — two thresholds, chosen by where you landed.** `failsafe-teleport` keeps
its setting name — renaming it would silently reset the value in every saved
Meteor config, which are keyed by name — but its meaning narrows to "a teleport
**within the same world**", and it arms against:

| Destination | Threshold | Rationale |
|---|---|---|
| inside the mining area, or `use-area` off | `FS_TELEPORT_BLOCKS = 100` | the reset moves ≤60; 100 clears it with margin |
| outside the mining area | `FS_TELEPORT_ESCAPE_BLOCKS = 10` | the reset never puts you outside your own mine |

`MiningArea.contains(BlockPos)` (`MiningArea.java:82-87`) already returns `true`
unconditionally when `use-area` is off, so the second row simply never fires in
free-Sweep mode and the expression needs no special case.

Thresholds stay `private static final` constants on `SuperMiner`, per the
convention established by the 2026-08-03 settings collapse: which detectors are
armed is a setting, how sensitive each one is is not.

**b.3 — `TeleportProbe` must remember the threshold it armed with.**
`poll` currently re-reads the threshold from the caller
(`TeleportProbe.java:48-54`). Arming at 10 and polling at 100 would read every
escape teleport as `REVERTED`. The probe gains an `armedThreshold` field set in
`onServerPosition` and used by `poll`; `poll`'s threshold parameter is dropped.

**b.4 — the decision moves into a pure policy.** `TeleportScopePolicy`, following
`DescentDepthPolicy` / `BodyPinPolicy` / `LayerDwellPolicy`:

```java
record Decision(boolean arm, double thresholdBlocks) { }
static Decision decide(boolean sameWorldEnabled, boolean insideArea,
                       double normalBlocks, double escapeBlocks)
```

No `worldChanged` parameter: the cross-world suppression in b.1 is structural —
`tick` exits before `drainInbox` is reached — so the flag would be a dead constant
at the only call site.

`SuperMinerFailsafe` stays plumbing; the matrix is unit-tested.

**b.5 — default flips to ON.** With the reset no longer able to reach either
threshold, the check is finally worth having armed.

---

## 3. Chat is watched but never acted on

### Root cause — confirmed from source

`ChatWatch.isAboutMe(line, self, keywords)` already decides whether a chat line was
aimed at us, and `MinerNotifications.onChatLine` (`MinerNotifications.java:127-138`)
already calls it. The result goes to Discord and nowhere else — the module keeps
mining while a staff member is typing your name at you. On a live server that is
the *first* thing that happens, before any rotation or teleport.

### Fix

New `FailsafeType.CHAT_MENTION`, wired from `SuperMiner.onReceiveMessage`
(`SuperMiner.java:485-488`) — **not** from `MinerNotifications.onChatLine`, which
returns early unless the Discord bot is configured (`:131`). The failsafe must not
depend on Discord being set up.

**A separate keyword list.** `failsafe-chat-keywords` (a `StringListSetting`,
default empty), compiled through the existing `ChatKeywords` cache. Reusing
`notify.chat-keywords` is not acceptable: an over-broad entry there merely
*swallows alerts* (already recorded as a known trap), whereas the same entry here
would **pause the module on every chat line**. Different blast radius, different
list.

With an empty list the trigger is name-matching alone, which is what
`ChatWatch.isAboutMe` does when given no keywords.

**Default OFF, plus a self-disarming valve.** The false-positive shape is
server-specific and cannot be known from here: an auto-sell plugin broadcasting
`smole17 продал предметов на 1000$` once a minute contains the player's name and
would wedge the module permanently. `ChatWatch`'s own documented limitation —
a custom chat format like `[VIP] Name: text` reads our own outgoing messages back
as mentions — is the same hazard from the other direction.

So: **3 chat suspicions within 5 minutes disarms the chat detector for the rest of
the session**, with one `CRITICAL` alert (`chat trigger disarmed: too noisy`).
Suspicions are counted, not commits, so the valve closes before the escalation in
§5 can convert the noise into a module shutdown. Without this valve, turning the
setting on is a lottery whose losing outcome presents as "the module mysteriously
stopped mining".

"The rest of the session" means until `SuperMinerFailsafe.reset()`, which
`SuperMiner.onActivate` and `onDeactivate` already call
(`SuperMiner.java:223`, `:257`). Toggling the module off and on re-arms it — the
operator's natural response after fixing the keyword list.

---

## 4. A server-opened GUI is invisible to the failsafe

### Root cause — confirmed from source

`InventoryOpenEvent` exists and is posted for every `OpenScreenS2CPacket`
(`ClientPlayNetworkHandlerMixin.java:27-40`). Four other feature modules subscribe
to it. The failsafe layer does not.

A plugin opening a menu on you — a captcha, a `/check` panel, a verification GUI —
is an intervention with no benign explanation, and it is precisely the moment the
module is still holding the attack key into a screen it did not open.
`SuperMiner.tick` does stand down while `mc.currentScreen != null`
(`SuperMiner.java:323-326`), but silently and incidentally: no alert, no arbiter
commit, nothing in the Discord feed telling the operator a menu was opened on
their AFK client.

### Fix

New `FailsafeType.SERVER_SCREEN`, and a `SuperMiner` handler for
`InventoryOpenEvent`.

**Thread discipline.** The mixin injects at `@At("HEAD")` of `onOpenScreen`,
*before* `NetworkThreadUtils.forceMainThread` — so the event is posted on the
**netty thread**, exactly like `PacketEvent.Receive`. The handler therefore must
not read the world or the player. It sets a `volatile long pendingScreenAtMs`
stamped with `MinerClock.nowMs()` (`System.nanoTime()`-based and safe from any
thread, per `MinerClock`'s own contract), and `tick()` consumes it on the client
thread.

**Default ON.** Unlike the chat trigger, the false-positive surface here is small
and predictable: client-side screens (the player's own inventory) send no such
packet, so only a container the *server* opened can fire it.

---

## 5. Ten identical pauses is itself a signature

### Root cause

`FailsafeArbiter` randomises the delay before each reaction, for a reason spelled
out in its own javadoc: a fixed latency between stimulus and response is a tell.
But the *reaction* never varies. A staff member who probes the same client six
times gets six 30-second pauses and six identical resumptions — a stronger, longer
signal than the one the jitter was added to hide. Nothing in the layer counts how
often it has fired.

### Fix

**`FailsafeHistory`** — a pure sliding-window ledger of event timestamps:

```java
void record(long nowMs)
int countWithin(long windowMs, long nowMs)
void reset()
```

Deliberately type-free. One class, two *instances*: committed trips drive the
escalation here, chat suspicions drive the valve in §3. A `FailsafeType` field
would be constant in both.

**Rule: 3 commits within 15 minutes promote the effective reaction to `Disable`,**
even when the setting says `Pause`. Three interventions in a quarter of an hour is
not a warp pad someone walked past; it is a person working on you, and the correct
response to that is to stop being there.

**Structural consequence.** `SuperMiner.tick` currently decides whether to switch
off by reading the setting directly:

```java
boolean disabling = cfg.failsafe.get() && cfg.failsafeReaction.get() == FailsafeReaction.Disable;
```
(`SuperMiner.java:300`)

That must become `failsafeLayer.effectiveReaction()`: the reaction `commit()`
actually applied, held as a field alongside `committed` and recomputed on every
commit.

`holdsControl` needs no change. Its `lastReaction` branch
(`SuperMinerFailsafe.java:350`) only distinguishes `AlertOnly`, which escalation
never promotes, and a promotion to `Disable` toggles the module off inside the same
tick — so the configured reaction and the effective one can never disagree at that
branch.

The promotion is evaluated inside `commit()`, after `FailsafeHistory.record`, so
the trip that *reaches* the threshold is itself the one that disables. Escalation
never applies to `AlertOnly`: that mode exists to tune thresholds against a live
server without the module reacting, and silently turning it into a shutdown would
defeat the only reason to select it.

---

## Priority table

`FailsafeType.priority()` orders *causes*, lower first, so one intervention that
trips several detectors produces one reaction to the most specific fact.

| Priority | Type | Placement rationale |
|---|---|---|
| 2 | `WORLD_CHANGE` | every other symptom is downstream of it |
| **3** | **`SERVER_SCREEN`** | a menu opened on you has no benign reading |
| 4 | `FORCED_ROTATION` | unchanged |
| 5 | `TELEPORT` | unchanged |
| 6 | `PLAYER_NEARBY` | unchanged |
| **7** | **`CHAT_MENTION`** | loosest signal; if staff both wrote and rotated, report the rotation |

Priority 1 stays free, as it is today.

---

## Settings after this change

Group `Failsafe`, in registration order (order is load-bearing — saved configs key
on names, and the group's ordering is what the operator sees):

| Setting | Type | Default | Change |
|---|---|---|---|
| `respect-server-rotation` | bool | on | — |
| `failsafe` | bool | on | — |
| `failsafe-reaction` | enum | `Pause` | description notes it can be promoted by repeats |
| `failsafe-rotation` | bool | on | — |
| `failsafe-teleport` | bool | **on** (was off) | now means *same-world*; description rewritten |
| `failsafe-player-nearby` | bool | off | — |
| `failsafe-world-change` | bool | on | description notes it now covers same-server world moves |
| **`failsafe-server-screen`** | bool | **on** | new |
| **`failsafe-chat`** | bool | **off** | new |
| **`failsafe-chat-keywords`** | string list | empty | new; visible only when `failsafe-chat` is on |

New constants on `SuperMiner`, beside the existing `FS_*` block
(`SuperMiner.java:66-76`):

```java
FS_TELEPORT_BLOCKS         = 100.0   // was 10.0 — same-world, inside the area
FS_TELEPORT_ESCAPE_BLOCKS  =  10.0   // same-world, landed outside the area
FS_CHAT_NOISE_TRIPS        =   3
FS_CHAT_NOISE_WINDOW_MS    = 300_000
FS_ESCALATE_TRIPS          =   3
FS_ESCALATE_WINDOW_MS      = 900_000
```

---

## Diagnostics

One new token on the per-second diag line, `fs`:

```
fs <last-committed-type>@<seconds-ago> [chat:off] [esc:n/3]
```

`none` when nothing has committed. This is not decoration: the depth-cap and
front-drill defects were each invisible for weeks because there was no way to tell
"did not fire because it should not have" from "did not fire because it is dead".
Every detector added here is one whose correct behaviour is silence, which is the
same failure mode. The `chat:off` marker in particular is the only way the operator
learns the noise valve disarmed something.

---

## Tests

New:

- `WorldChangeProbeTest` — first key does not trip; repeat does not trip; a
  different key trips exactly once; blank/null never trips; `reset` re-primes.
- `TeleportScopePolicyTest` — the full matrix of
  `sameWorldEnabled × insideArea`, and that the escape threshold is returned only
  for the outside-area case.
- `FailsafeHistoryTest` — window eviction, per-type counting, total counting, that
  an entry exactly at the window edge is handled consistently, `reset`.

Extended:

- `TeleportProbeTest` — armed at the escape threshold and polled later still reads
  `PERSISTED` (the `armedThreshold` regression).
- `FailsafeArbiterTest` — `SERVER_SCREEN` outranks `FORCED_ROTATION`;
  `CHAT_MENTION` loses to everything.

All 758 existing tests (72 classes) stay green. Build on JDK 21
(`JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`) — the default JDK 25
breaks Lombok.

---

## Further steps (not in this pass)

Recorded so they are not lost, roughly in value order:

1. **Pickaxe / inventory guard.** Neither exists. A broken pickaxe means mining
   with a fist at 0 BPS — the exact stuck pattern the module already alerts on,
   from a cause it could have foreseen. A full inventory means drops piling on the
   floor while the module carries on. Both are visible to a human at a glance.
2. **Session breaks.** Nobody mines eight hours at a constant BPS. A randomised
   break every N minutes is the single strongest anti-detection measure left.
3. **Humanised resume.** A pause ends and the head continues from the exact tick it
   stopped on. The commit window is jittered; the pause length is not.
4. **`Logout` reaction.** A fourth `FailsafeReaction` that leaves the server —
   safest for an unattended client, with the bot reporting. Needs care with
   Meteor's module lifecycle (`runInMainMenu`).
5. **Proximity refinement.** The check ships off because somebody is always nearby
   on a public mine. Narrowing it to "is looking at you" / invisible / spectator
   would make it usable.
