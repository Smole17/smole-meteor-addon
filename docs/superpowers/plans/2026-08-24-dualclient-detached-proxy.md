# DualClient Detached Proxy Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Run the DualClient proxy in a child JVM the module launches, so closing the Meteor client leaves the pair connected to the server, and reopening it re-attaches to the running proxy.

**Architecture:** The child runs the same `ProxyServer` the in-process mode runs; detached mode adds a process boundary, a line-based control channel on the loopback, a `session.properties` handshake file for adoption, and an `ids.properties` file carrying the ViaVersion id tables the child cannot resolve on its own. The module becomes a remote control: `swap`, `stop` and `state()` go over the channel, and the child's events feed the same `SessionListener` the in-process path uses.

**Tech Stack:** Java 25, Gradle (`./gradlew test --offline`), JUnit 5, Fabric Loader API for the mod jar path, `java.util.Properties` for both files. No new dependencies.

**Spec:** `docs/superpowers/specs/2026-08-24-dualclient-detached-proxy-design.md`

## Global Constraints

- Package for everything new: `ru.smole.addon.proxy.detached`. Tests mirror it under `src/test/java/ru/smole/addon/proxy/detached`.
- The child must run the existing `ProxyServer` unchanged. No second relay implementation.
- Detached is opt-in: setting `detached` (bool, default `false`), setting `detached-idle-minutes` (int, default `30`, `0` disables the idle exit). With `detached` off, behaviour is byte-for-byte what it is today.
- The control server binds `InetAddress.getLoopbackAddress()` and port `0` (ephemeral). Every connection's first line must be `hello <token>`; anything else gets `err unauthorized` and the socket is closed.
- Both files live in `<gameDir>/dualclient/`: `session.properties`, `ids.properties`, plus the child's `proxy.log`.
- Line protocol is UTF-8, `\n`-terminated, exactly the vocabulary in the spec: commands `status`, `swap`, `stop`, `quit`; answers `ok …` / `err …`; events `event joined|left|control|ended …`.
- Style: this codebase writes javadoc that says *why*, not *what*; tests are named as sentences (`a_stale_file_is_recognised`). Match it.
- Run the whole suite with `./gradlew test --offline` before declaring a task done. Committing is the repo owner's call — ask before running `git commit`.

---

### Task 1: The control line protocol

**Files:**
- Create: `src/main/java/ru/smole/addon/proxy/detached/ControlProtocol.java`
- Test: `src/test/java/ru/smole/addon/proxy/detached/ControlProtocolTest.java`

**Interfaces:**
- Consumes: `ru.smole.addon.proxy.ProxyState`, `ru.smole.addon.proxy.ClientId` (both public).
- Produces:
  - `enum ControlProtocol.Command { STATUS, SWAP, STOP, QUIT }`
  - `static Optional<Command> parseCommand(String line)`
  - `static String formatStatus(ProxyState state)` / `static Optional<ProxyState> parseStatus(String line)`
  - `record Event(Kind kind, ClientId client, String reason)` with `enum Kind { JOINED, LEFT, CONTROL, ENDED }`
  - `static String formatEvent(Event event)` / `static Optional<Event> parseEvent(String line)`

- [ ] **Step 1: Write the failing test**

```java
package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;

class ControlProtocolTest {

    @Test
    void commands_are_read_back_and_anything_else_is_refused() {
        assertEquals(Optional.of(ControlProtocol.Command.STATUS), ControlProtocol.parseCommand("status"));
        assertEquals(Optional.of(ControlProtocol.Command.QUIT), ControlProtocol.parseCommand(" QUIT "));
        assertTrue(ControlProtocol.parseCommand("rm -rf").isEmpty());
        assertTrue(ControlProtocol.parseCommand("").isEmpty());
    }

    @Test
    void a_snapshot_survives_the_round_trip() {
        ProxyState state = ProxyState.listening("hothawk.net")
            .withClient(ClientId.PRIMARY, true)
            .withActive(ClientId.SECONDARY)
            .withSession("L1st1k_Chaya", 1724457600000L);

        ProxyState back = ControlProtocol.parseStatus(ControlProtocol.formatStatus(state)).orElseThrow();

        assertEquals(state, back);
    }

    /** A session with no client yet has an empty nickname, which is the value most likely to be dropped. */
    @Test
    void an_empty_nickname_survives_the_round_trip() {
        ProxyState state = ProxyState.listening("hothawk.net");

        assertEquals(state, ControlProtocol.parseStatus(ControlProtocol.formatStatus(state)).orElseThrow());
    }

    @Test
    void events_survive_the_round_trip_including_a_reason_with_spaces() {
        ControlProtocol.Event joined =
            new ControlProtocol.Event(ControlProtocol.Event.Kind.JOINED, ClientId.PRIMARY, "");
        ControlProtocol.Event ended = new ControlProtocol.Event(
            ControlProtocol.Event.Kind.ENDED, ClientId.PRIMARY, "the server closed the connection");

        assertEquals(joined, ControlProtocol.parseEvent(ControlProtocol.formatEvent(joined)).orElseThrow());
        assertEquals(ended, ControlProtocol.parseEvent(ControlProtocol.formatEvent(ended)).orElseThrow());
        assertTrue(ControlProtocol.parseEvent("event nonsense").isEmpty());
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.ControlProtocolTest'`
Expected: compile error, `ControlProtocol` does not exist.

- [ ] **Step 3: Write the codec**

```java
package ru.smole.addon.proxy.detached;

import java.util.Locale;
import java.util.Optional;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;

/**
 * The whole vocabulary the module and its detached proxy share. Kept as plain lines rather
 * than a serialisation library because both ends ship in the same jar and the alphabet is
 * four commands and four events — a format a person can read out of a log is worth more here
 * than one a framework can extend.
 */
final class ControlProtocol {

    enum Command {
        STATUS, SWAP, STOP, QUIT;
    }

    record Event(Kind kind, ClientId client, String reason) {
        enum Kind {
            JOINED, LEFT, CONTROL, ENDED;
        }
    }

    static final String OK = "ok";
    static final String ERR = "err";

    private ControlProtocol() {
    }

    static Optional<Command> parseCommand(String line) {
        String trimmed = line == null ? "" : line.trim().toUpperCase(Locale.ROOT);
        for (Command command : Command.values()) {
            if (command.name().equals(trimmed)) return Optional.of(command);
        }
        return Optional.empty();
    }

    static String formatStatus(ProxyState state) {
        return "ok status listening=" + state.listening()
            + " primary=" + state.primaryOnline()
            + " secondary=" + state.secondaryOnline()
            + " active=" + state.active().name()
            + " nickname=" + state.nickname()
            + " server=" + state.serverAddress()
            + " startedAt=" + state.startedAtMillis();
    }

    /** @return empty when the line is not a status answer this build understands */
    static Optional<ProxyState> parseStatus(String line) {
        if (line == null || !line.startsWith("ok status ")) return Optional.empty();

        try {
            String[] fields = line.substring("ok status ".length()).split(" ", 7);
            if (fields.length != 7) return Optional.empty();

            boolean listening = Boolean.parseBoolean(value(fields[0]));
            ProxyState state = listening ? ProxyState.listening(value(fields[5])) : ProxyState.OFF;
            return Optional.of(state
                .withClient(ClientId.PRIMARY, Boolean.parseBoolean(value(fields[1])))
                .withClient(ClientId.SECONDARY, Boolean.parseBoolean(value(fields[2])))
                .withActive(ClientId.valueOf(value(fields[3])))
                .withSession(value(fields[4]), Long.parseLong(value(fields[6]))));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    static String formatEvent(Event event) {
        return "event " + event.kind().name().toLowerCase(Locale.ROOT) + " "
            + (event.kind() == Event.Kind.ENDED ? event.reason() : event.client().name());
    }

    static Optional<Event> parseEvent(String line) {
        if (line == null || !line.startsWith("event ")) return Optional.empty();

        String[] parts = line.substring("event ".length()).split(" ", 2);
        if (parts.length != 2) return Optional.empty();

        try {
            Event.Kind kind = Event.Kind.valueOf(parts[0].toUpperCase(Locale.ROOT));
            return Optional.of(kind == Event.Kind.ENDED
                ? new Event(kind, ClientId.PRIMARY, parts[1])
                : new Event(kind, ClientId.valueOf(parts[1]), ""));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** {@code key=value} with an empty value allowed, which is what an unnamed session looks like. */
    private static String value(String field) {
        int equals = field.indexOf('=');
        if (equals < 0) throw new IllegalArgumentException("not a field: " + field);
        return field.substring(equals + 1);
    }
}
```

