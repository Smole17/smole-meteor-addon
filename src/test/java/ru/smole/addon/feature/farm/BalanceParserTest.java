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
