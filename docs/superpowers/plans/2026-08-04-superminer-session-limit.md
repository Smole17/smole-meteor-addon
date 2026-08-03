# SuperMiner session limit — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give SuperMiner an hours budget: when it runs out the module stops mining, types a configured list of commands, and switches itself off.

**Architecture:** Two pure, unit-tested classes carry all the judgement — `SessionLimitPolicy` (a budget that accumulates across activations) and `SessionEndSequence` (which command is due when). One runtime class, `SessionLimiter`, owns both and is the only place that touches Minecraft; `SuperMiner.onTick` consults it in one `switch`. Spec: `docs/superpowers/specs/2026-08-04-superminer-session-limit-design.md`.

**Tech Stack:** Java 21, Fabric + Meteor Client addon, JUnit 5, Gradle wrapper.

## Global Constraints

- **Build and test on JDK 21.** The machine default is JDK 25 and Lombok 1.18.30 fails on it. Every Gradle command in this plan therefore carries `-Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home"`.
- Pure policy classes live in `ru.smole.addon.feature.superminer`, runtime collaborators in `ru.smole.addon.feature.superminer.runtime`. Tests mirror the main tree under `src/test/java`.
- Time is `MinerClock.nowMs()` — `System.nanoTime()/1e6`, monotonic, **not** the epoch. Only differences may be taken.
- Setting names are kebab-case and are persistence keys: `session-limit-hours`, `session-end-commands`, group `Session`. Do not rename them later.
- The command list runs **only** when the hours run out. Not on a manual toggle, not on `/stop` from Discord, not on a failsafe `Disable`.
- Comments explain *why*, in the register of the surrounding code (see `LayerDwellPolicy` / `DescentDepthPolicy`). No decorative javadoc.

---

### Task 1: `SessionLimitPolicy` — the budget

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/SessionLimitPolicy.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/SessionLimitPolicyTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `SessionLimitPolicy` with `void onActivate(long nowMs)`, `void onDeactivate(long nowMs)`, `long elapsedMs(long nowMs)`, `boolean expired(long nowMs, long limitMs)`, `void reset(long nowMs)`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/SessionLimitPolicyTest.java`:

```java
package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionLimitPolicyTest {

    private static final long HOUR = 3_600_000L;

    @Test
    void expires_exactly_at_the_limit_not_before() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(1_000L);

        assertFalse(p.expired(1_000L + HOUR - 1L, HOUR));
        assertTrue(p.expired(1_000L + HOUR, HOUR));
    }

    @Test
    void spans_separated_by_a_deactivation_add_up() {
        // The /pause case: stopped and started again, the budget keeps its spend.
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);
        p.onDeactivate(40L * 60_000L);       // 40 min spent
        p.onActivate(90L * 60_000L);         // restarted 50 min later

        assertFalse(p.expired(110L * 60_000L - 1L, HOUR));  // 40 + 20 min, one ms short
        assertTrue(p.expired(110L * 60_000L, HOUR));        // 40 + 20 = 60 min
    }

    @Test
    void time_while_stopped_is_not_charged() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);
        p.onDeactivate(10L * 60_000L);

        assertEquals(10L * 60_000L, p.elapsedMs(5L * HOUR));
        assertFalse(p.expired(5L * HOUR, HOUR));
    }

    @Test
    void never_expires_without_a_limit() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);

        assertFalse(p.expired(100L * HOUR, 0L));
        assertFalse(p.expired(100L * HOUR, -1L));
    }

    @Test
    void reset_while_active_starts_a_fresh_budget_from_now() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);
        p.reset(30L * 60_000L);

        // The 30 min already served are gone, and the open span is not re-charged.
        assertEquals(0L, p.elapsedMs(30L * 60_000L));
        assertEquals(10L * 60_000L, p.elapsedMs(40L * 60_000L));
        assertFalse(p.expired(80L * 60_000L, HOUR));
        assertTrue(p.expired(90L * 60_000L, HOUR));
    }

    @Test
    void reset_while_stopped_zeroes_the_budget() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);
        p.onDeactivate(50L * 60_000L);
        p.reset(50L * 60_000L);

        assertEquals(0L, p.elapsedMs(60L * 60_000L));
        p.onActivate(60L * 60_000L);
        assertFalse(p.expired(60L * 60_000L + HOUR - 1L, HOUR));
        assertTrue(p.expired(60L * 60_000L + HOUR, HOUR));
    }

    @Test
    void elapsed_tracks_the_open_span() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        assertEquals(0L, p.elapsedMs(1_000L));

        p.onActivate(1_000L);
        assertEquals(0L, p.elapsedMs(1_000L));
        assertEquals(500L, p.elapsedMs(1_500L));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*SessionLimitPolicyTest" -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home"`
Expected: FAIL — compilation error, `SessionLimitPolicy` does not exist.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/SessionLimitPolicy.java`:

