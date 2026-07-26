# Discord control bot — design

Date: 2026-07-27
Status: approved, not yet implemented

## Problem

The addon can talk but cannot listen. `feature/superminer/webhook/` posts Discord webhook
messages — failsafe trips, a status heartbeat with a screenshot, chat mentions, disconnects,
death, stuck detection — and that is the whole of it. A webhook is a write-only URL; there is
no protocol by which a reply reaches the client.

So the operator who gets the message that matters — staff standing on your head, a `/msg` from
an admin, the miner wedged at zero blocks per second — can read it on a phone and do nothing
about it. The one thing they need is the one thing the design cannot express: **stop, say
something back, leave the server**.

## Goals

Replace the webhook with a Discord **bot** that keeps every existing notification and adds
control:

- Slash commands, not a text prefix, with Discord's own argument types and autocomplete
- Control of SuperMiner: start, stop, timed pause, status on demand
- Control of the game: send a chat message or a server command, disconnect, reconnect
- Control of the client: screenshot on demand, list and toggle any Meteor module
- A user-ID allowlist, because a slash command is visible to everyone in the guild
- Every existing notification, delivered over the bot instead of the webhook

## Non-goals

- **A chat relay.** Mirroring in-game chat into the channel and back was considered and cut.
  `/say` covers the need; a relay adds a second stream of state to keep consistent.
- **Killing the game client.** `/disconnect` is the escape hatch that was asked for.
- **Movement or combat control.** Driving the player from a phone is a different feature with
  a different risk profile.
- **Encrypting the bot token at rest.** See "Security" — it is called out, not solved.
- **A settings migration.** `webhook-url` is dropped, not converted; the bot needs a token the
  old setting never held, so there is nothing to migrate.

## Feasibility, verified against the actual jars

Checked against MC 1.21.11 (yarn build 6), Meteor 1.21.11-SNAPSHOT and the real test classpath,
not assumed:

| Fact | Evidence |
|---|---|
| Gson is on the compile **and unit-test** classpath without a Gradle change | A probe test importing `com.google.gson.JsonParser` compiled and passed, then was deleted |
| `Modules.get().get(String)`, `getAll()`, `isActive(Class)` | `javap` on `meteor-client-1.21.11-SNAPSHOT.jar` |
| `ChatUtils.sendPlayerMsg(String)` — handles a leading `/` itself | same jar |
| `ClientPlayNetworkHandler.sendChatMessage(String)` / `sendChatCommand(String)` | `javap` on the named MC jar |
| `MinecraftClient.disconnect(Text)`, `getCurrentServerEntry()` | same |
| `ConnectScreen.connect(Screen, MinecraftClient, ServerAddress, ServerInfo, boolean, CookieStorage)` | same — reconnect is reachable |
| `ServerAddress.parse(String)`, `ServerInfo.address` | same |
| `java.net.http.WebSocket` | JDK 11+; the project targets 17 |

**No new Gradle dependency.** WebSocket from the JDK, Gson from Minecraft's classpath, outgoing
JSON already hand-built in `WebhookPayload`.

## The transport decision, and why slash commands force it

Discord delivers interactions by exactly two routes: an **Interactions Endpoint URL** (Discord
POSTs to a public HTTPS server — impossible for a game client behind NAT) or the **Gateway
WebSocket**. There is no REST endpoint to poll for interactions. Choosing slash commands over a
`!` prefix therefore chooses the gateway; a REST poll of `GET /channels/{id}/messages` would
only ever work for prefix commands.

One thing this buys back: **interactions need no privileged intent.** Intents gate gateway
*events*, and we subscribe to none — `IDENTIFY` carries `intents: 0`. `INTERACTION_CREATE` is
delivered regardless. So the Dev Portal setup is *simpler* than message polling, which would
have required toggling the privileged `MESSAGE_CONTENT` intent.

## Architecture

A new module `ru.smole.addon.feature.SmoleBot` in the `Smole` category, registered by a line in
`SmoleAddon.onInitialize()` like every other feature, plus a package `ru.smole.addon.bot/`.

**The bot is a separate module, not a SuperMiner setting group.** `/miner state:start` and
`/reconnect` must work *while SuperMiner is off* — otherwise remote start is impossible by
construction, and a kick that disables the miner would also kill the only way to recover. The
bot's lifetime is its own module's lifetime.

The package follows the discipline the notification package already established: everything that
can be wrong is pure and tested without Minecraft and without a network; everything touching the
socket, GL or the game is a thin wrapper behind an interface.

```
                 network                  pure logic                      game
                 ───────                  ──────────                      ────
  Discord ──ws──► DiscordGateway ──JSON──► GatewayProtocol ──actions──► (socket)
  Discord ──ws──► DiscordGateway ──JSON──► InteractionParser ──► BotCommand
                                                    │
                                           CommandAuthorizer
                                                    │
                                            CommandExecutor ──mc.execute──► game
                                                    │
  Discord ◄─http─ DiscordRest ◄──CommandReply────────┘
```

### Components

