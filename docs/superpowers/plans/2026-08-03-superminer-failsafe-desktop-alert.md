# SuperMiner failsafe desktop alert — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Pop a native OS notification with a sound on the player's own machine whenever a SuperMiner failsafe trips, so an operator whose game is minimised finds out immediately.

**Architecture:** Two small classes in a new package `ru.smole.addon.desktop`. `DesktopCommand` is pure static — OS detection, string sanitisation, and argv construction. `DesktopNotifier` holds the debounce, routes by OS, and hands the argv to an injected launcher (`ProcessBuilder` in production, a capturing list in tests). One boolean setting in the Failsafe group and one call in `MinerNotifications.failsafeTripped()` wire it up; `SuperMiner.java` is not touched.

**Tech Stack:** Java 17 target, JUnit 5, Meteor Client settings API, `java.lang.ProcessBuilder`. No new dependencies.

**Spec:** `docs/superpowers/specs/2026-08-03-superminer-failsafe-desktop-alert-design.md`

**Coordinate with the failsafe hardening pass.** `87dc8d3` landed a second, independent
spec — `2026-08-03-superminer-failsafe-hardening-design.md` — that adds failsafe triggers
(chat, server-opened GUI), rescopes the teleport check, and escalates `Pause` to `Disable`
on repeated trips. It is documentation only so far, but when it is implemented it lands in
two of the same places as Task 3: new settings in `sgFailsafe` (same insertion region as
`failsafe-desktop-alert`) and, for the escalation, `FailsafeReaction.java` (the file whose
javadoc Step 6 corrects). Land these in either order, but expect to merge those two hunks
by hand. Nothing else overlaps — new `FailsafeType` values need no change here, because
the alert body is built from `tripped.label()` and covers whatever the enum grows.

## Global Constraints

- **Build with JDK 21.** The machine's default is JDK 25, which breaks Lombok. Every Gradle command in this plan is prefixed `JAVA_HOME=$(/usr/libexec/java_home -v 21)`.
- **Never load an AWT class on any code path.** Minecraft runs on macOS under `-XstartOnFirstThread`; initialising `java.awt.Toolkit` / `SystemTray` from a mod there risks hanging the client. That includes `Toolkit.getDefaultToolkit().beep()`.
- **No new Gradle dependencies.** JDK and Meteor APIs only.
- **Nothing to register.** Only mixins go in `src/main/resources/smole-addon.json`, and only modules go in `SmoleAddon.onInitialize()`. This feature adds neither, so both files stay untouched.
- **Logging is `SmoleAddon.LOG` at `warn`, never `debug`.** A Minecraft client logs at INFO, so a swallowed error logged at `debug` is an invisible error.
- **Sanitised body charset, exactly:** ASCII letters, ASCII digits, and the characters `` -_.,:()+ `` plus the em dash `—`. Everything else is dropped. Cap 200 characters. The em dash is a literal `—` in the source, not an escape — `build.gradle:48-50` sets `options.encoding("UTF-8")` on every `JavaCompile`, so it round-trips. Do not "fix" it into a hyphen; the failsafe body reads `label() + " — " + reaction`.
- **Debounce: 60 000 ms.**
- **Fixed title string: `SuperMiner failsafe`. Fixed macOS sound: `Sosumi`.**
- Test naming follows the repo convention — lowercase `snake_case` sentences, e.g. `someone_walking_past_never_trips_it`, and a comment stating *why* the behaviour matters where it is not obvious.

## File Structure

| File | Responsibility |
|---|---|
| `src/main/java/ru/smole/addon/desktop/DesktopCommand.java` | **Create.** Pure: `Os` enum, `detect`, `sanitize`, `argv`. No state, no I/O. |
| `src/main/java/ru/smole/addon/desktop/DesktopNotifier.java` | **Create.** Debounce + OS routing + the default `ProcessBuilder` launcher and its executor. |
| `src/test/java/ru/smole/addon/desktop/DesktopCommandTest.java` | **Create.** Task 1. |
| `src/test/java/ru/smole/addon/desktop/DesktopNotifierTest.java` | **Create.** Task 2. |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` | **Modify.** One field, one builder, in the Failsafe group. |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java` | **Modify.** Own the notifier, reset it per session, fire it in `failsafeTripped`. |
| `src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeReaction.java` | **Modify.** Javadoc correction only. |

---

### Task 1: `DesktopCommand` — the pure boundary

