# DualClient — a proxy that outlives the client hosting it — 2026-08-24

## What we are building

`DualClient` today is a listener inside the Meteor client: enable the module, both
clients join the bind address, and one upstream connection carries the pair. The
listener is an object in that client's JVM, so closing the game closes the socket
and drops the pair out of the server.

This adds a **detached mode**: the same proxy, run in a child JVM the module
launches. Closing the game leaves the child running, the second client stays in
the world, and the account stays online. Reopening the game re-attaches to the
running child rather than starting a second one.

A socket cannot be handed from one process to another, so "keep the connection
when the client closes" means the connection was never in the client to begin
with: in detached mode the child owns the listener and the upstream link from the
first byte, and the module is only its remote control.

## Why a child JVM is enough

- The proxy needs no game client. `ProxyServerTest` already starts `ProxyServer`,
  pairs two sockets and runs a login inside a plain JVM; all it wants is
  `SharedConstants.tryDetectVersion()`, `Bootstrap.bootStrap()` and the
  `net.minecraft.*` classes, which 26.x ships unobfuscated.
- Meteor does not deactivate modules on shutdown: `Modules.disableAll()` is
  called only from `fromTag` (config load), and the shutdown hook in
  `MeteorClient` saves settings and nothing else. So closing the game never runs
  `DualClient.onDeactivate`, and nothing asks the child to stop.
- A `ProcessBuilder` child is reparented when its parent exits; it is not killed.

## Constraints

- One code path for the relay. The child runs the **same** `ProxyServer`; detached
  mode adds a process and a control channel, not a second implementation.
- Detached is opt-in (`detached` setting, default off). With it off, everything
  behaves exactly as it does today, in-process.
- The child answers only on the loopback and only with a token the module wrote.
- The child must never outlive its usefulness silently: it exits by itself after
  an idle stretch with no clients.

## Architecture

```
 Meteor client (parent)                         child JVM
 ┌───────────────────────────┐                 ┌──────────────────────────────┐
 │ DualClient module         │  control TCP    │ DetachedProxyMain            │
 │  ├ DetachedProxy (client) │◄───────────────►│  ├ ControlServer             │
 │  └ ProxyState / HUD / cmd │  127.0.0.1      │  └ ProxyServer ── upstream ──┼──► real server
 └───────────────────────────┘                 └──────────────────────────────┘
        writes ids.properties                          writes session.properties
                    both under <gameDir>/dualclient/
```

| Class | Responsibility |
|---|---|
| `DetachedProxyMain` | child entry point: reads args, boots the game's registries, starts `ProxyServer` and `ControlServer`, writes `session.properties`, exits on idle or `quit` |
| `ControlServer` | the child's line protocol: commands in, events out, token check |
| `ControlClient` | the module's end of the same protocol, feeding `SessionListener` |
| `DetachedProxy` | module-side lifecycle: adopt or launch, then own the `ControlClient` |
| `SessionFile` | `session.properties` — write, read, decide whether it is stale |
| `IdTables` | the id tables the parent resolves and the child reads back |

## The child process

**Launch.** `ProcessBuilder` with:

- binary: `ProcessHandle.current().info().command()`, falling back to
  `java.home/bin/java`;
- classpath: `System.getProperty("java.class.path")` plus the addon's own jar,
  taken from `FabricLoader.getInstance().getModContainer(...)`— the mod is loaded
  by fabric-loader and is not on the system classpath;
- main class `ru.smole.addon.proxy.detached.DetachedProxyMain`;
- arguments: bind address, bind port, server address, idle minutes, the path of
  the directory holding `session.properties` and `ids.properties`;
- output redirected to `<gameDir>/dualclient/proxy.log`; **not** `inheritIO`, so
  the child holds no handle on the parent's console.

**Start-up handshake.** The child binds the game port first and only then writes
`session.properties`. The parent polls for that file for up to 10 seconds; if it never
appears, the parent reports the child's last log lines in chat and gives up. A
child that cannot bind logs the reason and exits non-zero.

**session.properties** holds `pid`, `controlPort`, `token`, `bindAddress`, `bindPort`,
`serverAddress`, `startedAt`, and the child deletes it on a clean exit. Both it
and `ids.properties` are `java.util.Properties`: no JSON dependency, and a test
writes them through the same API it reads them with.

