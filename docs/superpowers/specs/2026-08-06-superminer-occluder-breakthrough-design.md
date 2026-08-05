# SuperMiner: break the door, not around it

**Date:** 2026-08-06
**Status:** design approved, implementation pending
**Field report:** «когда он хочет вскопать блок но не может до него дойти то он
скипает блок который ему мешает и не ломает»

## The complaint, stated precisely

A wanted block sits behind another block. The miner cannot aim at the wanted
block, so it silently drops it and re-nominates somewhere else — and it never
breaks the block that was in the way. The mass behind that block is a permanent
dead end from that stance.

The user's own statement of the fix: break what is under the crosshair, so that
a wanted block reached *through* a block the miner does not mine can still be
opened up, when the wanted block itself cannot be broken.

## Diagnosis

Three places, in order.

### 1. Occlusion is detected and then discarded

`BlockScanner.findVisibleAimPoint` builds a list of candidate aim points and
accepts the first one whose eye-ray reaches the target:

```java
if (rayReachesTarget(mc.world, eyePos, point, pos, ShapeContext.of(mc.player))) {
    return point;
}
...
return null;
```

`rayReachesTarget` casts to `hit.getBlockPos()` and compares it to the target.
When they differ, the ray stopped in some other block — the method **knows which
block is in the way** and throws that away, returning `null`. The rejection is
deliberate and correct as far as it goes (`BlockScanner.java:456-458`: *"targets
one block behind a wall — are rejected outright"*), because aiming at a ghost
would mine the wrong block. What is missing is the follow-up.

### 2. The occluded block leaves the candidate set silently

`TargetSelector.collectAimCandidates`:

```java
Vec3d aimPoint = scanner.visibleAimPoint(pos);
if (aimPoint == null) continue;
```

`hasMineableCandidate` mirrors it (`TargetSelector.java:444`). Nothing records
that a wanted block was refused for occlusion specifically, and nothing acts on
it.

### 3. The block in the way is a target only by coincidence

The occluder becomes a target only if it independently qualifies: present in
`scanner.blocks` (so its type passes the list filter, and it is inside the scan
band and the area box), not stuck-excluded, not refused by the vertical brakes.
When it does not qualify, two things are true at once:

- nothing ever nominates it, so the head never points at it; and
- the break gate would let the attack key up on it anyway —
  `releaseForWhitelist = cross != null && !scanner.wantedAt(cross)`
  (`MinerStateMachine.java:1553`).

So "wanted mass behind an unwanted door" is closed both ways.

### Which doors this can actually open

| Door | Openable |
|---|---|
| Type refused by the whitelist/blacklist filter | yes |
| Outside the scan band, or outside the scan sphere | yes |
| Below the feet, refused by the vertical brakes | yes, but that is descent safety |
| The step a committed ascent carve is sparing | yes, but that is jump safety |
| Stuck-excluded, or `hardness < 0` (bedrock, WorldGuard rim) | **no** — the server refuses regardless |

The scope agreed with the user: open the first two. Leave the vertical brakes,
the ascent step and the area box alone — those are not filters of taste, they
are protection against digging out from under the body, dropping a landing, and
leaving the box the user drew. The last row is not fixable by any design.

## Design

### The door

A **door** is the block the eye-ray stops in on the way to a wanted block. The
concept does not exist in the tree today; naming it is most of the work.

### Budget — `BreakthroughPolicy`

A new pure policy in `feature/superminer/`, no Minecraft classes, unit-testable
like its siblings.

- A breakthrough is permitted only when the ordinary candidate set is empty (the
  dead end) **and** the budget is not spent.
- The budget is **3 doors**. Each door actually broken costs one.
- The budget refills **only on a genuine break** — a block the list wants. A
  broken door never refills it.
- It also refills on the events that mean "this is a different mine now":
  module activation and `RelocationWatch` firing. Both already call into the
  selector to drop stance-scoped state.

The second rule is the real safety mechanism, and it needs no timer and no
cooldown. Punch three doors, find ore behind them, break it — three more. Find
nothing — walk away as today, and earn the next three only after a genuine break
somewhere else. A tunnel longer than three blocks is arithmetically impossible.

This is what keeps the module inside its stated design priority (balance BPS and
human behaviour, *not* mine out the whole mine). Unbounded breakthrough would
turn a whitelist user's ore miner into a full-face tunneller, which is exactly
what was rejected when this was scoped.

### Finding the door

`BlockScanner.findOccluder(eyePos, pos)` — the same candidate-aim-point list as
`findVisibleAimPoint`, sharing one internal implementation so the two cannot
drift, but returning `hit.getBlockPos()` where the other returns `null`.

`TargetSelector.findBreakthroughDoor()` — called only on a dead-end tick. Walks
`scanner.blocks` (already nearest-first sorted, already filtered by list, area
and band), takes the blocks that passed every filter *except* visibility, asks
each for its door, and returns the first door that:

- is not air, has `hardness >= 0`, and the held tool makes progress on it
  (`breakDelta > 0`);
- is not stuck-excluded;
- is within range and `isBlockAccessible`;
- has a visible aim point of its own — otherwise it cannot be aimed at either;
- passes `FloorScopePolicy` and `StepDownPolicy` when it is below the feet;
- is not the step of an active ascent carve;
- is inside the area box when area mode is on.

The only gates it is exempt from are the list filter and the scan band.

### Wiring

The door is resolved once per tick and memoized in `TargetSelector.startTick()`.
Two call sites read it and **must** agree, or the state machine flaps
MINING↔WALKING — which is the documented reason `hasMineableCandidate` exists at
all (`TargetSelector.java:401-411`):

- `collectAimCandidates()` — when the list comes out empty, the door is appended
  as the single synthetic candidate. Everything downstream (sweep pick, head
  drive, creep) then works unchanged.
- `hasMineableCandidate()` — the same condition, or MINING is never entered.

`driveBreakGate` (`MinerStateMachine.java:1546`): `releaseForWhitelist` no longer
fires on the committed door. `releaseForFloor`, `releaseForStep` and the attack
latch are untouched — the door satisfies them by construction, but the gate
re-checks them anyway because the body moves between the pick and the break.

**The break watch has to see the door too, or the budget never decrements.**
`SuperMiner.java:505` arms the per-tick break watch only on a *wanted* crosshair
block:

```java
long newWatchId = (attacking && crossNow != null && scanner.wantedAt(crossNow))
    ? crossNow.asLong() : Long.MIN_VALUE;
```

A door is by definition not `wantedAt`, so without this the watch never arms on
it, the break is never observed, the budget stays at 3 and the cap that makes
this design safe does not exist. The condition therefore becomes
`wantedAt(crossNow) || isCommittedDoor(crossNow)`, and the break bookkeeping at
`SuperMiner.java:479-492` splits one way:

- a **door** break spends one unit of budget and does **not** refill it;
- a **genuine** break refills the budget to 3.

Everything else about a break is unchanged: a door break is a real block gone, so
it still counts toward BPS, still resets the mining stall watchdog, and still
feeds `notifications.recordBreak`. Arming the watch on the door also hands the
door to the existing stuck watchdog for free, which is what makes a
WorldGuard-protected door self-excluding rather than a permanent freeze.

### Diagnostics

A new `door` token: `door 2/3 <stone @ +1,+0,+2>` — doors opened this episode
over the budget, plus the last door named the way the whitelist offender is
named. Without it the next session cannot tell "the breakthrough did not fire"
from "the breakthrough was never needed", and the token set is also this
project's build fingerprint.

### Tests

`BreakthroughPolicyTest` — budget arithmetic, refill on a genuine break only,
refusal outside a dead end.

## Explicitly out of scope

- **No new setting.** The 2026-08-03 pass collapsed 39 knobs into constants. This
  is unconditional behaviour, and it is safe to make unconditional precisely
  because it only lives in a dead end and is capped at three.
- **WorldGuard-protected doors stay shut.** The server refuses the break; the
  existing stuck watchdog (`SuperMiner.java:521-530`) excludes the block, and the
  next door search steps past it. No design can do better client-side.
- **No pathfinder change.** This is about line of sight from where the body
  already stands, not about routing.
