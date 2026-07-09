# SuperMiner — Descent Depth Cap (top-band strip-mining)

**Date:** 2026-07-09
**Status:** Design approved, pending implementation plan
**Supersedes/removes:** the 2026-07-08 Sweep ladder-ascent feature (cut entirely — see §6)

## 1. Problem

In free-Sweep mode (`mineMode == Sweep`, `useArea == false`) with layer descent, SuperMiner
bores a narrow path straight to the bottom of a reset-mine, mines out the bottom layers, then
spends minutes at ~0–4 BPS "nibble-trekking" — walking to a far scattered block, mining one or
two, walking again — while turning its head up and down over nothing dense. This is slow and
reads as obviously non-human.

Representative diagnostics from the stuck state (long stretches of):

```
[SM diag 1.0s] 0.0 BPS (down 0 / flat 0) | ... | state M0 W21 C0 I0 flips 0 | fwd 0% front 0% reseed 0 asc 0 | cand~0.0
```

`W21` (walking-dominant), `cand~0.0` (nothing to aim at), `asc 0` (ladder-ascent never armed).

## 2. Root cause

`computeDescendNow()` (SuperMiner.java ~1740) gates descent on
`upperReachable <= DESCEND_UPPER_THIN_MAX(3) && floorMass >= DESCEND_FLOOR_SOLID_MIN(5)`, where
`upperReachable` counts only blocks **within immediate reach** (`range`, ~4.5). Inside a 1–2-wide
self-dug shaft that local set is *always* thin, so `descendNow()` fires on nearly every tick and
the bot bores straight down — stranding the wide upper layers just outside reach, above the hole.

The stranded mass **is** in scan range (free-Sweep scans a sphere of radius `range × 3` ≈ 13 in
`scanBlocks`), but the descent decision never consults it. The bot ends at the bottom of a hole
with all real mass above it and out of reach; the only in-range candidates are a far horizontal
scatter, so `walkTargetViable` stays true, `sweepOnlyCrumbsLeft` is false, and even the existing
ladder-ascent trigger never arms.

## 3. Key insight & goal

The mine resets after **N** blocks mined and **teleports the player to the top** (the bot already
resumes seamlessly after the teleport via its periodic re-scan). Therefore:

- The bot **never needs to be deep.** The reset fires at N *wherever* those blocks came from, so
  the only lever that affects throughput is **BPS**. Keeping the bot in dense mass at all times
  maximizes resets/hour.
- If we cap how far below the mine's top the bot may dig, it works only the top **D**-layer band —
  always dense, BPS pinned high, N reached fast → teleport to top → repeat. It simply never reaches
  the starved bottom.

**Goal:** confine free-Sweep descent to a top band of `D` layers so the bot strip-mines the top of
the mine and lets the reset cycle it, eliminating the bottom-out dead-zone and the nibble-trek/
head-bob behavior.

**Non-goals:** area mode (`useArea`) is untouched. No reset-threshold learning. No ladder climbing.

## 4. Design: depth cap

### 4.1 Mine-top anchor (`cycleTopY`)

A single `int cycleTopY` field tracking the top of the current mine:

- Initialized to the player's feet-Y on module activation.
- Each tick: `cycleTopY = max(cycleTopY, playerFeetY)`.

A reset teleports the player to the top, which raises feet-Y, so the `max` re-anchors `cycleTopY`
to the mine top automatically — no explicit reset event is needed (free-Sweep has none). After the
first cycle `cycleTopY` is pinned at the true mine top.

Reset to the activation value in the module's reset path (alongside the other per-run state around
`onDeactivate`/`onActivate`), so re-toggling re-anchors cleanly.

*(Refinement candidate, only if in-game shows drift from knockback/jump launching the player above
the mine top: clamp `cycleTopY` to the highest un-mined in-list block Y within scan range, captured
for free during the `scanBlocks` cell loop. Not implemented in v1 — keep it simple.)*

### 4.2 Setting

```
max-descent-depth  (IntSetting)
  default 5, min 0, max 64, sliderRange 0..32
  visible: mineMode == Sweep && !useArea
  0 = disabled (legacy: descent governed only by the existing local gate)
  description: how many layers below the top of the mine the bot may dig before
  descent is blocked. It then strip-mines the top band and lets the mine's reset
  teleport it back up, instead of boring to the bottom and stalling. Free-Sweep only.
```

Group: `sgPathfinder` (same group the removed `climb-ladders` lived in).

### 4.3 Gate in `computeDescendNow()`

Add one condition, scoped to free-Sweep (the method already early-returns for non-Sweep):

```java
int cap = cycleTopY - maxDescentDepth.get();
if (DescentDepthPolicy.capped(feetY, cycleTopY, maxDescentDepth.get(), bandHasMass(cap)))
    return false;   // in the top band with work above → stay and mine at/above
```

The decision goes in a pure policy class for unit testing:

```java
// DescentDepthPolicy.java
static boolean capped(int feetY, int cycleTopY, int maxDepth, boolean bandHasMass) {
    if (maxDepth <= 0) return false;            // disabled
    if (feetY > cycleTopY - maxDepth) return false; // still within the band
    return bandHasMass;                          // at/below cap: block only if band still has work
}
```

`computeDescendNow` computes `feetY`, `cycleTopY`, `maxDepth`, and `bandHasMass`, calls
`DescentDepthPolicy.capped(...)`, and returns `false` when it is true (i.e., refuse to descend).
The rest of `computeDescendNow` (local upper-thin gate + solid-floor column) is unchanged and still
governs layer-by-layer descent *within* the allowed band.

