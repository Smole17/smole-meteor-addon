# SuperMiner: mine the ceiling you are standing under

**Date:** 2026-08-04
**Status:** design approved, implementation pending
**Field report:** «SuperMiner не ломает блоки прямо над ним, хотя это было бы неплохо»

## The complaint, stated precisely

The miner already breaks blocks two levels above its feet — the reported session
shows `shape 3col dy 0/0/0/3` (every break in the `+2 and up` bucket) and
`aim <minecraft:tnt @ -3,+2,+0>`. What it cannot do is work the ceiling it is
standing *under*: a block overhead, or one column over, is never broken.

The scope agreed with the user is **the whole near ceiling**, not just the block
directly over the head, and it is to be an **ordinary candidate** — not a
priority, not a last resort.

## Diagnosis

The candidate set is not the problem, and neither is target selection. Both
already favour the ceiling:

- `BlockScanner.BAND_ABOVE = 3` puts everything up to `feet + 3` in the scan.
- `TargetSelector` ranks at-or-above-feet blocks *above* the floor regardless of
  distance ("Nearest-first: an at-or-above reachable block always mines here").
- `BlockScanner.isBlockAccessible` passes `heightDiff <= 2` unconditionally, and
  `+3`/`+4` when the horizontal offset is within 2.

The ceiling is unreachable purely in the aim geometry, in two independent places.

### 1. The own-column overhead rejection

`BlockScanner.findVisibleAimPoint`:

```java
if (dy > 0.5 && horizontalDist < 0.3) return null;
```

`horizontalDist` is measured to the block *centre*. A neighbouring column's
centre is never within 0.3 of a player standing in its own cell, so this rule
fires on the own column and nowhere else: the block directly overhead is denied
an aim point outright, before the bottom-face candidate point on the next lines
is ever considered.

It dates from the module's first commit (`6546ed0`), long before
`AimConditioningPolicy` existed. The degeneracy it was guarding against — yaw
carrying no information when the look goes near-vertical — is now handled
structurally and precisely: `degenerate(block, feet, horizDist, vertDist)` is
own-column **and** near-vertical, and `conditionYaw` holds the current yaw and
lets pitch do the work. A blanket rejection of the target is both redundant and
strictly worse than aiming at it.

Note it is also position-dependent, which is a tell that it was never a
considered rule: a player at its cell centre is refused the block overhead, and
the same player a third of a block to one side is not.

### 2. No up-look counterpart to `ownColumnDig`

`BlockScanner.pitchWithinLimits`:

```java
boolean ownColumnDig = requiredPitch > 0 && horizDist < 0.8;
return (requiredPitch <= cfg.maxPitch.get().floatValue() || ownColumnDig)
    && requiredPitch >= cfg.minPitch.get().floatValue();
```

Digging straight down needs pitch ~88-90, which any sane `max-pitch` cuts off, so
it is exempted. Mining straight up needs pitch ~-55 to -90 and has no exemption
at all. With the reporter's `min-pitch = -25` (default is `-60`) nothing overhead
within about two blocks passes.

`min-pitch` / `max-pitch` are already **mining-only** limits — `HeadDriver` line
290-292 applies them while sweep-mining and uses `AimSafety.PITCH_LIMIT` for
walking — so relaxing one for a mining target does not leak into the travel gaze.

## Design

### `CeilingReachPolicy` (new)

A pure policy class in the established shape of `FloorScopePolicy` /
`ClimbPolicy` / `DescentDepthPolicy`: no Minecraft types, heavy javadoc, its own
unit test. It answers one question:

> Is this aim point part of the ceiling the player is standing under?

```java
public static boolean overhead(double horizDist, double vertDist)
```

True when the point is above the eye (`vertDist > 0`) and `horizDist <=
OVERHEAD_HORIZ_MAX`.

**`OVERHEAD_HORIZ_MAX = 2.0`.** The ceiling a player stands under is its own
column plus the ring of eight neighbours. The aim point for an overhead block
sits at that column's horizontal centre, and the player's hitbox keeps its centre
at least 0.3 from a cell edge, so the farthest of those nine columns — a diagonal
neighbour — is at most `hypot(1.2, 1.2) = 1.70` away. 2.0 covers the 3x3 with
margin while excluding the 5x5, whose corners reach 3.11. The bound is what keeps
this a rule about the ceiling rather than a licence to look up at a distant wall.

