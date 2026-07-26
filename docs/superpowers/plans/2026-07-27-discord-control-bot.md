# Discord Control Bot Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the write-only Discord webhook with a Discord bot that both delivers every existing notification and accepts slash commands to control SuperMiner, the game connection and the Meteor module list.

**Architecture:** A new always-on module `SmoleBot` owns a gateway WebSocket, a REST client and the screenshot source. Everything that can be wrong — the gateway state machine, interaction parsing, authorization, the command catalog — is pure and unit-tested with no Minecraft and no network. `SuperMiner` keeps producing notification events exactly as it does today and simply obtains its transport and screenshot source from the bot.

**Tech Stack:** Java 17, Fabric Loom, Meteor Client 1.21.11-SNAPSHOT, MC 1.21.11 (yarn build 6), JUnit 5, `java.net.http.WebSocket` + `HttpClient` (JDK), Gson (already on the Minecraft classpath).

**Spec:** `docs/superpowers/specs/2026-07-27-discord-control-bot-design.md`

## Global Constraints

- **Build with JDK 21.** The machine default is JDK 25, which breaks Lombok annotation processing. Every gradle command in this plan is prefixed accordingly:
  `JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home ./gradlew ...`
- **No new Gradle dependency.** WebSocket and HttpClient come from the JDK; Gson comes from Minecraft's classpath (verified: a probe test importing `com.google.gson.JsonParser` compiled and passed on the unit-test classpath).
- **Package for all new bot classes:** `ru.smole.addon.bot`. The module itself is `ru.smole.addon.feature.SmoleBot`, matching the one-file-per-module convention in `feature/`.
- **Tests mirror main** under `src/test/java/ru/smole/addon/bot/`.
- **A new module is not auto-registered.** `SmoleAddon.onInitialize()` needs an explicit `Modules.get().add(new SmoleBot());` line (Task 13).
- **No mixins are added by this plan**, so `smole-addon.json` is untouched.
- **Language level is Java 17**: sealed interfaces, records and pattern-matching `instanceof` are available; record patterns in `switch` are *not*.
- **Settings values are lost by the rename.** Meteor keys stored settings by group and name, so renaming the group `Webhook` → `Notifications` and `webhook-mention` → `notify-mention` resets them. This is accepted — the feature is being reconfigured with a new token and channel anyway — and Task 14 tells the user what to re-enter.

---

### Task 1: Rename the `webhook` package to `notify`

Purely mechanical, landed first so its noise never mixes with logic. After this plan no webhook exists in the project, and a package called `webhook` would mislead every later reader.

**Files:**
- Rename: `src/main/java/ru/smole/addon/feature/superminer/webhook/` → `.../notify/`
- Rename: `src/test/java/ru/smole/addon/feature/superminer/webhook/` → `.../notify/`
- Rename within: `WebhookNotifier`→`AlertNotifier`, `WebhookDispatcher`→`AlertDispatcher`, `WebhookSettings`→`NotifySettings`, `WebhookPayload`→`DiscordEmbed` (+ their tests)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`
- Modify: `CLAUDE.md`

**Interfaces:**
- Consumes: nothing.
- Produces: the names every later task uses — `ru.smole.addon.feature.superminer.notify.AlertNotifier`, `AlertNotifier.Transport`, `AlertNotifier.Context`, `AlertNotifier.ImageQuality`, `AlertDispatcher`, `AlertDispatcher.Config`, `AlertDispatcher.Decision`, `NotifySettings`, `NotifySettings.Quality`, `DiscordEmbed.discord(...)`, and the unchanged `NotifyEvent`, `NotifyKind`, `Severity`, `ScreenshotSource`, `GameScreenshotSource`, `SessionStats`, `ChatWatch`, `HealthWatch`, `JpegEncoder`, `MultipartBody`, `DiscordTransport`.

- [ ] **Step 1: Move the directories**

```bash
cd /Users/smole17/IdeaProjects/smole-meteor-addon
git mv src/main/java/ru/smole/addon/feature/superminer/webhook \
       src/main/java/ru/smole/addon/feature/superminer/notify
git mv src/test/java/ru/smole/addon/feature/superminer/webhook \
       src/test/java/ru/smole/addon/feature/superminer/notify
```

- [ ] **Step 2: Rename the four classes and their tests**

```bash
M=src/main/java/ru/smole/addon/feature/superminer/notify
T=src/test/java/ru/smole/addon/feature/superminer/notify
git mv $M/WebhookNotifier.java   $M/AlertNotifier.java
git mv $M/WebhookDispatcher.java $M/AlertDispatcher.java
git mv $M/WebhookSettings.java   $M/NotifySettings.java
git mv $M/WebhookPayload.java    $M/DiscordEmbed.java
git mv $T/WebhookNotifierTest.java   $T/AlertNotifierTest.java
git mv $T/WebhookDispatcherTest.java $T/AlertDispatcherTest.java
git mv $T/WebhookPayloadTest.java    $T/DiscordEmbedTest.java
```

- [ ] **Step 3: Rewrite the identifiers across the source tree**

macOS `sed` needs the empty `-i ''` argument.

```bash
grep -rl -E "superminer\.webhook|WebhookNotifier|WebhookDispatcher|WebhookSettings|WebhookPayload|webhookSettings|webhookHttp|sgWebhook|pollWebhookSources|webhookActivateNow|webhookDeactivateNow|webhookNow" src \
| xargs sed -i '' \
  -e 's/superminer\.webhook/superminer.notify/g' \
  -e 's/WebhookNotifierTest/AlertNotifierTest/g' \
  -e 's/WebhookDispatcherTest/AlertDispatcherTest/g' \
  -e 's/WebhookPayloadTest/DiscordEmbedTest/g' \
  -e 's/WebhookNotifier/AlertNotifier/g' \
  -e 's/WebhookDispatcher/AlertDispatcher/g' \
  -e 's/WebhookSettings/NotifySettings/g' \
  -e 's/WebhookPayload/DiscordEmbed/g' \
  -e 's/webhookSettings/notifySettings/g' \
  -e 's/webhookHttp/notifyHttp/g' \
  -e 's/sgWebhook/sgNotify/g' \
  -e 's/pollWebhookSources/pollNotifySources/g' \
  -e 's/webhookActivateNow/notifyActivateNow/g' \
  -e 's/webhookDeactivateNow/notifyDeactivateNow/g' \
  -e 's/webhookNow/notifyNow/g'
```

- [ ] **Step 4: Rename the setting group and the mention setting**

In `SuperMiner.java`, change the group title:

```java
    private final SettingGroup sgNotify = settings.createGroup("Notifications");
```

In `NotifySettings.java`, change only the mention setting's name (the URL setting is deleted later, in Task 14):

```java
        mention = sg.add(new StringSetting.Builder()
            .name("notify-mention")
```

- [ ] **Step 5: Sweep the prose**

Class javadoc and inline comments in the moved files still say "webhook" where they now mean "notification". Read each moved file and fix the prose that has become wrong. Do **not** rewrite comments that are still accurate (for example `DiscordTransport`'s note about `Http` lacking a byte-array publisher, or `DiscordEmbed`'s note on RFC 8259 escaping). Do **not** touch anything under `docs/` — the historical specs record what was true when they were written.

- [ ] **Step 6: Run the whole suite — it must be green with zero behaviour change**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home ./gradlew test
```
Expected: BUILD SUCCESSFUL, same test count as before the rename.

- [ ] **Step 7: Update the layout section of CLAUDE.md**

In the `### Layout` tree, change the SuperMiner sub-bullet so it reads:

```
│   ├── superminer/              — SuperMiner helpers: enums + pattern/ strategies
│   │   └── notify/              — alert vocabulary, dispatch, embed + screenshot assembly
```

- [ ] **Step 8: Commit**

```bash
git add -A
git commit -m "refactor(notify): rename the webhook package to notify

No behaviour change. The Discord control bot replaces webhooks entirely, so a
package named webhook would describe nothing that remains. Landed on its own so
the mechanical diff never mixes with the logic that follows."
```

---

### Task 2: `FrameAccumulator` and `Backoff` — the two pure gateway helpers

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/FrameAccumulator.java`
- Create: `src/main/java/ru/smole/addon/bot/Backoff.java`
- Test: `src/test/java/ru/smole/addon/bot/FrameAccumulatorTest.java`
- Test: `src/test/java/ru/smole/addon/bot/BackoffTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `FrameAccumulator.accept(CharSequence data, boolean last) -> String` (null until the message is complete), `FrameAccumulator.reset()`; `new Backoff(long baseMs, long maxMs)`, `Backoff.nextDelayMs() -> long`, `Backoff.reset()`.

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/ru/smole/addon/bot/FrameAccumulatorTest.java`:

```java
package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * The trap this class exists for: {@code WebSocket.Listener.onText} delivers one
 * logical message as several calls, and a gateway payload of any size arrives split.
 * Treating each call as a whole message yields unparseable JSON at random.
 */
class FrameAccumulatorTest {

    @Test
    void single_complete_frame_passes_straight_through() {
        FrameAccumulator a = new FrameAccumulator();
        assertEquals("{\"op\":11}", a.accept("{\"op\":11}", true));
    }

    @Test
    void three_frames_reassemble_into_one_message() {
        FrameAccumulator a = new FrameAccumulator();
        assertNull(a.accept("{\"op\"", false));
        assertNull(a.accept(":10,\"d\":", false));
        assertEquals("{\"op\":10,\"d\":{}}", a.accept("{}}", true));
    }

    @Test
    void the_buffer_is_empty_again_for_the_next_message() {
        FrameAccumulator a = new FrameAccumulator();
        a.accept("first", true);
        assertEquals("second", a.accept("second", true));
    }

    @Test
    void reset_discards_a_half_received_message() {
        FrameAccumulator a = new FrameAccumulator();
        a.accept("{\"op\"", false);
        a.reset();
        assertEquals("{\"op\":11}", a.accept("{\"op\":11}", true));
    }
}
```

Create `src/test/java/ru/smole/addon/bot/BackoffTest.java`:

```java
package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BackoffTest {

    @Test
    void the_delay_doubles_from_the_base() {
        Backoff b = new Backoff(1_000L, 60_000L);
        assertEquals(1_000L, b.nextDelayMs());
        assertEquals(2_000L, b.nextDelayMs());
        assertEquals(4_000L, b.nextDelayMs());
        assertEquals(8_000L, b.nextDelayMs());
    }

    @Test
    void the_delay_is_capped() {
        Backoff b = new Backoff(1_000L, 5_000L);
        for (int i = 0; i < 5; i++) b.nextDelayMs();
        assertEquals(5_000L, b.nextDelayMs());
    }

    @Test
    void a_long_outage_never_overflows_into_a_negative_delay() {
        Backoff b = new Backoff(1_000L, 60_000L);
        for (int i = 0; i < 200; i++) {
            assertTrue(b.nextDelayMs() > 0L, "delay went non-positive at attempt " + i);
        }
    }

    @Test
    void reset_returns_to_the_base_delay() {
        Backoff b = new Backoff(1_000L, 60_000L);
        b.nextDelayMs();
        b.nextDelayMs();
        b.reset();
        assertEquals(1_000L, b.nextDelayMs());
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*FrameAccumulatorTest*" --tests "*BackoffTest*"
```
Expected: compilation failure — `FrameAccumulator` and `Backoff` do not exist.

- [ ] **Step 3: Write the implementations**

Create `src/main/java/ru/smole/addon/bot/FrameAccumulator.java`:

```java
package ru.smole.addon.bot;

/**
 * Reassembles one logical WebSocket text message from the frames it arrives in.
 *
 * <p>{@link java.net.http.WebSocket.Listener#onText} is documented to deliver a message
 * in parts, with {@code last} true only on the final one. Discord's gateway payloads
 * are routinely large enough to split, and a half-payload is not valid JSON — so
 * handling each call as a whole message fails intermittently and only under load,
 * which is the worst way for it to fail.
 */
public final class FrameAccumulator {

    private final StringBuilder buffer = new StringBuilder();

    /** @return the complete message when {@code last} is true, otherwise null. */
    public String accept(CharSequence data, boolean last) {
        if (data != null) buffer.append(data);
        if (!last) return null;
        String message = buffer.toString();
        buffer.setLength(0);
        return message;
    }

    /** Throw away a partially received message — call when the socket is replaced. */
    public void reset() {
        buffer.setLength(0);
    }
}
```

Create `src/main/java/ru/smole/addon/bot/Backoff.java`:

```java
package ru.smole.addon.bot;

/**
 * Exponential reconnect delay with a ceiling.
 *
 * <p>The shift is clamped before it is applied. Without the clamp a long outage walks
 * the attempt counter past 63, the shift wraps, and the delay comes out small or
 * negative — turning the one mechanism meant to stop a reconnect storm into its cause.
 */
public final class Backoff {

    private static final int MAX_SHIFT = 20;

    private final long baseMs;
    private final long maxMs;

    private int attempts;

    public Backoff(long baseMs, long maxMs) {
        this.baseMs = Math.max(1L, baseMs);
        this.maxMs = Math.max(this.baseMs, maxMs);
    }

    public long nextDelayMs() {
        long delay = baseMs << Math.min(attempts, MAX_SHIFT);
        if (attempts < MAX_SHIFT) attempts++;
        return Math.min(delay, maxMs);
    }

    /** Call on a successful READY, so the next outage starts from the base again. */
    public void reset() {
        attempts = 0;
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*FrameAccumulatorTest*" --tests "*BackoffTest*"
```
Expected: PASS, 8 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/bot src/test/java/ru/smole/addon/bot
git commit -m "feat(bot): frame reassembly and reconnect backoff"
```

---

### Task 3: `GatewayProtocol` — the whole state machine, pure

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/GatewayProtocol.java`
- Test: `src/test/java/ru/smole/addon/bot/GatewayProtocolTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `new GatewayProtocol(String token)`
  - `List<Action> onMessage(String rawJson)`, `List<Action> onHeartbeatDue()`, `List<Action> onClose(int code, String reason)`, `void reset()`
  - accessors `String sessionId()`, `String resumeUrl()`, `Integer lastSequence()`, `boolean awaitingAck()`
  - sealed `GatewayProtocol.Action` with records `Send(String json)`, `ScheduleHeartbeat(long intervalMs)`, `ReconnectResume()`, `ReconnectFresh()`, `FatalStop(String reason)`, `Ready(String sessionId, String resumeUrl, List<String> guildIds)`, `Interaction(String json)`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/bot/GatewayProtocolTest.java`:

```java
package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;

/** Every judgement the gateway makes lives here, so every judgement is tested here. */
class GatewayProtocolTest {

    private static final String TOKEN = "tok";

    private static GatewayProtocol fresh() {
        return new GatewayProtocol(TOKEN);
    }

    private static String hello(long interval) {
        return "{\"op\":10,\"d\":{\"heartbeat_interval\":" + interval + "}}";
    }

    private static String ready(String session, String resumeUrl, String... guildIds) {
        StringBuilder guilds = new StringBuilder("[");
        for (int i = 0; i < guildIds.length; i++) {
            if (i > 0) guilds.append(',');
            guilds.append("{\"id\":\"").append(guildIds[i]).append("\",\"unavailable\":true}");
        }
        guilds.append(']');
        return "{\"op\":0,\"s\":1,\"t\":\"READY\",\"d\":{\"session_id\":\"" + session
            + "\",\"resume_gateway_url\":\"" + resumeUrl + "\",\"guilds\":" + guilds + "}}";
    }

    private static JsonObject sent(GatewayProtocol.Action action) {
        return JsonParser.parseString(((GatewayProtocol.Action.Send) action).json()).getAsJsonObject();
    }

    @Test
    void hello_schedules_the_heartbeat_and_identifies_with_no_intents() {
        List<GatewayProtocol.Action> out = fresh().onMessage(hello(41250));

        assertEquals(2, out.size());
        assertEquals(41250L, ((GatewayProtocol.Action.ScheduleHeartbeat) out.get(0)).intervalMs());

        JsonObject identify = sent(out.get(1));
        assertEquals(2, identify.get("op").getAsInt());
        assertEquals(TOKEN, identify.getAsJsonObject("d").get("token").getAsString());
        assertEquals(0, identify.getAsJsonObject("d").get("intents").getAsInt(),
            "we subscribe to no gateway events, so no privileged intent is ever needed");
    }

    @Test
    void hello_after_a_ready_resumes_instead_of_identifying() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://resume.example"));

        JsonObject resume = sent(p.onMessage(hello(41250)).get(1));
        assertEquals(6, resume.get("op").getAsInt());
        assertEquals("sess-1", resume.getAsJsonObject("d").get("session_id").getAsString());
        assertEquals(1, resume.getAsJsonObject("d").get("seq").getAsInt());
    }

    @Test
    void ready_reports_the_session_and_every_guild() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));

        List<GatewayProtocol.Action> out = p.onMessage(ready("sess-1", "wss://r", "111", "222"));

        GatewayProtocol.Action.Ready r = assertInstanceOf(GatewayProtocol.Action.Ready.class, out.get(0));
        assertEquals("sess-1", r.sessionId());
        assertEquals("wss://r", r.resumeUrl());
        assertEquals(List.of("111", "222"), r.guildIds());
    }

    @Test
    void an_interaction_dispatch_is_handed_over_verbatim() {
        GatewayProtocol p = fresh();

        List<GatewayProtocol.Action> out = p.onMessage(
            "{\"op\":0,\"s\":7,\"t\":\"INTERACTION_CREATE\",\"d\":{\"id\":\"42\",\"type\":2}}");

        GatewayProtocol.Action.Interaction i =
            assertInstanceOf(GatewayProtocol.Action.Interaction.class, out.get(0));
        JsonObject d = JsonParser.parseString(i.json()).getAsJsonObject();
        assertEquals("42", d.get("id").getAsString());
        assertEquals(7, p.lastSequence());
    }

    @Test
    void a_dispatch_we_do_not_care_about_produces_nothing_but_still_stores_the_sequence() {
        GatewayProtocol p = fresh();
        assertTrue(p.onMessage("{\"op\":0,\"s\":9,\"t\":\"TYPING_START\",\"d\":{}}").isEmpty());
        assertEquals(9, p.lastSequence());
    }

    @Test
    void an_ack_clears_the_outstanding_heartbeat() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onHeartbeatDue();
        assertTrue(p.awaitingAck());

        p.onMessage("{\"op\":11}");
        assertFalse(p.awaitingAck());
    }

    @Test
    void a_heartbeat_carries_the_last_sequence_and_null_before_the_first_one() {
        GatewayProtocol p = fresh();
        assertTrue(sent(p.onHeartbeatDue().get(0)).get("d").isJsonNull());

        p.onMessage("{\"op\":0,\"s\":4,\"t\":\"TYPING_START\",\"d\":{}}");
        p.onMessage("{\"op\":11}");
        assertEquals(4, sent(p.onHeartbeatDue().get(0)).get("d").getAsInt());
    }

    @Test
    void a_heartbeat_due_with_none_acked_means_the_connection_is_a_zombie() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onHeartbeatDue();

        List<GatewayProtocol.Action> out = p.onHeartbeatDue();

        assertInstanceOf(GatewayProtocol.Action.ReconnectResume.class, out.get(0));
    }

    @Test
    void the_server_can_ask_for_a_heartbeat_out_of_band() {
        assertEquals(1, sent(fresh().onMessage("{\"op\":1,\"d\":null}").get(0)).get("op").getAsInt());
    }

    @Test
    void op_seven_reconnects_and_keeps_the_session() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));

        assertInstanceOf(GatewayProtocol.Action.ReconnectResume.class,
            p.onMessage("{\"op\":7}").get(0));
        assertEquals("sess-1", p.sessionId());
    }

    @Test
    void invalid_session_resumable_keeps_the_session() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));

        assertInstanceOf(GatewayProtocol.Action.ReconnectResume.class,
            p.onMessage("{\"op\":9,\"d\":true}").get(0));
        assertEquals("sess-1", p.sessionId());
    }

    @Test
    void invalid_session_not_resumable_throws_the_session_away() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));

        assertInstanceOf(GatewayProtocol.Action.ReconnectFresh.class,
            p.onMessage("{\"op\":9,\"d\":false}").get(0));
        assertNull(p.sessionId());
        assertNull(p.lastSequence());
    }

    @Test
    void an_ordinary_close_reconnects() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));

        assertInstanceOf(GatewayProtocol.Action.ReconnectResume.class,
            p.onClose(1006, "abnormal").get(0));
    }

    @Test
    void a_close_before_any_session_reconnects_fresh() {
        assertInstanceOf(GatewayProtocol.Action.ReconnectFresh.class,
            fresh().onClose(1006, "abnormal").get(0));
    }

    @Test
    void the_fatal_close_codes_stop_for_good() {
        for (int code : new int[] {4004, 4010, 4011, 4012, 4013, 4014}) {
            GatewayProtocol p = fresh();
            p.onMessage(hello(41250));
            p.onMessage(ready("sess-1", "wss://r"));

            List<GatewayProtocol.Action> out = p.onClose(code, "nope");

            assertInstanceOf(GatewayProtocol.Action.FatalStop.class, out.get(0),
                "close code " + code + " must never be retried");
            assertTrue(((GatewayProtocol.Action.FatalStop) out.get(0)).reason().contains(String.valueOf(code)));
        }
    }

    @Test
    void a_malformed_frame_is_ignored_rather_than_dropping_the_connection() {
        assertTrue(fresh().onMessage("not json at all").isEmpty());
        assertTrue(fresh().onMessage("{\"no-op-field\":1}").isEmpty());
        assertTrue(fresh().onMessage("[]").isEmpty());
    }

    @Test
    void reset_forgets_everything() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));
        p.onHeartbeatDue();

        p.reset();

        assertNull(p.sessionId());
        assertNull(p.resumeUrl());
        assertNull(p.lastSequence());
        assertFalse(p.awaitingAck());
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*GatewayProtocolTest*"
```
Expected: compilation failure — `GatewayProtocol` does not exist.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/bot/GatewayProtocol.java`:

```java
package ru.smole.addon.bot;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The Discord gateway, as a function from an incoming frame to a list of things to do.
 *
 * <p>Every judgement lives here and nowhere else: {@link DiscordGateway} owns a socket
 * and a scheduler, and does only what this class returns. That split is the point —
 * IDENTIFY versus RESUME, zombie detection, which close codes are worth retrying, are
 * exactly the parts that are hard to get right and impossible to test through a real
 * socket, and here they are ordinary method calls on ordinary strings.
 *
 * <p>Not thread-safe. It is driven from the socket callback and from the heartbeat
 * task; {@link DiscordGateway} is what confines those to one place.
 */
public final class GatewayProtocol {

    /**
     * Close codes Discord will refuse for the same reason on every retry. Reconnecting
     * on these is not resilience, it is a hot loop against someone else's rate limiter.
     */
    private static final Set<Integer> FATAL_CLOSE_CODES = Set.of(4004, 4010, 4011, 4012, 4013, 4014);

    /** Fallback if HELLO somehow arrives without one; Discord's usual value. */
    private static final long DEFAULT_HEARTBEAT_MS = 41_250L;

    /** Something for the runner to do. */
    public sealed interface Action {
        /** Write this text frame to the socket. */
        record Send(String json) implements Action {}
        /** Start beating at this interval, replacing any existing schedule. */
        record ScheduleHeartbeat(long intervalMs) implements Action {}
        /** Drop the socket and reopen against {@link GatewayProtocol#resumeUrl()}. */
        record ReconnectResume() implements Action {}
        /** Drop the socket and reopen against the main gateway URL. */
        record ReconnectFresh() implements Action {}
        /** Stop. Do not reconnect. Tell the operator why. */
        record FatalStop(String reason) implements Action {}
        record Ready(String sessionId, String resumeUrl, List<String> guildIds) implements Action {}
        /** The {@code d} object of an INTERACTION_CREATE, verbatim. */
        record Interaction(String json) implements Action {}
    }

    private final String token;

    private String sessionId;
    private String resumeUrl;
    private Integer lastSequence;
    private boolean awaitingAck;

    public GatewayProtocol(String token) {
        this.token = token == null ? "" : token;
    }

    public List<Action> onMessage(String raw) {
        JsonObject msg = parseObject(raw);
        if (msg == null || !msg.has("op") || !msg.get("op").isJsonPrimitive()) return List.of();

        int op;
        try {
            op = msg.get("op").getAsInt();
        } catch (Exception e) {
            return List.of();
        }

        if (msg.has("s") && msg.get("s").isJsonPrimitive()) {
            try {
                lastSequence = msg.get("s").getAsInt();
            } catch (Exception ignored) {
                // A non-numeric sequence is not worth dropping the connection over.
            }
        }

        return switch (op) {
            case 0 -> onDispatch(msg);
            case 1 -> List.of(new Action.Send(heartbeatFrame()));
            case 7 -> List.of(new Action.ReconnectResume());
            case 9 -> onInvalidSession(msg);
            case 10 -> onHello(msg);
            case 11 -> {
                awaitingAck = false;
                yield List.of();
            }
            default -> List.of();
        };
    }

    /**
     * The heartbeat is due. If the previous one was never acknowledged the connection
     * is open but dead — Discord's own guidance — and the only cure is a new socket.
     */
    public List<Action> onHeartbeatDue() {
        if (awaitingAck) {
            awaitingAck = false;
            return List.of(new Action.ReconnectResume());
        }
        awaitingAck = true;
        return List.of(new Action.Send(heartbeatFrame()));
    }

    public List<Action> onClose(int code, String reason) {
        if (FATAL_CLOSE_CODES.contains(code)) {
            String tail = reason == null || reason.isBlank() ? "" : " — " + reason;
            return List.of(new Action.FatalStop("Discord closed the gateway with " + code + tail));
        }
        awaitingAck = false;
        return List.of(sessionId != null ? new Action.ReconnectResume() : new Action.ReconnectFresh());
    }

    public void reset() {
        sessionId = null;
        resumeUrl = null;
        lastSequence = null;
        awaitingAck = false;
    }

    public String sessionId() {
        return sessionId;
    }

    public String resumeUrl() {
        return resumeUrl;
    }

    public Integer lastSequence() {
        return lastSequence;
    }

    public boolean awaitingAck() {
        return awaitingAck;
    }

    private List<Action> onDispatch(JsonObject msg) {
        String type = string(msg, "t");
        JsonObject d = object(msg, "d");
        if (d == null) return List.of();

        if ("READY".equals(type)) {
            sessionId = emptyToNull(string(d, "session_id"));
            resumeUrl = emptyToNull(string(d, "resume_gateway_url"));
            List<String> guilds = new ArrayList<>();
            if (d.has("guilds") && d.get("guilds").isJsonArray()) {
                for (JsonElement g : d.getAsJsonArray("guilds")) {
                    if (!g.isJsonObject()) continue;
                    String id = string(g.getAsJsonObject(), "id");
                    if (!id.isEmpty()) guilds.add(id);
                }
            }
            return List.of(new Action.Ready(sessionId, resumeUrl, List.copyOf(guilds)));
        }

        if ("INTERACTION_CREATE".equals(type)) {
            return List.of(new Action.Interaction(d.toString()));
        }

        return List.of();
    }

    private List<Action> onInvalidSession(JsonObject msg) {
        boolean resumable = msg.has("d")
            && msg.get("d").isJsonPrimitive()
            && msg.get("d").getAsJsonPrimitive().isBoolean()
            && msg.get("d").getAsBoolean();

        if (resumable && sessionId != null) return List.of(new Action.ReconnectResume());

        sessionId = null;
        resumeUrl = null;
        lastSequence = null;
        return List.of(new Action.ReconnectFresh());
    }

    private List<Action> onHello(JsonObject msg) {
        long interval = DEFAULT_HEARTBEAT_MS;
        JsonObject d = object(msg, "d");
        if (d != null && d.has("heartbeat_interval") && d.get("heartbeat_interval").isJsonPrimitive()) {
            try {
                long parsed = d.get("heartbeat_interval").getAsLong();
                if (parsed > 0L) interval = parsed;
            } catch (Exception ignored) {
                // keep the default
            }
        }
        awaitingAck = false;
        return List.of(
            new Action.ScheduleHeartbeat(interval),
            new Action.Send(sessionId != null ? resumeFrame() : identifyFrame()));
    }

    private String identifyFrame() {
        JsonObject properties = new JsonObject();
        properties.addProperty("os", "java");
        properties.addProperty("browser", "smole-addon");
        properties.addProperty("device", "smole-addon");

        JsonObject d = new JsonObject();
        d.addProperty("token", token);
        // We subscribe to no gateway events. Interactions are delivered regardless of
        // intents, so this is what lets the app avoid the privileged MESSAGE_CONTENT
        // toggle entirely.
        d.addProperty("intents", 0);
        d.add("properties", properties);

        return frame(2, d);
    }

    private String resumeFrame() {
        JsonObject d = new JsonObject();
        d.addProperty("token", token);
        d.addProperty("session_id", sessionId);
        d.addProperty("seq", lastSequence == null ? 0 : lastSequence);
        return frame(6, d);
    }

    private String heartbeatFrame() {
        JsonObject o = new JsonObject();
        o.addProperty("op", 1);
        if (lastSequence == null) o.add("d", JsonNull.INSTANCE);
        else o.addProperty("d", lastSequence);
        return o.toString();
    }

    private static String frame(int op, JsonObject d) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        o.add("d", d);
        return o.toString();
    }

    private static JsonObject parseObject(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent.has(key) && parent.get(key).isJsonObject() ? parent.getAsJsonObject(key) : null;
    }

    private static String string(JsonObject parent, String key) {
        if (!parent.has(key) || !parent.get(key).isJsonPrimitive()) return "";
        try {
            return parent.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*GatewayProtocolTest*"
```
Expected: PASS, 17 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/GatewayProtocol.java \
        src/test/java/ru/smole/addon/bot/GatewayProtocolTest.java
