# SuperMiner layer clear percent — design

Date: 2026-08-04
Status: approved, awaiting implementation
Scope: area + layer-mining only (`use-area` AND `layer-mining`). No change to free-Sweep's
depth cap or layer dwell, to the Sweep crumb-stop, to the failsafe layer, or to the notify
pipeline's kinds and rate limits.

A band no longer has to be mined clean before the miner drops to the next one. The
operator says how much of it is enough; the rest is written off, and a written-off band is
never climbed back to. When there is nothing left below to drop into, the miner stands
still and waits for the mine to reset rather than scavenging the last few blocks.

---

## 1. Why

In area + layer mode a band advances only when `scanner.blocks` is empty — that is, when
every in-list block of the band, anywhere in the box, is gone. Two watchdogs exist behind
that (`LAYER_STUCK_THRESHOLD` = 60 ticks with no workable candidate, `LAYER_TREK_THRESHOLD`
= 100 WALKING ticks with no break), but both are escape hatches for a wedged miner, not a
progress rule: a miner that keeps finding one more crumb to grind resets them forever.

So the endgame of every band is the slowest and least human part of the session — trekking
the box to pick off scattered leftovers at a fraction of the ~20 BPS a face gives. The
design priority for this module is throughput plus human-looking behaviour, not a
perfectly mined layer (see `superminer-design-priority`); grazing the next band down is
explicitly fine.

## 2. The setting

One new knob, appended to the **Mining Area** group after `top-to-bottom`. Appending
inside an existing group disturbs no saved key (see the warning at the top of
`MinerSettings`).

| Name | Type | Default | Bounds | Visible |
|---|---|---|---|---|
| `layer-clear-percent` | `IntSetting` | `75` | min 0, max 100, slider 0–100 | `use-area && layer-mining` |

- **100** reproduces today's behaviour bit for bit: the band advances only once it is
  empty.
- **75** (default) leaves a quarter of the band behind.
- **0** means "mine what is within reach, then drop" — a legitimate fastest-descent mode,
  not a degenerate one, so it is allowed.

## 3. `LayerClearPolicy` — the arithmetic

`ru.smole.addon.feature.superminer.LayerClearPolicy`. Pure, no Minecraft types, beside the
other policies. Everything below is a static function of ints.

```java
public static final int UNSET = -1;

static int  trackBaseline(int baseline, int remaining);            // UNSET -> remaining; else max
static boolean regenerated(int baseline, int remaining);           // remaining > baseline
static boolean cleared(int baseline, int remaining, int percent);  // the threshold test
static int  settle(int ticks, boolean cleared, boolean workableInReach);
static boolean liftedOffBand(int playerY, int bandMaxY, int tolerance);
```

`cleared` is `baseline > 0 && (long)(baseline - remaining) * 100 >= (long) percent * baseline`.
No special case is needed for either end: at `percent == 100` the inequality holds only
when `remaining <= 0`, and at `percent == 0` it holds from the first tick a non-empty band
is measured.

`settle` is `cleared && !workableInReach ? ticks + 1 : 0` — a counter that only runs while
both hold.

### What the percentage is measured against

`scanner.blocks.size()`.

In area mode `BlockScanner.collect` skips the distance test entirely (`if (!areaMode)`),
and applies no reach, LOS or accessibility filter. So in this mode the scan set is a
census of every mineable, in-list block of the current band across the whole box, and its
size is independent of where the player stands. `baseline` is that size when the band
became current; `remaining` is that size now.

The alternative — mined cells over band volume — was rejected: blocks outside the list and
air that was already there before the session would inflate the reading with no work done.

`baseline` grows but never shrinks on its own (`trackBaseline`), so a mine that regenerates
under the miner is caught by `regenerated` before the growth is absorbed. The caller must
therefore ask `regenerated` **before** calling `trackBaseline` on the same tick.

## 4. When a band advances

The threshold **permits**; the absence of work nearby **triggers**:

```
cleared      = LayerClearPolicy.cleared(baseline, remaining, layer-clear-percent)
hasWorkable  = selector.hasMineableCandidate()
advance when cleared && !hasWorkable for LAYER_CLEARED_SETTLE_TICKS (10) consecutive ticks
```

`hasMineableCandidate()` already means exactly "a reachable, visible, breakable,
non-excluded, floor-gated block within `range`", and `LayerPlanner` already calls it once
per tick, so the trigger costs nothing new. Half a second of settling keeps a one-tick
raycast flicker from dropping a band.

