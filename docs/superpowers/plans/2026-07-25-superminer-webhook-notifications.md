# SuperMiner Webhook Notifications Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give SuperMiner a dedicated `Webhook` setting group that reports failsafe trips, a periodic status heartbeat with a screenshot, an optional inventory-GUI screenshot, chat mentions, disconnects, death/low health, stuck detection and session start/stop to a Discord webhook.

**Architecture:** A new `ru.smole.addon.feature.superminer.webhook` package. Everything that can be wrong — which events are enabled, rate limiting, mention thresholds, JSON assembly, multipart framing, image scaling — is pure and unit-tested with no Minecraft and no network. Everything that touches GL, the network or the game is a thin wrapper behind an interface. `SuperMiner` only publishes facts via `WebhookNotifier.post(NotifyEvent, long)`; it never learns what Discord or JPEG are.

**Tech Stack:** Java 17 target, Fabric 1.21.11 + yarn 1.21.11+build.5, Meteor 1.21.11-SNAPSHOT, JUnit 5, Lombok (events only). JDK `java.net.http.HttpClient` and `javax.imageio` — **no new Gradle dependency**.

**Spec:** `docs/superpowers/specs/2026-07-25-superminer-webhook-notifications-design.md`

## Global Constraints

- **Build and test with JDK 21.** The machine default is JDK 25, which breaks Lombok annotation processing. Every gradle command in this plan is prefixed accordingly:
  `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
- **Baseline: 279 tests, 0 failures.** The suite must be green at the end of every task. Task 3 deletes 6 superseded payload tests and Task 10 deletes 5 superseded rate-limit tests; every other task only adds. The final count is 359.
- **No new Gradle dependencies.** `build.gradle` is not modified by any task in this plan.
- **Tests mirror the main package** under `src/test/java/ru/smole/addon/feature/superminer/webhook/`, matching how `failsafe/` already does it.
- **No `Math.random()`, no `System.currentTimeMillis()`, and no `Instant.now()` inside pure classes.** Time arrives as a `long nowMs` parameter and randomness as an injected supplier, so tests are deterministic. This is the existing convention in `failsafe/`.
- **Nothing in this feature may throw into the game thread.** Every network and capture path swallows its exceptions and logs through `SmoleAddon.LOG`.
- **Never let a missing image cancel a message.** Every failure path in screenshot capture or encoding falls back to sending text.
- **Package declaration for all new main classes:** `package ru.smole.addon.feature.superminer.webhook;` (exceptions: Task 11's event and mixin).

---

### Task 1: Event vocabulary — `Severity`, `NotifyKind`, `NotifyEvent`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/Severity.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/NotifyKind.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/NotifyEvent.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/NotifyEventTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `enum Severity { INFO, WARN, CRITICAL }` with `int color()` and `boolean atLeast(Severity)`
  - `enum NotifyKind` with `String label()`, `Severity defaultSeverity()`, `long minIntervalMs()`
  - `record NotifyEvent(NotifyKind kind, Severity severity, String title, String description, List<NotifyEvent.Field> fields, boolean wantsScreenshot)` with `record Field(String name, String value, boolean inline)`, static factory `of(NotifyKind, String title, String description)`, and copy-withers `withSeverity(Severity)`, `withFields(List<Field>)`, `withoutScreenshot()`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/NotifyEventTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The vocabulary every other class in the package is phrased in. */
class NotifyEventTest {

    @Test
    void severity_is_ordered_so_the_mention_threshold_means_something() {
        assertTrue(Severity.CRITICAL.atLeast(Severity.WARN));
        assertTrue(Severity.WARN.atLeast(Severity.WARN));
        assertFalse(Severity.INFO.atLeast(Severity.WARN));
    }

    @Test
    void the_events_that_must_never_be_suppressed_have_no_rate_limit() {
        // A kick or a death is the one message the operator is waiting for. A
        // window on either would mean the second of two disconnects goes unseen.
        assertEquals(0L, NotifyKind.DISCONNECT.minIntervalMs());
        assertEquals(0L, NotifyKind.DEATH.minIntervalMs());
    }

    @Test
    void an_alarm_kind_outranks_a_routine_one_by_default() {
        assertEquals(Severity.CRITICAL, NotifyKind.DISCONNECT.defaultSeverity());
        assertEquals(Severity.INFO, NotifyKind.STATUS.defaultSeverity());
    }

    @Test
    void every_kind_has_a_usable_label() {
        for (NotifyKind k : NotifyKind.values()) {
            assertNotNull(k.label(), k.name());
            assertFalse(k.label().isBlank(), k.name());
            assertTrue(k.minIntervalMs() >= 0L, k.name());
        }
    }

    @Test
    void the_factory_takes_the_kinds_default_severity_and_wants_a_frame() {
        NotifyEvent e = NotifyEvent.of(NotifyKind.STUCK, "Stuck", "no blocks for 5 min");
        assertEquals(NotifyKind.STUCK, e.kind());
        assertEquals(Severity.WARN, e.severity());
        assertTrue(e.wantsScreenshot());
        assertEquals(List.of(), e.fields());
    }

    @Test
    void withers_copy_rather_than_mutate() {
        NotifyEvent base = NotifyEvent.of(NotifyKind.FAILSAFE, "t", "d");
        NotifyEvent raised = base.withSeverity(Severity.CRITICAL);
        assertNotSame(base, raised);
        assertEquals(Severity.WARN, base.severity());
        assertEquals(Severity.CRITICAL, raised.severity());
        assertTrue(base.withoutScreenshot().wantsScreenshot() == false);
        assertTrue(base.wantsScreenshot());
    }

    @Test
    void fields_are_defensively_copied_so_a_caller_cannot_mutate_a_sent_event() {
        List<NotifyEvent.Field> mutable = new ArrayList<>();
        mutable.add(new NotifyEvent.Field("a", "1", true));
        NotifyEvent e = NotifyEvent.of(NotifyKind.STATUS, "t", "d").withFields(mutable);
        mutable.clear();
        assertEquals(1, e.fields().size());
        assertThrows(UnsupportedOperationException.class,
            () -> e.fields().add(new NotifyEvent.Field("b", "2", false)));
    }

    @Test
    void nulls_collapse_to_empty_rather_than_blowing_up_later_in_the_json() {
        NotifyEvent e = new NotifyEvent(NotifyKind.STATUS, Severity.INFO, null, null, null, true);
        assertEquals("", e.title());
        assertEquals("", e.description());
        assertEquals(List.of(), e.fields());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*NotifyEventTest*"`
Expected: FAIL — compilation error, `Severity`/`NotifyKind`/`NotifyEvent` do not exist.

- [ ] **Step 3: Write minimal implementation**

Create `Severity.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

/**
 * How loud an event is. Ordered, because the only question anyone asks of it is
 * "does this clear the mention threshold" — a phone that buzzes for a heartbeat
 * trains its owner to ignore it, which is exactly the failure this ordering exists
 * to prevent.
 *
 * <p>The colour is the Discord embed stripe, so severity is legible at a glance
 * without reading the title.
 */
public enum Severity {

    /** Routine. Arrives silently. */
    INFO(0x3498DB),

    /** Something wants a look when convenient. */
    WARN(0xE67E22),

    /** The session is over or about to be. */
    CRITICAL(0xE74C3C);

    private final int color;

    Severity(int color) {
        this.color = color;
    }

    public int color() {
        return color;
    }

    /** @return true when this severity is at least as loud as {@code other}. */
    public boolean atLeast(Severity other) {
        return ordinal() >= other.ordinal();
    }
}
```

Create `NotifyKind.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

/**
 * What happened, and how often we are willing to say so.
 *
 * <p>The minimum interval is <em>per kind</em>, which is the whole point. A single
 * shared limit — what the pre-existing webhook had — means a heartbeat sent shortly
 * before a kick suppresses the kick, inverting the purpose of the rate limit at the
 * exact moment it matters. A window of {@code 0} means "never suppress": for a
 * disconnect or a death, the second occurrence is as important as the first.
 */
public enum NotifyKind {

    FAILSAFE      ("Failsafe tripped",   Severity.WARN,      60_000L),
    CHAT_MENTION  ("Mentioned in chat",  Severity.WARN,      30_000L),
    DISCONNECT    ("Disconnected",       Severity.CRITICAL,       0L),
    DEATH         ("Died",               Severity.CRITICAL,       0L),
    LOW_HEALTH    ("Low health",         Severity.WARN,      60_000L),
    STUCK         ("Not mining",         Severity.WARN,     300_000L),
    SESSION_START ("Session started",    Severity.INFO,           0L),
    SESSION_END   ("Session ended",      Severity.INFO,           0L),
    /** Paced by the module's own interval setting, so it needs no window of its own. */
    STATUS        ("Status",             Severity.INFO,           0L);

    private final String label;
    private final Severity defaultSeverity;
    private final long minIntervalMs;

    NotifyKind(String label, Severity defaultSeverity, long minIntervalMs) {
        this.label = label;
        this.defaultSeverity = defaultSeverity;
        this.minIntervalMs = minIntervalMs;
    }

    public String label() {
        return label;
    }

    public Severity defaultSeverity() {
        return defaultSeverity;
    }

    /** 0 means the kind is never rate-limited. */
    public long minIntervalMs() {
        return minIntervalMs;
    }
}
```

Create `NotifyEvent.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.List;

/**
 * One thing worth telling the operator about, in a form that carries no opinion on
 * how — or whether — it gets delivered. That decision belongs to
 * {@link WebhookDispatcher}; the producer's job is only to state what happened.
 *
 * <p>Immutable, with nulls collapsed at construction. A null slipping through to the
 * JSON builder would produce a body Discord silently drops, and a silently dropped
 * alert is worse than a malformed one — nothing tells you it happened.
 */
public record NotifyEvent(
    NotifyKind kind,
    Severity severity,
    String title,
    String description,
    List<Field> fields,
    boolean wantsScreenshot
) {

    /** One name/value row in the embed. */
    public record Field(String name, String value, boolean inline) {
        public Field {
            name = name == null ? "" : name;
            value = value == null ? "" : value;
        }
    }

    public NotifyEvent {
        title = title == null ? "" : title;
        description = description == null ? "" : description;
        fields = fields == null ? List.of() : List.copyOf(fields);
    }

    /** The usual entry point: the kind's default severity, and a frame is welcome. */
    public static NotifyEvent of(NotifyKind kind, String title, String description) {
        return new NotifyEvent(kind, kind.defaultSeverity(), title, description, List.of(), true);
    }

    public NotifyEvent withSeverity(Severity severity) {
        return new NotifyEvent(kind, severity, title, description, fields, wantsScreenshot);
    }

    public NotifyEvent withFields(List<Field> fields) {
        return new NotifyEvent(kind, severity, title, description, fields, wantsScreenshot);
    }

    public NotifyEvent withoutScreenshot() {
        return new NotifyEvent(kind, severity, title, description, fields, false);
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*NotifyEventTest*"`
Expected: PASS, 8 tests.

Then run the whole suite: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 287 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/ src/test/java/ru/smole/addon/feature/superminer/webhook/
git commit -m "feat(superminer): webhook event vocabulary — Severity, NotifyKind, NotifyEvent

Per-kind rate-limit windows live on NotifyKind so a heartbeat can never
suppress a kick, which is what a single shared limit did."
```

---

### Task 2: `WebhookDispatcher` — the only place decisions are made

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookDispatcher.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/WebhookDispatcherTest.java`

**Interfaces:**
- Consumes: `NotifyKind`, `NotifyEvent`, `Severity` from Task 1.
- Produces:
  - `record WebhookDispatcher.Config(String url, String mention, Severity mentionFrom, Set<NotifyKind> enabled, boolean screenshotStatus, boolean screenshotAlerts, boolean screenshotInventory, int chatContextLines)`
  - `record WebhookDispatcher.Decision(boolean send, String mention, boolean withScreenshot, boolean withInventory, boolean withChatContext)` with constant `Decision.DROP`
  - `Decision decide(NotifyEvent event, Config cfg, long nowMs)` and `void reset()`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/WebhookDispatcherTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.EnumSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every judgement the webhook makes lives here, so every judgement is tested here. */
class WebhookDispatcherTest {

    private static final String URL = "https://discord.com/api/webhooks/1/abc";

    private static WebhookDispatcher.Config cfg(Set<NotifyKind> enabled) {
        return new WebhookDispatcher.Config(
            URL, "<@1>", Severity.WARN, enabled, true, true, false, 10);
    }

    private static WebhookDispatcher.Config all() {
        return cfg(EnumSet.allOf(NotifyKind.class));
    }

    private static NotifyEvent event(NotifyKind kind) {
        return NotifyEvent.of(kind, kind.label(), "detail");
    }

    // === the gate ==========================================================