git commit -m "feat(bot): gateway state machine as a pure function

IDENTIFY vs RESUME, zombie detection and the non-retryable close codes are the
parts that cannot be tested through a real socket, so none of them live near one."
```

---

### Task 4: `BotCommand` and `InteractionParser`

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/BotCommand.java`
- Create: `src/main/java/ru/smole/addon/bot/InteractionParser.java`
- Test: `src/test/java/ru/smole/addon/bot/InteractionParserTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `record BotCommand(String name, Map<String,String> options, String userId, String userName, String interactionId, String token)` with `option(String,String)`, `optionInt(String,int)`, `optionBool(String,boolean)`; `InteractionParser.parse(String json) -> BotCommand` (null when the payload is not an application-command interaction).

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/bot/InteractionParserTest.java`:

```java
package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class InteractionParserTest {

    private static final String GUILD_COMMAND = """
        {
          "id": "9001",
          "type": 2,
          "token": "int-token",
          "member": {"user": {"id": "123", "username": "slava"}},
          "data": {
            "name": "pause",
            "options": [{"name": "minutes", "type": 4, "value": 15}]
          }
        }
        """;

    private static final String DM_COMMAND = """
        {
          "id": "9002",
          "type": 2,
          "token": "int-token-2",
          "user": {"id": "456", "username": "someone"},
          "data": {"name": "status"}
        }
        """;

    @Test
    void a_guild_command_is_read_from_member_user() {
        BotCommand cmd = InteractionParser.parse(GUILD_COMMAND);

        assertNotNull(cmd);
        assertEquals("pause", cmd.name());
        assertEquals("123", cmd.userId());
        assertEquals("slava", cmd.userName());
        assertEquals("9001", cmd.interactionId());
        assertEquals("int-token", cmd.token());
        assertEquals(15, cmd.optionInt("minutes", 5));
    }

    @Test
    void a_dm_command_is_read_from_the_top_level_user() {
        BotCommand cmd = InteractionParser.parse(DM_COMMAND);

        assertNotNull(cmd);
        assertEquals("status", cmd.name());
        assertEquals("456", cmd.userId());
        assertTrue(cmd.options().isEmpty());
    }

    @Test
    void booleans_and_strings_survive_the_round_trip() {
        BotCommand cmd = InteractionParser.parse("""
            {"id":"1","type":2,"token":"t","user":{"id":"9","username":"u"},
             "data":{"name":"shot","options":[{"name":"inventory","type":5,"value":true}]}}
            """);

        assertNotNull(cmd);
        assertTrue(cmd.optionBool("inventory", false));
        assertEquals("true", cmd.option("inventory", ""));
    }

    @Test
    void a_missing_option_falls_back_without_throwing() {
        BotCommand cmd = InteractionParser.parse(DM_COMMAND);

        assertNotNull(cmd);
        assertEquals("fallback", cmd.option("nope", "fallback"));
        assertEquals(7, cmd.optionInt("nope", 7));
        assertTrue(cmd.optionBool("nope", true));
    }

    @Test
    void an_unparseable_option_value_falls_back_rather_than_throwing() {
        BotCommand cmd = InteractionParser.parse("""
            {"id":"1","type":2,"token":"t","user":{"id":"9","username":"u"},
             "data":{"name":"pause","options":[{"name":"minutes","type":3,"value":"soon"}]}}
            """);

        assertNotNull(cmd);
        assertEquals(5, cmd.optionInt("minutes", 5));
    }

    @Test
    void a_non_primitive_option_value_is_skipped() {
        BotCommand cmd = InteractionParser.parse("""
            {"id":"1","type":2,"token":"t","user":{"id":"9","username":"u"},
             "data":{"name":"miner","options":[{"name":"sub","type":1,"options":[]}]}}
            """);

        assertNotNull(cmd);
        assertTrue(cmd.options().isEmpty());
    }

    @Test
    void non_command_interactions_are_not_our_business() {
        // type 1 is PING, type 3 is a component click.
        assertNull(InteractionParser.parse("{\"id\":\"1\",\"type\":1}"));
        assertNull(InteractionParser.parse("{\"id\":\"1\",\"type\":3,\"data\":{\"name\":\"x\"}}"));
    }

    @Test
    void garbage_returns_null_instead_of_throwing() {
        assertNull(InteractionParser.parse("not json"));
        assertNull(InteractionParser.parse("[]"));
        assertNull(InteractionParser.parse(null));
        assertNull(InteractionParser.parse("{\"type\":2}"));
        assertNull(InteractionParser.parse("{\"type\":2,\"data\":{}}"));
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*InteractionParserTest*"
```
Expected: compilation failure — `BotCommand` and `InteractionParser` do not exist.

- [ ] **Step 3: Write the implementations**

Create `src/main/java/ru/smole/addon/bot/BotCommand.java`:

```java
package ru.smole.addon.bot;

import java.util.Locale;
import java.util.Map;

/**
 * One slash command, already separated from Discord's wire format.
 *
 * <p>Option values are kept as strings on purpose. Discord types them, but every
 * consumer here wants a string, an int or a boolean and has a sensible fallback for a
 * value that is missing or malformed — so a single stringly-typed map with three
 * total accessors beats a union type nobody would pattern-match on.
 */
public record BotCommand(
    String name,
    Map<String, String> options,
    String userId,
    String userName,
    String interactionId,
    String token
) {

    public BotCommand {
        name = name == null ? "" : name;
        options = options == null ? Map.of() : Map.copyOf(options);
        userId = userId == null ? "" : userId;
        userName = userName == null ? "" : userName;
        interactionId = interactionId == null ? "" : interactionId;
        token = token == null ? "" : token;
    }

    public String option(String key, String fallback) {
        String value = options.get(key);
        return value == null || value.isEmpty() ? fallback : value;
    }

    public int optionInt(String key, int fallback) {
        String value = options.get(key);
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public boolean optionBool(String key, boolean fallback) {
        String value = options.get(key);
        if (value == null) return fallback;
        String lower = value.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("true")) return true;
        if (lower.equals("false")) return false;
        return fallback;
    }
}
```

Create `src/main/java/ru/smole/addon/bot/InteractionParser.java`:

```java
package ru.smole.addon.bot;

import java.util.LinkedHashMap;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Turns an INTERACTION_CREATE payload into a {@link BotCommand}.
 *
 * <p>Returns null for anything that is not a chat-input command — pings, component
 * clicks, autocomplete — rather than throwing. This runs on the socket callback thread,
 * where an exception is invisible except as a command that silently never happened.
 */
public final class InteractionParser {

    /** Discord's InteractionType.APPLICATION_COMMAND. */
    private static final int APPLICATION_COMMAND = 2;

    private InteractionParser() {}

    public static BotCommand parse(String json) {
        JsonObject root = parseObject(json);
        if (root == null) return null;

        if (!root.has("type") || !root.get("type").isJsonPrimitive()) return null;
        try {
            if (root.get("type").getAsInt() != APPLICATION_COMMAND) return null;
        } catch (Exception e) {
            return null;
        }

        JsonObject data = object(root, "data");
        if (data == null) return null;

        String name = string(data, "name");
        if (name.isEmpty()) return null;

        Map<String, String> options = new LinkedHashMap<>();
        if (data.has("options") && data.get("options").isJsonArray()) {
            for (JsonElement element : data.getAsJsonArray("options")) {
                if (!element.isJsonObject()) continue;
                JsonObject option = element.getAsJsonObject();
                String key = string(option, "name");
                JsonElement value = option.get("value");
                // A sub-command carries nested options rather than a value; we register
                // no sub-commands, so anything non-primitive is not ours to read.
                if (key.isEmpty() || value == null || !value.isJsonPrimitive()) continue;
                options.put(key, value.getAsString());
            }
        }

        JsonObject user = null;
        JsonObject member = object(root, "member");
        if (member != null) user = object(member, "user");
        if (user == null) user = object(root, "user");

        return new BotCommand(
            name,
            options,
            user == null ? "" : string(user, "id"),
            user == null ? "" : string(user, "username"),
            string(root, "id"),
            string(root, "token"));
    }

    private static JsonObject parseObject(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent.has(key) && parent.get(key).isJsonObject() ? parent.getAsJsonObject(key) : null;
    }

    private static String string(JsonObject parent, String key) {
        if (!parent.has(key) || !parent.get(key).isJsonPrimitive()) return "";
        try {
            return parent.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*InteractionParserTest*"
```
Expected: PASS, 8 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/BotCommand.java \
        src/main/java/ru/smole/addon/bot/InteractionParser.java \
        src/test/java/ru/smole/addon/bot/InteractionParserTest.java
git commit -m "feat(bot): parse slash-command interactions"
```

---

### Task 5: `CommandAuthorizer`

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/CommandAuthorizer.java`
- Test: `src/test/java/ru/smole/addon/bot/CommandAuthorizerTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `new CommandAuthorizer(List<String> allowedIds)`, `boolean isAllowed(String userId)`, `boolean isEmpty()`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/bot/CommandAuthorizerTest.java`:

```java
package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A slash command is visible to everyone in the guild, and these commands hand over a
 * Minecraft account. The default therefore has to be "nobody", not "anybody".
 */
class CommandAuthorizerTest {

    @Test
    void an_empty_allowlist_denies_everyone() {
        CommandAuthorizer a = new CommandAuthorizer(List.of());
        assertTrue(a.isEmpty());
        assertFalse(a.isAllowed("123"));
        assertFalse(a.isAllowed(""));
    }

    @Test
    void a_listed_id_is_allowed() {
        assertTrue(new CommandAuthorizer(List.of("123")).isAllowed("123"));
    }

    @Test
    void an_unlisted_id_is_denied() {
        assertFalse(new CommandAuthorizer(List.of("123")).isAllowed("456"));
    }

    @Test
    void a_pasted_mention_matches_the_same_user() {
        CommandAuthorizer a = new CommandAuthorizer(List.of("<@123>"));
        assertTrue(a.isAllowed("123"));
    }

    @Test
    void a_pasted_nickname_mention_matches_too() {
        assertTrue(new CommandAuthorizer(List.of("<@!123>")).isAllowed("123"));
    }

    @Test
    void surrounding_whitespace_is_not_a_different_user() {
        assertTrue(new CommandAuthorizer(List.of("  123 ")).isAllowed("123"));
    }

    @Test
    void entries_that_carry_no_digits_are_dropped_rather_than_matching_everything() {
        CommandAuthorizer a = new CommandAuthorizer(Arrays.asList("", "   ", null, "<@>"));
        assertTrue(a.isEmpty());
        assertFalse(a.isAllowed("123"));
    }

    @Test
    void a_null_or_blank_caller_is_denied() {
        CommandAuthorizer a = new CommandAuthorizer(List.of("123"));
        assertFalse(a.isAllowed(null));
        assertFalse(a.isAllowed("   "));
    }

    @Test
    void a_null_list_denies_everyone() {
        assertTrue(new CommandAuthorizer(null).isEmpty());
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*CommandAuthorizerTest*"
```
Expected: compilation failure — `CommandAuthorizer` does not exist.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/bot/CommandAuthorizer.java`:

```java
package ru.smole.addon.bot;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Who is allowed to drive this client.
 *
 * <p>Ids are reduced to their digits before comparison, so the three things a person
 * actually pastes — {@code 123}, {@code <@123>}, {@code <@!123>}, with or without
 * spaces — all name the same user. An entry with no digits at all contributes nothing
 * rather than becoming a wildcard.
 *
 * <p><b>An empty allowlist denies everyone.</b> The alternative default would leave a
 * module that has a token but no list wide open to every member of the guild.
 */
public final class CommandAuthorizer {

    private final Set<String> allowed;

    public CommandAuthorizer(List<String> allowedIds) {
        Set<String> ids = new HashSet<>();
        if (allowedIds != null) {
            for (String raw : allowedIds) {
                String id = digitsOf(raw);
                if (!id.isEmpty()) ids.add(id);
            }
        }
        this.allowed = Set.copyOf(ids);
    }

    public boolean isAllowed(String userId) {
        if (allowed.isEmpty()) return false;
        String id = digitsOf(userId);
        return !id.isEmpty() && allowed.contains(id);
    }

    public boolean isEmpty() {
        return allowed.isEmpty();
    }

    private static String digitsOf(String raw) {
        if (raw == null) return "";
        StringBuilder digits = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') digits.append(c);
        }
        return digits.toString();
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*CommandAuthorizerTest*"
```
Expected: PASS, 9 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/CommandAuthorizer.java \
        src/test/java/ru/smole/addon/bot/CommandAuthorizerTest.java
git commit -m "feat(bot): user-id allowlist, empty means nobody"
```

---

### Task 6: `CommandCatalog` and `NearestName`

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/CommandCatalog.java`
- Create: `src/main/java/ru/smole/addon/bot/NearestName.java`
- Test: `src/test/java/ru/smole/addon/bot/CommandCatalogTest.java`
- Test: `src/test/java/ru/smole/addon/bot/NearestNameTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `CommandCatalog.json() -> String` (the array body for command registration) and the name constants `STATUS`, `MINER`, `PAUSE`, `SAY`, `DISCONNECT`, `RECONNECT`, `SHOT`, `MODULES`, `TOGGLE`; `NearestName.closest(String needle, Collection<String> candidates, int limit) -> List<String>`.

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/ru/smole/addon/bot/CommandCatalogTest.java`:

```java
package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;

/**
 * Discord validates the catalogue server-side and answers a violation with an opaque
 * HTTP 400 at registration time — which is to say, on the user's first launch, with the
 * bot silently having no commands. Asserting the rules here turns that into a test.
 */
class CommandCatalogTest {