Everything that turns "a failsafe called *forced rotation* tripped" into an argv array a
shell never sees. Split out from the notifier precisely because it is pure and therefore
cheap to test exhaustively.

**Files:**
- Create: `src/main/java/ru/smole/addon/desktop/DesktopCommand.java`
- Test: `src/test/java/ru/smole/addon/desktop/DesktopCommandTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces, all `public static` on the final class `DesktopCommand`:
  - `enum Os { MAC, WINDOWS, LINUX, UNKNOWN }` — nested, referenced elsewhere as `DesktopCommand.Os`
  - `Os detect(String osName)` — null-safe
  - `String sanitize(String raw)` — null-safe, returns `""` for null
  - `List<String> argv(Os os, String title, String body)` — returns `List.of()` for `Os.UNKNOWN`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/desktop/DesktopCommandTest.java`:

```java
package ru.smole.addon.desktop;

import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.desktop.DesktopCommand.Os;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopCommandTest {

    @Test
    void detects_the_three_platforms_and_gives_up_on_anything_else() {
        assertEquals(Os.MAC, DesktopCommand.detect("Mac OS X"));
        assertEquals(Os.WINDOWS, DesktopCommand.detect("Windows 11"));
        assertEquals(Os.LINUX, DesktopCommand.detect("Linux"));
        assertEquals(Os.UNKNOWN, DesktopCommand.detect("SunOS"));
        assertEquals(Os.UNKNOWN, DesktopCommand.detect(null));
    }

    @Test
    void sanitize_drops_every_character_that_could_close_a_string_literal() {
        // There is no shell on any path, so this is not about shell injection: osascript
        // parses its argument as AppleScript and powershell parses its own as PowerShell,
        // and a quote, backslash, newline or semicolon escapes the literal it sits in.
        assertEquals("ok", DesktopCommand.sanitize("o\"k"));
        assertEquals("ok", DesktopCommand.sanitize("o'k"));
        assertEquals("ok", DesktopCommand.sanitize("o\\k"));
        assertEquals("ok", DesktopCommand.sanitize("o\nk"));
        assertEquals("ok", DesktopCommand.sanitize("o;k"));
        assertEquals("", DesktopCommand.sanitize(null));
    }

    @Test
    void sanitize_keeps_what_a_failsafe_body_is_actually_made_of() {
        // FailsafeType.label() + " — " + FailsafeReaction. The em dash must survive.
        assertEquals("forced rotation — Pause",
            DesktopCommand.sanitize("forced rotation — Pause"));
        assertEquals("player nearby — AlertOnly",
            DesktopCommand.sanitize("player nearby — AlertOnly"));
    }

    @Test
    void sanitize_caps_the_body() {
        assertEquals(200, DesktopCommand.sanitize("a".repeat(500)).length());
    }

    @Test
    void mac_puts_the_whole_applescript_in_one_argument() {
        List<String> argv = DesktopCommand.argv(Os.MAC, "SuperMiner failsafe", "teleport");
        assertEquals(3, argv.size());
        assertEquals("osascript", argv.get(0));
        assertEquals("-e", argv.get(1));
        assertEquals("display notification \"teleport\""
            + " with title \"SuperMiner failsafe\""
            + " sound name \"Sosumi\"", argv.get(2));
    }

    @Test
    void windows_runs_powershell_without_a_profile_and_plays_a_sound() {
        List<String> argv = DesktopCommand.argv(Os.WINDOWS, "SuperMiner failsafe", "teleport");
        assertEquals("powershell", argv.get(0));
        // A user profile can print into the pipe or just make the spawn slow.
        assertTrue(argv.contains("-NoProfile"), "must not load a user profile");
        assertTrue(argv.contains("-Command"), "the script is passed inline, not as a file");
        String script = argv.get(argv.size() - 1);
        assertTrue(script.contains("SystemSounds"), "the sound is the whole point");
        assertTrue(script.contains("ShowBalloonTip"));
        assertTrue(script.contains("'teleport'"));
        assertTrue(script.contains("'SuperMiner failsafe'"));
    }

    @Test
    void linux_asks_for_critical_urgency() {
        List<String> argv = DesktopCommand.argv(Os.LINUX, "SuperMiner failsafe", "teleport");
        assertEquals(List.of("notify-send", "-u", "critical", "SuperMiner failsafe", "teleport"),
            argv);
    }

    @Test
    void an_unknown_platform_yields_nothing_to_run() {
        assertTrue(DesktopCommand.argv(Os.UNKNOWN, "SuperMiner failsafe", "teleport").isEmpty());
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*DesktopCommandTest*"
```