- [ ] **Step 4: Run the test and watch it pass**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.ControlProtocolTest'`
Expected: PASS. If `an_empty_nickname_survives_the_round_trip` fails, the `split(" ", 7)` limit is wrong — the nickname field must keep its empty value, and `server=` must not swallow it.

- [ ] **Step 5: Run the whole suite**

Run: `./gradlew test --offline`
Expected: no failures.

---

### Task 2: The session file

**Files:**
- Create: `src/main/java/ru/smole/addon/proxy/detached/SessionFile.java`
- Test: `src/test/java/ru/smole/addon/proxy/detached/SessionFileTest.java`

**Interfaces:**
- Produces:
  - `record SessionFile.Handle(long pid, int controlPort, String token, String bindAddress, int bindPort, String serverAddress, long startedAt)`
  - `static void write(Path directory, Handle handle) throws IOException`
  - `static Optional<Handle> read(Path directory)`
  - `static void delete(Path directory)`
  - `static boolean alive(Handle handle)` — true when something accepts a TCP connection on `controlPort` of the loopback
  - `static Path file(Path directory)`

- [ ] **Step 1: Write the failing test**

```java
package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionFileTest {

    private static SessionFile.Handle handle(int controlPort) {
        return new SessionFile.Handle(4242L, controlPort, "cafebabe", "0.0.0.0", 25566, "hothawk.net", 1724457600000L);
    }

    @Test
    void a_handle_survives_the_round_trip(@TempDir Path dir) throws Exception {
        SessionFile.write(dir, handle(50000));

        assertEquals(handle(50000), SessionFile.read(dir).orElseThrow());
    }

    @Test
    void an_absent_or_damaged_file_reads_as_nothing(@TempDir Path dir) throws Exception {
        assertTrue(SessionFile.read(dir).isEmpty());

        Files.createDirectories(dir);
        Files.writeString(SessionFile.file(dir), "controlPort=not-a-number\n");
        assertTrue(SessionFile.read(dir).isEmpty());
    }

    /** The only honest liveness test is whether the control port still answers. */
    @Test
    void a_port_that_answers_is_alive_and_one_that_does_not_is_stale() throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            assertTrue(SessionFile.alive(handle(listener.getLocalPort())));
        }

        int closedPort;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = probe.getLocalPort();
        }
        assertFalse(SessionFile.alive(handle(closedPort)));
    }

    @Test
    void deleting_leaves_no_file_behind(@TempDir Path dir) throws Exception {
        SessionFile.write(dir, handle(50000));
        SessionFile.delete(dir);

        assertTrue(SessionFile.read(dir).isEmpty());
        assertFalse(Files.exists(SessionFile.file(dir)));
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.SessionFileTest'`
Expected: compile error, `SessionFile` does not exist.

- [ ] **Step 3: Write it**

```java
package ru.smole.addon.proxy.detached;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

/**
 * How a module finds the proxy it left running. Written by the child once its listener is up
 * and deleted on the way out, so a file that is still there and whose control port still
 * answers is the one thing that says "adopt me instead of starting another one".
 */
final class SessionFile {

    private static final String NAME = "session.properties";
    /** Long enough for a loopback connect to be conclusive, short enough not to stall a toggle. */
    private static final int PROBE_TIMEOUT_MS = 500;

    record Handle(long pid, int controlPort, String token, String bindAddress, int bindPort,
        String serverAddress, long startedAt) {
    }

    private SessionFile() {
    }

    static Path file(Path directory) {
        return directory.resolve(NAME);
    }

    static void write(Path directory, Handle handle) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("pid", Long.toString(handle.pid()));
        properties.setProperty("controlPort", Integer.toString(handle.controlPort()));
        properties.setProperty("token", handle.token());
        properties.setProperty("bindAddress", handle.bindAddress());
        properties.setProperty("bindPort", Integer.toString(handle.bindPort()));
        properties.setProperty("serverAddress", handle.serverAddress());
        properties.setProperty("startedAt", Long.toString(handle.startedAt()));

        Files.createDirectories(directory);
        try (OutputStream out = Files.newOutputStream(file(directory))) {
            properties.store(out, "DualClient detached proxy");
        }
    }

    static Optional<Handle> read(Path directory) {
        Path path = file(directory);
        if (!Files.isRegularFile(path)) return Optional.empty();

        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            properties.load(in);
            return Optional.of(new Handle(
                Long.parseLong(properties.getProperty("pid")),
                Integer.parseInt(properties.getProperty("controlPort")),
                properties.getProperty("token"),
                properties.getProperty("bindAddress"),
                Integer.parseInt(properties.getProperty("bindPort")),
                properties.getProperty("serverAddress"),
                Long.parseLong(properties.getProperty("startedAt"))));
        } catch (IOException | RuntimeException e) {
            // a half-written or hand-edited file is the same as no file: start fresh
            return Optional.empty();
        }
    }

    static void delete(Path directory) {
        try {
            Files.deleteIfExists(file(directory));
        } catch (IOException ignored) {
            // a file that cannot be deleted is caught on the next read, which probes the port
        }
    }

    /**
     * A pid can be reused and a process can be alive without its listener, so liveness is
     * asked of the control port itself.
     */
    static boolean alive(Handle handle) {
        try (Socket probe = new Socket()) {
            probe.connect(new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(),
                handle.controlPort()), PROBE_TIMEOUT_MS);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
```

- [ ] **Step 4: Run the test and watch it pass**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.SessionFileTest'`
Expected: PASS.

- [ ] **Step 5: Run the whole suite**

Run: `./gradlew test --offline`
Expected: no failures.

---

### Task 3: The id tables the child cannot resolve

