# Farm — which purchase pays for itself first — 2026-08-28

## What we are building

An advisory module for the `hothawk.net` FARM mode. Two different things can be
bought for one crop, they are bought in two different places, and the game never
puts their prices side by side:

- **A crop level**, bought at the crop's own `text_display` in the world.
- **A "прокачка" tier**, bought from the `Прокачки · Обычный мир` menu.

The module reads both, reads the balance off the boss bar, and ranks every
available purchase by payback time — `price / extra $ per second` — into a HUD
list. It buys nothing and clicks nothing. It only says where the next billion
goes.

The crops are scattered, so no single scan sees them all: readings are cached per
crop with the time they were taken, persisted across relog, and rows whose
reading has gone stale say so.

## What the server actually shows us

Three sources, verbatim as of 2026-08-28.

### The crop display — a `text_display`, one entity per crop

Not maxed (pumpkin):

```
Тыква
Уровень: 1/100
Доход: $600/сек
$1.8K/сек
Прокачка: $150.82M
```

Maxed (wheat):

```
Пшеница
Уровень: 100/100
Доход: $287.85K/сек
След. дроп: 26 сек.
```

The fourth line of the pumpkin display carries **no label of its own** — a bare
`$1.8K/сек` sitting under `Доход:`. It is the income the crop will make at the
next level, and `Прокачка: $150.82M` is what that one level costs. A maxed crop
has neither line, and therefore offers no level purchase.

This is the whole reason no growth curve has to be modelled: the server states
the income after the purchase, so the delta is read rather than extrapolated.

### The menu item lore — the `Прокачки` GUI

```
Тыква
Увеличивает доход культуры
Культура » 1/100
Бонус » +0%
Доход » $600/сек
Прокачка » 0/5
След. бонус: +30%
След. доход: $780/сек
Нужен ур. культуры: 10 ✗
Стоимость: $1B
➤ Прокачать
```

Two shapes in one lore: `Ключ » значение` for the current state, `Ключ: значение`
for what the purchase would do. The tier is a **multiplier on the crop's income**
— `$600 × 1.30 = $780` — capped at 5 tiers and gated behind a crop level the
`✗` says is not met.

Note that the lore also carries the crop's level and income. The menu alone is
enough to rank tier purchases; the display is what adds level purchases.

### The boss bar — one bar per line, drawn with a resource-pack font

```
Баланс 5.09B
Рейтинг #13
Доходы 20.53M (6.62M)
Трава 6836
Производство 0 очков
```

`Доходы` carries two numbers: **income per second with the boost, and in
parentheses without it**. Only the first is used. `Баланс` is what "can I afford
this" is answered from. The rest is ignored.

## The economics

### Payback

For every crop, up to two candidates:

**Level** (needs a display reading, `уровень < макс`, and both the bare
next-income line and the `Прокачка:` price):

```
cost = Прокачка:
gain = next income − income
```

**Tier** (needs a menu reading, `прокачка < макс`, and `Стоимость`):

```
base = income / (1 + бонус)
gain = base × (след. бонус − бонус)
cost = Стоимость
locked = Нужен ур. культуры > current level
```

Both give `payback = cost / gain` in seconds, and the list is sorted ascending.
Locked candidates are ranked but shown in a tail block of their own — they are
information about what a level purchase would unlock, not something to buy.

The pumpkin off the screenshots, which is the headline test case:

| purchase | cost | gain | payback |
|---|---|---|---|
| `ур. 1→2` | $150.82M | $1200/s | ~34.9 h |
| `прок. 0→1/5` | $1B | $180/s | ~64 days, and locked |

### Why the tier gain is recomputed rather than subtracted

The lore states `След. доход: $780/сек` and subtracting gives the same $180 —
at the moment the lore was read. But the menu is only re-read when the menu is
opened, while the crop's level (and so its income) moves every time a level is
bought at the display. A tier's own worth moves with it, because the tier is a
percentage.

The bonus **pair** is the part that does not go stale: tiers are flat +30% of the
un-bonused base each, whatever the level. So the gain is rebuilt from a stale
bonus pair and a fresh income:

```
base = income / (1 + бонус)
gain = base × (след. бонус − бонус)
```

