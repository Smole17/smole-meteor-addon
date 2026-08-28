# Farm Upgrade Advisor Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Meteor module that reads crop `text_display`s, the `Прокачки` menu lore and the boss bar on the hothawk FARM mode, and ranks every buyable upgrade by payback time in a HUD list.

**Architecture:** Three pure `String -> record` parsers feed a per-crop store; a pure ranker turns the store into a sorted purchase list; one Meteor `Module` supplies the game-side plumbing and one `HudElement` draws the result. Everything except the module and the HUD element is free of `net.minecraft` types and unit-tested against the exact strings the server prints.

**Tech Stack:** Java 25, Fabric Loom, Minecraft 26.2 (official names, no mappings), Meteor 26.2-SNAPSHOT, JUnit 5, Gson (via Meteor).

**Spec:** `docs/superpowers/specs/2026-08-28-farm-upgrade-advisor-design.md`

## Global Constraints

- **Package:** everything new lives in `ru.smole.addon.feature.farm`.
- **No `net.minecraft` types** in `FarmNumbers`, `CropDisplayParser`, `MenuLoreParser`, `BalanceParser`, `FarmStore`, `FarmStorage`, `Payback` or any `*Reading` type. Tests must run without a game bootstrap.
- **Never reference `ru.smole.addon.SmoleAddon` from a unit-tested class.** Its static initialiser calls `Items.TOTEM_OF_UNDYING.getDefaultInstance()`, which needs a Minecraft bootstrap and fails in a plain JVM. Classes that log and are tested take their own `LogManager.getLogger(...)`.
- **Persisted types are plain classes**, not records: public non-final fields, a public no-arg constructor and a convenience constructor, mirroring `BossTimerStore.Entry`. The Gson version that ships with the client is not pinned by this repo and record deserialisation needs Gson 2.10+; the proven pattern avoids the question. Types that are never written to disk (`Purchase`, `AccountReading`) are records.
- **Java 25 toolchain**, UTF-8 sources. Cyrillic string literals in both main and test sources are expected.
- **A number with a suffix this code does not know parses as nothing**, which throws the whole reading away. Applying no scale would understate a price by a factor of a thousand or a trillion in a figure a player spends against, and idle economies grow suffixes (Qa, Qi, Sx) the way this one grew B.
- **Money suffixes are `K`/`M`/`B`/`T` in both the Latin and the Cyrillic alphabet** (`К` U+041A, `М` U+041C, `В` U+0412, `Т` U+0422). The server's font makes the two indistinguishable on screen, and a missed suffix is a 1000x error in a number a user acts on.
- **Test command shape:** `./gradlew test --tests "*FarmNumbersTest"`. Full build: `./gradlew build`.
- **Registration is not automatic.** A module is live only once `SmoleAddon.onInitialize()` names it.

---

## File Structure

| File | Responsibility |
|---|---|
| `feature/farm/FarmNumbers.java` | `"$287.85K/сек"` -> `287850.0`, and back; payback durations |
| `feature/farm/CropDisplayReading.java` | One reading off a crop's `text_display` (persisted) |
| `feature/farm/CropDisplayParser.java` | Display lines -> `CropDisplayReading` |
| `feature/farm/CropMenuReading.java` | One reading off a menu item's lore (persisted) |
| `feature/farm/MenuLoreParser.java` | Item name + lore -> `CropMenuReading` |
| `feature/farm/AccountReading.java` | Balance and income off the boss bar (not persisted) |
| `feature/farm/BalanceParser.java` | Boss bar lines -> `AccountReading` |
| `feature/farm/CropState.java` | Both readings for one crop (persisted) |
| `feature/farm/FarmStore.java` | Crop map, account, dirty flag, income cross-check |
| `feature/farm/FarmStorage.java` | JSON load/save |
| `feature/farm/Purchase.java` | One ranked candidate purchase |
| `feature/farm/Payback.java` | `CropState`s -> sorted `Purchase`s; affordability |
| `feature/farm/Farm.java` | The Meteor module: scanning, settings, debug dumps |
| `feature/farm/FarmHud.java` | The HUD element |
| `SmoleAddon.java` | Two registration lines |

Tasks 1-7 are pure and each ends with passing unit tests. Tasks 8-9 touch the game and are verified by `./gradlew build`.

---

