package ru.smole.addon.feature.superminer.failsafe;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProximityProbeTest {

    private static final long HOLD = 3000L;

    @Test
    void someone_walking_past_never_trips_it() {
        // A public mine has people in it constantly. Firing on proximity alone would
        // pause the miner every few minutes — which is a pattern of its own.
        ProximityProbe p = new ProximityProbe();
        for (long t = 0; t < 2000L; t += 50L) {
            assertFalse(p.tick(List.of(7), t, HOLD), "tripped at t=" + t);
        }
        assertFalse(p.tick(List.of(), 2050L, HOLD));
    }

    @Test
    void someone_who_stays_does_trip_it() {
        ProximityProbe p = new ProximityProbe();
        assertFalse(p.tick(List.of(7), 0L, HOLD));
        assertFalse(p.tick(List.of(7), HOLD - 1, HOLD));
        assertTrue(p.tick(List.of(7), HOLD, HOLD));
    }

    @Test
    void leaving_and_returning_restarts_the_clock() {
        // Otherwise someone repeatedly crossing the mine would accumulate into a trip.
        ProximityProbe p = new ProximityProbe();
        p.tick(List.of(7), 0L, HOLD);
        p.tick(List.of(7), 2000L, HOLD);
        p.tick(List.of(), 2100L, HOLD);          // gone
        assertFalse(p.tick(List.of(7), 2200L, HOLD), "the earlier dwell must not carry over");
        assertTrue(p.tick(List.of(7), 2200L + HOLD, HOLD));
    }

    @Test
    void each_player_is_tracked_separately() {
        ProximityProbe p = new ProximityProbe();
        p.tick(List.of(7), 0L, HOLD);
        p.tick(Set.of(7, 9), 2500L, HOLD);        // a second arrives late
        assertTrue(p.tick(Set.of(7, 9), HOLD, HOLD), "the first has been here long enough");
        ProximityProbe q = new ProximityProbe();
        q.tick(List.of(9), 2500L, HOLD);
        assertFalse(q.tick(List.of(9), HOLD, HOLD), "the late one has not");
    }

    @Test
    void reset_clears_the_dwell() {
        ProximityProbe p = new ProximityProbe();
        p.tick(List.of(7), 0L, HOLD);
        p.reset();
        assertFalse(p.tick(List.of(7), HOLD, HOLD));
    }
}