Below the threshold nothing changes at all: the empty-band advance and both watchdogs
stand as they are.

**Why the descent then works with no further change.** The trigger requires that nothing
is workable within reach, and the block under the feet is workable when it exists (the
sweep digs its own column). So by the time the trigger fires the miner is standing on the
band floor with the next band directly under its feet, and `DigDownPolicy.allowed` grants
the floor whenever the walk target is below the feet — which every candidate in the new
band is. No new descent mechanism is needed, and `LayerDescentPolicy`/`descendNow` stays
what it is in this mode: structurally inert, because a `layerHeight`-tall band can never
supply the `DESCEND_FLOOR_SOLID_MIN = 3` contiguous floor blocks it asks for.

## 5. Retirement, and standing down at the bottom

Leaving a remnant in every band creates a problem the clean-sweep rule never had: leftovers
accumulate above the miner, and `closestLayerToPlayer` picks the nearest band that still
has blocks — which would point the miner **up**, at blocks it cannot climb to. Ladder
ascent and layer ascent are both tombstoned and must not be resurrected.

So:

- **Retirement.** A band left behind — by any of the four advance paths — is recorded in a
  `BitSet retired` on `LayerPlanner`. `closestLayerToPlayer` skips retired bands when
  looking for a band that still has blocks, so the miner only ever looks down.
- **Exhaustion.** When a band is retired and there is no next band below, `LayerPlanner`
  sets `exhausted` — immediately, with no search for a band elsewhere that still has
  blocks. By construction the only such bands are **above**: the index has already walked
  every band below the one the miner started on, so anything left is either retired or was
  never reachable in the first place, and a band above is blocks the miner cannot climb to.
  Sending it after those buys a few seconds of walking under an unreachable mass before the
  trek watchdog writes that band off too — the scavenging this feature exists to stop, in
  its most useless form.
  `exhausted()` reads false unless `use-area && layer-mining`, so turning layer mining off
  mid-session cannot freeze the module; and `onModeOff()` — called by `SuperMiner.onTick`
  on the ticks the mode is off — drops the write-offs entirely, because `tick()` does not
  run there and nothing else would ever clear them when the operator switches banding back
  on.
- **Standing down.** `MinerStateMachine.tick()` gains an early exit, mirroring the Sweep
  crumb-stop's: IDLE, `targetBlock`/`nextTarget` cleared, `walker.releaseAllKeys()`,
  `releaseCreepForward()`, `diag.tick()`, return. No walking, no aiming, no grinding of the
  three blocks still standing. A player who has worked a mine out waits or teleports; the
  miner can only wait.
- **Resuming.** Retirement and exhaustion are cleared on exactly two signals, and both are
  cheap:
  1. **The lift** — `LayerClearPolicy.liftedOffBand(playerY, bandMaxY, tolerance)` inside
     `recalculateLayerIfNeeded`, using the tolerance that method already computes
     (`max(4, layerHeight + 2)`). Being above the band you were working is the signature of
     the mine's reset teleport. A fall is not a lift, so descending through the mine never
     clears anything.
  2. **Growth under the feet** — `regenerated(baseline, remaining)`, i.e. the current band
     holds more blocks than its baseline. For this to fire on the retired bottom band, the
     baseline is re-taken at the moment of exhaustion (`baseline = remaining`), so any
     refill reads as growth.

  Both also clear `bandBaseline` and the settle counter, and both rescan.

`LayerPlanner.tick()` therefore runs in this order:

1. `recalculateLayerIfNeeded()` — which may detect the lift and clear everything;
2. read `remaining = scanner.blocks.size()`, ask `regenerated` (resuming if so), then
   `trackBaseline`;
3. **if `exhausted`, return** — the band's advance logic is not run at all, so nothing
   churns while waiting. The scan keeps running (it is driven from `SuperMiner.onTick`
   before this, and is what resume signal (2) reads), and the state machine's stand-down
   holds the body still.
4. otherwise the advance triggers, in today's order, with the new cleared-and-settled
   trigger among them.

`LayerPlanner.reset()` (called from `onActivate`) clears retirement, exhaustion, the
baseline and the settle counter with everything else.

