package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BackoffTest {

    @Test
    void the_delay_doubles_from_the_base() {
        Backoff b = new Backoff(1_000L, 60_000L);
        assertEquals(1_000L, b.nextDelayMs());
        assertEquals(2_000L, b.nextDelayMs());
        assertEquals(4_000L, b.nextDelayMs());
        assertEquals(8_000L, b.nextDelayMs());
    }

    @Test
    void the_delay_is_capped() {
        Backoff b = new Backoff(1_000L, 5_000L);
        for (int i = 0; i < 5; i++) b.nextDelayMs();
        assertEquals(5_000L, b.nextDelayMs());
    }

    @Test
    void a_long_outage_never_overflows_into_a_negative_delay() {
        Backoff b = new Backoff(1_000L, 60_000L);
        for (int i = 0; i < 200; i++) {
            assertTrue(b.nextDelayMs() > 0L, "delay went non-positive at attempt " + i);
        }
    }

    @Test
    void reset_returns_to_the_base_delay() {
        Backoff b = new Backoff(1_000L, 60_000L);
        b.nextDelayMs();
        b.nextDelayMs();
        b.reset();
        assertEquals(1_000L, b.nextDelayMs());
    }
}
