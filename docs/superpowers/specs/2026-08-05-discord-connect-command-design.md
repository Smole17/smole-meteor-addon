# Discord `/connect` — connect to a server by address

Date: 2026-08-05
Status: approved, not yet implemented

## Problem

The bot can leave a server and it can go back to the one it left, but it cannot be pointed at a
new one. `/disconnect` drops the connection; `/reconnect` reads `mc.getCurrentServerEntry()`, or
the `lastServer` the module remembered from a tick before the disconnect, and dials that. Both
targets are whatever the operator last picked **at the keyboard**.

So an operator away from the machine has no way to move the client. The account sits at the title
screen, or on a server it should not be on, until someone walks back to the PC and clicks through
the multiplayer list.

## Goal

One new slash command, `/connect <address>`, that connects the client to an arbitrary server
address, whether the client is currently in a world or sitting at the menu.

## Non-goals

- **Joining by saved-server name.** The multiplayer list is not searched; the command takes an
  address. Adding a name lookup means deciding what happens on ambiguity and on a list that has
  not been loaded yet — a separate feature.
- **Persisting the target.** Nothing is written to `servers.dat`. The `ServerInfo` we build lives
  only for the duration of the connect.
- **Touching SuperMiner.** `/connect` connects. It does not stop, start, or pause the miner, which
  matches what `/disconnect` and `/reconnect` already do.
- **IPv6.** See "Address grammar" — this is an explicit rejection, not an oversight.
- **Reporting whether the connection succeeded.** The reply is sent when the connect is scheduled.
  Discord's 3-second interaction window is far shorter than a login handshake, and the existing
  `/reconnect` sets the same expectation. `/status` answers "did it work".

## Feasibility, verified against the actual jars

`javap` on the named MC jar (`minecraft-merged-1.21.11-…yarn…build.6-v2.jar`):

| Fact | Signature |
|---|---|
| A `ServerInfo` can be built ad hoc | `public ServerInfo(String name, String address, ServerInfo.ServerType type)` |
| The type enum has a plain value | `ServerInfo.ServerType.OTHER` |
| The connect path is reachable | `ConnectScreen.connect(Screen, MinecraftClient, ServerAddress, ServerInfo, boolean, CookieStorage)` — already called by `SmoleBot.HostImpl` |
| MC's own parser exists but is lenient | `ServerAddress.parse(String)` returns a private `INVALID` (host `server.invalid`, port 25565) rather than throwing |

That last row is the design's pivot: MC will happily "parse" garbage and hand back an address that
resolves to nothing, so the failure surfaces to the operator as a connection timeout half a minute
later instead of as "that is not an address". Validation happens before MC sees the string.

## Design

### 1. `ru.smole.addon.bot.ServerTarget` — new, pure

A record `(String host, int port)` with a static factory, and not one Minecraft import. It sits
beside `ChannelId` and `NearestName`, the package's other pure value types, for the same reason
they do: it can be unit-tested without a client.

```java
public record ServerTarget(String host, int port) {
    public static Optional<ServerTarget> parse(String raw);
    public String address();
}
```

**Address grammar.** The input is trimmed, then:

- Empty after trimming → rejected.
- More than one `:` → rejected. This is what excludes IPv6: both `::1` and the bracketed
  `[::1]:25565` fail. Supporting brackets costs a parser branch and a class of edge cases for a
  form that Minecraft hosting effectively never uses; the flat "at most one colon" rule is only
  defensible *because* IPv6 is out of scope, so the two decisions are made together.
- Host: 1–253 characters drawn from letters, digits, `.`, `-`, `_`. No leading or trailing `.` or
  `-`, and no empty label (`a..b` is rejected). This accepts hostnames and IPv4 alike — a
  dotted-quad is a well-formed hostname by these rules, and MC resolves it either way, so no
  separate IPv4 branch is needed.
- Port, when present: digits only, 1–65535. `:0`, `:65536`, `:abc` and a bare trailing `:` are all
  rejected. Absent → 25565.

