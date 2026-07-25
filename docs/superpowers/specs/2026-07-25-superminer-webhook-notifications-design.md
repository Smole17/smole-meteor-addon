# SuperMiner webhook notifications — design

Date: 2026-07-25
Status: approved, not yet implemented

## Problem

SuperMiner already posts to a Discord webhook, but only from one place and only as text.
`SuperMinerFailsafe.commit` (`SuperMinerFailsafe.java:324`) builds an embed inline and
hands it to a `WebhookNotifier` that holds a **single global rate limit**. Two settings
(`webhook-url`, `webhook-mention`) live inside the `Failsafe` group.

That shape has three problems for the case it exists to serve — the operator is away from
the keyboard and the client is unattended:

1. **A text line does not answer "what is happening".** Coordinates and a trip reason do
   not tell you whether staff is standing on your head or the mine reset under you.
2. **One global rate limit lets a low-value message silence a high-value one.** Once a
   periodic status exists, a heartbeat sent 40 seconds before a kick would suppress the
   kick notification. The limit must be per event kind or it inverts its own purpose.
3. **Only failsafe trips are reported.** A kick, a death, a staff DM in chat, or a bot
   wedged at zero blocks per second all end the session silently.

## Goals

Add a dedicated `Webhook` setting group covering:

- Failsafe trips (existing behaviour, re-routed)
- A periodic game-status heartbeat with a screenshot, on a configurable interval
- An optional second screenshot of the inventory GUI
- Chat mentions, disconnect/kick with reason, death and low health, stuck detection,
  session start/stop with a summary
- Severity levels, so `@`-mentions fire only for what deserves waking someone up
- The last N chat lines attached to alerts for context

## Non-goals

- **Two-way control** (`!pause`, `!status` commands from Discord). A webhook cannot
  receive; this needs a bot token and a polling loop — a separate subsystem, deferred.
- **Resource alerts** (inventory full, tool durability). Explicitly dropped from scope.
- **A "send test message" button.** The `SESSION_START` notification fires when the module
  is toggled on and serves the same purpose: it validates the URL at the moment you would
  otherwise be walking away.
- **A settings migration for the moved URL.** See "Config migration" below.

## Feasibility, verified against the actual jars

Both hard parts were checked against MC 1.21.11 (yarn build 5) and Meteor 1.21.11-SNAPSHOT
rather than assumed:

- **Screenshot capture.** `ScreenshotRecorder.takeScreenshot(Framebuffer, int, Consumer<NativeImage>)`
  exists and takes a downscale factor. `NativeImage.makePixelArray()` returns `int[]` ARGB,
  so pixels can be copied on the render thread and everything else done off-thread.
- **Image upload.** Meteor's `Http` has no byte-array body publisher — `bodyString`,
  `bodyForm` and `bodyJson` only. Multipart therefore needs a thin transport of our own
  over the JDK's `java.net.http.HttpClient`. **No new Gradle dependency.**
- **Events.** `ReceiveMessageEvent` and `GameLeftEvent` exist in
  `meteordevelopment.meteorclient.events.game`. Kick reason is carried by neither, so it
  comes from a new mixin on `ClientCommonNetworkHandler.onDisconnected(DisconnectionInfo)`,
  following the addon convention that a mixin posts a custom event to the bus rather than
  holding state.
- **Break counting.** SuperMiner already detects a real block break at `SuperMiner.java:1588`
  (the `bpsWatchId` watch). A session-wide counter hangs off that same point; no new
  detection logic.

## Architecture

New package `ru.smole.addon.feature.superminer.webhook/`.

The boundary is drawn exactly where `failsafe/` draws it, and for the same reason:
**everything that can be wrong is pure and under test; everything that touches the network,
GL or the game is a thin wrapper that makes no decisions.** SuperMiner publishes facts and
knows nothing about Discord, JPEG or HTTP.

### Pure core (JUnit, no Minecraft, no network)

