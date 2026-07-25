package ru.smole.addon.feature.superminer.webhook;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HealthWatchTest {

    @Test
    void crossing_the_threshold_fires_once() {
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.NONE, w.poll(20f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.LOW_HEALTH, w.poll(7f, 8.0, 2.0));
    }

    @Test
    void staying_low_does_not_fire_again_every_tick() {
        HealthWatch w = new HealthWatch();
        w.poll(7f, 8.0, 2.0);
        assertEquals(HealthWatch.Event.NONE, w.poll(6f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(7f, 8.0, 2.0));
    }

    @Test
    void hysteresis_stops_a_flapping_health_bar_from_spamming() {
        // Regen ticking 7.9 to 8.1 and back must not produce a message per tick.
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.LOW_HEALTH, w.poll(7.9f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(8.1f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(7.9f, 8.0, 2.0));
    }

    @Test
    void recovering_well_above_the_threshold_re_arms_it() {
        HealthWatch w = new HealthWatch();
        w.poll(7f, 8.0, 2.0);
        assertEquals(HealthWatch.Event.NONE, w.poll(10f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.LOW_HEALTH, w.poll(7f, 8.0, 2.0));
    }

    @Test
    void death_fires_once_and_outranks_low_health() {
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.DEATH, w.poll(0f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(0f, 8.0, 2.0));
    }

    @Test
    void respawning_re_arms_death() {
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.DEATH, w.poll(0f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.NONE, w.poll(20f, 8.0, 2.0));
        assertEquals(HealthWatch.Event.DEATH, w.poll(0f, 8.0, 2.0));
    }

    @Test
    void a_zero_threshold_disables_low_health_but_never_death() {
        HealthWatch w = new HealthWatch();
        assertEquals(HealthWatch.Event.NONE, w.poll(1f, 0.0, 2.0));
        assertEquals(HealthWatch.Event.DEATH, w.poll(0f, 0.0, 2.0));
    }

    @Test
    void reset_re_arms_everything_for_a_new_session() {
        HealthWatch w = new HealthWatch();
        w.poll(7f, 8.0, 2.0);
        w.reset();
        assertEquals(HealthWatch.Event.LOW_HEALTH, w.poll(7f, 8.0, 2.0));
    }
}
