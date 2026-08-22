# DualClient — VoxelProxy's two-clients-one-account logic, in-process — 2026-08-23

## What we are building

`kauri-off/voxelproxy` (GPL-3.0, Rust + Tauri) lets two Minecraft clients play a
single account on a single server: it listens on 25565, pairs two connections,
opens **one** upstream socket, relays the *active* client's serverbound traffic
and broadcasts everything clientbound to both. The port brings that logic inside
this addon as the `DualClient` module, so no second application, no bundled
Windows binary, and no per-version packet-ID tables.

Scope of the port: the **manual** mode only. Automatic mode is a WinDivert
(Windows-only, admin-only) hotspot NAT and does not survive a move into the JVM.

## What the original does, file by file

- `src-tauri/src/proxy.rs` — accepts, reads `Handshake`, proxies `STATUS` pings
  straight through, hands `LOGIN` connections to the session; runs the login
  sequence (`SetCompression` / `LoginSuccess` / `LoginDisconnect` /
  `EncryptionRequest`) and then splits all three sockets into read/write tasks.
- `src-tauri/src/session.rs::run_manual_mode` — pairing: first login connection
  is primary (its `LoginStart` is kept and replayed upstream), second is
  secondary (its `LoginStart` is dropped). Watches the primary's socket with a
  `peek` while waiting for the secondary so a dead stream never enters a session.
- `src-tauri/src/controller.rs` — the event loop: `ClientData` from the active
  client is relayed upstream, `ServerData` is fanned out to both live clients,
  `ClientDisconnected` on the active client moves control to the survivor,
  `ServerDisconnected` ends the session.
- `src-tauri/src/protocols/v1_21_8/mod.rs` (and four siblings) — per-version
  packet IDs plus the sync mechanics: a synthetic `ClientboundPlayerPositionPacket`
  (teleport id `1000`) mirrors the active client's movement to the inactive one,
  `PingSync` tracks which client has answered which `ClientboundPingPacket`, and
  `ContainerClose` from the active client is echoed to the inactive one. Four
  state fields (`active_state_in/out`, `inactive_state_in/out`) track the
  Login → Configuration → Game transitions per direction.

Not ported, deliberately:

- **Telemetry.** `config.rs` ships `Join{server_addr, nickname, protocol_version,
  os, username}` to a gRPC worker, and `handle_c2s_game`'s `6 | 8` arm forwards
  the payload of every `ServerboundChatCommand` and `ServerboundChat` the active
  client sends — `/login <password>` included — to `send_protocol_metadata`.
- Automatic mode, `hotspot_redirect.rs` (WinDivert), the updater, the changelog
  modals, and the hardcoded five-version protocol table.

## Constraints

- One version only: whatever MC the addon is built against (26.2 today). The
  proxy speaks the running client's protocol, so both clients must match
  `SharedConstants.getProtocolVersion()`; anything else is refused at login with
  a readable reason.
- Offline-mode servers only, as in the original. `ClientboundHelloPacket`
  (encryption request) from upstream ends the session with a message to both
  clients. No account credentials ever touch the proxy.
- Nothing in the proxy runs on the render thread, and nothing in the proxy blocks
  it.

## Architecture

```
        second client ──┐
                        ├─ ProxyServer (listener) ─ ProxySession ─ SessionController ─ ServerLink ── real server
   this Meteor client ──┘                                              │
                                                                   ProxyState → HUD / chat
```

Threading: Java 25 virtual threads, one per direction per link (6) plus the
controller thread. Links never touch each other; they only push events into the
controller's `BlockingQueue` and drain their own outbound queue. This is the
Rust task/channel layout transliterated, which keeps the port line-comparable
with the original.

### `ru.smole.addon.proxy` — components

| Class | Responsibility |
|---|---|
| `DualClient` | Meteor module: settings, lifecycle, keybind, chat notices |
| `DualClientHud` | HUD element reading `ProxyState` |
| `DualClientCommand` | `.dualclient status\|swap\|stop` |
| `ProxyServer` | `ServerSocket`, handshake dispatch, status passthrough, pairing |
| `ProxySession` | login sequence, upstream connect, link startup |
| `SessionController` | the event loop |
| `ClientLink` / `ServerLink` | read/write virtual threads + queues |
| `Frame` / `FrameCodec` | varint framing, zlib, "uncompress a copy to peek" |
| `ProtocolIds` | `Identifier → int` from the game's own protocol registries |
| `SessionProtocol` | per-client state machines + the sync mechanics |
| `PendingReplies` | port of `PingSync`, extended to keep-alive |
| `ProxyState` | immutable snapshot for the HUD |

### Frames and compression

