# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A Fabric-based **Meteor Client addon** ("Smole Addon") for Minecraft Java Edition. It registers additional modules into Meteor's module system under a custom `Smole` category. Target MC version and Meteor version live in `gradle.properties` (currently MC 26.2 / Meteor 26.2-SNAPSHOT). Requires **Java 25** (toolchain in `build.gradle`).

26.x ships unobfuscated, so there is no `mappings` line and no refmap: the source uses **official Mojang names** directly. Meteor 26.2-SNAPSHOT is not published upstream — build it from the sibling `meteor-client` checkout with `./gradlew publishToMavenLocal`.

## Common commands

Gradle is invoked via the bundled wrapper. All commands assume the repo root.

- `./gradlew build` — full build (compiles, runs tests, generates remapped jar)
- `./gradlew test` — JUnit 5 unit tests only
- `./gradlew test --tests "*BigNumberParserTest.parses_suffix_notation"` — single test method
- `./gradlew runClient` — launch a dev Minecraft client with the addon loaded (Fabric Loom task; working directory is `run/`)
- `./gradlew build --refresh-dependencies` — force re-resolution of Meteor SNAPSHOT

Artifacts land in `build/libs/`. The `+mc<version>` suffix in filenames comes from `version` in `build.gradle`.

## Architecture

### Entry point and module registration

`ru.smole.addon.SmoleAddon` (src/main/java/ru/smole/addon/SmoleAddon.java) is the `MeteorAddon` entrypoint declared in `src/main/resources/fabric.mod.json`. Its `onInitialize()` explicitly instantiates and registers every feature module via `Modules.get().add(...)`. **Adding a new feature requires appending a line here** — modules don't auto-register. `onRegisterCategories()` registers the shared `SmoleAddon.CATEGORY` (a `Category` holding a Totem of Undying icon) that all feature modules use. HUD elements register in the same method via `Hud.get().register(...)` (Meteor calls `Systems.init()` before addon init, so `Hud.get()` is live by then) and share `SmoleAddon.HUD_GROUP`.

### Layout

```
ru/smole/addon/
├── SmoleAddon.java              — MeteorAddon entrypoint + module registry
├── bot/                         — Discord control bot: gateway protocol, REST, slash commands
├── feature/                     — Meteor Module subclasses, one file per module
│   ├── SmoleBot.java            — the Discord bot module (owns the gateway + screenshot source)
│   ├── boss/                    — boss respawn timers read off holograms: pairing, state store, HUD element
│   ├── superminer/              — SuperMiner helpers: enums + pattern/ strategies
│   │   └── notify/              — alert vocabulary, dispatch, embed + screenshot assembly
├── mixin/                       — Mixin classes, subpackaged by target area
│   ├── network/, render/, hud/, meteor/
│   └── I*Accessor.java          — accessor mixins live at mixin/ root
├── event/                       — Custom Meteor-bus events (Lombok @Data/@RequiredArgsConstructor)
│   ├── chat/                    — SubtitleMessageEvent, NewOverlayMessageEvent
│   └── inventory/               — InventoryOpenEvent (supports hiding via setHidden)
├── pathfinder/                  — A* pathfinding used by SuperMiner (AStarPathfinder, PathExecutor, MovementHelper, PathNode)
├── protocol/                    — Outgoing-packet policy shared by every module (BreakPacketGuard + DigPacketFilter)
├── setting/                     — Custom Meteor Setting types (e.g. StringIntListSetting)
└── util/                        — Shared helpers (TextUtil)
```

### Feature modules

Each feature module extends `meteordevelopment.meteorclient.systems.modules.Module`, passes `SmoleAddon.CATEGORY` as the category, organizes settings into one or more `SettingGroup`s, and reacts to events via `@EventHandler`. Look at `feature/SuperMiner.java` for the fleshed-out pattern (state machine + multiple setting groups + render hooks) or `feature/PetRNGFishing.java` for a simple one.

### Mixins

Registered in `src/main/resources/smole-addon.json` (package `ru.smole.addon.mixin`, `compatibilityLevel: JAVA_21`). **Every new mixin or accessor must be added to this JSON** — Loom won't pick it up otherwise. Convention: accessor interfaces are prefixed `I` (e.g. `IKeyBindingAccessor`), `@Mixin`-annotated classes live in subpackages by target area.

**`@Shadow`/`@Accessor`/`@Invoker`/`@Inject(method=...)` names must be the official 26.2 names.** Without a refmap Mixin matches them literally against the target, and javac validates none of them — a shadow declaration is self-contained and injector targets are plain strings. A stale name therefore compiles, ships, and only throws `InvalidMixinException: ... was not located in the target class` when that class is first loaded, which for `MultiPlayerGameMode` is world join. `MixinTargetNamesTest` reflects on the real classes and fails the build instead; run `./gradlew test` after touching any mixin. Mixins that need to publish data to features post custom events to `MeteorClient.EVENT_BUS` rather than holding state themselves — see `hud/InGameHudMixin` and `network/ClientPlayNetworkHandlerMixin` for the pattern.

## Conventions

- **Lombok is available** (compileOnly + annotationProcessor). Event classes typically use `@Data` + `@RequiredArgsConstructor`. `lombok.val` is used in mixins.
- **Tests use JUnit 5** (`useJUnitPlatform()`). Test packages mirror `src/main/java` structure under `src/test/java`.
- **Logging**: use `SmoleAddon.LOG` (a log4j `Logger`) for addon-wide logs; Meteor's `ChatUtils` for user-visible chat output.
- **No README.md currently exists.** The repo's user-facing description lives only in `fabric.mod.json`. If adding one, reflect the module list.
- **`docs/superpowers/`** contains design specs (e.g. `specs/2026-03-31-superminer-rewrite-design.md`); treat these as the source of truth for in-flight rewrites.
- **Digging packets go through `protocol/DigPacketFilter`.** It is installed
  unconditionally from `SmoleAddon.onInitialize()` and drops the
  `ServerboundPlayerActionPacket`s GrimAC reads as breaking air — the server would
  have discarded them anyway. Any module that writes digging packets by hand
  answers to it; `docs/superpowers/specs/2026-08-19-grim-dig-packet-guard-design.md`
  has the derivation, and `src/test/java/ru/smole/addon/protocol/grim/` is a port
  of Grim's own breaking checks to test streams against.
