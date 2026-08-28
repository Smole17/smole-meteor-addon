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

    /**
     * Where hours give way to days. A week, not a day: the rows this HUD ranks sit in the tens of
     * hours, and collapsing them into "1д" would erase the difference the ranking exists to show.
     */
    @Test
    void keeps_hours_until_a_week_has_passed() {
        assertEquals("112ч", FarmNumbers.formatDuration(403_200));
        assertEquals("168ч", FarmNumbers.formatDuration(604_799));
        assertEquals("7д", FarmNumbers.formatDuration(604_800));
    }
}
