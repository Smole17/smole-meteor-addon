package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScanBandPolicyTest {

    private static final int PROBE = 3;

    @Test
    void the_creep_probe_is_the_floor_nothing_may_go_under() {
        assertEquals(PROBE, ScanBandPolicy.above(0, PROBE, 0));
        assertEquals(PROBE, ScanBandPolicy.above(1, PROBE, 2));
    }

    @Test
    void the_operators_setting_is_honoured_above_that_floor() {
        assertEquals(8, ScanBandPolicy.above(8, PROBE, 0));
        assertEquals(20, ScanBandPolicy.above(20, PROBE, 5));
    }

    @Test
    void the_band_never_ends_shorter_than_the_descent_it_permits() {
        // The defect: max-descent-depth 16 with scan-height 8 lets the body sit sixteen blocks
        // below its own band top while seeing only eight blocks up -- it cannot see the mass it
        // came from, so nothing it can reach is worth walking to. Measured 2026-08-20 as
        // `depth 16/16 c100%` with `m0/0/0` for 265 seconds.
        assertEquals(16, ScanBandPolicy.above(8, PROBE, 16));
    }

    @Test
    void a_disabled_depth_cap_asks_for_nothing() {
        // max-descent-depth 0 or less turns the cap off, so there is no permitted descent to
        // cover and the setting stands alone.
        assertEquals(8, ScanBandPolicy.above(8, PROBE, 0));
        assertEquals(8, ScanBandPolicy.above(8, PROBE, -1));
    }
}