**Files:**
- Create: `src/main/java/ru/smole/addon/proxy/detached/IdTables.java`
- Create: `src/main/java/ru/smole/addon/proxy/ProtocolIdsCodec.java`
- Create: `src/main/java/ru/smole/addon/proxy/ViaProtocolIdsBridge.java`
- Test: `src/test/java/ru/smole/addon/proxy/detached/IdTablesTest.java`
- Read first: `src/main/java/ru/smole/addon/proxy/ProtocolIds.java` (`REQUIRED`, the package-private constructor, `Required`), `src/main/java/ru/smole/addon/proxy/ViaProtocolIds.java`

**Interfaces:**
- Consumes: `ProtocolIds.REQUIRED`, `new ProtocolIds(Map<ConnectionProtocol, Map<PacketType<?>, Integer>>)`, `ViaProtocolIds.resolve(int)`.
- Produces:
  - `static void write(Path directory, Map<Integer, ProtocolIds> tables) throws IOException`
  - `static Optional<ProtocolIds> read(Path directory, int protocolVersion)`
  - `static Map<Integer, ProtocolIds> resolveEverythingVia()` — every protocol version ViaVersion can answer for, empty map when ViaVersion is absent
  - `static Path file(Path directory)`

`IdTables` lives in `…proxy.detached` but needs package-private members of `…proxy`. Add one bridge in `ru.smole.addon.proxy`: `public final class ProtocolIdsCodec` with `public static Map<String, Integer> flatten(ProtocolIds ids)` and `public static Optional<ProtocolIds> rebuild(Map<String, Integer> flat)`, keys being `<protocol id>/<packet id>` (e.g. `play/minecraft:player_position`). Keeping the reflection-free knowledge of `REQUIRED` on that side avoids widening `ProtocolIds` itself.

- [ ] **Step 1: Write the failing test**

```java
package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.smole.addon.proxy.ProtocolIds;

class IdTablesTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void a_table_is_read_back_as_the_ids_the_session_asks_for(@TempDir Path dir) throws Exception {
        ProtocolIds ids = ProtocolIds.ofRunningVersion();
        IdTables.write(dir, Map.of(774, ids));

        ProtocolIds back = IdTables.read(dir, 774).orElseThrow();

        assertEquals(ids.id(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_PLAYER_POSITION),
            back.id(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_PLAYER_POSITION));
        assertEquals(ids.id(ConnectionProtocol.LOGIN,
                net.minecraft.network.protocol.login.LoginPacketTypes.CLIENTBOUND_LOGIN_FINISHED),
            back.id(ConnectionProtocol.LOGIN,
                net.minecraft.network.protocol.login.LoginPacketTypes.CLIENTBOUND_LOGIN_FINISHED));
    }

    @Test
    void a_protocol_with_no_table_reads_as_nothing(@TempDir Path dir) throws Exception {
        IdTables.write(dir, Map.of(774, ProtocolIds.ofRunningVersion()));

        assertTrue(IdTables.read(dir, 999).isEmpty());
        assertTrue(IdTables.read(dir.resolve("empty"), 774).isEmpty());
    }

    /** A table missing one packet is not half-usable: the session would misread that packet. */
    @Test
    void an_incomplete_table_reads_as_nothing(@TempDir Path dir) throws Exception {
        IdTables.write(dir, Map.of(774, ProtocolIds.ofRunningVersion()));
        java.util.Properties properties = new java.util.Properties();
        try (var in = java.nio.file.Files.newInputStream(IdTables.file(dir))) {
            properties.load(in);
        }
        properties.remove("774.play/minecraft:player_position");
        try (var out = java.nio.file.Files.newOutputStream(IdTables.file(dir))) {
            properties.store(out, null);
        }

        assertEquals(Optional.empty(), IdTables.read(dir, 774));
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.IdTablesTest'`
Expected: compile error, `IdTables` does not exist.

- [ ] **Step 3: Write the bridge in the proxy package**

```java
package ru.smole.addon.proxy;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketType;

/**
 * A {@link ProtocolIds} as flat text and back, so the detached proxy can be handed the tables
 * its own client resolved through ViaVersion. Keys are {@code <protocol>/<packet>}, both of
 * them the game's own names, so a table can be read by eye next to a packet dump.
 */
public final class ProtocolIdsCodec {

    private ProtocolIdsCodec() {
    }

    public static Map<String, Integer> flatten(ProtocolIds ids) {
        Map<String, Integer> flat = new LinkedHashMap<>();
        for (ProtocolIds.Required required : ProtocolIds.REQUIRED) {
            flat.put(key(required), ids.id(required.protocol(), required.type()));
        }
        return flat;
    }

    /** @return empty when any packet the proxy needs is missing — a partial table is a wrong one */
    public static Optional<ProtocolIds> rebuild(Map<String, Integer> flat) {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> table = new EnumMap<>(ConnectionProtocol.class);
        for (ProtocolIds.Required required : ProtocolIds.REQUIRED) {
            Integer id = flat.get(key(required));
            if (id == null) return Optional.empty();
            table.computeIfAbsent(required.protocol(), key -> new HashMap<>()).put(required.type(), id);
        }
        return Optional.of(new ProtocolIds(table));
    }

    public static String key(ProtocolIds.Required required) {
        return required.protocol().id() + "/" + required.type().id();
    }
}
```

- [ ] **Step 4: Write `IdTables`**

```java
package ru.smole.addon.proxy.detached;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ProtocolIds;
import ru.smole.addon.proxy.ProtocolIdsCodec;
import ru.smole.addon.proxy.ViaProtocolIdsBridge;

/**
 * Packet ids for versions the child could never work out on its own: it has no
 * ViaFabricPlus, and the pair it relays may well be translated. The parent resolves whatever
 * ViaVersion will answer for and leaves it here, keyed by protocol version.
 */
final class IdTables {

    private static final String NAME = "ids.properties";

    private IdTables() {
    }

    static Path file(Path directory) {
        return directory.resolve(NAME);
    }

    static void write(Path directory, Map<Integer, ProtocolIds> tables) throws IOException {
        Properties properties = new Properties();
        tables.forEach((version, ids) ->
            ProtocolIdsCodec.flatten(ids).forEach((key, id) ->
                properties.setProperty(version + "." + key, Integer.toString(id))));

        Files.createDirectories(directory);
        try (OutputStream out = Files.newOutputStream(file(directory))) {
            properties.store(out, "DualClient packet ids by protocol version");
        }
    }

    static Optional<ProtocolIds> read(Path directory, int protocolVersion) {
        Path path = file(directory);
        if (!Files.isRegularFile(path)) return Optional.empty();

        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            properties.load(in);
        } catch (IOException e) {
            return Optional.empty();
        }

        String prefix = protocolVersion + ".";
        Map<String, Integer> flat = new LinkedHashMap<>();
        for (String name : properties.stringPropertyNames()) {
            if (!name.startsWith(prefix)) continue;
            try {
                flat.put(name.substring(prefix.length()), Integer.parseInt(properties.getProperty(name)));
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        }
        return flat.isEmpty() ? Optional.empty() : ProtocolIdsCodec.rebuild(flat);
    }

    /** Every version ViaVersion will answer for; empty when this client has no ViaVersion. */
    static Map<Integer, ProtocolIds> resolveEverythingVia() {
        Map<Integer, ProtocolIds> tables = new HashMap<>();
        for (int version : ViaProtocolIdsBridge.supportedVersions()) {
            ViaProtocolIdsBridge.resolve(version).ifPresent(ids -> tables.put(version, ids));
        }
        SmoleAddon.LOG.info("DualClient: {} id tables handed to the detached proxy", tables.size());
        return tables;
    }
}
```