**Idle exit.** With no client connected and no session running for
`detached-idle-minutes` (default 30, `0` disables), the child stops listening and
exits. The countdown restarts whenever a client connects.

## Control channel

Line-based UTF-8 over TCP on 127.0.0.1, ephemeral port. The first line a client
sends must be `hello <token>`; anything else is answered `err unauthorized` and
the connection is closed. Several control clients may be connected at once and
all of them receive events.

Commands (module → child):

| Line | Meaning | Answer |
|---|---|---|
| `status` | snapshot for the HUD and `.dualclient status` | `ok status listening=… primary=… secondary=… active=PRIMARY\|SECONDARY\|NONE nickname=… server=… startedAt=…` |
| `swap` | hand control to the other client | `ok` / `err <reason>` |
| `stop` | end the session, keep listening | `ok` / `err` |
| `quit` | end the session and exit the process | `ok`, then the socket closes |

Events (child → module), pushed as they happen:

```
event joined PRIMARY
event left SECONDARY
event control PRIMARY
event ended <reason with spaces>
```

The module turns them into the same `SessionListener` calls the in-process path
makes, so chat notices, `ProxyState` and the HUD need no change.

## Module side

- New setting `detached` (bool, off) and `detached-idle-minutes` (int, 30).
- `onActivate`, detached: read `session.properties`; if it names a live child (the
  control port answers and takes the token), adopt it — this is what makes the
  proxy survive a restart of the game. Otherwise delete the stale file and launch
  a new child. No in-process `ProxyServer` is started in this mode.
- A child already running against a different server than the setting names is
  adopted anyway, and the module says which address it is really serving: the
  live session is the truth, and pointing it somewhere else means stopping it
  first.
- `swap`, `stopSession`, `state()` route through `ControlClient`.
- `onDeactivate` sends `quit`: turning the module off stops the proxy, as it does
  today. Closing the game does not, which is the point of the mode.
- The setting is read when the module is enabled; toggling it during a session
  takes effect the next time the module is enabled.

## Cross-version ids

The child has no ViaFabricPlus, so it cannot resolve ids for a version this build
was not compiled against. The parent can, and does it once at launch: for every
version `ProtocolManager.getSupportedVersions()` reports, it runs
`ViaProtocolIds` and writes whatever resolved into `ids.properties`, keyed by protocol
version — 28 numbers per version, and versions that do not resolve are simply
absent.

The child picks the table matching the pair's protocol; its own native version it
resolves itself. With no table for that protocol it falls back to the opaque
relay already in `ProxySession`, exactly as an in-process session without
ViaVersion does.

`ids.properties` is rewritten on every launch, so a ViaFabricPlus update is picked up
without any migration.

## Failure modes

| Case | Behaviour |
|---|---|
| Port already held by a stale child | adoption succeeds and the module attaches to it |
| Port held by something else | the child exits non-zero, the parent says so in chat |
| `session.properties` names a dead process | file deleted, a new child launched |
| Child killed while the game runs | the control connection drops; the module reports the session as gone and clears `ProxyState` |
| Game killed with "Kill instance" in Prism | the process group may be killed with it and the child dies — accepted, documented |
| Two games launched with the module on | the second adopts the first's child; the bind port is the shared identity |

## Testing

Automated:

- the control protocol's line codec, both directions, including a reason with
  spaces and an unknown command;
- `ControlServer` over real sockets: `hello` with a wrong token is refused,
  `status` answers a snapshot, `stop` ends a session, `quit` closes the server;
- `SessionFile`: round-trip, a stale file (port refuses) recognised as stale;
- `IdTables`: a written table is read back into a `ProtocolIds` that answers the
  same ids, and an absent protocol yields the opaque fallback.

By hand, because it needs a real JVM spawn and a real game: launch, close the
game, confirm the second client stays in the world, reopen the game and confirm
the module re-attaches and `swap` still works.

## Out of scope

- Keeping a session alive with **no** client connected past the idle timeout (the
  AFK holder). That needs the whole login-to-world sequence cached so a
  reconnecting client can be walked into the world again; the server sends it
  once and never repeats it.
- Running the child on another machine, or as a service that starts without the
  game ever running.
- Windows-specific process detachment beyond what `ProcessBuilder` gives.