    /** Discord's documented constraint on CHAT_INPUT command and option names. */
    private static final Pattern NAME = Pattern.compile("^[-_\\p{L}\\p{N}]{1,32}$");

    private static JsonArray catalog() {
        return JsonParser.parseString(CommandCatalog.json()).getAsJsonArray();
    }

    @Test
    void every_command_we_promised_is_registered() {
        List<String> names = new ArrayList<>();
        for (JsonElement e : catalog()) names.add(e.getAsJsonObject().get("name").getAsString());

        assertEquals(
            List.of("status", "miner", "pause", "say", "disconnect", "reconnect", "shot",
                "modules", "toggle"),
            names);
    }

    @Test
    void every_name_satisfies_discords_pattern_and_is_lowercase() {
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            String name = command.get("name").getAsString();
            assertTrue(NAME.matcher(name).matches(), "bad command name: " + name);
            assertEquals(name.toLowerCase(java.util.Locale.ROOT), name, "must be lowercase: " + name);

            for (JsonElement o : options(command)) {
                String option = o.getAsJsonObject().get("name").getAsString();
                assertTrue(NAME.matcher(option).matches(), "bad option name: " + option);
                assertEquals(option.toLowerCase(java.util.Locale.ROOT), option,
                    "must be lowercase: " + option);
            }
        }
    }

    @Test
    void every_description_is_within_one_to_a_hundred_characters() {
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            assertDescription(command);
            for (JsonElement o : options(command)) assertDescription(o.getAsJsonObject());
        }
    }

    @Test
    void required_options_come_before_optional_ones() {
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            boolean seenOptional = false;
            for (JsonElement o : options(command)) {
                boolean required = o.getAsJsonObject().has("required")
                    && o.getAsJsonObject().get("required").getAsBoolean();
                if (!required) seenOptional = true;
                else assertFalse(seenOptional,
                    "required option after an optional one in /" + command.get("name").getAsString());
            }
        }
    }

    @Test
    void every_command_is_a_chat_input_command() {
        for (JsonElement e : catalog()) {
            assertEquals(1, e.getAsJsonObject().get("type").getAsInt());
        }
    }

    @Test
    void pause_bounds_its_minutes_so_discord_rejects_nonsense_for_us() {
        JsonObject minutes = null;
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            if (!"pause".equals(command.get("name").getAsString())) continue;
            minutes = options(command).get(0).getAsJsonObject();
        }

        assertEquals("minutes", minutes.get("name").getAsString());
        assertEquals(4, minutes.get("type").getAsInt(), "INTEGER");
        assertEquals(1, minutes.get("min_value").getAsInt());
        assertEquals(240, minutes.get("max_value").getAsInt());
    }

    @Test
    void miner_offers_exactly_the_three_states_the_executor_understands() {
        JsonObject state = null;
        for (JsonElement e : catalog()) {
            JsonObject command = e.getAsJsonObject();
            if (!"miner".equals(command.get("name").getAsString())) continue;
            state = options(command).get(0).getAsJsonObject();
        }

        List<String> values = new ArrayList<>();
        for (JsonElement c : state.getAsJsonArray("choices")) {
            values.add(c.getAsJsonObject().get("value").getAsString());
        }
        assertEquals(List.of("start", "stop", "toggle"), values);
    }

    @Test
    void the_name_constants_match_the_registered_names() {
        assertEquals("status", CommandCatalog.STATUS);
        assertEquals("miner", CommandCatalog.MINER);
        assertEquals("pause", CommandCatalog.PAUSE);
        assertEquals("say", CommandCatalog.SAY);
        assertEquals("disconnect", CommandCatalog.DISCONNECT);
        assertEquals("reconnect", CommandCatalog.RECONNECT);
        assertEquals("shot", CommandCatalog.SHOT);
        assertEquals("modules", CommandCatalog.MODULES);
        assertEquals("toggle", CommandCatalog.TOGGLE);
    }

    private static JsonArray options(JsonObject command) {
        return command.has("options") ? command.getAsJsonArray("options") : new JsonArray();
    }

    private static void assertDescription(JsonObject o) {
        String description = o.get("description").getAsString();
        assertTrue(!description.isEmpty() && description.length() <= 100,
            "description out of range: " + description);
    }
}
```

Create `src/test/java/ru/smole/addon/bot/NearestNameTest.java`:

```java
package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class NearestNameTest {

    private static final List<String> MODULES =
        List.of("super-miner", "super-nuker", "auto-totem", "better-mine", "kill-aura");

    @Test
    void a_one_character_typo_still_finds_the_module() {
        assertEquals("super-miner", NearestName.closest("super-minor", MODULES, 3).get(0));
    }

    @Test
    void it_returns_at_most_the_requested_number() {
        assertTrue(NearestName.closest("super", MODULES, 3).size() <= 3);
    }

    @Test
    void an_exact_name_is_its_own_first_suggestion() {
        assertEquals("kill-aura", NearestName.closest("kill-aura", MODULES, 3).get(0));
    }

    @Test
    void case_does_not_matter() {
        assertEquals("auto-totem", NearestName.closest("AUTO-TOTEM", MODULES, 1).get(0));
    }

    @Test
    void nothing_remotely_similar_yields_nothing_rather_than_noise() {
        assertTrue(NearestName.closest("zzzzzzzzzzzzzzz", MODULES, 3).isEmpty());
    }

    @Test
    void empty_inputs_are_safe() {
        assertTrue(NearestName.closest("", MODULES, 3).isEmpty());
        assertTrue(NearestName.closest("x", List.of(), 3).isEmpty());
        assertTrue(NearestName.closest(null, MODULES, 3).isEmpty());
    }
}
```

- [ ] **Step 2: Run them to verify they fail**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*CommandCatalogTest*" --tests "*NearestNameTest*"
```
Expected: compilation failure — `CommandCatalog` and `NearestName` do not exist.

- [ ] **Step 3: Write the implementations**

Create `src/main/java/ru/smole/addon/bot/CommandCatalog.java`:

```java
package ru.smole.addon.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The slash commands this client offers, in the exact shape Discord's bulk-overwrite
 * endpoint expects.
 *
 * <p>Kept as data rather than scattered across the executor so the constraints Discord
 * enforces — the name pattern, description length, required options first — can be
 * asserted in a unit test instead of discovered as an HTTP 400 on someone's first run.
 */
public final class CommandCatalog {

    public static final String STATUS = "status";
    public static final String MINER = "miner";
    public static final String PAUSE = "pause";
    public static final String SAY = "say";
    public static final String DISCONNECT = "disconnect";
    public static final String RECONNECT = "reconnect";
    public static final String SHOT = "shot";
    public static final String MODULES = "modules";
    public static final String TOGGLE = "toggle";

    /** Discord ApplicationCommandType.CHAT_INPUT. */
    private static final int CHAT_INPUT = 1;

    /** Discord ApplicationCommandOptionType values. */
    private static final int STRING = 3;
    private static final int INTEGER = 4;
    private static final int BOOLEAN = 5;

    private CommandCatalog() {}

    /** The whole catalogue, ready to PUT. */
    public static String json() {
        JsonArray commands = new JsonArray();

        commands.add(command(STATUS, "Post the current status and a screenshot"));

        JsonObject miner = command(MINER, "Start or stop SuperMiner");
        JsonArray minerOptions = new JsonArray();
        JsonObject state = option(STRING, "state", "What to do with the miner", true);
        JsonArray choices = new JsonArray();
        choices.add(choice("Start", "start"));
        choices.add(choice("Stop", "stop"));
        choices.add(choice("Toggle", "toggle"));
        state.add("choices", choices);
        minerOptions.add(state);
        miner.add("options", minerOptions);
        commands.add(miner);

        JsonObject pause = command(PAUSE, "Stop SuperMiner and start it again after a while");
        JsonArray pauseOptions = new JsonArray();
        JsonObject minutes = option(INTEGER, "minutes", "How long to stay stopped", true);
        minutes.addProperty("min_value", 1);
        minutes.addProperty("max_value", 240);
        pauseOptions.add(minutes);
        pause.add("options", pauseOptions);
        commands.add(pause);

        commands.add(withOptions(command(SAY, "Send a chat message or a server command as the player"),
            option(STRING, "text", "What to send; a leading slash makes it a command", true)));

        commands.add(withOptions(command(DISCONNECT, "Leave the server"),
            option(STRING, "reason", "Shown on the disconnect screen", false)));

        commands.add(command(RECONNECT, "Rejoin the last server"));

        commands.add(withOptions(command(SHOT, "Take a screenshot now"),
            option(BOOLEAN, "inventory", "Also capture the inventory screen", false)));

        commands.add(withOptions(command(MODULES, "List Meteor modules and which are active"),
            option(STRING, "filter", "Only names containing this text", false)));

        commands.add(withOptions(command(TOGGLE, "Toggle any Meteor module by name"),
            option(STRING, "module", "The module's name, e.g. super-miner", true)));

        return commands.toString();
    }

    private static JsonObject command(String name, String description) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("description", description);
        o.addProperty("type", CHAT_INPUT);
        return o;
    }

    private static JsonObject withOptions(JsonObject command, JsonObject... options) {
        JsonArray array = new JsonArray();
        for (JsonObject option : options) array.add(option);
        command.add("options", array);
        return command;
    }

    private static JsonObject option(int type, String name, String description, boolean required) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("name", name);
        o.addProperty("description", description);
        o.addProperty("required", required);
        return o;
    }

    private static JsonObject choice(String name, String value) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("value", value);
        return o;
    }
}
```

Create `src/main/java/ru/smole/addon/bot/NearestName.java`:

```java
package ru.smole.addon.bot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * "Did you mean" for a mistyped module name.
 *
 * <p>Answering a typo with "not found" makes the user open the client to read the list —
 * which is the one thing they cannot do, since the reason they are using a bot is that
 * they are not at the keyboard.
 */
public final class NearestName {

    private NearestName() {}

    /**
     * @return up to {@code limit} candidates, closest first, dropping anything whose
     *         edit distance exceeds a third of the needle's length — beyond that a
     *         "suggestion" is just a random name.
     */
    public static List<String> closest(String needle, Collection<String> candidates, int limit) {
        if (needle == null || needle.isBlank() || candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        String target = needle.trim().toLowerCase(Locale.ROOT);
        int tolerance = Math.max(2, target.length() / 3);

        record Scored(String name, int distance) {}
        List<Scored> scored = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) continue;
            int distance = distance(target, candidate.toLowerCase(Locale.ROOT));
            if (distance <= tolerance) scored.add(new Scored(candidate, distance));
        }

        scored.sort(Comparator.comparingInt(Scored::distance).thenComparing(Scored::name));

        List<String> names = new ArrayList<>(Math.min(limit, scored.size()));
        for (int i = 0; i < scored.size() && i < limit; i++) names.add(scored.get(i).name());
        return List.copyOf(names);
    }

    /** Levenshtein distance, two rows rather than a full matrix. */
    static int distance(String a, String b) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) previous[j] = j;

        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int substitution = previous[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(substitution, Math.min(previous[j] + 1, current[j - 1] + 1));
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*CommandCatalogTest*" --tests "*NearestNameTest*"
```
Expected: PASS, 14 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/CommandCatalog.java \
        src/main/java/ru/smole/addon/bot/NearestName.java \
        src/test/java/ru/smole/addon/bot/CommandCatalogTest.java \
        src/test/java/ru/smole/addon/bot/NearestNameTest.java
git commit -m "feat(bot): slash-command catalogue and did-you-mean suggestions"
```

---

### Task 7: `AlertNotifier.postNow` — a command-driven post that no gate can swallow

A `/status` typed by hand must never be dropped by a rate-limit window or an unchecked box; those exist to pace *automatic* traffic. This adds one entry point that skips the dispatcher and reuses the whole capture-and-send path.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/notify/AlertNotifier.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/notify/AlertNotifierTest.java`

**Interfaces:**
- Consumes: `AlertNotifier`, `AlertDispatcher.Config`, `AlertDispatcher.Decision`, `NotifyEvent`, `AlertNotifier.ImageQuality` (Task 1).
- Produces: `AlertNotifier.postNow(NotifyEvent event, AlertDispatcher.Config cfg, ImageQuality quality, long nowMs)`.

- [ ] **Step 1: Read the existing test file**

Read `src/test/java/ru/smole/addon/feature/superminer/notify/AlertNotifierTest.java` in full before editing. It already has fakes for the transport, the screenshot source, the executor and the context; reuse them exactly rather than inventing new ones.

- [ ] **Step 2: Add the failing tests**

Append these to `AlertNotifierTest`, adapting the fake names to whatever that file already calls them:

```java
    @Test
    void post_now_ignores_the_rate_limit_window() {
        // Same kind twice inside its window: the second one must still be sent, because
        // the operator asked for it by hand and pacing is for automatic traffic only.
        AlertNotifier notifier = newNotifier();

        notifier.postNow(NotifyEvent.of(NotifyKind.STATUS, "a", ""), configWithEverything(), QUALITY, 0L);
        notifier.postNow(NotifyEvent.of(NotifyKind.STATUS, "b", ""), configWithEverything(), QUALITY, 1L);

        assertEquals(2, transport.posts.size());
    }

    @Test
    void post_now_ignores_the_enabled_set() {
        AlertNotifier notifier = newNotifier();
        AlertDispatcher.Config nothingEnabled = new AlertDispatcher.Config(
            URL, "", Severity.WARN, EnumSet.noneOf(NotifyKind.class), true, true, false, 0);

        notifier.postNow(NotifyEvent.of(NotifyKind.STATUS, "a", ""), nothingEnabled, QUALITY, 0L);

        assertEquals(1, transport.posts.size());
    }

    @Test
    void post_now_still_refuses_to_post_nowhere() {
        AlertNotifier notifier = newNotifier();
        AlertDispatcher.Config noUrl = new AlertDispatcher.Config(
            "", "", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, true, false, 0);

        notifier.postNow(NotifyEvent.of(NotifyKind.STATUS, "a", ""), noUrl, QUALITY, 0L);

        assertTrue(transport.posts.isEmpty());
    }

    @Test
    void post_now_never_pings() {
        // A hand-typed command already has the operator's attention.
        AlertNotifier notifier = newNotifier();
        AlertDispatcher.Config withMention = new AlertDispatcher.Config(
            URL, "<@1>", Severity.INFO, EnumSet.allOf(NotifyKind.class), true, true, false, 0);

        notifier.postNow(NotifyEvent.of(NotifyKind.DEATH, "a", ""), withMention, QUALITY, 0L);

        assertFalse(transport.posts.get(0).body().contains("<@1>"));
    }
```