- [ ] **Step 5: Add the two bridge methods `IdTables` leans on**

In `ru.smole.addon.proxy`, create `ViaProtocolIdsBridge` exposing the package-private resolver plus the version list:

```java
package ru.smole.addon.proxy;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SortedSet;
import ru.smole.addon.SmoleAddon;

/** {@link ViaProtocolIds} for callers outside this package, plus the versions it can be asked about. */
public final class ViaProtocolIdsBridge {

    private ViaProtocolIdsBridge() {
    }

    public static Optional<ProtocolIds> resolve(int protocolVersion) {
        return ViaProtocolIds.resolve(protocolVersion);
    }

    /** Every protocol version ViaVersion claims to support, newest first; empty without ViaVersion. */
    public static List<Integer> supportedVersions() {
        try {
            Class<?> via = Class.forName("com.viaversion.viaversion.api.Via");
            Class<?> managerClass = Class.forName("com.viaversion.viaversion.api.ViaManager");
            Class<?> protocolManagerClass = Class.forName("com.viaversion.viaversion.api.protocol.ProtocolManager");
            Class<?> versionClass = Class.forName("com.viaversion.viaversion.api.protocol.version.ProtocolVersion");

            Object manager = via.getMethod("getManager").invoke(null);
            Object protocols = managerClass.getMethod("getProtocolManager").invoke(manager);
            SortedSet<?> supported =
                (SortedSet<?>) protocolManagerClass.getMethod("getSupportedVersions").invoke(protocols);

            List<Integer> versions = new ArrayList<>();
            for (Object version : supported) {
                versions.add((Integer) versionClass.getMethod("getVersion").invoke(version));
            }
            return versions;
        } catch (ClassNotFoundException e) {
            return List.of();
        } catch (Exception | LinkageError e) {
            SmoleAddon.LOG.warn("DualClient: ViaVersion would not list its versions", e);
            return List.of();
        }
    }
}
```

If `getVersion()` is not the accessor on `ProtocolVersion` in the bundled ViaVersion, check with
`javap -classpath <ViaFabricPlus jar>/META-INF/jars/viaversion-common-*.jar com.viaversion.viaversion.api.protocol.version.ProtocolVersion | grep -i version`
and use the one that returns `int`.

- [ ] **Step 6: Run the test and watch it pass**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.IdTablesTest'`
Expected: PASS. `resolveEverythingVia` is not covered — it needs ViaVersion on the classpath, which the test JVM does not have; it returns an empty map there.

- [ ] **Step 7: Run the whole suite**

Run: `./gradlew test --offline`
Expected: no failures.

---

### Task 4: The control server

**Files:**
- Create: `src/main/java/ru/smole/addon/proxy/detached/ControlServer.java`
- Test: `src/test/java/ru/smole/addon/proxy/detached/ControlServerTest.java`

**Interfaces:**
- Consumes: `ControlProtocol` from Task 1.
- Produces:
  - `interface ControlServer.Target { ProxyState state(); void swap(); boolean stop(); void quit(); }`
  - `static ControlServer start(String token, Target target) throws IOException`
  - `int port()`
  - `void broadcast(ControlProtocol.Event event)`
  - `void close()`

- [ ] **Step 1: Write the failing test**

```java
package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;

class ControlServerTest {

    private static final class Fake implements ControlServer.Target {
        final AtomicBoolean swapped = new AtomicBoolean();
        final AtomicBoolean quit = new AtomicBoolean();

        @Override
        public ProxyState state() {
            return ProxyState.listening("hothawk.net").withClient(ClientId.PRIMARY, true);
        }

        @Override
        public void swap() {
            swapped.set(true);
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public void quit() {
            quit.set(true);
        }
    }

    private record Wire(Socket socket, BufferedReader in, PrintWriter out) implements AutoCloseable {
        @Override
        public void close() throws Exception {
            socket.close();
        }
    }

    private static Wire dial(int port, String token) throws Exception {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
        socket.setSoTimeout(5_000);
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
        out.println("hello " + token);
        return new Wire(socket, in, out);
    }

    @Test
    void the_wrong_token_gets_nothing() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("right", target);
             Wire wire = dial(server.port(), "wrong")) {

            assertEquals("err unauthorized", wire.in().readLine());
            assertNull(wire.in().readLine(), "the socket was left open to an unauthorised caller");
        }
    }

    @Test
    void status_answers_the_targets_snapshot_and_commands_reach_it() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target);
             Wire wire = dial(server.port(), "t0ken")) {

            assertEquals("ok", wire.in().readLine());

            wire.out().println("status");
            assertEquals(target.state(), ControlProtocol.parseStatus(wire.in().readLine()).orElseThrow());

            wire.out().println("swap");
            assertEquals("ok", wire.in().readLine());
            assertTrue(target.swapped.get());

            wire.out().println("nonsense");
            assertEquals("err unknown command", wire.in().readLine());
        }
    }

    @Test
    void events_reach_every_connected_control_client() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target);
             Wire first = dial(server.port(), "t0ken");
             Wire second = dial(server.port(), "t0ken")) {

            assertEquals("ok", first.in().readLine());
            assertEquals("ok", second.in().readLine());

            server.broadcast(new ControlProtocol.Event(
                ControlProtocol.Event.Kind.ENDED, ClientId.PRIMARY, "both clients disconnected"));

            assertEquals("event ended both clients disconnected", first.in().readLine());
            assertEquals("event ended both clients disconnected", second.in().readLine());
        }
    }

    @Test
    void quit_answers_before_it_takes_the_server_down() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target);
             Wire wire = dial(server.port(), "t0ken")) {

            assertEquals("ok", wire.in().readLine());
            wire.out().println("quit");

            assertEquals("ok", wire.in().readLine());
            assertTrue(target.quit.get());
        }
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.ControlServerTest'`
Expected: compile error, `ControlServer` does not exist.

- [ ] **Step 3: Write it**