This class, and only this class, grants the right to exceed `min-pitch`.

### `BlockScanner`

- Delete the `dy > 0.5 && horizontalDist < 0.3` rejection. The `dy < -4.0`
  rejection stays — it is about a different case (a target far below in the own
  column, where the descent, not the aim, is the mechanism).
- In `pitchWithinLimits`, add the up-look exemption beside `ownColumnDig`:

```java
boolean ceilingReach = CeilingReachPolicy.overhead(horizDist, dy);
return (requiredPitch <= maxPitch || ownColumnDig)
    && (requiredPitch >= minPitch || ceilingReach);
```

### `HeadDriver.clampMinPitch`

A new field, the exact mirror of the existing `clampMaxPitch`. It replaces
`cfg.minPitch.get()` at the three sites that apply a *mining* angle — the Sweep
glide endpoint (219), the eased block-to-block transition (236), and the
humaniser re-clamp (291).

The two hop-arc sites (467, 510) keep reading `cfg.minPitch` directly: those
compute where to look during a jump, not where to aim at a block, and nothing
about a ceiling target should relax them.

Staleness is a non-issue for the same reasons it is for `clampMaxPitch`: both
mining paths recompute it per target every tick, and line 290-292 already scopes
the mining clamp to `sweepMining` so a relaxed value cannot survive into a walk.

### `MinerStateMachine`

Both sites that currently derive `clampMax` gain the symmetric `clampMin`:

- `tickSweepMining` (~854), where `clampMax` follows a steep own-column dig.
- the Sweep aim commit (~1285), same shape one line later.

```java
head.clampMinPitch = aim.pitch() < minP ? Math.max(-90f, aim.pitch()) : minP;
head.rotTargetPitch = MathHelper.clamp(aim.pitch(), head.clampMinPitch, head.clampMaxPitch);
```

## Why no new brake is needed

The user asked for the ceiling as an ordinary candidate, and the existing turn
economy already prices it correctly. `AimConditioningPolicy.screenAngle` scales
the yaw term by `cos(mean pitch)` but passes pitch degrees through untouched —
"pitch degrees are screen degrees at any latitude". So a 55-degree lift of the
head is scored as a genuinely large turn, and `TurnWorthPolicy` takes it only
when the mass behind it pays for it. Adding a second governor on top would be the
mistake this module has already made repeatedly (see the layer-ascent and
descend-eagerness tombstones).

## Diagnostics

`shape`'s `shapeDy[3]` bucket is `+2 and up`, which does not distinguish the
ceiling overhead from a block that is merely high and far — exactly the
distinction this change is about, so the existing token cannot verify it.

Add a `ceil N` token counting breaks in the 3x3 of columns overhead
(`dy >= 2 && |dx| <= 1 && |dz| <= 1`), fed from `MinerDiagnostics.onBlockBroke`,
which already receives feet-relative offsets. `ceil 0` alongside a non-zero
`shapeDy[3]` means the ceiling work is still not happening and the fault is
downstream of reachability; a rising `ceil` is the feature working.

## Tests

`CeilingReachPolicyTest`, matching the existing policy-test convention:

- a point above the eye in the own column is overhead
- a point above the eye at the 3x3 diagonal worst case (1.70) is overhead
- a point above the eye beyond the bound (2.5, 3.11) is not
- a point at or below the eye is never overhead, at any horizontal distance
- the boundary value itself (exactly 2.0) is overhead

## Risks

- **Visible head lift.** At `min-pitch -25` this is new on-screen behaviour. The
  turn-worth veto meters it, but the *frequency* is only observable in game.
- **Falling gravity blocks.** Mining sand or gravel overhead drops it on the
  player. Irrelevant in the TNT mine this was reported from, but the rule is
  general.
- **Own-column near-vertical aim.** A player dead-centre in its cell aiming at
  the block overhead produces `horizDist ~ 0`, hence a `-90` pitch and a
  meaningless yaw. This is the case `AimConditioningPolicy` was built for and it
  resolves correctly (hold yaw, command pitch), but it is the first time the
  *upward* branch of it will run in the field.
