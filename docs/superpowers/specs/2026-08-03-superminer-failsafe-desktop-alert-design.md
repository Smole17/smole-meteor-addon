# SuperMiner failsafe desktop alert — design

Date: 2026-08-03
Status: approved, awaiting implementation
Scope: failsafe commits only. No other `NotifyKind` gets a desktop alert.

A native OS notification with a sound, fired on the client machine when a SuperMiner
failsafe trips. It exists for the case the Discord bot does not cover: the operator is
at the keyboard but the game is minimised or on another desktop, and a staff check has
just happened.

---

## 1. Why it is independent of the Discord pipeline

`MinerNotifications.notify()` (`MinerNotifications.java:230`) opens with
`SmoleBot bot = deliveringBot(); if (bot == null) return;` — every alert in the module
is silently dropped when the bot is off, has no token, or has no transport. That is
correct for Discord and wrong for this feature: the whole point is to reach someone who
is *at* the machine, which is exactly the situation in which nobody has bothered to
configure a bot.

So the desktop alert:

- has its own setting, in the **Failsafe** group rather than in `NotifySettings`;
- is read directly in `failsafeTripped()`, **before** and outside the `notify()` call;
- carries its own debounce rather than sharing `AlertDispatcher`'s per-kind window;
- needs no URL, no token, no `SmoleBot` instance.

`AlertDispatcher` and `NotifyKind.FAILSAFE` are untouched.

## 2. Mechanism: an external process, never AWT

The obvious Java answer — `java.awt.SystemTray.getTrayIcon().displayMessage()` — is
unsafe here. Minecraft launches on macOS with `-XstartOnFirstThread`, which hands the
process's first thread to GLFW. AWT on macOS wants that same thread for its own event
loop, so initialising AWT from a mod under that flag risks hanging or killing the
client. `SystemTray` also parks a permanent icon in the tray and has no sound of its
own.

Every OS ships a notification CLI that does both halves of the job in one call, so the
implementation shells out with `ProcessBuilder` from a daemon thread. No AWT class is
loaded on any path.

### 2.1 Commands

**macOS** (`os.name` starts with `Mac`) — two argv elements, no shell, the whole
AppleScript being the single argument to `-e`:

```
["osascript",
 "-e",
 "display notification \"BODY\" with title \"SuperMiner failsafe\" sound name \"Sosumi\""]
```

Notification Center entry plus the system sound in a single call.

**Windows** (`os.name` starts with `Windows`):

```
powershell -NoProfile -NonInteractive -WindowStyle Hidden -Command "<script>"
```

with the script:

```powershell
Add-Type -AssemblyName System.Windows.Forms,System.Drawing;
[System.Media.SystemSounds]::Exclamation.Play();
$n=New-Object System.Windows.Forms.NotifyIcon;
$n.Icon=[System.Drawing.SystemIcons]::Warning;
$n.Visible=$true;
$n.ShowBalloonTip(10000,'SuperMiner failsafe','BODY',[System.Windows.Forms.ToolTipIcon]::Warning);
Start-Sleep -Seconds 6;
$n.Dispose()
```

`NotifyIcon` rather than a WinRT toast: Windows 10 and 11 render the balloon as a
regular toast by themselves, and it does not depend on a registered AppID, which the
WinRT path does. `-NoProfile` keeps a user profile from printing to the pipe or slowing
the spawn. PowerShell's execution policy governs script *files*, not `-Command`, so this
runs on a default machine without configuration.

**Linux** (`os.name` contains `Linux`) — `notify-send -u critical "SuperMiner failsafe" "BODY"`.
Included because it costs one branch; not a target platform and not verified.

**Anything else** — empty argv, and the notifier launches nothing.

### 2.2 Sanitisation

There is no shell on any path, so there is no shell injection. There is still an
injection surface one level up: `osascript` parses the `-e` argument as AppleScript and
PowerShell parses `-Command` as PowerShell, and a quote, backslash, newline or `;` in
the body breaks out of the string literal it sits in.

The body is built from a closed enum (`FailsafeType.label()` and `FailsafeReaction`), so
today nothing hostile can reach it. The filter goes in anyway, as a property of the
boundary rather than of the current caller: a whitelist of letters, digits, space and
`-_.,:()+—`, everything else dropped, truncated to 200 characters.

## 3. Components

New package `ru.smole.addon.desktop`.

**`DesktopCommand`** — pure static, no state:

| Member | Contract |
|---|---|
| `Os detect(String osName)` | `MAC` / `WINDOWS` / `LINUX` / `UNKNOWN` |
| `String sanitize(String)` | whitelist filter, 200-char cap, null → `""` |
| `List<String> argv(Os, String title, String body)` | ready argv; empty list for `UNKNOWN` |

**`DesktopNotifier`** — debounce, OS routing, dispatch:

```java
public DesktopNotifier(Os os, Consumer<List<String>> launcher)
public void fire(String title, String body, long nowMs)
public void reset()
```

The launcher is injected, so the class is testable end to end; the only untested code is
the default launcher lambda, which is `ProcessBuilder` and nothing else. Production
construction reads `System.getProperty("os.name")` once.

