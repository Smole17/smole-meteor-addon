# SuperMiner session limit — design

Date: 2026-08-04
Status: approved, awaiting implementation
Scope: SuperMiner only. No change to the failsafe layer, the notify pipeline's kinds or
rate limits, or the Discord bot's command set.

A working budget for the module, in hours. When it is spent, SuperMiner stops mining,
types a configured list of commands the way the operator would, and switches itself off.

---

## 1. Why a budget and not a stopwatch

The obvious implementation — "reset the clock in `onActivate`, fire N hours later" —
does not survive the way this module is actually stopped and started. `/pause 30` from
Discord toggles the module off and back on (`CommandExecutor.pause`), a failsafe `Pause`
reaction stands it down, a kick deactivates it entirely (SuperMiner does not set
`runInMainMenu`, so Meteor's `Modules.onGameLeft` kills it). Under a per-activation
stopwatch a session that is interrupted every twenty minutes never reaches the limit at
all, which is the opposite of what the setting is for.

So the accounting is a **budget that is spent, not a stopwatch that is read**:
active time accumulates across activations, and only the limit firing resets it.

## 2. Settings

A new `SettingGroup` named **Session**, created last in `MinerSettings`' constructor so
it renders after Render. Both keys are new, so no saved config is disturbed — the
rename/move hazard documented at the top of `MinerSettings` does not apply here.

| Name | Type | Default | Bounds |
|---|---|---|---|
| `session-limit-hours` | `DoubleSetting` | `0.0` (off) | min 0, max 24, slider 0–12 |
| `session-end-commands` | `StringListSetting` | `List.of()` | visible only while `session-limit-hours > 0` |

`session-limit-hours` is a double on purpose: `0.5` is a half-hour session, and an
integer setting would make the shortest usable budget an hour.

Descriptions state plainly that the budget accumulates across toggles, and that the
list runs **only** when the hours run out — not on a manual toggle, not on `/stop` from
Discord, not on a failsafe `Disable`.

## 3. `SessionLimitPolicy` — the budget

`ru.smole.addon.feature.superminer.SessionLimitPolicy`. Pure, no Minecraft types, time
arrives as `nowMs`. Lives beside the other policies in the `superminer` package.

State: `spentMs` (folded, completed spans) and `activeSinceMs` (`Long.MIN_VALUE` when
inactive).

```java
void onActivate(long nowMs);          // starts a span
void onDeactivate(long nowMs);        // folds the open span into spentMs
long elapsedMs(long nowMs);           // spentMs + the open span, if any
boolean expired(long nowMs, long limitMs);   // limitMs <= 0 -> always false
void reset(long nowMs);               // spentMs = 0, open span restarted from nowMs
```

`expired` is a question, not a trigger: it has no side effects, so the caller decides
when the budget is actually consumed. `reset` takes `nowMs` because it may be called
while a span is open and must not carry that span's elapsed part into the fresh
budget.

`nowMs` is `MinerClock.nowMs()`: monotonic, arbitrary origin. Only differences are
taken here, which is exactly what that clock is safe for.

## 4. `SessionEndSequence` — the command cadence

`ru.smole.addon.feature.superminer.SessionEndSequence`. Also pure. Constructed with the
command list, the moment mining stopped, and the gap between commands.

```java
SessionEndSequence(List<String> commands, long startedMs, long gapMs);
String next(long nowMs);   // the command due now, or null if nothing is due yet
boolean done();            // every command has been handed out
```

Blank entries are dropped by the constructor, so they never consume a slot in the
cadence.

The first command is due at `startedMs + gapMs`, not immediately: the tick that detects
expiry is also the tick that releases the attack key, and a command entering chat in
that same tick is a shape no hand produces. Subsequent commands follow one gap apart.
A caller that misses ticks (lag spike) gets the backlog one command per call, never
several in one tick.

`gapMs` is the constant `SESSION_CMD_GAP_MS = 1000` on `SessionLimiter` — a constant
rather than a setting, matching the settings collapse of 2026-08-03. Two or three lines
a second apart is ordinary typing; nothing here needs tuning per server.

An empty list yields `done() == true` immediately, so the module switches off in the
same tick.

## 5. `SessionLimiter` — the runtime driver

`ru.smole.addon.feature.superminer.runtime.SessionLimiter`. Owns the policy, owns the
sequence once one exists, and is the only place that touches the client. Not unit
tested; the judgement it drives is in the two pure classes above.

```java
enum Status { RUNNING, SHUTTING_DOWN, FINISHED }

void onActivate(long nowMs);
void onDeactivate(long nowMs);   // folds the span, discards any live sequence,
                                 // forfeits the budget if the limit fired
long elapsedMs(long nowMs);
Status tick(long nowMs);
```

`tick`:

- no sequence and not expired → `RUNNING`;
- no sequence and expired → raises a `spent` flag and opens a sequence at `nowMs`, then
  falls through to the branch below. Falling through is what lets an empty command list
  finish in the detection tick itself;
- a sequence exists → sends whatever `next(nowMs)` returns, then `FINISHED` if
  `done()`, else `SHUTTING_DOWN`.

The budget is **not** zeroed at detection, it is zeroed in `onDeactivate` while the
`spent` flag is up. Two reasons. A shutdown interrupted by a kick or a manual toggle
still forfeits the budget, so it cannot re-fire the moment the module comes back — that
is what the flag buys. And the elapsed time stays truthful for the seconds the shutdown
sequence is running, so the `SESSION_END` alert that the shutdown itself produces
reports `3.0/3.0 h` rather than a freshly zeroed `0.0/3.0 h`.

### 5.1 How a line is sent

A private method, mirroring what the client does with the same text typed by hand:

- leading `.` → `Commands.dispatch(line.substring(1))`, wrapped in `try/catch
  (Exception)` with a `ChatUtils.warning` on failure — broader than the declared
  `CommandSyntaxException` on purpose, because a Meteor command can also throw at
  execution time, and nothing a user types into this list may take down the tick. This
  is what makes `.disconnect` and `.toggle <module>` available;
- everything else → `ChatUtils.sendPlayerMsg(line)`, which itself routes a leading `/`
  to `sendChatCommand` and the rest to `sendChatMessage`.

Both sinks need a network handler, so a line is only sent when
`mc.player != null && mc.getNetworkHandler() != null`; without one the sequence still
advances, and the module still switches off.

## 6. Where the check sits in the tick

In `SuperMiner.onTick`, **after** the failsafe block (both the trip branch and the
`holdsControl` stand-down) and **before** the `mc.currentScreen != null` gate:

```java
switch (sessionLimiter.tick(notifyNow)) {
    case RUNNING -> { }
    case SHUTTING_DOWN -> { standDown(); return; }
    case FINISHED -> {
        standDown();
        notifications.noteSessionLimit(cfg.sessionLimitHours.get());
        toggle();
        return;
    }
}
```

The placement is the whole behaviour:

- after the failsafe, so a live `Pause` defers the shutdown. Typing `/spawn` in the
  seconds a staff member is standing over the player is the one moment these commands
  must not run; the sequence starts when the pause lifts.
- before the screen gate, so the operator's own inventory — or a shop GUI left open —
  does not park the module in a shutdown that never completes.
- `standDown()` on both non-running branches releases the walk keys, the path
  executor's keys and (via `head.driveRotation` already being false at the top of the
  tick) the camera. Mining stops on the detection tick, not when the last command has
  been sent.

