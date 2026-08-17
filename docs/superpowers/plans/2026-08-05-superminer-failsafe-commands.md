# SuperMiner failsafe commands — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Type a configured list of commands whenever the SuperMiner failsafe commits on a `Pause` or a `Disable`, one line per second, with a `Disable` waiting for the list before the module switches off.

**Architecture:** The end-of-session command machinery already in the tree is generalised and shared. `SessionEndSequence` becomes `CommandSequence` (pure: a list, a start time, a gap, one line per call), the client-touching send is lifted out of `SessionLimiter` into `CommandSink`, and a new pure `FailsafeCommandRunner` drives a sequence off failsafe commits. `SuperMiner.tick` pumps that runner in the slot the old immediate-`Disable` block occupied, ahead of the `holdsControl` gate.

**Tech Stack:** Java 17 source level on a Java 21 toolchain, Fabric + Meteor Client addon, JUnit 5, Gradle wrapper.

Spec: `docs/superpowers/specs/2026-08-05-superminer-failsafe-commands-design.md`

## Global Constraints

- **Build and test with JDK 21.** The machine default is JDK 25 and the project's Lombok 1.18.30 fails annotation-processor init on it. Every Gradle command in this plan carries `-Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)"`. Do not drop it.
- **The full test command is** `./gradlew test -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)"`. A single class: append `--tests "*ClassName"`.
- **`UP-TO-DATE` on `:test` means nothing ran.** Gradle skips the task when no input changed, and a green `BUILD SUCCESSFUL` on a cached task is not evidence. When the previous step did not touch `src/`, prefix `cleanTest`: `./gradlew cleanTest test -D...`.
- **Baseline: 943 tests in 90 classes, all green** as of the commit this plan was written against. Every count below is measured with `grep -ho 'tests="[0-9]*"' build/test-results/test/*.xml | grep -o '[0-9]*' | paste -sd+ - | bc`.
- **No new settings beyond the one named here.** The 2026-08-03 collapse turned 39 knobs into constants; anything that does not need per-server tuning is a `private static final`.
- **Test packages mirror `src/main/java`.** A class in `ru.smole.addon.feature.superminer.failsafe` is tested at `src/test/java/ru/smole/addon/feature/superminer/failsafe/`.
- **Comments explain *why*, not *what*.** Match the density of the file being edited — the failsafe package documents the reasoning behind every rule, and new code there is expected to do the same.
- **Never widen the diff.** Working tree and index at the start of this work already contain unrelated staged changes (a layer-mining removal, a jar). Stage only the files each task's commit step names.

## File Structure

| File | Responsibility | Task |
|---|---|---|
| `src/main/java/ru/smole/addon/feature/superminer/CommandSequence.java` | Pure: which configured line is due at `nowMs`. Renamed from `SessionEndSequence`, behaviour unchanged. | 1 |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/CommandSink.java` | The only place that turns a configured line into client traffic: `.` → Meteor command, everything else → `ChatUtils.sendPlayerMsg`. Extracted from `SessionLimiter`. | 1 |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/SessionLimiter.java` | Unchanged responsibility; now calls the two shared classes instead of owning them. | 1 |
| `src/test/java/ru/smole/addon/feature/superminer/CommandSequenceTest.java` | Renamed from `SessionEndSequenceTest`, coverage unchanged. | 1 |
| `src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeCommandRunner.java` | The failsafe-side state machine: which commits arm a sequence, when the module may switch off. Pure — no Minecraft types. | 2 |
| `src/test/java/ru/smole/addon/feature/superminer/failsafe/FailsafeCommandRunnerTest.java` | Full coverage of that state machine. | 2 |
| `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` | Declares `failsafe-commands`; amends the now-stale `session-end-commands` description. | 3 |
| `src/main/java/ru/smole/addon/feature/SuperMiner.java` | Owns the runner, feeds it commits, pumps it in `tick`, clears it on deactivate, appends its diag token. | 3 |

---

### Task 1: Share the command transport