    @Test
    void an_empty_url_means_the_whole_section_is_off() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config c = new WebhookDispatcher.Config(
            "  ", "<@1>", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, true, false, 10);
        assertFalse(d.decide(event(NotifyKind.DISCONNECT), c, 0L).send());
    }

    @Test
    void a_disabled_kind_never_sends() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config c = cfg(EnumSet.of(NotifyKind.STATUS));
        assertFalse(d.decide(event(NotifyKind.DEATH), c, 0L).send());
        assertTrue(d.decide(event(NotifyKind.STATUS), c, 0L).send());
    }

    // === the rate limit, which is the reason this class exists ==============

    @Test
    void a_heartbeat_cannot_silence_an_alarm() {
        // The defect in the pre-existing implementation: one shared limit meant a
        // STATUS sent 40s before a kick swallowed the kick. Limits are per kind.
        WebhookDispatcher d = new WebhookDispatcher();
        assertTrue(d.decide(event(NotifyKind.STATUS), all(), 0L).send());
        assertTrue(d.decide(event(NotifyKind.DISCONNECT), all(), 40_000L).send());
    }

    @Test
    void a_flapping_detector_cannot_flood_its_own_channel() {
        WebhookDispatcher d = new WebhookDispatcher();
        int sent = 0;
        for (long t = 0; t < 60_000L; t += 1000L) {
            if (d.decide(event(NotifyKind.FAILSAFE), all(), t).send()) sent++;
        }
        assertEquals(1, sent, "FAILSAFE has a 60s window");
    }

    @Test
    void the_next_one_goes_out_once_the_window_has_passed() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertTrue(d.decide(event(NotifyKind.FAILSAFE), all(), 0L).send());
        assertFalse(d.decide(event(NotifyKind.FAILSAFE), all(), 59_999L).send());
        assertTrue(d.decide(event(NotifyKind.FAILSAFE), all(), 60_000L).send());
    }

    @Test
    void a_suppressed_event_does_not_push_the_window_forward() {
        // Otherwise a detector firing every tick would hold the gate shut forever.
        WebhookDispatcher d = new WebhookDispatcher();
        d.decide(event(NotifyKind.FAILSAFE), all(), 0L);
        for (long t = 1000L; t < 60_000L; t += 1000L) d.decide(event(NotifyKind.FAILSAFE), all(), t);
        assertTrue(d.decide(event(NotifyKind.FAILSAFE), all(), 60_000L).send());
    }

    @Test
    void a_zero_window_kind_is_never_suppressed() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertTrue(d.decide(event(NotifyKind.DEATH), all(), 0L).send());
        assertTrue(d.decide(event(NotifyKind.DEATH), all(), 1L).send());
    }

    @Test
    void reset_clears_the_limits_so_a_new_session_is_never_silenced() {
        WebhookDispatcher d = new WebhookDispatcher();
        d.decide(event(NotifyKind.FAILSAFE), all(), 0L);
        d.reset();
        assertTrue(d.decide(event(NotifyKind.FAILSAFE), all(), 1L).send());
    }

    // === the mention =======================================================

    @Test
    void a_ping_fires_only_at_or_above_the_threshold() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertEquals("<@1>", d.decide(event(NotifyKind.DISCONNECT), all(), 0L).mention());
        assertEquals("", d.decide(event(NotifyKind.STATUS), all(), 0L).mention());
    }

    @Test
    void an_empty_mention_string_means_no_ping_at_any_severity() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config c = new WebhookDispatcher.Config(
            URL, "", Severity.INFO, EnumSet.allOf(NotifyKind.class), true, true, false, 10);
        assertEquals("", d.decide(event(NotifyKind.DISCONNECT), c, 0L).mention());
    }

    // === screenshots and context ===========================================

    @Test
    void the_status_toggle_and_the_alert_toggle_are_independent() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config statusOnly = new WebhookDispatcher.Config(
            URL, "", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, false, false, 10);
        assertTrue(d.decide(event(NotifyKind.STATUS), statusOnly, 0L).withScreenshot());
        assertFalse(d.decide(event(NotifyKind.FAILSAFE), statusOnly, 0L).withScreenshot());
    }

    @Test
    void session_markers_never_carry_a_frame() {
        // They fire on toggle, when there is nothing yet to look at.
        WebhookDispatcher d = new WebhookDispatcher();
        assertFalse(d.decide(event(NotifyKind.SESSION_START), all(), 0L).withScreenshot());
        assertFalse(d.decide(event(NotifyKind.SESSION_END), all(), 0L).withScreenshot());
    }

    @Test
    void an_event_that_asked_for_no_frame_does_not_get_one() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertFalse(d.decide(event(NotifyKind.STATUS).withoutScreenshot(), all(), 0L).withScreenshot());
    }

    @Test
    void the_inventory_frame_requires_a_game_frame_first() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config invNoShots = new WebhookDispatcher.Config(
            URL, "", Severity.WARN, EnumSet.allOf(NotifyKind.class), false, false, true, 10);
        WebhookDispatcher.Decision decision = d.decide(event(NotifyKind.STATUS), invNoShots, 0L);
        assertFalse(decision.withScreenshot());
        assertFalse(decision.withInventory(), "no game frame means no inventory frame either");
    }

    @Test
    void chat_context_rides_along_with_alarms_but_not_with_routine_traffic() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertTrue(d.decide(event(NotifyKind.CHAT_MENTION), all(), 0L).withChatContext());
        assertFalse(d.decide(event(NotifyKind.STATUS), all(), 0L).withChatContext());
    }

    @Test
    void zero_context_lines_turns_context_off_entirely() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config noCtx = new WebhookDispatcher.Config(
            URL, "", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, true, false, 0);
        assertFalse(d.decide(event(NotifyKind.CHAT_MENTION), noCtx, 0L).withChatContext());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*WebhookDispatcherTest*"`
Expected: FAIL — `WebhookDispatcher` does not exist.

- [ ] **Step 3: Write minimal implementation**

Create `WebhookDispatcher.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * Decides whether a {@link NotifyEvent} goes out, whether it pings, and what rides
 * along with it. Nothing else in the package makes a judgement — the transport posts
 * what it is handed, and the payload builder formats what it is given.
 *
 * <p>Pure apart from the per-kind timestamps it remembers; time arrives as
 * {@code nowMs}. That is what makes the one property worth guaranteeing testable:
 * <b>a low-value message can never silence a high-value one.</b> The implementation
 * this replaces held a single shared limit, so a status heartbeat sent shortly before
 * a kick suppressed the kick — the rate limit defeating its own purpose at the only
 * moment anyone cared.
 */
public final class WebhookDispatcher {

    /** Everything the decision needs from the module's settings, resolved per post. */
    public record Config(
        String url,
        String mention,
        Severity mentionFrom,
        Set<NotifyKind> enabled,
        boolean screenshotStatus,
        boolean screenshotAlerts,
        boolean screenshotInventory,
        int chatContextLines
    ) {}

    /** The verdict. {@code mention} is "" when this one should arrive quietly. */
    public record Decision(
        boolean send,
        String mention,
        boolean withScreenshot,
        boolean withInventory,
        boolean withChatContext
    ) {
        public static final Decision DROP = new Decision(false, "", false, false, false);
    }

    private final Map<NotifyKind, Long> lastSent = new EnumMap<>(NotifyKind.class);

    public Decision decide(NotifyEvent event, Config cfg, long nowMs) {
        if (event == null || cfg == null) return Decision.DROP;
        if (cfg.url() == null || cfg.url().isBlank()) return Decision.DROP;

        NotifyKind kind = event.kind();
        if (cfg.enabled() == null || !cfg.enabled().contains(kind)) return Decision.DROP;

        // The window is only consulted, never advanced, by a suppressed event: a
        // detector firing every tick would otherwise hold its own gate shut forever.
        long window = kind.minIntervalMs();
        if (window > 0L) {
            Long last = lastSent.get(kind);
            if (last != null && nowMs - last < window) return Decision.DROP;
        }
        lastSent.put(kind, nowMs);

        boolean mentionable = cfg.mention() != null && !cfg.mention().isBlank()
            && cfg.mentionFrom() != null && event.severity().atLeast(cfg.mentionFrom());
        String mention = mentionable ? cfg.mention() : "";

        boolean screenshot = event.wantsScreenshot() && wantsFrame(kind, cfg);
        // An inventory frame without a game frame is a picture of a menu with no
        // context, and it costs the same GUI open. Gate it behind the game frame.
        boolean inventory = screenshot && cfg.screenshotInventory();

        boolean context = cfg.chatContextLines() > 0 && event.severity().atLeast(Severity.WARN);

        return new Decision(true, mention, screenshot, inventory, context);
    }

    private static boolean wantsFrame(NotifyKind kind, Config cfg) {
        return switch (kind) {
            case STATUS -> cfg.screenshotStatus();
            // Fired on toggle, when there is nothing yet worth looking at.
            case SESSION_START, SESSION_END -> false;
            default -> cfg.screenshotAlerts();
        };
    }

    /** Forget every window — call on module toggle, so a fresh session is never
     *  silenced by the tail of the previous one. */
    public void reset() {
        lastSent.clear();
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*WebhookDispatcherTest*"`
Expected: PASS, 16 tests.

Then: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 303 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookDispatcher.java src/test/java/ru/smole/addon/feature/superminer/webhook/WebhookDispatcherTest.java
git commit -m "feat(superminer): WebhookDispatcher — per-kind limits, mention threshold

Suppressed events no longer advance their own window, so a detector
firing every tick cannot hold its gate shut forever."
```

---

### Task 3: `WebhookPayload` — the embed JSON

**Files:**
- Modify (rewrite): `src/main/java/ru/smole/addon/feature/superminer/failsafe/WebhookPayload.java` → moves to `src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookPayload.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/WebhookPayloadTest.java`

**Interfaces:**
- Consumes: `NotifyEvent`, `Severity` from Task 1.
- Produces: `static String WebhookPayload.discord(String botName, String mention, NotifyEvent event, List<String> chatContext, String footer, List<String> attachmentNames, String isoTimestamp)` and package-private `static String escape(String)`.

**Note:** `git mv` the file so history follows it. The old `failsafe/WebhookPayload.java` must not remain — Task 9 removes the last caller.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/WebhookPayloadTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Body assembly and escaping — the half of the webhook that can be wrong without a
 * server being involved. A malformed body is dropped by Discord in silence, so a bug
 * here does not look like a bug; it looks like the alert never happening.
 */
class WebhookPayloadTest {

    private static NotifyEvent plain() {
        return NotifyEvent.of(NotifyKind.FAILSAFE, "Failsafe tripped", "forced rotation");
    }

    private static String build(NotifyEvent e, String mention, List<String> ctx,
                                List<String> attachments) {
        return WebhookPayload.discord("SuperMiner", mention, e, ctx,
            "hypixel.net — Steve", attachments, "2026-07-25T12:00:00.000Z");
    }

    @Test
    void the_minimum_body_has_the_expected_shape() {
        String json = build(plain(), null, List.of(), List.of());
        assertEquals(
            "{\"username\":\"SuperMiner\",\"embeds\":[{\"title\":\"Failsafe tripped\","
                + "\"description\":\"forced rotation\",\"color\":15106082,"
                + "\"timestamp\":\"2026-07-25T12:00:00.000Z\","
                + "\"footer\":{\"text\":\"hypixel.net — Steve\"}}]}",
            json);
    }

    @Test
    void the_stripe_colour_follows_severity() {
        assertTrue(build(plain().withSeverity(Severity.CRITICAL), null, List.of(), List.of())
            .contains("\"color\":15158332"));
        assertTrue(build(plain().withSeverity(Severity.INFO), null, List.of(), List.of())
            .contains("\"color\":3447003"));
    }

    @Test
    void a_mention_becomes_the_message_content() {
        assertTrue(build(plain(), "<@42>", List.of(), List.of()).contains("\"content\":\"<@42>\""));
    }

    @Test
    void a_blank_mention_is_omitted_entirely() {
        assertFalse(build(plain(), "  ", List.of(), List.of()).contains("content"));
        assertFalse(build(plain(), null, List.of(), List.of()).contains("content"));
    }

    @Test
    void fields_become_embed_rows_in_order() {
        NotifyEvent e = plain().withFields(List.of(
            new NotifyEvent.Field("Uptime", "42 min", true),
            new NotifyEvent.Field("Blocks", "5128", true)));
        String json = build(e, null, List.of(), List.of());
        assertTrue(json.contains("\"fields\":[{\"name\":\"Uptime\",\"value\":\"42 min\","
            + "\"inline\":true},{\"name\":\"Blocks\",\"value\":\"5128\",\"inline\":true}]"), json);
    }

    @Test
    void chat_context_arrives_as_its_own_fenced_field() {
        String json = build(plain(), null, List.of("<Steve> hi", "<Admin> stop"), List.of());
        assertTrue(json.contains("\"name\":\"Chat\""), json);
        assertTrue(json.contains("<Steve> hi\\n<Admin> stop"), json);
        assertTrue(json.contains("```"), json);
    }

    @Test
    void empty_chat_context_adds_no_field() {
        assertFalse(build(plain(), null, List.of(), List.of()).contains("\"name\":\"Chat\""));
    }

    @Test
    void the_first_attachment_is_embedded_and_the_rest_are_listed() {
        String json = build(plain(), null, List.of(), List.of("game.jpg", "inventory.jpg"));
        assertTrue(json.contains("\"image\":{\"url\":\"attachment://game.jpg\"}"), json);
        assertTrue(json.contains("\"attachments\":[{\"id\":0,\"filename\":\"game.jpg\"},"
            + "{\"id\":1,\"filename\":\"inventory.jpg\"}]"), json);
    }

    @Test
    void no_attachments_means_no_image_and_no_attachments_array() {
        String json = build(plain(), null, List.of(), List.of());
        assertFalse(json.contains("image"));
        assertFalse(json.contains("attachments"));
    }

    // === escaping ==========================================================

    @Test
    void quotes_and_backslashes_are_escaped_so_the_body_stays_valid_json() {
        NotifyEvent e = NotifyEvent.of(NotifyKind.STATUS, "he said \"hi\"", "C:\\path");
        String json = build(e, null, List.of(), List.of());
        assertTrue(json.contains("he said \\\"hi\\\""), json);
        assertTrue(json.contains("C:\\\\path"), json);
    }

    @Test
    void control_characters_are_escaped() {
        NotifyEvent e = NotifyEvent.of(NotifyKind.STATUS, "a\nb\tc", "d\u0001e");
        String json = build(e, null, List.of(), List.of());
        assertTrue(json.contains("a\\nb\\tc"), json);
        assertTrue(json.contains("d\\u0001e"), json);
    }

    @Test
    void nulls_do_not_blow_up_the_builder() {
        String json = WebhookPayload.discord(null, null,
            NotifyEvent.of(NotifyKind.STATUS, null, null), null, null, null, null);
        assertTrue(json.startsWith("{\"username\":\"\""), json);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*WebhookPayloadTest*"`
Expected: FAIL — `webhook.WebhookPayload` does not exist.

- [ ] **Step 3: Move the file, then write the implementation**

```bash
git mv src/main/java/ru/smole/addon/feature/superminer/failsafe/WebhookPayload.java \
       src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookPayload.java
```

Replace its contents entirely:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.List;
import java.util.Locale;

/**
 * Builds the Discord webhook JSON body. Kept separate from the sending so the part
 * that can be wrong — field assembly and string escaping — is unit-testable without
 * a network.
 *
 * <p>Hand-rolled rather than pulled from a JSON library because the shape is fixed
 * and the alternative is dragging a dependency into a class that must never fail at
 * an awkward moment. Escaping follows RFC 8259: the two mandatory escapes, the five
 * shorthand control escapes, and {@code \}{@code u00XX} for everything else below
 * 0x20.
 *
 * <p>When images are attached the body becomes the {@code payload_json} part of a
 * multipart request — see {@link MultipartBody}. Discord embeds hold one image, so
 * the first attachment is referenced by the embed and any further ones render
 * beneath it as ordinary attachments.
 */
public final class WebhookPayload {

    private WebhookPayload() {}

    /** How many chat lines can be inlined before Discord's 1024-char field cap bites. */
    private static final int CHAT_FIELD_LIMIT = 1000;

    /**
     * @param botName         the name the message is posted under
     * @param mention         pinged before the embed; null or blank for no ping
     * @param event           what happened
     * @param chatContext     recent chat lines, oldest first; empty for none
     * @param footer          small print under the embed, e.g. server and player
     * @param attachmentNames file names in the same order as the multipart parts
     * @param isoTimestamp    RFC 3339 timestamp for the embed
     * @return a JSON object body
     */
    public static String discord(String botName, String mention, NotifyEvent event,
                                 List<String> chatContext, String footer,
                                 List<String> attachmentNames, String isoTimestamp) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"username\":\"").append(escape(nullToEmpty(botName))).append('"');

        if (mention != null && !mention.isBlank()) {
            sb.append(",\"content\":\"").append(escape(mention)).append('"');
        }

        sb.append(",\"embeds\":[{\"title\":\"").append(escape(event.title()))
          .append("\",\"description\":\"").append(escape(event.description()))
          .append("\",\"color\":").append(event.severity().color());

        if (isoTimestamp != null && !isoTimestamp.isBlank()) {
            sb.append(",\"timestamp\":\"").append(escape(isoTimestamp)).append('"');
        }

        appendFields(sb, event.fields(), chatContext);

        if (footer != null && !footer.isBlank()) {
            sb.append(",\"footer\":{\"text\":\"").append(escape(footer)).append("\"}");
        }

        if (attachmentNames != null && !attachmentNames.isEmpty()) {
            sb.append(",\"image\":{\"url\":\"attachment://")
              .append(escape(attachmentNames.get(0))).append("\"}");
        }

        sb.append("}]");

        if (attachmentNames != null && !attachmentNames.isEmpty()) {
            sb.append(",\"attachments\":[");
            for (int i = 0; i < attachmentNames.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append("{\"id\":").append(i).append(",\"filename\":\"")
                  .append(escape(attachmentNames.get(i))).append("\"}");
            }
            sb.append(']');
        }

        return sb.append('}').toString();
    }

    private static void appendFields(StringBuilder sb, List<NotifyEvent.Field> fields,
                                     List<String> chatContext) {
        boolean hasChat = chatContext != null && !chatContext.isEmpty();
        if (fields.isEmpty() && !hasChat) return;

        sb.append(",\"fields\":[");
        boolean first = true;
        for (NotifyEvent.Field f : fields) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"name\":\"").append(escape(f.name()))
              .append("\",\"value\":\"").append(escape(f.value()))
              .append("\",\"inline\":").append(f.inline()).append('}');
        }
        if (hasChat) {
            if (!first) sb.append(',');
            // Fenced so server colour codes and stray markdown cannot reflow the
            // message into something unreadable on a phone.
            sb.append("{\"name\":\"Chat\",\"value\":\"")
              .append(escape("```\n" + joinCapped(chatContext) + "\n```"))
              .append("\",\"inline\":false}");
        }
        sb.append(']');
    }

    /** Keeps the newest lines when the block would overrun Discord's field cap. */
    private static String joinCapped(List<String> lines) {
        StringBuilder sb = new StringBuilder(CHAT_FIELD_LIMIT);
        for (int i = lines.size() - 1; i >= 0; i--) {
            String line = nullToEmpty(lines.get(i));
            if (sb.length() + line.length() + 1 > CHAT_FIELD_LIMIT) break;
            sb.insert(0, sb.length() == 0 ? line : line + "\n");
        }
        return sb.toString();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"'  -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.toString();
    }
}
```

Now fix the old caller so the build still compiles. In `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java`, add the import and keep behaviour identical for now (Task 12 deletes this block entirely):

```java
import ru.smole.addon.feature.superminer.webhook.NotifyEvent;
import ru.smole.addon.feature.superminer.webhook.NotifyKind;
import ru.smole.addon.feature.superminer.webhook.WebhookPayload;
```

and replace the send inside `commit()` (`SuperMinerFailsafe.java:324-328`) with:

```java
        if (cfg.webhookUrl() != null && !cfg.webhookUrl().isBlank()) {
            webhook.send(WebhookPayload.discord("SuperMiner", cfg.webhookMention(),
                NotifyEvent.of(NotifyKind.FAILSAFE, "Failsafe: " + type.label(),
                    "Reaction: " + cfg.reaction() + "\nPosition: " + where),
                java.util.List.of(), null, java.util.List.of(), null), nowMs);
        }