- **SuperMiner has two break apertures.** The crosshair one (`BreakDriver` +
  `MinerStateMachine#driveBreakGate`) holds the vanilla attack key and lets
  `Minecraft.continueAttack` break whatever `mc.hitResult` rests on. The named one
  (`runtime/PositionBreaker`, setting `packet-break`, Sweep only, default off) calls
  `startDestroyBlock` on the block the pass CHOSE — which never reads `destroyDelay`
  and so is not capped by crosshair arrivals. They are mutually exclusive per tick:
  the named break stands down whenever vanilla is going to take a block itself, so
  the client never sends two breaks in one tick. Only blocks the tool one-shots go
  through it; grinding stays vanilla's.

- **`multi-break` lets the two apertures share a tick (Sweep + `packet-break`, default off).**
  Without it the named break stands down whenever vanilla is going to take a block
  itself — the largest refusal in the `pb` census, 1091 of 1604 mining ticks measured.
  With it, both fire and the ceiling goes from 1 block/tick to 2. Two refusals are NOT
  answerable by the setting: the block vanilla is taking (`sameAsVanillaTarget` — a
  START at a position Grim already emptied is `AirLiquidBreak`, which is armed), and
  the shared `BreakRateLimiter`.
  **The bet, stated in the setting's own description:** two breaks in one movement tick
  is what Grim's `MultiBreak` keys on. It carries `experimental = true`, so a stock
  install neither alerts nor cancels — but a server can enable experimental checks and
  some do, and the client cannot find out which. `DigStreamTest` pins both halves:
  `defaultFlags()` empty, and exactly one `MultiBreak` per shared tick with experimental
  checks on, and nothing else.
  **`BreakRateLimiter` is the server's ceiling, not Grim's.** `AntiNuker` (in the
  sibling `prison-normal` repo) clears its per-player count every 40 ticks and reports
  over 55 — 27.5 BPS, which one break a tick could never reach and two a tick trips
  inside the first bucket. It counts `BlockBreakEvent`, so BOTH apertures report into
  the limiter; counting only the named path would count half. A trailing 40-tick window
  bounds every tumbling one whatever the server's phase, so `BUDGET = 50` holds. Its
  tick index is wall-clock derived (`nowMs / 50`), which assumes the server holds 20
  TPS — the margin under 55 is what covers that. Readout: `rt` inside the `pb` census.
  **Both producers must be gated, and at first only one was.** The budget bounds nothing
  unless everything that spends it asks first, and vanilla's crosshair break spends it
  with no packet of ours — it happens by itself while the attack key is down. Gating
  only the named break left the key running past the budget: measured 2026-08-20 with
  `multi-break` on, a peak of 55 breaks in a rolling two seconds against the limit of
  55, and windows reading 33.8 BPS against the 27.5 the limit allows. `MinerStateMachine`
  now folds `rateSpent` into `keyDown`, which is the only veto this module has over the
  crosshair aperture. `BreakRateLimiterTest#a_producer_that_does_not_ask_defeats_the_budget`
  pins the failure shape so the bound never reads as safe on its own. Readout: `key`.

- **The named break goes out before the movement packet, and carries no look.**
  Both were corrections after a live session flagged three separate detectors in 43
  seconds. 26.2 order: `Minecraft.tick()` reaches `handleKeybinds()` at offset 181
  (→ `continueAttack` → digging) and `ClientLevel.tickEntities()` only at 244
  (→ `LocalPlayer.tick()` → `sendPosition()` at its offset 144 → flying). So vanilla
  sends **digging before flying**. `PositionBreaker` used to send from
  `SendMovementPacketsEvent.Post` — after — which is exactly what Grim's
  `checks/impl/misc/Post.java` keys on: `PLAYER_DIGGING` is in its list and it flags
  any that lands between a flying packet and the next transaction. It now sends
  synchronously from `TickEvent.Pre`, ahead of both.
  The look went with it. `Rotations.rotate` writes `mc.player.setYRot` into the
  movement packet at `Pre` and restores the real angle at `Post`, but the tick's
  velocity was already computed in `aiStep` from the REAL yaw — so the wire carried a
  heading the movement did not match and `Simulation` accumulated (.0013 → .0077 over
  the same window). That is what "movement correction under rotation" means and we do
  not have one; dropping the spoof costs nothing instead, because `PositionBreakA` —
  the only position check armed in a stock install — reads whether the eye is on the
  outer side of the named face's plane and never the look vector, and `BreakFacePolicy`
  picks exactly such a face.
  **Still open:** the server's own `AntiNuker` (in the sibling `prison-normal` repo,
  `org.kolbasa3.anticheat.AntiNuker`) cancels and reports any break whose six
  neighbours are all solid — something a crosshair break cannot produce and a named one
  can. Its other branch, >55 breaks per 40 ticks, is 27.5 BPS and far above anything
  measured. Deliberately not addressed.

- **The named break stands off 300 ms after every grind.** Grim's `FastBreak` is
  armed in a stock install (unlike `MultiBreak`, `FarBreak`, `RotationBreak` and
  `NoSwingBreak`, which all carry `experimental = true`) and reads
  `System.currentTimeMillis() - lastFinishBreak` at every START, where
  `lastFinishBreak` is stamped only by a FINISHED_DIGGING. One-shot breaks emit no
  finish, so naming them a tick apart is free — but the first named START after a
  GRIND is measured against it, and below 275 ms the balance has no decay term, so
  they accumulate until they flag. `startDestroyBlock` never reading `destroyDelay`
  is what the named break is FOR and also what opens this hole.
  `FastBreakCooldownPolicy` closes it by watching `destroyDelay` for a rising edge —
  the only place a survival client stamps it is the grind-finish branch, and it
  cannot be re-stamped while counting — then withholding for the 300 ms vanilla
  spends. Measured cost: 4.4% of mining ticks, the whole of `dly` on this mine.
  `DigStreamTest` runs the streams against the ported checks: a 1-tick gap flags, a
  4-tick gap flags once grinds come back to back, 6 ticks never flags. Readout: `cd`
  inside the `pb` census.