`SessionEndSequence` is not about the end of a session — it is a list of lines, a start time and a gap. The failsafe needs exactly that object and exactly the same send logic, and two copies of the `.`-vs-`/`-vs-chat split would drift. This task is a pure refactor: no behaviour changes, and the existing tests must stay green throughout.

**Files:**
- Rename: `src/main/java/ru/smole/addon/feature/superminer/SessionEndSequence.java` → `CommandSequence.java`
- Rename: `src/test/java/ru/smole/addon/feature/superminer/SessionEndSequenceTest.java` → `CommandSequenceTest.java`
- Create: `src/main/java/ru/smole/addon/feature/superminer/runtime/CommandSink.java`
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/SessionLimiter.java`

**Interfaces:**
- Consumes: nothing from earlier tasks.
- Produces:
  - `ru.smole.addon.feature.superminer.CommandSequence` — `CommandSequence(List<String> commands, long startedMs, long gapMs)`, `String next(long nowMs)` (null when nothing is due), `boolean done()`.
  - `ru.smole.addon.feature.superminer.runtime.CommandSink` — `static void send(String line, String label)`.

- [ ] **Step 1: Establish the baseline**

Run: `./gradlew cleanTest test -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)"`
Expected: BUILD SUCCESSFUL, 943 tests. `cleanTest` is not optional here — nothing in `src/` has changed yet, so a plain `test` reports `:test UP-TO-DATE` and runs nothing. If the baseline is red, stop and report — do not start on top of a broken tree.

- [ ] **Step 2: Rename the class and its test**

```bash
git mv src/main/java/ru/smole/addon/feature/superminer/SessionEndSequence.java \
       src/main/java/ru/smole/addon/feature/superminer/CommandSequence.java
git mv src/test/java/ru/smole/addon/feature/superminer/SessionEndSequenceTest.java \
       src/test/java/ru/smole/addon/feature/superminer/CommandSequenceTest.java
grep -rl 'SessionEndSequence' src/ | xargs sed -i '' 's/SessionEndSequence/CommandSequence/g'
```

Then fix the two doc comments the blanket rename cannot get right by hand.

In `CommandSequence.java`, replace the class javadoc's first line so it describes the class rather than one caller:

```java
/**
 * A list of configured command lines, and when each of them is due.
 *
 * <p>One line per gap, and never more than one per call: a lag spike that swallows two
 * seconds of ticks must not dump the whole list into chat in the tick that follows. The
 * first line is due one gap AFTER the sequence opens, because the tick that opens it is
 * the tick that releases the attack key, and a command entering chat in that same tick
 * is a shape no hand produces.
 *
 * <p>Shared by the session limit and the failsafe; pure, so it can be unit-tested
 * without Minecraft classes.
 */
```

In `SessionLimiter.java`, the class javadoc now reads "a {@link CommandSequence} (which command is due)" after the rename — that is still accurate, leave it.

- [ ] **Step 3: Run the tests — the rename must be invisible**

Run: `./gradlew test -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)"`
Expected: BUILD SUCCESSFUL, 943 tests — the rename changed test sources, so this one really runs.

- [ ] **Step 4: Create `CommandSink` with the logic lifted from `SessionLimiter.send`**

Create `src/main/java/ru/smole/addon/feature/superminer/runtime/CommandSink.java`:

```java
package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.MinecraftClient;

/**
 * The one place a configured command line becomes client traffic.
 *
 * <p>Two callers now type lines the operator wrote — the session limit when the hours
 * run out, and the failsafe when it commits — and the split between a Meteor command, a
 * server command and a chat message has to be identical for both. Kept as a static
 * helper rather than an injected object because there is nothing to configure: the
 * behaviour is the client's own, and a second implementation of it would be a bug.
 */
public final class CommandSink {

    private CommandSink() { }

    /**
     * Sends a configured line the way the client would if it were typed by hand.
     *
     * @param label what to call this list in the warning when a Meteor command throws
     */
    public static void send(String line, String label) {
        MinecraftClient mc = MinecraftClient.getInstance();
        // Both sinks below need a network handler; Commands.dispatch reads the command
        // source off it. Without one the caller's sequence still advances and the module
        // still stands down — there is simply nobody to say it to.
        if (mc.player == null || mc.getNetworkHandler() == null) return;

        if (line.startsWith(".")) {
            try {
                Commands.dispatch(line.substring(1));
            } catch (Exception e) {
                // Broader than the declared CommandSyntaxException on purpose: a Meteor
                // command can also throw while executing, and nothing a user types into
                // one of these lists may take down the tick.
                ChatUtils.warning("SuperMiner: " + label + " failed: " + line);
            }
            return;
        }
        // Routes a leading / to sendChatCommand and everything else to sendChatMessage —
        // the same split the client makes when you type it yourself.
        ChatUtils.sendPlayerMsg(line);
    }
}
```

- [ ] **Step 5: Point `SessionLimiter` at it**

In `SessionLimiter.java`, delete the whole private `send` method (the last method in the class, together with its `/** Sends a configured line... */` javadoc) and change the call site in `tick`:

```java
        String line = sequence.next(nowMs);
        if (line != null) CommandSink.send(line, "session-end command");
        return sequence.done() ? Status.FINISHED : Status.SHUTTING_DOWN;
```

Then drop the imports that are now unused — `meteordevelopment.meteorclient.commands.Commands`, `meteordevelopment.meteorclient.utils.player.ChatUtils` — and the `MinecraftClient mc` field with them, since `send` was its only reader. `net.minecraft.client.MinecraftClient` goes too.

The warning text changes from `"SuperMiner: session-end command failed: /x"` to the identical string built by the sink; keep the label exactly `"session-end command"` so it does.

- [ ] **Step 6: Verify it compiles and the suite is still green**

Run: `./gradlew cleanTest test -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)"`
Expected: BUILD SUCCESSFUL, 943 tests. An unused-import or unresolved-symbol failure here means Step 5 missed a line.

- [ ] **Step 7: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/CommandSequence.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/CommandSink.java \
        src/main/java/ru/smole/addon/feature/superminer/runtime/SessionLimiter.java \
        src/test/java/ru/smole/addon/feature/superminer/CommandSequenceTest.java
git commit -m "refactor(superminer): share the command transport

SessionEndSequence is a list of lines, a start time and a gap — nothing
about it is specific to the end of a session, and the failsafe is about
to need the same object and the same /-vs-.-vs-chat split. Renamed to
CommandSequence and lifted the send out of SessionLimiter into
CommandSink so the two callers cannot drift apart.

No behaviour change.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>"
```

Note: `git mv` already staged the deletions of the old paths, so they ride along with this `git add`.

---

### Task 2: `FailsafeCommandRunner`

The state machine, written test-first. It holds no Minecraft types on purpose — the command list arrives as a `Supplier<List<String>>` and the send as a `Consumer<String>` — so every rule below is covered by an ordinary JUnit test rather than argued about in review.

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeCommandRunner.java`
- Test: `src/test/java/ru/smole/addon/feature/superminer/failsafe/FailsafeCommandRunnerTest.java`

