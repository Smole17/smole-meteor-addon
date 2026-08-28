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

    /**
     * "Баланс" stands alone with nothing after it, and the next line is a different stat's
     * label-and-value ("Рейтинг #13"), not a bare figure. Borrowing its "13" would read as a
     * balance of $13.00 — a number a player would compare purchases against that was never
     * theirs. The reading the label itself failed to carry must stay null, not become someone
     * else's number.
     */
    @Test
    void does_not_borrow_a_figure_from_an_unrelated_labelled_line() {
        AccountReading reading = BalanceParser.parse(List.of(
                "Баланс",
                "Рейтинг #13",
                "Доходы 20.53M (6.62M)"
        ), 1_000L);

        assertNull(reading.balance());
        assertEquals(20_530_000.0, reading.incomePerSecond());
    }

    /**
     * The dangerous direction: "Доходы" stands alone, and the very next line is "Баланс 5.09B" —
     * a balance the fallback would otherwise read as the income. An income that is actually the
     * balance sends every affordability figure downstream wildly wrong (a huge shortfall divided
     * by a huge borrowed "income" reads as seconds away), so the borrow must be refused and the
     * field must come back null rather than lie.
     */
    @Test
    void does_not_borrow_the_balance_as_the_income() {
        AccountReading reading = BalanceParser.parse(List.of(
                "Доходы",
                "Баланс 5.09B"
        ), 2_000L);

        assertNull(reading.incomePerSecond());
        assertEquals(5_090_000_000.0, reading.balance());
    }

    /** A single narrow line carrying both labels must yield both figures, not just the first found. */
    @Test
    void reads_both_figures_off_one_line_that_carries_both_labels() {
        AccountReading reading = BalanceParser.parse(List.of("Баланс 5.09B Доходы 20.53M"), 3_000L);

        assertEquals(5_090_000_000.0, reading.balance());
        assertEquals(20_530_000.0, reading.incomePerSecond());
    }
}