| Class | Responsibility |
|---|---|
| `NotifyKind` | Event enum: `FAILSAFE`, `CHAT_MENTION`, `DISCONNECT`, `DEATH`, `LOW_HEALTH`, `STUCK`, `SESSION_START`, `SESSION_END`, `STATUS`. Carries label, default severity and default minimum interval |
| `Severity` | `INFO` / `WARN` / `CRITICAL`. Ordered, for the mention threshold; carries the embed stripe colour |
| `NotifyEvent` | Record: kind, severity, title, description, ordered fields, whether a frame is wanted |
| `WebhookDispatcher` | **The only place decisions are made**: is the kind enabled, is it rate-limited, mention or not, attach a frame or not. Rate limits are held **per `NotifyKind`** |
| `WebhookPayload` | (extend existing) builds `payload_json`: fields, colour, footer, timestamp, attachment references |
| `MultipartBody` | Assembles `multipart/form-data` from JSON + N images. Boundary is injected so tests are deterministic |
| `ChatWatch` | Ring of the last N chat lines + `isAboutMe(...)` — own nick, keywords, rejection of our own outgoing messages |
| `SessionStats` | Uptime, blocks broken, BPS, last-break timestamp (the stuck detector reads it), last known position |
| `HealthWatch` | Edge-triggered low-health / death detection with hysteresis, so 7.9↔8.1 HP does not spam |
| `JpegEncoder` | `int[]` ARGB → `byte[]` JPEG with downscale. Pure: `BufferedImage` + `ImageIO`, no GL, no MC |

### Impure edge (thin, decides nothing)

| Class | Responsibility |
|---|---|
| `ScreenshotSource` | Render-thread capture via `ScreenshotRecorder.takeScreenshot`, immediate `makePixelArray()`, hands pixels out. Optionally a second frame with the inventory GUI open |
| `DiscordTransport` | POSTs bytes via the JDK `HttpClient` |
| `WebhookNotifier` | (rewrite) the seam SuperMiner talks to: `post(NotifyEvent)`. Runs the dispatcher, requests a frame when needed, dispatches on `MeteorExecutor` |
| `WebhookSettings` | Takes a `SettingGroup`, creates every setting, exposes a `Config` snapshot. Because of it `SuperMiner.java` grows by ~40 lines rather than ~300 |

12 new files in the `webhook` package, 2 rewritten (`WebhookPayload`, `WebhookNotifier`),
plus one new event class `ru.smole.addon.event.network.DisconnectEvent` following the
existing `event/chat/`, `event/inventory/` convention, and one new mixin.

The disconnect hook needs its own mixin: `onDisconnected(DisconnectionInfo)` is declared on
`ClientCommonNetworkHandler`, not on `ClientPlayNetworkHandler`, so it cannot be injected
through the already-registered `ClientPlayNetworkHandlerMixin` (Mixin cannot inject into a
method a target class inherits without overriding). A new
`mixin/network/ClientCommonNetworkHandlerMixin` is therefore added **and registered in
`smole-addon.json`**, per the repo rule that every new mixin must be listed there. Targeting
`onDisconnected` rather than `onDisconnect(DisconnectS2CPacket)` is deliberate: the former
also covers connection loss and timeouts, which is exactly the case an unattended client
needs reported.

`SuperMiner.java` is already 5105 lines; keeping the settings in their own class is a
deliberate constraint on that growth.

### Failsafe rewiring

`SuperMinerFailsafe` stops sending anything itself:

- `commit()` loses its webhook block (the `chat.accept` line stays)
- `Config` loses `webhookUrl` and `webhookMention`
- the constructor loses `httpPost` and `webhookMinIntervalMs`
- `SuperMiner` posts a `NotifyEvent` when `tick()` returns a non-null `FailsafeType`,
  recomputing the position string from `mc.player` (which it already holds)

The failsafe package gets strictly smaller. `SuperMinerFailsafe` is not constructed in any
test (it needs a `MinecraftClient`), so the only test affected is
`failsafe/WebhookTest.java`, which moves into the new package and grows.

## Settings

New `SettingGroup` named `Webhook`, placed after `Failsafe`.

### Transport

| Setting | Type | Default |
|---|---|---|
| `webhook-url` | String | `""` — empty disables the whole section |
| `webhook-mention` | String | `""` — e.g. `<@123456789>` |
| `mention-from` | `Severity` | `Warn` — ping at this level and above; an empty `webhook-mention` means no ping regardless of severity |

### What to send