`income` is the display reading's when it is newer than the menu reading's,
otherwise the menu's own. `Нужен ур. культуры` is checked against the level from
the same choice — the two must come from one snapshot, or a crop levelled since
the menu was opened reads as locked against its own new income.

Against the screenshot this reproduces the server's own arithmetic exactly —
`600 / 1.00 × 0.30 = 180` — which is what validates the formula. Its value shows
up later: a pumpkin grown to an income of $26K/s at bonus +30% has a base of
$20K, so its next tier is worth $6000/s, while the untouched lore would still
claim $180. Without the recompute every tier row would read as worthless the
moment its crop was levelled.

If the bonus fields are missing, fall back to `След. доход − Доход` from the lore.

### The assumption that makes the two comparable

A level's gain comes off the display; a tier's gain comes out of the menu. If one
of those numbers included the boost and the other did not, the ranking would be
meaningless — the boosted side would win every row for a reason that has nothing
to do with value.

The screenshots say they agree: the pumpkin's display reads `Доход: $600/сек` and
its lore reads `Доход » $600/сек`. That is the evidence the two sources are
measured the same way, and it is exactly the kind of thing a server rebalance
breaks silently. So the store cross-checks it: display income and menu income for
one crop diverging by more than 1% is logged under `debug`. 1% is below any
plausible boost multiplier and above float noise in the server's own rounding.

### Affordability and staleness

`✓` when the balance covers the cost, otherwise `~T` where
`T = (cost − balance) / income per second`; a dash when income is unknown. A row
whose backing reading is older than `stale-after` is dimmed and carries its age
(`12м назад`).

## Layout

A new `feature/farm/` package, mirroring `feature/boss/`:

```
ru/smole/addon/feature/farm/
├── Farm.java               — Module: scan ticks, settings, debug dumps
├── FarmHud.java            — HudElement: the ranked list
├── FarmNumbers.java        — "$287.85K/сек" ⇄ 287850.0, "$1B" → 1e9
├── CropDisplayParser.java  — display lines → CropDisplayReading
├── MenuLoreParser.java     — item name + lore → CropMenuReading
├── BalanceParser.java      — boss bar lines → AccountReading
├── FarmStore.java          — per-crop state, reading ages, cross-check
├── FarmStorage.java        — JSON on disk, as BossTimerStorage
├── Payback.java            — state → ranked purchases
└── CropState / Purchase / CropDisplayReading / CropMenuReading / AccountReading
```

The three parsers and `Payback` are pure functions over `String` and records,
with no `net.minecraft` type anywhere in them. Every string above is therefore a
unit test that runs without a client. Only `Farm` and `FarmHud` touch the game.

## Data flow

### Crop displays

