package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LayerDwellPolicyTest {

    private static final int DWELL = 60;

    // --- held ------------------------------------------------------------

    @Test
    void the_floor_is_held_for_the_whole_dwell() {
        assertTrue(LayerDwellPolicy.held(0, DWELL, true));
        assertTrue(LayerDwellPolicy.held(59, DWELL, true));
    }

    @Test
    void the_floor_opens_once_the_dwell_is_served() {
        assertFalse(LayerDwellPolicy.held(60, DWELL, true));
        assertFalse(LayerDwellPolicy.held(600, DWELL, true));
    }

    /** The whole point: a burst is six layers inside one dwell. Only the first is allowed. */
    @Test
    void a_second_descent_inside_the_dwell_is_refused() {
        int ticks = LayerDwellPolicy.track(70, 71, 0); // lost a layer
        assertEquals(0, ticks);
        assertTrue(LayerDwellPolicy.held(ticks, DWELL, true), "the next layer must not go too");
    }

    /** Starvation release: no reachable work left at or above the feet means trekking
     *  after the leftovers is the wrong answer, so the hold lifts and the miner descends. */
    @Test
    void a_spent_layer_releases_the_hold() {
        assertFalse(LayerDwellPolicy.held(LayerDwellPolicy.BURST_GAP_TICKS, DWELL, false));
        assertFalse(LayerDwellPolicy.held(59, DWELL, false));
    }

    /**
     * The regression this class was rewritten for. The release used to be fed "any block
     * at or above the feet anywhere in the ~14-block scan sphere", which a mine answers
     * YES to essentially always — so the floor was shut for the full three seconds every
     * layer, precisely when the reachable mass had run out and there was nothing else to
     * mine. The release is reach-scoped now, so a spent layer descends.
     */
    @Test
    void a_spent_layer_is_not_held_just_because_a_wall_stands_nearby() {
        // Reachable work gone (the wall fourteen blocks away is not this layer's work).
        assertFalse(LayerDwellPolicy.held(20, DWELL, false));
        // ...while genuine reachable work still holds it, which is the anti-plunge half.
        assertTrue(LayerDwellPolicy.held(20, DWELL, true));
    }

    /** The rate brake is unconditional: even a completely spent layer waits out the gap,
     *  which is what makes the six-layers-per-second plunge impossible. */
    @Test
    void the_burst_gap_holds_even_when_the_layer_is_spent() {
        assertTrue(LayerDwellPolicy.held(0, DWELL, false));
        assertTrue(LayerDwellPolicy.held(LayerDwellPolicy.BURST_GAP_TICKS - 1, DWELL, false));
    }

    /** A dwell shorter than the gap is honoured as written rather than silently lengthened. */
    @Test
    void a_dwell_shorter_than_the_gap_is_not_extended() {
        assertTrue(LayerDwellPolicy.held(3, 5, false));
        assertFalse(LayerDwellPolicy.held(5, 5, false));
    }

    @Test
    void a_non_positive_dwell_disables_the_brake() {
        assertFalse(LayerDwellPolicy.held(0, 0, true));
        assertFalse(LayerDwellPolicy.held(0, -5, true));
    }

    // --- track -----------------------------------------------------------

    @Test
    void the_age_advances_while_the_layer_holds() {
        assertEquals(1, LayerDwellPolicy.track(70, 70, 0));
        assertEquals(41, LayerDwellPolicy.track(70, 70, 40));
    }

    @Test
    void a_descent_restarts_the_dwell() {
        assertEquals(0, LayerDwellPolicy.track(69, 70, 500));
    }

    /** An ascent restarts it too — a mine reset teleports to the top, and that
     *  fresh top band deserves its dwell rather than an instant plunge. */
    @Test
    void an_ascent_restarts_the_dwell() {
        assertEquals(0, LayerDwellPolicy.track(80, 70, 500));
    }

    @Test
    void the_age_saturates_rather_than_wrapping() {
        assertEquals(Integer.MAX_VALUE,
            LayerDwellPolicy.track(70, 70, Integer.MAX_VALUE));
    }
}
