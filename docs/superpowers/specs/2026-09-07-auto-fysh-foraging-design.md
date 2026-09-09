# Auto Fysh Foraging — the Super Miner pointed at Fysh's trees — 2026-09-07

## What we are building

A new module, `auto-fysh-foraging`, that chops the custom trees of fysh.minehut.gg the
way `SuperMiner` mines a block mass: it walks to a tree with the pathfinder, drives the
head onto a log, holds the attack until the server credits a hit, and keeps doing that
until the tree pays out — then walks to the next one. The failsafe, notification,
session-limit and diagnostics stack is the miner's, untouched.

SuperAura (2026-09-04) is "the miner's architecture with the block replaced by a moving
hitbox", and it had to be a new runtime because nothing in the miner aims at an entity.
Foraging is the opposite case: **the target is a block.** Every part of the miner that
walks, aims, holds the attack, recovers from being stuck, watches for staff and reports
to Discord applies verbatim. What does NOT apply is three rules the miner has no words
for, and they are the whole module:

1. **A tree that is regenerating must not be approached.** Its logs are still solid —
   the only signal is a floating label, `DARK OAK TREE 80% regenerated`, standing at the
   tree. The block filter cannot see it; something that reads holograms has to.
2. **A hit is credited by chat, not by the block turning to air.** The server writes
   `Dark Oak Tree progress: 23%` per hit and `TREE REWARD! Oak Wood x617` at 100%; the log
   stays where it is. Every miner policy keyed on "the block became air" is blind here.
3. **Mushroom trees take a different tool.** The Mushroom Axe "only harvests connected
   mushroom stems", so it is the tool for a mushroom tree and useless on everything else.

So this is SuperMiner with a tree-shaped gate in front of its scanner and a chat-shaped
break signal behind its breaker. It is built as a **subclass of `SuperMiner`**, not a
copy of its wiring and not a new runtime.

## What Fysh does (observed, and what is assumed)

From the six screenshots of 2026-09-06:

| Observed | Where |
|---|---|
| Four tree kinds are in play: Dark Oak, Oak, Birch, Mushroom | all |
| Progress arrives in chat per hit in ~22–28% steps, so a tree is 4–5 hits; `100% (3)` carries a trailing count | 1, 6 |
| At 100% the server prints `TREE REWARD! <Kind> Wood x<N>` and an action-bar `+<N> Foraging XP` | 5, 6 |
| A regenerating tree stands intact and shows `<KIND> TREE <N>% regenerated` with a bar; the label sits at the trunk, anywhere from mid-height to just above the crown | 2, 4, 5 |
| Birch groves put several such labels within a few blocks of each other | 5 |
| The Mushroom Axe is a named tool: Foraging Fortune +18, Foraging Power +12, "only harvests connected mushroom stems" | 3 |
| Tracer arrows point at the label entities, so they are real entities (text display or armor stand), not particles | 2, 4 |

Assumed, and listed again under *Assumptions to confirm*: any log of a tree may be hit,
the same log repeatedly, and every completed hit is one progress step; a tree that is
ready shows no `% regenerated` label; ordinary trees take any axe.

## Constraints

- **One driver of head and body at a time.** `ServerAim` is a static singleton. The
  forager and the miner (and SuperAura, once its branch lands) are mutually exclusive.
  Because the forager *is a* `SuperMiner`, the check lives once in the base class and
  tests `instanceof SuperMiner` over `Modules.get().getAll()`, so any number of miner
  flavours exclude each other without knowing each other's names.
- **The miner's tuned logic is not touched.** `MinerStateMachine`, `TargetSelector`,
  `HeadDriver`, `PathPilot`, `Walker`, `BreakDriver`, `PositionBreaker` change nothing.
  The edits are confined to `SuperMiner` (hooks), `MinerSettings` (a profile),
  `BlockScanner` (a gate), `MinerDiagnostics` (a log tag) and `SmoleAddon`
  (registration). All are additive; the miner with the default profile behaves exactly
  as before.
- **Hold mode only.** The sweep is a mass-mining device; a trunk is four logs. The
  profile fixes `mine-mode` at Hold and hides it, which through the existing
  `visible(() -> mineMode == Sweep)` conditions hides every sweep, descent, ascent and
  creep knob, and through `feetBandGoverns()` puts the descent and ascent governors to
  sleep and lifts the scan band. Nothing in those paths runs.
- **Pure policies carry no Minecraft types** and are the tested surface, matching every
  `*Policy` in `feature/superminer/`.
