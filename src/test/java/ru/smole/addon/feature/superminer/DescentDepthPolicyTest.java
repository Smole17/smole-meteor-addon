package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DescentDepthPolicyTest {

    // Mine top at Y=100, D=5 -> cap Y = 95: descent blocked once feet reach Y<=95.

    @Test
    void disabled_when_max_depth_is_zero() {
        // 0 = feature off: never capped, whatever the depth.
        assertFalse(DescentDepthPolicy.capped(10, 100, 0, true));
    }

    @Test
    void not_capped_while_within_the_band() {
        // Feet at Y=97, three below the top: still in the allowed band, descend freely.
        assertFalse(DescentDepthPolicy.capped(97, 100, 5, true));
    }

    @Test
    void not_capped_one_layer_above_the_cap() {
        // Feet at Y=96 (> cap 95): still allowed to drop to the cap layer.
        assertFalse(DescentDepthPolicy.capped(96, 100, 5, true));
    }

    @Test
    void capped_at_the_cap_layer_when_band_has_mass() {
        // Feet at Y=95 (== cap) with work still above: refuse to go deeper.
        assertTrue(DescentDepthPolicy.capped(95, 100, 5, true));
    }

    @Test
    void capped_below_the_cap_when_band_has_mass() {
        // Feet at Y=90 (already below cap, e.g. escape valve let it down earlier)
        // with band mass above: keep it working the band, not deeper.
        assertTrue(DescentDepthPolicy.capped(90, 100, 5, true));
    }

    @Test
    void escape_valve_when_band_is_empty() {
        // At/below the cap but the allowed band has NO mineable mass left in range:
        // ignore the cap and allow descent rather than lock up.
        assertFalse(DescentDepthPolicy.capped(95, 100, 5, false));
        assertFalse(DescentDepthPolicy.capped(90, 100, 5, false));
    }

    // --- floorAllowed: the cap has to bind the FLOOR, not just the descent preference.
    // The 2026-07-09 design assumed "descent refused => the selectors skip below-feet
    // blocks", but floor permission is granted independently by DigDownPolicy, so the
    // cap never actually stopped the miner sinking (observed: depth 12/5 and climbing).

    @Test
    void floor_is_refused_while_the_cap_is_engaged() {
        // Capped: neither the descend preference nor the top-down rule may unlock the
        // floor. This is the whole point of the cap — it must dominate both.
        assertFalse(DescentDepthPolicy.floorAllowed(true, false, false, false, false));
        assertFalse(DescentDepthPolicy.floorAllowed(true, false, false, false, true));
        assertFalse(DescentDepthPolicy.floorAllowed(true, false, false, true, false));
        assertFalse(DescentDepthPolicy.floorAllowed(true, false, false, true, true));
    }

    /** The dwell is the RATE brake and dominates the same way the cap dominates the
     *  depth — the cap's own starvation valve is what let the miner fall six layers
     *  in a second, so a released cap must not imply a released floor. */
    @Test
    void floor_is_refused_while_the_layer_dwell_holds() {
        assertFalse(DescentDepthPolicy.floorAllowed(false, true, false, false, false));
        assertFalse(DescentDepthPolicy.floorAllowed(false, true, false, false, true));
        assertFalse(DescentDepthPolicy.floorAllowed(false, true, false, true, false));
        assertFalse(DescentDepthPolicy.floorAllowed(false, true, false, true, true));
    }

    /** The walk hold is the third dominating brake, and it has to reach the FLOOR and
     *  not only the descend decision: `topDownAllows` grants the floor independently
     *  whenever the walk target is past the ~2.7-block near gate, which is the exact
     *  mistake the depth cap made and paid for (`depth 12/5` and still climbing). */
    @Test
    void floor_is_refused_while_a_walkable_mass_holds_it() {
        assertFalse(DescentDepthPolicy.floorAllowed(false, false, true, false, false));
        assertFalse(DescentDepthPolicy.floorAllowed(false, false, true, false, true));
        assertFalse(DescentDepthPolicy.floorAllowed(false, false, true, true, false));
        assertFalse(DescentDepthPolicy.floorAllowed(false, false, true, true, true));
    }

    @Test
    void descend_decision_unlocks_the_floor_when_not_capped() {
        // Layer done -> descend overrides the top-down veto, exactly as before.
        assertTrue(DescentDepthPolicy.floorAllowed(false, false, false, true, false));
    }

    @Test
    void top_down_rule_still_governs_the_floor_when_not_capped() {
        // Cap off/within band: unchanged behaviour — DigDownPolicy has the final say.
        assertTrue(DescentDepthPolicy.floorAllowed(false, false, false, false, true));
        assertFalse(DescentDepthPolicy.floorAllowed(false, false, false, false, false));
    }

    // --- trackTop: the band has to FOLLOW a miner that ended up under it.
    // Observed 2026-08-03: the escape valve opened at the cap layer (the column
    // above was already clear, so bandHasMass read false), the miner dropped six
    // layers in one second, and mass then existed above the cap again — so the cap
    // slammed shut at depth 11 and later 16 and never reopened. cycleTopY only ever
    // rose, both ascents are tombstoned, and the floor stayed locked, so the miner
    // sat at 0 BPS at a worked-out bottom forever. A top that only rises is a
    // one-way ratchet; once the band is a full band's worth overhead it is not
    // coming back, and the only honest reading is "this is the new top".

    @Test
    void top_rises_with_the_player() {
        // Unchanged: walking up re-tops the cycle immediately.
        assertEquals(105, DescentDepthPolicy.trackTop(105, 100, 5));
    }

    @Test
    void top_is_held_while_the_feet_are_inside_the_band() {
        // Depth 1..5 of a 5-deep band: this is the cap doing its job, not a strand.
        assertEquals(100, DescentDepthPolicy.trackTop(99, 100, 5));
        assertEquals(100, DescentDepthPolicy.trackTop(95, 100, 5));
    }

    @Test
    void top_is_held_on_a_mere_overshoot() {
        // Depth 6..10: below the cap but still recoverable working the walls. The
        // cap must keep binding here — re-baselining on a one-layer slip would make
        // the band a no-op, since any overshoot would simply become the new top.
        assertEquals(100, DescentDepthPolicy.trackTop(94, 100, 5));
        assertEquals(100, DescentDepthPolicy.trackTop(90, 100, 5));
    }

    @Test
    void top_slides_down_once_a_full_band_below_the_band() {
        // Depth 11+ (more than 2x maxDepth below the top): the band overhead is out
        // of reach for good. Adopt the current feet as the new top so the floor
        // unlocks and the miner strip-mines a fresh band where it actually is.
        assertEquals(89, DescentDepthPolicy.trackTop(89, 100, 5));
        assertEquals(84, DescentDepthPolicy.trackTop(84, 100, 5)); // the observed depth 16
    }

    @Test
    void top_never_slides_while_the_cap_is_disabled() {
        // maxDepth <= 0 is "feature off": the top still rises, but nothing re-bases.
        assertEquals(100, DescentDepthPolicy.trackTop(50, 100, 0));
        assertEquals(101, DescentDepthPolicy.trackTop(101, 100, 0));
    }

    // --- starvationProbeY: the escape valve has to ask a question the scanner can
    // actually answer. Observed 2026-08-03: `depth 5/5 c90%` (the cap binding hard),
    // then minutes later `depth 8/5 c0%` — the cap not refusing a single tick, the
    // depth parked three past the cap and the floor wide open.
    //
    // bandHasMass came from massAbove(cycleTopY - maxDepth) over the free-Sweep scan
    // set, and that set is BANDED to feet-3 .. feet+3 (BlockScanner.BAND_ABOVE = 3).
    // So the probe Y only sits inside the scan set while
    //     cycleTopY - maxDepth < feetY + 3, i.e. depth < maxDepth + 3.
    // At depth >= maxDepth + 3 the probe is at or above the band's ceiling, no scanned
    // block can ever exceed it, massAbove is false BY CONSTRUCTION, the starvation
    // valve reads "the band is empty" and releases the cap permanently. The cap could
    // only ever engage in the three-layer window depth in [maxDepth, maxDepth+3) —
    // exactly the 5/5-then-dead-at-8/5 the log shows. (DescentGovernor#massAbove
    // flagged this coupling as the thing to watch in game; it is what went wrong.)

    /** The scan band's ceiling, BlockScanner.BAND_ABOVE — the highest layer the free-Sweep
     *  scan set can contain, and therefore the ceiling on any answerable massAbove query. */
    private static final int BAND_ABOVE = 3;

    @Test
    void starvation_probe_is_the_band_floor_while_inside_the_band() {
        // Unchanged at the design point: at the cap layer the probe IS the cap Y, so
        // "is there mass above the band floor" is asked exactly as before.
        assertEquals(95, DescentDepthPolicy.starvationProbeY(95, 100, 5));
        // Above the cap the cap is not engaged anyway, but the band floor is still
        // the honest question and it is inside the scan set.
        assertEquals(95, DescentDepthPolicy.starvationProbeY(97, 100, 5));
    }

    @Test
    void starvation_probe_never_asks_above_the_scan_band() {
        // The reported case: depth 8 with a cap of 5. The band floor is feet+3 — the
        // scan band's own ceiling — so the old probe was unanswerable and the valve
        // hung open. Once the feet are BELOW the band floor, everything the miner can
        // see above them is work it should be doing instead of digging deeper, so the
        // feet are the honest probe.
        assertEquals(92, DescentDepthPolicy.starvationProbeY(92, 100, 5)); // depth 8
        assertEquals(94, DescentDepthPolicy.starvationProbeY(94, 100, 5)); // depth 6
        assertEquals(89, DescentDepthPolicy.starvationProbeY(89, 100, 5)); // depth 11

        // The invariant that makes it answerable at ANY depth: the probe never sits at
        // or above the scan band's ceiling, so there is always a layer that could
        // carry mass and report it.
        for (int depth = 0; depth <= 20; depth++) {
            int feetY = 100 - depth;
            int probe = DescentDepthPolicy.starvationProbeY(feetY, 100, 5);
            assertTrue(probe < feetY + BAND_ABOVE,
                "probe " + probe + " is above the scan ceiling at depth " + depth);
        }
    }

    @Test
    void starvation_probe_is_inert_while_the_cap_is_disabled() {
        // maxDepth <= 0 is "feature off" — capped() early-outs before ever asking, but
        // the probe must still be a sane Y rather than a wild cycleTopY - 0.
        assertEquals(50, DescentDepthPolicy.starvationProbeY(50, 100, 0));
    }
}
