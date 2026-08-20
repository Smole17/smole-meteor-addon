package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StrandedDestinationPolicyTest {

    @Test
    void a_scan_target_beats_the_drawn_anchor() {
        // The escape was written on the premise that "every exit derived from the scan set is
        // empty by construction here -- that is what being stranded MEANS". Measured
        // 2026-08-20, that premise is false: the strand windows read `wtgt 1371 bur279 wx311
        // sx0 via781` -- seven hundred and eighty-one viable walk targets, with 1371 blocks in
        // the scan -- while the escape walked at the operator-drawn area centre, the pathfinder
        // failed to route (`wlk cd 18` with `spd 0.0 b/s`), the no-progress latch fired and it
        // parked. A destination the module can see beats one it was merely given.
        assertEquals(StrandedDestinationPolicy.Destination.SCAN_TARGET,
            StrandedDestinationPolicy.choose(true, true));
    }

    @Test
    void the_anchor_is_the_fallback_when_the_scan_really_is_empty() {
        // The original premise still holds sometimes, and then the drawn geometry is the only
        // destination there is.
        assertEquals(StrandedDestinationPolicy.Destination.ANCHOR,
            StrandedDestinationPolicy.choose(false, true));
    }

    @Test
    void with_neither_there_is_nowhere_to_go() {
        assertEquals(StrandedDestinationPolicy.Destination.NONE,
            StrandedDestinationPolicy.choose(false, false));
    }

    @Test
    void a_scan_target_is_enough_on_its_own() {
        // No area drawn at all is an ordinary configuration; it must not disable the escape.
        assertEquals(StrandedDestinationPolicy.Destination.SCAN_TARGET,
            StrandedDestinationPolicy.choose(true, false));
    }

    @Test
    void a_change_of_destination_clears_the_no_progress_latch() {
        // The latch means "the walk to THAT place is not closing distance". Carrying it onto a
        // different destination is what turned one failed route into 244 ticks of parking:
        // measured w247/s244 over 27 strand windows, with the walk latching once and every
        // later tick falling straight through to PARK.
        assertEquals(true, StrandedDestinationPolicy.latchClears(1L, 2L));
        assertEquals(false, StrandedDestinationPolicy.latchClears(1L, 1L));
    }
}
