package ru.smole.addon.feature.boss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class BossTextTest {

    @Test
    void reads_a_clock_with_and_without_the_hours_field() {
        assertEquals(826L, BossText.parseClock("00:13:46"));
        assertEquals(826L, BossText.parseClock("13:46"));
        assertEquals(0L, BossText.parseClock("00:00:00"));
    }

    @Test
    void malformed_clocks_are_rejected() {
        assertNull(BossText.parseClock("13"));
        assertNull(BossText.parseClock("1:2:3:4"));
        assertNull(BossText.parseClock("aa:bb"));
    }

    @Test
    void formats_seconds_the_way_the_server_does() {
        assertEquals("00:13:46", BossText.formatClock(826));
        assertEquals("01:00:00", BossText.formatClock(3600));
        assertEquals("00:00:00", BossText.formatClock(-5));
    }

    @Test
    void clean_strips_legacy_color_codes() {
        assertEquals("ВРЕМЯ ДО СПАВНА: 00:08:21", BossText.clean("§7ВРЕМЯ ДО СПАВНА: §e00:08:21"));
    }

    @Test
    void clean_strips_private_use_glyphs_without_gluing_words_together() {
        assertEquals("Демон преисподни", BossText.clean("Демон преисподни󯿿"));
        assertEquals("Леший", BossText.clean("Леший"));
    }

    @Test
    void a_line_of_nothing_but_glyphs_cleans_down_to_nothing() {
        // This is why a countdown may end up with no name of its own to pair with.
        assertEquals("", BossText.clean("󯿿󯿿"));
    }

    @Test
    void clean_collapses_whitespace() {
        assertEquals("Павший рыцарь", BossText.clean("  Павший   рыцарь  "));
    }

    @Test
    void reads_a_countdown_spelled_out_in_words() {
        assertEquals(930L, BossText.parseDuration("15 мин. 30 сек."));
        assertEquals(1261L, BossText.parseDuration("21 мин. 1 сек."));
        assertEquals(45L, BossText.parseDuration("45 сек."));
        assertEquals(3900L, BossText.parseDuration("1 ч. 5 мин."));
    }

    @Test
    void a_duration_reads_the_colon_clock_too() {
        assertEquals(826L, BossText.parseDuration("00:13:46"));
        assertEquals(826L, BossText.parseDuration("13:46"));
    }

    @Test
    void a_duration_without_units_or_colons_is_rejected() {
        assertNull(BossText.parseDuration("15 30"));
        assertNull(BossText.parseDuration("Каменщик"));
    }
}