Add whatever imports the file is missing (`java.util.EnumSet`, `Severity`, `NotifyKind`). If the existing file's helper for building a notifier is not called `newNotifier()`, or its config helper is not `configWithEverything()`, use the names that are actually there — do not add duplicates.

- [ ] **Step 3: Run them to verify they fail**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*AlertNotifierTest*"
```
Expected: compilation failure — `postNow` does not exist.

- [ ] **Step 4: Refactor `post` and add `postNow`**

In `AlertNotifier.java`, replace the body of `post` so the shared tail becomes `publish`, and add `postNow` beside it:

```java
    public synchronized void post(NotifyEvent event, AlertDispatcher.Config cfg,
                                  ImageQuality quality, long nowMs) {
        AlertDispatcher.Decision decision = dispatcher.decide(event, cfg, nowMs);
        if (!decision.send()) return;
        publish(event, decision, cfg, quality, nowMs);
    }

    /**
     * Post regardless of the rate-limit window and the enabled set.
     *
     * <p>For events the operator asked for by hand. Those gates exist to pace traffic
     * nobody requested; applying them to a typed {@code /status} would answer a direct
     * question with silence, which is the one failure this whole feature exists to
     * prevent. The blank-URL guard stays — there is nowhere to post to — and the
     * mention is dropped, because someone who just typed the command is already looking.
     */
    public synchronized void postNow(NotifyEvent event, AlertDispatcher.Config cfg,
                                     ImageQuality quality, long nowMs) {
        if (event == null || cfg == null) return;
        if (cfg.url() == null || cfg.url().isBlank()) return;

        AlertDispatcher.Decision decision = new AlertDispatcher.Decision(
            true, "", event.wantsScreenshot(),
            event.wantsScreenshot() && cfg.screenshotInventory(), false);
        publish(event, decision, cfg, quality, nowMs);
    }

    /** The path both entry points share once the verdict is known. */
    private void publish(NotifyEvent event, AlertDispatcher.Decision decision,
                         AlertDispatcher.Config cfg, ImageQuality quality, long nowMs) {
        List<String> chat = decision.withChatContext()
            ? context.chatContext(cfg.chatContextLines())
            : List.of();
        if (chat == null) chat = List.of();

        Pending pending = new Pending(event, decision, cfg, quality, nowMs,
            chat, context.footer(), context.isoTimestamp(nowMs));
        if (!decision.withScreenshot()) {
            dispatch(pending, null, null);
            return;
        }
        enqueue(pending);
        startNextCapture();
    }
```

Keep the existing javadoc on `post` — the paragraph explaining why it is `synchronized` and why ambient context is resolved on the caller's thread now applies to both entry points, so move that paragraph onto `publish` and leave `post` with a one-line summary.

- [ ] **Step 5: Run the whole notify suite to verify nothing regressed**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "ru.smole.addon.feature.superminer.notify.*"
```
Expected: PASS, all pre-existing tests plus the four new ones.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/notify/AlertNotifier.java \
        src/test/java/ru/smole/addon/feature/superminer/notify/AlertNotifierTest.java
git commit -m "feat(notify): postNow bypasses pacing for operator-requested events"
```

---

### Task 8: `DiscordEmbed` stops sending `username`

Bot messages ignore `username`; a webhook needed it. Sending it now is noise in every payload.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/notify/DiscordEmbed.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/notify/DiscordEmbedTest.java`

**Interfaces:**
- Consumes: `DiscordEmbed.discord(...)` (Task 1).
- Produces: same signature; a blank `botName` now omits the field entirely.

- [ ] **Step 1: Add the failing test**

Append to `DiscordEmbedTest`:

```java
    @Test
    void a_blank_bot_name_omits_the_username_field() {
        // Bot messages have no username to override — only a webhook did. Emitting an
        // empty one puts a field in every payload that means nothing.
        String json = DiscordEmbed.discord("", null,
            NotifyEvent.of(NotifyKind.STATUS, "t", "d"), List.of(), null, List.of(), null);

        assertFalse(json.contains("\"username\""));
        assertTrue(json.startsWith("{\"embeds\":"));
    }

    @Test
    void a_present_bot_name_is_still_emitted() {
        String json = DiscordEmbed.discord("SuperMiner", null,
            NotifyEvent.of(NotifyKind.STATUS, "t", "d"), List.of(), null, List.of(), null);

        assertTrue(json.contains("\"username\":\"SuperMiner\""));
    }
```

Existing assertions in that file that expect a leading `{"username":...` for a named bot stay valid; if any test passes `""` and expects the field, update it to the new behaviour.

- [ ] **Step 2: Run it to verify it fails**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "*DiscordEmbedTest*"
```
Expected: FAIL — the field is always written.

- [ ] **Step 3: Make the field conditional**

In `DiscordEmbed.discord`, replace the opening of the builder:

```java
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');

        // Only a webhook could override the display name. A bot posts as itself, so an
        // empty username is a field that says nothing in every single payload.
        if (botName != null && !botName.isBlank()) {
            sb.append("\"username\":\"").append(escape(botName)).append("\",");
        }

        if (mention != null && !mention.isBlank()) {
            sb.append("\"content\":\"").append(escape(mention)).append("\",");
        }

        sb.append("\"embeds\":[{\"title\":\"").append(escape(event.title()))
```

The old code appended `,"content"` and `,"embeds"` with leading commas; with the block above each optional part carries its own *trailing* comma instead, and `"embeds"` is always present, so the result is well-formed either way. Delete the now-unused `nullToEmpty(botName)` call if it leaves `nullToEmpty` unused elsewhere.

- [ ] **Step 4: Run the notify suite**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew test --tests "ru.smole.addon.feature.superminer.notify.*"
```
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/notify/DiscordEmbed.java \
        src/test/java/ru/smole/addon/feature/superminer/notify/DiscordEmbedTest.java
git commit -m "refactor(notify): omit username, which only a webhook could use"
```

---

### Task 9: `DiscordRest`

The one HTTP class. Deliberately thin and untested — everything it could get wrong is a string built elsewhere.

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/DiscordRest.java`

**Interfaces:**
- Consumes: `SmoleAddon.LOG`.
- Produces: `new DiscordRest(String token)`; `String applicationId()`; `boolean registerGuildCommands(String appId, String guildId, String commandsJson)`; `boolean registerGlobalCommands(String appId, String commandsJson)`; `void acknowledge(String interactionId, String interactionToken, boolean ephemeral)`; `void editOriginal(String appId, String interactionToken, String contentType, byte[] body)`; `void postToChannel(String channelId, String contentType, byte[] body)`; `static String channelEndpoint(String channelId)`.

- [ ] **Step 1: Write the class**

Create `src/main/java/ru/smole/addon/bot/DiscordRest.java`:

```java
package ru.smole.addon.bot;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ru.smole.addon.SmoleAddon;

/**
 * Every REST call the bot makes, over the JDK client.
 *
 * <p>Blocking by design — call it from a worker, never from the client tick. Swallows
 * everything: a failed HTTP call must degrade to a missing message, never to an
 * exception crossing into the game.
 *
 * <p>Written against the JDK client rather than Meteor's {@code Http} helper for the
 * same reason the notification transport was: {@code Http} offers no byte-array body
 * publisher, and an image upload needs one.
 */
public final class DiscordRest {

    public static final String API = "https://discord.com/api/v10";

    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    /** Never sleep longer than this on a 429, however long Discord asks for. */
    private static final long MAX_RETRY_SLEEP_MS = 10_000L;

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private final String token;

    public DiscordRest(String token) {
        this.token = token == null ? "" : token.trim();
    }

    public static String channelEndpoint(String channelId) {
        return API + "/channels/" + channelId + "/messages";
    }

    /**
     * The bot's own application id, or null if the token is not accepted.
     *
     * <p>Doubles as the token check: it runs once at connect time, on a worker, and
     * gives the operator a readable failure while they are still at the keyboard.
     */
    public String applicationId() {
        Response response = send("GET", API + "/users/@me", null, null);
        if (response == null || !response.ok()) return null;
        try {
            JsonObject me = JsonParser.parseString(response.body()).getAsJsonObject();
            return me.get("id").getAsString();
        } catch (Exception e) {
            SmoleAddon.LOG.debug("Discord bot: could not read the application id", e);
            return null;
        }
    }

    /** Guild commands appear at once; global ones can take up to an hour. */
    public boolean registerGuildCommands(String appId, String guildId, String commandsJson) {
        Response response = send("PUT",
            API + "/applications/" + appId + "/guilds/" + guildId + "/commands",
            "application/json", commandsJson.getBytes(StandardCharsets.UTF_8));
        return response != null && response.ok();
    }

    public boolean registerGlobalCommands(String appId, String commandsJson) {
        Response response = send("PUT", API + "/applications/" + appId + "/commands",
            "application/json", commandsJson.getBytes(StandardCharsets.UTF_8));
        return response != null && response.ok();
    }

    /**
     * Type 5 — "the bot is thinking". Discord discards an interaction that is not
     * acknowledged within three seconds, and a hop to the client thread has no bound,
     * so every command is deferred and edited afterwards.
     *
     * <p>Ephemerality is fixed here and cannot be changed by the later edit.
     */
    public void acknowledge(String interactionId, String interactionToken, boolean ephemeral) {
        JsonObject data = new JsonObject();
        if (ephemeral) data.addProperty("flags", 64);

        JsonObject body = new JsonObject();
        body.addProperty("type", 5);
        body.add("data", data);

        send("POST", API + "/interactions/" + interactionId + "/" + interactionToken + "/callback",
            "application/json", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    public void editOriginal(String appId, String interactionToken, String contentType, byte[] body) {
        send("PATCH", API + "/webhooks/" + appId + "/" + interactionToken + "/messages/@original",
            contentType, body);
    }

    public void postToChannel(String channelId, String contentType, byte[] body) {
        send("POST", channelEndpoint(channelId), contentType, body);
    }

    /** Post an already-built body to an already-built URL — what {@link BotTransport} needs. */
    public void postTo(String url, String contentType, byte[] body) {
        if (url == null || url.isBlank() || body == null || body.length == 0) return;
        send("POST", url, contentType, body);
    }

    private record Response(int status, String body) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private Response send(String method, String url, String contentType, byte[] body) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                HttpRequest.BodyPublisher publisher = body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body);

                HttpRequest.Builder request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(TIMEOUT)
                    .header("Authorization", "Bot " + token)
                    .header("User-Agent", "DiscordBot (smole-addon, 1.0)")
                    .method(method, publisher);
                if (contentType != null) request.header("Content-Type", contentType);

                HttpResponse<String> response =
                    client.send(request.build(), HttpResponse.BodyHandlers.ofString());

                if (response.statusCode() == 429 && attempt == 0) {
                    sleepAsAsked(response.body());
                    continue;
                }
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    SmoleAddon.LOG.debug("Discord bot: {} {} -> HTTP {} {}",
                        method, url, response.statusCode(), response.body());
                }
                return new Response(response.statusCode(), response.body());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (Exception e) {
                SmoleAddon.LOG.debug("Discord bot: {} {} failed", method, url, e);
                return null;
            }
        }
        return null;
    }

    /** Discord answers a 429 with the seconds to wait; honour it rather than hammering. */
    private static void sleepAsAsked(String body) {
        long millis = 1_000L;
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            if (o.has("retry_after")) {
                millis = (long) (o.get("retry_after").getAsDouble() * 1000.0);
            }
        } catch (Exception ignored) {
            // A 429 without a readable body still deserves the default pause.
        }
        try {
            Thread.sleep(Math.max(100L, Math.min(MAX_RETRY_SLEEP_MS, millis)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
```

- [ ] **Step 2: Verify it compiles**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew compileJava
```
Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/DiscordRest.java
git commit -m "feat(bot): Discord REST client with bot-token auth and 429 backoff"
```

---

### Task 10: `BotTransport`

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/BotTransport.java`

**Interfaces:**
- Consumes: `AlertNotifier.Transport` (Task 1), `DiscordRest` (Task 9).
- Produces: `new BotTransport(DiscordRest rest)` implementing `AlertNotifier.Transport`.

- [ ] **Step 1: Write the class**

Create `src/main/java/ru/smole/addon/bot/BotTransport.java`:

```java
package ru.smole.addon.bot;

import ru.smole.addon.feature.superminer.notify.AlertNotifier;

/**
 * Delivers notification bodies as the bot.
 *
 * <p>The whole of the webhook replacement. {@link AlertNotifier} already hands a URL to
 * an injected transport, so nothing in the notification package had to learn that the
 * destination is now a channel and the request now carries an Authorization header.
 */
public final class BotTransport implements AlertNotifier.Transport {

    private final DiscordRest rest;

    public BotTransport(DiscordRest rest) {
        this.rest = rest;
    }

    @Override
    public void post(String url, String contentType, byte[] body, long nowMs) {
        rest.postTo(url, contentType, body);
    }
}
```

- [ ] **Step 2: Verify it compiles**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew compileJava
```
Expected: BUILD SUCCESSFUL. `DiscordTransport` still exists and is still what `SuperMiner` uses; it is deleted in Task 14, when its last caller goes away in the same commit.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/BotTransport.java
git commit -m "feat(bot): notification transport that posts as the bot"
```

---

### Task 11: `DiscordGateway`

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/DiscordGateway.java`

**Interfaces:**
- Consumes: `GatewayProtocol` (Task 3), `FrameAccumulator` and `Backoff` (Task 2), `SmoleAddon.LOG`.
- Produces: `new DiscordGateway(String token, DiscordGateway.Listener listener)`; `void start()`; `void stop()`; interface `Listener { void onReady(List<String> guildIds); void onInteraction(String json); void onFatal(String reason); }`.

- [ ] **Step 1: Write the class**

Create `src/main/java/ru/smole/addon/bot/DiscordGateway.java`:

