package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HopArcTest {

    /** Feet Y both drivers take off from in these tests. */
    private static final int FLOOR = 64;

    /** Fly the whole arc without ever gaining a layer, as a hop at a wall does. */
    private static HopArc.Phase flyAndFail(HopArc arc) {
        HopArc.Phase last = null;
        for (int i = 0; i < ClimbPolicy.HOP_TICKS; i++) {
            // Airborne for the arc, back on the take-off floor at the end — the
            // shape of a hop that went straight up and came straight back down.
            boolean onGround = i == ClimbPolicy.HOP_TICKS - 1;
            last = arc.advance(onGround, FLOOR);
        }
        return last;
    }

    @Test
    void an_untouched_arc_is_idle() {
        HopArc arc = new HopArc();

        assertEquals(HopArc.Phase.IDLE, arc.advance(true, FLOOR));
        assertFalse(arc.flying());
        assertEquals(0, arc.attempts());
    }

    @Test
    void a_take_off_owns_the_next_twelve_ticks() {
        // The whole reason this class exists: ClimbPolicy.mountable needs onGround,
        // which is false from the tick after take-off, so a driver that re-asks every
        // tick falls through to its "not mountable" branch mid-air.
        HopArc arc = new HopArc();
        arc.takeOff(FLOOR);

        for (int i = 0; i < ClimbPolicy.HOP_TICKS - 1; i++) {
            assertEquals(HopArc.Phase.FLYING, arc.advance(false, FLOOR),
                "tick " + i + " should still be committed");
            assertTrue(arc.flying());
        }
    }

    @Test
    void a_hop_that_gained_a_layer_lands_and_clears_the_failures() {
        HopArc arc = new HopArc();
        arc.takeOff(FLOOR);
        arc.advance(false, FLOOR);

        assertEquals(HopArc.Phase.LANDED, arc.advance(true, FLOOR + 1));
        assertFalse(arc.flying());
        assertEquals(0, arc.attempts());
    }

    @Test
    void a_hop_back_onto_the_same_floor_is_counted_as_a_failure() {
        HopArc arc = new HopArc();
        arc.takeOff(FLOOR);

        assertEquals(HopArc.Phase.FAILED, flyAndFail(arc));
        assertEquals(1, arc.attempts());
    }

    @Test
    void an_early_landing_on_the_same_floor_stays_committed_to_the_end() {
        // The bug this ordering prevents: counting the failure the moment the feet
        // touch down would let the caller re-take the hop several times inside one
        // arc, burning the attempt bound without ever completing an attempt.
        HopArc arc = new HopArc();
        arc.takeOff(FLOOR);

        assertEquals(HopArc.Phase.FLYING, arc.advance(true, FLOOR));
        assertEquals(0, arc.attempts(), "an early touchdown is not yet a failure");
        assertTrue(arc.flying());
    }

    @Test
    void two_failed_arcs_exhaust_the_attempt_bound() {
        // The user-visible symptom the bound exists for: "stands in front of a block
        // and keeps jumping". The probes cannot see a mob, a shove or an entity
        // collision defeating the carry, so the count is the backstop.
        HopArc arc = new HopArc();

        for (int i = 0; i < ClimbPolicy.MAX_HOP_ATTEMPTS; i++) {
            assertTrue(ClimbPolicy.climbHop(1, true, true, true, arc.attempts()),
                "attempt " + i + " should still be allowed");
            arc.takeOff(FLOOR);
            flyAndFail(arc);
        }

        assertEquals(ClimbPolicy.MAX_HOP_ATTEMPTS, arc.attempts());
        assertFalse(ClimbPolicy.climbHop(1, true, true, true, arc.attempts()));
    }

    @Test
    void a_successful_arc_after_a_failed_one_restores_the_budget() {
        HopArc arc = new HopArc();
        arc.takeOff(FLOOR);
        flyAndFail(arc);

        arc.takeOff(FLOOR);
        arc.advance(true, FLOOR + 1);

        assertEquals(0, arc.attempts());
        assertTrue(ClimbPolicy.climbHop(1, true, true, true, arc.attempts()));
    }

    @Test
    void reset_forgets_the_failures_with_the_destination() {
        HopArc arc = new HopArc();
        arc.takeOff(FLOOR);
        flyAndFail(arc);

        arc.reset();

        assertEquals(0, arc.attempts());
        assertFalse(arc.flying());
    }

    @Test
    void cancel_drops_the_arc_but_keeps_the_failures() {
        // A walk interrupted mid-air has no arc left to finish, but the destination
        // has not changed — and neither has the evidence that hops at it do not work.
        HopArc arc = new HopArc();
        arc.takeOff(FLOOR);
        flyAndFail(arc);
        arc.takeOff(FLOOR);

        arc.cancel();

        assertFalse(arc.flying());
        assertEquals(1, arc.attempts());
    }
}