| Class | Responsibility | Pure |
|---|---|---|
| `DiscordGateway` | Opens the WebSocket, **reassembles multi-frame text messages** (`Listener.onText` delivers chunks with a `last` flag), hands complete JSON to a listener, sends what it is told. No decisions. | no |
| `FrameAccumulator` | The reassembly buffer, split out so the trap above is testable. | **yes** |
| `GatewayProtocol` | The state machine. In: opcode + JSON + current state. Out: an ordered list of `Action`s. Owns op 10/11/7/9, the zombie-connection check and the fatal close codes. | **yes** |
| `Backoff` | Reconnect delay: exponential with a cap and a reset on a successful READY. | **yes** |
| `InteractionParser` | Raw `INTERACTION_CREATE` JSON → `BotCommand(name, options, userId, userName, interactionId, token)`. Gson. | **yes** |
| `CommandAuthorizer` | Is this user ID allowed. Normalises `<@123>`, `123`, surrounding whitespace. | **yes** |
| `CommandCatalog` | The JSON array of application-command definitions sent at registration. | **yes** |
| `CommandExecutor` | The only class that knows Minecraft exists. Hops to the client thread via `mc.execute`, produces a `CommandReply`. | no |
| `DiscordRest` | The one HTTP class. Blocking, `Authorization: Bot <token>`: post to a channel (JSON or multipart), register commands, acknowledge an interaction, edit the original response, `GET /users/@me`. Honours `retry_after`. Swallows everything. | no |
| `BotTransport` | Implements the existing `AlertNotifier.Transport` by delegating to `DiscordRest`. This is the whole of the webhook replacement, and it lets `DiscordTransport` be deleted so the notify package holds no HTTP at all. | no |

### Three decisions worth naming

**1. Every reply is deferred.** Discord kills an interaction not acknowledged within 3 seconds.
A hop to the client thread has unbounded latency if the client is stalling — which is exactly
when `/status` is most wanted. So the flow is uniform: acknowledge with type 5
(`DEFERRED_CHANNEL_MESSAGE_WITH_SOURCE`) the moment the interaction is parsed and authorized, do
the work, then `PATCH /webhooks/{app_id}/{token}/messages/@original`. It costs ~300 ms on
instant commands and removes a class of races.

**2. Application ID and guild IDs are not settings.** The application ID comes from
`GET /users/@me` on connect, which doubles as an immediate token check with a readable error.
The guild list comes from the READY payload. Commands are registered per guild (`PUT
/applications/{app_id}/guilds/{guild_id}/commands`), which takes effect immediately, unlike
global registration's propagation delay of up to an hour. If READY carries no guilds, fall back
to global registration and say so in chat. Settings therefore stay at three: **token, channel
ID, allowlist**.

**3. Threading.** Gateway callbacks arrive on the JDK HTTP client's executor. Parsing and
authorization are pure and happen there. Execution hops to the client thread with `mc.execute`.
The REST reply hops back to a worker. Heartbeats run on a single-threaded
`ScheduledExecutorService`. Nothing blocking ever runs on the client thread, and nothing
touching `mc` ever runs off it.

## Commands

| Command | Options | Behaviour |
|---|---|---|
| `/status` | — | Uptime, blocks, BPS, health, coordinates, server, plus a screenshot. The heartbeat content, on demand. |
| `/miner` | `state: start \| stop \| toggle` (required) | Enables/disables SuperMiner. |
| `/pause` | `minutes: int 1–240` (required) | Disables SuperMiner and **re-enables it automatically** after N minutes, counted on the client tick. A second `/pause` replaces the pending resume; `/miner state:start` cancels it. |
| `/say` | `text: string` (required) | Sends as the player via `ChatUtils.sendPlayerMsg`, which routes a leading `/` to `sendChatCommand` and anything else to `sendChatMessage`. |
| `/disconnect` | `reason: string` (optional) | Leaves the server with the given reason, default "Disconnected by bot". |
| `/reconnect` | — | Reconnects to `getCurrentServerEntry()`, or to the last entry remembered before the disconnect if the client is already at the main menu. Fails clearly when there is no remembered server. |
| `/shot` | `inventory: bool` (optional, default false) | A screenshot now; with `inventory:true` also a frame of the inventory GUI, reusing `GameScreenshotSource`. |
| `/modules` | `filter: string` (optional) | Lists Meteor modules, active ones marked. Paged to stay under Discord's 2000-character message limit. |
| `/toggle` | `module: string` (required) | Toggles any Meteor module by name. An unknown name replies with the three closest matches rather than "not found". |

Command names must satisfy Discord's `^[-_\p{L}\p{N}]{1,32}$`, be lowercase, and carry a
description of 1–100 characters. `CommandCatalogTest` asserts this so a violation fails a unit
test rather than arriving as an HTTP 400 on someone's first launch.

## Security

- **Allowlist of Discord user IDs**, a `StringListSetting` on the module. **An empty list denies
  everyone** — the default, so a module switched on with a token already pasted is not standing
  open.
- A denied command replies **ephemerally** (visible only to the sender) *and* posts an alert to
  the channel naming the user and the command they tried. Somebody else reaching for
  `/disconnect` is itself an event the operator must learn about.