```java
package ru.smole.addon.bot;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import ru.smole.addon.SmoleAddon;

/**
 * Owns a socket, a scheduler and a backoff, and does exactly what
 * {@link GatewayProtocol} tells it to. No decision is taken here.
 *
 * <p><b>Single use.</b> {@link #stop()} shuts the scheduler down for good; the owning
 * module builds a new instance every time it is enabled. That is simpler than making a
 * restartable object out of one that only ever restarts on a module toggle.
 */
public final class DiscordGateway {

    public interface Listener {
        void onReady(List<String> guildIds);
        void onInteraction(String json);
        /** Terminal: the operator must fix something. Never followed by a reconnect. */
        void onFatal(String reason);
    }

    private static final String DEFAULT_URL = "wss://gateway.discord.gg/?v=10&encoding=json";
    private static final String RESUME_QUERY = "/?v=10&encoding=json";

    private final GatewayProtocol protocol;
    private final Listener listener;
    private final Backoff backoff = new Backoff(2_000L, 120_000L);

    private final ScheduledExecutorService scheduler =
        Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "smole-bot-gateway");
            thread.setDaemon(true);
            return thread;
        });

    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private final AtomicBoolean running = new AtomicBoolean();

    private volatile WebSocket socket;
    private volatile ScheduledFuture<?> heartbeat;

    public DiscordGateway(String token, Listener listener) {
        this.protocol = new GatewayProtocol(token);
        this.listener = listener;
    }

    public void start() {
        if (!running.compareAndSet(false, true)) return;
        connect(DEFAULT_URL);
    }

    public void stop() {
        running.set(false);
        cancelHeartbeat();
        WebSocket open = socket;
        socket = null;
        if (open != null) {
            try {
                open.abort();
            } catch (Exception ignored) {
                // Closing a socket that is already gone is not news.
            }
        }
        scheduler.shutdownNow();
    }

    private void connect(String url) {
        if (!running.get()) return;
        try {
            http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .buildAsync(URI.create(url), new Handler())
                .whenComplete((ws, error) -> {
                    if (error != null) {
                        SmoleAddon.LOG.debug("Discord gateway: connect to {} failed", url, error);
                        scheduleReconnect(DEFAULT_URL);
                    } else {
                        socket = ws;
                    }
                });
        } catch (Exception e) {
            SmoleAddon.LOG.debug("Discord gateway: could not start a connection", e);
            scheduleReconnect(DEFAULT_URL);
        }
    }

    private void scheduleReconnect(String url) {
        if (!running.get()) return;
        long delay = backoff.nextDelayMs();
        SmoleAddon.LOG.debug("Discord gateway: reconnecting to {} in {} ms", url, delay);
        try {
            scheduler.schedule(() -> connect(url), delay, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // The scheduler is shut down, which means stop() won the race. Nothing to do.
        }
    }

    private void apply(List<GatewayProtocol.Action> actions) {
        for (GatewayProtocol.Action action : actions) {
            if (action instanceof GatewayProtocol.Action.Send send) {
                WebSocket open = socket;
                if (open != null) open.sendText(send.json(), true);
            } else if (action instanceof GatewayProtocol.Action.ScheduleHeartbeat schedule) {
                startHeartbeat(schedule.intervalMs());
            } else if (action instanceof GatewayProtocol.Action.Ready ready) {
                backoff.reset();
                listener.onReady(ready.guildIds());
            } else if (action instanceof GatewayProtocol.Action.Interaction interaction) {
                listener.onInteraction(interaction.json());
            } else if (action instanceof GatewayProtocol.Action.ReconnectResume) {
                String url = protocol.resumeUrl();
                reopen(url == null ? DEFAULT_URL : url + RESUME_QUERY);
            } else if (action instanceof GatewayProtocol.Action.ReconnectFresh) {
                reopen(DEFAULT_URL);
            } else if (action instanceof GatewayProtocol.Action.FatalStop fatal) {
                running.set(false);
                cancelHeartbeat();
                listener.onFatal(fatal.reason());
            }
        }
    }

    private void reopen(String url) {
        cancelHeartbeat();
        WebSocket open = socket;
        socket = null;
        if (open != null) {
            try {
                open.abort();
            } catch (Exception ignored) {
                // Already gone.
            }
        }
        scheduleReconnect(url);
    }

    private void startHeartbeat(long intervalMs) {
        cancelHeartbeat();
        // Discord asks for jitter on the first beat so that a fleet of clients coming
        // back from an outage does not arrive in lockstep. Half an interval is enough.
        long first = Math.max(1L, intervalMs / 2L);
        try {
            heartbeat = scheduler.scheduleAtFixedRate(
                () -> apply(protocol.onHeartbeatDue()), first, intervalMs, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // Shut down mid-flight; stop() has already taken over.
        }
    }

    private void cancelHeartbeat() {
        ScheduledFuture<?> current = heartbeat;
        heartbeat = null;
        if (current != null) current.cancel(false);
    }

    /** All four callbacks are confined to the HTTP client's executor. */
    private final class Handler implements WebSocket.Listener {

        private final FrameAccumulator frames = new FrameAccumulator();

        @Override
        public void onOpen(WebSocket ws) {
            socket = ws;
            frames.reset();
            ws.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            ws.request(1);
            String message = frames.accept(data, last);
            if (message != null) {
                try {
                    apply(protocol.onMessage(message));
                } catch (Throwable t) {
                    SmoleAddon.LOG.debug("Discord gateway: handling a message failed", t);
                }
            }
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            SmoleAddon.LOG.debug("Discord gateway: closed {} {}", statusCode, reason);
            try {
                apply(protocol.onClose(statusCode, reason));
            } catch (Throwable t) {
                SmoleAddon.LOG.debug("Discord gateway: handling a close failed", t);
            }
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            SmoleAddon.LOG.debug("Discord gateway: socket error", error);
            reopen(DEFAULT_URL);
        }
    }
}
```

- [ ] **Step 2: Verify it compiles**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew compileJava
```
Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/DiscordGateway.java
git commit -m "feat(bot): gateway socket runner driven entirely by GatewayProtocol"
```

---

### Task 12: `CommandReply` and `CommandExecutor`

**Files:**
- Create: `src/main/java/ru/smole/addon/bot/CommandReply.java`
- Create: `src/main/java/ru/smole/addon/bot/CommandExecutor.java`

**Interfaces:**
- Consumes: `BotCommand` (Task 4), `CommandCatalog` name constants and `NearestName` (Task 6), Meteor's `Modules`/`Module`/`ChatUtils`, `SuperMiner`.
- Produces:
  - `record CommandReply(String content, boolean ephemeral)` with `CommandReply.text(String)` and `CommandReply.ephemeral(String)`
  - `new CommandExecutor(MinecraftClient mc, CommandExecutor.Host host)`, `CommandReply execute(BotCommand cmd)`
  - `interface CommandExecutor.Host { boolean postStatus(); boolean postSnapshot(boolean inventory); void schedulePause(int minutes); void cancelPause(); ServerInfo lastServer(); void scheduleReconnect(ServerInfo server); }`

- [ ] **Step 1: Write `CommandReply`**

Create `src/main/java/ru/smole/addon/bot/CommandReply.java`:

```java
package ru.smole.addon.bot;

/**
 * What to put in the edited interaction response.
 *
 * <p>The content is capped at 1900 characters. Discord refuses a message body over
 * 2000 with an HTTP 400, and a refused reply leaves the interaction stuck on
 * "thinking" forever — a truncated answer is strictly better than no answer.
 */
public record CommandReply(String content, boolean ephemeral) {

    private static final int LIMIT = 1900;

    public CommandReply {
        content = content == null || content.isBlank() ? "Done." : content;
        if (content.length() > LIMIT) content = content.substring(0, LIMIT) + "…";
    }

    public static CommandReply text(String content) {
        return new CommandReply(content, false);
    }

    public static CommandReply ephemeral(String content) {
        return new CommandReply(content, true);
    }
}
```

- [ ] **Step 2: Write `CommandExecutor`**

Create `src/main/java/ru/smole/addon/bot/CommandExecutor.java`:

```java
package ru.smole.addon.bot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.text.Text;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.SuperMiner;

/**
 * The only class in this package that knows Minecraft exists.
 *
 * <p><b>Client thread only.</b> Every method here reads or writes client state; the
 * caller is responsible for the {@code mc.execute} hop and for sending the reply back
 * off-thread afterwards.
 *
 * <p>Timers are not kept here. Anything that has to happen later — resuming after a
 * pause, reconnecting a moment after a disconnect — goes to {@link Host}, whose owner
 * has a scheduler that keeps running while the client sits at the main menu with no
 * world to tick.
 */
public final class CommandExecutor {

    /** What the executor needs from the module that owns it. */
    public interface Host {
        /** Publish the full status embed with a screenshot. False when not in game. */
        boolean postStatus();
        /** Publish a bare screenshot. False when not in game. */
        boolean postSnapshot(boolean inventory);
        /** Re-enable SuperMiner after N minutes, replacing any pending resume. */
        void schedulePause(int minutes);
        /** Drop a pending resume. */
        void cancelPause();
        /** The server we were last connected to, remembered across a disconnect. */
        ServerInfo lastServer();
        /** Connect to this server shortly, off the current tick. */
        void scheduleReconnect(ServerInfo server);
    }

    private static final int MIN_PAUSE_MINUTES = 1;
    private static final int MAX_PAUSE_MINUTES = 240;
    /** Leaves room for the "and N more" tail under Discord's 2000-character body limit. */
    private static final int LIST_BUDGET = 1800;

    private final MinecraftClient mc;
    private final Host host;

    public CommandExecutor(MinecraftClient mc, Host host) {
        this.mc = mc;
        this.host = host;
    }

    public CommandReply execute(BotCommand cmd) {
        try {
            return switch (cmd.name()) {
                case CommandCatalog.STATUS -> status();
                case CommandCatalog.MINER -> miner(cmd.option("state", "toggle"));
                case CommandCatalog.PAUSE -> pause(cmd.optionInt("minutes", 5));
                case CommandCatalog.SAY -> say(cmd.option("text", ""));
                case CommandCatalog.DISCONNECT -> disconnect(cmd.option("reason", ""));
                case CommandCatalog.RECONNECT -> reconnect();
                case CommandCatalog.SHOT -> shot(cmd.optionBool("inventory", false));
                case CommandCatalog.MODULES -> modules(cmd.option("filter", ""));
                case CommandCatalog.TOGGLE -> toggle(cmd.option("module", ""));
                default -> CommandReply.text("I do not know the command /" + cmd.name() + ".");
            };
        } catch (Throwable t) {
            // The reply is the only channel back to someone who is not at the keyboard;
            // an exception that reaches the caller leaves them staring at "thinking".
            SmoleAddon.LOG.debug("Bot command /{} failed", cmd.name(), t);
            return CommandReply.text("/" + cmd.name() + " failed: " + t);
        }
    }

    private CommandReply status() {
        SuperMiner miner = Modules.get().get(SuperMiner.class);
        String state = miner != null && miner.isActive() ? "running" : "stopped";
        if (!host.postStatus()) {
            return CommandReply.text("SuperMiner is " + state + ", but there is no world to look at.");
        }
        return CommandReply.text("SuperMiner is " + state + ". Status posted to the channel.");
    }

    private CommandReply miner(String state) {
        SuperMiner miner = Modules.get().get(SuperMiner.class);
        if (miner == null) return CommandReply.text("SuperMiner is not registered.");

        boolean wantActive = switch (state) {
            case "start" -> true;
            case "stop" -> false;
            default -> !miner.isActive();
        };

        // An explicit start or stop overrules a pause that is still counting down;
        // otherwise the timer would undo what was just asked for.
        host.cancelPause();

        if (wantActive == miner.isActive()) {
            return CommandReply.text("SuperMiner is already " + (wantActive ? "running" : "stopped") + ".");
        }
        miner.toggle();
        return CommandReply.text("SuperMiner " + (wantActive ? "started" : "stopped") + ".");
    }

    private CommandReply pause(int minutes) {
        SuperMiner miner = Modules.get().get(SuperMiner.class);
        if (miner == null) return CommandReply.text("SuperMiner is not registered.");

        int clamped = Math.max(MIN_PAUSE_MINUTES, Math.min(MAX_PAUSE_MINUTES, minutes));
        if (miner.isActive()) miner.toggle();
        host.schedulePause(clamped);
        return CommandReply.text("SuperMiner stopped. It will start again in " + clamped + " min.");
    }

    private CommandReply say(String text) {
        if (text.isBlank()) return CommandReply.text("Nothing to say.");
        if (mc.player == null || mc.getNetworkHandler() == null) {
            return CommandReply.text("Not in game.");
        }
        // Routes a leading slash to sendChatCommand and everything else to
        // sendChatMessage — the same split the client makes when you type it yourself.
        ChatUtils.sendPlayerMsg(text);
        return CommandReply.text("Sent: " + text);
    }

    private CommandReply disconnect(String reason) {
        if (mc.world == null || mc.getNetworkHandler() == null) {
            return CommandReply.text("Not in game.");
        }
        String shown = reason.isBlank() ? "Disconnected by bot" : reason;
        mc.getNetworkHandler().getConnection().disconnect(Text.literal(shown));
        return CommandReply.text("Left the server: " + shown);
    }

    private CommandReply reconnect() {
        ServerInfo target = mc.getCurrentServerEntry() != null
            ? mc.getCurrentServerEntry()
            : host.lastServer();
        if (target == null) return CommandReply.text("No server to reconnect to.");

        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().getConnection().disconnect(Text.literal("Reconnecting"));
        }
        // Not inline: connecting in the same tick as the disconnect races the client's
        // own teardown. The host waits a moment and hops back to the client thread.
        host.scheduleReconnect(target);
        return CommandReply.text("Reconnecting to " + target.address + "…");
    }

    private CommandReply shot(boolean inventory) {
        if (!host.postSnapshot(inventory)) return CommandReply.text("Not in game — nothing to capture.");
        return CommandReply.text(inventory
            ? "Screenshot and inventory posted to the channel."
            : "Screenshot posted to the channel.");
    }

    private CommandReply modules(String filter) {
        String needle = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);

        List<String> lines = new ArrayList<>();
        for (Module module : Modules.get().getAll()) {
            if (!needle.isEmpty() && !module.name.toLowerCase(Locale.ROOT).contains(needle)) continue;
            lines.add((module.isActive() ? "[on]  " : "[off] ") + module.name);
        }
        if (lines.isEmpty()) {
            return CommandReply.text(needle.isEmpty()
                ? "No modules are registered."
                : "No module name contains \"" + filter + "\".");
        }
        lines.sort(String::compareTo);
        return CommandReply.text("```\n" + capped(lines) + "\n```");
    }

    private CommandReply toggle(String name) {
        String wanted = name == null ? "" : name.trim();
        if (wanted.isEmpty()) return CommandReply.text("Which module?");

        Module module = Modules.get().get(wanted);
        if (module == null) {
            List<String> names = new ArrayList<>();
            for (Module candidate : Modules.get().getAll()) names.add(candidate.name);
            List<String> near = NearestName.closest(wanted, names, 3);
            return CommandReply.text(near.isEmpty()
                ? "There is no module called \"" + wanted + "\"."
                : "There is no module called \"" + wanted + "\". Did you mean "
                    + String.join(", ", near) + "?");
        }

        module.toggle();
        return CommandReply.text(module.name + " is now " + (module.isActive() ? "on" : "off") + ".");
    }

    private static String capped(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (String line : lines) {
            if (sb.length() + line.length() + 1 > LIST_BUDGET) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
            shown++;
        }
        // Never truncate silently: a list that quietly stops looks complete.
        if (shown < lines.size()) {
            sb.append("\n… and ").append(lines.size() - shown).append(" more");
        }
        return sb.toString();
    }
}
```