```java
package ru.smole.addon.feature.superminer;

/**
 * How long the module has been working, as a budget that is spent rather than a
 * stopwatch that is read.
 *
 * <p>The obvious implementation — start the clock in {@code onActivate}, fire N hours
 * later — does not survive the way this module is actually stopped and started.
 * {@code /pause 30} from Discord toggles it off and back on, a failsafe Pause stands it
 * down, a kick deactivates it outright (SuperMiner does not set {@code runInMainMenu},
 * so Meteor's {@code Modules.onGameLeft} kills it). Under a per-activation stopwatch a
 * session interrupted every twenty minutes never reaches the limit at all, which is the
 * opposite of what the setting is for. So time accumulates across activations and only
 * the limit firing gives it back.
 *
 * <p>Pure; time arrives as {@code nowMs} on {@link ru.smole.addon.feature.superminer.runtime.MinerClock}'s
 * monotonic scale, and only differences are ever taken.
 */
public final class SessionLimitPolicy {

    private static final long NOT_ACTIVE = Long.MIN_VALUE;

    /** Completed spans. */
    private long spentMs;
    /** Start of the open span, or {@link #NOT_ACTIVE}. */
    private long activeSinceMs = NOT_ACTIVE;

    public void onActivate(long nowMs) {
        activeSinceMs = nowMs;
    }

    public void onDeactivate(long nowMs) {
        if (activeSinceMs == NOT_ACTIVE) return;
        spentMs += Math.max(0L, nowMs - activeSinceMs);
        activeSinceMs = NOT_ACTIVE;
    }

    public long elapsedMs(long nowMs) {
        long open = activeSinceMs == NOT_ACTIVE ? 0L : Math.max(0L, nowMs - activeSinceMs);
        return spentMs + open;
    }

    /** A question, not a trigger: no side effects, so the caller decides when the
     *  budget is actually forfeit. {@code limitMs <= 0} means no limit. */
    public boolean expired(long nowMs, long limitMs) {
        if (limitMs <= 0L) return false;
        return elapsedMs(nowMs) >= limitMs;
    }

    /** Takes {@code nowMs} because it may be called with a span open, and that span's
     *  elapsed part must not be carried into the fresh budget. */
    public void reset(long nowMs) {
        spentMs = 0L;
        if (activeSinceMs != NOT_ACTIVE) activeSinceMs = nowMs;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*SessionLimitPolicyTest" -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home"`