```

Delete the now-obsolete payload tests from `src/test/java/ru/smole/addon/feature/superminer/failsafe/WebhookTest.java` — remove the six methods above the `// === the rate limit ===` divider (`the_payload_has_the_expected_shape`, `a_mention_becomes_the_message_content`, `a_blank_mention_is_omitted_entirely`, `quotes_and_backslashes_are_escaped_so_the_body_stays_valid_json`, `control_characters_are_escaped`, `nulls_do_not_blow_up_the_builder`) and the now-unused `WebhookPayload` references. Keep the five rate-limit tests; Task 9 removes them along with the old notifier.

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*WebhookPayloadTest*"`
Expected: PASS, 12 tests.

Then: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 309 tests (303 + 12 new − 6 deleted).

- [ ] **Step 5: Commit**

```bash
git add -A src/main/java/ru/smole/addon/feature/superminer src/test/java/ru/smole/addon/feature/superminer
git commit -m "feat(superminer): WebhookPayload builds embeds with fields and attachments

Moves out of failsafe/ into webhook/. Chat context is fenced so server
colour codes cannot reflow the message on a phone, and capped to keep
inside Discord's 1024-char field limit by dropping oldest lines first."
```

---

### Task 4: `MultipartBody` — framing the image upload

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/MultipartBody.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/MultipartBodyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `record MultipartBody.Part(String fieldName, String fileName, String contentType, byte[] data)`
  - `static byte[] build(String boundary, String payloadJson, List<Part> parts)`
  - `static String contentType(String boundary)`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/MultipartBodyTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RFC 7578 framing. Discord answers a malformed body with a 400 and no explanation,
 * so the byte-exact assertion is the only thing standing between a subtle CRLF slip
 * and an alert that silently never arrives.
 */
class MultipartBodyTest {

    private static String asString(byte[] body) {
        return new String(body, StandardCharsets.UTF_8);
    }

    @Test
    void a_json_only_body_has_one_part_and_a_closing_delimiter() {
        byte[] body = MultipartBody.build("BOUND", "{\"a\":1}", List.of());
        assertEquals(
            "--BOUND\r\n"
                + "Content-Disposition: form-data; name=\"payload_json\"\r\n"
                + "Content-Type: application/json\r\n"
                + "\r\n"
                + "{\"a\":1}\r\n"
                + "--BOUND--\r\n",
            asString(body));
    }

