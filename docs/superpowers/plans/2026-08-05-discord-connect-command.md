# Discord `/connect` Command Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a `/connect <address>` slash command to the Discord control bot that points the Minecraft client at an arbitrary server address.

**Architecture:** Address validation lives in a new pure value type, `ru.smole.addon.bot.ServerTarget`, so it can be unit-tested without a Minecraft client — the same reason `ChannelId` and `NearestName` are pure. `CommandCatalog` declares the command as data. `CommandExecutor` — the only class in the package that touches Minecraft — parses, builds a `ServerInfo`, drops any live connection, and hands the target to the module's `Host`, which already knows how to delay a connect off the current tick.

**Tech Stack:** Java 17 source level, JUnit 5 (`org.junit.jupiter:junit-jupiter:5.10.2`), Gson (from Minecraft's classpath), Fabric Loom, MC 1.21.11 / yarn build 5, Meteor 1.21.11-SNAPSHOT.

**Spec:** `docs/superpowers/specs/2026-08-05-discord-connect-command-design.md`

## Global Constraints

- **Build and test with JDK 21.** The machine's default `java` is JDK 25, and Lombok 1.18.30 (no toolchain configured in `build.gradle`) fails annotation-processor init on it with `NoSuchFieldException: com.sun.tools.javac.code.TypeTag :: UNKNOWN`. Every Gradle command in this plan therefore carries `-Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"`. Do not "fix" this by adding a toolchain block — it is out of scope.
- **No new Gradle dependency.** Everything needed is on the classpath already.
- **Command name is exactly `connect`**, lowercase. Option name is exactly `address`, lowercase.
- **Default Minecraft port is 25565.**
- **Host length ceiling is 253 characters; port range is 1–65535.**
- **Reply strings are English**, matching every other reply in `CommandExecutor`.
- **IPv6 is rejected**, in both the bare (`::1`) and bracketed (`[::1]:25565`) forms.
- **`lastServer` is never written by `/connect`.** It is refreshed only from `mc.getCurrentServerEntry()` on tick, so it only ever holds a server the client actually reached.
- **SuperMiner is not touched by `/connect`** — no start, stop, or pause.

---

### Task 1: `ServerTarget` — the address parser

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/ServerTarget.java`
- Test: `src/test/java/ru/smole/addon/bot/ServerTargetTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `public record ServerTarget(String host, int port)`
  - `public static final int ServerTarget.DEFAULT_PORT = 25565`
  - `public static Optional<ServerTarget> ServerTarget.parse(String raw)` — empty for every rejection
  - `public String ServerTarget.address()` — the bare host when `port == DEFAULT_PORT`, else `host + ":" + port`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/bot/ServerTargetTest.java`:

```java
package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * Minecraft's own {@code ServerAddress.parse} answers garbage with a private INVALID
 * instance — host {@code server.invalid}, port 25565 — rather than throwing, so a typo
 * reaches the operator as a connection timeout half a minute later instead of as an
 * error. These cases are the reason the parsing happens before MC sees the string.
 */
class ServerTargetTest {

    private static ServerTarget accepted(String raw) {
        Optional<ServerTarget> parsed = ServerTarget.parse(raw);
        assertTrue(parsed.isPresent(), "should be accepted: " + raw);
        return parsed.get();
    }

    @Test
    void a_bare_hostname_takes_the_default_port() {
        ServerTarget target = accepted("play.example.com");
        assertEquals("play.example.com", target.host());
        assertEquals(25565, target.port());
        assertEquals("play.example.com", target.address());
    }

    @Test
    void an_explicit_port_is_kept() {
        ServerTarget target = accepted("play.example.com:25566");
        assertEquals("play.example.com", target.host());
        assertEquals(25566, target.port());
        assertEquals("play.example.com:25566", target.address());
    }

    @Test
    void an_ipv4_address_needs_no_special_case() {
        assertEquals("192.168.1.10", accepted("192.168.1.10").address());
        assertEquals("192.168.1.10:25566", accepted("192.168.1.10:25566").address());
    }

    @Test
    void surrounding_whitespace_is_ignored() {
        assertEquals("play.example.com:25566", accepted("  play.example.com:25566  ").address());
    }

    @Test
    void an_explicit_default_port_collapses_to_the_bare_host() {
        // The two are identical in effect; collapsing them leaves one canonical string
        // to show the operator and to hand to ServerAddress.parse.
        ServerTarget target = accepted("play.example.com:25565");
        assertEquals(25565, target.port());
        assertEquals("play.example.com", target.address());
    }

    @Test
    void the_lowest_and_highest_ports_are_both_reachable() {
        assertEquals(1, accepted("example.com:1").port());
        assertEquals(65535, accepted("example.com:65535").port());
    }

    @Test
    void a_single_label_host_is_fine() {
        // "localhost" and a LAN name have no dot in them.
        assertEquals("localhost", accepted("localhost").address());
    }

    @Test
    void an_underscore_is_allowed_because_srv_style_names_carry_them() {
        assertEquals("my_server.example.com", accepted("my_server.example.com").address());
    }

    @Test
    void nothing_that_is_not_an_address_gets_through() {
        List<String> rejected = List.of(
            "",
            "   ",
            "::1",                  // IPv6, bare — out of scope
            "[::1]:25565",          // IPv6, bracketed — out of scope
            "host:12:34",           // two colons
            "host:",                // colon, no port
            ":25565",               // port, no host
            "host:0",               // port below the range
            "host:65536",           // port above the range
            "host:abc",             // port that is not a number
            "host:-1",              // ditto, and the dash is not a digit
            "a..b",                 // empty label
            "-host.com",            // leading dash
            "host.com-",            // trailing dash
            ".host.com",            // leading dot
            "host.com.",            // trailing dot
            "host name.com",        // space inside
            "host.com/path",        // not a URL
            "https://host.com",     // definitely not a URL
            "a".repeat(254));       // one over the host-length ceiling

        for (String raw : rejected) {
            assertTrue(ServerTarget.parse(raw).isEmpty(), "should be rejected: " + raw);
        }
    }

    @Test
    void a_null_is_rejected_rather_than_thrown_at_the_caller() {
        // The executor reads a Discord option that may be absent.
        assertTrue(ServerTarget.parse(null).isEmpty());
    }

    @Test
    void a_host_at_the_length_ceiling_is_still_accepted() {
        assertEquals(253, accepted("a".repeat(253)).host().length());
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

```bash
./gradlew test --tests "ru.smole.addon.bot.ServerTargetTest" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: FAIL at compilation — `cannot find symbol: class ServerTarget`.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/bot/ServerTarget.java`:

```java
package ru.smole.addon.bot;

import java.util.Optional;

/**
 * A server address an operator typed, once it has been established that it is one.
 *
 * <p>Minecraft has its own parser, and it is the wrong tool here: {@code
 * ServerAddress.parse} answers anything it cannot read with a private INVALID instance —
 * host {@code server.invalid}, port 25565 — instead of throwing. Hand it a typo and the
 * client dials a name that resolves to nothing, so the operator learns about it as a
 * connection timeout half a minute later rather than as "that is not an address".
 *
 * <p>No Minecraft import belongs in this file. That is what lets the grammar below be
 * a unit test rather than something discovered in-game.
 */
public record ServerTarget(String host, int port) {

    /** Minecraft's default port. An address that omits one means this. */
    public static final int DEFAULT_PORT = 25565;

    /** The DNS ceiling. Longer than this is not a name anyone can resolve. */
    private static final int MAX_HOST_LENGTH = 253;

    private static final int MAX_PORT = 65535;

    /** @return the target, or empty if {@code raw} is not an address. */
    public static Optional<ServerTarget> parse(String raw) {
        if (raw == null) return Optional.empty();
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return Optional.empty();

        // At most one colon. This is also what excludes IPv6, bare (::1) and bracketed
        // ([::1]:25565) alike: the flat rule is only defensible because IPv6 is out of
        // scope, so the two decisions stand or fall together.
        int colon = trimmed.indexOf(':');
        if (colon != trimmed.lastIndexOf(':')) return Optional.empty();

        String host = colon < 0 ? trimmed : trimmed.substring(0, colon);
        if (!validHost(host)) return Optional.empty();

        int port = DEFAULT_PORT;
        if (colon >= 0) {
            port = parsePort(trimmed.substring(colon + 1));
            if (port < 0) return Optional.empty();
        }
        return Optional.of(new ServerTarget(host, port));
    }

    /**
     * The canonical string: the bare host unless a non-default port was asked for.
     *
     * <p>An explicit {@code :25565} therefore collapses. The two forms are identical in
     * effect, and collapsing them leaves one string to show the operator and to hand to
     * {@code ServerAddress.parse}.
     */
    public String address() {
        return port == DEFAULT_PORT ? host : host + ":" + port;
    }

    /** @return the port, or -1 if {@code text} is not one. */
    private static int parsePort(String text) {
        // The length guard is what keeps the accumulator below from overflowing.
        if (text.isEmpty() || text.length() > 5) return -1;

        int value = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') return -1;
            value = value * 10 + (c - '0');
        }
        return value >= 1 && value <= MAX_PORT ? value : -1;
    }

    private static boolean validHost(String host) {
        if (host.isEmpty() || host.length() > MAX_HOST_LENGTH) return false;
        // A leading or trailing dot or dash is not a hostname, and neither is an empty
        // label: "a..b" resolves to nothing but reads like an address to a person.
        if (edge(host.charAt(0)) || edge(host.charAt(host.length() - 1))) return false;

        boolean previousDot = false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '_';
            if (!allowed) return false;
            if (c == '.' && previousDot) return false;
            previousDot = c == '.';
        }
        // A dotted quad passes these rules unchanged, so IPv4 needs no branch of its own.
        return true;
    }

    private static boolean edge(char c) {
        return c == '.' || c == '-';
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

```bash
./gradlew test --tests "ru.smole.addon.bot.ServerTargetTest" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: PASS, 11 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/ServerTarget.java \
        src/test/java/ru/smole/addon/bot/ServerTargetTest.java
git commit -m "feat(bot): validate a server address before Minecraft sees it

ServerAddress.parse answers garbage with an INVALID instance rather than
throwing, so a typo surfaces as a timeout instead of an error."
```

---

### Task 2: Declare `/connect` in the catalogue

**Files:**
- Modify: `src/main/java/ru/smole/addon/bot/CommandCatalog.java:16-24` (constants), `:69` (registration, immediately after `RECONNECT`)
- Test: `src/test/java/ru/smole/addon/bot/CommandCatalogTest.java:33-40` (the exact-list test), `:150-160` (the constants test)

**Interfaces:**
- Consumes: nothing from Task 1.
- Produces: `public static final String CommandCatalog.CONNECT = "connect"`, and a catalogue entry with one required `STRING` option named `address`.

Discord validates the catalogue server-side and answers a violation with an opaque HTTP 400 at registration time — meaning the bot silently has no commands on the operator's next launch. That is why the shape is asserted here rather than discovered in production.

- [ ] **Step 1: Write the failing test**

In `src/test/java/ru/smole/addon/bot/CommandCatalogTest.java`, add `"connect"` to the expected list in `every_command_we_promised_is_registered` — it goes directly after `"reconnect"`, matching the registration order:

```java
        assertEquals(
            List.of("status", "miner", "pause", "say", "disconnect", "reconnect", "connect",
                "shot", "modules", "toggle"),
            names);
```

Add this line to `the_name_constants_match_the_registered_names`, after the `reconnect` assertion:

```java
        assertEquals("connect", CommandCatalog.CONNECT);
```

And add a new test method beside `miner_offers_exactly_the_three_states_the_executor_understands`:

```java
    @Test
    void connect_takes_one_required_address() {
        JsonObject address = null;
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            if (!"connect".equals(command.get("name").getAsString())) continue;
            address = options(command).get(0).getAsJsonObject();
        }

        assertEquals("address", address.get("name").getAsString());
        assertEquals(3, address.get("type").getAsInt(), "STRING");
        assertTrue(address.get("required").getAsBoolean());
    }
```

- [ ] **Step 2: Run the test to verify it fails**

```bash
./gradlew test --tests "ru.smole.addon.bot.CommandCatalogTest" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: FAIL at compilation — `cannot find symbol: variable CONNECT`.

- [ ] **Step 3: Write the implementation**

In `src/main/java/ru/smole/addon/bot/CommandCatalog.java`, add the constant after `RECONNECT`:

```java
    public static final String RECONNECT = "reconnect";
    public static final String CONNECT = "connect";
```

And register the command in `json()`, on the line directly after the `RECONNECT` entry:

```java
        commands.add(command(RECONNECT, "Rejoin the last server"));

        commands.add(withOptions(command(CONNECT, "Connect to a server by address"),
            option(STRING, "address", "Server IP or hostname, e.g. play.example.com:25565", true)));
```

- [ ] **Step 4: Run the test to verify it passes**

```bash
./gradlew test --tests "ru.smole.addon.bot.CommandCatalogTest" \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: PASS. The generic shape tests — name pattern, lowercase, description length 1–100, required-options-first, CHAT_INPUT type, option and choice limits — already sweep every command, so `/connect` is covered by them without further work.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/CommandCatalog.java \
        src/test/java/ru/smole/addon/bot/CommandCatalogTest.java
git commit -m "feat(bot): declare /connect in the command catalogue"
```

---

### Task 3: Execute `/connect`, and rename the host hook it shares with `/reconnect`

**Files:**
- Modify: `src/main/java/ru/smole/addon/bot/CommandExecutor.java` — the `Host` interface (`:59-60`), the dispatch `switch` (`:82`), `reconnect()` (`:175`), plus a new `connect` method and a `java.util.Optional` import
- Modify: `src/main/java/ru/smole/addon/feature/SmoleBot.java:585-596` — the `HostImpl` override

**Interfaces:**
- Consumes: `ServerTarget.parse(String)` and `ServerTarget.address()` from Task 1; `CommandCatalog.CONNECT` from Task 2.
- Produces: `void Host.scheduleConnect(ServerInfo server)`, replacing `void Host.scheduleReconnect(ServerInfo server)`. Same behaviour, same delay; the method never did anything reconnection-specific, and with a second caller that is joining somewhere new the old name states something false.

There is no unit test for this task. `CommandExecutor` is the one class in the package that touches Minecraft — that is precisely why the parsing was pushed into `ServerTarget`, which Task 1 tested. Verification here is a compile plus the full suite.

- [ ] **Step 1: Rename the host hook**

In `src/main/java/ru/smole/addon/bot/CommandExecutor.java`, inside the `Host` interface:

```java
        /** Connect to this server shortly, off the current tick. */
        void scheduleConnect(ServerInfo server);
```

In `reconnect()`, update the one call site:

```java
        host.scheduleConnect(target);
```

In `src/main/java/ru/smole/addon/feature/SmoleBot.java`, rename the override — the body is unchanged:

```java
        @Override
        public void scheduleConnect(ServerInfo server) {
```

- [ ] **Step 2: Add the dispatch case**

In the `switch` in `execute(BotCommand)`, directly after the `RECONNECT` case so the order mirrors the catalogue:

```java
                case CommandCatalog.RECONNECT -> reconnect();
                case CommandCatalog.CONNECT -> connect(cmd.option("address", ""));
```

- [ ] **Step 3: Write the `connect` method**

Add `import java.util.Optional;` to the import block, and this method directly after `reconnect()`:

```java
    private CommandReply connect(String address) {
        String wanted = address == null ? "" : address.trim();
        if (wanted.isEmpty()) return CommandReply.text("Which server?");

        Optional<ServerTarget> parsed = ServerTarget.parse(wanted);
        if (parsed.isEmpty()) {
            return CommandReply.text("\"" + wanted + "\" is not a server address.");
        }

        // The name field is the address because nothing displays it but the connect
        // screen, where the address is the most useful thing to show.
        String addr = parsed.get().address();
        ServerInfo server = new ServerInfo(addr, addr, ServerInfo.ServerType.OTHER);

        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().getConnection().disconnect(Text.literal("Switching servers"));
        }
        // Not inline, for the same reason as reconnect(): connecting in the same tick as
        // the disconnect races the client's own teardown. The host waits a moment and
        // hops back to the client thread.
        //
        // `lastServer` is deliberately not written here. It is refreshed on tick from
        // getCurrentServerEntry(), so it only ever holds a server we actually reached —
        // which is what keeps /reconnect a way back to somewhere known-good after a
        // mistyped address.
        host.scheduleConnect(server);
        return CommandReply.text("Connecting to " + addr + "…");
    }
```

- [ ] **Step 4: Verify the whole thing compiles and every test passes**

```bash
./gradlew build \
  -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.10/Contents/Home"
```

Expected: BUILD SUCCESSFUL. Confirm in the output that `ServerTargetTest` and `CommandCatalogTest` both ran and passed, and that no `scheduleReconnect` reference survives:

```bash
grep -rn "scheduleReconnect" src/
```

Expected: no matches.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/CommandExecutor.java \
        src/main/java/ru/smole/addon/feature/SmoleBot.java
git commit -m "feat(bot): /connect points the client at any server address

/disconnect and /reconnect could only ever reach the server picked at the
keyboard. Host.scheduleReconnect becomes scheduleConnect: it takes a
ServerInfo and dials it, and never did anything reconnection-specific."
```

---

## In-game verification (not automated)

The suite proves the grammar and the catalogue shape. It cannot prove that the client actually moves. After Task 3, with the bot running:

1. `/connect address:play.example.com` while at the title screen → client connects.
2. `/connect address:<a second server>` while in a world → client leaves with "Switching servers" and joins the second.
3. `/connect address:not a server` → reply `"not a server" is not a server address.`, client does not move.
4. `/connect address:typo.example.com` → connect fails; then `/reconnect` returns to the server from step 2, **not** to the typo. This is the `lastServer` decision, and it is the one behaviour a reader is most likely to mistake for a bug.

Global command registration propagates for up to an hour; guild registration is immediate. If `/connect` is missing from Discord's picker, check which of the two `SmoleBot` reported on activation before assuming the code is wrong.