- **The bot token sits in Meteor's config file in plaintext**, exactly as the webhook URL did.
  The difference is what it is worth: the URL let a thief send messages, the token lets them
  control the Minecraft account. This design does not solve that; it states it, and the token
  setting's description says it in the UI.
- The bot needs no privileged intent and no permission beyond viewing the channel and sending
  messages there.

## What happens to the webhook

The notification settings and their behaviour survive intact; only delivery changes.

- **The `webhook-url` setting is deleted.** It currently gates the whole group through
  `visible()`; that role passes to "the bot module is enabled and configured".
- **`AlertDispatcher.Config.url` survives untouched**, and so does `AlertDispatcher` and its test.
  The field keeps both its jobs — the blank-means-drop gate and the destination — it is simply
  filled from a different source: the bot module's channel endpoint
  `https://discord.com/api/v10/channels/{channelId}/messages`, blank whenever the bot is
  unconfigured or disconnected. `AlertNotifier` is likewise unchanged: it already hands the URL
  to an injected `Transport`.
- **`DiscordTransport` is deleted.** `BotTransport` takes the same `Transport` interface, adds the
  `Authorization: Bot <token>` header and delegates to `DiscordRest`. After this the notify
  package contains no networking whatsoever.
- `DiscordEmbed` (`WebhookPayload` before the rename below) emits `username` only when non-blank:
  bot messages ignore the field, so sending it is noise.
- The nine existing test files in the package stay green apart from the `username` assertion.

### Package rename, as a separate first commit

`feature/superminer/webhook/` → `feature/superminer/notify/`, with `WebhookNotifier` →
`AlertNotifier`, `WebhookDispatcher` → `AlertDispatcher`, `WebhookSettings` → `NotifySettings`,
`WebhookPayload` → `DiscordEmbed`. `DiscordTransport` moves under the new name unchanged and is
deleted later, once `BotTransport` replaces it. After this work no
webhook exists anywhere in the project, and a package called `webhook` would mislead every reader
who opens it later. The change is mechanical — `git mv` plus `package`/`import` lines — and lands
as its own commit **before** any behaviour change, so the noisy diff never mixes with the logic.
`CLAUDE.md`'s layout section is updated in the same commit.

## Error handling

| Failure | Behaviour |
|---|---|
| Invalid token (close 4004), or `GET /users/@me` returns 401 | Error to the in-game chat via `ChatUtils.error`, **module disables itself**. Never a reconnect loop. |
| Close 4013/4014 (invalid or disallowed intents) | Same terminal handling; these are configuration faults, not transients. |
| Connection dropped | Reconnect with exponential backoff and RESUME. `op 9` with `resumable: false` starts a fresh IDENTIFY. |
| Heartbeat sent, no ACK before the next one is due | Treat the connection as a zombie: close and reconnect. |
| HTTP 429 | Sleep for `retry_after` from the response body, then retry once. |
| Command arrives with no player in a world | A clear "not in game" reply, not silence. |
| Any exception inside the socket listener | Logged at debug and swallowed. The network must never throw into the game thread. |
| Module disabled while a command is in flight | The reply is still sent; the executor checks module state, not socket state. |

## Testing

Pure tests, no Minecraft and no network, in `src/test/java/ru/smole/addon/bot/`:

- **`GatewayProtocolTest`** — hello → identify with `intents: 0`; the heartbeat interval is taken
  from hello; ack tracking; a missing ack forces reconnect; `op 7` resumes; `op 9` resumable
  resumes and non-resumable re-identifies; sequence numbers are stored and replayed on RESUME;
  4004/4013/4014 produce `FatalStop` and never a reconnect.
- **`FrameAccumulatorTest`** — a message split across three frames reassembles; `last=true` on a
  single frame passes straight through; the buffer resets between messages.
- **`InteractionParserTest`** — realistic `INTERACTION_CREATE` payloads; a missing optional
  option; an option of an unexpected type; a member-less (DM) payload where the user lives at
  `user` rather than `member.user`.
- **`CommandAuthorizerTest`** — an empty allowlist denies everyone; `<@123>`, `123` and `" 123 "`
  all match the same user; an unknown ID is denied.
- **`CommandCatalogTest`** — every command name and description satisfies Discord's constraints;
  required options precede optional ones (Discord rejects the reverse).
- **`BackoffTest`** — the delay grows, is capped, and resets after a successful READY.

`CommandExecutor`, `DiscordGateway`, `DiscordRest` and `BotTransport` are the untested edge, kept
deliberately thin, and each is reachable only through an interface the pure tests substitute.

## Verification

The unit suite proves the logic. The parts it cannot reach need one in-game session:

1. Enable the module with a valid token, empty allowlist — commands must be refused.
2. Add your own ID — commands must work.
3. `/status` returns a screenshot; `/say hello` appears in game chat; `/toggle` flips a module.
4. `/pause 1` stops the miner and it restarts by itself a minute later.
5. `/disconnect` leaves; `/reconnect` returns from the main menu.
6. Paste a deliberately wrong token — the module must disable itself with one error, not loop.
