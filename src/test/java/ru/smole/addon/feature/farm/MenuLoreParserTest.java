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

    /**
     * A "Бонус »" value that fails to parse must discard the whole reading, never fall back to
     * 0.0 — {@code bonus} is load-bearing downstream ({@code base = income / (1 + bonus)}) and a
     * fabricated 0.0 in place of a real bonus would inflate that base and lie about the ranking.
     */
    @Test
    void rejects_an_entry_whose_bonus_fails_to_parse() {
        assertNull(MenuLoreParser.parse("Тыква", List.of(
                "Культура » 1/100",
                "Бонус » неизвестно",
                "Доход » $600/сек",
                "Прокачка » 0/5"
        ), 0L));
    }

    /**
     * A "Стоимость:" value that fails to parse on a NON-maxed tier must discard the whole reading,
     * not leave {@code cost} null — a null cost is indistinguishable from a maxed tier's missing
     * line, and {@code maxed()} would silently report a real purchase as already bought.
     */
    @Test
    void rejects_an_entry_whose_cost_fails_to_parse() {
        assertNull(MenuLoreParser.parse("Тыква", List.of(
                "Культура » 1/100",
                "Бонус » +30%",
                "Доход » $600/сек",
                "Прокачка » 0/5",
                "Стоимость: дорого"
        ), 0L));
    }

    /**
     * A lore that states a price but neither "След. бонус" nor "След. доход" — a rewording or
     * removal of the key, not a value that fails to parse, so {@code malformed} does not catch it.
     * {@link Payback#gain} has no figure to compute a gain from, so this must read as maxed the
     * same way a missing price does, or the row survives {@link Payback#rank} with a null gain and
     * is silently dropped from the ranking instead of showing up as nothing left to buy.
     */
    @Test
    void treats_a_price_with_no_next_figure_as_nothing_left_to_buy() {
        CropMenuReading reading = MenuLoreParser.parse("Тыква", List.of(
                "Культура » 1/100",
                "Бонус » +30%",
                "Доход » $600/сек",
                "Прокачка » 0/5",
                "Стоимость: $1B"
        ), 0L);

        assertNull(reading.nextBonus);
        assertNull(reading.nextIncome);
        assertTrue(reading.maxed());
    }

    @Test
    void rejects_items_that_are_not_crop_upgrades() {
        assertNull(MenuLoreParser.parse("Закрыть", List.of("Возврат в предыдущее меню"), 0L));
        assertNull(MenuLoreParser.parse("", List.of("Культура » 1/100", "Доход » $600/сек", "Прокачка » 0/5"), 0L));
        assertNull(MenuLoreParser.parse("Тыква", List.of(), 0L));
    }

    /** The filter {@code Farm.readMenu} uses to decide a failed slot is worth a debug log line. */
    @Test
    void recognises_a_key_even_when_the_item_as_a_whole_fails_to_parse() {
        assertTrue(MenuLoreParser.hasRecognisedKey(List.of(
                "Культура » 1/100",
                "Бонус » неизвестно"
        )));
    }

    @Test
    void does_not_recognise_a_key_in_an_ordinary_menu_item() {
        assertFalse(MenuLoreParser.hasRecognisedKey(List.of("Возврат в предыдущее меню")));
        assertFalse(MenuLoreParser.hasRecognisedKey(List.of()));
        assertFalse(MenuLoreParser.hasRecognisedKey(null));
    }
}