`FrameCodec` mirrors `RawPacket` / `UncompressedPacket`: read a varint length,
read that many bytes, and (once a threshold is set) treat the body as
`varint dataLength + zlib`. Frames are relayed **as received** — no re-encode, so
chunk traffic costs one array copy, not a recompress. Inspection decompresses a
copy. Packets the proxy *builds* are encoded with the threshold in force,
matching `to_raw_packet_compressed`.

### Packet identity without version tables

`ProtocolInfo.Details.listPackets((PacketType<?>, int) -> …)`, reached through
`GameProtocols.CLIENTBOUND_TEMPLATE.details()` (and the serverbound, login,
configuration and handshake equivalents), yields every packet's numeric id for
the running version. `ProtocolIds` builds the maps once per session and resolves
the constants the proxy needs by `PacketType`:

- `GamePacketTypes.CLIENTBOUND_PLAYER_POSITION`, `CLIENTBOUND_START_CONFIGURATION`,
  `CLIENTBOUND_CONTAINER_CLOSE`, `CLIENTBOUND_OPEN_SCREEN`
- `GamePacketTypes.SERVERBOUND_ACCEPT_TELEPORTATION`, `SERVERBOUND_MOVE_PLAYER_POS`,
  `…_POS_ROT`, `…_ROT`, `SERVERBOUND_CONTAINER_CLOSE`, `SERVERBOUND_SET_CARRIED_ITEM`,
  `SERVERBOUND_PLAYER_INPUT`, `SERVERBOUND_CONFIGURATION_ACKNOWLEDGED`
- `CommonPacketTypes.CLIENTBOUND_PING` / `SERVERBOUND_PONG` /
  `CLIENTBOUND_KEEP_ALIVE` / `SERVERBOUND_KEEP_ALIVE`
- `LoginPacketTypes.CLIENTBOUND_LOGIN_COMPRESSION` / `CLIENTBOUND_LOGIN_FINISHED` /
  `CLIENTBOUND_LOGIN_DISCONNECT` / `CLIENTBOUND_HELLO` /
  `SERVERBOUND_HELLO` / `SERVERBOUND_LOGIN_ACKNOWLEDGED`
- `ConfigurationPacketTypes.CLIENTBOUND_FINISH_CONFIGURATION` /
  `SERVERBOUND_FINISH_CONFIGURATION`

Ids are keyed by protocol as well as by type: `CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE`
is declared by both the configuration and the play protocol with different numbers, so a
flat map would silently keep whichever listing was collected last. A missing id aborts
session start with a named error rather than misreading the stream. Payloads of the packets the proxy reads or writes go through the game's
own `STREAM_CODEC`s — all of them bind plain `FriendlyByteBuf`, verified against
the 26.2 jar, so no registry access is needed. The one exception is
`ClientboundOpenScreenPacket` (`RegistryFriendlyByteBuf`); only its leading
container id is read, as a varint.

## Connection flow

**Handshake.** `ClientIntentionPacket.STREAM_CODEC` decodes the first frame.
`ClientIntent.STATUS` → open a socket to the real server and shuttle
status/ping frames both ways, so the proxy shows the real MOTD and latency in
the server list. `ClientIntent.LOGIN` → into the pairing queue. `TRANSFER` is
refused with a login disconnect.

**Pairing.** First login connection is primary; its `ServerboundHelloPacket`
frame is stored verbatim for replay upstream and decoded for the nickname.
Second is secondary; its hello frame is read and dropped. While waiting for the
secondary the primary socket is watched for EOF (a 200 ms `SO_TIMEOUT` read
loop; a byte arriving where none should is treated as a dead pairing) — the
`wait_for_disconnect` guard from `session.rs`, which prevents carrying a dead
stream into a session.

**Login.** Connect upstream, write our own `ClientIntentionPacket` (real host,
real port, `LOGIN`) and the stored hello frame, then loop on upstream frames:

- `login_compression` — record threshold, forward to both clients
- `login_finished` — forward to both, enter the controller
- `login_disconnect` — forward the reason to both, end
- `hello` (encryption request) — "licensed server is not supported" to both, end
- anything else — end with a diagnostic; the original's `unreachable!()` is a
  panic we will not reproduce

## Controller semantics

One thread, one queue, four event kinds — `ClientData`, `ServerData`,
`ClientDisconnected`, `ServerDisconnected` — handled exactly as `controller.rs`
handles them. Serverbound frames from the inactive client are still parsed (they
feed the shadow state below) but never relayed.

State lives **per client** (`in`/`out` phase per connection) rather than in the
original's `active_*` / `inactive_*` pairs. `controller.rs` never swaps those
pairs when control moves on a disconnect; it survives because both clients are in
`Game` by then, but manual handover would walk straight into it.

## Sync mechanics