```java
package ru.smole.addon.proxy.detached;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ProxyState;

/**
 * The detached proxy's remote control. It binds the loopback on an ephemeral port and answers
 * only to callers that open with the token from {@code session.properties} — the proxy relays
 * somebody's account, and "anyone on this machine may take control of it" is not a default
 * worth having.
 */
final class ControlServer implements Closeable {

    /** What the channel is allowed to do to the running proxy. */
    interface Target {
        ProxyState state();

        void swap();

        boolean stop();

        void quit();
    }

    private final ServerSocket socket;
    private final String token;
    private final Target target;
    private final List<PrintWriter> subscribers = new CopyOnWriteArrayList<>();
    private volatile boolean closed;

    private ControlServer(ServerSocket socket, String token, Target target) {
        this.socket = socket;
        this.token = token;
        this.target = target;
    }

    static ControlServer start(String token, Target target) throws IOException {
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));

        ControlServer server = new ControlServer(socket, token, target);
        Thread.ofVirtual().name("dualclient-control-accept").start(server::acceptLoop);
        return server;
    }

    int port() {
        return socket.getLocalPort();
    }

    void broadcast(ControlProtocol.Event event) {
        String line = ControlProtocol.formatEvent(event);
        for (PrintWriter subscriber : subscribers) subscriber.println(line);
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket client = socket.accept();
                Thread.ofVirtual().name("dualclient-control").start(() -> serve(client));
            } catch (IOException e) {
                if (!closed) SmoleAddon.LOG.warn("DualClient: the control channel stopped accepting", e);
                return;
            }
        }
    }

    private void serve(Socket client) {
        PrintWriter out = null;
        try (client;
             BufferedReader in = new BufferedReader(
                 new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))) {

            out = new PrintWriter(client.getOutputStream(), true, StandardCharsets.UTF_8);
            String hello = in.readLine();
            if (hello == null || !hello.equals("hello " + token)) {
                out.println(ControlProtocol.ERR + " unauthorized");
                return;
            }
            out.println(ControlProtocol.OK);
            subscribers.add(out);

            String line;
            while ((line = in.readLine()) != null) {
                Optional<ControlProtocol.Command> command = ControlProtocol.parseCommand(line);
                if (command.isEmpty()) {
                    out.println(ControlProtocol.ERR + " unknown command");
                    continue;
                }
                if (!run(command.get(), out)) return;
            }
        } catch (IOException e) {
            // a control client hanging up is ordinary; the proxy keeps relaying either way
        } finally {
            if (out != null) subscribers.remove(out);
        }
    }

    /** @return false when this connection is done, which only {@code quit} decides */
    private boolean run(ControlProtocol.Command command, PrintWriter out) {
        switch (command) {
            case STATUS -> out.println(ControlProtocol.formatStatus(target.state()));
            case SWAP -> {
                target.swap();
                out.println(ControlProtocol.OK);
            }
            case STOP -> out.println(target.stop() ? ControlProtocol.OK : ControlProtocol.ERR + " no session");
            case QUIT -> {
                out.println(ControlProtocol.OK);
                out.flush();
                target.quit();
                return false;
            }
        }
        return true;
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing a socket that is already gone is not news
        }
    }
}
```

- [ ] **Step 4: Run the test and watch it pass**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.ControlServerTest'`
Expected: PASS.

- [ ] **Step 5: Run the whole suite**

Run: `./gradlew test --offline`
Expected: no failures.

---

### Task 5: The control client

**Files:**
- Create: `src/main/java/ru/smole/addon/proxy/detached/ControlClient.java`
- Test: `src/test/java/ru/smole/addon/proxy/detached/ControlClientTest.java`

**Interfaces:**
- Consumes: `ControlProtocol`, `ControlServer` (the test drives a real one).
- Produces:
  - `static ControlClient connect(int port, String token, SessionListener listener, Runnable onLost) throws IOException`
  - `ProxyState status() throws IOException`
  - `void swap() throws IOException`
  - `boolean stop() throws IOException`
  - `void quit()`
  - `void close()`

The reader thread owns the socket's input: `status()` must not race it. Keep one lock around "send a command, take the next answer line", and let the reader hand answers over through a `SynchronousQueue<String>` while it dispatches `event …` lines to the listener itself.

- [ ] **Step 1: Write the failing test**

```java
package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

class ControlClientTest {

    private static final class Fake implements ControlServer.Target {
        volatile boolean swapped;

        @Override
        public ProxyState state() {
            return ProxyState.listening("hothawk.net").withClient(ClientId.SECONDARY, true);
        }

        @Override
        public void swap() {
            swapped = true;
        }

        @Override
        public boolean stop() {
            return false;
        }

        @Override
        public void quit() {
        }
    }

    @Test
    void status_and_commands_travel_over_the_channel() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target);
             ControlClient client = ControlClient.connect(
                 server.port(), "t0ken", SessionListener.NONE, () -> { })) {

            assertEquals(target.state(), client.status());
            client.swap();
            assertTrue(target.swapped);
            assertEquals(false, client.stop(), "a target with no session answered otherwise");
        }
    }

    @Test
    void events_are_handed_to_the_listener() throws Exception {
        CountDownLatch control = new CountDownLatch(1);
        AtomicReference<String> ended = new AtomicReference<>();
        SessionListener listener = new SessionListener() {
            @Override
            public void onControlChanged(ClientId active) {
                if (active == ClientId.SECONDARY) control.countDown();
            }

            @Override
            public void onSessionEnded(String reason) {
                ended.set(reason);
            }
        };

        try (ControlServer server = ControlServer.start("t0ken", new Fake());
             ControlClient client = ControlClient.connect(server.port(), "t0ken", listener, () -> { })) {

            server.broadcast(new ControlProtocol.Event(
                ControlProtocol.Event.Kind.CONTROL, ClientId.SECONDARY, ""));
            server.broadcast(new ControlProtocol.Event(
                ControlProtocol.Event.Kind.ENDED, ClientId.PRIMARY, "stopped"));

            assertTrue(control.await(5, TimeUnit.SECONDS), "the control event never arrived");
            for (int i = 0; i < 50 && ended.get() == null; i++) Thread.sleep(20);
            assertEquals("stopped", ended.get());
        }
    }

    @Test
    void losing_the_channel_is_reported_once() throws Exception {
        CountDownLatch lost = new CountDownLatch(1);
        ControlServer server = ControlServer.start("t0ken", new Fake());
        ControlClient client = ControlClient.connect(server.port(), "t0ken", SessionListener.NONE, lost::countDown);

        server.close();

        assertTrue(lost.await(5, TimeUnit.SECONDS), "the module was never told the proxy went away");
        client.close();
    }
}
```

Note on the third test: closing the `ControlServer` closes its accept socket, not the accepted connections. Make `ControlServer.close()` also close every connection it is serving (track the sockets alongside the writers), otherwise this test hangs — and a module whose child died would hang with it.

- [ ] **Step 2: Run it and watch it fail**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.ControlClientTest'`
Expected: compile error, `ControlClient` does not exist.

- [ ] **Step 3: Extend `ControlServer.close()` to drop live connections**

Add `private final List<Socket> connections = new CopyOnWriteArrayList<>();`, register each accepted socket in `serve`, remove it in the `finally`, and in `close()` walk the list closing each one.

- [ ] **Step 4: Write `ControlClient`**