- **The break signal is chat.** The block-turned-to-air path stays in the base for the
  miner, but the forager turns it off (`breakByAir()` → false) so one hit is never
  counted twice — once by the client's own air prediction and once by the chat line.

## Architecture

```
 AutoFyshForaging extends SuperMiner          (module: ru.smole.addon.feature.AutoFyshForaging)
   │
   ├─ inherits every event handler, the failsafe / session / notify / diag stack,
   │  the IDLE / MINING / WALKING / RETURNING machine, walker, pathfinder, head, breaker
   │
   ├─ afterScan()   [hook, every tick right after scanner.tickScan()]
   │    TreeHologramScanner.tick()   labels (kind, %) within search-range + 8, every 10 ticks
   │    TreeBook.refresh()           components ← gated scan ∪ probes around each label
   │                                 label → tree (kind + nearest-log distance ≤ radius)
   │                                 states: REGENERATING / DONE / STALLED / AVAILABLE
   │                                 commitment: nearest AVAILABLE tree, sticky
   │                                 gate data → BlockScanner (blocked keys, committed keys)
   │    ForagingToolSwapper.tick()   the axe for the committed tree's kind, never mid-grind
   │
   ├─ onReceiveMessage (own handler, in addition to the base's)
   │    TreeChatParser: "<Kind> Tree progress: N%" → recordBreak(targetBlock(), false)
   │                    100% / "TREE REWARD!"      → TreeBook.done(committed)
   │
   └─ onRender: base renderer + ForagingRenderer (committed tree box, regenerating boxes)

 feature/foraging/          pure:    TreeKind · TreeComponents · TreeLabelParser · TreeChatParser
                                     HologramTreeMatch · TreeAvailabilityPolicy · TreeCommitPolicy
                                     ChopStallPolicy · ForagingToolPolicy
 feature/foraging/runtime/  MC-side: ForagingSettings · TreeHologramScanner · TreeBook
                                     ForagingToolSwapper · ForagingDiagnostics · ForagingRenderer
```

The tick order is the miner's own. `afterScan()` sits between `scanner.tickScan()` and
`diag.sampleScan(...)` in `SuperMiner.onTick`, so by the time `stateMachine.tick()`
runs, `scanner.blocks` holds only logs of the committed tree and `wantedAt` refuses
everything else. The machine then does what it does on a mine: finds the cluster, walks
to a stand spot from which a log is reachable, eases the head onto it and holds the
attack.

## Trees

**Kinds.** `TreeKind { OAK, BIRCH, DARK_OAK, MUSHROOM }`, each carrying its block ids
(`oak_log`, `oak_wood`; `birch_log`, `birch_wood`; `dark_oak_log`, `dark_oak_wood`;
`mushroom_stem`), the words a label or chat line uses for it (`oak`, `birch`, `dark oak`,
`mushroom` — `dark oak` is tried before `oak`), and whether it is the mushroom kind.
Four `chop-<kind>` toggles pick which are worked; stripped logs and mushroom caps are
not targets.

**A tree is a connected component of logs of one kind**, 26-connected, so a dark oak's
diagonal branches stay attached to its 2×2 trunk. `TreeComponents.build(seeds, oracle)`
is pure: seeds are packed `long` keys, the oracle maps a key to a `TreeKind` or null,
the fill is capped at `MAX_TREE_BLOCKS = 400` so a canopy-to-canopy forest cannot become
one tree. Two trees whose branches touch DO merge; that is a known limitation, recorded
under *Risks*, and the hologram's kind check limits the damage.

**Identity** is the component's minimum key. Blocks never leave a Fysh tree (the server
restores them), so the minimum is stable; if it ever shifts, the tree's state is lost and
the worst case is one wasted approach that the label immediately corrects.

**Discovery** comes from two sources, because the scanner is gated: the gated scan
yields the available trees, and a 4-block probe cube around every label yields the
regenerating ones. A tree marked DONE keeps its cached keys in the book, so it stays
blocked after its blocks leave the scan.

## Holograms → regeneration

`TreeHologramScanner` walks `entitiesForRendering()` within `search-range + 8`, reads
text displays and custom-named armor stands (the same two shapes `BossTimer` and
`WormAura` read), strips colour, and runs two patterns from the settings:

- `hologram-regex`, default `(?i)(\d{1,3})\s*%\s*regenerated` — the marker, percent in
  group 1;
- `kind-regex`, default `(?i)\b(dark\s+oak|oak|birch|mushroom)\s+tree\b` — the kind.

A label with the marker but no recognisable kind is counted (`holoNoKind`) and dropped.