Expected: PASS, 7 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/SessionLimitPolicy.java src/test/java/ru/smole/addon/feature/superminer/SessionLimitPolicyTest.java
git commit -m "feat(superminer): a session budget that accumulates across activations"
```

---

### Task 2: `SessionEndSequence` — the command cadence

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/SessionEndSequence.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/SessionEndSequenceTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `SessionEndSequence(List<String> commands, long startedMs, long gapMs)` with `String next(long nowMs)` (the command due now, or `null`) and `boolean done()`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/SessionEndSequenceTest.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionEndSequenceTest {

    @Test
    void nothing_is_due_before_the_first_gap() {
        // The tick that opens the sequence is the tick that releases the attack key;
        // a command in that same tick is a shape no hand produces.
        SessionEndSequence s = new SessionEndSequence(List.of("/spawn"), 1_000L, 1_000L);

        assertNull(s.next(1_000L));
        assertNull(s.next(1_999L));
        assertEquals("/spawn", s.next(2_000L));
    }

    @Test
    void commands_come_out_in_order_one_gap_apart() {
        SessionEndSequence s = new SessionEndSequence(
            List.of("/sell all", "/spawn", ".disconnect"), 0L, 1_000L);

        assertEquals("/sell all", s.next(1_000L));
        assertNull(s.next(1_500L));
        assertEquals("/spawn", s.next(2_000L));
        assertNull(s.next(2_999L));
        assertEquals(".disconnect", s.next(3_000L));
    }

    @Test
    void a_stall_hands_out_the_backlog_one_per_call() {
        // A lag spike must not dump three lines into chat in a single tick.
        SessionEndSequence s = new SessionEndSequence(List.of("a", "b", "c"), 0L, 1_000L);

        assertEquals("a", s.next(9_000L));
        assertEquals("b", s.next(9_000L));
        assertEquals("c", s.next(9_000L));
        assertNull(s.next(9_000L));
    }

    @Test
    void done_only_after_the_last_command() {
        SessionEndSequence s = new SessionEndSequence(List.of("a", "b"), 0L, 1_000L);

        assertFalse(s.done());
        s.next(1_000L);
        assertFalse(s.done());
        s.next(2_000L);
        assertTrue(s.done());
        assertNull(s.next(3_000L));
    }

    @Test
    void an_empty_list_is_done_immediately() {
        assertTrue(new SessionEndSequence(List.of(), 0L, 1_000L).done());
        assertTrue(new SessionEndSequence(null, 0L, 1_000L).done());
    }

    @Test
    void blank_entries_are_dropped_and_consume_no_slot() {
        SessionEndSequence s = new SessionEndSequence(
            Arrays.asList("  ", "/spawn", null, "", " /home "), 0L, 1_000L);

        assertEquals("/spawn", s.next(1_000L));
        assertEquals("/home", s.next(2_000L));
        assertTrue(s.done());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*SessionEndSequenceTest" -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home"`
Expected: FAIL — compilation error, `SessionEndSequence` does not exist.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/SessionEndSequence.java`:

```java
package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