**Position.** Every `move_player_{pos,pos_rot,rot}` from the active client
updates a running position and, if the inactive client is in `Game`, is mirrored
to it as a `ClientboundPlayerPositionPacket` carrying a synthetic teleport id.
The id is a constant the server will not mint (server ids count up from 0; the
original's `1000` is reachable on a long session), and the matching
`accept_teleportation` is dropped **unconditionally**, not only while a single
client remains. The original gates it on `!both_active` because control only ever
moves on a disconnect there; with manual handover an in-flight ack from the new
active client would otherwise be relayed upstream.

**Ping and keep-alive.** `PendingReplies` tracks, per outstanding id, which
clients have answered — `PingSync`'s logic, applied to `ClientboundPingPacket`
*and* `ClientboundKeepAlivePacket`. Two rules, both from the original:

- while both clients are live, an answer from either is recorded, and the active
  client's is the one relayed;
- when control moves — on disconnect *or* on manual handover — every outstanding
  id the new active client already answered while inactive is answered upstream
  immediately. Without this the server times out a client that "went quiet"
  across the switch. The original applies it to pings only, which is enough when
  handover only follows a disconnect; keep-alive matters once handover is a
  keypress.

**Containers.** `container_close` from the active client is echoed to the
inactive one, so its screen does not stick. `ClientboundOpenScreenPacket` from
upstream records the open container id for handover.

## Manual handover

Keybind or `.dualclient swap` flips the active client. The proxy holds a shadow
of each client's serverbound state — it sees the inactive client's packets, it
just does not forward them — and on a switch brings the server up to date with
the new active client:

1. outstanding ping/keep-alive answers (above);
2. `ServerboundContainerClosePacket` if a container is open, plus
   `ClientboundContainerClosePacket` to both clients;
3. `ServerboundSetCarriedItemPacket` if the new active client's hotbar slot
   differs from what the server was last told;
4. `ServerboundPlayerInputPacket` when the new active client's `Input` differs from
   the one the server last saw — in 26.2 sneak and sprint are flags on that packet,
   not actions on `ServerboundPlayerCommandPacket`, whose `Action` enum has no shift
   entries at all;
5. one movement packet at the new active client's position.

Without this set the server keeps the old client's slot, stance and open screen
after a handover.

## Teardown

Any of: both clients gone, upstream gone, module disabled, or a protocol error →
close all three sockets, clear `ProxyState`, and return the listener to waiting
for a fresh pair. The module stays enabled; a session ending is not a module
toggle. Client read threads park in `read()`, so teardown closes sockets rather
than relying on queue closure — the same reason `run_proxy_session` aborts its
tasks instead of dropping channel ends.

## Meteor integration

Module `DualClient` in the Smole category:

| Setting | Default | Meaning |
|---|---|---|
| `server-address` | `""` | real server, `host` or `host:port` |
| `bind-address` | `0.0.0.0` | listener interface |
| `bind-port` | `25566` | listener port |
| `handover-key` | unbound | flip the active client |
| `notifications` | on | chat notices on pair, handover, teardown |

HUD element: both clients' online state, which one is active, server address,
nickname, session uptime. Chat and HUD updates hop to the game thread; the HUD
reads an immutable `ProxyState` snapshot.

The listener's life is the module's, not the world's: enable the module, set the
address, leave the current server, and join `127.0.0.1:25566` — this client
becomes primary, the second client joins after it.

## Testing

JUnit 5 is already wired (`src/test/java/ru/smole/addon`). Sockets stay out of
the tests; links are fakes over queues.

- `FrameCodec`: round-trip uncompressed and compressed, threshold `0`, a payload
  exactly at the threshold, a truncated frame, an oversized length.
- `ProtocolIds`: every constant listed above resolves on the running version.
- `SessionController`: only the active client's frames reach the server; server
  frames reach both; a movement packet produces a position mirror; a pong from
  the inactive client is swallowed; the active client disconnecting moves control
  and flushes outstanding answers; a manual swap emits the full resync set; an
  `accept_teleportation` carrying the synthetic id is never relayed.
- `SessionProtocol`: Login → Configuration → Game transitions per client and per
  direction, including a server-initiated `start_configuration` mid-game.

## Risks

- **Anti-cheat.** Two clients answering one server's keep-alives, plus synthetic
  teleports, is exactly the traffic shape a strict anti-cheat looks at. The
  original has the same exposure; nothing in the port reduces it.
- **Shadow state drift.** The handover resync covers slot, stance, container and
  position. Anything else the client tracks silently (open sign editors, riding
  state, item-use in progress) can still be stale after a swap.
- **Server-initiated configuration.** A `start_configuration` while one client is
  mid-swap is the least-exercised path in the original; the per-client state
  machine is what makes it tractable, and it needs a targeted test.