**Interfaces:**
- Consumes: `ru.smole.addon.feature.superminer.CommandSequence` from Task 1 — `CommandSequence(List<String>, long, long)`, `String next(long)`, `boolean done()`. And `ru.smole.addon.feature.superminer.failsafe.FailsafeReaction` — the existing enum, constants `Pause`, `Disable`, `AlertOnly`.
- Produces:
  - `FailsafeCommandRunner(Supplier<List<String>> commands, Consumer<String> sink)`
  - `void onCommit(FailsafeReaction effective, long nowMs)`
  - `FailsafeCommandRunner.Status tick(long nowMs)` returning `Status.IDLE`, `Status.RUNNING` or `Status.FINISHED`
  - `void onDeactivate()`
  - `String diagToken()` — `""` when idle, otherwise `"cmd:<sent>/<total>"`

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/superminer/failsafe/FailsafeCommandRunnerTest.java`:

```java
package ru.smole.addon.feature.superminer.failsafe;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.failsafe.FailsafeCommandRunner.Status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailsafeCommandRunnerTest {

    private final List<String> sent = new ArrayList<>();

    private FailsafeCommandRunner runnerFor(String... commands) {
        List<String> list = List.of(commands);
        return new FailsafeCommandRunner(() -> list, sent::add);
    }

    @Test
    void alert_only_does_not_arm() {
        // AlertOnly is the calibration reaction: report and keep mining. A /hub fired
        // while the operator is tuning thresholds against a live server would break the
        // one contract that mode has.
        FailsafeCommandRunner r = runnerFor("/hub");

        r.onCommit(FailsafeReaction.AlertOnly, 0L);

        assertEquals(Status.IDLE, r.tick(0L));
        assertEquals(Status.IDLE, r.tick(5_000L));
        assertTrue(sent.isEmpty());
    }

    @Test
    void a_pause_types_the_list_one_line_a_second() {
        FailsafeCommandRunner r = runnerFor("/warp mine", "afk 5 min");
        r.onCommit(FailsafeReaction.Pause, 0L);

        assertEquals(Status.RUNNING, r.tick(0L));
        assertTrue(sent.isEmpty());                     // nothing in the commit tick itself
        assertEquals(Status.RUNNING, r.tick(1_000L));
        assertEquals(List.of("/warp mine"), sent);
        assertEquals(Status.IDLE, r.tick(2_000L));      // a Pause finishes back in IDLE
        assertEquals(List.of("/warp mine", "afk 5 min"), sent);
    }

    @Test
    void only_one_line_leaves_per_tick_after_a_stall() {
        // A lag spike that swallows three seconds must not dump the list in one tick.
        FailsafeCommandRunner r = runnerFor("a", "b", "c");
        r.onCommit(FailsafeReaction.Pause, 0L);

        r.tick(9_000L);
        assertEquals(List.of("a"), sent);
        r.tick(9_000L);
        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_disable_finishes_in_FINISHED() {
        FailsafeCommandRunner r = runnerFor("/hub");
        r.onCommit(FailsafeReaction.Disable, 0L);

        assertEquals(Status.RUNNING, r.tick(500L));
        assertEquals(Status.FINISHED, r.tick(1_000L));
        assertEquals(List.of("/hub"), sent);
    }

    @Test
    void an_empty_list_reproduces_todays_behaviour() {
        // The whole point of the empty default: a Disable still switches the module off
        // in the very tick of the commit, exactly as it did before this feature existed.
        FailsafeCommandRunner disable = runnerFor();
        disable.onCommit(FailsafeReaction.Disable, 0L);
        assertEquals(Status.FINISHED, disable.tick(0L));

        FailsafeCommandRunner pause = runnerFor();
        pause.onCommit(FailsafeReaction.Pause, 0L);
        assertEquals(Status.IDLE, pause.tick(0L));
    }

    @Test
    void a_commit_while_a_list_is_draining_does_not_restart_it() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Pause, 0L);
        r.tick(1_000L);                                  // "a" is out

        r.onCommit(FailsafeReaction.Pause, 1_000L);      // second trip, mid-list

        assertEquals(Status.RUNNING, r.tick(1_500L));
        assertEquals(Status.IDLE, r.tick(2_000L));       // "b" was due at the ORIGINAL cadence
        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_disable_landing_on_a_draining_pause_still_switches_off() {
        // EscalationPolicy promotes a Pause to a Disable on a repeat commit, which lands
        // exactly here. Refusing to restart the list must not swallow the shutdown.
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Pause, 0L);
        r.tick(1_000L);

        r.onCommit(FailsafeReaction.Disable, 1_000L);

        assertEquals(Status.FINISHED, r.tick(2_000L));
        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_pause_never_demotes_an_armed_disable() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Disable, 0L);
        r.tick(1_000L);

        r.onCommit(FailsafeReaction.Pause, 1_000L);

        assertEquals(Status.FINISHED, r.tick(2_000L));
    }

    @Test
    void deactivate_disarms_and_the_next_commit_starts_fresh() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Pause, 0L);
        r.tick(1_000L);

        r.onDeactivate();
        assertEquals(Status.IDLE, r.tick(2_000L));
        assertEquals(List.of("a"), sent);                // "b" was dropped with the sequence

        r.onCommit(FailsafeReaction.Pause, 10_000L);
        assertEquals(Status.RUNNING, r.tick(10_000L));
        r.tick(11_000L);
        assertEquals(List.of("a", "a"), sent);           // a fresh sequence, from the top
    }

    @Test
    void the_diag_token_reports_progress_and_is_empty_when_idle() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        assertEquals("", r.diagToken());

        r.onCommit(FailsafeReaction.Pause, 0L);
        assertEquals("cmd:0/2", r.diagToken());
        r.tick(1_000L);
        assertEquals("cmd:1/2", r.diagToken());
        r.tick(2_000L);
        assertEquals("", r.diagToken());
    }

    @Test
    void the_list_is_read_at_commit_time() {
        // The operator may edit the setting between trips; each sequence gets the list as
        // it stood when that trip committed, not as it stood when the runner was built.
        List<String> live = new ArrayList<>(List.of("a"));
        FailsafeCommandRunner r = new FailsafeCommandRunner(() -> List.copyOf(live), sent::add);

        r.onCommit(FailsafeReaction.Pause, 0L);
        r.tick(1_000L);
        live.set(0, "b");
        r.onCommit(FailsafeReaction.Pause, 2_000L);
        r.tick(3_000L);

        assertEquals(List.of("a", "b"), sent);
    }
}
```

- [ ] **Step 2: Run it to make sure it fails**

Run: `./gradlew test -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)" --tests "*FailsafeCommandRunnerTest"`
Expected: FAIL — compilation error, `cannot find symbol: class FailsafeCommandRunner`.