/**
 * The end-of-session commands, and when each of them is due.
 *
 * <p>One line per gap, and never more than one per call: a lag spike that swallows two
 * seconds of ticks must not dump the whole list into chat in the tick that follows.
 * The first line is due one gap AFTER the sequence opens, because the tick that opens
 * it is the tick that releases the attack key, and a command entering chat in that same
 * tick is a shape no hand produces.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class SessionEndSequence {

    private final List<String> commands;
    private final long startedMs;
    private final long gapMs;
    private int sent;

    public SessionEndSequence(List<String> commands, long startedMs, long gapMs) {
        // Blanks are dropped here rather than skipped at send time so they do not
        // consume a slot in the cadence — a stray empty row in the settings GUI should
        // not insert a silent second into the shutdown.
        List<String> cleaned = new ArrayList<>();
        if (commands != null) {
            for (String command : commands) {
                if (command != null && !command.isBlank()) cleaned.add(command.trim());
            }
        }
        this.commands = List.copyOf(cleaned);
        this.startedMs = startedMs;
        this.gapMs = Math.max(0L, gapMs);
    }

    /** The command due at {@code nowMs}, or null if nothing is. */
    public String next(long nowMs) {
        if (done()) return null;
        if (nowMs < startedMs + gapMs * (sent + 1L)) return null;
        return commands.get(sent++);
    }

    public boolean done() {
        return sent >= commands.size();
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*SessionEndSequenceTest" -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home"`
Expected: PASS, 6 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/SessionEndSequence.java src/test/java/ru/smole/addon/feature/superminer/SessionEndSequenceTest.java
git commit -m "feat(superminer): the end-of-session command cadence"
```

---

### Task 3: The two settings

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java`

**Interfaces:**
- Consumes: nothing from earlier tasks.
- Produces: `cfg.sessionLimitHours` (`Setting<Double>`) and `cfg.sessionEndCommands` (`Setting<List<String>>`) on `MinerSettings`.

There is no unit test here: Meteor's `Setting` builders need the client's setting
registry, and this file is pure declaration. It is verified by compiling and by Task 4's
use of both fields.

- [ ] **Step 1: Declare the group field**

In the group block at the top of the class (currently ending with `private final SettingGroup sgRender;`), append:

```java
    private final SettingGroup sgSession;
```

Group creation order is GUI order, and `sgSession` is created last in the constructor, so
**Session** renders after Render.

- [ ] **Step 2: Declare the setting fields**

After the `// --- Render ---` field block (the one ending with `public final Setting<ShapeMode> shapeMode;`), add:

```java
    // --- Session ---

    public final Setting<Double> sessionLimitHours;
    public final Setting<List<String>> sessionEndCommands;
```

- [ ] **Step 3: Create the group**

In the constructor, in the run of `createGroup` calls, after `sgRender = settings.createGroup("Render");` add:

```java
        sgSession = settings.createGroup("Session");
```

- [ ] **Step 4: Register the settings**

In the constructor, after the `shapeMode = sgRender.add(...)` block and **before** the
`// --- Notifications ---` comment (notify must stay last), add:

```java
        // --- Session ---
        //
        // A budget, not a stopwatch. See SessionLimitPolicy for why it has to survive a
        // toggle: /pause from Discord, a failsafe Pause and a reconnect all stop and
        // start this module, and a per-activation timer would never reach the limit.

        sessionLimitHours = sgSession.add(new DoubleSetting.Builder()
            .name("session-limit-hours")
            .description("Stop after this many hours of module uptime: the miner stands down, runs session-end-commands and switches itself off. Fractions work — 0.5 is half an hour. The budget ACCUMULATES across toggles (a /pause from Discord, a failsafe pause, a reconnect) and only resets once the limit has fired, so stopping and starting is not a way to get a fresh session. 0 = no limit.")
            .defaultValue(0.0)
            .min(0).max(24).sliderRange(0, 12)
            .build()
        );

        sessionEndCommands = sgSession.add(new StringListSetting.Builder()
            .name("session-end-commands")
            .description("What to run when the hours above run out, one line per second, before the module switches off. A line starting with / is a server command, a line starting with . is a Meteor command (.disconnect, .toggle <module>), anything else is said in chat. ONLY the time limit runs these — a manual toggle, /stop from Discord and a failsafe Disable do not.")
            .defaultValue(List.of())
            .visible(() -> sessionLimitHours.get() > 0)
            .build()
        );
```

`DoubleSetting`, `StringListSetting`, `Setting`, `SettingGroup` and `java.util.List` are
already imported in this file; add nothing.

- [ ] **Step 5: Compile**

Run: `./gradlew compileJava -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home"`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java
git commit -m "feat(superminer): session-limit-hours and session-end-commands settings"
```

---

### Task 4: `SessionLimiter` and the tick wiring

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/runtime/SessionLimiter.java`
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (field block ~line 96, `onActivate` ~line 214, `onDeactivate` ~line 250, `onTick` after the failsafe block ~line 333)

**Interfaces:**
- Consumes: `SessionLimitPolicy` and `SessionEndSequence` from Tasks 1–2; `cfg.sessionLimitHours` / `cfg.sessionEndCommands` from Task 3.
- Produces: `SessionLimiter(MinerSettings cfg)` with `void onActivate(long nowMs)`, `void onDeactivate(long nowMs)`, `long elapsedMs(long nowMs)`, `SessionLimiter.Status tick(long nowMs)` and the nested `enum Status { RUNNING, SHUTTING_DOWN, FINISHED }`. Task 5 calls `elapsedMs`.

Not unit tested: it is glue over two tested classes plus two client calls that cannot run
headless. Verified by compiling and by the full suite staying green.

- [ ] **Step 1: Write the runtime class**

Create `src/main/java/ru/smole/addon/feature/superminer/runtime/SessionLimiter.java`:

```java
package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.MinecraftClient;
import ru.smole.addon.feature.superminer.SessionEndSequence;
import ru.smole.addon.feature.superminer.SessionLimitPolicy;

/**
 * The session budget and how a session ends.
 *
 * <p>Owns {@link SessionLimitPolicy} (how much time is left) and, once the limit has
 * fired, a {@link SessionEndSequence} (which command is due). Everything that touches
 * the client is here; both collaborators are pure and unit-tested.
 */
public final class SessionLimiter {

    /** What the caller must do about this tick. */
    public enum Status {
        /** Carry on mining. */
        RUNNING,
        /** Stand down and return; the shutdown is under way. */
        SHUTTING_DOWN,
        /** Stand down and switch the module off. */
        FINISHED
    }

    /** Seconds between two end-of-session commands. A constant rather than a setting,
     *  in the spirit of the 2026-08-03 settings collapse: two or three lines a second
     *  apart is ordinary typing and nothing here needs tuning per server. */
    private static final long CMD_GAP_MS = 1000L;

    private static final double MS_PER_HOUR = 3_600_000.0;

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;

    private final SessionLimitPolicy budget = new SessionLimitPolicy();
    private SessionEndSequence sequence;

    /** The limit has fired this session, so the budget is forfeit at the next stop.
     *  Deliberately not zeroed at detection: the shutdown's own SESSION_END alert
     *  reports the elapsed time, and a budget zeroed a second earlier would report
     *  0.0/3.0 h for a session that had just run its full length. */
    private boolean spent;

    public SessionLimiter(MinerSettings cfg) {
        this.cfg = cfg;
    }

    public void onActivate(long nowMs) {
        sequence = null;
        budget.onActivate(nowMs);
    }

    public void onDeactivate(long nowMs) {
        sequence = null;
        budget.onDeactivate(nowMs);
        // Also on the paths that never reached FINISHED — a kick or a manual toggle in
        // the middle of the shutdown. Without this the next activation would fire the
        // limit again within a tick.
        if (spent) {
            budget.reset(nowMs);
            spent = false;
        }
    }

    public long elapsedMs(long nowMs) {
        return budget.elapsedMs(nowMs);
    }

    public Status tick(long nowMs) {
        if (sequence == null) {
            long limitMs = (long) (cfg.sessionLimitHours.get() * MS_PER_HOUR);
            if (!budget.expired(nowMs, limitMs)) return Status.RUNNING;
            spent = true;
            sequence = new SessionEndSequence(cfg.sessionEndCommands.get(), nowMs, CMD_GAP_MS);
            // Falls through, so an empty command list finishes in this same tick.
        }

        String line = sequence.next(nowMs);
        if (line != null) send(line);
        return sequence.done() ? Status.FINISHED : Status.SHUTTING_DOWN;
    }

    /** Sends a configured line the way the client would if it were typed by hand. */
    private void send(String line) {
        // Both sinks below need a network handler; Commands.dispatch reads the command
        // source off it. Without one the sequence still advances and the module still
        // switches off — there is simply nobody to say it to.
        if (mc.player == null || mc.getNetworkHandler() == null) return;

        if (line.startsWith(".")) {
            try {
                Commands.dispatch(line.substring(1));
            } catch (Exception e) {
                // Broader than the declared CommandSyntaxException on purpose: a Meteor
                // command can also throw while executing, and nothing a user types into
                // this list may take down the tick.
                ChatUtils.warning("SuperMiner: command failed: " + line);
            }
            return;
        }
        // Routes a leading / to sendChatCommand and everything else to sendChatMessage —
        // the same split the client makes when you type it yourself.
        ChatUtils.sendPlayerMsg(line);
    }
}
```

- [ ] **Step 2: Add the field to SuperMiner**

In `src/main/java/ru/smole/addon/feature/SuperMiner.java`, directly after

```java
    final MinerSettings cfg = new MinerSettings(settings);
```

add:

```java

    /** The hours budget and the end-of-session commands. @see SessionLimiter */
    final SessionLimiter sessionLimiter = new SessionLimiter(cfg);
```

Declared here, before `notifications`, because Task 5 hands the notifier a lambda over
it and a field initialiser may not read a field declared later.

Add the import beside the other runtime imports:

```java
import ru.smole.addon.feature.superminer.runtime.SessionLimiter;
```

- [ ] **Step 3: Wire the lifecycle**

In `onActivate()`, immediately before `notifications.startSession(nowMs());`:

```java
        sessionLimiter.onActivate(nowMs());
```

In `onDeactivate()`, immediately before `notifications.endSession(nowMs());`:

```java
        sessionLimiter.onDeactivate(nowMs());
```

- [ ] **Step 4: Wire the tick**

In `onTick`, after the failsafe `holdsControl` block

```java
        if (failsafeLayer != null && failsafeLayer.holdsControl(failsafeNow)) {
            standDown();
            return;
        }
```

and **before** the `if (mc.currentScreen != null)` gate, insert:

```java
        // The hours budget. Placed after the failsafe on purpose: while a Pause holds
        // control somebody is standing over the player, and that is the one moment
        // these commands must not be typed — the shutdown waits for the pause to lift.
        // Placed before the screen gate for the mirror reason: the operator's own
        // inventory must not park the module in a shutdown that never completes.
        switch (sessionLimiter.tick(failsafeNow)) {
            case RUNNING -> { }
            case SHUTTING_DOWN -> {
                standDown();
                return;
            }
            case FINISHED -> {
                standDown();
                notifications.noteSessionLimit(cfg.sessionLimitHours.get());
                // toggle() runs onDeactivate() synchronously, which posts the SESSION_END
                // alert carrying the reason noted above.
                toggle();
                return;
            }
        }
```

`notifications.noteSessionLimit` is added in Task 5. Implement Task 5 before compiling,
or comment that one line out until then.

- [ ] **Step 5: Compile and run the full suite**

Run: `./gradlew build -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home"`
Expected: BUILD SUCCESSFUL, existing tests all green. (If Task 5 is not done yet, expect
`cannot find symbol: noteSessionLimit` and finish Task 5 first.)

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/SessionLimiter.java src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): stop and run the end-of-session commands when the hours run out"
```

---

### Task 5: The alert reason and the status row

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java` (fields ~line 73, constructor ~line 79, `endSession` ~line 106, `sessionFields` ~line 230)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (the `notifications` field initialiser ~line 141)

