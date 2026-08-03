package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionLimitPolicyTest {

    private static final long HOUR = 3_600_000L;

    @Test
    void expires_exactly_at_the_limit_not_before() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(1_000L);

        assertFalse(p.expired(1_000L + HOUR - 1L, HOUR));
        assertTrue(p.expired(1_000L + HOUR, HOUR));
    }

    @Test
    void spans_separated_by_a_deactivation_add_up() {
        // The /pause case: stopped and started again, the budget keeps its spend.
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);
        p.onDeactivate(40L * 60_000L);       // 40 min spent
        p.onActivate(90L * 60_000L);         // restarted 50 min later

        assertFalse(p.expired(110L * 60_000L - 1L, HOUR));  // 40 + 20 min, one ms short
        assertTrue(p.expired(110L * 60_000L, HOUR));        // 40 + 20 = 60 min
    }

    @Test
    void time_while_stopped_is_not_charged() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);
        p.onDeactivate(10L * 60_000L);

        assertEquals(10L * 60_000L, p.elapsedMs(5L * HOUR));
        assertFalse(p.expired(5L * HOUR, HOUR));
    }

    @Test
    void never_expires_without_a_limit() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);

        assertFalse(p.expired(100L * HOUR, 0L));
        assertFalse(p.expired(100L * HOUR, -1L));
    }

    @Test
    void reset_while_active_starts_a_fresh_budget_from_now() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);
        p.reset(30L * 60_000L);

        // The 30 min already served are gone, and the open span is not re-charged.
        assertEquals(0L, p.elapsedMs(30L * 60_000L));
        assertEquals(10L * 60_000L, p.elapsedMs(40L * 60_000L));
        assertFalse(p.expired(80L * 60_000L, HOUR));
        assertTrue(p.expired(90L * 60_000L, HOUR));
    }

    @Test
    void reset_while_stopped_zeroes_the_budget() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        p.onActivate(0L);
        p.onDeactivate(50L * 60_000L);
        p.reset(50L * 60_000L);

        assertEquals(0L, p.elapsedMs(60L * 60_000L));
        p.onActivate(60L * 60_000L);
        assertFalse(p.expired(60L * 60_000L + HOUR - 1L, HOUR));
        assertTrue(p.expired(60L * 60_000L + HOUR, HOUR));
    }

    @Test
    void elapsed_tracks_the_open_span() {
        SessionLimitPolicy p = new SessionLimitPolicy();
        assertEquals(0L, p.elapsedMs(1_000L));

        p.onActivate(1_000L);
        assertEquals(0L, p.elapsedMs(1_000L));
        assertEquals(500L, p.elapsedMs(1_500L));
    }
}