Expected: compilation failure — `package ru.smole.addon.desktop does not exist`.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/desktop/DesktopCommand.java`:

```java
package ru.smole.addon.desktop;

import java.util.List;
import java.util.Locale;

/**
 * Turns a failsafe report into an argv array for the platform's own notification
 * command. Pure and stateless — every judgement about <em>whether</em> to notify
 * lives in {@link DesktopNotifier}.
 *
 * <p>An external process rather than {@code java.awt.SystemTray}: Minecraft runs on
 * macOS under {@code -XstartOnFirstThread}, which hands the process's first thread to
 * GLFW, and AWT wants that same thread for its own event loop. Initialising AWT from a
 * mod under that flag risks hanging the client. The CLI route also gets the sound for
 * free, which {@code SystemTray} has no way to produce.
 */
public final class DesktopCommand {

    public enum Os { MAC, WINDOWS, LINUX, UNKNOWN }

    /** Long enough for any failsafe line, short enough that nothing can flood a toast. */
    private static final int MAX_BODY = 200;

    /** Everything a failsafe body legitimately contains, and nothing that can close a
     *  string literal in either AppleScript or PowerShell. */
    private static final String PUNCTUATION = " -_.,:()+—";

    private DesktopCommand() {
    }

    public static Os detect(String osName) {
        if (osName == null) return Os.UNKNOWN;
        String name = osName.toLowerCase(Locale.ROOT);
        if (name.startsWith("mac")) return Os.MAC;
        if (name.startsWith("windows")) return Os.WINDOWS;
        if (name.contains("linux")) return Os.LINUX;
        return Os.UNKNOWN;
    }