- [ ] **Step 3: Verify it compiles**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew compileJava
```
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/bot/CommandReply.java \
        src/main/java/ru/smole/addon/bot/CommandExecutor.java
git commit -m "feat(bot): execute slash commands against the game"
```

---

### Task 13: The `SmoleBot` module

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/SmoleBot.java`
- Modify: `src/main/java/ru/smole/addon/SmoleAddon.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (one new public method)

**Interfaces:**
- Consumes: everything from Tasks 2–12, plus `GameScreenshotSource`, `ScreenshotSource`, `AlertNotifier`, `AlertDispatcher`, `NotifyEvent`, `NotifyKind`, `Severity`, `NotifySettings.Quality` from the notify package.
- Produces, for `SuperMiner` (Task 14): `public ScreenshotSource screenshots()`, `public AlertNotifier.Transport transport()`, `public String channelEndpoint()` (blank until the bot is ready), `public AlertNotifier.ImageQuality imageQuality()`.
- Produces, for `SmoleBot` itself: `public List<NotifyEvent.Field> SuperMiner.statusFields()`.

- [ ] **Step 1: Write the module**

Create `src/main/java/ru/smole/addon/feature/SmoleBot.java`:

```java
package ru.smole.addon.feature;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonObject;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.bot.BotCommand;
import ru.smole.addon.bot.BotTransport;
import ru.smole.addon.bot.CommandAuthorizer;
import ru.smole.addon.bot.CommandCatalog;
import ru.smole.addon.bot.CommandExecutor;
import ru.smole.addon.bot.CommandReply;
import ru.smole.addon.bot.DiscordGateway;
import ru.smole.addon.bot.DiscordRest;
import ru.smole.addon.bot.InteractionParser;
import ru.smole.addon.feature.superminer.notify.AlertDispatcher;
import ru.smole.addon.feature.superminer.notify.AlertNotifier;
import ru.smole.addon.feature.superminer.notify.GameScreenshotSource;
import ru.smole.addon.feature.superminer.notify.NotifyEvent;
import ru.smole.addon.feature.superminer.notify.NotifyKind;
import ru.smole.addon.feature.superminer.notify.NotifySettings;
import ru.smole.addon.feature.superminer.notify.ScreenshotSource;
import ru.smole.addon.feature.superminer.notify.Severity;

/**
 * A Discord bot that both reports and obeys.
 *
 * <p><b>Why this is its own module and not a SuperMiner setting group.</b> Two of the
 * commands only make sense while SuperMiner is off — starting it, and reconnecting
 * after a kick that stopped it. A bot whose lifetime were the miner's could never serve
 * either, which is to say it could not be recovered remotely at all.
 *
 * <p>It also owns the screenshot source, for the same reason: the source advances one
 * step per client tick, and SuperMiner only ticks while it is enabled. Hanging it here
 * is what makes {@code /shot} work when the miner is stopped.
 */
public class SmoleBot extends Module {

    /** How long after a disconnect to attempt the reconnect, in milliseconds. */
    private static final long RECONNECT_DELAY_MS = 3_000L;
    /** Deadline the screenshot state machine gets to produce a frame. */
    private static final long SHOT_DEADLINE_MS = 4_000L;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<String> token = sgGeneral.add(new StringSetting.Builder()
        .name("bot-token")
        .description("Discord bot token. WARNING: stored in plain text in the Meteor config, and anyone who reads it can control this Minecraft account.")
        .defaultValue("")
        .build());

    private final Setting<String> channelId = sgGeneral.add(new StringSetting.Builder()
        .name("channel-id")
        .description("Numeric id of the channel notifications are posted to. Empty means nothing is reported, though commands still work.")
        .defaultValue("")
        .build());

    private final Setting<List<String>> allowedUsers = sgGeneral.add(new StringListSetting.Builder()
        .name("allowed-users")
        .description("Discord user ids allowed to run commands. EMPTY MEANS NOBODY — a slash command is visible to your whole server, so this list is the only thing between it and your account.")
        .defaultValue(List.of())
        .build());

    private final Setting<NotifySettings.Quality> quality = sgGeneral.add(
        new EnumSetting.Builder<NotifySettings.Quality>()
            .name("screenshot-quality")
            .description("Low 854px, Medium 1280px, High 1920px.")
            .defaultValue(NotifySettings.Quality.Medium)
            .build());

    // --- runtime, all null while the module is off ---

    private DiscordRest rest;
    private BotTransport botTransport;
    private DiscordGateway gateway;
    private GameScreenshotSource screenshotSource;
    private AlertNotifier commandNotifier;
    private CommandExecutor executor;
    private ScheduledExecutorService timers;

    private volatile String applicationId;
    private volatile boolean commandsRegistered;

    private ScheduledFuture<?> pendingResume;
    private volatile ServerInfo lastServer;

    public SmoleBot() {
        super(SmoleAddon.CATEGORY, "smole-bot",
            "A Discord bot that reports what the client is doing and takes commands back.");
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onActivate() {
        if (token.get().isBlank()) {
            ChatUtils.error("smole-bot: set bot-token first.");
            toggle();
            return;
        }

        applicationId = null;
        commandsRegistered = false;
        lastServer = null;

        screenshotSource = new GameScreenshotSource(mc, SHOT_DEADLINE_MS);
        rest = new DiscordRest(token.get());
        botTransport = new BotTransport(rest);
        commandNotifier = buildNotifier();
        executor = new CommandExecutor(mc, new HostImpl());
        timers = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "smole-bot-timers");
            thread.setDaemon(true);
            return thread;
        });

        // The token check runs off-thread: it is a network round trip, and it is what
        // turns a bad token into one readable line rather than a silent dead bot.
        MeteorExecutor.execute(() -> {
            String id = rest.applicationId();
            if (id == null) {
                mc.execute(() -> {
                    ChatUtils.error("smole-bot: Discord rejected the token.");
                    if (isActive()) toggle();
                });
                return;
            }
            applicationId = id;
            gateway = new DiscordGateway(token.get(), new GatewayListener());
            gateway.start();
        });
    }

    @Override
    public void onDeactivate() {
        if (gateway != null) gateway.stop();
        if (timers != null) timers.shutdownNow();
        gateway = null;
        timers = null;
        pendingResume = null;
        commandNotifier = null;
        executor = null;
        screenshotSource = null;
        botTransport = null;
        rest = null;
        applicationId = null;
        commandsRegistered = false;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (screenshotSource != null) screenshotSource.tick(System.currentTimeMillis());
        // Remembered while we still have it, so /reconnect works from the main menu.
        if (mc.getCurrentServerEntry() != null) lastServer = mc.getCurrentServerEntry();
    }

    // ------------------------------------------------------- what SuperMiner needs

    /** Shared so a single capture state machine serves both alerts and commands. */
    public ScreenshotSource screenshots() {
        return screenshotSource;
    }

    public AlertNotifier.Transport transport() {
        return botTransport;
    }

    /** Blank until there is somewhere to post; a blank URL makes the dispatcher drop. */
    public String channelEndpoint() {
        if (channelId.get().isBlank() || rest == null) return "";
        return DiscordRest.channelEndpoint(channelId.get().trim());
    }

    public AlertNotifier.ImageQuality imageQuality() {
        return quality.get().toImageQuality();
    }

    // ------------------------------------------------------------------- gateway

    private final class GatewayListener implements DiscordGateway.Listener {

        @Override
        public void onReady(List<String> guildIds) {
            if (commandsRegistered) return;
            commandsRegistered = true;
            MeteorExecutor.execute(() -> registerCommands(guildIds));
        }

        @Override
        public void onInteraction(String json) {
            handleInteraction(json);
        }

        @Override
        public void onFatal(String reason) {
            mc.execute(() -> {
                ChatUtils.error("smole-bot: %s", reason);
                if (isActive()) toggle();
            });
        }
    }

    private void registerCommands(List<String> guildIds) {
        String appId = applicationId;
        if (appId == null) return;

        String catalog = CommandCatalog.json();
        if (guildIds == null || guildIds.isEmpty()) {
            // Global registration propagates for up to an hour; say so rather than
            // leaving someone to wonder why nothing appeared.
            boolean ok = rest.registerGlobalCommands(appId, catalog);
            mc.execute(() -> ChatUtils.info(ok
                ? "smole-bot: commands registered globally — they can take up to an hour to appear."
                : "smole-bot: could not register commands."));
            return;
        }

        int registered = 0;
        for (String guildId : guildIds) {
            if (rest.registerGuildCommands(appId, guildId, catalog)) registered++;
        }
        int total = registered;
        mc.execute(() -> ChatUtils.info("smole-bot: connected, commands registered in %d server(s).", total));
    }

    // -------------------------------------------------------------- interactions

    private void handleInteraction(String json) {
        BotCommand cmd = InteractionParser.parse(json);
        if (cmd == null) return;

        boolean allowed = new CommandAuthorizer(allowedUsers.get()).isAllowed(cmd.userId());

        // One worker task, not two: the acknowledgement must reach Discord before the
        // edit does, and an executor with more than one thread gives no such ordering.
        MeteorExecutor.execute(() -> {
            rest.acknowledge(cmd.interactionId(), cmd.token(), !allowed);

            if (!allowed) {
                reply(cmd, CommandReply.ephemeral(
                    "You are not on this client's allowlist."));
                alertUnauthorised(cmd);
                return;
            }

            mc.execute(() -> {
                CommandExecutor current = executor;
                CommandReply result = current == null
                    ? CommandReply.text("The bot was switched off mid-command.")
                    : current.execute(cmd);
                MeteorExecutor.execute(() -> reply(cmd, result));
            });
        });
    }

    private void reply(BotCommand cmd, CommandReply result) {
        String appId = applicationId;
        DiscordRest current = rest;
        if (appId == null || current == null) return;

        // Ephemerality was fixed by the acknowledgement; the edit only carries content.
        JsonObject body = new JsonObject();
        body.addProperty("content", result.content());
        current.editOriginal(appId, cmd.token(), "application/json",
            body.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Somebody else reaching for these commands is itself worth knowing about. */
    private void alertUnauthorised(BotCommand cmd) {
        if (channelId.get().isBlank() || rest == null) return;
        JsonObject body = new JsonObject();
        body.addProperty("content", "Refused /" + cmd.name() + " from "
            + (cmd.userName().isEmpty() ? "unknown" : cmd.userName())
            + " (" + cmd.userId() + ") — not on the allowlist.");
        rest.postToChannel(channelId.get().trim(), "application/json",
            body.toString().getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------ command support

    private final class HostImpl implements CommandExecutor.Host {

        @Override
        public boolean postStatus() {
            if (mc.player == null) return false;
            SuperMiner miner = Modules.get().get(SuperMiner.class);
            NotifyEvent event = NotifyEvent.of(NotifyKind.STATUS, "Status on request",
                    String.format(Locale.ROOT, "%.1f HP · %.0f food",
                        mc.player.getHealth(),
                        (float) mc.player.getHungerManager().getFoodLevel()))
                .withFields(miner == null ? List.of() : miner.statusFields());
            return postNow(event, false);
        }

        @Override
        public boolean postSnapshot(boolean inventory) {
            if (mc.player == null) return false;
            return postNow(NotifyEvent.of(NotifyKind.STATUS, "Screenshot", ""), inventory);
        }

        @Override
        public void schedulePause(int minutes) {
            cancelPause();
            ScheduledExecutorService scheduler = timers;
            if (scheduler == null) return;
            try {
                pendingResume = scheduler.schedule(() -> mc.execute(() -> {
                    SuperMiner miner = Modules.get().get(SuperMiner.class);
                    if (miner != null && !miner.isActive()) miner.toggle();
                }), minutes, TimeUnit.MINUTES);
            } catch (Exception ignored) {
                // Shutting down; the module is going away anyway.
            }
        }

        @Override
        public void cancelPause() {
            ScheduledFuture<?> pending = pendingResume;
            pendingResume = null;
            if (pending != null) pending.cancel(false);
        }

        @Override
        public ServerInfo lastServer() {
            return lastServer;
        }

        @Override
        public void scheduleReconnect(ServerInfo server) {
            ScheduledExecutorService scheduler = timers;
            if (scheduler == null || server == null) return;
            try {
                scheduler.schedule(() -> mc.execute(() -> ConnectScreen.connect(
                        new TitleScreen(), mc, ServerAddress.parse(server.address), server, false, null)),
                    RECONNECT_DELAY_MS, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                // Shutting down.
            }
        }
    }

    private boolean postNow(NotifyEvent event, boolean inventory) {
        AlertNotifier notifier = commandNotifier;
        String url = channelEndpoint();
        if (notifier == null || url.isBlank()) return false;
        notifier.postNow(event, commandConfig(url, inventory), imageQuality(),
            System.currentTimeMillis());
        return true;
    }

    /**
     * The config for a command-driven post. {@code enabled} and the mention are
     * irrelevant — {@link AlertNotifier#postNow} consults neither — so this only has to
     * say where it goes and whether a frame comes with it.
     */
    private AlertDispatcher.Config commandConfig(String url, boolean inventory) {
        return new AlertDispatcher.Config(url, "", Severity.CRITICAL,
            EnumSet.allOf(NotifyKind.class), true, true, inventory, 0);
    }

    private AlertNotifier buildNotifier() {
        return new AlertNotifier(
            new AlertDispatcher(),
            screenshotSource,
            botTransport,
            new AlertNotifier.Context() {
                @Override
                public List<String> chatContext(int lines) {
                    // Command replies carry no chat context; SuperMiner's own notifier
                    // is what attaches it to alerts.
                    return List.of();
                }

                @Override
                public String footer() {
                    String server = mc.getCurrentServerEntry() != null
                        ? mc.getCurrentServerEntry().address : "singleplayer";
                    String who = mc.player != null ? mc.player.getGameProfile().name() : "?";
                    return server + " — " + who;
                }

                @Override
                public String isoTimestamp(long nowMs) {
                    return Instant.now().toString();
                }
            },
            MeteorExecutor::execute,
            () -> "smole" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
    }
}
```