```java
package ru.smole.addon.proxy.detached;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

/**
 * The module's end of the control channel. One reader thread owns the socket: it turns
 * {@code event …} lines into listener calls and hands anything else to whoever is waiting on
 * an answer, so a status poll from the HUD thread can never eat an event.
 */
final class ControlClient implements Closeable {

    private static final long ANSWER_TIMEOUT_MS = 5_000;

    private final Socket socket;
    private final PrintWriter out;
    private final SynchronousQueue<String> answers = new SynchronousQueue<>();
    private final SessionListener listener;
    private final Runnable onLost;
    private final AtomicBoolean lost = new AtomicBoolean();
    private final Object commandLock = new Object();

    private ControlClient(Socket socket, PrintWriter out, SessionListener listener, Runnable onLost) {
        this.socket = socket;
        this.out = out;
        this.listener = listener;
        this.onLost = onLost;
    }

    static ControlClient connect(int port, String token, SessionListener listener, Runnable onLost)
        throws IOException {

        Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
        socket.setTcpNoDelay(true);
        PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
        BufferedReader in = new BufferedReader(
            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

        out.println("hello " + token);
        String greeting = in.readLine();
        if (!ControlProtocol.OK.equals(greeting)) {
            socket.close();
            throw new IOException("the detached proxy refused this token: " + greeting);
        }

        ControlClient client = new ControlClient(socket, out, listener, onLost);
        Thread.ofVirtual().name("dualclient-control-reader").start(() -> client.readLoop(in));
        return client;
    }

    private void readLoop(BufferedReader in) {
        try {
            String line;
            while ((line = in.readLine()) != null) {
                var event = ControlProtocol.parseEvent(line);
                if (event.isPresent()) {
                    dispatch(event.get());
                } else {
                    answers.offer(line, ANSWER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                }
            }
        } catch (IOException | InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (lost.compareAndSet(false, true)) onLost.run();
        }
    }

    private void dispatch(ControlProtocol.Event event) {
        switch (event.kind()) {
            case JOINED -> listener.onClientJoined(event.client());
            case LEFT -> listener.onClientLeft(event.client());
            case CONTROL -> listener.onControlChanged(event.client());
            case ENDED -> listener.onSessionEnded(event.reason());
        }
    }

    ProxyState status() throws IOException {
        return ControlProtocol.parseStatus(ask(ControlProtocol.Command.STATUS))
            .orElseThrow(() -> new IOException("the detached proxy answered no snapshot"));
    }

    void swap() throws IOException {
        ask(ControlProtocol.Command.SWAP);
    }

    /** @return false when the proxy had no session to end */
    boolean stop() throws IOException {
        return ask(ControlProtocol.Command.STOP).startsWith(ControlProtocol.OK);
    }

    void quit() {
        try {
            ask(ControlProtocol.Command.QUIT);
        } catch (IOException e) {
            SmoleAddon.LOG.info("DualClient: the detached proxy was gone before it could be told to quit");
        }
    }

    private String ask(ControlProtocol.Command command) throws IOException {
        synchronized (commandLock) {
            out.println(command.name().toLowerCase(java.util.Locale.ROOT));
            try {
                String answer = answers.poll(ANSWER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (answer == null) throw new IOException("the detached proxy did not answer " + command);
                return answer;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted waiting for " + command, e);
            }
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // the reader thread ends with the stream either way
        }
    }
}
```

- [ ] **Step 5: Run the test and watch it pass**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.ControlClientTest'`
Expected: PASS.

- [ ] **Step 6: Run the whole suite**

Run: `./gradlew test --offline`
Expected: no failures.

---

### Task 6: The child process entry point

**Files:**
- Create: `src/main/java/ru/smole/addon/proxy/detached/DetachedProxyMain.java`
- Test: `src/test/java/ru/smole/addon/proxy/detached/DetachedProxyMainTest.java`
- Read first: `src/main/java/ru/smole/addon/proxy/ProxyServer.java` (`Settings`, `start`, `close`, `requestSwap`, `requestStop`, `state`)

**Interfaces:**
- Consumes: `ProxyServer`, `SessionListener`, `ControlServer`, `SessionFile`, `IdTables`.
- Produces:
  - `record DetachedProxyMain.Args(String bindAddress, int bindPort, String serverAddress, int idleMinutes, Path directory)` with `static Args parse(String[] argv)`
  - `public static void main(String[] argv)`
  - `static Running start(Args args) throws IOException` — everything `main` does except `Bootstrap` and the shutdown wait
  - `record Running(ProxyServer proxy, ControlServer control, Path directory, CountDownLatch done) implements Closeable` with `void awaitShutdown()`
  - `ProxyServer` gains a package-private constructor taking `IntFunction<Optional<ProtocolIds>> crossVersionIds`

Where the ids come from is the one thing the child cannot inherit. `ProxySession` asks `ViaProtocolIds` today, and in the child that finds no ViaVersion; the child must read `ids.properties` instead. Thread it as an `IntFunction<Optional<ProtocolIds>>` held by `ProxyServer` and handed to `ProxySession.connect`, defaulting to `ViaProtocolIdsBridge::resolve` so every existing call site keeps its behaviour.

- [ ] **Step 1: Write the failing test**

```java
package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.smole.addon.proxy.SessionListener;

class DetachedProxyMainTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void arguments_survive_the_command_line() {
        DetachedProxyMain.Args args = DetachedProxyMain.parse(
            new String[] {"0.0.0.0", "25566", "hothawk.net", "30", "/tmp/dualclient"});

        assertEquals("0.0.0.0", args.bindAddress());
        assertEquals(25566, args.bindPort());
        assertEquals("hothawk.net", args.serverAddress());
        assertEquals(30, args.idleMinutes());
        assertEquals(Path.of("/tmp/dualclient"), args.directory());
    }

    @Test
    void starting_leaves_a_session_file_a_control_channel_answers(@TempDir Path dir) throws Exception {
        int port = freePort();
        try (DetachedProxyMain.Running running = DetachedProxyMain.start(
            new DetachedProxyMain.Args("127.0.0.1", port, "example.invalid", 0, dir))) {

            SessionFile.Handle handle = SessionFile.read(dir).orElseThrow();
            assertEquals(port, handle.bindPort());
            assertTrue(SessionFile.alive(handle));

            try (ControlClient client = ControlClient.connect(
                handle.controlPort(), handle.token(), SessionListener.NONE, () -> { })) {

                assertEquals("example.invalid", client.status().serverAddress());
                assertTrue(client.status().listening());
            }
        }

        assertTrue(SessionFile.read(dir).isEmpty(), "the session file outlived the proxy");
    }

    private static int freePort() throws Exception {
        try (java.net.ServerSocket probe =
            new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            return probe.getLocalPort();
        }
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.DetachedProxyMainTest'`
Expected: compile error, `DetachedProxyMain` does not exist.

- [ ] **Step 3: Thread an id source through `ProxyServer`**

In `ProxyServer`, add a field `private final IntFunction<Optional<ProtocolIds>> crossVersionIds;`, default `ViaProtocolIdsBridge::resolve`, settable through a package-private constructor. Pass it to `ProxySession.connect(…)` as a new parameter and use it there in place of the direct `ViaProtocolIds.resolve` call:

```java
ProtocolIds wire = protocolVersion == SharedConstants.getProtocolVersion()
    ? nativeIds : crossVersionIds.apply(protocolVersion).orElse(null);
```

Existing call sites keep working because the public constructor supplies the default.

- [ ] **Step 4: Write `DetachedProxyMain`**