    @Test
    void a_file_part_carries_its_filename_and_content_type() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
        byte[] body = MultipartBody.build("BOUND", "{}",
            List.of(new MultipartBody.Part("files[0]", "game.jpg", "image/jpeg", jpeg)));
        String s = asString(body);
        assertTrue(s.contains("Content-Disposition: form-data; name=\"files[0]\"; "
            + "filename=\"game.jpg\"\r\n"), s);
        assertTrue(s.contains("Content-Type: image/jpeg\r\n\r\n"), s);
        assertTrue(s.endsWith("\r\n--BOUND--\r\n"), s);
    }

    @Test
    void binary_payload_bytes_survive_unchanged() {
        // A UTF-8 round trip would corrupt these; the builder must work on bytes.
        byte[] raw = new byte[256];
        for (int i = 0; i < 256; i++) raw[i] = (byte) i;
        byte[] body = MultipartBody.build("B", "{}",
            List.of(new MultipartBody.Part("files[0]", "f.bin", "application/octet-stream", raw)));

        byte[] marker = "\r\n\r\n".getBytes(StandardCharsets.UTF_8);
        int start = indexOfLast(body, marker) + marker.length;
        byte[] extracted = new byte[256];
        System.arraycopy(body, start, extracted, 0, 256);
        assertArrayEquals(raw, extracted);
    }

    @Test
    void several_files_appear_in_the_order_given() {
        byte[] body = MultipartBody.build("B", "{}", List.of(
            new MultipartBody.Part("files[0]", "game.jpg", "image/jpeg", new byte[]{1}),
            new MultipartBody.Part("files[1]", "inventory.jpg", "image/jpeg", new byte[]{2})));
        String s = asString(body);
        assertTrue(s.indexOf("game.jpg") < s.indexOf("inventory.jpg"), s);
        assertEquals(3, countOccurrences(s, "--B\r\n") + countOccurrences(s, "--B--\r\n"));
    }

    @Test
    void the_content_type_header_carries_the_boundary() {
        assertEquals("multipart/form-data; boundary=XYZ", MultipartBody.contentType("XYZ"));
    }

    private static int indexOfLast(byte[] haystack, byte[] needle) {
        for (int i = haystack.length - needle.length; i >= 0; i--) {
            boolean hit = true;
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) { hit = false; break; }
            }
            if (hit) return i;
        }
        return -1;
    }

    private static int countOccurrences(String s, String sub) {
        int n = 0, i = 0;
        while ((i = s.indexOf(sub, i)) >= 0) { n++; i += sub.length(); }
        return n;
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*MultipartBodyTest*"`
Expected: FAIL — `MultipartBody` does not exist.

- [ ] **Step 3: Write minimal implementation**

Create `MultipartBody.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Assembles a {@code multipart/form-data} body (RFC 7578) carrying the JSON payload
 * plus any image attachments.
 *
 * <p>Written by hand for the same reason as {@link WebhookPayload}: Meteor's {@code Http}
 * helper offers only string, form and JSON bodies — there is no byte-array publisher —
 * and pulling in an HTTP library to send one POST is not a trade worth making.
 *
 * <p>The boundary is a parameter rather than generated inside, so the output is
 * deterministic and can be asserted byte-for-byte. Discord answers a malformed body
 * with a bare 400, which in practice looks exactly like the alert never happening.
 */
public final class MultipartBody {

    private MultipartBody() {}

    private static final byte[] CRLF = "\r\n".getBytes(StandardCharsets.UTF_8);

    /** One file part. {@code data} is written verbatim — never text-decoded. */
    public record Part(String fieldName, String fileName, String contentType, byte[] data) {}

    public static String contentType(String boundary) {
        return "multipart/form-data; boundary=" + boundary;
    }

    public static byte[] build(String boundary, String payloadJson, List<Part> parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);

        writeAscii(out, "--" + boundary);
        write(out, CRLF);
        writeAscii(out, "Content-Disposition: form-data; name=\"payload_json\"");
        write(out, CRLF);
        writeAscii(out, "Content-Type: application/json");
        write(out, CRLF);
        write(out, CRLF);
        write(out, payloadJson.getBytes(StandardCharsets.UTF_8));
        write(out, CRLF);

        if (parts != null) {
            for (Part p : parts) {
                writeAscii(out, "--" + boundary);
                write(out, CRLF);
                writeAscii(out, "Content-Disposition: form-data; name=\"" + p.fieldName()
                    + "\"; filename=\"" + p.fileName() + "\"");
                write(out, CRLF);
                writeAscii(out, "Content-Type: " + p.contentType());
                write(out, CRLF);
                write(out, CRLF);
                write(out, p.data());
                write(out, CRLF);
            }
        }

        writeAscii(out, "--" + boundary + "--");
        write(out, CRLF);
        return out.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        write(out, s.getBytes(StandardCharsets.UTF_8));
    }

    private static void write(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*MultipartBodyTest*"`
Expected: PASS, 5 tests.

Then: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 314 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/MultipartBody.java src/test/java/ru/smole/addon/feature/superminer/webhook/MultipartBodyTest.java
git commit -m "feat(superminer): MultipartBody for webhook image upload

Boundary is injected so the body is byte-assertable. Meteor's Http has no
byte-array publisher, hence hand-rolled framing over the JDK client."
```

---

### Task 5: `ChatWatch` — recent lines and "is this about me"

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/ChatWatch.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/ChatWatchTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `ChatWatch(int capacity)`, `void record(String line)`, `List<String> lastLines(int n)` (oldest first), `void clear()`, and `static boolean isAboutMe(String line, String selfName, List<String> keywords)`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/ChatWatchTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatWatchTest {

    // === the ring ==========================================================

    @Test
    void lines_come_back_oldest_first() {
        ChatWatch w = new ChatWatch(10);
        w.record("a");
        w.record("b");
        w.record("c");
        assertEquals(List.of("a", "b", "c"), w.lastLines(10));
    }

    @Test
    void the_ring_keeps_the_newest_lines_when_it_wraps() {
        ChatWatch w = new ChatWatch(3);
        for (String s : List.of("a", "b", "c", "d", "e")) w.record(s);
        assertEquals(List.of("c", "d", "e"), w.lastLines(10));
    }

    @Test
    void asking_for_fewer_lines_returns_the_newest_ones() {
        ChatWatch w = new ChatWatch(10);
        for (String s : List.of("a", "b", "c", "d")) w.record(s);
        assertEquals(List.of("c", "d"), w.lastLines(2));
    }

    @Test
    void asking_for_none_returns_none() {
        ChatWatch w = new ChatWatch(10);
        w.record("a");
        assertEquals(List.of(), w.lastLines(0));
    }

    @Test
    void blank_and_null_lines_are_not_recorded() {
        ChatWatch w = new ChatWatch(10);
        w.record(null);
        w.record("   ");
        assertEquals(List.of(), w.lastLines(10));
    }

    @Test
    void clear_empties_the_ring_so_a_new_session_starts_clean() {
        ChatWatch w = new ChatWatch(10);
        w.record("a");
        w.clear();
        assertEquals(List.of(), w.lastLines(10));
    }

    // === the trigger =======================================================

    @Test
    void my_own_name_anywhere_in_a_line_is_a_mention() {
        assertTrue(ChatWatch.isAboutMe("[Admin] hey Steve come here", "Steve", List.of()));
    }

    @Test
    void the_match_ignores_case_because_servers_do_not_agree_on_it() {
        assertTrue(ChatWatch.isAboutMe("hey STEVE", "Steve", List.of()));
        assertTrue(ChatWatch.isAboutMe("hey steve", "Steve", List.of()));
    }

    @Test
    void my_own_vanilla_chat_message_is_not_a_mention_of_me() {
        // Otherwise typing anything alerts the operator about themselves.
        assertFalse(ChatWatch.isAboutMe("<Steve> anyone here?", "Steve", List.of()));
    }

    @Test
    void someone_else_saying_my_name_still_counts() {
        assertTrue(ChatWatch.isAboutMe("<Admin> Steve, stop", "Steve", List.of()));
    }

    @Test
    void a_keyword_fires_even_when_my_name_is_absent() {
        assertTrue(ChatWatch.isAboutMe("You have been banned", "Steve",
            List.of("banned", "staff")));
    }

    @Test
    void keywords_ignore_case_too() {
        assertTrue(ChatWatch.isAboutMe("BANNED", "Steve", List.of("banned")));
    }

    @Test
    void an_unrelated_line_is_not_a_mention() {
        assertFalse(ChatWatch.isAboutMe("<Bob> selling diamonds", "Steve", List.of("banned")));
    }

    @Test
    void a_blank_self_name_does_not_match_everything() {
        // "".contains-style logic would make every line a mention.
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", "", List.of()));
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", null, List.of()));
    }

    @Test
    void blank_keywords_are_ignored_rather_than_matching_everything() {
        assertFalse(ChatWatch.isAboutMe("<Bob> hi", "Steve", List.of("", "   ")));
    }

    @Test
    void a_null_line_is_never_a_mention() {
        assertFalse(ChatWatch.isAboutMe(null, "Steve", List.of("x")));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*ChatWatchTest*"`
Expected: FAIL — `ChatWatch` does not exist.

- [ ] **Step 3: Write minimal implementation**

Create `ChatWatch.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A fixed ring of recent chat lines, plus the judgement of whether a line was aimed
 * at us.
 *
 * <p>The ring exists because a single line is rarely enough: "stop" means nothing
 * without the three lines before it. The size is bounded so an idle session cannot
 * grow it, and the newest lines win when it wraps — old chatter is the part you can
 * afford to lose.
 *
 * <p><b>Known limitation.</b> Our own outgoing message is rejected only in the vanilla
 * {@code <Name> text} form. A server using a custom format such as
 * {@code [VIP] Name: text} will read our own messages back as mentions. Detecting that
 * generally would mean parsing every server's chat layout; the honest fix, if it ever
 * matters, is to correlate against {@code SendMessageEvent} rather than guess here.
 */
public final class ChatWatch {

    private final String[] ring;
    private int next;
    private int size;

    public ChatWatch(int capacity) {
        this.ring = new String[Math.max(1, capacity)];
    }

    public void record(String line) {
        if (line == null || line.isBlank()) return;
        ring[next] = line;
        next = (next + 1) % ring.length;
        if (size < ring.length) size++;
    }

    /** @return up to {@code n} most recent lines, oldest first. */
    public List<String> lastLines(int n) {
        int want = Math.min(Math.max(0, n), size);
        List<String> out = new ArrayList<>(want);
        for (int i = size - want; i < size; i++) {
            out.add(ring[(next - size + i + ring.length * 2) % ring.length]);
        }
        return out;
    }

    public void clear() {
        java.util.Arrays.fill(ring, null);
        next = 0;
        size = 0;
    }

    /**
     * @param selfName our player name; blank disables name matching entirely rather
     *                 than matching every line
     * @param keywords extra triggers; blank entries are ignored for the same reason
     */
    public static boolean isAboutMe(String line, String selfName, List<String> keywords) {
        if (line == null || line.isBlank()) return false;
        String haystack = line.toLowerCase(Locale.ROOT);

        if (selfName != null && !selfName.isBlank()) {
            String self = selfName.toLowerCase(Locale.ROOT);
            // The vanilla speaker tag: this line is ours, not about us.
            if (!haystack.contains("<" + self + ">") && haystack.contains(self)) return true;
        }

        if (keywords != null) {
            for (String k : keywords) {
                if (k == null || k.isBlank()) continue;
                if (haystack.contains(k.toLowerCase(Locale.ROOT))) return true;
            }
        }
        return false;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*ChatWatchTest*"`
Expected: PASS, 16 tests.

Then: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 330 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/ChatWatch.java src/test/java/ru/smole/addon/feature/superminer/webhook/ChatWatchTest.java
git commit -m "feat(superminer): ChatWatch — recent-line ring and mention matching

Rejects our own vanilla <Name> messages so typing does not alert the
operator about themselves. Custom server formats are a documented gap."
```

---

### Task 6: `SessionStats` and `HealthWatch` — session state

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/SessionStats.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/HealthWatch.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/SessionStatsTest.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/HealthWatchTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `SessionStats`: `void start(long nowMs)`, `void recordBreak(long nowMs)`, `void recordPosition(double x, double y, double z)`, `long uptimeMs(long nowMs)`, `int blocksBroken()`, `double bps(long nowMs)`, `boolean stuckNow(long nowMs, long thresholdMs)`, `double lastX()`, `double lastY()`, `double lastZ()`
  - `HealthWatch`: `enum HealthWatch.Event { NONE, LOW_HEALTH, DEATH }`, `Event poll(float health, double threshold, double hysteresis)`, `void reset()`

- [ ] **Step 1: Write the failing tests**

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/SessionStatsTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionStatsTest {

    @Test
    void uptime_counts_from_the_start() {
        SessionStats s = new SessionStats();
        s.start(1_000L);
        assertEquals(59_000L, s.uptimeMs(60_000L));
    }

    @Test
    void bps_is_blocks_over_elapsed_seconds() {
        SessionStats s = new SessionStats();
        s.start(0L);
        for (int i = 0; i < 200; i++) s.recordBreak(1_000L);
        assertEquals(20.0, s.bps(10_000L), 0.001);
        assertEquals(200, s.blocksBroken());
    }

    @Test
    void bps_is_zero_before_any_time_has_passed_rather_than_infinite() {
        SessionStats s = new SessionStats();
        s.start(5_000L);
        s.recordBreak(5_000L);
        assertEquals(0.0, s.bps(5_000L), 0.001);
    }

    @Test
    void start_resets_the_counters_so_sessions_do_not_accumulate() {
        SessionStats s = new SessionStats();
        s.start(0L);
        s.recordBreak(1_000L);
        s.start(10_000L);
        assertEquals(0, s.blocksBroken());
        assertEquals(0L, s.uptimeMs(10_000L));
    }

    // === the stuck detector ================================================

    @Test
    void stuck_fires_once_the_threshold_passes_with_no_breaks() {
        SessionStats s = new SessionStats();
        s.start(0L);
        assertFalse(s.stuckNow(299_999L, 300_000L));
        assertTrue(s.stuckNow(300_000L, 300_000L));
    }

    @Test
    void stuck_fires_only_once_rather_than_every_tick() {
        // A genuinely wedged bot ticks 20 times a second; one message is the point.
        SessionStats s = new SessionStats();
        s.start(0L);
        assertTrue(s.stuckNow(300_000L, 300_000L));
        assertFalse(s.stuckNow(300_050L, 300_000L));
        assertFalse(s.stuckNow(900_000L, 300_000L));
    }

    @Test
    void a_real_break_re_arms_the_detector() {
        SessionStats s = new SessionStats();
        s.start(0L);
        assertTrue(s.stuckNow(300_000L, 300_000L));
        s.recordBreak(310_000L);
        assertFalse(s.stuckNow(320_000L, 300_000L));
        assertTrue(s.stuckNow(610_000L, 300_000L));
    }

    @Test
    void the_countdown_runs_from_the_last_break_not_from_the_session_start() {
        SessionStats s = new SessionStats();
        s.start(0L);
        s.recordBreak(100_000L);
        assertFalse(s.stuckNow(300_000L, 300_000L));
        assertTrue(s.stuckNow(400_000L, 300_000L));
    }

    // === last known position ===============================================

    @Test
    void the_last_position_survives_for_the_disconnect_message() {
        // mc.player is already null by the time a disconnect is reported.
        SessionStats s = new SessionStats();
        s.start(0L);
        s.recordPosition(-412.5, 41.0, 88.25);
        assertEquals(-412.5, s.lastX(), 0.001);
        assertEquals(41.0, s.lastY(), 0.001);
        assertEquals(88.25, s.lastZ(), 0.001);
    }
}
```

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/HealthWatchTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HealthWatchTest {

    @Test
    void crossing_the_threshold_fires_once() {
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.NONE, w.poll(20f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.LOW_HEALTH, w.poll(7f, 8.0, 2.0));
    }

    @Test
    void staying_low_does_not_fire_again_every_tick() {
        HealthWatch w = new HealthWatch();
        w.poll(7f, 8.0, 2.0);
        assertEquals(HealthWatch.Event.NONE, w.poll(6f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(7f, 8.0, 2.0));
    }

    @Test
    void hysteresis_stops_a_flapping_health_bar_from_spamming() {
        // Regen ticking 7.9 to 8.1 and back must not produce a message per tick.
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.LOW_HEALTH, w.poll(7.9f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(8.1f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(7.9f, 8.0, 2.0));
    }

    @Test
    void recovering_well_above_the_threshold_re_arms_it() {
        HealthWatch w = new HealthWatch();
        w.poll(7f, 8.0, 2.0);
        assertEquals(HealthWatch.Event.NONE, w.poll(10f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.LOW_HEALTH, w.poll(7f, 8.0, 2.0));
    }

    @Test
    void death_fires_once_and_outranks_low_health() {
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.DEATH, w.poll(0f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(0f, 8.0, 2.0));
    }

    @Test
    void respawning_re_arms_death() {
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.DEATH, w.poll(0f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(20f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.DEATH, w.poll(0f, 8.0, 2.0));
    }

    @Test
    void a_zero_threshold_disables_low_health_but_never_death() {
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.NONE, w.poll(1f, 0.0, 2.0));
        assertEquals(HealthWatch.Event.DEATH, w.poll(0f, 0.0, 2.0));
    }

    @Test
    void reset_re_arms_everything_for_a_new_session() {
        HealthWatch w = new HealthWatch();
        w.poll(7f, 8.0, 2.0);
        w.reset();
        assertEquals(HealthWatch.Event.LOW_HEALTH, w.poll(7f, 8.0, 2.0));
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*SessionStatsTest*" --tests "*HealthWatchTest*"`
Expected: FAIL — neither class exists.

- [ ] **Step 3: Write minimal implementation**

Create `SessionStats.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

/**
 * What the session has done so far, and whether it has quietly stopped doing it.
 *
 * <p>The stuck detector lives here rather than reading SuperMiner's internal stall
 * counters on purpose: those counters serve the miner's own recovery logic and change
 * as it is tuned. "No block has broken in five minutes" is the operator's definition
 * of stuck, is independent of every internal heuristic, and stays true no matter how
 * the miner is rewritten.
 *
 * <p>Pure; time arrives as {@code nowMs}.
 */
public final class SessionStats {

    private long startedMs;
    private long lastBreakMs;
    private int blocksBroken;
    private boolean stuckReported;
    private double lastX, lastY, lastZ;

    public void start(long nowMs) {
        startedMs = nowMs;
        lastBreakMs = nowMs;
        blocksBroken = 0;
        stuckReported = false;
    }

    public void recordBreak(long nowMs) {
        blocksBroken++;
        lastBreakMs = nowMs;
        stuckReported = false;
    }

    /** Kept fresh every tick so a disconnect — where {@code mc.player} is already
     *  null — can still say where it happened. */
    public void recordPosition(double x, double y, double z) {
        lastX = x;
        lastY = y;
        lastZ = z;
    }

    public long uptimeMs(long nowMs) {
        return Math.max(0L, nowMs - startedMs);
    }

    public int blocksBroken() {
        return blocksBroken;
    }

    public double bps(long nowMs) {
        long elapsed = uptimeMs(nowMs);
        return elapsed <= 0L ? 0.0 : blocksBroken * 1000.0 / elapsed;
    }

    /** Fires once per wedge; {@link #recordBreak} re-arms it. */
    public boolean stuckNow(long nowMs, long thresholdMs) {
        if (stuckReported) return false;
        if (nowMs - lastBreakMs < thresholdMs) return false;
        stuckReported = true;
        return true;
    }

    public double lastX() {
        return lastX;
    }

    public double lastY() {
        return lastY;
    }

    public double lastZ() {
        return lastZ;
    }
}
```

Create `HealthWatch.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

/**
 * Edge-triggered health reporting.
 *
 * <p>Level-triggered would mean a message every tick while standing in lava, and a
 * regeneration effect oscillating either side of the threshold would produce a burst
 * per second. Both are the same failure — an operator who stops reading the channel.
 * So low health fires once on the way down and re-arms only after recovering a
 * hysteresis band above the threshold.
 *
 * <p>Pure; no time needed, since the trigger is the crossing itself.
 */
public final class HealthWatch {

    public enum Event { NONE, LOW_HEALTH, DEATH }

    private boolean lowArmed = true;
    private boolean deathArmed = true;

    /**
     * @param health    current health in half-hearts, as {@code PlayerEntity#getHealth}
     * @param threshold low-health trigger; {@code <= 0} disables low health entirely
     * @param hysteresis how far above {@code threshold} health must climb to re-arm
     */
    public Event poll(float health, double threshold, double hysteresis) {
        if (health <= 0f) {
            if (!deathArmed) return Event.NONE;
            deathArmed = false;
            return Event.DEATH;
        }
        deathArmed = true;

        if (threshold <= 0.0) return Event.NONE;
        if (health >= threshold + hysteresis) lowArmed = true;
        if (health <= threshold && lowArmed) {
            lowArmed = false;
            return Event.LOW_HEALTH;
        }
        return Event.NONE;
    }

    public void reset() {
        lowArmed = true;
        deathArmed = true;
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*SessionStatsTest*" --tests "*HealthWatchTest*"`
Expected: PASS, 17 tests (9 + 8).

Then: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 347 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/SessionStats.java src/main/java/ru/smole/addon/feature/superminer/webhook/HealthWatch.java src/test/java/ru/smole/addon/feature/superminer/webhook/SessionStatsTest.java src/test/java/ru/smole/addon/feature/superminer/webhook/HealthWatchTest.java
git commit -m "feat(superminer): SessionStats and HealthWatch

Stuck is defined as 'no break in N minutes' rather than read from the
miner's internal stall counters, so it survives miner retuning. Health is
edge-triggered with hysteresis so regen cannot spam the channel."
```

---

### Task 7: `JpegEncoder` — pixels to an uploadable image

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/JpegEncoder.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/JpegEncoderTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `static byte[] encode(int[] argb, int width, int height, int targetWidth, float quality) throws IOException` and `static int scaledHeight(int width, int height, int targetWidth)`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/JpegEncoderTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JpegEncoderTest {

    private static int[] gradient(int w, int h) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                px[y * w + x] = 0xFF000000 | ((x * 255 / Math.max(1, w - 1)) << 16) | (y & 0xFF);
            }
        }
        return px;
    }

    private static BufferedImage decode(byte[] jpeg) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(jpeg));
    }

    @Test
    void the_output_is_a_readable_jpeg() throws IOException {
        byte[] jpeg = JpegEncoder.encode(gradient(64, 32), 64, 32, 64, 0.85f);
        assertEquals((byte) 0xFF, jpeg[0]);
        assertEquals((byte) 0xD8, jpeg[1]);
        assertTrue(decode(jpeg) != null);
    }

    @Test
    void downscaling_preserves_the_aspect_ratio() throws IOException {
        BufferedImage out = decode(JpegEncoder.encode(gradient(1920, 1080), 1920, 1080, 1280, 0.85f));
        assertEquals(1280, out.getWidth());
        assertEquals(720, out.getHeight());
    }

    @Test
    void an_image_already_narrower_than_the_target_is_left_alone() throws IOException {
        BufferedImage out = decode(JpegEncoder.encode(gradient(200, 100), 200, 100, 1280, 0.85f));
        assertEquals(200, out.getWidth());
        assertEquals(100, out.getHeight());
    }

    @Test
    void the_scaled_height_never_collapses_to_zero() {
        // A very wide, very short frame must still produce a legal image.
        assertEquals(1, JpegEncoder.scaledHeight(4000, 3, 100));
        assertEquals(720, JpegEncoder.scaledHeight(1920, 1080, 1280));
    }

    @Test
    void lower_quality_produces_a_smaller_file() throws IOException {
        int[] px = gradient(640, 480);
        int high = JpegEncoder.encode(px, 640, 480, 640, 0.95f).length;
        int low = JpegEncoder.encode(px, 640, 480, 640, 0.4f).length;
        assertTrue(low < high, "low=" + low + " high=" + high);
    }

    @Test
    void a_downscaled_frame_lands_well_under_discords_limit() throws IOException {
        byte[] jpeg = JpegEncoder.encode(gradient(1920, 1080), 1920, 1080, 1280, 0.85f);
        assertTrue(jpeg.length < 1_000_000, "encoded to " + jpeg.length + " bytes");
    }

    @Test
    void a_pixel_array_that_does_not_match_the_dimensions_is_rejected_loudly() {
        // Silently sending a corrupt image would be worse than not sending one.
        assertThrows(IllegalArgumentException.class,
            () -> JpegEncoder.encode(new int[10], 64, 32, 64, 0.85f));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*JpegEncoderTest*"`
Expected: FAIL — `JpegEncoder` does not exist.

- [ ] **Step 3: Write minimal implementation**

Create `JpegEncoder.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Turns a captured frame into something small enough to upload.
 *
 * <p>JPEG rather than PNG, and downscaled rather than native: a 1920x1080 PNG frame is
 * several megabytes, which is slow to upload on a connection already carrying a game
 * and flirts with Discord's attachment cap. A 1280-wide JPEG is a couple of hundred
 * kilobytes and just as readable on the phone this is going to.
 *
 * <p>Pure — {@code BufferedImage} and {@code ImageIO} only, no GL and no Minecraft — so
 * it runs off the game thread and is testable without a client.
 */
public final class JpegEncoder {

    private JpegEncoder() {}

    /** @return the height that keeps the aspect ratio, never less than 1. */
    public static int scaledHeight(int width, int height, int targetWidth) {
        if (width <= 0) return 1;
        if (targetWidth >= width) return Math.max(1, height);
        return Math.max(1, Math.round(height * (targetWidth / (float) width)));
    }

    /**
     * @param argb        pixels in ARGB, row-major, length exactly {@code width * height}
     * @param targetWidth downscale target; a frame already narrower is left alone
     * @param quality     JPEG quality, 0..1
     */
    public static byte[] encode(int[] argb, int width, int height, int targetWidth, float quality)
            throws IOException {
        if (argb == null || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("empty frame");
        }
        if (argb.length != width * height) {
            throw new IllegalArgumentException(
                "pixel array is " + argb.length + " but " + width + "x" + height
                    + " needs " + (width * height));
        }

        // TYPE_INT_RGB, not ARGB: JPEG has no alpha channel, and handing an alpha
        // raster to the JPEG writer produces either a failure or inverted colours.
        BufferedImage source = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, width, height, argb, 0, width);

        BufferedImage out = source;
        if (targetWidth > 0 && targetWidth < width) {
            int th = scaledHeight(width, height, targetWidth);
            out = new BufferedImage(targetWidth, th, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
                g.drawImage(source, 0, 0, targetWidth, th, null);
            } finally {
                g.dispose();
            }
        }

        return write(out, quality);
    }

    private static byte[] write(BufferedImage image, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new IOException("no JPEG writer available");
        ImageWriter writer = writers.next();
        try {
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(Math.max(0f, Math.min(1f, quality)));
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(1 << 16);
            try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(bytes)) {
                writer.setOutput(stream);
                writer.write(null, new IIOImage(image, null, null), param);
            }
            return bytes.toByteArray();
        } finally {
            writer.dispose();
        }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*JpegEncoderTest*"`
Expected: PASS, 7 tests.

Then: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 354 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/JpegEncoder.java src/test/java/ru/smole/addon/feature/superminer/webhook/JpegEncoderTest.java
git commit -m "feat(superminer): JpegEncoder — downscale and encode a captured frame

TYPE_INT_RGB rather than ARGB because JPEG has no alpha and the writer
either fails or inverts colours when handed an alpha raster."
```

---

### Task 8: The impure edge — `ScreenshotSource`, `GameScreenshotSource`, `DiscordTransport`

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/ScreenshotSource.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/GameScreenshotSource.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/DiscordTransport.java`

**Interfaces:**
- Consumes: nothing from earlier tasks.
- Produces:
  - `interface ScreenshotSource` with `record Frame(int[] argb, int width, int height)`, `void request(boolean withInventory, BiConsumer<Frame, Frame> callback)`, and `default void tick(long nowMs) {}`
  - `GameScreenshotSource(MinecraftClient mc, long deadlineMs)` implementing it
  - `DiscordTransport`: `void post(String url, String contentType, byte[] body, long nowMs)`

**Design note:** the spec lists `ScreenshotSource` as a single impure class. Splitting it into an interface plus a Minecraft implementation is a refinement in the same direction the spec argues for: it makes Task 10's `WebhookNotifier` — which holds the queue and the eviction policy — fully testable with a fake, instead of needing a running client.

No tests: these three hold no decisions. `GameScreenshotSource` is verified in-game per the spec's verification section.

- [ ] **Step 1: Write `ScreenshotSource`**

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.function.BiConsumer;

/**
 * Where a frame comes from. An interface rather than a concrete class so the notifier
 * — which owns the queue and the eviction policy, the parts worth testing — can be
 * exercised against a fake instead of a running client.
 */
public interface ScreenshotSource {

    /** A captured frame: ARGB pixels, row-major. */
    record Frame(int[] argb, int width, int height) {}

    /**
     * Request a capture. The callback receives the game frame and, when asked for and
     * available, the inventory frame.
     *
     * <p><b>The callback is always invoked exactly once</b>, with nulls when capture
     * failed or timed out. That is the contract that keeps the delivery invariant: a
     * missing picture must degrade the message to text, never cancel it.
     */
    void request(boolean withInventory, BiConsumer<Frame, Frame> callback);

    /** Drive deadlines. Called once per client tick by the module. */
    default void tick(long nowMs) {}
}
```

- [ ] **Step 2: Write `GameScreenshotSource`**

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.function.BiConsumer;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import ru.smole.addon.SmoleAddon;

/**
 * Captures the real framebuffer.
 *
 * <p>Two things make this awkward and both are handled here rather than leaking out:
 *
 * <p><b>Pixels must be copied on the render thread.</b> {@link NativeImage} wraps a
 * native buffer that is freed when the callback returns, so {@code makePixelArray()}
 * happens immediately and everything downstream works on a plain {@code int[]}.
 *
 * <p><b>The inventory is only rendered when its screen is open.</b> There is no
 * offscreen path to it short of reimplementing the screen, so the screen is opened for
 * one frame and closed. Closing sends the vanilla {@code CloseHandledScreenC2SPacket(0)}
 * — byte-identical to a player pressing E twice, so this is not a tell. It is skipped
 * whenever another screen is already open, so we never reach into a container the
 * operator opened.
 *
 * <p>A deadline exists because rendering can simply stop — a minimised window on macOS
 * produces no frames at all. When it expires the callback fires with nulls and the
 * message goes out as text.
 */
public final class GameScreenshotSource implements ScreenshotSource {

    private enum Stage { IDLE, WANT_GAME, WANT_INVENTORY }

    private final MinecraftClient mc;
    private final long deadlineMs;

    private Stage stage = Stage.IDLE;
    private boolean wantInventory;
    private BiConsumer<Frame, Frame> callback;
    private Frame gameFrame;
    private long startedMs;
    private boolean inventoryOpenedByUs;

    public GameScreenshotSource(MinecraftClient mc, long deadlineMs) {
        this.mc = mc;
        this.deadlineMs = deadlineMs;
    }

    @Override
    public void request(boolean withInventory, BiConsumer<Frame, Frame> callback) {
        if (stage != Stage.IDLE) {
            // One capture at a time; the notifier serialises, so this is a bug guard.
            callback.accept(null, null);
            return;
        }
        this.callback = callback;
        this.wantInventory = withInventory;
        this.gameFrame = null;
        this.stage = Stage.WANT_GAME;
        this.startedMs = Long.MIN_VALUE;
        this.inventoryOpenedByUs = false;
    }

    @Override
    public void tick(long nowMs) {
        if (stage == Stage.IDLE) return;
        if (startedMs == Long.MIN_VALUE) startedMs = nowMs;
        if (nowMs - startedMs >= deadlineMs) {
            // Out of time. Send whatever we have — never nothing.
            finish(gameFrame, null);
        }
    }

    /** Call from the render pass, after the world has been drawn. */
    public void onRender() {
        if (stage == Stage.IDLE) return;
        try {
            switch (stage) {
                case WANT_GAME -> {
                    gameFrame = grab();
                    if (!wantInventory) {
                        finish(gameFrame, null);
                        return;
                    }
                    if (mc.currentScreen != null) {
                        // Someone else's GUI is open; take the game frame and stop.
                        finish(gameFrame, null);
                        return;
                    }
                    if (mc.player != null) {
                        mc.setScreen(new InventoryScreen(mc.player));
                        inventoryOpenedByUs = true;
                        stage = Stage.WANT_INVENTORY;
                    } else {
                        finish(gameFrame, null);
                    }
                }
                case WANT_INVENTORY -> {
                    Frame inv = grab();
                    closeInventory();
                    finish(gameFrame, inv);
                }
                default -> { }
            }
        } catch (Throwable t) {
            SmoleAddon.LOG.debug("SuperMiner webhook: screenshot capture failed", t);
            closeInventory();
            finish(gameFrame, null);
        }
    }

    private Frame grab() {
        Frame[] out = new Frame[1];
        ScreenshotRecorder.takeScreenshot(mc.getFramebuffer(), image -> {
            // Copy now: the native buffer behind this image dies with the callback.
            out[0] = new Frame(image.makePixelArray(), image.getWidth(), image.getHeight());
        });
        return out[0];
    }

    private void closeInventory() {
        if (inventoryOpenedByUs) {
            inventoryOpenedByUs = false;
            if (mc.currentScreen instanceof InventoryScreen) mc.setScreen(null);
        }
    }

    private void finish(Frame game, Frame inventory) {
        BiConsumer<Frame, Frame> cb = callback;
        callback = null;
        gameFrame = null;
        stage = Stage.IDLE;
        inventoryOpenedByUs = false;
        if (cb != null) cb.accept(game, inventory);
    }
}
```

- [ ] **Step 3: Write `DiscordTransport`**

```java
package ru.smole.addon.feature.superminer.webhook;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import ru.smole.addon.SmoleAddon;

/**
 * Posts a prepared body. Written against the JDK client rather than Meteor's
 * {@code Http} helper for one reason: {@code Http} exposes only string, form and JSON
 * bodies — there is no byte-array publisher, and an image upload needs one.
 *
 * <p>Swallows everything. A webhook that throws into the game thread would turn a
 * missing notification into a crash, which is a strictly worse outcome than the
 * notification simply not arriving.
 */
public final class DiscordTransport {

    /** Long enough for a slow upload, short enough not to pile up. */
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    /** How long to stay quiet after Discord says we are going too fast. */
    private static final long BACKOFF_MS = 30_000L;

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private volatile long backoffUntilMs = Long.MIN_VALUE;

    /** Blocking. Call from a worker thread — never from the client tick. */
    public void post(String url, String contentType, byte[] body, long nowMs) {
        if (url == null || url.isBlank() || body == null || body.length == 0) return;
        if (nowMs < backoffUntilMs) {
            SmoleAddon.LOG.debug("SuperMiner webhook: in backoff, dropping a message");
            return;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(TIMEOUT)
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();

            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            int code = response.statusCode();
            if (code == 429) {
                backoffUntilMs = nowMs + BACKOFF_MS;
                SmoleAddon.LOG.debug("SuperMiner webhook: rate limited, backing off 30s");
            } else if (code < 200 || code >= 300) {
                SmoleAddon.LOG.debug("SuperMiner webhook: HTTP {}", code);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            SmoleAddon.LOG.debug("SuperMiner webhook: post failed", e);
        }
    }
}
```

- [ ] **Step 4: Verify it compiles**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build -x test`
Expected: BUILD SUCCESSFUL.

Then: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 354 tests (unchanged — nothing new is tested here).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/ScreenshotSource.java src/main/java/ru/smole/addon/feature/superminer/webhook/GameScreenshotSource.java src/main/java/ru/smole/addon/feature/superminer/webhook/DiscordTransport.java
git commit -m "feat(superminer): screenshot capture and the Discord transport

ScreenshotSource is an interface so the notifier's queue stays testable.
Pixels are copied inside the capture callback because the NativeImage
native buffer dies with it."
```

---

### Task 9: Strip the webhook out of the failsafe layer

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (the `failsafeConfig()` builder and the constructor call)

**Interfaces:**
- Consumes: nothing new.
- Produces: `SuperMinerFailsafe.Config` loses its last two components, becoming a 16-component record ending `..., long pauseMs`. The constructor becomes `SuperMinerFailsafe(MinecraftClient mc, Random random, Consumer<String> chat)`.

**Why this comes before the notifier rewrite:** Task 10 moves `WebhookNotifier` out of `failsafe/` and changes its constructor. `SuperMinerFailsafe` holds one, so the tree cannot compile until this usage is gone. Doing the strip first keeps every task ending on a green build.

**Why at all:** the failsafe layer's job is detecting and reacting, not reporting. `tick()` already returns the committed `FailsafeType`, so `SuperMiner` has everything it needs to publish the event itself. This deletes a responsibility rather than moving one.

- [ ] **Step 1: Remove the webhook from `SuperMinerFailsafe`**

In `src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java`:

1. Delete the last two components of the `Config` record — `String webhookUrl` and `String webhookMention` — and the comma before them, so it ends:

```java
        long pauseMs
    ) {}
```

2. Delete the field `private final WebhookNotifier webhook;`

3. Change the constructor to:

```java
    /**
     * @param chat user-visible reporting (a chat line)
     */
    public SuperMinerFailsafe(MinecraftClient mc, Random random, Consumer<String> chat) {
        this.mc = mc;
        this.arbiter = new FailsafeArbiter(random);
        this.chat = chat;
    }
```

4. In `commit()`, delete the whole `if (cfg.webhookUrl() != null …) { … }` block — including the temporary shim added in Task 3 — leaving:

```java
        String where = String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f", x, y, z);
        chat.accept("SuperMiner failsafe: " + type.label() + " (" + cfg.reaction() + ") at " + where);
    }
```

5. In `reset()`, delete the `webhook.reset();` line.

6. Delete the now-unused imports of `NotifyEvent`, `NotifyKind` and `WebhookPayload` added in Task 3.

- [ ] **Step 2: Fix the two call sites in `SuperMiner`**

In `failsafeConfig()` (`SuperMiner.java:4978`), delete the last two arguments so it ends:

```java
            failsafePauseSeconds.get() * 1000L
        );
    }
```

In `onActivate()` (`SuperMiner.java:1270`), replace the construction with:

```java
        if (failsafeLayer == null) {
            failsafeLayer = new SuperMinerFailsafe(mc, new Random(), ChatUtils::warning);
        }
```

Remove the now-unused `WEBHOOK_MIN_INTERVAL_MS` constant, and the `Http` and `MeteorExecutor` imports **only if** nothing else in the file uses them — check with:

```bash
grep -n "WEBHOOK_MIN_INTERVAL_MS\|MeteorExecutor\|Http\." src/main/java/ru/smole/addon/feature/SuperMiner.java
```

Leave `webhookUrl` and `webhookMention` in place for now; Task 13 removes them from the `Failsafe` group.

- [ ] **Step 3: Verify the suite is still green**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 354 tests. No failsafe test constructs `SuperMinerFailsafe` (it needs a `MinecraftClient`), so nothing here should need updating.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/SuperMinerFailsafe.java src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "refactor(superminer): failsafe layer no longer reports, it only detects

tick() already returns the committed type, so SuperMiner can publish the
event itself. Config drops two components and the constructor drops two
parameters."
```

---

### Task 10: `WebhookNotifier` — the seam, the queue, the assembly

**Files:**
- Modify (rewrite): `src/main/java/ru/smole/addon/feature/superminer/failsafe/WebhookNotifier.java` → moves to `src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookNotifier.java`
- Delete: `src/test/java/ru/smole/addon/feature/superminer/failsafe/WebhookTest.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/webhook/WebhookNotifierTest.java`

**Interfaces:**
- Consumes: `NotifyEvent`, `WebhookDispatcher`, `WebhookPayload`, `MultipartBody`, `JpegEncoder`, `ScreenshotSource`.
- Produces:
  - `interface WebhookNotifier.Transport { void post(String url, String contentType, byte[] body, long nowMs); }`
  - `interface WebhookNotifier.Context { java.util.List<String> chatContext(int lines); String footer(); String isoTimestamp(long nowMs); }`
  - `record WebhookNotifier.ImageQuality(int targetWidth, float quality, int maxBytes)`
  - `WebhookNotifier(WebhookDispatcher dispatcher, ScreenshotSource screenshots, Transport transport, Context context, java.util.concurrent.Executor executor, java.util.function.Supplier<String> boundaries)`
  - `void post(NotifyEvent event, WebhookDispatcher.Config cfg, ImageQuality quality, long nowMs)`
  - `void reset()`

**Note:** the old `failsafe/WebhookNotifier` and its five rate-limit tests are superseded — the limit now lives in `WebhookDispatcher` (Task 2), tested there. Task 9 already removed the last reference, so the move is safe.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/webhook/WebhookNotifierTest.java`:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.function.BiConsumer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The seam. What is worth testing here is the ordering: that a message still goes out
 * when the picture does not, and that a routine message cannot push an alarm out of
 * the queue.
 */
class WebhookNotifierTest {

    private static final String URL = "https://discord.com/api/webhooks/1/abc";
    private static final WebhookNotifier.ImageQuality Q =
        new WebhookNotifier.ImageQuality(64, 0.8f, 7_500_000);

    /** Records what was posted, as text so assertions read plainly. */
    private static final class FakeTransport implements WebhookNotifier.Transport {
        final List<String> bodies = new ArrayList<>();

        @Override
        public void post(String url, String contentType, byte[] body, long nowMs) {
            bodies.add(new String(body, StandardCharsets.UTF_8));
        }
    }

    /** Hands out the capture callback so the test decides when — and whether — a
     *  frame arrives. */
    private static final class FakeShots implements ScreenshotSource {
        BiConsumer<Frame, Frame> pending;
        int requests;
        boolean lastWantedInventory;

        @Override
        public void request(boolean withInventory, BiConsumer<Frame, Frame> callback) {
            requests++;
            lastWantedInventory = withInventory;
            pending = callback;
        }

        void deliver(Frame game, Frame inventory) {
            BiConsumer<Frame, Frame> cb = pending;
            pending = null;
            cb.accept(game, inventory);
        }
    }

    private static final class FixedContext implements WebhookNotifier.Context {
        @Override public List<String> chatContext(int lines) { return List.of("<Admin> stop"); }
        @Override public String footer() { return "server — Steve"; }
        @Override public String isoTimestamp(long nowMs) { return "2026-07-25T12:00:00.000Z"; }
    }

    private static ScreenshotSource.Frame frame(int w, int h) {
        return new ScreenshotSource.Frame(new int[w * h], w, h);
    }

    private static WebhookDispatcher.Config cfg(boolean shots, boolean inventory) {
        return new WebhookDispatcher.Config(URL, "<@1>", Severity.WARN,
            EnumSet.allOf(NotifyKind.class), shots, shots, inventory, 10);
    }

    private static WebhookNotifier notifier(FakeShots shots, FakeTransport transport) {
        return new WebhookNotifier(new WebhookDispatcher(), shots, transport,
            new FixedContext(), Runnable::run, () -> "BOUND");
    }

    // === the plain path ====================================================

    @Test
    void a_text_only_event_goes_straight_out_without_asking_for_a_frame() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.SESSION_START, "Started", "d"), cfg(true, false), Q, 0L);

        assertEquals(0, shots.requests, "session markers carry no frame");
        assertEquals(1, transport.bodies.size());
        assertTrue(transport.bodies.get(0).contains("\"title\":\"Started\""));
    }

    @Test
    void a_dropped_event_posts_nothing() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        WebhookDispatcher.Config off = new WebhookDispatcher.Config(
            "", "", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, true, false, 10);
        notifier(shots, transport).post(NotifyEvent.of(NotifyKind.DEATH, "d", "d"), off, Q, 0L);
        assertTrue(transport.bodies.isEmpty());
    }

    // === the delivery invariant ============================================

    @Test
    void a_capture_that_fails_still_sends_the_text() {
        // The whole point of the feature is not going quiet when something happens.
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.DEATH, "Died", "d"), cfg(true, false), Q, 0L);

        assertEquals(1, shots.requests);
        assertTrue(transport.bodies.isEmpty(), "nothing sent until the capture resolves");

        shots.deliver(null, null);

        assertEquals(1, transport.bodies.size());
        assertTrue(transport.bodies.get(0).contains("\"title\":\"Died\""));
        assertFalse(transport.bodies.get(0).contains("attachment://"));
    }

    @Test
    void a_successful_capture_is_attached_and_referenced_by_the_embed() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(true, false), Q, 0L);
        shots.deliver(frame(32, 16), null);

        String body = transport.bodies.get(0);
        assertTrue(body.contains("attachment://game.jpg"), body);
        assertTrue(body.contains("filename=\"game.jpg\""), body);
        assertTrue(body.contains("multipart") || body.contains("--BOUND"), body);
    }

    @Test
    void both_frames_are_attached_when_the_inventory_was_asked_for() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(true, true), Q, 0L);
        assertTrue(shots.lastWantedInventory);
        shots.deliver(frame(32, 16), frame(32, 16));

        String body = transport.bodies.get(0);
        assertTrue(body.contains("filename=\"game.jpg\""), body);
        assertTrue(body.contains("filename=\"inventory.jpg\""), body);
    }

    @Test
    void an_image_that_will_not_fit_is_abandoned_and_the_text_still_goes_out() {
        // Discord rejects an oversized attachment outright, taking the message with
        // it. Better a description with no picture than no message at all.
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        WebhookNotifier.ImageQuality tiny = new WebhookNotifier.ImageQuality(64, 0.8f, 10);
        new WebhookNotifier(new WebhookDispatcher(), shots, transport,
            new FixedContext(), Runnable::run, () -> "BOUND")
            .post(NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(true, false), tiny, 0L);
        shots.deliver(frame(256, 256), null);

        String body = transport.bodies.get(0);
        assertTrue(body.contains("\"title\":\"Status\""), body);
        assertFalse(body.contains("attachment://"), body);
        assertFalse(body.contains("game.jpg"), body);
    }

    @Test
    void a_missing_inventory_frame_does_not_stop_the_game_frame() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(true, true), Q, 0L);
        shots.deliver(frame(32, 16), null);

        String body = transport.bodies.get(0);
        assertTrue(body.contains("filename=\"game.jpg\""), body);
        assertFalse(body.contains("inventory.jpg"), body);
    }

    // === the queue =========================================================

    @Test
    void a_second_event_waits_for_the_first_capture_rather_than_racing_it() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        WebhookNotifier n = notifier(shots, transport);

        n.post(NotifyEvent.of(NotifyKind.STATUS, "first", "d"), cfg(true, false), Q, 0L);
        n.post(NotifyEvent.of(NotifyKind.STUCK, "second", "d"), cfg(true, false), Q, 1L);
        assertEquals(1, shots.requests, "captures are serialised");

        shots.deliver(frame(8, 8), null);
        assertEquals(2, shots.requests, "the queued one starts once the first resolves");
        shots.deliver(frame(8, 8), null);

        assertEquals(2, transport.bodies.size());
        assertTrue(transport.bodies.get(0).contains("first"));
        assertTrue(transport.bodies.get(1).contains("second"));
    }

    @Test
    void routine_traffic_is_evicted_before_an_alarm_when_the_queue_overflows() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        WebhookNotifier n = notifier(shots, transport);

        // One in flight, then five more queued into a buffer of four.
        n.post(NotifyEvent.of(NotifyKind.STATUS, "inflight", "d"), cfg(true, false), Q, 0L);
        n.post(NotifyEvent.of(NotifyKind.STATUS, "s1", "d").withSeverity(Severity.INFO), cfg(true, false), Q, 1L);
        n.post(NotifyEvent.of(NotifyKind.LOW_HEALTH, "w1", "d"), cfg(true, false), Q, 2L);
        n.post(NotifyEvent.of(NotifyKind.STUCK, "w2", "d"), cfg(true, false), Q, 3L);
        n.post(NotifyEvent.of(NotifyKind.CHAT_MENTION, "w3", "d"), cfg(true, false), Q, 4L);
        n.post(NotifyEvent.of(NotifyKind.DISCONNECT, "critical", "d"), cfg(true, false), Q, 5L);

        for (int i = 0; i < 6 && shots.pending != null; i++) shots.deliver(frame(4, 4), null);

        String all = String.join("\n", transport.bodies);
        assertTrue(all.contains("\"title\":\"critical\""), "the alarm must survive: " + all);
        assertFalse(all.contains("\"title\":\"s1\""),
            "the lowest-severity queued entry is the one dropped: " + all);
        assertTrue(all.contains("\"title\":\"w3\""), "WARN entries outrank INFO and stay: " + all);
    }

    @Test
    void reset_clears_the_queue_and_the_rate_limits() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        WebhookNotifier n = notifier(shots, transport);

        n.post(NotifyEvent.of(NotifyKind.FAILSAFE, "a", "d"), cfg(false, false), Q, 0L);
        assertEquals(1, transport.bodies.size());
        n.reset();
        n.post(NotifyEvent.of(NotifyKind.FAILSAFE, "b", "d"), cfg(false, false), Q, 1L);
        assertEquals(2, transport.bodies.size(), "the 60s FAILSAFE window was cleared");
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*WebhookNotifierTest*"`
Expected: FAIL — `webhook.WebhookNotifier` does not exist.