`onActivate`/`onDeactivate` on the limiter are called from the module's own
`onActivate`/`onDeactivate`. The limiter is a plain field of the module instance, so
the budget survives every deactivation for as long as the client runs; it is not
persisted to disk.

## 7. Notifications

No new `NotifyKind`, no `AlertDispatcher` change. `toggle()` runs `onDeactivate`
synchronously, which already posts `SESSION_END` with uptime, blocks, BPS and position.
That alert simply gains a reason:

- `MinerNotifications.noteSessionLimit(double hours)` stores a one-shot description;
- `endSession(nowMs)` uses it in place of "The session has ended." — reading
  `"Session limit reached (3.0 h)."` — and clears it, so an ordinary stop is unchanged.

`sessionFields` gains one row when `session-limit-hours > 0`:
`Session — 1.4/3.0 h`. It is built from a `LongSupplier` handed to
`MinerNotifications` at construction (`() -> sessionLimiter.elapsedMs(nowMs())`,
written with an explicit `this.` like the module's other forward-referencing lambdas),
so `/status` in Discord answers "how much is left" without the notify package learning
about the limiter.

## 8. Edge cases, decided

| Situation | Behaviour |
|---|---|
| `session-limit-hours = 0` | Never expires. The budget still accumulates, harmlessly. |
| Limit lowered below the time already spent | Fires on the next tick. Intended: it is how the operator ends a session early. |
| Budget runs out while disconnected | The module is already deactivated, so nothing runs. The span was folded at `onDeactivate`, so it fires shortly after the next activation. |
| Budget runs out during a failsafe `Pause` | Deferred until the pause lifts (§6). |
| Kick or manual toggle mid-sequence | `onDeactivate` discards the sequence and, with the `spent` flag up, zeroes the budget — so the next activation gets a full N hours rather than firing at once. |
| Failsafe `Disable` fires in the same tick | The failsafe branch returns first and wins. The budget is untouched and the shutdown commands do not run — matching the decision that only the timer triggers them. |
| Commands configured, limit off | Nothing ever runs; the list is invisible in the GUI. |
| A `.` command that does not parse | Warned in chat, sequence continues to the next line. |

## 9. Tests

`SessionLimitPolicyTest`:

- a single span expires exactly at the limit, not before;
- two spans separated by a deactivation add up (the `/pause` case);
- time between `onDeactivate` and the next `onActivate` is not charged;
- `limitMs <= 0` never expires, whatever has accumulated;
- `reset()` while active zeroes the budget and does not charge the elapsed part of the
  open span to the fresh one;
- `elapsedMs` is correct both while active and while stopped.

`SessionEndSequenceTest`:

- nothing is due before the first gap;
- commands come out in list order, one gap apart;
- a long stall hands out the backlog one per call, not several at once;
- `done()` only after the last command, and immediately for an empty list;
- blank entries are skipped without consuming a slot in the cadence.
