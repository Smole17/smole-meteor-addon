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

    /**
     * The forward lookup for the bare next-income line skips a blank line the same way
     * {@code nameAbove} does — a display that puts a gap after "Доход:" must not make
     * {@code nextIncome} null and drop an upgradeable crop out of the ranking.
     */
    @Test
    void finds_the_next_income_across_a_blank_line() {
        CropDisplayReading reading = CropDisplayParser.parse(List.of(
                "Тыква",
                "Уровень: 1/100",
                "Доход: $600/сек",
                "",
                "$1.8K/сек",
                "Прокачка: $150.82M"
        ), 4_000L);

        assertEquals(600.0, reading.income);
        assertEquals(1_800.0, reading.nextIncome);
        assertFalse(reading.maxed());
    }

    /**
     * A bare next-income line with a suffix {@link FarmNumbers} does not know (idle economies grow
     * suffixes past B/T) still has the right shape — it is recognised as the next-income line, not
     * skipped over in favour of a later line. But its value is a figure this code failed to know,
     * not a figure that is genuinely absent, so the whole reading must be refused rather than read
     * as a maxed crop that silently has no purchase left. Mirrors
     * {@code MenuLoreParserTest#rejects_an_entry_whose_cost_fails_to_parse}.
     */
    @Test
    void next_income_with_an_unknown_suffix_is_refused() {
        assertNull(CropDisplayParser.parse(List.of(
                "Тыква",
                "Уровень: 1/100",
                "Доход: $600/сек",
                "$1.8Qa/сек",
                "Прокачка: $150.82M"
        ), 5_000L));
    }

    /**
     * The mirror image of the previous test: the bare next-income line reads fine, but the
     * "Прокачка:" price carries a suffix this code does not know. A null price here would be
     * indistinguishable from a maxed crop's missing line, so the whole reading is refused instead
     * — the crop keeps whatever the previous good reading was rather than reading as maxed.
     */
    @Test
    void unparseable_level_cost_is_refused() {
        assertNull(CropDisplayParser.parse(List.of(
                "Тыква",
                "Уровень: 40/100",
                "Доход: $600/сек",
                "$1.8K/сек",
                "Прокачка: $150.82Qa"
        ), 6_000L));
    }

    @Test
    void rejects_anything_that_is_not_a_crop_display() {
        assertNull(CropDisplayParser.parse(List.of("ЛЕШИЙ", "ВРЕМЯ ДО СПАВНА: 00:08:21"), 0L));
        assertNull(CropDisplayParser.parse(List.of("Уровень: 1/100"), 0L));
        assertNull(CropDisplayParser.parse(List.of("Тыква", "Уровень: 1/100"), 0L));
        assertNull(CropDisplayParser.parse(List.of(), 0L));
    }
}