- [ ] **Step 3: Move the old file, delete the old test, write the implementation**

```bash
git mv src/main/java/ru/smole/addon/feature/superminer/failsafe/WebhookNotifier.java \
       src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookNotifier.java
git rm src/test/java/ru/smole/addon/feature/superminer/failsafe/WebhookTest.java
```

Replace the moved file's contents entirely:

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import ru.smole.addon.SmoleAddon;

/**
 * The one class SuperMiner talks to. Takes a fact, asks {@link WebhookDispatcher}
 * what to do with it, gets a frame if one is wanted, and hands the assembled body to
 * the transport on a worker thread.
 *
 * <p>Two invariants are worth the code they cost:
 *
 * <p><b>A missing picture never cancels a message.</b> Every capture path — success,
 * failure, timeout — ends in a send. The feature exists so the operator is not left
 * guessing; going quiet because a framebuffer was unavailable would defeat it exactly
 * when it matters.
 *
 * <p><b>Routine traffic cannot evict an alarm.</b> Captures are serialised, so events
 * arriving during one queue up. The buffer is bounded, and when it overflows the
 * lowest-severity entry goes — oldest first among equals — so a heartbeat can never
 * push out a disconnect.
 *
 * <p>Free of Minecraft: the frame source, the transport, the executor and the boundary
 * generator are all injected, which is what makes the ordering above testable.
 */