- [ ] **Step 3: Write the implementation**

Create `src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeCommandRunner.java`:

```java
package ru.smole.addon.feature.superminer.failsafe;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import ru.smole.addon.feature.superminer.CommandSequence;

/**
 * The commands the operator wants typed when a failsafe commits, and when the module
 * may switch off afterwards.
 *
 * <p>Holds no Minecraft types: the configured list arrives as a supplier and the send as
 * a consumer, so the whole state machine below is unit-tested rather than argued about.
 *
 * <p>Two rules carry the design:
 *
 * <ul>
 *   <li>{@link FailsafeReaction#AlertOnly} never arms. That mode is documented as
 *       "report and keep mining", for tuning thresholds against a live server before
 *       trusting the reaction, and {@link EscalationPolicy} exempts it for the same
 *       reason. A command fired during calibration would break the only contract it has.
 *   <li>A commit that lands while a list is draining does not restart it — but a
 *       {@link FailsafeReaction#Disable} still promotes the pending outcome. "Do not
 *       retype the list" and "do not lose the shutdown" are separate concerns, and
 *       {@link EscalationPolicy} makes the collision routine: it promotes a Pause to a
 *       Disable on a repeat commit, which is precisely a Disable arriving on top of a
 *       Pause's unfinished list. Dropping it would leave the module mining after the
 *       event that was supposed to end the session. The promotion is one-way.
 * </ul>
 */
public final class FailsafeCommandRunner {

    /** What the caller must do about this tick. */
    public enum Status {
        /** Nothing armed. Carry on. */
        IDLE,
        /** A list is draining. Stand down, but stay switched on. */
        RUNNING,
        /** The list is finished and the trip that armed it was a Disable. Switch off. */
        FINISHED
    }

    /** Time between two commands. A constant rather than a setting, for the reason it is
     *  one in SessionLimiter: two or three lines a second apart is ordinary typing, and
     *  nothing here wants tuning per server. */
    private static final long CMD_GAP_MS = 1000L;

    private final Supplier<List<String>> commands;
    private final Consumer<String> sink;

    private CommandSequence sequence;
    private int total;
    private int sent;
    private boolean disableWhenDone;

    public FailsafeCommandRunner(Supplier<List<String>> commands, Consumer<String> sink) {
        this.commands = commands;
        this.sink = sink;
    }

    /** @param effective the reaction actually applied, i.e. after any escalation */
    public void onCommit(FailsafeReaction effective, long nowMs) {
        if (effective == FailsafeReaction.AlertOnly) return;

        // One-way, and BEFORE the in-flight check: an escalation that lands mid-list is
        // the case this exists for.
        if (effective == FailsafeReaction.Disable) disableWhenDone = true;

        if (sequence != null) return;

        List<String> lines = commands.get();
        sequence = new CommandSequence(lines, nowMs, CMD_GAP_MS);
        // Counted off the supplier rather than the sequence because the sequence drops
        // blanks; this is a diagnostics number, and an over-count on a list with a stray
        // empty row would read as a stall that never happened.
        total = 0;
        for (String line : lines) if (line != null && !line.isBlank()) total++;
        sent = 0;
    }

    public Status tick(long nowMs) {
        if (sequence == null) return Status.IDLE;

        String line = sequence.next(nowMs);
        if (line != null) {
            sink.accept(line);
            sent++;
        }
        if (!sequence.done()) return Status.RUNNING;

        // Finished. Clear first, so the FINISHED tick is the last one this sequence
        // reports even though the caller's toggle() will also call onDeactivate.
        boolean disable = disableWhenDone;
        clear();
        return disable ? Status.FINISHED : Status.IDLE;
    }

    /** Drops an armed list: a kick or a manual toggle must not leave one for the next
     *  activation to finish typing. */
    public void onDeactivate() {
        clear();
    }

    /** Diag-line fragment: how far through the list we are, empty when nothing is armed. */
    public String diagToken() {
        return sequence == null ? "" : "cmd:" + sent + "/" + total;
    }

    private void clear() {
        sequence = null;
        disableWhenDone = false;
        total = 0;
        sent = 0;
    }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `./gradlew test -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)" --tests "*FailsafeCommandRunnerTest"`