| Setting | Type | Default |
|---|---|---|
| `notify-failsafe` | Bool | `true` |
| `notify-chat` | Bool | `true` |
| `notify-disconnect` | Bool | `true` |
| `notify-death` | Bool | `true` |
| `low-health` | Double | `8.0` HP; `0` = death only |
| `notify-stuck` | Bool | `true` |
| `stuck-minutes` | Int | `5` |
| `notify-session` | Bool | `true` — start and stop with a summary |
| `notify-status` | Bool | `true` |
| `status-interval` | Int | `15` minutes (range 1–240) |

### Chat

| Setting | Type | Default |
|---|---|---|
| `chat-keywords` | StringList | empty — own nick is always matched in addition |
| `chat-context-lines` | Int | `10` (range 0–25) |

Chat context is attached to events of severity `WARN` and above. `INFO` events — the
heartbeat and the session markers — never carry it; ten lines of mining chatter under every
status message is noise that makes the status harder to read, not easier.

### Screenshots

| Setting | Type | Default |
|---|---|---|
| `screenshot-status` | Bool | `true` |
| `screenshot-alerts` | Bool | `true` |
| `screenshot-inventory` | Bool | `false` — a second frame with the GUI open |
| `screenshot-quality` | Enum | `Medium` — Low 854px/70%, Medium 1280px/85%, High 1920px/90% |

Sub-settings use `visible(...)` gating on their parent toggle, following the existing
`sgFailsafe` pattern.

### Default severities

- `CRITICAL` — `DISCONNECT`, `DEATH`, and `FAILSAFE` when the reaction is `Disable`
- `WARN` — other `FAILSAFE` reactions, `CHAT_MENTION`, `STUCK`, `LOW_HEALTH`
- `INFO` — `STATUS`, `SESSION_START`, `SESSION_END`

At the default `mention-from = Warn` the heartbeat arrives silently and everything else
pings. A phone that buzzes every 15 minutes trains its owner to ignore it, which defeats
the feature.

Per-kind rate-limit windows are **not** exposed as settings. They are constants on
`NotifyKind`. Exposing them would add a dozen numbers nobody will tune, and the one
property that matters — a heartbeat cannot silence an alarm — is structural, not a value.

### Config migration

Meteor deserialises settings by group name (`Settings.fromTag` looks up `getGroup(name)`
and skips unknown groups). Moving `webhook-url` out of `Failsafe` therefore drops the saved
value, and the URL must be pasted once after upgrading. Building a migration for a single
string is not worth the code; this is documented instead.

## Data flow

### Event sources

| Event | Source |
|---|---|
| `FAILSAFE` | `failsafeLayer.tick()` returned a type. `CRITICAL` if the reaction is `Disable`, else `WARN` |
| `CHAT_MENTION` | `@EventHandler` on `ReceiveMessageEvent` → line recorded in `ChatWatch`; published when `isAboutMe(...)` |
| `DISCONNECT` | New `DisconnectEvent` posted by `ClientCommonNetworkHandlerMixin` from `onDisconnected(DisconnectionInfo)`, carrying `reason().getString()` |
| `DEATH` / `LOW_HEALTH` | Polled in the module tick through `HealthWatch` |
| `STUCK` | `SessionStats.lastBreakMs`: module active, no failsafe pause, no break for longer than `stuck-minutes`. Fires **once** and re-arms only after the next real block break, so a genuinely wedged bot does not send one message per tick |
| `SESSION_START` / `SESSION_END` | `onActivate` / `onDeactivate`. END carries uptime, blocks, average BPS and the stop reason |
| `STATUS` | Timer in the module tick against `status-interval` |

### The path, identical for every event

```
SuperMiner (game thread)
   └─ notifier.post(NotifyEvent)
        └─ WebhookDispatcher.decide(event, cfg, nowMs)      ← pure arithmetic
             ├─ send=false  → return (disabled / rate-limited / URL empty)
             └─ send=true + wants frame? + mention?
                  ├─ frame → ScreenshotSource.capture(...)  ← render thread:
                  │            ScreenshotRecorder → makePixelArray()
                  └─ MeteorExecutor.execute(...)            ← off the game thread:
                        JpegEncoder.encode(pixels, …)
                        WebhookPayload.json(event, mention, fields)
                        MultipartBody.build(json, images, boundary)
                        DiscordTransport.post(url, body)
```