    /**
     * Whitelist filter. The body is built from closed enums today, so nothing hostile
     * can reach it — this belongs to the boundary, not to the current caller.
     */
    public static String sanitize(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length() && out.length() < MAX_BODY; i++) {
            char c = raw.charAt(i);
            if (allowed(c)) out.append(c);
        }
        return out.toString();
    }

    private static boolean allowed(char c) {
        if (c >= 'a' && c <= 'z') return true;
        if (c >= 'A' && c <= 'Z') return true;
        if (c >= '0' && c <= '9') return true;
        return PUNCTUATION.indexOf(c) >= 0;
    }

    /** Empty when the platform has no command we know — the caller launches nothing. */
    public static List<String> argv(Os os, String title, String body) {
        String t = sanitize(title);
        String b = sanitize(body);
        return switch (os) {
            case MAC -> List.of("osascript", "-e",
                "display notification \"" + b + "\""
                    + " with title \"" + t + "\""
                    + " sound name \"Sosumi\"");
            case WINDOWS -> List.of("powershell", "-NoProfile", "-NonInteractive",
                "-WindowStyle", "Hidden", "-Command", powershell(t, b));
            case LINUX -> List.of("notify-send", "-u", "critical", t, b);
            case UNKNOWN -> List.of();
        };
    }

    /**
     * A {@code NotifyIcon} balloon rather than a WinRT toast: Windows 10 and 11 render
     * the balloon as a normal toast by themselves, and it needs no registered AppID,
     * which the WinRT path does. Execution policy governs script <em>files</em>, not
     * {@code -Command}, so this runs on a stock machine.
     */
    private static String powershell(String title, String body) {
        return "Add-Type -AssemblyName System.Windows.Forms,System.Drawing; "
            + "[System.Media.SystemSounds]::Exclamation.Play(); "
            + "$n=New-Object System.Windows.Forms.NotifyIcon; "
            + "$n.Icon=[System.Drawing.SystemIcons]::Warning; "
            + "$n.Visible=$true; "
            + "$n.ShowBalloonTip(10000,'" + title + "','" + body + "',"
            + "[System.Windows.Forms.ToolTipIcon]::Warning); "
            + "Start-Sleep -Seconds 6; "
            + "$n.Dispose()";
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*DesktopCommandTest*"
```

Expected: PASS, 8 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/desktop/DesktopCommand.java \
        src/test/java/ru/smole/addon/desktop/DesktopCommandTest.java
git commit -m "feat(desktop): argv builder for native OS notifications"
```

---

### Task 2: `DesktopNotifier` — debounce and dispatch

**Files:**
- Create: `src/main/java/ru/smole/addon/desktop/DesktopNotifier.java`
- Test: `src/test/java/ru/smole/addon/desktop/DesktopNotifierTest.java`

**Interfaces:**
- Consumes from Task 1: `DesktopCommand.Os`, `DesktopCommand.argv(Os, String, String)`.
- Produces, on the final class `DesktopNotifier`:
  - `public static final long DEBOUNCE_MS` — value `60_000L`
  - `public DesktopNotifier(DesktopCommand.Os os, java.util.function.Consumer<java.util.List<String>> launcher)`
  - `public static DesktopNotifier createDefault()` — detects the OS from `System.getProperty("os.name")` and uses the `ProcessBuilder` launcher
  - `public void fire(String title, String body, long nowMs)`
  - `public void reset()`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/desktop/DesktopNotifierTest.java`:

```java
package ru.smole.addon.desktop;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.desktop.DesktopCommand.Os;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopNotifierTest {

    private final List<List<String>> launched = new ArrayList<>();

    private DesktopNotifier notifier(Os os) {
        return new DesktopNotifier(os, launched::add);
    }

    @Test
    void one_commit_launches_one_command_carrying_the_sanitised_body() {
        notifier(Os.MAC).fire("SuperMiner failsafe", "forced\"rotation", 0L);
        assertEquals(1, launched.size());
        assertTrue(launched.get(0).get(2).contains("forcedrotation"),
            "the body reaches the command, minus the quote");
    }

    @Test
    void a_persisting_failsafe_still_only_toasts_once() {
        // FailsafeArbiter.poll clears the queue on commit but arms no cooldown, and under
        // AlertOnly the miner keeps mining — so someone standing on you satisfies
        // ProximityProbe's hold over and over. One staff check, one toast.
        DesktopNotifier n = notifier(Os.MAC);
        n.fire("SuperMiner failsafe", "player nearby", 0L);
        n.fire("SuperMiner failsafe", "player nearby", 5_000L);
        n.fire("SuperMiner failsafe", "player nearby", DesktopNotifier.DEBOUNCE_MS - 1);
        assertEquals(1, launched.size());
    }

    @Test
    void a_second_check_after_the_window_does_toast() {
        DesktopNotifier n = notifier(Os.MAC);
        n.fire("SuperMiner failsafe", "teleport", 0L);
        n.fire("SuperMiner failsafe", "teleport", DesktopNotifier.DEBOUNCE_MS);
        assertEquals(2, launched.size());
    }

    @Test
    void a_suppressed_commit_does_not_extend_its_own_window() {
        // Otherwise a detector firing every tick would hold its own gate shut forever —
        // the same trap AlertDispatcher documents for the per-kind rate limits.
        DesktopNotifier n = notifier(Os.MAC);
        n.fire("SuperMiner failsafe", "teleport", 0L);
        for (long t = 1_000L; t < DesktopNotifier.DEBOUNCE_MS; t += 1_000L) {
            n.fire("SuperMiner failsafe", "teleport", t);
        }
        n.fire("SuperMiner failsafe", "teleport", DesktopNotifier.DEBOUNCE_MS);
        assertEquals(2, launched.size(), "the window must run from the last LAUNCH");
    }

    @Test
    void reset_reopens_the_window_so_a_fresh_session_is_never_silenced() {
        DesktopNotifier n = notifier(Os.MAC);
        n.fire("SuperMiner failsafe", "teleport", 0L);
        n.reset();
        n.fire("SuperMiner failsafe", "teleport", 1L);
        assertEquals(2, launched.size());
    }

    @Test
    void an_unsupported_platform_launches_nothing() {
        notifier(Os.UNKNOWN).fire("SuperMiner failsafe", "teleport", 0L);
        assertTrue(launched.isEmpty());
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*DesktopNotifierTest*"
```

Expected: compilation failure — `cannot find symbol: class DesktopNotifier`.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/desktop/DesktopNotifier.java`:

```java
package ru.smole.addon.desktop;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import ru.smole.addon.SmoleAddon;
import ru.smole.addon.desktop.DesktopCommand.Os;

/**
 * Fires a native OS notification, at most once per {@link #DEBOUNCE_MS}.
 *
 * <p>The launcher is injected so the decision half of this class is testable without
 * spawning anything; {@link #createDefault()} supplies the {@code ProcessBuilder} one.
 */
public final class DesktopNotifier {

    /**
     * One staff check, one toast. {@code FailsafeArbiter.poll} clears its queue on
     * commit but arms no cooldown, and under {@code AlertOnly} the miner keeps mining —
     * so a persisting condition, someone standing on you, re-commits indefinitely.
     */
    public static final long DEBOUNCE_MS = 60_000L;

    /**
     * Bounded and discarding: a burst must never be able to leave fifty PowerShell
     * processes queued behind a slow one. Daemon, so it can never hold the JVM open.
     */
    private static final ThreadPoolExecutor POOL = new ThreadPoolExecutor(
        0, 1, 30L, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(4),
        runnable -> {
            Thread t = new Thread(runnable, "smole-desktop-notify");
            t.setDaemon(true);
            return t;
        },
        new ThreadPoolExecutor.DiscardPolicy());

    private final Os os;
    private final Consumer<List<String>> launcher;

    private boolean everFired;
    private long lastFiredMs;

    public DesktopNotifier(Os os, Consumer<List<String>> launcher) {
        this.os = os;
        this.launcher = launcher;
    }

    public static DesktopNotifier createDefault() {
        return new DesktopNotifier(
            DesktopCommand.detect(System.getProperty("os.name")),
            DesktopNotifier::spawn);
    }

    public void fire(String title, String body, long nowMs) {
        // The window is only consulted, never advanced, by a suppressed call: a detector
        // firing every tick would otherwise hold its own gate shut forever.
        if (everFired && nowMs - lastFiredMs < DEBOUNCE_MS) return;

        List<String> argv = DesktopCommand.argv(os, title, body);
        if (argv.isEmpty()) return;

        everFired = true;
        lastFiredMs = nowMs;
        launcher.accept(argv);
    }

    /** Forget the window — call on module toggle. */
    public void reset() {
        everFired = false;
        lastFiredMs = 0L;
    }

    private static void spawn(List<String> argv) {
        POOL.execute(() -> {
            try {
                new ProcessBuilder(argv)
                    // Not redirectErrorStream, which merely merges the two: without a
                    // real DISCARD, PowerShell fills a pipe nobody reads and blocks.
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
                // Deliberately no waitFor: the game tick never waits on a process.
            } catch (Exception e) {
                // warn, not debug — a Minecraft client logs at INFO, so a debug line here
                // would make this an invisible failure.
                SmoleAddon.LOG.warn("[SuperMiner] desktop notification failed: {}", e.toString());
            }
        });
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew test --tests "*DesktopNotifierTest*"
```

Expected: PASS, 6 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/desktop/DesktopNotifier.java \
        src/test/java/ru/smole/addon/desktop/DesktopNotifierTest.java
git commit -m "feat(desktop): debounced native notification dispatch"
```

---

### Task 3: Wire it into the failsafe path

The setting, the call site, and the javadoc correction. No unit test: `Setting<Boolean>`
and `MinecraftClient` cannot be constructed outside a game, so the verification here is
that the whole suite still compiles and passes, plus the in-game check at the end.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` (field declaration after `failsafeWorldChangeCheck` at :113; builder after the `failsafeWorldChangeCheck` builder, which ends at :501)
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java` (imports; a field beside `healthWatch` at :63; `startSession` at :78; `failsafeTripped` at :119)
- Modify: `src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeReaction.java:15-16`

**Interfaces:**
- Consumes from Task 2: `DesktopNotifier.createDefault()`, `fire(String, String, long)`, `reset()`.
- Produces: `MinerSettings.failsafeDesktopAlert`, a `public final Setting<Boolean>`.

- [ ] **Step 1: Declare the setting field**

In `MinerSettings.java`, in the `// --- Failsafe ---` declaration block, immediately after
the `failsafeWorldChangeCheck` line:

```java
    public final Setting<Boolean> failsafeWorldChangeCheck;
    public final Setting<Boolean> failsafeDesktopAlert;
```

- [ ] **Step 2: Add the setting builder**

In the same file, immediately after the `failsafeWorldChangeCheck` builder's closing
`);` and before the `// --- Render ---` comment:

```java
        failsafeDesktopAlert = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-desktop-alert")
            .description("Pop a native OS notification with a sound when a failsafe trips — macOS Notification Center, Windows toast. Fires whatever the reaction is, and independently of the Discord notifications, so it works with no bot configured. This is the one that reaches you when the game is minimised.")
            .defaultValue(false)
            .visible(failsafe::get)
            .build()
        );
```

`defaultValue(false)`: this spawns an external process, which must never start happening
on its own for someone who merely downloaded the jar.

- [ ] **Step 3: Give `MinerNotifications` the notifier**

In `MinerNotifications.java`, add the import beside the other `ru.smole.addon` imports
(alphabetically, `desktop` sorts before `feature`):

```java
import ru.smole.addon.desktop.DesktopNotifier;
```

Add the field immediately after `private final HealthWatch healthWatch = new HealthWatch();`:

```java
    /**
     * The desktop alert is deliberately not part of the notify pipeline below: {@link
     * #notify} returns early whenever no bot can deliver, and "nobody configured a bot"
     * is exactly the case this feature exists for. Construction touches no Minecraft
     * state and cannot fail, so unlike {@code notifier} it needs no lazy builder.
     */
    private final DesktopNotifier desktop = DesktopNotifier.createDefault();
```

- [ ] **Step 4: Reset the debounce per session**

In `startSession`, add the reset immediately after `healthWatch.reset();`:

```java
    public void startSession(long nowMs) {
        sessionStats.start(nowMs);
        healthWatch.reset();
        desktop.reset();
        chatWatch.clear();
```

- [ ] **Step 5: Fire it from `failsafeTripped`**

Replace the body of `failsafeTripped` with:

```java
    public void failsafeTripped(FailsafeType tripped, boolean disabling, long nowMs) {
        // Before notify(), and outside it: that path returns early without a delivering
        // bot, and this alert has to reach someone sitting at the machine regardless.
        if (cfg.failsafeDesktopAlert.get()) {
            desktop.fire("SuperMiner failsafe",
                tripped.label() + " — " + cfg.failsafeReaction.get(), nowMs);
        }

        notify(NotifyEvent.of(NotifyKind.FAILSAFE,
                "Failsafe: " + tripped.label(),
                "Reaction: " + cfg.failsafeReaction.get())
            .withSeverity(disabling ? Severity.CRITICAL : Severity.WARN)
            .withFields(sessionFields(nowMs)));
    }
```

The existing javadoc above the method stays as it is.

- [ ] **Step 6: Correct the `FailsafeReaction` javadoc**

In `FailsafeReaction.java`, the `AlertOnly` comment promises a sound that never existed.
Replace lines 15-16:

```java
    /** Report only: chat line, Discord notification, and — with
     *  {@code failsafe-desktop-alert} on — a native OS notification with a sound.
     *  Mining continues. For tuning the thresholds against a live server before
     *  trusting the reaction. */
    AlertOnly
```

- [ ] **Step 7: Build and run the whole suite**

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew build
```

Expected: BUILD SUCCESSFUL, every test green (the pre-existing count plus the 14 added
here — 8 in `DesktopCommandTest`, 6 in `DesktopNotifierTest`). If `failsafeDesktopAlert` does not resolve in `MinerNotifications`, the field
declaration in Step 1 was placed outside the class or after the constructor.

- [ ] **Step 8: Smoke-test the command by hand**

This exercises the one thing the unit tests cannot: that the OS actually accepts the argv.
On macOS:

```bash
osascript -e 'display notification "forced rotation — Pause" with title "SuperMiner failsafe" sound name "Sosumi"'
```

Expected: a Notification Center banner with an audible chime. If the banner is silent,
check System Settings → Notifications → Script Editor and allow sounds. If nothing appears
at all, allow notifications for Script Editor there — this is a per-machine permission, not
a code defect.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java \
        src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeReaction.java
git commit -m "feat(superminer): desktop alert with sound when a failsafe trips"
```

---

## In-game verification (after Task 3)

Unit tests cannot prove the toast appears from inside a running client. Run:

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew runClient
```

1. Enable SuperMiner, set `failsafe` on, `failsafe-reaction` to `AlertOnly`, and turn on
   `failsafe-desktop-alert`. Confirm the setting only appears while `failsafe` is on.
2. Set `failsafe-player-nearby` on, have a second player stand on you past the hold, or
   trigger a teleport. Expect: the existing chat line **and** a native banner with sound.
3. Minimise the game and trip it again — the banner and sound must still arrive. This is
   the case the whole feature exists for.
4. Trip it twice inside 60 seconds — exactly one banner.
5. Turn `failsafe-desktop-alert` off and trip it again — chat line only, no banner.
6. Check `run/logs/latest.log` for `desktop notification failed`. Its absence is the pass.