**Interfaces:**
- Consumes: `sessionLimiter.elapsedMs(long)` from Task 4; `cfg.sessionLimitHours` from Task 3.
- Produces: `MinerNotifications.noteSessionLimit(double hours)`, called from `SuperMiner.onTick`'s `FINISHED` branch.

- [ ] **Step 1: Add the reason field and its setter**

In `MinerNotifications`, after the `private long lastStatusMs;` field, add:

```java
    /** Why this session is about to end, when it is not simply being switched off.
     *  One-shot: consumed and cleared by {@link #endSession}. */
    private String endReason;
```

and, next to the other session methods (right after `endSession`), add:

```java
    /** The hours budget ran out. Rides on the existing SESSION_END alert rather than a
     *  new NotifyKind: the embed already carries uptime, blocks, BPS and position, and
     *  a second kind would need its own rate-limit window to say one extra sentence. */
    public void noteSessionLimit(double hours) {
        endReason = String.format(Locale.ROOT, "Session limit reached (%.1f h).", hours);
    }
```

`java.util.Locale` is already imported in this file.

- [ ] **Step 2: Use the reason in endSession**

Replace the body of `endSession`:

```java
    public void endSession(long nowMs) {
        String reason = endReason != null ? endReason : "The session has ended.";
        // Cleared even when nobody is listening, so a later ordinary stop cannot inherit
        // the reason of a session that ended hours ago.
        endReason = null;
        if (!cfg.notify.sessionEnabled()) return;
        notify(NotifyEvent.of(NotifyKind.SESSION_END, "SuperMiner stopped", reason)
            .withoutScreenshot()
            .withFields(sessionFields(nowMs)));
    }
```

