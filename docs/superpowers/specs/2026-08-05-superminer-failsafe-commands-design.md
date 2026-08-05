# SuperMiner: run commands when a failsafe trips

**Date:** 2026-08-05
**Status:** design approved, implementation pending
**Field report:** «Добавь возможность написать команды при возникновении любого из failsafe»

## What is being added

A `failsafe-commands` list. When the failsafe layer commits — a forced rotation, a
teleport, a server screen, a world change, a player standing over us, a chat mention —
the configured lines are typed out, one per second, the way the operator would type
them: `/hub`, `/logout`, `.disconnect`, or a plain sentence in chat.

The session limit already does exactly this at the end of the hours budget. Nothing
did it for the failsafe, so the one event the operator most wants to answer — somebody
is working on this client right now — could only pause or switch off.

## Decisions taken with the user

| Question | Decision |
|---|---|
| One list or one per failsafe type? | **One shared list.** The type is already named in the chat line and the Discord alert; six settings would push the other way from the 2026-08-03 settings collapse. |
| Which reactions run it? | **Pause and Disable, not AlertOnly.** `AlertOnly` is documented as "report and keep mining, for tuning the thresholds against a live server before trusting the reaction", and `EscalationPolicy` already exempts it. A `/hub` fired during calibration would break that contract. |
| Disable switches the module off in the commit tick. What wins? | **The list wins.** Stand down, drain the list at one line per second, *then* toggle off — the shape `SessionLimiter` already uses. |
| How often? | **Every commit.** A commit that lands while a list is still draining does **not** restart it; the running list finishes. No cooldown knob — the arbiter already collapses a burst of symptoms into one commit. |

## Architecture

### `CommandSequence` — renamed from `SessionEndSequence`

The existing class is not about the end of a session. It is a list of lines, a start
time and a gap: `next(nowMs)` yields at most one line per call, the first due one gap
*after* the sequence opens, blanks dropped at construction so a stray empty row does
not buy a silent second. All of that is exactly what the failsafe needs.

Renamed to `CommandSequence`, `SessionEndSequenceTest` renamed with it. Behaviour
unchanged; `SessionLimiter` updated to the new name.

### `CommandSink` — extracted from `SessionLimiter.send`

The client-touching half, lifted verbatim into `runtime/CommandSink`:

- no player or no network handler → drop the line (the sequence still advances);
- leading `.` → `Commands.dispatch`, wrapped in a broad `catch (Exception)` so a
  Meteor command that throws while executing cannot take down the tick;
- everything else → `ChatUtils.sendPlayerMsg`, which makes the same `/`-vs-chat split
  the client makes when a line is typed by hand.

Signature `send(String line, String label)`; the label appears in the warning
("session-end command failed" / "failsafe command failed"). Extracted rather than
duplicated so the two callers cannot drift apart.

### `failsafe/FailsafeCommandRunner` — new

Holds the sequence for failsafe commits. Takes `Supplier<List<String>> commands` and
`Consumer<String> sink` rather than `MinerSettings` and the client, so the whole state
machine is unit-testable with no Minecraft classes loaded.

```java
void   onCommit(FailsafeReaction effective, long nowMs)
Status tick(long nowMs)          // IDLE | RUNNING | FINISHED
void   onDeactivate()
String diagToken()               // "" when idle
```

- `onCommit` ignores `AlertOnly`; otherwise arms
  `new CommandSequence(commands.get(), nowMs, CMD_GAP_MS)` and records whether this
  trip was a `Disable`.
- A commit that arrives while a sequence is in flight does **not** restart the list —
  but if it is a `Disable`, it still promotes the pending outcome to `Disable`. The two
  halves are separate on purpose: "do not retype the list" must not become "lose the
  shutdown". The escalation path makes this concrete — `EscalationPolicy` promotes a
  Pause to a Disable on a repeat commit, which is exactly a Disable landing on top of a
  Pause's still-draining list. Dropping it would leave the module mining after the very
  event that was supposed to end the session. The promotion is one-way: a later Pause
  never demotes an armed Disable.
- `tick` returns `RUNNING` while lines remain, and on the tick the list empties returns
  `FINISHED` if the arming trip was a `Disable`, `IDLE` if it was a `Pause`.
- `CMD_GAP_MS = 1000`, a constant for the same reason it is one in `SessionLimiter`:
  two or three lines a second apart is ordinary typing and nothing here wants tuning
  per server.