- **`FastBreak` has TWO halves and the stand-off answers only one of them.** The bullet
  above describes `blockDelayBalance`, keyed on START and reported as `delay=...ms`. The
  other, `blockBreakBalance`, is keyed on FINISHED_DIGGING and reported as `diff=...ms`,
  and that is what this client was flagged with live on 2026-08-20 — `diff=48.0ms
  balance=1048.0ms type=calcite` and `diff=206.0ms balance=1206.0ms`. It asks whether the
  break came off faster than the tool allows: `predicted = ceil(1 / maximumBlockDamage) * 50`
  against `real = now - startBreak`, `+= predicted - real` above 25 ms of advantage.
  **The hazard is that Grim keeps ONE break context.** `startBreak` and
  `maximumBlockDamage` are both overwritten by EVERY `START_DIGGING`, whatever block it
  names — and `startBreak` is re-stamped by every FINISH too. So a named START landing
  between a grind's start and its finish re-times that grind: the finish is measured from
  our start, against our block. `diff=48` is exactly a 50 ms prediction over a 2 ms
  interval, which is what two packets flushed in one tick look like; `diff=206` is a 250 ms
  prediction (a five-tick airborne grind) over one tick. Both fit that shape and nothing
  else does — a vanilla client cannot START and FINISH the same break inside one tick.
  **`FastBreakWatch` is the instrument, not the fix.** It mirrors Grim's arithmetic against
  the real outgoing stream from inside `DigPacketFilter` — faithful down to the parts that
  look like mistakes (the `targetBlockPosition == null ? 50 : 0` credit, the clamp running
  BEFORE the branch that grows the balance, which is why an alert can read 1206 against a
  threshold of 1000). Readout: `fb d<delay> b<break> <delayFlags>/<breakFlags> w<worst diff>`,
  whole-session rather than per-window because a balance is an accumulator.
  **The feeder is vanilla's own grind spanning a landing, and the named break is innocent.**
  Measured with the mirror over 93 windows on 2026-08-20: the balance grew in **12 windows
  and all 12 had grinds in them** (`gf` mean 4.2, airborne 24%); it was flat in 81, `gf` mean
  0.8, airborne 8%. **Not one growth window had `gf 0`** — so the first hypothesis, that our
  named STARTs re-time vanilla's grinds through Grim's single break context, is false. They
  would, but `grindInFlight` already keeps them out. What actually happens is the airborne
  ÷5 again: a grind opened off the ground is predicted at five ticks (250 ms), the body lands
  one or two ticks later, a full 1.11 of damage lands at once and the block comes off — a
  250 ms break done in 50. `diff=48/151/206`, all `type=calcite`, all that shape.
  `AirborneGrindPolicy` closes it on the LANDING EDGE — one tick, the first that reads
  grounded — by folding it into `keyDown`, the same seam `rateSpent` uses. Releasing there
  sends an ABORT and zeroes the progress, so the next tick opens a fresh break on a grounded
  body and `startDestroyBlock` takes it outright: a START and nothing else, no FINISHED_DIGGING,
  so neither half of the check can be fed. Readout: `agr`.
  **And the landing edge did NOT close FastBreak — measured, 301 windows: 7 break-flags, peak
  balance 1050, worst diff 202.** The prediction was zero, so this is a failed hypothesis, not a
  tuning gap. `worst 202` cannot come from a grounded one-shot (predicted 50), so the START that
  set `maximumBlockDamage` was airborne (predicted 250) and the FINISH arrived one tick later —
  which an airborne grind at 0.222 damage cannot do. **The finish and the start belong to
  different blocks.** `continueDestroyBlock` delegates to `startDestroyBlock` on every change of
  crosshair block, so a SWEEPING head emits a START on everything it crosses, and Grim's single
  break context is overwritten each time. Any finish is timed against the newest START rather
  than its own. The `diff` half is therefore structural to sweeping-plus-grinding and no
  stand-off can time it away; `no-grind` (default on) removes the grind instead, which makes
  every break a START with no finish at all. Its price is real and is a SUPERSET of the blanket
  refusal below — airborne blocks are exactly the ones that stop being one-shot — measured at
  about 0.596 -> 0.499 breaks per mining tick, -16%. Readout: `ng`.
  **The untried alternative** is to hold the head still on the block being ground instead of
  sweeping past it, so no other START is emitted inside the break and the finish is timed
  against its own start — which is also what a human grinding a hard block looks like.
  `GrindHoldPolicy` is NOT that: it shrinks the humaniser's tremble, it does not suspend the
  sweep.
  **The first version was a blanket airborne refusal and it was too expensive — that is a
  correction, not a tuning.** "Airborne mining produces nothing anyway" was wrong: it runs
  **0.454 breaks per mining tick** against 0.905 grounded. Because the attack key is the only
  veto this module has over the CROSSHAIR aperture, holding it up all the way through a fall
  stopped vanilla breaking too and turned that 0.454 into ~0 — reported from the seat as "в
  моменте он может повертеть головой будто пытается вскопать, но не вскопать блоки", and the
  census says exactly that: over 258 windows, the ones where the head swept at speed and nothing
  broke ran **49.7% of their mining ticks with the key released and 56% airborne**, against 9.3%
  and 10% in the productive ones. The head kept gliding because the head driver never hears
  about the veto. Only the landing tick can produce the stale-prediction finish, so only the
  landing tick needs taking.

