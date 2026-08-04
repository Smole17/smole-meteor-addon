package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WantedBlockPolicyTest {

    // The scanned set is the fast path: anything the last scan collected is wanted
    // by construction, whatever the live probes would say.

    @Test
    void a_scanned_block_is_wanted() {
        assertTrue(WantedBlockPolicy.wanted(true, false, false, true, true));
    }

    @Test
    void a_scanned_block_is_wanted_even_if_the_live_probes_disagree() {
        // The scan is the authority for blocks it knows: a live probe disagreeing
        // means the world moved on, and the next scan will drop it. Never a reason
        // to let the key up mid-face.
        assertTrue(WantedBlockPolicy.wanted(true, false, true, false, false));
    }

    // --- the point of the class: a block the throttled scan does not know about ---

    @Test
    void an_unscanned_block_the_list_allows_is_wanted() {
        // The scan runs every 10 ticks and is a sphere banded around the feet, so a
        // block can be genuinely mineable and absent from the set: it regenerated
        // after the scan (these mines refill), it sits a layer above the band, or
        // the body moved. Refusing those is what released the attack key mid-sweep
        // and stalled the creep with a live face in front.
        assertTrue(WantedBlockPolicy.wanted(false, false, false, true, true));
    }

    @Test
    void an_unscanned_block_the_list_refuses_is_not_wanted() {
        // The whole reason the gate exists: a Whitelist user must never break a
        // block they did not ask for, however the crosshair got there.
        assertFalse(WantedBlockPolicy.wanted(false, false, false, false, true));
    }

    @Test
    void air_is_never_wanted() {
        // Nothing to break. Holding through an air gap is the caller's decision
        // (it keeps the key down), not this predicate's.
        assertFalse(WantedBlockPolicy.wanted(false, true, false, true, true));
    }

    @Test
    void an_unbreakable_block_is_not_wanted() {
        // Bedrock and the server-protected mine rim: vanilla will never break it,
        // so holding the key on it is a wasted tick and a body pinned against it.
        assertFalse(WantedBlockPolicy.wanted(false, false, true, true, true));
    }

    @Test
    void an_unscanned_block_outside_the_mining_area_is_not_wanted() {
        // Area mode's whole contract is that mining stays inside the box. The
        // scanned set enforces it structurally; the live fallback must too, or the
        // grace this class grants would quietly widen the area by a crosshair graze.
        assertFalse(WantedBlockPolicy.wanted(false, false, false, true, false));
    }

    @Test
    void every_live_refusal_stands_on_its_own() {
        // No combination of refusals ever adds up to a yes.
        assertFalse(WantedBlockPolicy.wanted(false, true, true, false, false));
        assertFalse(WantedBlockPolicy.wanted(false, false, true, true, false));
        assertFalse(WantedBlockPolicy.wanted(false, false, false, false, false));
    }
}
