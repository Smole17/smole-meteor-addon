package ru.smole.addon.feature.boss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.boss.BossTimerStore.Alert;
import ru.smole.addon.feature.boss.BossTimerStore.Entry;

class BossTimerStoreTest {

    private static final long NOW = 1_700_000_000_000L;

    private final BossTimerStore store = new BossTimerStore();

    @Test
    void a_reading_starts_a_countdown() {
        store.applyReading("ЛЕШИЙ", 501, NOW);

        Entry entry = store.get("ЛЕШИЙ");
        assertNotNull(entry);
        assertEquals(NOW + 501_000L, entry.spawnAt);
        assertEquals(501, entry.remainingSeconds(NOW));
    }

    @Test
    void repeated_readings_keep_the_spawn_stamp_stable() {
        store.applyReading("ЛЕШИЙ", 501, NOW);
        long first = store.get("ЛЕШИЙ").spawnAt;

        // Two seconds later the hologram says 499 — the same spawn moment, re-derived.
        store.applyReading("ЛЕШИЙ", 499, NOW + 2_000L);

        assertEquals(first, store.get("ЛЕШИЙ").spawnAt);
    }

    @Test
    void a_genuinely_new_countdown_moves_the_spawn_stamp() {
        store.applyReading("ЛЕШИЙ", 501, NOW);
        store.applyReading("ЛЕШИЙ", 3600, NOW);

        assertEquals(NOW + 3_600_000L, store.get("ЛЕШИЙ").spawnAt);
    }

    @Test
    void a_stale_zeroed_hologram_does_not_steal_a_running_countdown() {
        store.applyReading("ЛЕШИЙ", 501, NOW);

        store.applyReadings(List.of(
                new BossReading("ЛЕШИЙ", 0),
                new BossReading("ЛЕШИЙ", 499)
        ), NOW + 2_000L);

        assertEquals(NOW + 501_000L, store.get("ЛЕШИЙ").spawnAt);
    }

    @Test
    void with_no_history_the_longer_of_two_readings_wins() {
        store.applyReadings(List.of(
                new BossReading("ЛЕШИЙ", 0),
                new BossReading("ЛЕШИЙ", 501)
        ), NOW);

        assertEquals(NOW + 501_000L, store.get("ЛЕШИЙ").spawnAt);
    }

    @Test
    void the_snapshot_is_sorted_by_time_left() {
        store.applyReading("КИКИМОРА", 2463, NOW);
        store.applyReading("ЛЕШИЙ", 501, NOW);
        store.applyReading("ВОДЯНОЙ", 60, NOW);

        List<Entry> snapshot = store.snapshot(NOW);

        assertEquals(List.of("ВОДЯНОЙ", "ЛЕШИЙ", "КИКИМОРА"), snapshot.stream().map(entry -> entry.boss).toList());
    }

    @Test
    void an_expired_boss_is_dropped() {
        store.applyReading("ЛЕШИЙ", 10, NOW);

        assertEquals(1, store.prune(NOW + 10_000L, 0));
        assertNull(store.get("ЛЕШИЙ"));
    }

    @Test
    void a_running_countdown_survives_pruning() {
        store.applyReading("ЛЕШИЙ", 10, NOW);

        assertEquals(0, store.prune(NOW + 9_000L, 0));
        assertNotNull(store.get("ЛЕШИЙ"));
    }

    @Test
    void a_spawned_boss_is_held_for_the_grace_period() {
        store.applyReading("ЛЕШИЙ", 10, NOW);

        assertEquals(0, store.prune(NOW + 15_000L, 30_000L));
        assertNotNull(store.get("ЛЕШИЙ"));

        assertEquals(1, store.prune(NOW + 41_000L, 30_000L));
        assertNull(store.get("ЛЕШИЙ"));
    }

    @Test
    void the_lead_alert_fires_once_per_respawn_cycle() {
        store.applyReading("ЛЕШИЙ", 90, NOW);

        assertTrue(store.pollAlerts(NOW, 60_000L).isEmpty());

        assertEquals(List.of(new Alert("ЛЕШИЙ", 60)), store.pollAlerts(NOW + 30_000L, 60_000L));
        assertTrue(store.pollAlerts(NOW + 40_000L, 60_000L).isEmpty());
    }

    @Test
    void the_spawn_alert_fires_when_the_countdown_runs_out() {
        store.applyReading("ЛЕШИЙ", 30, NOW);

        assertEquals(List.of(new Alert("ЛЕШИЙ", 0)), store.pollAlerts(NOW + 30_000L, 0));
        assertTrue(store.pollAlerts(NOW + 31_000L, 0).isEmpty());
    }

    @Test
    void a_spawn_missed_while_offline_is_not_announced() {
        store.applyReading("ЛЕШИЙ", 30, NOW);

        assertTrue(store.pollAlerts(NOW + 3_600_000L, 0).isEmpty());
    }

    @Test
    void a_new_countdown_re_arms_the_alerts() {
        store.applyReading("ЛЕШИЙ", 30, NOW);
        store.pollAlerts(NOW + 30_000L, 0);

        store.applyReading("ЛЕШИЙ", 3600, NOW + 31_000L);

        assertEquals(List.of(new Alert("ЛЕШИЙ", 0)), store.pollAlerts(NOW + 3_631_000L, 0));
    }

    @Test
    void loading_keeps_only_usable_entries() {
        Entry good = new Entry();
        good.boss = "ЛЕШИЙ";
        good.spawnAt = NOW + 501_000L;

        Entry nameless = new Entry();
        nameless.spawnAt = NOW;

        store.replaceAll(List.of(good, nameless));

        assertEquals(1, store.size());
        assertNotNull(store.get("ЛЕШИЙ"));
    }
}