`HologramTreeMatch` (pure) assigns each label to the component **of the same kind**
whose nearest log is closest, and only within `hologram-radius` (default 6.0 blocks,
measured to the nearest log; vertical slack is `[tree.minY − 1, tree.maxY + 4]` because
the label sits anywhere from mid-trunk to above the crown). The kind check is the
load-bearing part: in a birch grove with four labels a few blocks apart, or the
screenshot where a `MUSHROOM TREE` label stands between a mushroom stem and a dark oak,
distance alone would misfile; kind-then-distance does not. Labels that match nothing are
counted (`holoUnmatched`) and dumped to the log rate-limited, the way `BossTimer` dumps
unmatched lines, so the radius can be fixed from the log.

A matched label sets the tree REGENERATING with `lastSeenMs` and the percent.

## Chat → progress and completion

`TreeChatParser` (pure) runs two more patterns on every chat line, colour-stripped:

- `progress-regex`, default
  `(?i)\b(dark\s+oak|oak|birch|mushroom)\s+tree\s+progress:\s*(\d{1,3})\s*%` —
  kind in group 1, percent in group 2. The `(3)` trailer is ignored.
- `reward-regex`, default `(?i)tree\s+reward!`.

A progress line whose kind matches the committed tree's kind is **a hit**: the module
calls the base's `recordBreak(stateMachine.targetBlock(), false)` — the same
bookkeeping `onPositionBreak` does today (notifications, break rate, the machine's
`onBlockBroke`, the selector's `onGenuineBreak`, diag, and a reset of the stuck and
aim-stall watches) — and the book records the percent. A progress line with the wrong
kind, or with nothing committed, is counted (`progressOrphan`) and otherwise ignored:
it is the human, or a stale line.

`100%` or a reward line marks the committed tree DONE and releases the commitment.

## Availability, commitment, stalls

`TreeAvailabilityPolicy` (pure) answers "may this tree be worked now" from its record:

| State | Set by | Cleared when |
|---|---|---|
| REGENERATING | a matched label | no label seen for 3 s while the tree is inside the hologram scan radius, or `tree-memory-seconds` (default 240) after the last sighting when it is not |
| DONE | a 100% or reward line | a label takes over (→ REGENERATING), or `tree-memory-seconds` pass with none seen |
| STALLED | `ChopStallPolicy` | `stall-exclude-seconds` (default 120) |
| AVAILABLE | otherwise | — |

The far-away branch of REGENERATING exists because a label is an entity and unloads
with distance: without the memory, a tree the module walked away from would look ready
again the moment its label dropped out of tracking range.

A tree is **eligible** when it is AVAILABLE, its kind is toggled on, and the hotbar
holds a tool for that kind (see *The tool*).

`TreeCommitPolicy` (pure) picks the eligible tree whose nearest log is horizontally
closest to the player and **holds it** until it is DONE, STALLED, no longer eligible,
or no longer in the book. Sticky on purpose: two trees side by side would otherwise
split the hits, and the server's progress is per tree.

`ChopStallPolicy` (pure) carries two clocks against the committed tree: `chop-stall-seconds`
(default 15) of MINING with no progress line, and `approach-timeout-seconds` (default 45)
committed without ever reaching MINING. Either marks the tree STALLED. The first catches
a tree the server refuses (wrong tool, protected, a log the client can reach and the
server disagrees); the second catches a tree the pathfinder cannot get to.

The miner's own per-block stuck exclusion still runs underneath, with the limit raised
through `stuckBreakTicks()` to `hit-timeout-ticks` (default 60): on a mine 20 ticks
without air means stuck, but a Fysh hit is credited by chat on the server's clock and
nobody has measured it yet. This number is the first thing the log will move.

## The gate