Nothing else in the module learns that either class exists.

## 4. Wiring

One setting, in `MinerSettings` beside the other failsafe booleans:

```java
failsafeDesktopAlert = sgFailsafe.add(new BoolSetting.Builder()
    .name("failsafe-desktop-alert")
    .description("Pop a native OS notification with a sound when a failsafe trips — macOS Notification Center, Windows toast. Fires whatever the reaction is, and independently of the Discord notifications, so it works with no bot configured. This is the one that reaches you when the game is minimised.")
    .defaultValue(false)
    .visible(failsafe::get)
    .build());
```

`defaultValue(false)`: the feature spawns an external process, which should never start
happening on its own for someone who merely downloaded the jar. `visible(failsafe::get)`:
with the master toggle off nothing ever commits, so the setting has nothing to control.

One call site, in `MinerNotifications.failsafeTripped()`:

```java
public void failsafeTripped(FailsafeType tripped, boolean disabling, long nowMs) {
    if (cfg.failsafeDesktopAlert.get()) {
        desktop.fire("SuperMiner failsafe",
            tripped.label() + " — " + cfg.failsafeReaction.get(), nowMs);
    }
    notify(NotifyEvent.of(NotifyKind.FAILSAFE, ...));   // unchanged
}
```

`desktop` is a `final` field on `MinerNotifications`, built in its constructor as
`new DesktopNotifier(DesktopCommand.detect(System.getProperty("os.name")), <default
launcher>)`. Construction touches no Minecraft state and cannot fail, so it needs
neither laziness nor the `notifier(bot)` rebuild dance that `AlertNotifier` requires.

`SuperMiner.java` does not change. Its failsafe branch (`SuperMiner.java:297-311`)
already calls `failsafeTripped` before it decides whether to `toggle()`, so the alert is
dispatched before the module can deactivate itself.

Fires for all four `FailsafeType`s and under every `FailsafeReaction`, `AlertOnly`
included — the moment staff is probing you is the moment you want to know, whatever the
module decided to do about it.

## 5. Debounce

60 seconds, owned by `DesktopNotifier`, cleared in `MinerNotifications.startSession()`
alongside `healthWatch.reset()`.

Read from the code rather than assumed: `FailsafeArbiter.poll()` clears the suspicion
queue on commit but arms no post-commit cooldown, and under `AlertOnly` the miner keeps
mining, so a *persisting* condition — a player standing on you, satisfying
`ProximityProbe`'s hold every tick — can commit repeatedly. The debounce makes one staff
check produce one toast.

The window matches `NotifyKind.FAILSAFE`'s `minIntervalMs` (60 000 ms) deliberately: the
desktop toast and the Discord alert report the same underlying failsafe commit, so they
should report it at the same rate rather than the desktop channel replaying a sound
several times for every one Discord message.

## 6. Failure handling

- `redirectOutput(Redirect.DISCARD)` and `redirectError(Redirect.DISCARD)`. Without them
  PowerShell fills a pipe nobody reads and blocks forever. (Note `redirectError`, not
  `redirectErrorStream` — the latter is a `boolean` merge switch and does not discard.)
- No `waitFor()`. The game tick never waits on a process.
- A single-threaded daemon executor with a bounded queue, so a burst cannot spawn fifty
  PowerShells.
- `catch (Exception)` → `SmoleAddon.LOG.warn`. Not `debug`: a Minecraft client logs at
  INFO, so a swallowed error logged at `debug` is an invisible error.

A failed spawn is never allowed to disturb mining.

## 7. Tests

`DesktopCommandTest`

- argv shape per OS; `UNKNOWN` yields an empty list
- `sanitize` strips `"`, `\`, `\n`, `;`, `'`; caps at 200 chars; null → `""`
- `detect` on `Mac OS X`, `Windows 11`, `Linux`, and an unknown string

`DesktopNotifierTest`, driving a capturing launcher

- one `fire` → one launch, carrying the sanitised body
- two `fire`s within 60 s → one launch
- a `fire` after the window → a second launch
- `reset()` re-opens the window immediately
- `Os.UNKNOWN` → no launch at all, whatever the timing

The setting itself is not tested: `DesktopNotifier` has no enabled flag, because the
call site in `failsafeTripped()` is the gate. A `Setting<Boolean>` read is not worth a
test seam.

## 8. Deliberately excluded

- A configurable sound name. macOS accepts an arbitrary sound, Windows does not, so the
  setting would be platform-dependent for a cosmetic gain.
- A window-focus gate. macOS suppresses notifications in fullscreen by itself, and the
  sound is wanted either way.
- A louder or distinct treatment for the `Disable` reaction. Same toast, different text.
- Desktop alerts for the other `NotifyKind`s. Those are what the bot is for.

## 9. Incidental correction

`FailsafeReaction.AlertOnly`'s javadoc reads "Report only: chat line, sound, Discord
notification." No sound existed anywhere in the tree. The comment is accurate once this
lands, and gets a pointer to the setting that controls it.