```java
package ru.smole.addon.proxy.detached;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyServer;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

/**
 * The proxy with no game around it. Everything the module does in-process happens here as
 * well — the same {@link ProxyServer}, the same pairing — with a control channel in place of
 * the module's own method calls, and the game's registries booted by hand because nothing
 * else in this process will.
 */
public final class DetachedProxyMain {

    record Args(String bindAddress, int bindPort, String serverAddress, int idleMinutes, Path directory) {
    }

    record Running(ProxyServer proxy, ControlServer control, Path directory, CountDownLatch done)
        implements Closeable {

        void awaitShutdown() throws InterruptedException {
            done.await();
        }

        @Override
        public void close() {
            control.close();
            proxy.close();
            SessionFile.delete(directory);
            done.countDown();
        }
    }

    private DetachedProxyMain() {
    }

    public static void main(String[] argv) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        Running running = start(parse(argv));
        Runtime.getRuntime().addShutdownHook(new Thread(running::close));
        running.awaitShutdown();
    }

    static Args parse(String[] argv) {
        if (argv.length != 5) {
            throw new IllegalArgumentException(
                "usage: <bindAddress> <bindPort> <serverAddress> <idleMinutes> <directory>");
        }
        return new Args(argv[0], Integer.parseInt(argv[1]), argv[2], Integer.parseInt(argv[3]), Path.of(argv[4]));
    }

    /**
     * The control server is built first and reads the proxy out of a holder, because the two
     * need each other: the proxy's listener broadcasts into the channel, and the channel's
     * commands drive the proxy. Only one {@link ProxyServer} is ever constructed — a second
     * one would fight it for the port.
     */
    static Running start(Args args) throws IOException {
        AtomicLong lastSeen = new AtomicLong(System.currentTimeMillis());
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<ProxyServer> proxy = new AtomicReference<>();
        AtomicReference<Running> running = new AtomicReference<>();

        String token = HexFormat.of().formatHex(randomBytes());
        ControlServer control = ControlServer.start(token, new ControlServer.Target() {
            @Override
            public ProxyState state() {
                ProxyServer server = proxy.get();
                return server == null ? ProxyState.OFF : server.state();
            }

            @Override
            public void swap() {
                ProxyServer server = proxy.get();
                if (server != null) server.requestSwap();
            }

            @Override
            public boolean stop() {
                ProxyServer server = proxy.get();
                return server != null && server.requestStop();
            }

            @Override
            public void quit() {
                Running current = running.get();
                if (current != null) current.close();
            }
        });

        ProxyServer server = new ProxyServer(
            new ProxyServer.Settings(args.bindAddress(), args.bindPort(), args.serverAddress()),
            broadcasting(control, lastSeen),
            version -> IdTables.read(args.directory(), version));
        proxy.set(server);
        server.start();

        Running started = new Running(server, control, args.directory(), done);
        running.set(started);
        SessionFile.write(args.directory(), new SessionFile.Handle(
            ProcessHandle.current().pid(), control.port(), token,
            args.bindAddress(), args.bindPort(), args.serverAddress(), System.currentTimeMillis()));

        if (args.idleMinutes() > 0) startIdleWatch(started, lastSeen, args.idleMinutes());
        SmoleAddon.LOG.info("DualClient: detached proxy listening on {}:{} → {}",
            args.bindAddress(), args.bindPort(), args.serverAddress());
        return started;
    }

    /** Every session event the module would have heard in-process, put on the wire instead. */
    private static SessionListener broadcasting(ControlServer control, AtomicLong lastSeen) {
        return new SessionListener() {
            @Override
            public void onClientJoined(ClientId client) {
                lastSeen.set(System.currentTimeMillis());
                control.broadcast(new ControlProtocol.Event(ControlProtocol.Event.Kind.JOINED, client, ""));
            }

            @Override
            public void onClientLeft(ClientId client) {
                lastSeen.set(System.currentTimeMillis());
                control.broadcast(new ControlProtocol.Event(ControlProtocol.Event.Kind.LEFT, client, ""));
            }

            @Override
            public void onControlChanged(ClientId active) {
                control.broadcast(new ControlProtocol.Event(ControlProtocol.Event.Kind.CONTROL, active, ""));
            }

            @Override
            public void onSessionEnded(String reason) {
                control.broadcast(new ControlProtocol.Event(
                    ControlProtocol.Event.Kind.ENDED, ClientId.PRIMARY, reason));
            }
        };
    }

    /** Nobody is left to close this process, so it closes itself once nobody is using it. */
    private static void startIdleWatch(Running running, AtomicLong lastSeen, int idleMinutes) {
        long idleMillis = TimeUnit.MINUTES.toMillis(idleMinutes);
        Thread.ofVirtual().name("dualclient-idle-watch").start(() -> {
            try {
                while (true) {
                    Thread.sleep(TimeUnit.SECONDS.toMillis(30));
                    if (running.proxy().state().sessionRunning()) {
                        lastSeen.set(System.currentTimeMillis());
                        continue;
                    }
                    if (System.currentTimeMillis() - lastSeen.get() >= idleMillis) {
                        SmoleAddon.LOG.info("DualClient: no clients for {} minutes, the detached proxy is done",
                            idleMinutes);
                        running.close();
                        return;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }
}
```

- [ ] **Step 5: Run the test and watch it pass**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.DetachedProxyMainTest'`
Expected: PASS.

- [ ] **Step 6: Run the whole suite**

Run: `./gradlew test --offline`
Expected: no failures — `ProxyServerTest` and `SessionProtocolTest` still pass with the id source threaded through.

---

### Task 7: The module side — adopt, launch, route

**Files:**
- Create: `src/main/java/ru/smole/addon/proxy/detached/DetachedProxy.java`
- Test: `src/test/java/ru/smole/addon/proxy/detached/DetachedProxyTest.java`
- Modify: `src/main/java/ru/smole/addon/proxy/DualClient.java`

**Interfaces:**
- Consumes: `SessionFile`, `IdTables`, `ControlClient`, `ProxyServer.Settings`.
- Produces:
  - `static DetachedProxy adopt(Path directory, SessionListener listener, Runnable onLost) throws IOException` — attaches to a live child or throws when there is none
  - `static DetachedProxy launch(ProxyServer.Settings settings, int idleMinutes, Path directory, SessionListener listener, Runnable onLost) throws IOException`
  - `ProxyState state()`, `void swap()`, `boolean stop()`, `String serverAddress()`, `void quit()`, `void close()`

`onLost` is the spec's "child killed while the game runs": the reader thread calls it when the
channel drops, and the module uses it to say so in chat and stop claiming a live session.

- [ ] **Step 1: Write the failing test (the adopt path — the launch path needs a real JVM and is checked by hand)**

```java
package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

class DetachedProxyTest {

    private static final class Fake implements ControlServer.Target {
        volatile boolean swapped;

        @Override
        public ProxyState state() {
            return ProxyState.listening("hothawk.net").withClient(ClientId.PRIMARY, true);
        }

        @Override
        public void swap() {
            swapped = true;
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public void quit() {
        }
    }

    @Test
    void a_live_child_is_adopted_and_driven(@TempDir Path dir) throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target)) {
            SessionFile.write(dir, new SessionFile.Handle(1L, server.port(), "t0ken",
                "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

            try (DetachedProxy proxy = DetachedProxy.adopt(dir, SessionListener.NONE, () -> { })) {
                assertEquals("hothawk.net", proxy.state().serverAddress());
                assertTrue(proxy.state().primaryOnline());

                proxy.swap();
                assertTrue(target.swapped);
            }
        }
    }

    @Test
    void a_stale_file_is_not_adopted_and_is_cleared(@TempDir Path dir) throws Exception {
        int deadPort;
        try (java.net.ServerSocket probe =
            new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            deadPort = probe.getLocalPort();
        }
        SessionFile.write(dir, new SessionFile.Handle(1L, deadPort, "t0ken",
            "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

        assertThrows(IOException.class, () -> DetachedProxy.adopt(dir, SessionListener.NONE, () -> { }));
        assertTrue(SessionFile.read(dir).isEmpty(), "the stale file was left behind");
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.DetachedProxyTest'`
Expected: compile error, `DetachedProxy` does not exist.

