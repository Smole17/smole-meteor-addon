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
     * suffixes past B/T) still has the right shape, so it must not be skipped over in favour of a
     * later line — it is the next-income line, and its value is genuinely absent, not a shape the
     * lookup failed to find. The rest of the reading must still parse.
     */
    @Test
    void next_income_with_an_unknown_suffix_parses_to_null() {
        CropDisplayReading reading = CropDisplayParser.parse(List.of(
                "Тыква",
                "Уровень: 1/100",
                "Доход: $600/сек",
                "$1.8Qa/сек",
                "Прокачка: $150.82M"
        ), 5_000L);

        assertEquals("Тыква", reading.crop);
        assertEquals(600.0, reading.income);
        assertNull(reading.nextIncome);
        assertEquals(150_820_000.0, reading.levelCost);
    }

    @Test
    void rejects_anything_that_is_not_a_crop_display() {
        assertNull(CropDisplayParser.parse(List.of("ЛЕШИЙ", "ВРЕМЯ ДО СПАВНА: 00:08:21"), 0L));
        assertNull(CropDisplayParser.parse(List.of("Уровень: 1/100"), 0L));
        assertNull(CropDisplayParser.parse(List.of("Тыква", "Уровень: 1/100"), 0L));
        assertNull(CropDisplayParser.parse(List.of(), 0L));
    }
}
