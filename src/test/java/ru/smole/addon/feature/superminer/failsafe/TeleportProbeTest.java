package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.failsafe.TeleportProbe.Verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeleportProbeTest {

    private static final double THRESHOLD = 4.0;
    private static final long CONFIRM = 500L;

    @Test
    void an_ordinary_resync_is_ignored() {
        TeleportProbe p = new TeleportProbe();
        assertFalse(p.onServerPosition(10.4, 64, 10.1, 10, 64, 10, 0L, THRESHOLD, CONFIRM),
            "a sub-metre correction happens constantly and means nothing");
        assertEquals(Verdict.NONE, p.poll(1000L, 10.4, 64, 10.1));
    }

    @Test
    void a_displacement_that_sticks_persists() {
        TeleportProbe p = new TeleportProbe();
        assertTrue(p.onServerPosition(100, 64, 100, 10, 64, 10, 0L, THRESHOLD, CONFIRM));
        assertEquals(Verdict.PENDING, p.poll(CONFIRM - 1, 100, 64, 100));
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM, 100, 64, 100));
    }

    @Test
    void a_lag_back_that_resolves_itself_does_not_persist() {
        // The client rubber-bands, then walks straight back to where it was. A
        // failsafe that fired here would pause the miner on every lag spike.
        TeleportProbe p = new TeleportProbe();
        assertTrue(p.onServerPosition(30, 64, 10, 10, 64, 10, 0L, THRESHOLD, CONFIRM));
        assertEquals(Verdict.REVERTED, p.poll(CONFIRM, 11, 64, 10.5));
    }

    @Test
    void vertical_displacement_counts_too() {
        // The mine reset dropping the player, or being lifted out of the shaft.
        TeleportProbe p = new TeleportProbe();
        assertTrue(p.onServerPosition(10, 90, 10, 10, 64, 10, 0L, THRESHOLD, CONFIRM));
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM, 10, 90, 10));
    }

    @Test
    void the_verdict_is_delivered_once_then_disarms() {
        TeleportProbe p = new TeleportProbe();
        p.onServerPosition(100, 64, 100, 10, 64, 10, 0L, THRESHOLD, CONFIRM);
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM, 100, 64, 100));
        assertEquals(Verdict.NONE, p.poll(CONFIRM + 1, 100, 64, 100));
        assertFalse(p.armed());
    }

    @Test
    void a_burst_keeps_the_original_before_snapshot() {
        TeleportProbe p = new TeleportProbe();
        p.onServerPosition(50, 64, 10, 10, 64, 10, 0L, THRESHOLD, CONFIRM);
        p.onServerPosition(90, 64, 10, 50, 64, 10, 100L, THRESHOLD, CONFIRM);
        assertEquals(Verdict.PERSISTED, p.poll(100L + CONFIRM, 90, 64, 10),
            "measured against the position before the FIRST packet, not the second");
    }

    @Test
    void non_finite_coordinates_are_rejected() {
        TeleportProbe p = new TeleportProbe();
        assertFalse(p.onServerPosition(Double.NaN, 64, 10, 10, 64, 10, 0L, THRESHOLD, CONFIRM));
        assertFalse(p.onServerPosition(10, Double.POSITIVE_INFINITY, 10, 10, 64, 10, 0L, THRESHOLD, CONFIRM));
    }

    @Test
    void the_threshold_it_armed_with_is_the_one_it_judges_by() {
        // Armed by a short hop that landed outside the mining area — the caller
        // uses a low bar for those. Judging it later against the high in-area bar
        // would call a teleport that plainly stuck a revert.
        TeleportProbe p = new TeleportProbe();
        assertTrue(p.onServerPosition(25, 64, 10, 10, 64, 10, 0L, 10.0, CONFIRM));
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM, 25, 64, 10));
    }

    @Test
    void a_burst_of_mixed_thresholds_is_judged_by_the_loosest() {
        // Two server positions inside one confirmation window, armed at different
        // bars. The displacement that qualified at the low bar is the one that
        // mattered, so the low bar is what persistence is measured against.
        TeleportProbe p = new TeleportProbe();
        assertTrue(p.onServerPosition(25, 64, 10, 10, 64, 10, 0L, 10.0, CONFIRM));
        assertTrue(p.onServerPosition(200, 64, 10, 10, 64, 10, 10L, 100.0, CONFIRM));
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM + 10L, 25, 64, 10),
            "15 blocks from the original spot clears the 10 bar it first armed at");
    }

    @Test
    void the_loosest_bar_wins_whichever_order_it_arrives_in() {
        // Strict first, loose second. Under a "first arming wins" rule the bar
        // would stay at 100 and this would read REVERTED; Math.min lowers it to 10,
        // which is what the two-bar caller depends on.
        TeleportProbe p = new TeleportProbe();
        assertTrue(p.onServerPosition(200, 64, 10, 10, 64, 10, 0L, 100.0, CONFIRM));
        assertTrue(p.onServerPosition(25, 64, 10, 10, 64, 10, 10L, 10.0, CONFIRM));
        assertEquals(Verdict.PERSISTED, p.poll(CONFIRM + 10L, 25, 64, 10));
    }
}