When descent is refused, the existing top-down machinery cooperates automatically:
`floorMiningAllowed()` gates on `descendNow()`, so with descent off the selectors skip below-feet
blocks and the bot mines the reachable at/above mass — i.e., it widens the top band instead of
digging the floor. No new mining/aim code is required.

### 4.4 Starvation escape valve (`bandHasMass`)

To avoid a lock-up if the top band is genuinely exhausted within reach (e.g., `D` too small for a
large `N`), `bandHasMass` = "at least one in-list block with `Y > cap` exists in `blocksToMine`".
When false, `capped()` returns false → the cap is ignored → descent proceeds under the normal gate.
This degrades gracefully to today's behavior rather than idling. It is a cheap scan over the already
distance-sorted `blocksToMine` (early-out on first qualifying block).

## 5. Diagnostics

Replace the now-dead `asc N` field in the diag line with a cap indicator, e.g. `depth d/D` where
`d = cycleTopY - playerFeetY` (current depth below the mine top) and `D = maxDescentDepth`, plus a
`capped` marker when the gate is actively suppressing descent this window. This gives an at-a-glance
readout for tuning `D` in-game.

## 6. Removal: Sweep ladder ascent

Cut the entire ladder-ascent feature (climbing ladders is non-human and the bot should not reason
about reaching one). Remove:

- **Classes:** `LadderAscentPolicy`, `LadderColumnScan`, `LadderDismountPolicy` (+ their tests:
  `LadderAscentPolicyTest`, and any `LadderColumnScan`/`LadderDismount` tests).
- **State:** the `CLIMBING` enum constant and every `switch`/`case CLIMBING` arm (state label,
  `tickState` dispatch, diag tick split, key-release path).
- **Driver methods:** `tickAscent`, `tickAscentApproach`, `tickClimbing`, `beginAscent`,
  `finishAscent`, `abortAscent`, `resetAscent`, and the ladder-column scan helper.
- **Settings:** `climb-ladders`, `ascend-min-blocks`.
- **Fields:** `ladderExclusions`, `ascentColumn`, `ascentBase`, `ascentApproach`,
  `ascentStarvedTicks`, `ascentCooldown`, `ladderResearchCooldown`, `diagWinClimbTicks`,
  `diagWinAscents`, and the imports.
- **Constants:** `ASCENT_STARVE_TICKS`, `ASCENT_MINE_DECAY`, `ASCENT_COOLDOWN_TICKS`,
  `ASCENT_RESEARCH_COOLDOWN`, `LADDER_SEARCH_RADIUS`, `LADDER_SCAN_DOWN`, `LADDER_SCAN_UP`,
  `LADDER_EXCLUSION_TTL`.
- **Call sites:** the `tickAscent()` guard at the top of the state tick (~1444), the cooldown
  decrements (~1419–1420), the reset-path `resetAscent()`/cooldown clears.

The `WalkTargetExclusions` class stays if it is used elsewhere; if it was ascent-only, remove it too
(verify at implementation time).

The old spec `docs/superpowers/specs/2026-07-08-superminer-ladder-ascent-design.md` is marked
superseded by this document.

## 7. Testing

- **`DescentDepthPolicyTest`** (pure, JUnit 5, mirrors the existing policy tests):
  - disabled (`maxDepth == 0`) → never capped.
  - within band (`feetY > cycleTopY - maxDepth`) → not capped.
  - at/below cap with band mass → capped (descent refused).
  - at/below cap with empty band (`bandHasMass == false`) → not capped (escape valve).
  - boundary: `feetY == cycleTopY - maxDepth` counts as within band (not capped).
- **Full suite** (`./gradlew test`) green after the ascent-test removal; use JDK 21 (JDK 25 breaks
  Lombok — see project memory).
- **In-game verification:** in a reset-mine, confirm the bot stays within `D` of the top, keeps a
  dense front (BPS ≈ vanilla ceiling), never bottoms out into the nibble-trek, and cycles cleanly
  through resets. Watch the `depth d/D` diag.

## 8. Risks & tuning

- **`D` too small vs large `N`:** the top band exhausts within reach before N. Mitigated by the
  escape valve (descends gracefully). Tune `D` up if observed.
- **Anchor drift:** knockback/jump launching the player above the mine top inflates `cycleTopY`,
  temporarily deepening the cap. Self-limiting; the §4.1 refinement is the fallback if it matters.
- **Scope discipline:** the gate is `!useArea`-only. This is precisely the boundary the reverted
  2026-07-09 `descend-nearby-radius` attempt violated (it counted a solid area box and never
  descended → "circles the first layer breaking air"). Area mode must remain byte-for-byte
  unaffected.

## 9. Files touched

- `feature/SuperMiner.java` — add `cycleTopY` + tracking, `max-descent-depth` setting, the
  `DescentDepthPolicy.capped` gate + `bandHasMass` in `computeDescendNow`, diag `asc`→`depth`; remove
  the entire ascent surface (§6).
- `feature/superminer/DescentDepthPolicy.java` — new pure policy class.
- `feature/superminer/LadderAscentPolicy.java`, `LadderColumnScan.java`, `LadderDismountPolicy.java`
  — deleted.
- `test/.../DescentDepthPolicyTest.java` — new.
- `test/.../LadderAscentPolicyTest.java` (+ any ladder tests) — deleted.
- `docs/superpowers/specs/2026-07-08-superminer-ladder-ascent-design.md` — mark superseded.
