package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.failsafe.WorldChangeProbe.Verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class WorldChangeProbeTest {

    private static final String MINE = "minecraft:mineworld";
    private static final String JAIL = "minecraft:jail";

    @Test
    void the_first_world_primes_and_does_not_trip() {
        assertEquals(Verdict.FIRST, new WorldChangeProbe().observe(MINE));
    }

    @Test
    void staying_put_never_trips() {
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        assertEquals(Verdict.SAME, p.observe(MINE));
        assertEquals(Verdict.SAME, p.observe(MINE));
    }

    @Test
    void a_different_world_trips_exactly_once() {
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        assertEquals(Verdict.CHANGED, p.observe(JAIL));
        assertEquals(Verdict.SAME, p.observe(JAIL),
            "the second tick in the new world is not a second change");
    }

    @Test
    void going_back_is_also_a_change() {
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        p.observe(JAIL);
        assertEquals(Verdict.CHANGED, p.observe(MINE));
    }

    @Test
    void an_absent_world_is_ignored_rather_than_recorded() {
        // mc.world is briefly null around a disconnect. Recording that as the
        // current key would make the first tick back in the SAME world read as a
        // change, and pause the miner every time the connection hiccuped.
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        assertEquals(Verdict.SAME, p.observe(null));
        assertEquals(Verdict.SAME, p.observe("  "));
        assertEquals(Verdict.SAME, p.observe(MINE));
    }

    @Test
    void reset_re_primes_without_tripping() {
        WorldChangeProbe p = new WorldChangeProbe();
        p.observe(MINE);
        p.reset();
        assertNull(p.current());
        assertEquals(Verdict.FIRST, p.observe(JAIL),
            "after a reset the next world is a first sighting, not an intervention");
    }
}