Every `scan-interval` ticks, walk `mc.level.entitiesForRendering()`, keep
`Display.TextDisplay` entities inside `scan-radius`, run each through
`BossText.clean` (it already strips `§` codes and the pack's private-use glyphs)
and split on `\n`.

This is simpler than the boss holograms: **one entity is one crop**, all its
lines already together. `BossHologramScanner`'s distance-based pairing is not
needed and is not reused.

`CropDisplayParser` matches on anchors, not line positions — `Уровень: N/M`,
`Доход: $X/сек`, a bare `$Y/сек` immediately after the income line, and
`Прокачка: $Z`. A display missing the last two parses fine and simply yields no
level purchase, which is what a maxed crop is.

### The menu

`InventoryOpenEvent` fires from `ClientPlayNetworkHandlerMixin` at the head of
`handleOpenScreen` — **before the container's contents arrive**. Reading slots in
the event handler would read an empty container.

So the event only arms the read: if the title contains `menu-title`, remember the
sync id. While a matching screen is open, re-read its slots every tick. That
handles the late contents packet and also picks up the lore changing after a
purchase, at no extra complexity.

Per item: name → crop, lore → `Ключ » значение` pairs plus the trailing
`След. бонус` / `След. доход` / `Нужен ур. культуры` / `Стоимость` lines.

### The balance

`BossBarHudAccessor.getBossBars()` already exists in `mixin/hud/` and is
currently unused; each panel line is a separate boss bar. Clean each name and
look for `Баланс` and `Доходы`.

### The store

Keyed by cleaned crop name. Each crop holds two independent snapshots — one from
the display, one from the menu — each with its own `seenAt`, plus one account
snapshot. Written to disk like `BossTimerStorage` and reloaded on start: with
crops scattered across the map, a store that died with the session would never
hold a complete ranking.

## HUD

```
── FARM ───────────────────────────
Баланс $5.09B   Доход $20.53M/с

1. Тыква   ур.1→2    $150.82M   35ч   ✓
2. Картофель ур.7→8  $2.10B     58ч   ~1ч
3. Пшеница прок.3/5  $1B       112ч   ✓
4. Морковь ур.4→5    $890M     140ч   ✓
5. Арбуз   прок.1/5  $500M     201ч   ✓

✗ Тыква прок.1/5 — нужен ур. 10
```

Both purchase kinds share one ranking; `rows` caps the unlocked list. The locked
tail is capped separately at three rows — it is a hint about what levelling would
open up, and a long list of things that cannot be bought crowds out the list of
things that can. Registered through `SmoleAddon.HUD_GROUP` like `BossTimerHud`.

## Degradation

No parser throws. Unrecognised input returns `null` and the reading is skipped.

A crop seen only on a display still produces a level row; one seen only in the
menu still produces a tier row. Nothing requires both.

An unrecognised number suffix rejects the **whole** reading rather than parsing
as zero. A silent zero is worse than a gap here: a zero cost would rank first
with an infinite return, which is precisely the row a user acts on.

`gain <= 0` or `cost <= 0` drops the row.

`debug`, rate-limited the way `BossTimer.dumpUnmatched` is, logs unparsed display
blocks, unparsed lore, and any display/menu income divergence. That log is how a
server rewording is diagnosed, since the wording lives in code.

## Tests

| Test | What it pins |
|---|---|
| `FarmNumbersTest` | `$287.85K/сек`, `$1.8K/сек`, `$150.82M`, `$1B`, `5.09B`, `6836`, and garbage → null |
| `CropDisplayParserTest` | wheat `100/100` yields no level purchase; pumpkin `1/100` yields a full one; a display missing lines still parses |
| `MenuLoreParserTest` | the pumpkin lore with the `✗` gate; a met gate; a maxed tier |
| `PaybackTest` | the pumpkin: level ~35 h ahead of tier ~64 days; the tier gain rebuilt from the bonus pair; locked rows in the tail; `gain <= 0` dropped; affordability against a balance |
| `BalanceParserTest` | boss bar lines carrying pack glyphs; `Доходы 20.53M (6.62M)` → 20.53M |

## Settings and registration

`scan-interval` (10 ticks), `scan-radius` (64), `menu-title` (`Прокачки`),
`server-filter` (empty), `stale-after` (10 min), `rows` (5), `debug` (off).

`menu-title` and `server-filter` are settings because they vary by server without
being grammar. The lore keys are not: renaming `Бонус` does not break one regex,
it breaks what the field means, and no setting repairs that. It should fail loudly
into the debug dump instead.

`SmoleAddon.onInitialize()` needs `Modules.get().add(new Farm())` and
`Hud.get().register(FarmHud.INFO)` — modules do not self-register.

## Risks

- ~~**`ItemStack.get(DataComponents.LORE)`**~~ — resolved 2026-08-28 against
  `minecraft-merged.jar`: `DataComponents.LORE` yields an `ItemLore` whose
  `lines()` returns `List<Component>`, and `get` reaches `ItemStack` through
  `DataComponentHolder`. Reading the boss bar moved while it was being checked:
  `Gui` has no boss member in 26.2, and the overlay is `mc.gui.hud.getBossOverlay()`.
- **The boost consistency assumption** rests on one pair of screenshots taken at
  one moment. The cross-check exists because it may not hold in general; if the
  debug log shows divergence, the ranking mixes boosted and unboosted gains and
  the design needs revisiting, not patching.
- **Worlds.** The menu title reads `Прокачки · Обычный мир`, implying others.
  Crops are keyed by name only. If two worlds share a crop name, their readings
  will overwrite each other; the fix is to key on world as well, deferred until a
  second world is actually seen.