- [ ] **Step 3: Take the elapsed-time supplier in the constructor**

Add the field, beside `standingDown`:

```java
    /** Session time spent, on the miner's own clock, for the status row. A function of
     *  nowMs rather than a plain supplier so it stays on the clock the caller is
     *  already holding. */
    private final LongUnaryOperator sessionElapsedMs;
```

Import it:

```java
import java.util.function.LongUnaryOperator;
```

and extend the constructor:

```java
    public MinerNotifications(MinerSettings cfg, int[] blockedSinceBreak,
                              LongPredicate standingDown, LongUnaryOperator sessionElapsedMs) {
        this.cfg = cfg;
        this.blockedSinceBreak = blockedSinceBreak;
        this.standingDown = standingDown;
        this.sessionElapsedMs = sessionElapsedMs;
    }
```

- [ ] **Step 4: Add the Session row**

Replace `sessionFields` with:

```java
    /** The status rows, on the miner's own monotonic clock. Public because the bot
     *  builds the same embed for a {@code /status} typed by hand. */
    public List<NotifyEvent.Field> sessionFields(long nowMs) {
        long uptime = sessionStats.uptimeMs(nowMs);
        List<NotifyEvent.Field> fields = new ArrayList<>(5);
        fields.add(new NotifyEvent.Field("Uptime",
            String.format(Locale.ROOT, "%d min", uptime / 60_000L), true));
        fields.add(new NotifyEvent.Field("Blocks", Integer.toString(sessionStats.blocksBroken()), true));
        fields.add(new NotifyEvent.Field("BPS",
            String.format(Locale.ROOT, "%.1f", sessionStats.bps(nowMs)), true));
        fields.add(new NotifyEvent.Field("Position",
            String.format(Locale.ROOT, "%.0f %.0f %.0f",
                sessionStats.lastX(), sessionStats.lastY(), sessionStats.lastZ()), true));
        // Only when a limit is set: "1.4/0.0 h" would be noise on every other session.
        double limitHours = cfg.sessionLimitHours.get();
        if (limitHours > 0) {
            fields.add(new NotifyEvent.Field("Session",
                String.format(Locale.ROOT, "%.1f/%.1f h",
                    sessionElapsedMs.applyAsLong(nowMs) / 3_600_000.0, limitHours), true));
        }
        return List.copyOf(fields);
    }
```