`restartFromClosestLayer` is **removed**, and with it the restart cooldown. Its whole job
was to find a band elsewhere once the descent ran out, and per the paragraph above there is
never a usable one — the displacement handler (`recalculateLayerIfNeeded`, which re-picks
after a fall or a teleport) and the two resume signals cover every case it used to. The
nearest-band search it shared survives as `closestLayerWithBlocks`, used by `startLayer`.

## 6. Wiring

| File | Change |
|---|---|
| `superminer/LayerClearPolicy.java` | new — the five pure functions above |
| `runtime/MinerSettings.java` | `layer-clear-percent`, appended to `sgArea` |
| `runtime/LayerPlanner.java` | baseline + settle counter + `BitSet retired` + `exhausted`; all four advance paths route through one `retireAndAdvance()`; one `onBandChanged()` resets the per-band state everywhere the index moves |
| `runtime/MinerStateMachine.java` | new `BooleanSupplier layersExhausted` constructor parameter; the stand-down early exit |
| `feature/SuperMiner.java` | passes `layers::exhausted` (the field is declared before `stateMachine`, so a method reference is safe); wires the diagnostics supplier |
| `runtime/MinerDiagnostics.java` | one more lazy supplier and the `layer` token; `layer-clear-percent` added to `[SM cfg]` |

`LayerPlanner` already receives the state machine's state through a lazy lambda, and the
state machine is constructed after `layers`, so the new dependency introduces no cycle and
needs no `wire()` call. The diagnostics supplier does need laziness — `diag` is constructed
before `layers` — which is the pattern the existing `layerTrekTicks` supplier already uses.

## 7. Diagnostics

`LayerPlanner` formats its own token; `MinerDiagnostics` prints it in the per-second line:

```
layer 3/9 82%/75 ret4      band index / total, mined% / threshold, bands retired
layer 8/9 wait             standing down on a worked-out mine
layer off                  not in area + layer mode
```

`[SM cfg]` gains `clear %d` beside `layer`/`h`/`t2b`, so the threshold in force is visible
without asking.

Between them these answer the two questions a report will raise: whether the threshold was
ever reached (`82%/75` climbing but no band change means the trigger, not the arithmetic),
and whether a silent session is a wedge or a deliberate wait (`wait`).

## 8. Deliberately unchanged

- **The Sweep crumb-stop keeps its layer-mode exemption.** It compares cluster density, not
  band progress: a band 40% mined but scattered would stop the miner while
  `hasMineableCandidate()` stayed true, so the 60-tick watchdog would never advance the
  band either — 0 BPS with both valves deadlocked, which is a failure this module has
  already had once (`superminer-layer-overgrind-rootcause`). The narrow, deadlock-free
  version of "do not grind crumbs" is `exhausted`, which can only be reached when there is
  provably nothing left to descend into.
- **The STUCK / "Not mining" alert is not suppressed while standing down.** A miner parked
  at a worked-out mine for the configured number of minutes is worth reporting, and the
  existing alert says exactly that.
- **Free-Sweep's depth cap and layer dwell** are untouched; they are gated on
  `!useArea` and this feature exists only inside an area.

## 9. Accepted limitation

If the mine regenerates **without** lifting the player, the miner works the band it is
standing in, retires it, and waits. It cannot go back up: both ascent mechanisms were
removed as unworkable and are tombstoned. This is accepted rather than solved — the mines
this module is used on reset by teleporting the player to the top, which is signal (1)
above.

## 10. Tests

`LayerClearPolicyTest`, JUnit 5, beside the other policy tests:

- `trackBaseline`: UNSET adopts the first census; a shrinking band keeps its baseline; a
  growing band raises it.
- `regenerated`: false while mining down, true the moment the band holds more than its
  baseline, false at equality.
- `cleared`: below / at / above the threshold; `percent == 100` only on an empty band;
  `percent == 0` on the first measurement; `baseline == 0` is never cleared; a band that
  grew past its baseline (negative progress) is never cleared.
- `settle`: counts only while cleared and starved, resets on either a workable block or a
  band that fell back below the threshold, and reaches the settle threshold in exactly ten
  ticks.
- `liftedOffBand`: above the band top by more than the tolerance is a lift; at the
  tolerance is not; anywhere below the band is not, however far.

`LayerPlanner`, `MinerStateMachine` and the settings are Minecraft-coupled and stay
unit-test-free, as the rest of `runtime/` does; they are verified in game.