- [ ] **Step 2: Register the module**

In `src/main/java/ru/smole/addon/SmoleAddon.java`, add one line to `onInitialize()` after the `OffhandRefill` line:

```java
        Modules.get().add(new OffhandRefill());
        Modules.get().add(new SmoleBot());
```

- [ ] **Step 3: Expose the status rows on `SuperMiner`**

`SmoleBot.HostImpl.postStatus` calls `miner.statusFields()`, which does not exist yet. Add it to `SuperMiner.java` beside the existing private `sessionFields(long)`:

```java
    /** The status rows, on this module's own monotonic clock. Public because the bot
     *  builds the same embed for a {@code /status} typed by hand. */
    public List<NotifyEvent.Field> statusFields() {
        return sessionFields(nowMs());
    }
```

Nothing else in `SuperMiner` changes in this task — the rewiring is Task 14.

- [ ] **Step 4: Verify it compiles**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew compileJava
```
Expected: BUILD SUCCESSFUL. `SuperMiner` still uses `DiscordTransport` and its own screenshot source at this point; that is intentional and is swapped in Task 14.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SmoleBot.java \
        src/main/java/ru/smole/addon/SmoleAddon.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(bot): SmoleBot module — gateway, commands, allowlist, screenshots

Its own module rather than a SuperMiner setting group: /miner start and
/reconnect have to work while the miner is off, which is exactly when a bot
living inside the miner would be dead."
```

---

### Task 14: Rewire `SuperMiner`, finish the build

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/notify/NotifySettings.java`
- Delete: `src/main/java/ru/smole/addon/feature/superminer/notify/DiscordTransport.java`
- Modify: `CLAUDE.md`

**Interfaces:**
- Consumes: `SmoleBot.screenshots()`, `SmoleBot.transport()`, `SmoleBot.channelEndpoint()`, `SmoleBot.imageQuality()` (Task 13); `AlertNotifier` (Task 7).
- Produces: nothing new. This task removes the last webhook-era code path.

- [ ] **Step 1: Drop the URL setting from `NotifySettings`**

In `NotifySettings.java`:

1. Delete the `url` field, its builder block in the constructor, and the `url()` accessor.
2. Change `config()` to take the destination as a parameter:

```java
    /** Resolve the settings into the dispatcher's view of them.
     *
     *  @param url where a message goes — supplied by the bot module, blank when it is
     *             not connected, which is what makes the dispatcher drop the message. */
    public AlertDispatcher.Config config(String url) {
        Set<NotifyKind> enabled = EnumSet.noneOf(NotifyKind.class);
        if (notifyFailsafe.get()) enabled.add(NotifyKind.FAILSAFE);
        if (notifyChat.get()) enabled.add(NotifyKind.CHAT_MENTION);
        if (notifyDisconnect.get()) enabled.add(NotifyKind.DISCONNECT);
        if (notifyDeath.get()) {
            enabled.add(NotifyKind.DEATH);
            enabled.add(NotifyKind.LOW_HEALTH);
        }
        if (notifyStuck.get()) enabled.add(NotifyKind.STUCK);
        if (notifySession.get()) {
            enabled.add(NotifyKind.SESSION_START);
            enabled.add(NotifyKind.SESSION_END);
        }
        if (notifyStatus.get()) enabled.add(NotifyKind.STATUS);

        return new AlertDispatcher.Config(
            url,
            mention.get(),
            mentionFrom.get(),
            enabled,
            screenshotStatus.get(),
            screenshotAlerts.get(),
            screenshotInventory.get(),
            chatContextLines.get());
    }
```

3. Remove every `visible()` predicate that tested `!url.get().isBlank()`. Where a predicate combined the URL with something else, keep only the other half. Concretely:
   - `mention`: delete the `.visible(...)` line entirely.
   - `mentionFrom`: `.visible(() -> !mention.get().isBlank())`
   - `notifyFailsafe`, `notifyChat`, `notifyDisconnect`, `notifyDeath`, `notifyStuck`, `notifySession`, `notifyStatus`, `chatContextLines`, `screenshotStatus`, `screenshotAlerts`: delete the `.visible(...)` line entirely.
   - `lowHealth`: `.visible(notifyDeath::get)`
   - `stuckMinutes`: `.visible(notifyStuck::get)`
   - `statusInterval`: `.visible(notifyStatus::get)`
   - `chatKeywords`: `.visible(notifyChat::get)`
   - `screenshotInventory` and `quality`: `.visible(() -> screenshotStatus.get() || screenshotAlerts.get())`

4. Update the class javadoc's first paragraph: the settings no longer hang off a URL, and the group is now "Notifications".

- [ ] **Step 2: Rewire `SuperMiner`**

In `SuperMiner.java`:

1. Delete the imports of `DiscordTransport` and `GameScreenshotSource`. Add `import meteordevelopment.meteorclient.systems.modules.Modules;` if it is not already there. Keep the `ScreenshotSource` import — the notifier is still built against it.
2. Delete the `notifyHttp` field and the `screenshotSource` field's assignment site; keep a field for the source only if the tick loop uses it (see step 4).
3. Replace `notifier()`, `notify(...)` and add `statusFields()`:

```java
    /** The source the notifier was built against, so a bot restart rebuilds it rather
     *  than keeping a capture machine nobody ticks any more. */
    private ScreenshotSource notifierSource;

    /**
     * Built on first use and rebuilt whenever the bot hands over a new screenshot
     * source. Everything network-facing now belongs to {@link SmoleBot}: it is the
     * module that stays enabled, so it is the only one that can own a socket and a
     * capture loop that must survive this module being toggled off.
     */
    private AlertNotifier notifier(SmoleBot bot) {
        ScreenshotSource source = bot.screenshots();
        if (notifier == null || notifierSource != source) {
            notifierSource = source;
            notifier = new AlertNotifier(
                new AlertDispatcher(),
                source,
                // Off the game thread: an HTTP round trip on the client thread would
                // stall the tick, and a stalled tick is its own tell.
                (url, contentType, body, nowMs) -> MeteorExecutor.execute(
                    () -> bot.transport().post(url, contentType, body, nowMs)),
                new AlertNotifier.Context() {
                    @Override
                    public List<String> chatContext(int lines) {
                        return chatWatch.lastLines(lines);
                    }

                    @Override
                    public String footer() {
                        String server = mc.getCurrentServerEntry() != null
                            ? mc.getCurrentServerEntry().address : "singleplayer";
                        String who = mc.player != null ? mc.player.getGameProfile().name() : "?";
                        return server + " — " + who;
                    }

                    @Override
                    public String isoTimestamp(long nowMs) {
                        // Deliberately ignores nowMs. SuperMiner.nowMs() is
                        // System.nanoTime()/1e6 — monotonic, with an origin that is
                        // arbitrary and NOT the epoch — so Instant.ofEpochMilli(nowMs)
                        // stamps every embed with a 1970 date. Everything else on that
                        // clock (rate-limit windows, the 429 backoff) only ever takes
                        // differences, which is exactly why they are correct and this
                        // is not. This is the one place that needs an absolute
                        // wall-clock; do not "consistency-fix" it back to nowMs.
                        return Instant.now().toString();
                    }
                },
                MeteorExecutor::execute,
                () -> "smole" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
        }
        return notifier;
    }

    /** The bot, if it is switched on and able to deliver. */
    private SmoleBot deliveringBot() {
        SmoleBot bot = Modules.get().get(SmoleBot.class);
        if (bot == null || !bot.isActive()) return null;
        if (bot.screenshots() == null || bot.transport() == null) return null;
        return bot;
    }

    /** Publish a fact. Everything about whether and how it is delivered is decided
     *  inside the notify package. */
    private void notify(NotifyEvent event) {
        SmoleBot bot = deliveringBot();
        if (bot == null) return;
        notifier(bot).post(event, notifySettings.config(bot.channelEndpoint()),
            bot.imageQuality(), nowMs());
    }
```

`statusFields()` was already added in Task 13; leave it as it is.

4. In the tick loop, delete `if (screenshotSource != null) screenshotSource.tick(notifyNow);` — the bot module ticks the source now. Delete the `screenshotSource` field if nothing else reads it.
5. In `pollNotifySources(long nowMs)`, replace the opening guard:

```java
    private void pollNotifySources(long nowMs) {
        if (deliveringBot() == null) return;
```

6. In `onActivate`, the block that reads `if (notifier != null) notifier.reset();` stays as-is.
7. Delete the now-unused `SHOT_DEADLINE_MS` constant if the bot module is the only remaining user.

- [ ] **Step 3: Delete the webhook transport**

Its last caller is gone as of Step 2, so it goes in the same commit:

```bash
git rm src/main/java/ru/smole/addon/feature/superminer/notify/DiscordTransport.java
```

It has no test of its own.

- [ ] **Step 4: Build everything**

```bash
JAVA_HOME=/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.11/Contents/Home \
  ./gradlew build
```
Expected: BUILD SUCCESSFUL, all tests green. Fix any compile error by following the interfaces listed in the tasks above — do not change a signature to make an error go away without checking which task defined it.

- [ ] **Step 5: Update CLAUDE.md**

Two edits:

1. In `### Layout`, add the bot package and the new module:

```
ru/smole/addon/
├── SmoleAddon.java              — MeteorAddon entrypoint + module registry
├── bot/                         — Discord control bot: gateway protocol, REST, slash commands
├── feature/                     — Meteor Module subclasses, one file per module
│   ├── SmoleBot.java            — the Discord bot module (owns the gateway + screenshot source)
│   ├── superminer/              — SuperMiner helpers: enums + pattern/ strategies
│   │   └── notify/              — alert vocabulary, dispatch, embed + screenshot assembly
```

2. Under `## Conventions`, add one bullet:

```markdown
- **Discord traffic goes through `SmoleBot`.** It owns the bot token, the gateway socket, the REST client and the screenshot source. `SuperMiner` publishes `NotifyEvent`s and gets its transport from the bot; nothing else should open a socket to Discord.
```

- [ ] **Step 6: Commit**

```bash
git add -A
git commit -m "feat(superminer): deliver notifications through the bot

SuperMiner keeps producing exactly the same events; the URL setting is gone and
the destination, transport and screenshot source now come from SmoleBot, which
is the module that stays enabled while the miner does not."
```

- [ ] **Step 7: Hand the verification checklist to the user**

The unit suite cannot reach the socket, the game or Discord. Report that the following needs one in-game session, and that **the settings rename resets the notification group** — the mention field has to be re-entered, and the old `webhook-url` no longer exists:

1. Create an application at `discord.com/developers`, add a bot, copy the token, invite it to your server with the `bot` and `applications.commands` scopes.
2. Enable `smole-bot`, paste the token and the channel id, leave `allowed-users` empty. Expect "commands registered in 1 server(s)" in the game chat.
3. Run `/status` from Discord — it must be refused, and the refusal must also appear in the channel.
4. Add your own Discord user id to `allowed-users`. `/status` must now answer and post a screenshot.
5. `/say hello` appears in game chat. `/say /help` runs the server command.
6. `/toggle super-nuker` flips it; `/toggle super-nukr` answers with a suggestion.
7. `/pause 1` stops the miner; it starts again by itself about a minute later.
8. `/disconnect` leaves the server; `/reconnect` returns from the main menu.
9. Paste a deliberately wrong token and re-enable: exactly one error line, and the module switches itself off — no reconnect loop.

---

## Self-Review

**Spec coverage.** Every section of `2026-07-27-discord-control-bot-design.md` maps to a task: the transport decision → Tasks 3 and 11; the component table → Tasks 2–13; all nine commands → Tasks 6 and 12; the allowlist and the ephemeral refusal plus channel alert → Tasks 5 and 13; the plaintext-token warning → the setting description in Task 13; the webhook migration including the deleted URL, the surviving `Config.url`, the deleted `DiscordTransport` and the `username` change → Tasks 8, 10 and 14; the package rename → Task 1; error handling → `GatewayProtocol` (Task 3), `DiscordGateway` (Task 11), `DiscordRest` (Task 9), `CommandExecutor` (Task 12) and `SmoleBot.onFatal` (Task 13); the six named test classes → Tasks 2–6; the verification list → Task 14 Step 6.

**Two places where the plan goes past the spec, deliberately.** The fatal close-code set is 4004/4010/4011/4012/4013/4014 rather than the three the spec named — the extra three fail for the same permanent reason, and retrying them is the loop the rule exists to prevent. And `NearestName` is a class with its own test rather than a private helper, because it is pure and the suggestion quality is worth asserting.

**Placeholder scan.** No TBDs, no "add error handling", no "similar to Task N". Every code step carries the code. Task 7 and Task 8 modify existing test files and say to reuse the fakes already there rather than reproducing a file that must be read first — that is a read instruction, not a placeholder.

**Type consistency.** `AlertNotifier.postNow` (Task 7) is called by `SmoleBot.postNow` (Task 13) with the same four parameters. `AlertDispatcher.Config` keeps all eight components; `NotifySettings.config(String)` (Task 14) and `SmoleBot.commandConfig` (Task 13) both build it positionally in that order. `CommandExecutor.Host`'s six methods (Task 12) are implemented one-for-one by `SmoleBot.HostImpl` (Task 13). `DiscordGateway.Listener`'s three methods (Task 11) are implemented by `SmoleBot.GatewayListener` (Task 13). `DiscordRest.postTo` (Task 9) is what `BotTransport.post` (Task 10) calls. `CommandCatalog`'s constants (Task 6) are the switch labels in `CommandExecutor.execute` (Task 12), and the catalogue's option names — `state`, `minutes`, `text`, `reason`, `inventory`, `filter`, `module` — are exactly the keys that executor reads.

**Every task compiles.** An earlier draft deleted `DiscordTransport` in Task 10 and added `SuperMiner.statusFields()` only in Task 14, which left Tasks 10-13 with a tree that did not build — and a reviewer is right to call a non-compiling commit Critical. The deletion moved to Task 14, where its last caller disappears in the same commit, and `statusFields()` moved to Task 13, where its first caller appears. Every task now ends green, and the commits stay one-thing-each.