Expected: BUILD SUCCESSFUL, 11 tests.

- [ ] **Step 5: Run the whole suite**

Run: `./gradlew test -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)"`
Expected: BUILD SUCCESSFUL, 954 tests — the 943 baseline plus the 11 above.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/failsafe/FailsafeCommandRunner.java \
        src/test/java/ru/smole/addon/feature/superminer/failsafe/FailsafeCommandRunnerTest.java
git commit -m "feat(superminer): the failsafe command state machine

Which commits arm a list, and when the module may switch off after one.
AlertOnly never arms; a commit mid-list does not retype it, but a Disable
landing there still promotes the outcome — that collision is exactly what
EscalationPolicy produces on a repeat trip.

Not wired yet.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>"
```

---

### Task 3: Wire it into the module

The setting, the field, the pump, the reset and the diag token. After this task the feature works in game.

**Files:**
- Modify: `src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java` (field block at 96-108, builder block at ~518-524, `session-end-commands` description at ~589)
- Modify: `src/main/java/ru/smole/addon/feature/SuperMiner.java` (field block at ~140, `onDeactivate` at ~283, `tick` at 344-376)

**Interfaces:**
- Consumes: `FailsafeCommandRunner(Supplier<List<String>>, Consumer<String>)`, `onCommit(FailsafeReaction, long)`, `tick(long)` → `Status.IDLE|RUNNING|FINISHED`, `onDeactivate()`, `diagToken()` from Task 2; `CommandSink.send(String, String)` from Task 1.
- Produces: `MinerSettings.failsafeCommands`, a `Setting<List<String>>`.

- [ ] **Step 1: Declare the setting field**

In `MinerSettings.java`, in the `// --- Failsafe ---` field block, after `failsafeChatKeywordList`:

```java
    public final Setting<List<String>> failsafeChatKeywordList;
    public final Setting<List<String>> failsafeCommands;
```

- [ ] **Step 2: Build the setting**

In the same file, immediately after the `failsafeChatKeywordList = sgFailsafe.add(...)` block and before the `// --- Render ---` comment:

```java
        failsafeCommands = sgFailsafe.add(new StringListSetting.Builder()
            .name("failsafe-commands")
            .description("What to type when a failsafe trips, one line per second. A line starting with / is a server command, a line starting with . is a Meteor command (.disconnect, .toggle <module>), anything else is said in chat. Runs on a Pause and on a Disable, but NOT on AlertOnly - that mode exists to watch the thresholds without the module doing anything. A Disable waits for the whole list before switching off, so a .disconnect placed first means the lines after it are never typed. Every trip runs the list; a trip that lands while it is still typing does not restart it.")
            .defaultValue(List.of())
            .visible(failsafe::get)
            .build()
        );
```

- [ ] **Step 3: Amend the stale `session-end-commands` description**

In the same file, the `sessionEndCommands` builder ends its description with "ONLY the time limit runs these - a manual toggle, /stop from Discord and a failsafe Disable do not." Replace that sentence with:

```
ONLY the time limit runs these - a manual toggle and /stop from Discord do not, and the failsafe has its own failsafe-commands list.
```

- [ ] **Step 4: Verify it compiles**

Run: `./gradlew compileJava -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)"`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Add the runner field to the module**

In `SuperMiner.java`, imports first — add next to the other failsafe imports at 27-29:

```java
import ru.smole.addon.feature.superminer.failsafe.FailsafeCommandRunner;
```

`java.util.List`, `java.util.function.Supplier` and `java.util.function.Consumer` are not needed: the two arguments below are lambdas and method references.

Then, directly under the `private volatile SuperMinerFailsafe failsafeLayer;` declaration:

```java
    /** The operator's own answer to a trip, typed out one line a second. Held here
     *  rather than inside the failsafe layer because the layer is pure judgement and
     *  this is the module standing down, staying alive to finish typing, and only then
     *  switching off. @see FailsafeCommandRunner */
    private final FailsafeCommandRunner failsafeCommandRunner = new FailsafeCommandRunner(
        () -> cfg.failsafeCommands.get(),
        line -> CommandSink.send(line, "failsafe command"));
```

Named `failsafeCommandRunner`, not `failsafeCommands`: the setting it reads is already
`cfg.failsafeCommands`, and two same-named things one dot apart is how a later edit
reads the wrong one.

`CommandSink` needs no import — `SuperMiner` already imports `ru.smole.addon.feature.superminer.runtime.*` on line 32.

- [ ] **Step 6: Clear it on deactivate**

In `onDeactivate`, on the line after `if (failsafeLayer != null) failsafeLayer.reset();`:

```java
        if (failsafeLayer != null) failsafeLayer.reset();
        failsafeCommandRunner.onDeactivate();
```

- [ ] **Step 7: Replace the immediate-Disable block with the pump**

In `tick`, the block currently at lines 357-376 — from `if (tripped != null) {` through the `holdsControl` gate — becomes:

```java
        if (tripped != null) {
            // cfg.failsafe.get() is not re-tested here: SuperMinerFailsafe.tick returns
            // null outright when the layer is switched off, so a non-null trip already
            // implies it.
            boolean disabling = failsafeLayer.effectiveReaction() == FailsafeReaction.Disable;
            notifications.failsafeTripped(tripped, failsafeLayer.effectiveReaction(), disabling, failsafeNow);
            // After the alert, never before: the alert is what reaches the operator, and
            // a command list must not delay it.
            failsafeCommandRunner.onCommit(failsafeLayer.effectiveReaction(), failsafeNow);
        }
        // Ahead of the holdsControl gate below, which returns during a Pause and would
        // leave the list frozen mid-way. Nothing mines while it drains, whatever the
        // reaction: a list longer than the pause window waits for the list rather than
        // being cut off by the pause lifting.
        switch (failsafeCommandRunner.tick(failsafeNow)) {
            case IDLE -> { }
            case RUNNING -> {
                standDown();
                return;
            }
            case FINISHED -> {
                standDown();
                // toggle() runs onDeactivate() synchronously, which unsubscribes this
                // handler. The alert above wants a frame, so it is still only queued at
                // this point — but the capture is driven by SmoleBot's tick, not this
                // module's, and that keeps running regardless of SuperMiner's own state,
                // so the queued capture still resolves normally after we deactivate. This
                // is the one alert that most needs to arrive.
                toggle();
                return;
            }
        }
        if (failsafeLayer != null && failsafeLayer.holdsControl(failsafeNow)) {
            standDown();
            return;
        }
```

With an empty `failsafe-commands` this is behaviour-identical to what it replaces: a `Disable` commit arms a sequence that is `done()` on construction, so `tick` returns `FINISHED` in that same tick and toggles off exactly where the old block did.

- [ ] **Step 8: Append the runner's token to the diag line**

In `tick`, the single `diag.failsafeToken` assignment at line 347 becomes three lines, staying exactly where it is — before the `pollChatDisarmed` block and before the commit handling:

```java
        diag.failsafeToken = failsafeLayer == null ? "off" : failsafeLayer.diagToken(failsafeNow);
        String cmdToken = failsafeCommandRunner.diagToken();
        if (!cmdToken.isEmpty()) diag.failsafeToken += " " + cmdToken;
```

It must stay ahead of the pump rather than move below it, because a `RUNNING` tick returns from inside the switch: an append placed after would only ever run on ticks where no list was draining, which is precisely when the token has nothing to say.

- [ ] **Step 9: Verify the whole suite still passes**

Run: `./gradlew test -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)"`
Expected: BUILD SUCCESSFUL, same count as Task 2 Step 5. No test covers `SuperMiner.tick` directly — it needs a client — so this step is checking that nothing else broke.

- [ ] **Step 10: Build the jar**

Run: `./gradlew build -Dorg.gradle.java.home="$(/usr/libexec/java_home -v 21)"`
Expected: BUILD SUCCESSFUL, a remapped jar in `build/libs/`. This is the artifact the in-game verification uses.

- [ ] **Step 11: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/superminer/runtime/MinerSettings.java \
        src/main/java/ru/smole/addon/feature/SuperMiner.java
git commit -m "feat(superminer): run commands when a failsafe trips

failsafe-commands, typed one line a second on a Pause or a Disable. The
Disable now waits for the list instead of switching off in the commit
tick; an empty list keeps that path bit-identical to before.

The pump sits ahead of the holdsControl gate — behind it the tick returns
during a Pause and the list would never advance.

New diag token: cmd:<sent>/<total>.

Co-Authored-By: Claude Opus 5 (1M context) <noreply@anthropic.com>"
```

---

## In-game verification (operator, not the implementer)

Nothing below can be automated — it needs a live server. Hand these to the user with the jar from Task 3 Step 10.

1. Set `failsafe-reaction` to `AlertOnly`, put `/hub` in `failsafe-commands`, trip a failsafe (walking a friend up to you trips `player nearby`). Expect: the alert fires, **no** command is typed.
2. Set `failsafe-reaction` to `Pause`, keep `/hub`. Trip it again. Expect: the miner stands down, one second later `/hub` is typed, and the module resumes after the pause without switching off. `fs` shows `cmd:0/1` while the line is pending and drops the token once the list is done — the terminal `cmd:1/1` never appears, because the runner clears its counters in the same tick it finishes. That is the token working, not failing.
3. Empty `failsafe-commands`, set `failsafe-reaction` to `Disable`, trip it. Expect: the module switches off in the same tick it always did — no added delay.
4. Put three lines in, keep `Disable`, trip it. Expect: three lines a second apart, then the module switches off — not before.