**`address()`** returns the bare host when the port is 25565 and `host:port` otherwise. So an
explicit `:25565` collapses to the bare host — the two are identical in effect, and collapsing them
keeps one canonical string to show the operator and to hand to `ServerAddress.parse`.

`parse` returns an empty `Optional` for every rejection rather than a reason code. One clear message
covers all of them; per-reason messages would be more code than the distinction is worth.

### 2. `CommandCatalog` — one entry

```java
public static final String CONNECT = "connect";
```

Registered after `reconnect`, described as "Connect to a server by address", with a single required
string option `address`, described as "Server IP or hostname, e.g. play.example.com:25565".

### 3. `CommandExecutor.connect(String)`

Dispatched from the `switch` on `CommandCatalog.CONNECT`, `cmd.option("address", "")`.

1. Blank → `"Which server?"` — the phrasing `toggle()` already uses for a missing required argument.
2. `ServerTarget.parse` empty → `"\"<raw>\" is not a server address."`
3. Otherwise take `String addr = target.address()` from the parsed `ServerTarget` and build
   `ServerInfo server = new ServerInfo(addr, addr, ServerInfo.ServerType.OTHER)`. The name field is
   the address because nothing displays it but the connect screen, and the address is the most
   useful thing to show there.
4. If `mc.getNetworkHandler() != null`, disconnect with the reason `"Switching servers"`.
5. `host.scheduleConnect(server)`.
6. Reply `"Connecting to <addr>…"`.

Step 4 and step 5 are deliberately not in the same tick. `HostImpl` already delays the connect and
hops back to the client thread, because connecting during the client's own teardown races it — the
comment on `reconnect()` says as much, and `/connect` inherits the behaviour rather than
re-discovering it.

### 4. `Host.scheduleReconnect` → `Host.scheduleConnect`

A rename, no behaviour change: interface declaration, the `HostImpl` override, and the two callers
(`reconnect()` and the new `connect()`). The method never did anything re-connection-specific — it
takes a `ServerInfo` and dials it — and with a second caller that is joining somewhere new, the old
name states something false.

### 5. `lastServer` is deliberately left alone

`SmoleBot` refreshes `lastServer` from `mc.getCurrentServerEntry()` on tick, so it only ever holds a
server the client actually reached. `/connect` does not write to it.

The consequence is worth stating: type an address wrong, watch the connect fail, and `/reconnect`
returns you to the **previous** server rather than retrying the typo. That is the intended
behaviour. `/reconnect` is the way back to somewhere known-good; making it inherit an unproven
target would take away the only reliable escape an operator has when a `/connect` goes wrong.

## Testing

`ServerTargetTest` (new):

- accepts `play.example.com`, port defaults to 25565
- accepts `play.example.com:25566`
- accepts `192.168.1.10` and `192.168.1.10:25566`
- accepts a leading/trailing-whitespace variant of the above
- an explicit `:25565` round-trips through `address()` as the bare host
- rejects: empty, blank, `::1`, `[::1]:25565`, `host:12:34`, `host:`, `host:0`, `host:65536`,
  `host:abc`, `a..b`, `-host`, `host-`, `.host`, `host.`, a 254-character host, and a host with a
  space or a `/` in it

`CommandCatalogTest` (existing, needs both edits or it fails):

- `every_command_we_promised_is_registered` asserts an exact ordered list — `"connect"` goes in
  after `"reconnect"`
- the constants test gains `assertEquals("connect", CommandCatalog.CONNECT)`

The catalogue's shape rules (name pattern, lowercase, description length, required-options-first)
are already asserted generically across every command, so `/connect` is covered by them for free.

`CommandExecutor` stays untested, as it is today: it is the one class in the package that touches
Minecraft, which is exactly why the parsing lives outside it.

## Rollout

`SmoleBot.registerCommands` PUTs the whole catalogue on activation, so `/connect` appears with no
extra step — instantly for guild registration, within the hour for global. No settings change, no
migration.