- **`break-aim-cone` makes the named break wait for the glide (default 35°).** Reported from
  the seat: "копает блоки, на которые даже не смотрит". True, and by design — `packet-break`
  takes the block the PASS chose wherever it is in range. The fix is NOT to turn the head
  onto it. That was tried and removed: `Rotations.rotate` writes yaw into the movement packet
  at `Pre` and restores at `Post` while the tick's velocity was already computed from the
  REAL yaw, so `Simulation` accumulated; correcting it means re-deriving the tick's velocity
  from the spoofed yaw, a movement fix this module does not have — and snapping the head
  twenty times a second is what an aim check is built to find, not what a human looks like.
  So the BREAK waits instead. `BreakAimConePolicy` measures the angle between the view vector
  and the same aim point the reach check validated; blocks on the chain the head is already
  sweeping sit a few degrees off and still go through. Not answerable by `multi-break`.
  0 = off. Readout: `cone<refused>[<35/35-60/60-90/>=90]`.
  **60 is measured, and the first guess of 35 was expensive.** The bracketed histogram counts
  every OFFER by off-axis angle regardless of the configured cone, so one session prices every
  threshold. Taken with the cone OFF (n=3264, so the distribution is not censored by its own
  feedback): **52.5% under 35 degrees, 31.0% from 35 to 60, 10.3% from 60 to 90, 6.1% at or
  behind 90.** A 35-degree cone therefore cuts 47.5% of offers, and the measured cost of doing
  so was 0.988 -> 0.705 breaks per mining tick, **-29%**. 60 cuts 17.8% and was then measured
  at somewhere between **-4% and -13%**, and the session could not narrow it further — say so
  rather than quoting a point estimate. The census does say WHY it is cheap: at 60 the named
  rate falls 0.673 -> 0.548 while VANILLA's rises 0.316 -> 0.402. **The two apertures are
  substitutes wherever the head was going to arrive anyway**, so the cone only costs
  throughput on blocks the glide would never have reached. At 35 it refuses more than the
  crosshair can absorb (named 0.315, vanilla 0.390) and the total collapses.
  **The mine is heterogeneous and that is what limits the measurement.** Minutes come in two
  kinds: productive ones (total 0.94-1.04, vanilla 0.31-0.40) and slumps where BOTH apertures
  fall together (total 0.19-0.36, vanilla 0.05-0.22). A cone can only ever suppress the NAMED
  aperture, so a slump is never the cone — but cone-0 was only ever observed for two minutes
  and both happened to be productive, so its 0.988 is not a like-for-like control. Compared
  productive-to-productive the two are indistinguishable (0.94/0.96 against 0.94/1.04).
  Settling this properly needs the setting alternated over long stretches, not two samples;
  it does not change the decision, because every reading puts 60 far ahead of 35. The reason 35 was the wrong
  number is geometry, not taste: default FOV 70 over 16:9 is about 53 degrees of horizontal
  half-width, so a 35-degree cone was refusing breaks that were plainly on screen and paying
  full price for nothing visible. 60 is the first threshold that only refuses what is off it.
  **The measurement only works with the cone off.** With it on, a refused block is not broken,
  stays in the candidate set and is offered again, so the angles drift high and the histogram
  prices its own feedback.

- **An empty pool below the depth band means "climb", not "stop".** The crumb-stop in
  `MinerStateMachine#tick` parks the module when only scattered crumbs remain — correct
  when the body stands where it belongs. Below its own `max-depth` band it is a strand,
  and parking is what switches the climb off, since `AscentGovernor` refuses outside
  MINING (`off:state`). `StrandedEscapePolicy` splits the two and `driveStrandedEscape`
  runs the carve executor from IDLE; the ascent's drive gate is the supplier at
  `SuperMiner.java`, not the state alone. Measured cost of the deadlock before the fix:
  31.4% of a 541-second session at 0.0 BPS. `StrandedExitPolicy` then picks the way out —
  a committed carve always finishes, otherwise the destination is `MiningArea#center`,
  and a walk that stops closing distance falls through to `DIG` — handing the tick to
  `tickMining`, because the crumb-stop parks on "no viable CLUSTER" and a stuck body needs
  any breakable block, not a cluster. Readout:
  `asc ... strand<escape>/<park> [c<climb> w<walk> d<dig> s<stuck>]`.
  **`cand~` is not evidence in a parked window**: `MinerDiagnostics` computes it as
  `candSum / miningTicks` and feeds `candSum` only from `tickSweepMining`, so with the
  mining path skipped it reads `0.0` as a no-data value. `asc`, `scan` and the `wtgt`
  census do run while parked and mean what they say.

