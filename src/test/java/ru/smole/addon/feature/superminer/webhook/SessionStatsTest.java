package ru.smole.addon.feature.superminer.webhook;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionStatsTest {

    @Test
    void uptime_counts_from_the_start() {
        SessionStats s = new SessionStats();
        s.start(1_000L);
        assertEquals(59_000L, s.uptimeMs(60_000L));
    }

    @Test
    void bps_is_blocks_over_elapsed_seconds() {
        SessionStats s = new SessionStats();
        s.start(0L);
        for (int i = 0; i < 200; i++) s.recordBreak(1_000L);
        assertEquals(20.0, s.bps(10_000L), 0.001);
        assertEquals(200, s.blocksBroken());
    }

    @Test
    void bps_is_zero_before_any_time_has_passed_rather_than_infinite() {
        SessionStats s = new SessionStats();
        s.start(5_000L);
        s.recordBreak(5_000L);
        assertEquals(0.0, s.bps(5_000L), 0.001);
    }

    @Test
    void start_resets_the_counters_so_sessions_do_not_accumulate() {
        SessionStats s = new SessionStats();
        s.start(0L);
        s.recordBreak(1_000L);
        s.start(10_000L);
        assertEquals(0, s.blocksBroken());
        assertEquals(0L, s.uptimeMs(10_000L));
    }

    // === the stuck detector ================================================

    @Test
    void stuck_fires_once_the_threshold_passes_with_no_breaks() {
        SessionStats s = new SessionStats();
        s.start(0L);
        assertFalse(s.stuckNow(299_999L, 300_000L));
        assertTrue(s.stuckNow(300_000L, 300_000L));
    }

    @Test
    void stuck_fires_only_once_rather_than_every_tick() {
        // A genuinely wedged bot ticks 20 times a second; one message is the point.
        SessionStats s = new SessionStats();
        s.start(0L);
        assertTrue(s.stuckNow(300_000L, 300_000L));
        assertFalse(s.stuckNow(300_050L, 300_000L));
        assertFalse(s.stuckNow(900_000L, 300_000L));
    }

    @Test
    void a_real_break_re_arms_the_detector() {
        SessionStats s = new SessionStats();
        s.start(0L);
        assertTrue(s.stuckNow(300_000L, 300_000L));
        s.recordBreak(310_000L);
        assertFalse(s.stuckNow(320_000L, 300_000L));
        assertTrue(s.stuckNow(610_000L, 300_000L));
    }

    @Test
    void the_countdown_runs_from_the_last_break_not_from_the_session_start() {
        SessionStats s = new SessionStats();
        s.start(0L);
        s.recordBreak(100_000L);
        assertFalse(s.stuckNow(300_000L, 300_000L));
        assertTrue(s.stuckNow(400_000L, 300_000L));
    }

    // === last known position ===============================================

    @Test
    void the_last_position_survives_for_the_disconnect_message() {
        // mc.player is already null by the time a disconnect is reported.
        SessionStats s = new SessionStats();
        s.start(0L);
        s.recordPosition(-412.5, 41.0, 88.25);
        assertEquals(-412.5, s.lastX(), 0.001);
        assertEquals(41.0, s.lastY(), 0.001);
        assertEquals(88.25, s.lastZ(), 0.001);
    }
}