public final class WebhookNotifier {

    /** Where a finished body goes. */
    public interface Transport {
        void post(String url, String contentType, byte[] body, long nowMs);
    }

    /** The ambient facts a message is decorated with. */
    public interface Context {
        List<String> chatContext(int lines);
        String footer();
        String isoTimestamp(long nowMs);
    }

    /** Downscale target, JPEG quality, and the byte cap an attachment must fit under. */
    public record ImageQuality(int targetWidth, float quality, int maxBytes) {}

    private static final String BOT_NAME = "SuperMiner";
    private static final int QUEUE_LIMIT = 4;

    private final WebhookDispatcher dispatcher;
    private final ScreenshotSource screenshots;
    private final Transport transport;
    private final Context context;
    private final Executor executor;
    private final Supplier<String> boundaries;

    private final Deque<Pending> queue = new ArrayDeque<>();
    private boolean capturing;

    private record Pending(NotifyEvent event, WebhookDispatcher.Decision decision,
                           WebhookDispatcher.Config cfg, ImageQuality quality, long nowMs) {}

    public WebhookNotifier(WebhookDispatcher dispatcher, ScreenshotSource screenshots,
                           Transport transport, Context context, Executor executor,
                           Supplier<String> boundaries) {
        this.dispatcher = dispatcher;
        this.screenshots = screenshots;
        this.transport = transport;
        this.context = context;
        this.executor = executor;
        this.boundaries = boundaries;
    }

    /** Safe from any thread — the disconnect path arrives on netty. */
    public synchronized void post(NotifyEvent event, WebhookDispatcher.Config cfg,
                                  ImageQuality quality, long nowMs) {
        WebhookDispatcher.Decision decision = dispatcher.decide(event, cfg, nowMs);
        if (!decision.send()) return;

        Pending pending = new Pending(event, decision, cfg, quality, nowMs);
        if (!decision.withScreenshot()) {
            dispatch(pending, null, null);
            return;
        }
        enqueue(pending);
        startNextCapture();
    }

    private void enqueue(Pending pending) {
        if (queue.size() >= QUEUE_LIMIT) {
            Pending weakest = null;
            for (Pending p : queue) {
                // Strictly less-than keeps the oldest of equals as the victim.
                if (weakest == null
                    || p.event().severity().ordinal() < weakest.event().severity().ordinal()) {
                    weakest = p;
                }
            }
            if (weakest != null
                && weakest.event().severity().ordinal() <= pending.event().severity().ordinal()) {
                queue.remove(weakest);
            } else {
                return; // everything queued outranks the newcomer; drop the newcomer
            }
        }
        queue.addLast(pending);
    }

    private void startNextCapture() {
        if (capturing) return;
        Pending next = queue.pollFirst();
        if (next == null) return;
        capturing = true;
        screenshots.request(next.decision().withInventory(), (game, inventory) -> {
            synchronized (WebhookNotifier.this) {
                capturing = false;
            }
            dispatch(next, game, inventory);
            synchronized (WebhookNotifier.this) {
                startNextCapture();
            }
        });
    }

    private void dispatch(Pending pending, ScreenshotSource.Frame game,
                          ScreenshotSource.Frame inventory) {
        executor.execute(() -> {
            try {
                send(pending, game, inventory);
            } catch (Throwable t) {
                SmoleAddon.LOG.debug("SuperMiner webhook: dispatch failed", t);
            }
        });
    }

