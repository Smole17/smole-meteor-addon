# SuperMiner — nearest-first mining + walk-exclusion safety valve

**Date:** 2026-07-04
**Status:** approved (design)

## Problem

Two user-reported symptoms, both in the walk-target / mine-vs-walk subsystem of
`SuperMiner`:

1. **"Reposition / thinking before acting is slow; toggling the module off/on
   makes it fast again."** Confirmed root cause: `walkExclusions` accumulates
   over a session and, in the default (non-layer) config, is **only** cleared by
   a module toggle. The three `walkExclusions.clear()` sites
   (`SuperMiner.java:2509/2536/2551`) are all gated on `useArea && layerMining`,
   which is off by default. As failed/stuck walk targets pile up
   (`excludeWalkColumn`, and `giveUpWalk → excludeWalkCluster` stamps up to a
   5×5×5 = 125-block neighbourhood at TTL 600 ticks / 30 s), `computeWalkTarget`
   is pushed to farther clusters or returns `null` → `tickWalking` drops to
   IDLE and dawdles until 30 s TTLs expire. A toggle wipes the whole set at
   once, which is why it "fixes" it. Investigation ruled out backoff/cooldown
   accumulation (all self-resetting) and found the async-search churn and the
   main-thread `findMiningPosition` hitch to be real but bounded/constant, not
   the accumulate-until-toggle signature.

2. **"It walks too far when it could dig blocks right in front of it."**
   `MineVsWalkPolicy.mineInPlace` decides *walk* whenever a denser mass sits
   within the trek gate (`max(8.0, range*1.8)` ≈ 8 blocks) and is not yet snug,
   abandoning blocks reachable right now to trek toward it.

The two are the same coin: exclusion accumulation pushes the walk target even
farther, amplifying the "walks too far" feel.

## Non-goals

- `computeWalkTarget` cluster **scoring stays unchanged** (density-biased). It
  only chooses a target when nothing is reachable; walking to a solid mass
  rather than a lone straggler there is correct and preserves the existing
  anti-nibble behaviour. Confirmed with the user.
- No change to `exclude()` TTL semantics (kept minimal; the safety valve is
  sufficient).
- No change to the async pathfinding churn or the `findMiningPosition`
  main-thread cost in this change (tracked separately as lower-priority
  hardening).

## Component 1 — Walk-exclusion safety valve

**Where:** `SuperMiner.computeWalkTarget()` (`SuperMiner.java:1746`).

- Extract the cluster scan (the loop that produces `best`) into a private
  helper `scanWalkTarget()` returning the best non-excluded cluster (or `null`).
- After the scan: if `best == null` and `walkExclusions.size() > 0` and a small
  cooldown has elapsed, call `walkExclusions.clear()` and re-scan **once**. This
  reproduces automatically what a manual toggle does today — the miner recovers
  its walk targets instead of idling until TTLs expire.
- Rate-limit with a `walkExclusionClearCooldown` field (decremented each tick
  alongside the other cooldowns) so a genuinely dead area does not trigger a
  tight clear→retry→fail loop. Set the cooldown when a safety clear fires.
- The decision predicate goes in a new pure policy for unit-testing, mirroring
  `DigDownPolicy` / `PathReuse`:

  ```java
  // WalkStarvationPolicy
  static boolean shouldClearExclusions(boolean noTargetFound,
                                       int exclusionCount,
                                       int clearCooldown) {
      return noTargetFound && exclusionCount > 0 && clearCooldown <= 0;
  }
  ```

**Reset:** the new cooldown field is zeroed in `onActivate()` like the others.

## Component 2 — Always mine reachable-upper before trekking

**Where:** `MineVsWalkPolicy.mineInPlace` + `SuperMiner.mineBeatsWalk`.

New rule (drop the trek-gate distance comparison):

```java
if (!hasReachable) return false;
if (!hasWalkTarget) return true;
if (walkTargetNearMass || walkTargetLocalMass) return true;
return reachableIsUpper;   // was: reachableIsUpper && walkTargetDistSq > trekGateSq
```

- Any reachable block at or above the feet is mined now; the miner only walks
  when nothing is reachable there (floor-only defers to the dig-down machinery
  via `near`/`local`, unchanged — this preserves the no-bore-down guard).
- Drop the now-unused `walkTargetDistSq` and `trekGateSq` parameters from
  `mineInPlace`. Remove the dead `SuperMiner.trekGateSq()` and the
  `TREK_GATE_MIN` / `TREK_GATE_RANGE_MULT` constants if they have no other
  users.
- `mineBeatsWalk` short-circuits `return true` when `upper`, so the pricey
  `hasLocalMass` pass runs only for the floor-only case.

## Testing

- `WalkStarvationPolicyTest` (new): truth table for `shouldClearExclusions`.
- `MineVsWalkPolicyTest` (update): the two anti-nibble cases
  (`close_denser_mass_within_trek_gate_is_approached_not_nibbled`,
  `walk_target_exactly_at_trek_gate_is_approached_not_mined`) now assert **mine
  in place** (the intentionally changed contract); floor-only still walks;
  no-reachable still walks; near/local still mine. Drop the `TREK_GATE_SQ`
  test constant and the two dropped params from all call sites.
- Build + tests on **JDK 21** (JDK 25 breaks Lombok in this repo).
- In-game verification is performed by the user (MC cannot be driven here):
  confirm (a) with blocks in front the miner mines them instead of walking to a
  nearby mass, and (b) after a long session it keeps repositioning promptly
  without a manual toggle.

## Risks

- Component 2 intentionally removes the trek-gate approach behaviour; on sparse
  terrain the miner may make slightly more short hops (accepted by the user).
- The safety valve may retry a truly-unworkable cluster after clearing; the
  cooldown bounds the retry rate and the `giveUpWalk` 3 s cost gates each
  attempt.