- [ ] **Step 3: Write `DetachedProxy`**

```java
package ru.smole.addon.proxy.detached;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.fabricmc.loader.api.FabricLoader;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ProxyServer;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

/**
 * The module's half of detached mode: find the proxy that is already running, or start one
 * that will outlive this game. The child is launched with this game's own classpath plus the
 * addon jar — the mod is loaded by fabric-loader and is not on the system classpath — and its
 * output is never inherited, so nothing ties it to the process that spawned it.
 */
final class DetachedProxy implements Closeable {

    private static final String MAIN_CLASS = "ru.smole.addon.proxy.detached.DetachedProxyMain";
    /** How long the child gets to bind its port and write the file that says so. */
    private static final long START_TIMEOUT_MS = 10_000;

    private final ControlClient control;
    private final SessionFile.Handle handle;
    private volatile ProxyState last = ProxyState.OFF;

    private DetachedProxy(ControlClient control, SessionFile.Handle handle) {
        this.control = control;
        this.handle = handle;
    }

    static DetachedProxy adopt(Path directory, SessionListener listener, Runnable onLost) throws IOException {
        SessionFile.Handle handle = SessionFile.read(directory)
            .orElseThrow(() -> new IOException("no detached proxy is recorded here"));
        if (!SessionFile.alive(handle)) {
            SessionFile.delete(directory);
            throw new IOException("the recorded detached proxy is gone");
        }
        ControlClient control = ControlClient.connect(handle.controlPort(), handle.token(), listener, onLost);
        return new DetachedProxy(control, handle);
    }

    static DetachedProxy launch(ProxyServer.Settings settings, int idleMinutes, Path directory,
        SessionListener listener, Runnable onLost) throws IOException {

        Files.createDirectories(directory);
        SessionFile.delete(directory);
        IdTables.write(directory, IdTables.resolveEverythingVia());

        ProcessBuilder builder = new ProcessBuilder(List.of(
            javaBinary(), "-cp", classpath(), MAIN_CLASS,
            settings.bindAddress(), Integer.toString(settings.bindPort()), settings.serverAddress(),
            Integer.toString(idleMinutes), directory.toString()));
        builder.redirectErrorStream(true);
        builder.redirectOutput(directory.resolve("proxy.log").toFile());
        Process child = builder.start();

        long deadline = System.currentTimeMillis() + START_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Optional<SessionFile.Handle> handle = SessionFile.read(directory);
            if (handle.isPresent() && SessionFile.alive(handle.get())) return adopt(directory, listener, onLost);
            if (!child.isAlive()) break;
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        child.destroy();
        throw new IOException("the detached proxy did not come up: " + tail(directory.resolve("proxy.log")));
    }

    ProxyState state() {
        try {
            last = control.status();
        } catch (IOException e) {
            // the HUD asks for this every frame; a dead channel is reported by onLost, not here
        }
        return last;
    }

    void swap() throws IOException {
        control.swap();
    }

    boolean stop() throws IOException {
        return control.stop();
    }

    String serverAddress() {
        return handle.serverAddress();
    }

    void quit() {
        control.quit();
        control.close();
    }

    @Override
    public void close() {
        control.close();
    }

    private static String javaBinary() {
        return ProcessHandle.current().info().command()
            .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    }

    private static String classpath() {
        StringBuilder path = new StringBuilder(System.getProperty("java.class.path"));
        FabricLoader.getInstance().getModContainer("smole-meteor-addon")
            .ifPresent(container -> container.getOrigin().getPaths()
                .forEach(jar -> path.append(java.io.File.pathSeparator).append(jar)));
        return path.toString();
    }

    private static String tail(Path log) {
        try {
            List<String> lines = Files.readAllLines(log);
            return String.join(" | ", lines.subList(Math.max(0, lines.size() - 3), lines.size()));
        } catch (IOException e) {
            SmoleAddon.LOG.warn("DualClient: the detached proxy left no log at {}", log);
            return "no log";
        }
    }
}
```

- [ ] **Step 4: Run the test and watch it pass**

Run: `./gradlew test --offline --tests 'ru.smole.addon.proxy.detached.DetachedProxyTest'`
Expected: PASS.

- [ ] **Step 5: Wire the module**

In `DualClient`, add the two settings next to the existing ones:

```java
private final Setting<Boolean> detached = sgGeneral.add(new BoolSetting.Builder()
    .name("detached")
    .description("Run the proxy in its own process, so closing the game leaves the pair connected.")
    .defaultValue(false)
    .build()
);

private final Setting<Integer> idleMinutes = sgGeneral.add(new IntSetting.Builder()
    .name("detached-idle-minutes")
    .description("A detached proxy with no clients for this long stops itself. 0 keeps it forever.")
    .defaultValue(30)
    .min(0)
    .sliderRange(0, 120)
    .build()
);
```

Hold `private DetachedProxy detachedProxy;` beside `private ProxyServer server;`, and in `onActivate` branch after the address is settled:

```java
if (detached.get()) {
    Path directory = FabricLoader.getInstance().getGameDir().resolve("dualclient");
    try {
        detachedProxy = DetachedProxy.adopt(directory, sessionListener(), this::onProxyLost);
        info("Attached to the detached proxy already serving %s", detachedProxy.serverAddress());
    } catch (IOException adoptFailed) {
        try {
            detachedProxy = DetachedProxy.launch(
                new ProxyServer.Settings(bindAddress.get(), bindPort.get(), upstream),
                idleMinutes.get(), directory, sessionListener(), this::onProxyLost);
            info("Detached proxy listening on %s:%s → %s", bindAddress.get(), bindPort.get(), upstream);
        } catch (IOException e) {
            error("Could not start the detached proxy: %s", String.valueOf(e.getMessage()));
            toggle();
        }
    }
    return;
}
```

`onProxyLost` is what the module does when the child dies under it — the chat notice runs on
the render thread, because the control reader is not on it:

```java
private void onProxyLost() {
    detachedProxy = null;
    mc.execute(() -> error("DualClient: the detached proxy is gone."));
}
```

`onDeactivate` quits it, `swap`, `stopSession` and `state()` prefer it when it is there:

```java
@Override
public void onDeactivate() {
    if (detachedProxy != null) {
        detachedProxy.quit();
        detachedProxy = null;
        return;
    }
    if (server == null) return;
    server.close();
    server = null;
}
```

- [ ] **Step 6: Run the whole suite and build**

Run: `./gradlew build --offline`
Expected: BUILD SUCCESSFUL, no test failures.

- [ ] **Step 7: Check it by hand — this is the part no test covers**

1. Enable the module with `detached` on while standing on the server. Chat says the detached proxy is listening; `<gameDir>/dualclient/session.properties` and `ids.properties` exist.
2. Leave to the menu, join `localhost:25566` from both clients, confirm the pair enters the world.
3. **Close the Meteor client entirely.** The second client must stay in the world.
4. Start the Meteor client again, enable the module: chat says it attached to the proxy already serving that address, the HUD shows the live session, and `.dualclient swap` moves control.
5. `.dualclient stop` ends the session and the child keeps listening; disabling the module takes the child down and deletes `session.properties`.