    private void send(Pending pending, ScreenshotSource.Frame game,
                      ScreenshotSource.Frame inventory) {
        List<MultipartBody.Part> parts = new ArrayList<>(2);
        List<String> names = new ArrayList<>(2);

        // Encoding failure degrades to text rather than cancelling the message.
        addImage(parts, names, game, "game.jpg", pending.quality());
        if (!names.isEmpty()) {
            addImage(parts, names, inventory, "inventory.jpg", pending.quality());
        }

        List<String> chat = pending.decision().withChatContext()
            ? context.chatContext(pending.cfg().chatContextLines())
            : List.of();

        String json = WebhookPayload.discord(BOT_NAME, pending.decision().mention(),
            pending.event(), chat, context.footer(), names,
            context.isoTimestamp(pending.nowMs()));

        String boundary = boundaries.get();
        byte[] body = MultipartBody.build(boundary, json, parts);
        transport.post(pending.cfg().url(), MultipartBody.contentType(boundary), body,
            pending.nowMs());
    }

    private void addImage(List<MultipartBody.Part> parts, List<String> names,
                          ScreenshotSource.Frame frame, String fileName, ImageQuality quality) {
        if (frame == null) return;
        try {
            byte[] jpeg = JpegEncoder.encode(frame.argb(), frame.width(), frame.height(),
                quality.targetWidth(), quality.quality());

            if (jpeg.length > quality.maxBytes()) {
                // One retry, half the width and visibly worse. Beyond that the text
                // is what the operator actually needs; the picture is a bonus.
                jpeg = JpegEncoder.encode(frame.argb(), frame.width(), frame.height(),
                    Math.max(320, quality.targetWidth() / 2), 0.5f);
                if (jpeg.length > quality.maxBytes()) {
                    SmoleAddon.LOG.debug(
                        "SuperMiner webhook: {} still {} bytes after retry, sending text only",
                        fileName, jpeg.length);
                    return;
                }
            }

            parts.add(new MultipartBody.Part("files[" + parts.size() + "]", fileName,
                "image/jpeg", jpeg));
            names.add(fileName);
        } catch (Exception e) {
            SmoleAddon.LOG.debug("SuperMiner webhook: could not encode {}", fileName, e);
        }
    }