`java.util.ArrayList` and `java.util.List` are already imported.

- [ ] **Step 5: Pass the supplier from SuperMiner**

In `SuperMiner.java`, extend the `notifications` field initialiser:

```java
    private final MinerNotifications notifications = new MinerNotifications(
        cfg, diag.blockedSinceBreak,
        now -> failsafeLayer != null && failsafeLayer.holdsControl(now),
        sessionLimiter::elapsedMs);
```

- [ ] **Step 6: Build and run the whole suite**

Run: `./gradlew build -Dorg.gradle.java.home="/Users/smole17/Library/Java/JavaVirtualMachines/ms-21.0.12/Contents/Home"`
Expected: BUILD SUCCESSFUL. Every pre-existing test still passes, plus the 13 new ones
from Tasks 1–2.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerNotifications.java src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): report the session limit in the stop alert and the status embed"
```

---

## Verification

After Task 5, confirm by reading the diff rather than by assumption:

- `git log --oneline -5` shows the five feature commits.
- `./gradlew build -Dorg.gradle.java.home=".../ms-21.0.12/Contents/Home"` is green — this
  is the only claim of "it works" this plan can make. In-game behaviour (the commands
  actually reaching the server, the module switching off) is not testable headless and
  stays an open in-game verify, exactly like the other SuperMiner work in this repo.
- `session-limit-hours` defaults to `0`, so an operator who does not touch the new group
  sees no behaviour change whatsoever. Check this in the diff: default `0.0`, and
  `SessionLimitPolicy.expired` returning false for `limitMs <= 0`.