The game thread does `decide()` and a pixel copy on the render thread. No JPEG encoding and
no network on a tick — a stalled tick is its own tell.

### Inventory capture

On request `ScreenshotSource` raises a flag meaning "next frame: open `InventoryScreen`,
capture, close". Constraints:

- only when `mc.currentScreen == null`, so we never reach into a container the operator opened
- only when the failsafe layer is not holding a pause
- the module releases its keys for the duration, by the same path a failsafe `Pause` uses
- closing via `mc.setScreen(null)` sends the vanilla `CloseHandledScreenC2SPacket(0)` —
  byte-identical to what a real player closing their inventory sends, so this is not a tell

### Delivery invariant

**A missing picture never cancels a message.** If no frame arrives within 2 seconds — window
minimised, rendering stalled, a GUI in the way — the text-only version is sent. Silence is
unacceptable precisely at the moment something happened.

### Queue

Captures are serialised. `WebhookNotifier` holds a bounded buffer of 4 events; on overflow
the lowest-severity entry is dropped, ties broken by age so the oldest of equals goes first.
A `STATUS` can therefore never evict a `DISCONNECT`.

## Error handling

The governing rule: the webhook may never crash or stall the game.

| Situation | Behaviour |
|---|---|
| URL empty or invalid | `decide()` returns `send=false`. No exception, no log spam |
| HTTP failure (network, 404, 500) | `DiscordTransport` swallows it and logs at debug through `SmoleAddon.LOG`. No exception ever reaches the game thread |
| Discord answers `429` | Global 30-second transport backoff, so a rate limit is not hammered into a longer one |
| Image exceeds Discord's size limit | One re-encode at reduced quality; if still too large the image is dropped and **the text is sent** |
| Capture throws, or GL is busy | Caught; text-only version sent |
| Another GUI open at capture time | Inventory frame skipped, game frame still sent |
| Disconnect | `post()` is synchronised and safe from the netty thread; this is the one path that does not depend on a module tick. `mc.player` is already null, so coordinates come from the last position cached in `SessionStats` |
| Module toggled off mid-send | The in-flight send completes; `notifier.reset()` clears rate-limit state so a new session is never silenced by the tail of the previous one |

## Testing

Tests live in `src/test/java/ru/smole/addon/feature/superminer/webhook/`, mirroring the
package the way `failsafe/` already does.

| Test | Covers |
|---|---|
| `WebhookDispatcherTest` | Limits are independent per kind (a just-sent `STATUS` does not silence a `DISCONNECT`); a disabled kind never sends; an empty URL never sends; mention fires only at or above the threshold; `reset()` clears state |
| `MultipartBodyTest` | Byte-exact body for a fixed boundary, per-part headers, CRLF discipline |
| `WebhookPayloadTest` | Field assembly, colour per severity, escaping, attachment references (grows out of the current `WebhookTest`) |
| `ChatWatchTest` | Ring wraps correctly at capacity; own nick matched case-insensitively; our own outgoing message is not a mention; empty keyword list |
| `SessionStatsTest` | BPS, uptime, stuck-detector boundaries |
| `HealthWatchTest` | Fires once on the edge, re-arms only after recovery above the threshold, death always fires |
| `JpegEncoderTest` | Downscale preserves aspect ratio; output decodes back through `ImageIO` at the expected dimensions; size stays under the cap |

Untested by design, because they hold no decisions: `ScreenshotSource`, `DiscordTransport`,
`WebhookSettings`, and the mixin.

All existing tests must stay green. `failsafe/WebhookTest.java` migrates into the new
package as part of the work.

## Verification

Unit tests cannot prove the two parts that touch the world. After implementation, in-game
checks required:

1. Toggle the module on → `SESSION_START` arrives, proving the URL and permissions.
2. Wait one `status-interval` → heartbeat arrives with a legible screenshot and correct
   uptime/BPS/coordinates.
3. Enable `screenshot-inventory` → the second image shows the inventory GUI, and mining
   resumes within a tick or two without dropping a held key.
4. Trip a failsafe deliberately → alert arrives with a screenshot and chat context.
5. Minimise the window over a heartbeat → the text-only version arrives rather than nothing.