    /** Forget the windows and the backlog — call on module toggle. */
    public synchronized void reset() {
        dispatcher.reset();
        queue.clear();
        capturing = false;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*WebhookNotifierTest*"`
Expected: PASS, 10 tests.

Then: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 359 tests (354 + 10 new − 5 deleted rate-limit tests).

- [ ] **Step 5: Commit**

```bash
git add -A src/main/java/ru/smole/addon/feature/superminer src/test/java/ru/smole/addon/feature/superminer
git commit -m "feat(superminer): WebhookNotifier — serialised capture, bounded queue

A missing picture degrades the message to text rather than cancelling it,
and queue eviction takes the lowest severity first so a heartbeat cannot
push out a disconnect."
```

---

### Task 11: `WebhookSettings` — the new setting group

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookSettings.java`

**Interfaces:**
- Consumes: `NotifyKind`, `Severity`, `WebhookDispatcher.Config`, `WebhookNotifier.ImageQuality`.
- Produces:
  - `enum WebhookSettings.Quality { Low, Medium, High }` with `WebhookNotifier.ImageQuality toImageQuality()`
  - `WebhookSettings(SettingGroup sg)`
  - `WebhookDispatcher.Config config()`
  - accessors used by Task 13: `String url()`, `boolean statusEnabled()`,, `int statusIntervalMinutes()`, `double lowHealth()`, `boolean stuckEnabled()`, `int stuckMinutes()`, `boolean sessionEnabled()`, `boolean chatEnabled()`, `java.util.List<String> chatKeywords()`, `int chatContextLines()`, `WebhookNotifier.ImageQuality imageQuality()`

No tests: this class only builds Meteor settings objects and reads them back. Its one piece of logic, `config()`, is exercised through `WebhookDispatcher`'s own tests.

- [ ] **Step 1: Write the implementation**

```java
package ru.smole.addon.feature.superminer.webhook;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.settings.StringSetting;

/**
 * Every webhook setting, in its own class.
 *
 * <p>It lives here rather than in {@code SuperMiner} for a plain reason: that file is
 * already past five thousand lines, and twenty more settings inlined into it would
 * make the module harder to read for everyone who never touches the webhook. The
 * module ends up with one field and one accessor instead of three hundred lines.
 */
public final class WebhookSettings {

    /** Downscale width and JPEG quality. Medium is chosen so a frame lands in the low
     *  hundreds of kilobytes — readable on a phone, quick on a connection that is
     *  already carrying a game. */
    /** Discord's attachment cap is 8 MB on an unboosted server; stop well short of it
     *  so the JSON part and the multipart framing cannot push a borderline frame over. */
    private static final int MAX_IMAGE_BYTES = 7_500_000;

    public enum Quality {
        Low(854, 0.70f),
        Medium(1280, 0.85f),
        High(1920, 0.90f);

        private final int width;
        private final float quality;

        Quality(int width, float quality) {
            this.width = width;
            this.quality = quality;
        }

        public WebhookNotifier.ImageQuality toImageQuality() {
            return new WebhookNotifier.ImageQuality(width, quality, MAX_IMAGE_BYTES);
        }
    }

    // --- transport ---

    private final Setting<String> url;
    private final Setting<String> mention;
    private final Setting<Severity> mentionFrom;

    // --- what to send ---

    private final Setting<Boolean> notifyFailsafe;
    private final Setting<Boolean> notifyChat;
    private final Setting<Boolean> notifyDisconnect;
    private final Setting<Boolean> notifyDeath;
    private final Setting<Double> lowHealth;
    private final Setting<Boolean> notifyStuck;
    private final Setting<Integer> stuckMinutes;
    private final Setting<Boolean> notifySession;
    private final Setting<Boolean> notifyStatus;
    private final Setting<Integer> statusInterval;

    // --- chat ---

    private final Setting<List<String>> chatKeywords;
    private final Setting<Integer> chatContextLines;

    // --- screenshots ---

    private final Setting<Boolean> screenshotStatus;
    private final Setting<Boolean> screenshotAlerts;
    private final Setting<Boolean> screenshotInventory;
    private final Setting<Quality> quality;

    public WebhookSettings(SettingGroup sg) {
        url = sg.add(new StringSetting.Builder()
            .name("webhook-url")
            .description("Discord webhook URL. Empty turns the whole section off. NOTE: everything below is sent over the network to Discord — coordinates, chat lines and, when enabled, screenshots of your game and inventory.")
            .defaultValue("")
            .build());

        mention = sg.add(new StringSetting.Builder()
            .name("webhook-mention")
            .description("Pinged before the message, e.g. <@123456789>. Empty means every message arrives quietly.")
            .defaultValue("")
            .visible(() -> !url.get().isBlank())
            .build());

        mentionFrom = sg.add(new EnumSetting.Builder<Severity>()
            .name("mention-from")
            .description("Ping only at this severity and above. A phone that buzzes every 15 minutes for a routine status trains you to ignore it, which costs you the one message that mattered.")
            .defaultValue(Severity.WARN)
            .visible(() -> !url.get().isBlank() && !mention.get().isBlank())
            .build());

        notifyFailsafe = sg.add(new BoolSetting.Builder()
            .name("notify-failsafe")
            .description("Report failsafe trips: forced rotation, teleport, player nearby, world change.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        notifyChat = sg.add(new BoolSetting.Builder()
            .name("notify-chat")
            .description("Report when your name or a keyword appears in chat. This is the one that catches a staff member talking to you.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        notifyDisconnect = sg.add(new BoolSetting.Builder()
            .name("notify-disconnect")
            .description("Report a kick, a timeout or a lost connection, with the reason the server gave.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        notifyDeath = sg.add(new BoolSetting.Builder()
            .name("notify-death")
            .description("Report death and, below the threshold, low health.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        lowHealth = sg.add(new DoubleSetting.Builder()
            .name("low-health")
            .description("Health at or below this reports once; it re-arms after healing 2 HP above it. 0 reports death only.")
            .defaultValue(8.0)
            .min(0.0)
            .sliderRange(0.0, 20.0)
            .visible(() -> !url.get().isBlank() && notifyDeath.get())
            .build());

        notifyStuck = sg.add(new BoolSetting.Builder()
            .name("notify-stuck")
            .description("Report when the module is running but no block has broken for a while — the quiet failure that otherwise wastes a whole session.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        stuckMinutes = sg.add(new IntSetting.Builder()
            .name("stuck-minutes")
            .description("Minutes without a single block break before reporting stuck. Reports once, then re-arms on the next real break.")
            .defaultValue(5)
            .min(1)
            .sliderRange(1, 60)
            .visible(() -> !url.get().isBlank() && notifyStuck.get())
            .build());

        notifySession = sg.add(new BoolSetting.Builder()
            .name("notify-session")
            .description("Report the module being toggled on and off. The start message doubles as a check that the URL works, while you are still at the keyboard to fix it.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        notifyStatus = sg.add(new BoolSetting.Builder()
            .name("notify-status")
            .description("Send a periodic status: uptime, blocks, BPS, health, coordinates.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        statusInterval = sg.add(new IntSetting.Builder()
            .name("status-interval")
            .description("Minutes between status messages.")
            .defaultValue(15)
            .min(1)
            .sliderRange(1, 240)
            .visible(() -> !url.get().isBlank() && notifyStatus.get())
            .build());

        chatKeywords = sg.add(new StringListSetting.Builder()
            .name("chat-keywords")
            .description("Extra words that count as being about you. Your own name always counts and does not need listing.")
            .defaultValue(List.of())
            .visible(() -> !url.get().isBlank() && notifyChat.get())
            .build());

        chatContextLines = sg.add(new IntSetting.Builder()
            .name("chat-context-lines")
            .description("Recent chat lines attached to alerts, so 'stop' arrives with the three lines that led to it. 0 turns context off. Routine status messages never carry it.")
            .defaultValue(10)
            .min(0)
            .sliderRange(0, 25)
            .visible(() -> !url.get().isBlank())
            .build());

        screenshotStatus = sg.add(new BoolSetting.Builder()
            .name("screenshot-status")
            .description("Attach a screenshot to the periodic status.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        screenshotAlerts = sg.add(new BoolSetting.Builder()
            .name("screenshot-alerts")
            .description("Attach a screenshot to alerts. A picture of the moment a staff member messaged you says more than any text the addon can assemble.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        screenshotInventory = sg.add(new BoolSetting.Builder()
            .name("screenshot-inventory")
            .description("Also attach a shot of the inventory GUI. Opens the inventory for one frame and closes it — the same packets a player pressing E produces — so mining pauses for a tick or two.")
            .defaultValue(false)
            .visible(() -> !url.get().isBlank() && (screenshotStatus.get() || screenshotAlerts.get()))
            .build());

        quality = sg.add(new EnumSetting.Builder<Quality>()
            .name("screenshot-quality")
            .description("Low 854px, Medium 1280px, High 1920px. Medium keeps a frame in the low hundreds of kilobytes.")
            .defaultValue(Quality.Medium)
            .visible(() -> !url.get().isBlank() && (screenshotStatus.get() || screenshotAlerts.get()))
            .build());
    }

    /** Resolve the settings into the dispatcher's view of them. */
    public WebhookDispatcher.Config config() {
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

        return new WebhookDispatcher.Config(
            url.get(),
            mention.get(),
            mentionFrom.get(),
            enabled,
            screenshotStatus.get(),
            screenshotAlerts.get(),
            screenshotInventory.get(),
            chatContextLines.get());
    }

    public String url() {
        return url.get();
    }

    public boolean statusEnabled() {
        return notifyStatus.get();
    }

    public int statusIntervalMinutes() {
        return statusInterval.get();
    }

    public double lowHealth() {
        return lowHealth.get();
    }

    public boolean stuckEnabled() {
        return notifyStuck.get();
    }

    public int stuckMinutes() {
        return stuckMinutes.get();
    }

    public boolean sessionEnabled() {
        return notifySession.get();
    }

    public boolean chatEnabled() {
        return notifyChat.get();
    }

    public List<String> chatKeywords() {
        return chatKeywords.get();
    }

    public int chatContextLines() {
        return chatContextLines.get();
    }

    public WebhookNotifier.ImageQuality imageQuality() {
        return quality.get().toImageQuality();
    }
}
```

- [ ] **Step 2: Verify it compiles**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build -x test`
Expected: BUILD SUCCESSFUL.

**If `StringListSetting.Builder` rejects `defaultValue(List.of())`,** use `new java.util.ArrayList<>()` instead — Meteor's list settings are mutated in place by the GUI and an immutable default throws on first edit.

- [ ] **Step 3: Run the suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test`
Expected: BUILD SUCCESSFUL, 359 tests.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/webhook/WebhookSettings.java
git commit -m "feat(superminer): WebhookSettings — the Webhook setting group

Kept out of SuperMiner.java, which is already past 5000 lines; the module
gains one field instead of three hundred lines."
```

---

### Task 12: `DisconnectEvent` and the mixin that posts it

**Files:**
- Create: `src/main/java/ru/smole/addon/event/network/DisconnectEvent.java`
- Create: `src/main/java/ru/smole/addon/mixin/network/ClientCommonNetworkHandlerMixin.java`
- Modify: `src/main/resources/smole-addon.json`

**Interfaces:**
- Consumes: nothing.
- Produces: `ru.smole.addon.event.network.DisconnectEvent` with `String getReason()` (Lombok `@Data`).

**Why a new mixin rather than the existing one:** `onDisconnected(DisconnectionInfo)` is declared on `ClientCommonNetworkHandler`, not on `ClientPlayNetworkHandler`, and Mixin cannot inject into a method a target class merely inherits. Targeting `onDisconnected` rather than `onDisconnect(DisconnectS2CPacket)` is deliberate — the former also fires on timeouts and lost connections, which is exactly what an unattended client needs reported.

- [ ] **Step 1: Write the event**

```java
package ru.smole.addon.event.network;

import lombok.Data;
import lombok.RequiredArgsConstructor;

/** The connection ended — kicked, timed out, or dropped. Carries the server's reason. */
@RequiredArgsConstructor
@Data
public class DisconnectEvent {

    private final String reason;
}
```

- [ ] **Step 2: Write the mixin**

```java
package ru.smole.addon.mixin.network;

import meteordevelopment.meteorclient.MeteorClient;
import net.minecraft.client.network.ClientCommonNetworkHandler;
import net.minecraft.network.DisconnectionInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.smole.addon.event.network.DisconnectEvent;

/**
 * Publishes the disconnect reason.
 *
 * <p>Targets {@code ClientCommonNetworkHandler} because that is where
 * {@code onDisconnected} is declared — {@code ClientPlayNetworkHandler} inherits it
 * without overriding, and Mixin cannot inject into an inherited method. Injecting here
 * also covers timeouts and lost connections, not just server-sent kicks.
 *
 * <p>Netty thread. Posts and returns; whoever listens is responsible for not touching
 * the world from here.
 */
@Mixin(ClientCommonNetworkHandler.class)
public abstract class ClientCommonNetworkHandlerMixin {

    @Inject(method = "onDisconnected", at = @At("HEAD"))
    private void onDisconnected(DisconnectionInfo info, CallbackInfo ci) {
        String reason = info == null || info.reason() == null ? "" : info.reason().getString();
        MeteorClient.EVENT_BUS.post(new DisconnectEvent(reason));
    }
}
```

- [ ] **Step 3: Register the mixin**

Edit `src/main/resources/smole-addon.json` — add `"network.ClientCommonNetworkHandlerMixin"` to the `mixins` array, after `"network.ClientPlayNetworkHandlerMixin"`:

```json
{
  "required": true,
  "minVersion": "0.8",
  "package": "ru.smole.addon.mixin",
  "compatibilityLevel": "JAVA_8",
  "mixins": [
    "IMinecraftClientAccessor",
    "IKeyBindingAccessor",
    "hud.BossBarHudAccessor",
    "hud.InGameHudMixin",
    "render.EntityRendererMixin",
    "network.ClientCommonNetworkHandlerMixin",
    "network.ClientPlayNetworkHandlerMixin",
    "network.ClientPlayerInteractionManagerMixin",
    "meteor.DefaultSettingsWidgetFactoryMixin"
  ]
}
```

- [ ] **Step 4: Verify it compiles and the suite is green**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL, 359 tests.

A mixin that fails to apply does not break the build — it fails at runtime. Confirm the class name and method name resolve by checking the build produced no Mixin warnings in its output.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/event/network/DisconnectEvent.java src/main/java/ru/smole/addon/mixin/network/ClientCommonNetworkHandlerMixin.java src/main/resources/smole-addon.json
git commit -m "feat(addon): DisconnectEvent published from ClientCommonNetworkHandler

onDisconnected is declared on the common handler, so it cannot be injected
through the existing play-handler mixin. Targeting it also covers timeouts
and lost connections, not only server-sent kicks."
```

---

### Task 13: Wire it into `SuperMiner`

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java`

**Interfaces:**
- Consumes: everything from Tasks 1–12.
- Produces: nothing further tasks depend on. This is the last task.

- [ ] **Step 1: Add the setting group and fields**

Add imports:

```java
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;

import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import ru.smole.addon.event.network.DisconnectEvent;
import ru.smole.addon.feature.superminer.webhook.ChatWatch;
import ru.smole.addon.feature.superminer.webhook.DiscordTransport;
import ru.smole.addon.feature.superminer.webhook.GameScreenshotSource;
import ru.smole.addon.feature.superminer.webhook.HealthWatch;
import ru.smole.addon.feature.superminer.webhook.NotifyEvent;
import ru.smole.addon.feature.superminer.webhook.NotifyKind;
import ru.smole.addon.feature.superminer.webhook.ScreenshotSource;
import ru.smole.addon.feature.superminer.webhook.SessionStats;
import ru.smole.addon.feature.superminer.webhook.Severity;
import ru.smole.addon.feature.superminer.webhook.WebhookDispatcher;
import ru.smole.addon.feature.superminer.webhook.WebhookNotifier;
import ru.smole.addon.feature.superminer.webhook.WebhookSettings;
```

Add the group after `sgFailsafe` (`SuperMiner.java:236`):

```java
    private final SettingGroup sgWebhook = settings.createGroup("Webhook");
```

Delete the `webhookUrl` and `webhookMention` settings from the `Failsafe` group (`SuperMiner.java:832-845`) — they now live in `WebhookSettings`.

Add the fields, near `failsafeLayer` (`SuperMiner.java:1075`):

```java
    // --- Webhook ---
    //
    // The module publishes facts; every judgement about what to do with them lives
    // in the webhook package. See WebhookDispatcher for why the rate limits are
    // per-kind and not one shared window.

    private final WebhookSettings webhookSettings = new WebhookSettings(sgWebhook);

    /** How many chat lines to keep. Larger than the maximum context setting so
     *  raising that setting mid-session still has history to draw on. */
    private static final int CHAT_RING = 64;
    /** Frames stop arriving entirely when the window is minimised; give up after
     *  this and send the text. */
    private static final long SHOT_DEADLINE_MS = 2_000L;
    /** Re-arm band for the low-health report, in HP. */
    private static final double LOW_HEALTH_HYSTERESIS = 2.0;

    private final ChatWatch chatWatch = new ChatWatch(CHAT_RING);
    private final SessionStats sessionStats = new SessionStats();
    private final HealthWatch healthWatch = new HealthWatch();
    private final DiscordTransport webhookHttp = new DiscordTransport();

    private GameScreenshotSource screenshotSource;
    private WebhookNotifier notifier;
    private long lastStatusMs;
```

- [ ] **Step 2: Build the notifier lazily and reset it on toggle**

Add these two helpers near `failsafeConfig()` (`SuperMiner.java:4978`):

```java
    /** Built on first use because it needs {@code mc}, which is not available at
     *  field-initialisation time. */
    private WebhookNotifier notifier() {
        if (notifier == null) {
            screenshotSource = new GameScreenshotSource(mc, SHOT_DEADLINE_MS);
            notifier = new WebhookNotifier(
                new WebhookDispatcher(),
                screenshotSource,
                // Off the game thread: an HTTP round trip on the client thread would
                // stall the tick, and a stalled tick is its own tell.
                (url, contentType, body, nowMs) -> MeteorExecutor.execute(
                    () -> webhookHttp.post(url, contentType, body, nowMs)),
                new WebhookNotifier.Context() {
                    @Override
                    public java.util.List<String> chatContext(int lines) {
                        return chatWatch.lastLines(lines);
                    }

                    @Override
                    public String footer() {
                        String server = mc.getCurrentServerEntry() != null
                            ? mc.getCurrentServerEntry().address : "singleplayer";
                        String who = mc.player != null ? mc.player.getGameProfile().getName() : "?";
                        return server + " — " + who;
                    }

                    @Override
                    public String isoTimestamp(long nowMs) {
                        return Instant.ofEpochMilli(nowMs).toString();
                    }
                },
                MeteorExecutor::execute,
                () -> "smole" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
        }
        return notifier;
    }

    /** Publish a fact. Everything about whether and how it is delivered is decided
     *  inside the webhook package. */
    private void notify(NotifyEvent event) {
        if (webhookSettings.url().isBlank()) return;
        notifier().post(event, webhookSettings.config(), webhookSettings.imageQuality(), nowMs());
    }
```

- [ ] **Step 3: Hook the lifecycle**

At the **end** of `onActivate()` (`SuperMiner.java:1225`, after the existing body):

```java
        long now = nowMs();
        sessionStats.start(now);
        healthWatch.reset();
        chatWatch.clear();
        lastStatusMs = now;
        notifier().reset();
        if (webhookSettings.sessionEnabled()) {
            notify(NotifyEvent.of(NotifyKind.SESSION_START,
                "SuperMiner started", "Mining has begun.").withoutScreenshot());
        }
```

At the **start** of `onDeactivate()` (`SuperMiner.java:1334`, before the existing body):

```java
        if (webhookSettings.sessionEnabled()) {
            long now = nowMs();
            notify(NotifyEvent.of(NotifyKind.SESSION_END, "SuperMiner stopped",
                    "The session has ended.")
                .withoutScreenshot()
                .withFields(sessionFields(now)));
        }
```

And add the shared field builder next to `notify(...)`:

```java
    private java.util.List<NotifyEvent.Field> sessionFields(long nowMs) {
        long uptime = sessionStats.uptimeMs(nowMs);
        return java.util.List.of(
            new NotifyEvent.Field("Uptime",
                String.format(java.util.Locale.ROOT, "%d min", uptime / 60_000L), true),
            new NotifyEvent.Field("Blocks", Integer.toString(sessionStats.blocksBroken()), true),
            new NotifyEvent.Field("BPS",
                String.format(java.util.Locale.ROOT, "%.1f", sessionStats.bps(nowMs)), true),
            new NotifyEvent.Field("Position",
                String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f",
                    sessionStats.lastX(), sessionStats.lastY(), sessionStats.lastZ()), true));
    }
```

- [ ] **Step 4: Count breaks and drive the per-tick sources**

At `SuperMiner.java:1591`, inside the existing `if (mc.world.getBlockState(w).isAir()) {` block, after `brokeThisTick = true;`, add:

```java
                sessionStats.recordBreak(nowMs());
```

In `onTick(TickEvent.Pre)`, immediately after the `if (mc.player == null || mc.world == null) return;` guard (`SuperMiner.java:1504`), add:

```java
        long webhookNow = nowMs();
        if (screenshotSource != null) screenshotSource.tick(webhookNow);
        sessionStats.recordPosition(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        pollWebhookSources(webhookNow);
```

Then add the poller next to `notify(...)`:

```java
    /** The webhook sources that are polled rather than pushed. */
    private void pollWebhookSources(long nowMs) {
        if (webhookSettings.url().isBlank()) return;

        switch (healthWatch.poll(mc.player.getHealth(),
                webhookSettings.lowHealth(), LOW_HEALTH_HYSTERESIS)) {
            case DEATH -> notify(NotifyEvent.of(NotifyKind.DEATH, "You died",
                String.format(java.util.Locale.ROOT, "at %.0f %.0f %.0f",
                    sessionStats.lastX(), sessionStats.lastY(), sessionStats.lastZ())));
            case LOW_HEALTH -> notify(NotifyEvent.of(NotifyKind.LOW_HEALTH, "Low health",
                String.format(java.util.Locale.ROOT, "%.1f HP left", mc.player.getHealth())));
            case NONE -> { }
        }

        if (webhookSettings.stuckEnabled()
            && sessionStats.stuckNow(nowMs, webhookSettings.stuckMinutes() * 60_000L)) {
            notify(NotifyEvent.of(NotifyKind.STUCK, "Not mining",
                    "No block has broken in " + webhookSettings.stuckMinutes() + " min.")
                .withFields(sessionFields(nowMs)));
        }

        if (webhookSettings.statusEnabled()
            && nowMs - lastStatusMs >= webhookSettings.statusIntervalMinutes() * 60_000L) {
            lastStatusMs = nowMs;
            notify(NotifyEvent.of(NotifyKind.STATUS, "SuperMiner status",
                    String.format(java.util.Locale.ROOT, "%.1f HP · %.0f food",
                        mc.player.getHealth(),
                        (float) mc.player.getHungerManager().getFoodLevel()))
                .withFields(sessionFields(nowMs)));
        }
    }
```

- [ ] **Step 5: Publish the failsafe trip**

In `onTick`, replace the block at `SuperMiner.java:1515-1521` with:

```java
        FailsafeType tripped = failsafeLayer == null ? null
            : failsafeLayer.tick(failsafeConfig(), failsafeNow);
        if (tripped != null) {
            boolean disabling = failsafe.get() && failsafeReaction.get() == FailsafeReaction.Disable;
            notify(NotifyEvent.of(NotifyKind.FAILSAFE,
                    "Failsafe: " + tripped.label(),
                    "Reaction: " + failsafeReaction.get())
                // A failsafe that ends the session outranks one that pauses it: the
                // first needs someone at the keyboard, the second recovers alone.
                .withSeverity(disabling ? Severity.CRITICAL : Severity.WARN)
                .withFields(sessionFields(failsafeNow)));
            if (disabling) {
                standDown();
                toggle();
                return;
            }
        }
```

- [ ] **Step 6: Hook chat and disconnect**

Add next to the other `@EventHandler` methods (`SuperMiner.java:5003`):

```java
    /** Client thread. Every line is remembered; only some are worth reporting. */
    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        String line = event.getMessage().getString();
        chatWatch.record(line);

        if (!webhookSettings.chatEnabled() || webhookSettings.url().isBlank()) return;
        if (mc.player == null) return;

        String self = mc.player.getGameProfile().getName();
        if (ChatWatch.isAboutMe(line, self, webhookSettings.chatKeywords())) {
            notify(NotifyEvent.of(NotifyKind.CHAT_MENTION, "Mentioned in chat", line));
        }
    }

    /** Netty thread. WebhookNotifier.post is synchronised, and this path deliberately
     *  does not wait for a tick — there may not be another one. */
    @EventHandler
    private void onDisconnect(DisconnectEvent event) {
        notify(NotifyEvent.of(NotifyKind.DISCONNECT, "Disconnected",
                event.getReason() == null || event.getReason().isBlank()
                    ? "No reason given." : event.getReason())
            .withFields(sessionFields(nowMs())));
    }

    /** The world went away. Nothing to capture any more, so release the camera state
     *  the same way a deactivate would. */
    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        chatWatch.clear();
    }
```

- [ ] **Step 7: Drive the capture from the render pass**

In `onRender(Render3DEvent)` (`SuperMiner.java:5033`), after `applyRotationFrame();`, add:

```java
        if (screenshotSource != null) screenshotSource.onRender();
```

- [ ] **Step 8: Build and run the full suite**

Run: `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build`
Expected: BUILD SUCCESSFUL, 359 tests, 0 failures.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): wire the Webhook group into the module

SuperMiner publishes facts and holds no opinion on delivery. The failsafe
trip, chat mentions, disconnects, death, low health, stuck and the status
heartbeat all route through WebhookNotifier.post."
```

---

## Verification after implementation

Unit tests cannot reach the two parts that touch the world. Run these in-game, in order, per the spec's verification section:

1. Toggle SuperMiner on with a valid `webhook-url` → a **session start** message arrives. This proves the URL and channel permissions while you are still at the keyboard.
2. Wait one `status-interval` → the **heartbeat** arrives with a legible screenshot and plausible uptime, blocks, BPS and coordinates.
3. Enable `screenshot-inventory`, wait for the next heartbeat → a **second image** shows the inventory GUI, and mining resumes within a tick or two without dropping a held key.
4. Trip a failsafe deliberately (have someone rotate you, or set `failsafe-player-radius` high and walk a second account over) → the **alert** arrives with a screenshot and the chat context field.
5. Minimise the window across a heartbeat → the **text-only** version arrives rather than nothing. This is the delivery invariant, and it is the one most likely to regress silently.
6. Get kicked, or `/kick` yourself from another account → the **disconnect** message arrives carrying the server's reason.

## Known gaps, recorded deliberately

- **Chat mention on custom server formats.** `ChatWatch.isAboutMe` rejects our own messages only in the vanilla `<Name> text` form. A server formatting chat as `[VIP] Name: text` will read the operator's own messages back as mentions. Documented in the class; the honest fix is correlating against `SendMessageEvent`, which is out of scope here.
- **The moved `webhook-url` loses its saved value.** Meteor deserialises settings by group name, so a URL previously saved under `Failsafe` is not found under `Webhook` and must be pasted once. A migration for one string is not worth the code.
- **Two-way control is not built.** `!pause` / `!status` from Discord needs a bot token and a polling loop; a webhook cannot receive. Deferred to its own spec.