- **Grounded, the module already exceeds 20 BPS; hanging is the whole gap.** Measured
  over 218 windows with both apertures on: airborne <=5% runs **1.036 breaks per mining
  tick (20.7 BPS)**, 5-30% runs 0.665, >=30% runs 0.432, and
  `corr(airborne, breaks/mining tick) = -0.62` at t=11.5. So throughput work belongs on
  the BODY, not the head, the tool or the aperture. `GroundingPolicy` takes the tick
  when the body has hung on a climbable past a grace period and releases every movement
  key — vanilla sinks a climbable at 0.15/tick with nothing pressing in, so letting go
  IS the dismount, and pressing anything is what holds it there. Bounded both ways: a
  grace so it never fights `HopArc` for a step-hop, and a 20-tick budget (three blocks)
  so a deep shaft cannot turn it into a ride — past that the answer returns to MINE and
  `StrandedEscapePolicy` owns the problem. A deliberate `AscentGovernor` climb is never
  interrupted. Readout: `dis` beside `air`.
  **Do not chase `gb`** ("target not one-shot", ~35% of mining ticks). It is largely a
  PROXY for airborne (`corr(air, gb) = +0.70`): fixing the two stance vetoes in
  `TargetSelector` left it untouched, because the sweep's own candidate collection has
  no stance veto at all (`cxAir` in that census means "the block is air", not "the
  player is").

- **A ladder holds the body and still mines at a fifth speed.** Two different
  questions, and answering the second with the first cost 13% of mining ticks.
  Vanilla's last act in `Player.getDestroySpeed` is `invokevirtual onGround:()Z ;
  ldc 5.0f ; fdiv` (26.2 bytecode) — nothing but ground gives full speed, not a
  ladder and not water. `LadderSlidePolicy#holdsPosition` answers the MOVEMENT
  question and was wired into `TargetSelector`'s `airborne` term, which vetoes
  targets the tool cannot take in one hit; told a hanging body was not airborne, the
  veto stood down and the selector committed to blocks that then took three ticks,
  while the named break refused them outright. Measured: `corr(airborne share, gb
  rate) = +0.81` at t=14.1, the strongest term in the telemetry; gb ran 0.25 grounded
  and 0.65 above 30% airborne, with four windows at 100% airborne carrying **zero
  jumps and zero takeoffs** — a body standing on a ladder, not falling.
  `minesAtFullSpeed` takes the same three arguments as `holdsPosition` on purpose, so
  the two cannot be confused again, and `LadderSlidePolicyTest` pins the pair.

- **A ladder does not hold the body.** Vanilla clamps vertical motion to -0.15/tick while
  `onClimbable` (26.2 `LivingEntity`, beside `isSuppressingSlidingDownLadder`), so with
  nothing pressing in, the body sinks three blocks a second. `TargetSelector` assumed the
  opposite in two places ("the player holds position"); `LadderSlidePolicy` splits sinking
  from climbing/still, feeds the airborne veto, and `tickCreepIntoWall` presses forward to
  arrest a slide — forward climbs if facing the ladder and steps off if not, so both
  outcomes end it. Measured cost before the fix: 17 blocks in six seconds at BPS 1-2, and
  it is what puts the body below its depth band in the first place. Token: `lad<n>`.

- **`search-range` is how far the module LOOKS, `range` is how far it reaches.** Everything
  the module can see lives inside that sphere: the sweep's candidates, the crumb-stop count,
  and the cluster `findWalkTarget` picks as somewhere worth walking to. It was hard-wired at
  `range * 3` — 13.5 blocks at the default range — which is close enough that a face a room
  away did not exist and the miner parked on crumbs instead of walking to it. Now a setting,
  default 20. The scan is throttled and vertically banded (`BAND_ABOVE`/`BAND_BELOW`), so the
  cost is a wider ring rather than a bigger cube, but it is still quadratic: a value well
  above the size of the mass actually being worked is paid on every rescan and buys nothing.
  `PathPilot`'s chunk-snapshot radius follows it.

- **The ascent's priority WAS below the descent's, and it was the rule order.**
  `VerticalChoicePolicy` checked `dwelling -> STAY` before `capped -> UP`, so the layer pace
  refused the floor and the climb in the same breath and the only direction with an escape
  hatch was down. Measured 2026-08-20 over 777 windows: `off:dwell` held **249** of them with a
  mean of **30 blocks of mass overhead** and the cap engaged in 56%, the body at depth 4.9
  against a limit of 5 and still sinking to 7. The cap now outranks the pace. The anti-elevator
  hysteresis survives, because `LayerDwellPolicy#track` restarts the layer clock on ANY change
  of feet Y — including the climb the cap just granted.

- **`scan-height` is what the module can SEE upward; `range` is what it can reach.** Hard-wired
  at 3 (`CreepProbePolicy.PROBE_ABOVE`), which is why the miner ran around looking for mass that
  was plainly overhead: in the 314 windows where the ascent refused with `off:state` (walking or
  idle) the mass overhead read **1**, because the band ended before the wall began. Now a
  setting, default 8, floored at the creep's own probe so the two cannot drift the way they once
  did. Above that floor they are deliberately different questions — the creep probes what the
  BODY can step into, the scan bounds what the module can see — and nothing the sweep can
  actually mine sits outside `range` whatever this is set to. The band was added to stop the
  selectors nominating a walk target ten blocks overhead that the vertical brakes then had to
  argue back down; raising it re-opens exactly that, deliberately.

- **A ladder beside the body is a free layer, and `arm` was the module saying it had none.**
  `AscentGovernor` knew one way up: carve a step and hop. `arm` — "the trigger fired and there
  was nowhere to go" — held **123 of 777 windows at a mean depth of 7.0 against a limit of 5,
  cap engaged 97%**: already decided to climb, unable to. `LadderRoutePolicy` probes the four
  orthogonal neighbours for a climbable before the carve loop and a hit ends the search, because
  nothing beats free. Two refusals, both stances already paid for elsewhere: a rise under
  `MIN_RISE` (2) puts the feet where the head was and the body sinks back down it
  ([[LadderSlidePolicy]]), and a column with nothing standable on top ends with the body hanging,
  which is the fifth-speed stance `GroundingPolicy` then has to undo. The ladder IS the `step`,
  so `BreakBlocker.STEP` protects it — breaking the rungs is the one way this route dies by our
  own hand. `tickLadderClimb` steers at the rungs (a STEER, not a raw W: the head is sweeping)
  and vanilla lifts at +0.2/tick; the hop stands down, since a climbable cell is not standable
  and a hop at it can only burn `MAX_HOP_ATTEMPTS`. Gated by `allow-ladders` (default on),
  refused inside `ladderViable` so no candidate is probed and no carve can stay committed to a
  route the operator switched off. Readout: `lad` in the `asc` token.
  **The lift condition is an OR, and jump is the free half.** 26.2 `LivingEntity
  .handleOnClimbable` sets y to 0.2 under `(horizontalCollision || jumping) && onClimbable`
  (bytecode offsets 39-73), so holding jump lifts the body whether or not the octant-quantised
  steer lands it against the rungs on any given tick — which a 45-degree quantisation error, a
  shove or a ladder in a corner would otherwise lose, leaving the body sinking at -0.15 with the
  ascent still committed. It costs nothing while hanging: `aiStep` reaches `jumpFromGround` only
  under `if (onGround())` (offset 435), so no jump is consumed and no jump delay arms. Pressed
  only once actually `onClimbable` — on the approach the body IS grounded and holding it there
  would be a bunny hop.
  **Protecting the step cell alone is not enough.** A ladder is ordinary mass to the scanner
  (hardness 0.4, and the default list mode is an empty blacklist, so `wantedAt` says yes) and
  the rungs are exactly what the sweep aims at while riding them, so `Carve#protects` covers the
  whole committed run — `landingHigh` carries the TOP RUNG for a ladder route rather than a cell
  to clear — and `isCarveCell` returns false outright, or the aim branch would point the head
  straight at the ladder it is about to climb. Bounded at the top of the run so the mass ABOVE
  stays ordinary work.

- **`break-aim-settle` stops the named break out-running the head (default 3 ticks).**
  Reported as "вскапывает блоки под ним или над ним — не успевает навестись головой". The pitch
  limits are NOT the cause (the head reaches -86..+88). The cause is that a cone is a cone: a
  block enters a 60-degree one sixty degrees before the crosshair arrives, which at the measured
  220-310 deg/s is two to three ticks of warning, and a floor or ceiling block is simply the
  case that needs the whole swing. A tighter cone is the wrong fix — it refuses on the ticks
  where the head is standing still too, and that is what made 35 degrees cost 29%. So this asks
  a different question: at the rate the head is ACTUALLY moving, will it be there inside the
  budget? A still head stands the gate down; whether an off-axis block may be taken at all stays
  `BreakAimConePolicy`'s question. The rate is measured from the angle between consecutive view
  vectors because no setting states it — `rotation-speed` governs the walking turn and the
  mining glide is time-based. Readout: `set`.

- **The chain is what "dig continuously" means, and it was answering 30% of the time.**
  Stated from the seat as the module's whole purpose: "его цель копать беспрерывно 20 БПС, а не
  пытаться фокусироваться на 1 блоке... обычный игрок бы просто копал массу блоков без
  перерывов — это основной принцип". Measured over 143 windows: the chain was asked **1721
  times and answered 510 (30%)**, mean 2.63 links, refusals `p410 / r503 / s298`.
  **Read those three letters off the census, not off intuition — the first analysis did not.**
  `p` is "pool under two candidates" (a SCAN problem), `r` is "no forward run within
  `chain-distance`" (the setting), `s` is "a run exists but no link falls inside
  `SWEEP_MAX_STROKE_DEG`" (the stroke ceiling). They were read as progress/reach/side, which
  happened to name `r` correctly and mislabelled the other two. Seven picks in ten were therefore a free flight to a distant block rather than a
  run — and **52% of windows spent 97.7 degrees of head travel PER BLOCK at 0.297 breaks a
  mining tick**, against 0.897 in the 11 windows that actually swept. At 304 deg/s that is 6.4
  ticks of pure turning per block. Two changes, both aimed at the chain rather than at the head:
  `chain-distance` 1.5 -> 2.5 so a one-block hole (2.0) no longer ends a run, and the "abreast"
  refusal dropped so a sideways link at the same level is admitted — a player working a face
  moves ACROSS it, the wander that rule feared is the choice of PASS rather than a link inside a
  committed run, and `used` plus `adv < prevAdv` already forbid revisiting and reversing.
  Sideways is admitted, never preferred: the tie-break still puts a block on the step first.
  **The measured outcome, 408 windows: chain 30% -> 41%, mean length 2.63 -> 2.93, and breaks
  per mining tick 0.596 -> 0.632 — while `no-grind` was simultaneously taking 26.3% of mining
  ticks.** So the chain paid for that whole cost and more. But the justification for the abreast
  half was the mislabelled `s`, which is the STROKE CEILING and has nothing to do with sideways
  links; the change stands on its outcome, not on the reasoning that produced it. `s` is now the
  dominant refusal at **1166 of 2858 (41%, up from 25%)** — the chain finds runs and the links
  fall outside `SWEEP_MAX_STROKE_DEG`. That is the next lever, and it is a different knob.
  **The humanisation gates pull against this principle and the tension is real.** In the
  turning windows `cone` and `set` together refuse **0.53 times per mining tick**, and they
  refuse precisely when the head is far from the target — i.e. during the flight. Before them
  the module broke the distant block; now it breaks nothing and the pause is visible. If the
  chain removes the flights they cost nothing, because the target is always under the crosshair.
  If it does not, the choice between "breaks what it is not looking at" and "stands and thinks"
  is the operator's, not something to settle by picking a default.

- **`brk` counts what actually BROKE, by how close the crosshair was.** `coneBuckets` counts
  what was OFFERED, and an offer the cone or the settle gate refuses never becomes a break, so
  the two answer different questions — the difference between them is what those gates bought.
  Both apertures report into `brk`: the crosshair's own breaks land under 10 degrees by
  construction, which is exactly what makes the tail readable as the named aperture's
  contribution. Measured to the block CENTRE, because by the time a break is recorded the
  position is already air and the validated aim point no longer exists. Readout:
  `brk <n> named<n> off[<10 / <25 / <45 / 45+] look<pct>`.

- **The stand-off is worth about 6%, and pricing it is a lesson in control samples.**
  `fast-break-standoff` (0 = off) refuses 0.236 named breaks per mining tick on a mine the tool
  grinds — which looked decisive until it was priced. The first A/B put 30 seconds of
  stand-off-ON against 147 of stand-off-OFF and read 6.20 BPS against 12.97, a doubling; those 30
  seconds were a slump minute, and the full 293-window session with the same setting had measured
  12.18. Against that the honest figure is **12.18 -> 12.97, about 6%**, because most of what the
  stand-off refuses the crosshair aperture picks up anyway — the same substitution the cone
  showed. **On this mine a minute is not a control sample**: the productive/slump split spans 0.19
  to 1.04 blk/mtick and will manufacture any conclusion asked of it.

- **A wedged body stands still now, and that REVERSES a judgement written into this codebase.**
  `StrandedEscapePolicy` argues in as many words that "a character motionless for 58 seconds
  that then resumes at 17 BPS reads far louder than the crumbs it declined". That was reasoning.
  The seat has now watched both and judged the other way: "безумно ходит на одном месте и
  прыгает вокруг блока... если упоролся в такой фрагмент — лучше стоять, не подавать вида бота".
  The operator watching the character is the authority on which reads worse.
  **Measured shape:** `spd 5.6 b/s` with `depth 16/16` unchanged and `0.0 BPS`, window after
  window — eleven blocks of path in two seconds, all of it a circuit. `PacingPolicy` judges PATH
  against NET displacement over 40 ticks, because speed alone cannot tell an approach from a
  loop (both read 5 b/s) — what separates them is whether the walking arrives. On a verdict it
  releases the movement keys for 100 ticks; the break gate is left alone, so anything the head
  glides onto is still taken.
  **The two rules are not actually in conflict.** The escape's argument is against parking
  INSTEAD OF TRYING; this fires only after the trying has demonstrably become a circuit, so the
  escape still gets its attempt and its budget first. Gated on the strand (`ticksSinceBreak >=
  DRY_TICKS`), so productive mining can never be frozen by it. Readout: `pace<holds>/<ticks>`.

- **Reach was measured to the block's CENTRE, and a block is a cube.** Every reach gate compared
  `eye.distanceToSqr(Vec3.atCenterOf(pos))` against `range`, while vanilla's crosshair raycast
  stops on the block's FACE and the server-side interaction test is a box distance. The module
  therefore reached up to half a block less straight on and 0.866 less corner-on than its own
  setting said — less than the same player reaches by hand. Proved from the seat with
  coordinates: feet (-1387, 97, 497), block (-1387, 103, 497), eye at y 98.62, underside at
  103.0 = **4.38 against a range of 4.5**, centre at 103.5 = 4.88.
  **"Reaches exactly what an ordinary client reaches" was wrong, and the nearest-point measure
  cost about ten seconds a time.** A client reaches what its crosshair RAY reaches: `range` long,
  landing on an aim POINT. The nearest point of a box is a CORNER and `aimCandidatePoints` never
  offers a corner — it offers face centres inset 0.45, up to 0.87 further out — so a band opened
  where a block passed the gate with no aim point inside the ray at all. Reported from the seat
  2026-08-20: feet (-345, 85, 917), the module locked onto (-348, 85, 921) for ten seconds and
  never broke it. Nearest corner **4.35**, inside 4.5; nearest face point **4.78**, past the end
  of the ray. Everything downstream follows from that one number: the selector keeps the block;
  `findVisibleAimPoint` hands back a point 4.78 out, because it clips eye→point while
  `getCrosshairBlock()` clips eye + look × range; the crosshair misses; `BreakDriver#hold`
  refuses on "crosshair not on a wanted block" so the attack key never goes down; the named
  break refuses anything not one-shot; and the unbreakable-block watchdog in `SuperMiner` is
  keyed on `attacking && crosshairBlock != null`, so it counts **zero** ticks — `stuck 0/0` in
  all 1622 windows of that session — and never excludes it. `DeadAimPolicy` then frees the
  head-turn, the sweep re-picks, and picks the same still-admitted block. That loop is the
  "тряска" seen from the seat: a head wobbling around a block it cannot hit.
  **Refusing those blocks up front is the wrong fix — but the "46% regression" that was
  reported for it was a measurement error, and the retraction matters more than the fix.**
  The first attempt made `aimDistSq` the reach gate (`|d|² − 2·0.45·max(|dx|,|dy|,|dz|) + 0.45²`,
  the closed form for the nearest visible face point) and had `findVisibleAimPoint` refuse a
  block with no in-range point. It was priced at `range 3.0` against the previous session and
  read blk/mining-tick 0.538 → 0.289. **That comparison was confounded and the number is void.**
  Stratified on the ONE-SHOT RATE the two sessions are indistinguishable — 0.536 against a
  re-weighted 0.528, 1.5% apart, bucket by bucket across seven buckets. The revert stands on
  its reasoning alone, which is that **the crosshair's reach is not the
  module's reach**: the named aperture reaches a block by NAMING it and casts no ray at all, so
  a block whose box is inside `range` and whose faces are not is still work — and the shell
  between those two radii is up to 0.87 blocks thick, which at range 3.0 is most of the outer
  sphere. That reasoning is sound on its own and needs no measurement. What survives is the
  cheap half: `findVisibleAimPoint` now PREFERS an in-range point
  and falls back rather than refusing, which stops it aiming through `blockCenter` (the
  furthest candidate on the block) when a face point was in range all along.
  **The park is answered by `AimStallPolicy` instead, and that is where it belonged.** The
  crosshair watchdog in `SuperMiner` is keyed on `attacking && crossNow != null`, and both
  halves fail together on exactly this case — with the crosshair off the block `BreakDriver`
  refuses to hold the key, so there is no attack and no crosshair block. Hence `stuck 0/0` in
  all 1622 windows. The new watch asks whether the block the module COMMITTED to is producing,
  with a break anywhere clearing the clock, and excludes it after `max(60, breakTicks*2)` ticks
  — three seconds against the reported ten, and an order of magnitude above the 6.4 ticks of
  head travel per block the census measures, so it cannot fire on a healthy glide. Same
  below-feet guard as the crosshair watch. Readout: `aim<n>` inside the `stuck` token.
  **The lesson worth keeping: a reach gate is a pool gate, and the pool is worth 2.1x.** Every
  refusal written into a reach measure is paid on every candidate on every tick, whereas a
  watchdog is paid once per genuine failure. Reach for a shape that fires rarely.

- **The ONE-SHOT RATE is the dominant term in this module and it is not a code lever.** Measured
  2026-08-21 over 1729 + 579 windows on `gravel/iron_shovel`, bucketing windows by
  `offers / (offers + gb)` — the share of named-break offers the tool takes in a single hit:

  | one-shot rate | 0-5% | 5-10% | 10-20% | 20-35% | 35-55% | 55-80% | 80-100% |
  |---|---|---|---|---|---|---|---|
  | blk/mining-tick | 0.193 | 0.235 | 0.297 | 0.391 | 0.559 | 0.704 | 0.888 |

  **A 4.6x spread**, `corr(one-shot, blk/mtick) = +0.80` in both sessions independently. Nothing
  else in this codebase moves throughput that far — the depth cap, the largest code lever ever
  measured here, was 2.1x. It also swamps every A/B: the two sessions above differed 47.8% → 12.6%
  in mean one-shot rate, which manufactured a 46% "regression" out of an identical build.
  **Stratify on it before pricing anything.**
  On this server one-shot is a coin flip, because gravel needs `destroySpeed >= hardness * 30 = 18`
  and an iron shovel is 6: Efficiency III gives 6+10 = 16 (two ticks), and only the server's
  custom Haste proc — `speed *= 1 + 0.2*(amplifier+1)` — carries it over the line. **Efficiency IV
  on an iron shovel (6+17 = 23) or Efficiency III on a diamond shovel (8+10 = 18) one-shots gravel
  with no Haste at all**, which by the table above is 0.28 → ~0.89 blk/mtick, about 18 BPS. That is
  the 20 BPS target, and it is bought in the game rather than in the code.
  **`auto-tool` cannot find such a tool** — confirmed in `ToolSwapper:46`, which scores hotbar
  slots with `ItemStack.getDestroySpeed(state)`. That returns the TIER speed only; Efficiency is
  applied by `Player.getDestroySpeed`, not by the stack. So the swapper would take an unenchanted
  diamond shovel (8) over an Efficiency V iron one (32). Unfixed, and now on the critical path.
  **The biggest effect was not on aiming, it was on the DESCENT.** `DescentGovernor#upperReachable`
  used the same centre measure, and that count is what `descendNow` tests against
  `descend-leftover-max` (already 0, its strictest). A short reach reads as "this layer is spent"
  and sinks the body a level. Measured over 295 windows against the 293 before it: **depth 12.9 ->
  10.1, cap engaged 42% -> 22%, walk ticks 29% -> 19% of the session, mining ticks 64% -> 72%,
  BPS 11.59 -> 12.11.** That is the "он очень часто под собой копает и быстро спускается вниз
  шахты" report, and it was a measurement bug rather than a pace one.
  **`min-pitch` -60 was the other half of the same block's refusal.** A block 4.4 blocks straight
  up needs about -84 and `findVisibleAimPoint` rejects every aim point outside the band before
  reach is ever consulted, so both had to change; -90 is now in use and the head reaches it.
  Nothing about looking at a ceiling is unusual, and -60 had no stated reason.

- **`FastBreakWatch` over-reports, and the server console is the ground truth.** On 2026-08-20
  the mirror finished a 418-window run reading `fb d0 b987 0/17 w209` — seventeen flags of the
  `blockBreakBalance` half — and the server console carried **no Grim alert at all** for that
  window. The check is armed and does fire on this server (the 00:05 and 00:26 alerts earlier
  the same day are real), so this is the mirror diverging, not Grim sleeping. The likeliest
  seam is `maximumBlockDamage`: the mirror feeds it
  `state.getDestroyProgress(mc.player, level, pos)`, which applies vanilla's `onGround()` divide
  by five, while Grim computes its own `BlockBreakSpeed.getBlockDamage` from ITS model of the
  player — and the entire airborne-prediction theory (`predicted 250` against a one-tick real)
  rests on that divide being shared. **Do not treat an `fb` count as a hazard on its own.**
  **The warning applies to the `b` half only, and the two halves are not alike.** Corrected
  2026-08-20 after the blanket version nearly cost a good measurement: `blockBreakBalance`
  depends on `maximumBlockDamage`, which is Grim's OWN model of the player's tool, effects and
  stance — that is where a port diverges, and where this one did. `blockDelayBalance` depends on
  nothing but packet timestamps (`now - lastFinishBreak`), which the mirror reads straight off
  the real outgoing stream, so the `d` half is faithful by construction. Measured the same day:
  with `fast-break-standoff` at 300 the delay balance sat at a flat **zero**; set to 0 it reached
  297 within twenty seconds and **flagged eight times inside a minute**, while the server console
  stayed silent throughout. Treat `d` as evidence and `b` as a lead. `gf0` across all 420 windows says `no-grind` is doing what it claims.

- **`max-descent-depth` was the largest single lever in the module, and raising it exposed the
  next one.** At 5 the cap forbade the seam the body was standing on. Like-for-like inside one
  session on one build (last 60 windows before the change against the 69 after), 2026-08-20:
  **5.62 -> 18.15 BPS**, blk/mtick 0.435 -> 0.909, candidate pool 7.4 -> 33.2, windows with a
  pool under 8 blocks 67% -> 0%, chain 23% -> 56%, deg/blk 51 -> 29, cap engaged 57% -> 5%,
  `asc arm` 35% of the session -> 3%. Every link of the predicted chain moved, in order. The
  chain itself is worth stating on its own, measured over 634 windows: **pool -> chain -> head
  travel -> throughput**, `corr(mass above, pool) = +0.71`, and blk/mtick runs 0.361 at a pool
  under 8 against 0.771 above 25. The pool is worth 2.1x. Default is now 16; **a saved profile
  keeps its old value**, so the setting has to be changed by hand, not by shipping a default.
  Second-largest lever measured the same day: `corr(takeoff, air) = +0.85`, and a window with
  two takeoffs mines **0.334 against 0.713** with none — the ascent's own hop costs half the
  throughput while it runs, which is what [[LadderRoutePolicy]] exists to avoid.

- **A pool test cannot see a strand whose pool is full.** Raising the cap let the body mine from
  depth 1 to 16 in 49 seconds at **14.98 BPS**, and then sit for **265 seconds at 0.02 BPS** —
  five blocks, 5125 walk ticks, 96 mining ticks. `StrandedEscapePolicy` is written for exactly
  that deadlock and never fired: it hangs off the crumb-stop, which asks
  `selector.sweepOnlyCrumbsLeft()`, and the stranded body had `scan 534` with a walk-target
  census of `wtgt 534 bur52 wx414 sx0 via44` — forty-four viable destinations, so "not crumbs",
  so no escape. `asc off:state` held 266 of 310 windows because `AscentGovernor` refuses outside
  MINING and the state a strand produces is WALK. **`WalkFutilityPolicy` asks the other question
  — is anything being produced — and a break is the only thing that resets its clock.** State is
  deliberately not an input: the 63-second dead run carried 32 mining ticks and the 134-second
  one carried 34. `DRY_TICKS = 200` is read off the measured distribution of zero-break runs
  across 1446 windows (134, 132, 63, 50, 23, 21, 13, 12, 10, 8, 7, 6, 6, 5, 4 seconds): ten
  seconds is the first threshold that separates dead runs from an ordinary walk to a mass 20
  blocks out, which is 4.6 seconds and legitimately breaks nothing. A spent budget **re-arms**
  rather than parking — parking is safe on the empty pool the depth trigger fires on and is the
  265 seconds over again on a full one — giving a bounded 50% duty cycle. The clock is also
  reset leaving RETURNING, which exits before the branch can see it. Readout: `fut<n>` beside
  `strand`.

- **The band edge is a strand, not the deepest legal level.** `StrandedEscapePolicy` refused at
  `depth == maxDepth` on the reasoning that only an overshoot is a strand. `depth 16/16 c100%`
  held 96% of that 265-second run: at the edge the descent cap is engaged by definition, so a
  body with nothing left at that level is as stuck as one below it and up is the only direction
  still open.

- **`scan-height` must not be shorter than `max-descent-depth` — reasoned, not measured.**
  `ScanBandPolicy` floors the upward band at the descent the cap permits, because a module
  allowed to sit sixteen blocks below its band top while seeing eight blocks up cannot see the
  mass it descended through. It is stated as reasoning on purpose: the dead run had `scan 534`,
  so a blind band was never proved to be what starved it — `WalkFutilityPolicy` is the fix that
  answers the measurement. Costs about 1.7x the cells per rescan at the defaults, visible in the
  `scan` token.

- **Discord traffic goes through `SmoleBot`.** It owns the bot token, the gateway socket, the REST client and the screenshot source. `SuperMiner` publishes `NotifyEvent`s and gets its transport from the bot; nothing else should open a socket to Discord.