**An empty list reproduces today's behaviour exactly.** An empty `CommandSequence` is
`done()` on construction, so `tick` returns `FINISHED` in the very tick of the commit
and the `Disable` toggles off there, as it does now. Operators who never fill the list
see no change at all.

### Wiring in `SuperMiner.tick()`

The `if (disabling) { standDown(); toggle(); return; }` block (currently lines 355-365)
becomes a pump, placed **before** the `holdsControl` gate — behind it the tick returns
during a Pause and the sequence would never advance:

```java
if (tripped != null) {
    notifications.failsafeTripped(...);              // unchanged, at commit time
    failsafeCommands.onCommit(failsafeLayer.effectiveReaction(), failsafeNow);
}
switch (failsafeCommands.tick(failsafeNow)) {
    case IDLE     -> { }
    case RUNNING  -> { standDown(); return; }
    case FINISHED -> { standDown(); toggle(); return; }
}
if (failsafeLayer != null && failsafeLayer.holdsControl(failsafeNow)) {
    standDown();
    return;
}
```

The old `disabling` flag also tested `cfg.failsafe.get()`. That test is dropped rather
than moved: `SuperMinerFailsafe.tick` returns null outright when the layer is switched
off, so `tripped != null` already implies it.

Three properties this ordering buys:

1. **The alert never waits for the commands.** The chat line and the Discord
   notification are posted at commit time, ahead of the first command. The Disable
   alert is the one that most needs to arrive, and it still leaves before anything can
   go wrong with a command.
2. **Nothing mines while the list drains**, whatever the reaction. If the list outruns
   the 30 s pause window (~29 lines), mining waits for the list rather than the list
   being truncated by the pause lifting.
3. **The session limit stays downstream.** It already sits after the failsafe on
   purpose — its commands must not be typed while somebody is standing over the
   player — and a `RUNNING`/`FINISHED` return keeps it there.

`onDeactivate` clears the runner alongside `failsafeLayer.reset()`, so a kick or a
manual toggle mid-sequence does not leave a list armed for the next activation.

## Setting

`failsafe-commands`, a `StringListSetting` in the Failsafe group, default empty,
`visible(failsafe::get)`. Description states: runs on Pause and Disable but not on
AlertOnly; one line per second; a `/` line is a server command, a `.` line is a Meteor
command, anything else is said in chat; a Disable waits for the whole list before the
module switches off; and that a `.disconnect` placed first cuts the lines after it.

`session-end-commands` currently asserts that a failsafe Disable does not run commands.
That sentence is amended to point at the new setting.

## Diagnostics

`FailsafeCommandRunner.diagToken()` returns `cmd:<sent>/<total>` while a sequence is
live and `""` otherwise; `SuperMiner` appends it to `diag.failsafeToken`, which is
already built there from `failsafeLayer.diagToken(now)`, so the pair reads as one `fs`
token. Without it the next report of "команды не ушли" has no observable to read, and the diag
token set doubles as the build fingerprint that dates a jar.

## Tests

Written first, all pure:

- `FailsafeCommandRunnerTest`
  - `AlertOnly` does not arm.
  - A commit while a sequence is in flight does not restart it.
  - A `Disable` landing on an in-flight `Pause` sequence does not restart it but does
    make it finish in `FINISHED`.
  - A `Pause` landing on an in-flight `Disable` sequence leaves it finishing in
    `FINISHED`.
  - An empty list returns `FINISHED` in the commit tick for a `Disable`.
  - An empty list returns `IDLE` in the commit tick for a `Pause`.
  - A `Pause` list finishes in `IDLE`; a `Disable` list finishes in `FINISHED`.
  - Lines leave one per second, one per tick, never two in one call.
  - `onDeactivate` disarms; the next commit starts a fresh sequence.
- `CommandSequenceTest` — the renamed existing test, coverage unchanged.

## Known behaviour, accepted

- **`SERVER_SCREEN` fires with a server GUI open** — a captcha or a check panel. Chat
  and commands are not blocked by an open screen, so the list runs normally and a
  `/hub` will execute with the captcha on screen. That is the intended answer to a
  check panel, and it is recorded here so it is not later read as a bug.
- **A `.disconnect` in the list ends the rest of it.** Meteor kills the module on
  `GameLeftEvent`, so lines after it are never typed. Same property the session-end
  list has; it is an ordering question for the operator, not a defect.
- **A dropped line still consumes its second.** With no network handler the sink
  discards the line and the sequence advances anyway — the same trade `SessionLimiter`
  makes, so a disconnect mid-list cannot wedge the shutdown.