### Task 1: FarmNumbers

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/farm/FarmNumbers.java`
- Test: `src/test/java/ru/smole/addon/feature/farm/FarmNumbersTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `static Double parse(String text)` — first number in the text with its suffix applied; `null` when there is none.
  - `static String formatMoney(double value)` — `"$150.82M"`.
  - `static String formatCompact(double value)` — `"150.82M"`.
  - `static String formatDuration(double seconds)` — `"35ч"`, `"64д"`, `"—"` for non-finite.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/farm/FarmNumbersTest.java`:

```java
package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class FarmNumbersTest {

    @Test
    void parses_the_shapes_the_server_prints() {
        assertEquals(287_850.0, FarmNumbers.parse("$287.85K/сек"));
        assertEquals(1_800.0, FarmNumbers.parse("$1.8K/сек"));
        assertEquals(150_820_000.0, FarmNumbers.parse("$150.82M"));
        assertEquals(1_000_000_000.0, FarmNumbers.parse("$1B"));
        assertEquals(5_090_000_000.0, FarmNumbers.parse("5.09B"));
        assertEquals(600.0, FarmNumbers.parse("$600/сек"));
        assertEquals(6_836.0, FarmNumbers.parse("6836"));
    }

    /** The boss bar states the boosted income first and the unboosted one in brackets. */
    @Test
    void takes_only_the_first_number() {
        assertEquals(20_530_000.0, FarmNumbers.parse("20.53M (6.62M)"));
    }

    /**
     * The pack's font makes a Cyrillic К indistinguishable from a Latin K, and dropping the
     * suffix would be a 1000x error in a number the user buys against.
     */
    @Test
    void reads_cyrillic_suffixes_as_well() {
        assertEquals(287_850.0, FarmNumbers.parse("$287.85К/сек"));
        assertEquals(150_820_000.0, FarmNumbers.parse("$150.82М"));
        assertEquals(5_090_000_000.0, FarmNumbers.parse("5.09В"));
    }

    @Test
    void returns_null_when_there_is_no_number() {
        assertNull(FarmNumbers.parse("Увеличивает доход культуры"));
        assertNull(FarmNumbers.parse(""));
        assertNull(FarmNumbers.parse(null));
    }

    /**
     * A scale this code does not know must be refused, not silently dropped: reading "$5.2Qa" as
     * 5.2 understates a price by a trillion, and the reading it belongs to is thrown away instead.
     * Idle economies grow suffixes the way this one grew B.
     */
    @Test
    void refuses_a_suffix_it_does_not_know() {
        assertNull(FarmNumbers.parse("$5.2Qa"));
        assertNull(FarmNumbers.parse("$5.2Q"));
        assertNull(FarmNumbers.parse("26 сек."));
    }

    @Test
    void formats_money_back_the_way_the_server_writes_it() {
        assertEquals("$287.85K", FarmNumbers.formatMoney(287_850.0));
        assertEquals("$150.82M", FarmNumbers.formatMoney(150_820_000.0));
        assertEquals("$1B", FarmNumbers.formatMoney(1_000_000_000.0));
        assertEquals("$600", FarmNumbers.formatMoney(600.0));
    }

    @Test
    void formats_paybacks_at_the_scale_that_reads() {
        assertEquals("45с", FarmNumbers.formatDuration(45));
        assertEquals("30м", FarmNumbers.formatDuration(1_800));
        assertEquals("35ч", FarmNumbers.formatDuration(125_683));
        assertEquals("64д", FarmNumbers.formatDuration(5_555_556));
        assertEquals("—", FarmNumbers.formatDuration(Double.POSITIVE_INFINITY));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*FarmNumbersTest"`
Expected: compilation failure — `package ru.smole.addon.feature.farm does not exist`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/farm/FarmNumbers.java`:

```java
package ru.smole.addon.feature.farm;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The number side of everything the FARM mode prints: "$287.85K/сек" in, 287850 out, and back
 * again for the HUD.
 *
 * <p>Suffixes are accepted in both alphabets. The mode's resource pack draws a Cyrillic К and a
 * Latin K the same way, so which one the server actually sends cannot be told from a screenshot —
 * and reading "287.85К" as 287.85 is a thousandfold error in a figure a player spends money on.
 */
public final class FarmNumbers {

    private static final Pattern NUMBER =
            Pattern.compile("(-?\\d+(?:[.,]\\d+)?)\\s*(\\p{L}+)?");

    private FarmNumbers() {
    }

    /** The first number in the text with its suffix applied, or null when there is none. */
    public static Double parse(String text) {
        if (text == null || text.isEmpty()) return null;

        Matcher matcher = NUMBER.matcher(text);
        if (!matcher.find()) return null;

        double value;
        try {
            value = Double.parseDouble(matcher.group(1).replace(',', '.'));
        } catch (NumberFormatException ignored) {
            return null;
        }

        String suffix = matcher.group(2);
        if (suffix == null) return value;

        // A suffix this code does not know is a scale it cannot apply, and applying none would be
        // the same figure a thousand or a trillion times too small — in a number a player spends
        // against. Idle economies grow suffixes (Qa, Qi, Sx) the way this one grew B, so the
        // unknown case has to be a refusal rather than a bare number.
        double multiplier = suffix.length() == 1 ? multiplier(suffix.charAt(0)) : 0;
        return multiplier == 0 ? null : value * multiplier;
    }

    /** The scale of a suffix, or 0 when it is not one this code knows. */
    private static double multiplier(char suffix) {
        return switch (Character.toUpperCase(suffix)) {
            case 'K', 'К' -> 1e3;
            case 'M', 'М' -> 1e6;
            case 'B', 'В' -> 1e9;
            case 'T', 'Т' -> 1e12;
            default -> 0;
        };
    }

    public static String formatMoney(double value) {
        return "$" + formatCompact(value);
    }

    public static String formatCompact(double value) {
        double abs = Math.abs(value);

        if (abs >= 1e12) return trim(value / 1e12) + "T";
        if (abs >= 1e9) return trim(value / 1e9) + "B";
        if (abs >= 1e6) return trim(value / 1e6) + "M";
        if (abs >= 1e3) return trim(value / 1e3) + "K";

        return trim(value);
    }

    /** A payback at the coarsest scale that still says something: seconds, minutes, hours, days. */
    public static String formatDuration(double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0) return "—";

        if (seconds < 60) return Math.round(seconds) + "с";
        if (seconds < 3_600) return Math.round(seconds / 60) + "м";
        if (seconds < 86_400) return Math.round(seconds / 3_600) + "ч";

        return Math.round(seconds / 86_400) + "д";
    }

    private static String trim(double value) {
        String text = String.format(Locale.ROOT, "%.2f", value);
        if (text.indexOf('.') < 0) return text;

        return text.replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*FarmNumbersTest"`
Expected: PASS, 7 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/farm/FarmNumbers.java src/test/java/ru/smole/addon/feature/farm/FarmNumbersTest.java
git commit -m "feat(farm): the money and duration formats the FARM mode prints"
```

---

### Task 2: CropDisplayParser

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/farm/CropDisplayReading.java`
- Create: `src/main/java/ru/smole/addon/feature/farm/CropDisplayParser.java`
- Test: `src/test/java/ru/smole/addon/feature/farm/CropDisplayParserTest.java`

**Interfaces:**
- Consumes: `FarmNumbers.parse(String)`.
- Produces:
  - `CropDisplayReading` — public fields `crop` (String), `level` (int), `maxLevel` (int), `income` (double), `nextIncome` (Double), `levelCost` (Double), `seenAt` (long); a no-arg constructor, the 7-argument constructor in that order, and `boolean maxed()`.
  - `static CropDisplayReading CropDisplayParser.parse(List<String> lines, long seenAt)` — `null` when the lines are not a crop display.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/farm/CropDisplayParserTest.java`:

```java
package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class CropDisplayParserTest {

    /** The pumpkin display, exactly as it reads in-game at level 1. */
    @Test
    void reads_a_crop_that_can_still_be_levelled() {
        CropDisplayReading reading = CropDisplayParser.parse(List.of(
                "Тыква",
                "Уровень: 1/100",
                "Доход: $600/сек",
                "$1.8K/сек",
                "Прокачка: $150.82M"
        ), 1_000L);

        assertEquals("Тыква", reading.crop);
        assertEquals(1, reading.level);
        assertEquals(100, reading.maxLevel);
        assertEquals(600.0, reading.income);
        assertEquals(1_800.0, reading.nextIncome);
        assertEquals(150_820_000.0, reading.levelCost);
        assertEquals(1_000L, reading.seenAt);
        assertFalse(reading.maxed());
    }

    /**
     * The maxed wheat display carries neither the bare next-income line nor a price. "След. дроп:
     * 26 сек." sits where the next income would be and must not be mistaken for one.
     */
    @Test
    void reads_a_maxed_crop_without_inventing_a_purchase() {
        CropDisplayReading reading = CropDisplayParser.parse(List.of(
                "Пшеница",
                "Уровень: 100/100",
                "Доход: $287.85K/сек",
                "След. дроп: 26 сек."
        ), 2_000L);

        assertEquals("Пшеница", reading.crop);
        assertEquals(100, reading.level);
        assertEquals(287_850.0, reading.income);
        assertNull(reading.nextIncome);
        assertNull(reading.levelCost);
        assertTrue(reading.maxed());
    }

    @Test
    void finds_the_name_across_a_blank_line() {
        CropDisplayReading reading = CropDisplayParser.parse(List.of(
                "Морковь",
                "",
                "Уровень: 4/100",
                "Доход: $12K/сек"
        ), 3_000L);

        assertEquals("Морковь", reading.crop);
        assertEquals(4, reading.level);
    }

    @Test
    void rejects_anything_that_is_not_a_crop_display() {
        assertNull(CropDisplayParser.parse(List.of("ЛЕШИЙ", "ВРЕМЯ ДО СПАВНА: 00:08:21"), 0L));
        assertNull(CropDisplayParser.parse(List.of("Уровень: 1/100"), 0L));
        assertNull(CropDisplayParser.parse(List.of("Тыква", "Уровень: 1/100"), 0L));
        assertNull(CropDisplayParser.parse(List.of(), 0L));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*CropDisplayParserTest"`
Expected: compilation failure — `cannot find symbol: class CropDisplayReading`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/farm/CropDisplayReading.java`:

```java
package ru.smole.addon.feature.farm;

/**
 * One reading off a crop's own {@code text_display}: what it makes now, what it would make one
 * level higher, and what that level costs.
 *
 * <p>A plain class rather than a record because it is written to disk by Gson.
 */
public final class CropDisplayReading {

    public String crop;
    public int level;
    public int maxLevel;
    public double income;

    /** Income at the next level; null on a maxed crop, whose display omits the line. */
    public Double nextIncome;

    /** Price of the next level; null on a maxed crop. */
    public Double levelCost;

    public long seenAt;

    public CropDisplayReading() {
    }

    public CropDisplayReading(String crop, int level, int maxLevel, double income,
                              Double nextIncome, Double levelCost, long seenAt) {
        this.crop = crop;
        this.level = level;
        this.maxLevel = maxLevel;
        this.income = income;
        this.nextIncome = nextIncome;
        this.levelCost = levelCost;
        this.seenAt = seenAt;
    }

    /** True when there is no level left to buy — by the counter or by the missing lines. */
    public boolean maxed() {
        return level >= maxLevel || nextIncome == null || levelCost == null;
    }
}
```

Create `src/main/java/ru/smole/addon/feature/farm/CropDisplayParser.java`:

```java
package ru.smole.addon.feature.farm;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the lines of one crop's {@code text_display} into a reading.
 *
 * <p>Every crop is a single display entity, so all its lines arrive together and there is no
 * pairing to do — unlike the boss holograms, whose scanner this deliberately does not reuse.
 *
 * <p>Lines are matched by anchor, not by position: the mode prints a different number of them for a
 * maxed crop, and a display that has lost a line to a font glyph still parses.
 *
 * <p>The income of the next level is the one line with no label of its own — a bare "$1.8K/сек"
 * directly under the current income. It is recognised by its shape, which is why the pattern is
 * anchored at both ends: "След. дроп: 26 сек." sits in that same slot on a maxed crop.
 */
public final class CropDisplayParser {

    private static final Pattern LEVEL = Pattern.compile("(?iu)^Уровень\\s*:\\s*(\\d+)\\s*/\\s*(\\d+)$");
    private static final Pattern INCOME = Pattern.compile("(?iu)^Доход\\s*:\\s*(.+)$");
    private static final Pattern COST = Pattern.compile("(?iu)^Прокачка\\s*:\\s*(.+)$");
    private static final Pattern BARE_INCOME =
            Pattern.compile("(?iu)^\\$?\\s*[\\d.,]+\\s*[KMBTКМВТ]?\\s*/\\s*сек\\.?$");

    private CropDisplayParser() {
    }

    /** A reading, or null when these lines are not a crop display. */
    public static CropDisplayReading parse(List<String> lines, long seenAt) {
        if (lines == null || lines.isEmpty()) return null;

        List<String> trimmed = new ArrayList<>(lines.size());
        for (String line : lines) trimmed.add(line == null ? "" : line.trim());

        int levelLine = -1;
        int level = 0;
        int maxLevel = 0;

        for (int i = 0; i < trimmed.size(); i++) {
            Matcher matcher = LEVEL.matcher(trimmed.get(i));
            if (!matcher.matches()) continue;

            level = Integer.parseInt(matcher.group(1));
            maxLevel = Integer.parseInt(matcher.group(2));
            levelLine = i;
            break;
        }

        if (levelLine < 0) return null;

        String crop = nameAbove(trimmed, levelLine);
        if (crop == null) return null;

        Double income = null;
        Double nextIncome = null;

        for (int i = levelLine + 1; i < trimmed.size(); i++) {
            Matcher matcher = INCOME.matcher(trimmed.get(i));
            if (!matcher.matches()) continue;

            income = FarmNumbers.parse(matcher.group(1));

            if (i + 1 < trimmed.size() && BARE_INCOME.matcher(trimmed.get(i + 1)).matches()) {
                nextIncome = FarmNumbers.parse(trimmed.get(i + 1));
            }

            break;
        }

        if (income == null) return null;

        Double cost = null;
        for (String line : trimmed) {
            Matcher matcher = COST.matcher(line);
            if (!matcher.matches()) continue;

            cost = FarmNumbers.parse(matcher.group(1));
            break;
        }

        return new CropDisplayReading(crop, level, maxLevel, income, nextIncome, cost, seenAt);
    }

    /** The nearest non-empty line above the level, which is where the mode puts the crop name. */
    private static String nameAbove(List<String> lines, int levelLine) {
        for (int i = levelLine - 1; i >= 0; i--) {
            if (!lines.get(i).isEmpty()) return lines.get(i);
        }

        return null;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*CropDisplayParserTest"`
Expected: PASS, 4 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/farm/CropDisplayReading.java src/main/java/ru/smole/addon/feature/farm/CropDisplayParser.java src/test/java/ru/smole/addon/feature/farm/CropDisplayParserTest.java
git commit -m "feat(farm): read a crop's level, income and next-level price off its display"
```

---

### Task 3: MenuLoreParser

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/farm/CropMenuReading.java`
- Create: `src/main/java/ru/smole/addon/feature/farm/MenuLoreParser.java`
- Test: `src/test/java/ru/smole/addon/feature/farm/MenuLoreParserTest.java`

**Interfaces:**
- Consumes: `FarmNumbers.parse(String)`.
- Produces:
  - `CropMenuReading` — public fields `crop` (String), `level` (int), `maxLevel` (int), `tier` (int), `maxTier` (int), `bonus` (double, `0.30` for `+30%`), `income` (double), `nextBonus` (Double), `nextIncome` (Double), `upgradeCost` (Double), `requiredLevel` (Integer), `seenAt` (long); a no-arg constructor, the 12-argument constructor in that order, and `boolean maxed()`.
  - `static CropMenuReading MenuLoreParser.parse(String name, List<String> lore, long seenAt)` — `null` when the item is not a crop upgrade.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/farm/MenuLoreParserTest.java`:

```java
package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class MenuLoreParserTest {

    /** The pumpkin entry of "Прокачки · Обычный мир", exactly as its tooltip reads. */
    @Test
    void reads_the_pumpkin_entry() {
        CropMenuReading reading = MenuLoreParser.parse("Тыква", List.of(
                "Увеличивает доход культуры",
                "Культура » 1/100",
                "Бонус » +0%",
                "Доход » $600/сек",
                "Прокачка » 0/5",
                "След. бонус: +30%",
                "След. доход: $780/сек",
                "Нужен ур. культуры: 10 ✗",
                "Стоимость: $1B",
                "➤ Прокачать"
        ), 1_000L);

        assertEquals("Тыква", reading.crop);
        assertEquals(1, reading.level);
        assertEquals(100, reading.maxLevel);
        assertEquals(0, reading.tier);
        assertEquals(5, reading.maxTier);
        assertEquals(0.0, reading.bonus);
        assertEquals(600.0, reading.income);
        assertEquals(0.30, reading.nextBonus, 1e-9);
        assertEquals(780.0, reading.nextIncome);
        assertEquals(1_000_000_000.0, reading.upgradeCost);
        assertEquals(10, reading.requiredLevel);
        assertEquals(1_000L, reading.seenAt);
        assertFalse(reading.maxed());
    }

    @Test
    void reads_an_entry_whose_level_gate_is_already_met() {
        CropMenuReading reading = MenuLoreParser.parse("Пшеница", List.of(
                "Культура » 100/100",
                "Бонус » +30%",
                "Доход » $287.85K/сек",
                "Прокачка » 1/5",
                "След. бонус: +60%",
                "След. доход: $442.85K/сек",
                "Нужен ур. культуры: 20 ✓",
                "Стоимость: $4B"
        ), 2_000L);

        assertEquals(1, reading.tier);
        assertEquals(0.30, reading.bonus, 1e-9);
        assertEquals(20, reading.requiredLevel);
        assertEquals(4_000_000_000.0, reading.upgradeCost);
    }

    @Test
    void reads_a_maxed_tier_as_having_nothing_left_to_buy() {
        CropMenuReading reading = MenuLoreParser.parse("Картофель", List.of(
                "Культура » 60/100",
                "Бонус » +150%",
                "Доход » $50K/сек",
                "Прокачка » 5/5"
        ), 3_000L);

        assertEquals(5, reading.tier);
        assertEquals(5, reading.maxTier);
        assertEquals(1.50, reading.bonus, 1e-9);
        assertNull(reading.upgradeCost);
        assertNull(reading.requiredLevel);
        assertTrue(reading.maxed());
    }

    @Test
    void rejects_items_that_are_not_crop_upgrades() {
        assertNull(MenuLoreParser.parse("Закрыть", List.of("Возврат в предыдущее меню"), 0L));
        assertNull(MenuLoreParser.parse("", List.of("Культура » 1/100", "Доход » $600/сек", "Прокачка » 0/5"), 0L));
        assertNull(MenuLoreParser.parse("Тыква", List.of(), 0L));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*MenuLoreParserTest"`
Expected: compilation failure — `cannot find symbol: class CropMenuReading`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/farm/CropMenuReading.java`:

```java
package ru.smole.addon.feature.farm;

/**
 * One reading off a crop's entry in the "Прокачки" menu. The tier is a multiplier on the crop's
 * income — +30% a step, five steps, gated behind a crop level.
 *
 * <p>Bonuses are fractions here: the lore's "+30%" is 0.30.
 *
 * <p>A plain class rather than a record because it is written to disk by Gson.
 */
public final class CropMenuReading {

    public String crop;
    public int level;
    public int maxLevel;
    public int tier;
    public int maxTier;
    public double bonus;
    public double income;

    /** Bonus one tier up; null once the tier is maxed and the lore drops the line. */
    public Double nextBonus;

    /** Income one tier up as the lore states it; null once the tier is maxed. */
    public Double nextIncome;

    /** Price of the next tier; null once the tier is maxed. */
    public Double upgradeCost;

    /** Crop level the next tier is gated behind; null when the lore names none. */
    public Integer requiredLevel;

    public long seenAt;

    public CropMenuReading() {
    }

    public CropMenuReading(String crop, int level, int maxLevel, int tier, int maxTier,
                           double bonus, double income, Double nextBonus, Double nextIncome,
                           Double upgradeCost, Integer requiredLevel, long seenAt) {
        this.crop = crop;
        this.level = level;
        this.maxLevel = maxLevel;
        this.tier = tier;
        this.maxTier = maxTier;
        this.bonus = bonus;
        this.income = income;
        this.nextBonus = nextBonus;
        this.nextIncome = nextIncome;
        this.upgradeCost = upgradeCost;
        this.requiredLevel = requiredLevel;
        this.seenAt = seenAt;
    }

    public boolean maxed() {
        return tier >= maxTier || upgradeCost == null;
    }
}
```

Create `src/main/java/ru/smole/addon/feature/farm/MenuLoreParser.java`:

```java
package ru.smole.addon.feature.farm;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a "Прокачки" menu item into a reading.
 *
 * <p>The lore is key/value throughout, in two punctuations: "Ключ » значение" for what the crop is
 * now and "Ключ: значение" for what the purchase would do. Splitting on the first of either and
 * switching on the key beats a pattern per line — the keys are the schema, and a line with no
 * separator ("Увеличивает доход культуры", "➤ Прокачать") is simply not a field.
 *
 * <p>The key "Прокачка" means the tier here and the level price on the crop's display. They never
 * meet: the two sources have a parser each.
 */
public final class MenuLoreParser {

    private static final Pattern PAIR = Pattern.compile("^(\\d+)\\s*/\\s*(\\d+)$");
    private static final Pattern PERCENT = Pattern.compile("([+-]?\\d+(?:[.,]\\d+)?)\\s*%");
    private static final Pattern INTEGER = Pattern.compile("(\\d+)");

    private MenuLoreParser() {
    }

    /** A reading, or null when this item is not a crop upgrade. */
    public static CropMenuReading parse(String name, List<String> lore, long seenAt) {
        if (name == null || name.isBlank() || lore == null) return null;

        int level = -1;
        int maxLevel = -1;
        int tier = -1;
        int maxTier = -1;

        Double bonus = null;
        Double income = null;
        Double nextBonus = null;
        Double nextIncome = null;
        Double cost = null;
        Integer requiredLevel = null;

        for (String raw : lore) {
            if (raw == null) continue;

            String line = raw.trim();
            int separator = separatorIndex(line);
            if (separator < 0) continue;

            String key = line.substring(0, separator).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(separator + 1).trim();

            switch (key) {
                case "культура" -> {
                    int[] pair = pair(value);
                    if (pair != null) {
                        level = pair[0];
                        maxLevel = pair[1];
                    }
                }
                case "прокачка" -> {
                    int[] pair = pair(value);
                    if (pair != null) {
                        tier = pair[0];
                        maxTier = pair[1];
                    }
                }
                case "бонус" -> bonus = percent(value);
                case "доход" -> income = FarmNumbers.parse(value);
                case "след. бонус" -> nextBonus = percent(value);
                case "след. доход" -> nextIncome = FarmNumbers.parse(value);
                case "стоимость" -> cost = FarmNumbers.parse(value);
                case "нужен ур. культуры" -> requiredLevel = integer(value);
                default -> {
                }
            }
        }

        if (level < 0 || tier < 0 || income == null) return null;

        return new CropMenuReading(name.trim(), level, maxLevel, tier, maxTier,
                bonus == null ? 0.0 : bonus, income, nextBonus, nextIncome, cost, requiredLevel, seenAt);
    }

    /** The first of the two separators the lore uses, whichever comes first on the line. */
    private static int separatorIndex(String line) {
        int chevron = line.indexOf('»');
        int colon = line.indexOf(':');

        if (chevron < 0) return colon;
        if (colon < 0) return chevron;

        return Math.min(chevron, colon);
    }

    private static int[] pair(String value) {
        Matcher matcher = PAIR.matcher(value.trim());
        if (!matcher.matches()) return null;

        return new int[]{Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))};
    }

    /** "+30%" as 0.30. */
    private static Double percent(String value) {
        Matcher matcher = PERCENT.matcher(value);
        if (!matcher.find()) return null;

        try {
            return Double.parseDouble(matcher.group(1).replace(',', '.').replace("+", "")) / 100.0;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** "10 ✗" as 10 — the tick is decoration, the levels are compared here. */
    private static Integer integer(String value) {
        Matcher matcher = INTEGER.matcher(value);
        if (!matcher.find()) return null;

        try {
            return Integer.valueOf(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*MenuLoreParserTest"`
Expected: PASS, 4 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/farm/CropMenuReading.java src/main/java/ru/smole/addon/feature/farm/MenuLoreParser.java src/test/java/ru/smole/addon/feature/farm/MenuLoreParserTest.java
git commit -m "feat(farm): read a crop's tier, bonus and gate off the upgrades menu lore"
```

---

### Task 4: BalanceParser

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/farm/AccountReading.java`
- Create: `src/main/java/ru/smole/addon/feature/farm/BalanceParser.java`
- Test: `src/test/java/ru/smole/addon/feature/farm/BalanceParserTest.java`

**Interfaces:**
- Consumes: `FarmNumbers.parse(String)`.
- Produces:
  - `record AccountReading(Double balance, Double incomePerSecond, long seenAt)` — a record, never persisted.
  - `static AccountReading BalanceParser.parse(List<String> lines, long seenAt)` — `null` when neither field is found.

The mode draws the panel as a stack of boss bars. Whether a label and its number share one bar or sit on two consecutive ones cannot be told from a screenshot, so both layouts are read: a label with no number of its own takes the next line's.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/farm/BalanceParserTest.java`:

```java
package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

class BalanceParserTest {

    /** Label and number on one bar. */
    @Test
    void reads_a_single_line_panel() {
        AccountReading reading = BalanceParser.parse(List.of(
                "Баланс 5.09B",
                "Рейтинг #13",
                "Доходы 20.53M (6.62M)",
                "Трава 6836",
                "Производство 0 очков"
        ), 1_000L);

        assertEquals(5_090_000_000.0, reading.balance());
        assertEquals(20_530_000.0, reading.incomePerSecond());
        assertEquals(1_000L, reading.seenAt());
    }

    /** Label and number on two consecutive bars, which is how the panel is laid out on screen. */
    @Test
    void reads_a_panel_split_across_bars() {
        AccountReading reading = BalanceParser.parse(List.of(
                "Баланс",
                "5.09B",
                "Рейтинг",
                "#13",
                "Доходы",
                "20.53M (6.62M)"
        ), 2_000L);

        assertEquals(5_090_000_000.0, reading.balance());
        assertEquals(20_530_000.0, reading.incomePerSecond());
    }

    /** The bracketed figure is the same income without the boost; only the boosted one is used. */
    @Test
    void ignores_the_unboosted_income_in_brackets() {
        AccountReading reading = BalanceParser.parse(List.of("Доходы 20.53M (6.62M)"), 0L);

        assertEquals(20_530_000.0, reading.incomePerSecond());
        assertNull(reading.balance());
    }

    @Test
    void returns_null_when_the_panel_is_not_there() {
        assertNull(BalanceParser.parse(List.of("Дракон Края", "♥ 200/200"), 0L));
        assertNull(BalanceParser.parse(List.of(), 0L));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*BalanceParserTest"`
Expected: compilation failure — `cannot find symbol: class AccountReading`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/farm/AccountReading.java`:

```java
package ru.smole.addon.feature.farm;

/**
 * Balance and income per second off the boss bar panel. Either field may be null when the panel
 * was drawn only in part.
 *
 * <p>Never written to disk: money moves every second, and a balance restored from a file would be
 * wrong the moment it was read.
 */
public record AccountReading(Double balance, Double incomePerSecond, long seenAt) {
}
```

Create `src/main/java/ru/smole/addon/feature/farm/BalanceParser.java`:

```java
package ru.smole.addon.feature.farm;

import java.util.List;
import java.util.Locale;

/**
 * Reads the money panel out of the boss bar lines.
 *
 * <p>"Доходы" carries two figures — income per second with the boost, and without it in brackets.
 * Only the first is taken, which {@link FarmNumbers#parse} gives for free by stopping at the first
 * number it finds.
 *
 * <p>The panel is drawn with a resource pack, and a label and its figure may share one bar or sit
 * on two consecutive ones. Both are read: a label with no number of its own takes the next line's.
 */
public final class BalanceParser {

    private static final String BALANCE = "баланс";
    private static final String INCOME = "доходы";

    private BalanceParser() {
    }

    /** A reading, or null when the panel carries neither figure. */
    public static AccountReading parse(List<String> lines, long seenAt) {
        if (lines == null || lines.isEmpty()) return null;

        Double balance = null;
        Double income = null;

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line == null) continue;

            String lower = line.toLowerCase(Locale.ROOT);

            if (balance == null && lower.contains(BALANCE)) {
                balance = valueAt(lines, i, lower.indexOf(BALANCE) + BALANCE.length());
            } else if (income == null && lower.contains(INCOME)) {
                income = valueAt(lines, i, lower.indexOf(INCOME) + INCOME.length());
            }
        }

        return balance == null && income == null ? null : new AccountReading(balance, income, seenAt);
    }

    /** The number after the label, or — when the label stands alone — the one on the next line. */
    private static Double valueAt(List<String> lines, int index, int after) {
        Double own = FarmNumbers.parse(lines.get(index).substring(after));
        if (own != null) return own;

        return index + 1 < lines.size() ? FarmNumbers.parse(lines.get(index + 1)) : null;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*BalanceParserTest"`
Expected: PASS, 4 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/farm/AccountReading.java src/main/java/ru/smole/addon/feature/farm/BalanceParser.java src/test/java/ru/smole/addon/feature/farm/BalanceParserTest.java
git commit -m "feat(farm): read balance and income off the boss bar panel"
```

---

### Task 5: FarmStore

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/farm/CropState.java`
- Create: `src/main/java/ru/smole/addon/feature/farm/FarmStore.java`
- Test: `src/test/java/ru/smole/addon/feature/farm/FarmStoreTest.java`

**Interfaces:**
- Consumes: `CropDisplayReading`, `CropMenuReading`, `AccountReading`.
- Produces:
  - `CropState` — public fields `crop` (String), `display` (CropDisplayReading), `menu` (CropMenuReading); a no-arg constructor and a `CropState(String crop)` constructor.
  - `FarmStore` — `void putDisplay(CropDisplayReading)`, `void putMenu(CropMenuReading)`, `void putAccount(AccountReading)`, `AccountReading account()`, `List<CropState> snapshot()`, `List<String> incomeDivergence()`, `boolean isDirty()`, `void markSaved()`, `List<CropState> export()`, `void replaceAll(List<CropState>)`.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/farm/FarmStoreTest.java`:

```java
package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class FarmStoreTest {

    @Test
    void keeps_both_readings_of_one_crop_side_by_side() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putMenu(new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 1_000L));

        List<CropState> states = store.snapshot();

        assertEquals(1, states.size());
        assertEquals("Тыква", states.getFirst().crop);
        assertEquals(600.0, states.getFirst().display.income);
        assertEquals(5, states.getFirst().menu.maxTier);
    }

    @Test
    void the_newest_reading_of_a_kind_wins() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putDisplay(new CropDisplayReading("Тыква", 2, 100, 1_800, 4_000.0, 300_000_000.0, 2_000L));

        assertEquals(1, store.snapshot().size());
        assertEquals(2, store.snapshot().getFirst().display.level);
    }

    /**
     * A level's gain comes off the display and a tier's off the menu. If one of them counted the
     * boost and the other did not, every ranking mixing the two would be meaningless — so the
     * disagreement is surfaced rather than averaged away.
     */
    @Test
    void reports_crops_whose_two_sources_disagree_about_income() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putMenu(new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 900, 0.30, 1_170.0, 1e9, 10, 1_000L));

        assertEquals(List.of("Тыква"), store.incomeDivergence());
    }

    @Test
    void tolerates_rounding_between_the_two_sources() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putMenu(new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 602, 0.30, 780.0, 1e9, 10, 1_000L));

        assertTrue(store.incomeDivergence().isEmpty());
    }

    @Test
    void tracks_whether_there_is_anything_to_save() {
        FarmStore store = new FarmStore();
        assertFalse(store.isDirty());

        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        assertTrue(store.isDirty());

        store.markSaved();
        assertFalse(store.isDirty());
    }

    /** The balance is never written to disk, so reading one leaves nothing to save. */
    @Test
    void an_account_reading_does_not_make_the_store_dirty() {
        FarmStore store = new FarmStore();
        store.putAccount(new AccountReading(5.09e9, 20.53e6, 1_000L));

        assertFalse(store.isDirty());
        assertEquals(5.09e9, store.account().balance());
    }

    @Test
    void replaces_everything_on_load() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));

        CropState loaded = new CropState("Пшеница");
        loaded.display = new CropDisplayReading("Пшеница", 100, 100, 287_850, null, null, 500L);
        store.replaceAll(List.of(loaded));

        assertEquals(1, store.snapshot().size());
        assertEquals("Пшеница", store.snapshot().getFirst().crop);
        assertFalse(store.isDirty());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*FarmStoreTest"`
Expected: compilation failure — `cannot find symbol: class FarmStore`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/farm/CropState.java`:

```java
package ru.smole.addon.feature.farm;

/**
 * Everything known about one crop: its display reading, its menu reading, or only one of the two.
 * Each carries its own timestamp, because the crops are scattered and the menu is read only when
 * it is open, so the two halves are almost never the same age.
 *
 * <p>A plain class rather than a record because it is written to disk by Gson.
 */
public final class CropState {

    public String crop;
    public CropDisplayReading display;
    public CropMenuReading menu;

    public CropState() {
    }

    public CropState(String crop) {
        this.crop = crop;
    }
}
```

Create `src/main/java/ru/smole/addon/feature/farm/FarmStore.java`:

```java
package ru.smole.addon.feature.farm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What has been read so far, one entry per crop, plus the latest look at the money panel. */
public final class FarmStore {

    /**
     * Above this the two sources are not measuring the same thing. Chosen to sit below any
     * plausible boost multiplier and above the rounding the mode does in its own display.
     */
    private static final double DIVERGENCE_TOLERANCE = 0.01;

    private final Map<String, CropState> crops = new LinkedHashMap<>();

    private AccountReading account;
    private boolean dirty;

    public void putDisplay(CropDisplayReading reading) {
        if (reading == null || reading.crop == null || reading.crop.isBlank()) return;

        state(reading.crop).display = reading;
        dirty = true;
    }

    public void putMenu(CropMenuReading reading) {
        if (reading == null || reading.crop == null || reading.crop.isBlank()) return;

        state(reading.crop).menu = reading;
        dirty = true;
    }

    /** Not persisted, so it never makes the store dirty. */
    public void putAccount(AccountReading reading) {
        this.account = reading;
    }

    public AccountReading account() {
        return account;
    }

    public List<CropState> snapshot() {
        return List.copyOf(crops.values());
    }

    /**
     * Crops whose display and menu disagree about the current income by more than the tolerance.
     *
     * <p>A level's gain is read off the display and a tier's out of the menu. The two are only
     * comparable while both count income the same way; when they stop agreeing, every ranking that
     * mixes them is wrong, and that is worth saying out loud rather than averaging away.
     */
    public List<String> incomeDivergence() {
        List<String> diverging = new ArrayList<>();

        for (CropState state : crops.values()) {
            if (state.display == null || state.menu == null) continue;

            double fromDisplay = state.display.income;
            double fromMenu = state.menu.income;
            double scale = Math.max(Math.abs(fromDisplay), Math.abs(fromMenu));

            if (scale > 0 && Math.abs(fromDisplay - fromMenu) > DIVERGENCE_TOLERANCE * scale) {
                diverging.add(state.crop);
            }
        }

        return diverging;
    }

    public boolean isDirty() {
        return dirty;
    }

    public void markSaved() {
        dirty = false;
    }

    public List<CropState> export() {
        return new ArrayList<>(crops.values());
    }

    public void replaceAll(List<CropState> states) {
        crops.clear();

        if (states != null) {
            for (CropState state : states) {
                if (state == null || state.crop == null || state.crop.isBlank()) continue;
                crops.put(state.crop, state);
            }
        }

        dirty = false;
    }

    private CropState state(String crop) {
        return crops.computeIfAbsent(crop, CropState::new);
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*FarmStoreTest"`
Expected: PASS, 7 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/farm/CropState.java src/main/java/ru/smole/addon/feature/farm/FarmStore.java src/test/java/ru/smole/addon/feature/farm/FarmStoreTest.java
git commit -m "feat(farm): hold both readings per crop and flag sources that disagree"
```

---

### Task 6: Payback

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/farm/Purchase.java`
- Create: `src/main/java/ru/smole/addon/feature/farm/Payback.java`
- Test: `src/test/java/ru/smole/addon/feature/farm/PaybackTest.java`

**Interfaces:**
- Consumes: `CropState`, `AccountReading`.
- Produces:
  - `record Purchase(String crop, Purchase.Kind kind, String label, double cost, double gain, boolean locked, Integer requiredLevel, long seenAt)` with `enum Kind { LEVEL, TIER }` and `double paybackSeconds()`.
  - `static List<Purchase> Payback.rank(List<CropState> crops)` — every buyable candidate, sorted by payback ascending, locked ones included and flagged.
  - `static Double Payback.secondsUntilAffordable(double cost, AccountReading account)` — `0.0` when already affordable, `null` when unknown.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/farm/PaybackTest.java`:

```java
package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class PaybackTest {

    private static CropState pumpkin() {
        CropState state = new CropState("Тыква");
        state.display = new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L);
        state.menu = new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 1_000L);
        return state;
    }

    /**
     * The case the whole module exists to answer: a level costs $150.82M for $1200/s, a tier costs
     * $1B for $180/s, so the level pays back in a day and a half and the tier in two months.
     */
    @Test
    void ranks_the_level_ahead_of_the_tier_for_the_pumpkin() {
        List<Purchase> ranked = Payback.rank(List.of(pumpkin()));

        assertEquals(2, ranked.size());
        assertEquals(Purchase.Kind.LEVEL, ranked.get(0).kind());
        assertEquals(Purchase.Kind.TIER, ranked.get(1).kind());

        assertEquals(150_820_000.0, ranked.get(0).cost());
        assertEquals(1_200.0, ranked.get(0).gain());
        assertEquals(125_683.3, ranked.get(0).paybackSeconds(), 0.1);

        assertEquals(1e9, ranked.get(1).cost());
        assertEquals(180.0, ranked.get(1).gain(), 1e-9);
    }

    /** The gate is read against the crop level, not against the tick the lore happens to carry. */
    @Test
    void locks_a_tier_the_crop_level_does_not_reach() {
        Purchase tier = Payback.rank(List.of(pumpkin())).get(1);

        assertTrue(tier.locked());
        assertEquals(10, tier.requiredLevel());
    }

    @Test
    void unlocks_a_tier_once_the_crop_is_high_enough() {
        CropState state = pumpkin();
        state.display = new CropDisplayReading("Тыква", 12, 100, 50_000, 60_000.0, 2e9, 2_000L);

        Purchase tier = Payback.rank(List.of(state)).stream()
                .filter(purchase -> purchase.kind() == Purchase.Kind.TIER)
                .findFirst()
                .orElseThrow();

        assertFalse(tier.locked());
    }

    /**
     * The point of rebuilding the tier's gain from the bonus pair rather than subtracting the
     * lore's own figures: the lore is only refreshed when the menu is opened, while levelling at
     * the display moves the income the percentage applies to. The stale lore below would claim
     * $180/s; against a fresh income of $26K at +30% the tier is actually worth $6000/s.
     */
    @Test
    void rebuilds_a_stale_tier_gain_from_the_fresh_income() {
        CropState state = new CropState("Тыква");
        state.menu = new CropMenuReading("Тыква", 1, 100, 1, 5, 0.30, 780, 0.60, 960.0, 1e9, 10, 1_000L);
        state.display = new CropDisplayReading("Тыква", 40, 100, 26_000, 30_000.0, 5e9, 2_000L);

        Purchase tier = Payback.rank(List.of(state)).stream()
                .filter(purchase -> purchase.kind() == Purchase.Kind.TIER)
                .findFirst()
                .orElseThrow();

        assertEquals(6_000.0, tier.gain(), 1e-6);
    }

    /** With no display newer than the menu, the rebuild lands back on the lore's own figure. */
    @Test
    void uses_the_menus_own_income_when_nothing_newer_is_known() {
        CropState state = new CropState("Тыква");
        state.menu = new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 2_000L);
        state.display = new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L);

        Purchase tier = Payback.rank(List.of(state)).stream()
                .filter(purchase -> purchase.kind() == Purchase.Kind.TIER)
                .findFirst()
                .orElseThrow();

        assertEquals(180.0, tier.gain(), 1e-9);
    }

    /** A lore that states a price and a next income but no bonus pair still ranks. */
    @Test
    void falls_back_to_subtracting_the_lore_when_there_is_no_bonus_pair() {
        CropState state = new CropState("Морковь");
        state.menu = new CropMenuReading("Морковь", 30, 100, 2, 5, 0.60, 4_000, null, 4_900.0, 2e9, 20, 1_000L);
        state.display = new CropDisplayReading("Морковь", 30, 100, 4_000, 5_000.0, 1e8, 2_000L);

        Purchase tier = Payback.rank(List.of(state)).stream()
                .filter(purchase -> purchase.kind() == Purchase.Kind.TIER)
                .findFirst()
                .orElseThrow();

        assertEquals(900.0, tier.gain(), 1e-9);
    }

    @Test
    void offers_nothing_on_a_maxed_crop() {
        CropState state = new CropState("Пшеница");
        state.display = new CropDisplayReading("Пшеница", 100, 100, 287_850, null, null, 1_000L);
        state.menu = new CropMenuReading("Пшеница", 100, 100, 5, 5, 1.50, 287_850, null, null, null, null, 1_000L);

        assertTrue(Payback.rank(List.of(state)).isEmpty());
    }

    @Test
    void drops_a_purchase_that_buys_no_income() {
        CropState state = new CropState("Свёкла");
        state.display = new CropDisplayReading("Свёкла", 3, 100, 900, 900.0, 1e6, 1_000L);

        assertTrue(Payback.rank(List.of(state)).isEmpty());
    }

    @Test
    void says_how_long_until_a_purchase_is_affordable() {
        AccountReading account = new AccountReading(5.09e9, 20.53e6, 1_000L);

        assertEquals(0.0, Payback.secondsUntilAffordable(1e9, account));
        assertEquals(238.19, Payback.secondsUntilAffordable(9.98e9, account), 0.01);
        assertNull(Payback.secondsUntilAffordable(1e9, null));
        assertNull(Payback.secondsUntilAffordable(1e10, new AccountReading(5.09e9, null, 1_000L)));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*PaybackTest"`
Expected: compilation failure — `cannot find symbol: class Payback`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/farm/Purchase.java`:

```java
package ru.smole.addon.feature.farm;

/**
 * One thing that can be bought, with what it costs and what it earns.
 *
 * <p>{@code seenAt} is the age of the reading the price came from — the menu's for a tier, the
 * display's for a level — which is what decides whether the row is still worth believing.
 */
public record Purchase(String crop, Kind kind, String label, double cost, double gain,
                       boolean locked, Integer requiredLevel, long seenAt) {

    public enum Kind {
        /** A crop level, bought at the crop's own display. */
        LEVEL,
        /** A "прокачка" tier, bought from the upgrades menu. */
        TIER
    }

    public double paybackSeconds() {
        return gain <= 0 ? Double.POSITIVE_INFINITY : cost / gain;
    }
}
```

Create `src/main/java/ru/smole/addon/feature/farm/Payback.java`:

```java
package ru.smole.addon.feature.farm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Turns what has been read into a ranking: cheapest payback first, where payback is simply what a
 * purchase costs divided by the income it adds.
 *
 * <p>No growth curve is modelled anywhere. The mode states the income after the purchase itself —
 * the bare line under a display's income, and "След. доход" in the menu — so both gains are read
 * rather than extrapolated.
 */
public final class Payback {

    private Payback() {
    }

    /** Every purchase currently on offer, cheapest payback first. Locked ones are kept and flagged. */
    public static List<Purchase> rank(List<CropState> crops) {
        List<Purchase> purchases = new ArrayList<>();

        if (crops != null) {
            for (CropState state : crops) {
                if (state == null) continue;

                addLevel(purchases, state);
                addTier(purchases, state);
            }
        }

        purchases.sort(Comparator.comparingDouble(Purchase::paybackSeconds));
        return purchases;
    }

    private static void addLevel(List<Purchase> purchases, CropState state) {
        CropDisplayReading display = state.display;
        if (display == null || display.maxed()) return;

        double gain = display.nextIncome - display.income;
        if (gain <= 0 || display.levelCost <= 0) return;

        purchases.add(new Purchase(state.crop, Purchase.Kind.LEVEL,
                "ур." + display.level + "→" + (display.level + 1),
                display.levelCost, gain, false, null, display.seenAt));
    }

    private static void addTier(List<Purchase> purchases, CropState state) {
        CropMenuReading menu = state.menu;
        if (menu == null || menu.maxed()) return;

        CropDisplayReading display = state.display;

        // Income and level must come from one snapshot: pairing a fresh income with a stale level
        // would read a crop that has just been levelled as locked against its own new income.
        boolean displayIsNewer = display != null && display.seenAt > menu.seenAt;
        double income = displayIsNewer ? display.income : menu.income;
        int level = displayIsNewer ? display.level : menu.level;

        Double gain = gain(menu, income);
        if (gain == null || gain <= 0 || menu.upgradeCost <= 0) return;

        boolean locked = menu.requiredLevel != null && level < menu.requiredLevel;

        purchases.add(new Purchase(state.crop, Purchase.Kind.TIER,
                "прок." + menu.tier + "→" + (menu.tier + 1) + "/" + menu.maxTier,
                menu.upgradeCost, gain, locked, menu.requiredLevel, menu.seenAt));
    }

    /**
     * A tier is worth a flat share of the crop's un-bonused base, so the gain is rebuilt from the
     * bonus pair and the freshest income known rather than subtracted out of the lore. The lore is
     * only refreshed when the menu is opened, while levelling at the display moves the income the
     * percentage applies to — a tier that is worth $180/s at level 1 is worth $6000/s at $26K/s
     * of income, and the untouched lore would still say $180.
     */
    private static Double gain(CropMenuReading menu, double income) {
        if (menu.nextBonus != null) return income / (1 + menu.bonus) * (menu.nextBonus - menu.bonus);
        if (menu.nextIncome != null) return menu.nextIncome - menu.income;

        return null;
    }

    /**
     * Seconds until the balance covers the cost — zero when it already does, null when the panel
     * has not been read or is not earning.
     */
    public static Double secondsUntilAffordable(double cost, AccountReading account) {
        if (account == null || account.balance() == null) return null;
        if (account.balance() >= cost) return 0.0;

        Double income = account.incomePerSecond();
        if (income == null || income <= 0) return null;

        return (cost - account.balance()) / income;
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*PaybackTest"`
Expected: PASS, 9 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/farm/Purchase.java src/main/java/ru/smole/addon/feature/farm/Payback.java src/test/java/ru/smole/addon/feature/farm/PaybackTest.java
git commit -m "feat(farm): rank levels against tiers by payback time"
```

---

### Task 7: FarmStorage

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/farm/FarmStorage.java`
- Test: `src/test/java/ru/smole/addon/feature/farm/FarmStorageTest.java`

**Interfaces:**
- Consumes: `FarmStore`, `CropState`.
- Produces: `static File FarmStorage.defaultFile()`, `static void load(FarmStore, File)`, `static void save(FarmStore, File)`.

This mirrors `BossTimerStorage` with one deliberate difference: it takes its own logger rather than `SmoleAddon.LOG`, so that a round-trip can be tested in a plain JVM. `defaultFile()` is the only method that touches `MeteorClient`, and the test does not call it.

- [ ] **Step 1: Write the failing test**

Create `src/test/java/ru/smole/addon/feature/farm/FarmStorageTest.java`:

```java
package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FarmStorageTest {

    @TempDir
    Path directory;

    @Test
    void survives_a_round_trip() throws Exception {
        File file = directory.resolve("farm.json").toFile();

        FarmStore saved = new FarmStore();
        saved.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        saved.putMenu(new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 1_000L));
        saved.putDisplay(new CropDisplayReading("Пшеница", 100, 100, 287_850, null, null, 2_000L));

        FarmStorage.save(saved, file);
        assertFalse(saved.isDirty());
        assertTrue(Files.size(file.toPath()) > 0);

        FarmStore loaded = new FarmStore();
        FarmStorage.load(loaded, file);

        assertEquals(2, loaded.snapshot().size());

        CropState pumpkin = loaded.snapshot().getFirst();
        assertEquals("Тыква", pumpkin.crop);
        assertEquals(150_820_000.0, pumpkin.display.levelCost);
        assertEquals(10, pumpkin.menu.requiredLevel);

        CropState wheat = loaded.snapshot().get(1);
        assertNull(wheat.display.nextIncome);
        assertNull(wheat.menu);
    }

    @Test
    void a_missing_file_leaves_the_store_alone() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));

        FarmStorage.load(store, directory.resolve("nothing-here.json").toFile());

        assertEquals(1, store.snapshot().size());
    }

    @Test
    void a_corrupt_file_does_not_throw() throws Exception {
        File file = directory.resolve("farm.json").toFile();
        Files.writeString(file.toPath(), "{ this is not json");

        FarmStore store = new FarmStore();
        FarmStorage.load(store, file);

        assertTrue(store.snapshot().isEmpty());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew test --tests "*FarmStorageTest"`
Expected: compilation failure — `cannot find symbol: class FarmStorage`.

- [ ] **Step 3: Write minimal implementation**

Create `src/main/java/ru/smole/addon/feature/farm/FarmStorage.java`:

```java
package ru.smole.addon.feature.farm;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import meteordevelopment.meteorclient.MeteorClient;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Reads and writes what has been seen of each crop, so a ranking survives a relog. The crops are
 * scattered across the map and no single scan reaches them all, so a store that died with the
 * session would never hold a complete list.
 *
 * <p>The balance is deliberately not written: it moves every second, and one restored from a file
 * would be wrong the moment it was read.
 *
 * <p>Logs through its own logger rather than {@code SmoleAddon.LOG}: that class's initialiser
 * builds an {@code ItemStack}, which needs a game bootstrap and would put this file out of reach
 * of a unit test.
 */
public final class FarmStorage {

    private static final Logger LOG = LogManager.getLogger(FarmStorage.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type STATE_LIST = new TypeToken<List<CropState>>() {
    }.getType();

    private FarmStorage() {
    }

    public static File defaultFile() {
        return new File(new File(MeteorClient.FOLDER, "smole"), "farm.json");
    }

    public static void load(FarmStore store, File file) {
        if (file == null || !file.isFile()) return;

        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            List<CropState> states = GSON.fromJson(reader, STATE_LIST);
            store.replaceAll(states);
        } catch (IOException | JsonParseException e) {
            LOG.warn("Failed to load farm state from {}", file, e);
        }
    }

    public static void save(FarmStore store, File file) {
        if (file == null) return;

        try {
            File parent = file.getParentFile();
            if (parent != null) Files.createDirectories(parent.toPath());

            try (Writer writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
                GSON.toJson(store.export(), STATE_LIST, writer);
            }

            store.markSaved();
        } catch (IOException e) {
            LOG.warn("Failed to save farm state to {}", file, e);
        }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew test --tests "*FarmStorageTest"`
Expected: PASS, 3 tests.

If `a_corrupt_file_does_not_throw` fails with a `JsonSyntaxException` escaping, widen the catch — `JsonParseException` is the supertype and is what the plan specifies; `BossTimerStorage` catches the narrower `JsonSyntaxException` and would let a malformed-token failure through.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/farm/FarmStorage.java src/test/java/ru/smole/addon/feature/farm/FarmStorageTest.java
git commit -m "feat(farm): persist crop readings across a relog"
```

---

### Task 8: The Farm module

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/farm/Farm.java`
- Modify: `src/main/java/ru/smole/addon/SmoleAddon.java` — add the import and one `Modules.get().add(...)` line

**Interfaces:**
- Consumes: every type from Tasks 1-7, `ru.smole.addon.event.inventory.InventoryOpenEvent`, `ru.smole.addon.feature.boss.BossText.clean(String)`, `ru.smole.addon.util.TextUtil.uncolored(String)`, `ru.smole.addon.mixin.hud.BossBarHudAccessor`.
- Produces:
  - `static Farm Farm.get()` — the registered instance.
  - `FarmStore store()`
  - `long staleAfterMs()` — the HUD's cut-off for dimming a row.

There is no unit test for this task: it is the layer that touches `mc.level`, the container menu and the boss bar overlay, none of which exist outside a running client. Verification is a clean `./gradlew build`, and the module's own `debug` setting is the in-game readout.

- [ ] **Step 1: Write the module**

Create `src/main/java/ru/smole/addon/feature/farm/Farm.java`:

```java
package ru.smole.addon.feature.farm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.LerpingBossEvent;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;
import ru.smole.addon.feature.boss.BossText;
import ru.smole.addon.mixin.hud.BossBarHudAccessor;
import ru.smole.addon.util.TextUtil;

/**
 * Reads the FARM mode's crop displays, its upgrades menu and its money panel, and hands the result
 * to {@link FarmHud}, which ranks every purchase by how long it takes to pay for itself.
 *
 * <p>It buys nothing. Both purchases are made by hand; this only says which one is worth making.
 */
public class Farm extends Module {

    private static final long SAVE_INTERVAL_MS = 30_000L;
    private static final long DEBUG_DUMP_INTERVAL_MS = 5_000L;
    private static final int DEBUG_DUMP_LINES = 5;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> scanInterval = sgGeneral.add(new IntSetting.Builder()
            .name("scan-interval")
            .description("How often to read nearby crop displays, in ticks.")
            .defaultValue(10)
            .min(1)
            .sliderRange(1, 40)
            .build()
    );

    private final Setting<Double> scanRadius = sgGeneral.add(new DoubleSetting.Builder()
            .name("scan-radius")
            .description("Only crop displays within this many blocks are read.")
            .defaultValue(64)
            .min(8)
            .sliderRange(8, 128)
            .build()
    );

    private final Setting<String> menuTitle = sgGeneral.add(new StringSetting.Builder()
            .name("menu-title")
            .description("Inventories whose title contains this are read as the upgrades menu.")
            .defaultValue("Прокачки")
            .build()
    );

    private final Setting<String> serverFilter = sgGeneral.add(new StringSetting.Builder()
            .name("server-filter")
            .description("Only read while the server address or name contains this. Empty means any server.")
            .defaultValue("")
            .build()
    );

    private final Setting<Integer> staleAfter = sgGeneral.add(new IntSetting.Builder()
            .name("stale-after")
            .description("Minutes after which a reading is shown as stale. The crops are scattered, so a row can be much older than the one above it.")
            .defaultValue(10)
            .min(1)
            .sliderRange(1, 120)
            .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
            .name("debug")
            .description("Logs unreadable displays and lore, and any crop whose display and menu disagree about income. Use it when the mode rewords something.")
            .defaultValue(false)
            .build()
    );

    private final FarmStore store = new FarmStore();
    private final List<String> lineBuffer = new ArrayList<>();

    private int watchedContainerId = -1;
    private int tickCounter;
    private long lastSave;
    private long lastDebugDump;
    private boolean loaded;

    public Farm() {
        super(SmoleAddon.CATEGORY, "farm", "Ranks FARM crop levels and menu upgrades by payback time.");
    }

    public static Farm get() {
        return Modules.get().get(Farm.class);
    }

    public FarmStore store() {
        return store;
    }

    public long staleAfterMs() {
        return staleAfter.get() * 60_000L;
    }

    @Override
    public void onActivate() {
        if (!loaded) {
            FarmStorage.load(store, FarmStorage.defaultFile());
            loaded = true;
        }

        watchedContainerId = -1;
        tickCounter = 0;
    }

    @Override
    public void onDeactivate() {
        if (store.isDirty()) FarmStorage.save(store, FarmStorage.defaultFile());
    }

    /**
     * The event fires from the head of {@code handleOpenScreen}, before the contents packet lands,
     * so it only arms the read — the slots themselves are picked up on the following ticks.
     */
    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        if (!serverMatches()) return;

        String title = TextUtil.uncolored(event.getTitle().getString());
        if (!title.contains(menuTitle.get())) return;

        watchedContainerId = event.getSyncId();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null || !serverMatches()) return;

        long now = System.currentTimeMillis();

        readMenu(now);
        readBossBar(now);

        if (++tickCounter >= scanInterval.get()) {
            tickCounter = 0;
            scanDisplays(now);
            reportDivergence();
        }

        if (store.isDirty() && now - lastSave >= SAVE_INTERVAL_MS) {
            FarmStorage.save(store, FarmStorage.defaultFile());
            lastSave = now;
        }
    }

    private void scanDisplays(long now) {
        double radius = scanRadius.get();
        double radiusSq = radius * radius;

        int unmatched = 0;
        lineBuffer.clear();

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof Display.TextDisplay display)) continue;
            if (entity.distanceToSqr(mc.player) > radiusSq) continue;

            Display.TextDisplay.TextRenderState state = display.textRenderState();
            if (state == null || state.text() == null) continue;

            List<String> lines = clean(state.text().getString().split("\n"));
            if (lines.isEmpty()) continue;

            CropDisplayReading reading = CropDisplayParser.parse(lines, now);
            if (reading != null) {
                store.putDisplay(reading);
                continue;
            }

            if (unmatched++ < DEBUG_DUMP_LINES) lineBuffer.add(String.join(" | ", lines));
        }

        if (unmatched > 0) dumpUnmatched(now, unmatched);
    }

    /**
     * Re-read every tick while the menu is open rather than once: the contents arrive after the
     * open packet, and the lore changes again the moment something is bought.
     */
    private void readMenu(long now) {
        if (watchedContainerId < 0) return;

        AbstractContainerMenu menu = mc.player.containerMenu;
        if (menu == null || menu.containerId != watchedContainerId) {
            watchedContainerId = -1;
            return;
        }

        for (Slot slot : menu.slots) {
            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) continue;

            ItemLore lore = stack.get(DataComponents.LORE);
            if (lore == null || lore.lines().isEmpty()) continue;

            List<String> lines = new ArrayList<>(lore.lines().size());
            for (Component line : lore.lines()) lines.add(BossText.clean(line.getString()));

            String name = BossText.clean(stack.getHoverName().getString());
            store.putMenu(MenuLoreParser.parse(name, lines, now));
        }
    }

    private void readBossBar(long now) {
        if (mc.gui == null || mc.gui.hud == null) return;

        // 26.2 hangs the overlay off Gui.hud, not off Gui itself: Gui has no boss member at all.
        BossHealthOverlay overlay = mc.gui.hud.getBossOverlay();
        if (!(overlay instanceof BossBarHudAccessor accessor)) return;

        List<String> lines = new ArrayList<>();
        for (LerpingBossEvent bar : accessor.getBossBars().values()) {
            if (bar == null || bar.getName() == null) continue;
            lines.add(BossText.clean(bar.getName().getString()));
        }

        if (lines.isEmpty()) return;

        AccountReading reading = BalanceParser.parse(lines, now);
        if (reading != null) store.putAccount(reading);
    }

    /**
     * A level's gain comes off the display and a tier's out of the menu, so the two are only
     * comparable while both count income the same way. This is the alarm for when they stop.
     */
    private void reportDivergence() {
        if (!debug.get()) return;

        for (String crop : store.incomeDivergence()) {
            SmoleAddon.LOG.info("[Farm] {}: display and menu disagree about income", crop);
        }
    }

    private void dumpUnmatched(long now, int count) {
        if (!debug.get() || now - lastDebugDump < DEBUG_DUMP_INTERVAL_MS) return;

        lastDebugDump = now;
        SmoleAddon.LOG.info("[Farm] {} nearby displays did not parse as crops, sample:", count);

        for (String sample : lineBuffer) SmoleAddon.LOG.info("[Farm]   \"{}\"", sample);
    }

    private static List<String> clean(String[] raw) {
        List<String> lines = new ArrayList<>(raw.length);
        for (String line : raw) lines.add(BossText.clean(line));

        return lines;
    }

    private boolean serverMatches() {
        String filter = serverFilter.get().trim().toLowerCase(Locale.ROOT);
        if (filter.isEmpty()) return true;

        ServerData server = mc.getCurrentServer();
        if (server == null) return false;

        String address = server.ip == null ? "" : server.ip.toLowerCase(Locale.ROOT);
        String name = server.name == null ? "" : server.name.toLowerCase(Locale.ROOT);

        return address.contains(filter) || name.contains(filter);
    }
}
```

- [ ] **Step 2: Register the module**

In `src/main/java/ru/smole/addon/SmoleAddon.java`, add next to the other feature imports:

```java
import ru.smole.addon.feature.farm.Farm;
```

and in `onInitialize()`, after `Modules.get().add(new BossTimer());`:

```java
        Modules.get().add(new Farm());
```

- [ ] **Step 3: Build**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL, all existing tests still passing.

Every game-side name in this task was read out of `~/.gradle/caches/fabric-loom/26.2/minecraft-merged.jar` rather than recalled, and the three that are easy to get wrong are worth restating:

- `mc.gui` is a `net.minecraft.client.gui.Gui`, which carries **no** boss member. The overlay hangs off its public final `hud` field: `mc.gui.hud.getBossOverlay()`.
- `LerpingBossEvent extends net.minecraft.world.BossEvent`, which is where `getName()` comes from.
- `hud.BossBarHudAccessor` is already listed in `src/main/resources/smole-addon.json`, so its `@Accessor("events")` applies and the `instanceof` succeeds. Nothing to register.

If a name still does not resolve, read it out of the jar the same way — never guess. A wrong javac name is a compile error, which is the cheap failure; a wrong `@Accessor` string compiles and only throws at world join.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/farm/Farm.java src/main/java/ru/smole/addon/SmoleAddon.java
git commit -m "feat(farm): the module that reads displays, menu lore and the money panel"
```

---

### Task 9: The HUD element

**Files:**
- Create: `src/main/java/ru/smole/addon/feature/farm/FarmHud.java`
- Modify: `src/main/java/ru/smole/addon/SmoleAddon.java` — add the import and one `Hud.get().register(...)` line

**Interfaces:**
- Consumes: `Farm.get()`, `Farm.store()`, `Farm.staleAfterMs()`, `Payback.rank(...)`, `Payback.secondsUntilAffordable(...)`, `FarmNumbers.formatMoney/formatCompact/formatDuration`.
- Produces: `public static final HudElementInfo<FarmHud> FarmHud.INFO`.

Two columns, as `BossTimerHud` draws them — name left, everything else right — because a third column would need column-width bookkeeping the element does not otherwise have:

```
FARM
Баланс $5.09B                  $20.53M/с
1. Тыква ур.1→2         $150.82M · 35ч · ✓
2. Картофель ур.7→8      $2.10B · 58ч · ~1ч
3. Пшеница прок.3/5        $1B · 112ч · ✓
✗ Тыква прок.0→1/5             нужен ур. 10
```

- [ ] **Step 1: Write the HUD element**

Create `src/main/java/ru/smole/addon/feature/farm/FarmHud.java`:

```java
package ru.smole.addon.feature.farm;

import java.util.ArrayList;
import java.util.List;

import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.hud.Hud;
import meteordevelopment.meteorclient.systems.hud.HudElement;
import meteordevelopment.meteorclient.systems.hud.HudElementInfo;
import meteordevelopment.meteorclient.systems.hud.HudRenderer;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import ru.smole.addon.SmoleAddon;

/** Draws the purchase ranking {@link Farm} collects, shortest payback first. */
public class FarmHud extends HudElement {

    public static final HudElementInfo<FarmHud> INFO = new HudElementInfo<>(
            SmoleAddon.HUD_GROUP, "farm", "Ranks FARM purchases by payback time.", FarmHud::new);

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgColors = settings.createGroup("Colors");
    private final SettingGroup sgScale = settings.createGroup("Scale");
    private final SettingGroup sgBackground = settings.createGroup("Background");

    private final Setting<String> title = sgGeneral.add(new StringSetting.Builder()
            .name("title")
            .description("Header above the list. Empty hides it.")
            .defaultValue("FARM")
            .build()
    );

    private final Setting<Integer> maxRows = sgGeneral.add(new IntSetting.Builder()
            .name("max-rows")
            .description("How many buyable purchases to list.")
            .defaultValue(5)
            .min(1)
            .sliderRange(1, 20)
            .build()
    );

    private final Setting<Integer> maxLockedRows = sgGeneral.add(new IntSetting.Builder()
            .name("max-locked-rows")
            .description("How many locked upgrades to list below. They are a hint about what levelling would open up, so a long list of them crowds out what can actually be bought.")
            .defaultValue(3)
            .min(0)
            .sliderRange(0, 10)
            .build()
    );

    private final Setting<Boolean> showAccount = sgGeneral.add(new BoolSetting.Builder()
            .name("show-account")
            .description("Shows the balance and income line above the list.")
            .defaultValue(true)
            .build()
    );

    private final Setting<Integer> columnGap = sgGeneral.add(new IntSetting.Builder()
            .name("column-gap")
            .description("Space between the two columns, in pixels.")
            .defaultValue(8)
            .min(0)
            .sliderRange(0, 40)
            .build()
    );

    private final Setting<Boolean> shadow = sgGeneral.add(new BoolSetting.Builder()
            .name("shadow")
            .description("Renders shadow behind text.")
            .defaultValue(true)
            .build()
    );

    private final Setting<SettingColor> titleColor = sgColors.add(new ColorSetting.Builder()
            .name("title-color")
            .description("Color of the header and the account line.")
            .defaultValue(new SettingColor(255, 255, 255))
            .build()
    );

    private final Setting<SettingColor> nameColor = sgColors.add(new ColorSetting.Builder()
            .name("name-color")
            .description("Color of the purchase.")
            .defaultValue(new SettingColor(255, 255, 255))
            .build()
    );

    private final Setting<SettingColor> affordableColor = sgColors.add(new ColorSetting.Builder()
            .name("affordable-color")
            .description("Color of a purchase the balance already covers.")
            .defaultValue(new SettingColor(85, 255, 85))
            .build()
    );

    private final Setting<SettingColor> waitingColor = sgColors.add(new ColorSetting.Builder()
            .name("waiting-color")
            .description("Color of a purchase that still has to be saved up for.")
            .defaultValue(new SettingColor(255, 255, 85))
            .build()
    );

    private final Setting<SettingColor> lockedColor = sgColors.add(new ColorSetting.Builder()
            .name("locked-color")
            .description("Color of an upgrade the crop level does not reach.")
            .defaultValue(new SettingColor(160, 160, 160))
            .build()
    );

    private final Setting<SettingColor> staleColor = sgColors.add(new ColorSetting.Builder()
            .name("stale-color")
            .description("Color of a row read longer ago than the module's stale-after. The crops are scattered, so a row can be much older than the one above it and still be the newest thing known about that crop.")
            .defaultValue(new SettingColor(120, 120, 120))
            .build()
    );

    private final Setting<Boolean> customScale = sgScale.add(new BoolSetting.Builder()
            .name("custom-scale")
            .description("Uses a scale of its own.")
            .defaultValue(false)
            .build()
    );

    private final Setting<Double> scale = sgScale.add(new DoubleSetting.Builder()
            .name("scale")
            .description("Scale of the text.")
            .defaultValue(1)
            .min(0.5)
            .sliderRange(0.5, 3)
            .visible(customScale::get)
            .build()
    );

    private final Setting<Boolean> background = sgBackground.add(new BoolSetting.Builder()
            .name("background")
            .description("Displays background.")
            .defaultValue(false)
            .build()
    );

    private final Setting<SettingColor> backgroundColor = sgBackground.add(new ColorSetting.Builder()
            .name("background-color")
            .description("Color used for the background.")
            .visible(background::get)
            .defaultValue(new SettingColor(25, 25, 25, 50))
            .build()
    );

    private final List<Row> rows = new ArrayList<>();

    private double nameWidth;
    private double valueWidth;

    public FarmHud() {
        super(INFO);
    }

    @Override
    public void tick(HudRenderer renderer) {
        rows.clear();
        nameWidth = 0;
        valueWidth = 0;

        collectRows();

        if (rows.isEmpty() && isInEditor()) {
            rows.add(new Row("1. Тыква ур.1→2", "$150.82M · 35ч · ✓", affordableColor.get()));
            rows.add(new Row("✗ Тыква прок.0→1/5", "нужен ур. 10", lockedColor.get()));
        }

        double height = 0;

        if (hasTitle()) {
            nameWidth = renderer.textWidth(title.get(), shadow.get(), getScale());
            height += renderer.textHeight(shadow.get(), getScale());
        }

        for (Row row : rows) {
            nameWidth = Math.max(nameWidth, renderer.textWidth(row.name(), shadow.get(), getScale()));
            valueWidth = Math.max(valueWidth, renderer.textWidth(row.value(), shadow.get(), getScale()));
            height += renderer.textHeight(shadow.get(), getScale());
        }

        setSize(nameWidth + (valueWidth > 0 ? columnGap.get() + valueWidth : 0), height);
    }

    @Override
    public void render(HudRenderer renderer) {
        if (background.get()) renderer.quad(x, y, getWidth(), getHeight(), backgroundColor.get());

        double rowY = y;
        double lineHeight = renderer.textHeight(shadow.get(), getScale());

        if (hasTitle()) {
            renderer.text(title.get(), x, rowY, titleColor.get(), shadow.get(), getScale());
            rowY += lineHeight;
        }

        for (Row row : rows) {
            renderer.text(row.name(), x, rowY, row.color(), shadow.get(), getScale());

            double valueX = x + getWidth() - renderer.textWidth(row.value(), shadow.get(), getScale());
            renderer.text(row.value(), valueX, rowY, row.color(), shadow.get(), getScale());

            rowY += lineHeight;
        }
    }

    private void collectRows() {
        Farm module = Farm.get();
        if (module == null || !module.isActive()) return;

        FarmStore store = module.store();
        AccountReading account = store.account();
        long now = System.currentTimeMillis();
        long staleAfter = module.staleAfterMs();

        if (showAccount.get() && account != null) {
            String balance = account.balance() == null ? "—" : FarmNumbers.formatMoney(account.balance());
            String income = account.incomePerSecond() == null
                    ? "" : FarmNumbers.formatMoney(account.incomePerSecond()) + "/с";

            rows.add(new Row("Баланс " + balance, income, titleColor.get()));
        }

        int shown = 0;
        int locked = 0;
        List<Purchase> ranked = Payback.rank(store.snapshot());

        for (Purchase purchase : ranked) {
            if (purchase.locked()) continue;
            if (shown >= maxRows.get()) break;

            shown++;
            boolean stale = now - purchase.seenAt() > staleAfter;

            rows.add(new Row(
                    shown + ". " + purchase.crop() + " " + purchase.label(),
                    value(purchase, account, now, staleAfter),
                    stale ? staleColor.get() : color(purchase, account)));
        }

        for (Purchase purchase : ranked) {
            if (!purchase.locked()) continue;
            if (locked >= maxLockedRows.get()) break;

            locked++;
            rows.add(new Row(
                    "✗ " + purchase.crop() + " " + purchase.label(),
                    purchase.requiredLevel() == null ? "заблокировано" : "нужен ур. " + purchase.requiredLevel(),
                    lockedColor.get()));
        }
    }

    /** Price, payback, when it can be afforded, and the reading's age once it has gone stale. */
    private String value(Purchase purchase, AccountReading account, long now, long staleAfter) {
        StringBuilder text = new StringBuilder()
                .append(FarmNumbers.formatMoney(purchase.cost()))
                .append(" · ")
                .append(FarmNumbers.formatDuration(purchase.paybackSeconds()));

        // A dash rather than nothing: an unknown balance and an affordable price must not look
        // the same, or the absence of the money panel reads as "you can buy this".
        Double wait = Payback.secondsUntilAffordable(purchase.cost(), account);
        text.append(" · ").append(wait == null ? "—" : wait <= 0 ? "✓" : "~" + FarmNumbers.formatDuration(wait));

        long age = now - purchase.seenAt();
        if (age > staleAfter) text.append(" · ").append(FarmNumbers.formatDuration(age / 1000.0));

        return text.toString();
    }

    private Color color(Purchase purchase, AccountReading account) {
        Double wait = Payback.secondsUntilAffordable(purchase.cost(), account);

        if (wait == null) return nameColor.get();
        return wait <= 0 ? affordableColor.get() : waitingColor.get();
    }

    private boolean hasTitle() {
        return !title.get().isBlank();
    }

    private double getScale() {
        return customScale.get() ? scale.get() : Hud.get().getTextScale();
    }

    private record Row(String name, String value, Color color) {
    }
}
```

- [ ] **Step 2: Register the HUD element**

In `src/main/java/ru/smole/addon/SmoleAddon.java`, add the import:

```java
import ru.smole.addon.feature.farm.FarmHud;
```

and in `onRegisterCategories()`, after `Hud.get().register(BossTimerHud.INFO);`:

```java
        Hud.get().register(FarmHud.INFO);
```

- [ ] **Step 3: Build**

Run: `./gradlew build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add src/main/java/ru/smole/addon/feature/farm/FarmHud.java src/main/java/ru/smole/addon/SmoleAddon.java
git commit -m "feat(farm): draw the purchase ranking"
```

---

## Verifying it in the game

The unit tests pin the arithmetic; only the client can confirm the readings come out of the world at all. After Task 9:

1. `./gradlew build`, ship `build/libs/smole-1.2.0+mc26.2.jar` — never over a running client.
2. Join the FARM mode, enable the `farm` module and the `farm` HUD element, and turn `debug` on.
3. Stand by a crop. Its row should appear within `scan-interval` ticks. If it does not, the log's `did not parse as crops` dump names what the display actually said.
4. Open `Прокачки`. Every crop in it should gain a tier row or a locked row.
5. Confirm the account line matches the panel. If `Баланс` reads `—`, the panel's labels and figures are on bars this parser paired wrongly — the dump is the evidence.
6. Watch for `display and menu disagree about income`. One such line invalidates the ranking, and the spec's boost assumption has to be revisited rather than patched.