`BlockScanner` gains `setGate(LongPredicate)`, consulted in `collect()` and in
`wantedAt()`, defaulting to "everything". The forager's predicate reads two sets the
book publishes: `blocked` (every key of every non-eligible tree it knows) and
`committed` (the committed tree's keys, or null when nothing is committed). A key
passes when it is not blocked and, if something is committed, belongs to it. With
nothing committed the scan sees every eligible tree, which is exactly what the commit
policy needs to choose from; the moment it chooses, the scan narrows to that tree.

The gate is in `wantedAt` as well as the scan for one reason: `BreakDriver.hold`
holds the attack on whatever wanted block the crosshair rests on, and the head crosses
a regenerating neighbour's trunk on its way to the committed one. A start-dig on a
regenerating tree is a server message at best.

Changing the sets is cheap and the scan is throttled, so the book does not force a
rescan; it purges `scanner.blocks`/`blockSet` in place when a tree becomes blocked and
lets the next scheduled rescan add what became available.

## The tool

`ForagingToolPolicy` (pure) picks a hotbar slot from names and destroy speeds:

- MUSHROOM → the first slot whose name contains `mushroom-axe-name` (default
  `Mushroom Axe`, colour-stripped, case-insensitive substring — the `WormHunt` rule);
- any other kind → among slots whose name contains `axe-name` (default `Axe`) and does
  NOT contain the mushroom axe's name, the highest destroy speed against that kind's
  log; a tie keeps the slot already held;
- no slot → the kind is not eligible this tick.

`ForagingToolSwapper` applies it once per tick for the committed tree's kind, and like
`ToolSwapper` never swaps while a grind is in flight (`getDestroyProgress() > 0`),
because a mid-grind swap throws the progress away and puts an item-change packet inside
a dig sequence. The base's `auto-tool` is hidden and off under the profile; the
forager's swapper is the only writer of the hotbar.

## The settings panel

The profile keeps the miner's **Mining Area, Rotation, Pathfinder, Failsafe,
Notifications, Render and Session** groups exactly as they are, plus `range`,
`search-range`, `diagnostics` in General. It hides `mine-mode` (fixed Hold), `auto-tool`,
`only-pickaxe`, `scan-height`, `debug-observe-manual` and the whole **Block Filter** group
— the tree toggles are the filter. Everything sweep-only hides itself.

A **Foraging** group carries: `chop-oak`, `chop-birch`, `chop-dark-oak`, `chop-mushroom`;
`mushroom-axe-name`, `axe-name`; `hologram-regex`, `kind-regex`, `progress-regex`,
`reward-regex`; `hologram-radius`; `tree-memory-seconds`; `hit-timeout-ticks`;
`chop-stall-seconds`, `approach-timeout-seconds`, `stall-exclude-seconds`; `render-trees`.
Every regex is a setting for the same reason the failsafe keywords are: the wording is
the server's, and it changes without a rebuild.

`Settings.groups` is a public list, so the module moves the Foraging group to sit
right after General instead of after Session, where field-initialisation order would
otherwise leave it.

## Diagnostics, render, info string

`MinerDiagnostics` prints `[SM cfg]` and `[SM diag]` today; it gains a `tag` field
(default `SM`) so the forager's lines read `[AF cfg]` / `[AF diag]` and a grep on the
log tells the two apart. Breaks per second there are hits per second, fed by chat.

`ForagingDiagnostics` adds an `[AF trees]` line every 5 s: trees known / available /
regenerating / done / stalled; the committed tree's id, kind, hits, last percent and
age; labels seen / matched / unmatched / without kind; progress lines credited /
orphaned; tool slot and swaps. That line is how the radius, the timeouts and the
per-kind hit time get tuned afterwards, in the same log-driven pass the miner had.

`ForagingRenderer` draws the committed tree's bounding box in green and every
regenerating tree's in grey, on top of the base renderer's target, path and area.

Info string: `Chop Dark Oak 45% [4]`, `Walk Birch [4]`, `Idle [0/7]` — state, kind,
last percent, eligible/known trees.

## Changes to existing code

Five, all additive; the miner with `Profile.MINER` runs the same code path it runs now.

1. **`SuperMiner` grows a protected constructor and five hooks.**
   `protected SuperMiner(String name, String description, MinerSettings.Profile profile)`;
   `protected void afterScan()` (no-op, called right after `scanner.tickScan()`);
   `protected int stuckBreakTicks()` (returns `STUCK_BREAK_TICKS`);
   `protected boolean breakByAir()` (true; false skips the break bookkeeping in the
   block-turned-to-air branch);
   `onPositionBreak` becomes `protected void recordBreak(BlockPos w, boolean named)`
   (same body, null-safe on `w`);
   `stateMachine.targetBlock()` and `stateMachine.state()` get protected accessors.
   `onActivate` gains the mutual exclusion: any other active `SuperMiner` instance
   warns and toggles this one off. The SuperAura branch's exclusion should switch to the
   same `instanceof` test when it merges, or it will not see the forager.
2. **`MinerSettings` takes a `Profile`** — `enum Profile { MINER, FORAGER }` — used only
   for the default of `mine-mode` (Hold under FORAGER), `only-pickaxe` (false) and the
   visibility of the nine knobs named under *The settings panel* — five in General and
   the four of Block Filter. No logic reads it.
3. **`BlockScanner.setGate(LongPredicate)`**, consulted in `collect()` and `wantedAt()`.
4. **`MinerDiagnostics.tag`**, the two-letter prefix of its log lines.
5. **`SmoleAddon`** registers the module.

## Testing

Pure policies, unit-tested, written test-first, `prose_with_underscores` names:

| Policy | What the tests pin |
|---|---|
| `TreeKind` | block id → kind; `dark oak` beats `oak` in words; mushroom flag |
| `TreeComponents` | 26-connectivity joins a diagonal branch; two trunks two blocks apart stay separate; the cap; id is the min key and survives seed order |
| `TreeLabelParser` | percent and kind out of coloured text; marker without kind; no marker |
| `TreeChatParser` | progress kind + percent; the `(3)` trailer; reward; unrelated lines |
| `HologramTreeMatch` | kind gates before distance; radius; vertical slack; nearest of two same-kind trees |
| `TreeAvailabilityPolicy` | REGEN grace near vs memory far; DONE hold; STALL expiry; AVAILABLE default |
| `TreeCommitPolicy` | nearest eligible; sticky across a nearer newcomer; released on each broken condition |
| `ChopStallPolicy` | chop clock resets on progress; approach clock stops on MINING; both fire |
| `ForagingToolPolicy` | mushroom axe only for mushroom; mushroom axe never for oak; best speed among axes; tie holds; none → −1 |

Runtime classes are verified live, by log, as the miner is: `diagnostics` on, a session
in the forest, and `[AF trees]` / `[AF diag]` read back for hits per minute, orphaned
progress lines, unmatched labels and stalls.

## Risks

- **Server semantics are inferred from six screenshots.** Whether a log can be hit
  repeatedly, whether hits on the same log all count, and how long a hit takes are
  unmeasured. Every one of those lands in a setting or a diag counter rather than a
  constant, so the first session answers them instead of breaking on them.
- **Two trees with touching branches merge into one component.** The label of one
  then blocks both, and 100% on one marks both DONE for `tree-memory-seconds`. Splitting
  by trunk column is possible later; first see whether Fysh plants them that close.
- **The label's offset from the trunk is a guess at 6 blocks.** Too small and a
  regenerating tree looks ready; too large and a ready tree inherits a neighbour's
  label. `holoUnmatched` and a wasted approach in the log are the two symptoms, one
  per direction.
- **The hologram unloads before the tree does.** Covered by the memory TTL, but a tree
  first seen from beyond the label's tracking range is approached once for nothing.
- **Subclassing a Meteor module.** Orbit registers `@EventHandler` methods up the class
  hierarchy (`EventBus.getListeners` walks `getSuperclass()`), and `Modules` keys
  instances by exact class, so two instances of one hierarchy coexist. The forager's
  own `onReceiveMessage` handler runs alongside the base's, not instead of it.
- **The Foraging group's position in the panel** relies on `Settings.groups` being a
  public mutable list. It is; if a Meteor update makes it read-only, the group simply
  lands last.

## Assumptions to confirm

1. A regenerating tree keeps all of its logs; the label is the only difference.
2. Any log of a tree can be hit, the same one repeatedly, and each completed hit is one
   progress step. If instead each log counts once, the per-block stuck exclusion moves
   the head on by itself, only slower.
3. A tree that is ready shows no `% regenerated` label (a `READY` or bare-name label,
   if one exists, is harmless — it does not match the marker).
4. Mushroom trees are `mushroom_stem` blocks, need the Mushroom Axe, and the Mushroom
   Axe must not be used on the other three kinds.
5. Chat wording is exactly as in the screenshots; every pattern is a setting anyway.
6. The forager may carry the miner's Area / Rotation / Pathfinder / Failsafe /
   Notifications / Render / Session groups verbatim, as one more flavour of SuperMiner,
   rather than a panel of its own.

## Amendments after the branch review (2026-09-09)

- **The gate is the kind filter.** The profile hides the miner's block filter, so
  nothing else keeps grass and leaves out of the scan; `TreeGatePolicy` refuses every key
  that is not a log of an enabled kind before the tree rules apply.
- **A sixth edit: `dryBreakTicks()`.** The machine's futility escape fires after
  `WalkFutilityPolicy.DRY_TICKS` (200) without a break, and a chat-credited forager can
  legitimately go a whole approach without one. `MinerStateMachine` takes the figure from
  a supplier; the miner supplies 200, the forager its approach timeout plus a margin.
- **The aim-stall watch takes `stuckBreakTicks()` as its floor**, so `hit-timeout-ticks`
  governs both per-block watches, as its description says.
- **`stateMachine` stays private**; the subclass reads it through `minerState()` and
  `aimedBlock()`, as *Changes to existing code* item 1 intended.
