package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The argument order is the trap: the edge is {@code wasAirborne && onGround} — the body was
 * off the ground last tick and is on it now. Getting that backwards is how the first draft of
 * this test passed the wrong table.
 */
class AirborneGrindPolicyTest {

    @Test
    void the_landing_tick_drops_a_grind_that_was_opened_in_the_air() {
        assertTrue(AirborneGrindPolicy.dropsGrind(true, true, true));
    }

    @Test
    void a_body_that_never_left_the_ground_is_never_held() {
        assertFalse(AirborneGrindPolicy.dropsGrind(false, true, true));
    }

    @Test
    void a_body_still_in_the_air_keeps_mining() {
        // The whole correction: the blanket veto released the key for EVERY airborne tick,
        // and because the key is the only veto this module has over vanilla's aperture, it
        // stopped the crosshair breaking too. Airborne mining measured 0.454 breaks per mining
        // tick before it and ~0 after — the "turns its head and digs nothing" report.
        assertFalse(AirborneGrindPolicy.dropsGrind(true, false, true));
        assertFalse(AirborneGrindPolicy.dropsGrind(false, false, true));
    }

    @Test
    void a_landing_with_no_grind_in_flight_costs_nothing() {
        assertFalse(AirborneGrindPolicy.dropsGrind(true, true, false));
    }

    @Test
    void the_edge_is_one_tick_wide_by_construction() {
        // wasAirborne is last tick's sample, so the tick after the landing already reads
        // grounded-to-grounded and the key comes straight back.
        assertTrue(AirborneGrindPolicy.dropsGrind(true, true, true));
        assertFalse(AirborneGrindPolicy.dropsGrind(false, true, true));
    }
}
